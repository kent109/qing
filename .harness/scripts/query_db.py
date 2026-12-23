#!/usr/bin/env python3

"""
query_db.py — 只读数据库查询入口（骨架）

定位: Agent / 工具需要查询数据库时的唯一出口。强制只读、限行、超时、
JSON 输出，凭证不落盘不回显。安全约束必须由本脚本确定性保证，
不依赖 Agent 的提示词自觉。

安全边界:
  - SQL 仅允许单条 SELECT / WITH...SELECT / EXPLAIN，拒绝写操作与 DDL
  - 黑名单函数兜底（pg_sleep / pg_read_file / dblink / lo_* / copy 等）
  - 行数硬上限（fetchmany 截断，不改写 SQL），默认 200
  - 连接与语句超时；错误信息不含连接串 / 密码
  - 结构化结果只输出 JSON 到 stdout；过程日志走 stderr

配置:
  configs/db.json    host/port/dbname/user/passwordKey/超时项（不含密码，入库）
  local.properties   <passwordKey>=<密码>（不入库；同名环境变量优先）

用法:
  python query_db.py --sql "SELECT ..." [--max-rows 200]
  python query_db.py --check --sql "SELECT ..."    # 不连库，仅静态校验

退出码: 0=成功, 1=执行失败, 2=SQL 校验拒绝, 3=配置/驱动缺失, 4=连接失败
"""

from __future__ import annotations

import argparse
import json
import re
import sys

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DB_CONFIG = ROOT / ".harness/configs/db.json"
LOCAL_PROPS = ROOT / "local.properties"

SQL_HEAD_WHITELIST = re.compile(r"^\s*(select|with|explain)\b", re.IGNORECASE)
SQL_BLACKLIST = re.compile(
    r"\b(insert|update|delete|drop|alter|truncate|grant|revoke|merge|copy|create"
    r"|pg_sleep|pg_read_file|pg_ls_dir|dblink|lo_import|lo_export|lo_get"
    r"|pg_terminate_backend|pg_reload_conf|pg_create_restore_point"
    r"|pg_start_backup|pg_switch_xlog)\b",
    re.IGNORECASE,
)


def fail(code: int, message: str) -> int:
    print(json.dumps({"ok": False, "error": message}, ensure_ascii=False))
    return code


def strip_sql_comments(sql: str) -> str:
    sql = re.sub(r"/\*.*?\*/", " ", sql, flags=re.DOTALL)
    sql = re.sub(r"--[^\n]*", " ", sql)
    return sql.strip()


def validate_sql(sql: str) -> str | None:
    """返回拒绝原因；None 表示通过静态校验。"""
    clean = strip_sql_comments(sql)
    if not clean:
        return "SQL 为空"
    fragments = [f.strip() for f in clean.split(";") if f.strip()]
    if len(fragments) != 1:
        return "仅允许单条语句（拒绝多语句 / 分号拼接）"
    if not SQL_HEAD_WHITELIST.match(fragments[0]):
        return "仅允许 SELECT / WITH...SELECT / EXPLAIN 开头的只读查询"
    hit = SQL_BLACKLIST.search(fragments[0])
    if hit:
        return f"命中只读黑名单: {hit.group(0).upper()}"
    return None


def load_db_config() -> dict:
    cfg = json.loads(DB_CONFIG.read_text(encoding="utf-8"))
    for key in ("host", "port", "dbname", "user"):
        if not cfg.get(key):
            raise KeyError(f"configs/db.json 缺少必填项: {key}")
    return cfg


def load_password(password_key: str) -> str:
    import os

    val = os.environ.get(password_key, "").strip()
    if val:
        return val
    if LOCAL_PROPS.exists():
        for line in LOCAL_PROPS.read_text(encoding="utf-8").splitlines():
            m = re.match(rf"^\s*{re.escape(password_key)}\s*=\s*(.+?)\s*$", line)
            if m:
                return m.group(1)
    raise RuntimeError(
        f"凭证未配置: 请设置环境变量 {password_key} 或写入 local.properties"
    )


def import_driver():
    try:
        import psycopg  # type: ignore

        return "psycopg3", psycopg
    except ImportError:
        pass
    try:
        import psycopg2  # type: ignore

        return "psycopg2", psycopg2
    except ImportError:
        return None, None


def run_query(sql: str, max_rows: int) -> int:
    cfg = load_db_config()
    pw = load_password(cfg.get("passwordKey", "DB_PASSWORD"))
    driver, drv = import_driver()
    if driver is None:
        return fail(3, "缺少 PostgreSQL 驱动: pip install \"psycopg[binary]\"")

    conn_kwargs = dict(
        host=cfg["host"],
        port=int(cfg["port"]),
        dbname=cfg["dbname"],
        user=cfg["user"],
        password=pw,
        connect_timeout=int(cfg.get("connectTimeoutSec", 10)),
        application_name="qing-harness-query",
    )
    stmt_ms = int(cfg.get("statementTimeoutMs", 15000))
    try:
        if driver == "psycopg3":
            conn = drv.connect(
                **conn_kwargs,
                sslmode=cfg.get("sslmode", "prefer"),
                options=f"-c statement_timeout={stmt_ms}",
            )
        else:
            conn = drv.connect(
                **conn_kwargs,
                sslmode=cfg.get("sslmode", "prefer"),
                options=f"-c statement_timeout={stmt_ms}",
            )
    except Exception as e:
        return fail(4, f"连接失败: {type(e).__name__}（详情已省略，避免泄露连接信息）")

    try:
        with conn.cursor() as cur:
            cur.execute(sql)
            rows: list[list] = []
            batch = max(max_rows, 1)
            got = cur.fetchmany(batch + 1)
            truncated = len(got) > batch
            got = got[:batch]
            columns = [d.name if hasattr(d, "name") else d[0] for d in cur.description] if cur.description else []
            rows = [list(r) for r in got]
        result = {
            "ok": True,
            "columns": columns,
            "rows": rows,
            "rowCount": len(rows),
            "truncated": truncated,
        }
        print(json.dumps(result, ensure_ascii=False, default=str))
        return 0
    except Exception as e:
        return fail(1, f"查询执行失败: {e}")
    finally:
        conn.close()


def main() -> int:
    ap = argparse.ArgumentParser(description="只读数据库查询入口")
    ap.add_argument("--sql", required=True, help="单条只读 SQL")
    ap.add_argument("--max-rows", type=int, default=200, help="行数上限（默认 200）")
    ap.add_argument("--check", action="store_true", help="不连库，仅做配置与 SQL 静态校验")
    args = ap.parse_args()

    reason = validate_sql(args.sql)
    if reason:
        return fail(2, reason)

    if args.check:
        try:
            cfg = load_db_config()
            load_password(cfg.get("passwordKey", "DB_PASSWORD"))
        except (KeyError, json.JSONDecodeError) as e:
            return fail(3, f"配置缺失/非法: {e}")
        except RuntimeError as e:
            return fail(3, str(e))
        print(json.dumps({"ok": True, "mode": "check", "db": cfg["dbname"]}, ensure_ascii=False))
        return 0

    return run_query(args.sql, args.max_rows)


if __name__ == "__main__":
    sys.exit(main())
