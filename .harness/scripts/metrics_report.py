#!/usr/bin/env python3

"""
metrics_report.py — harness 指标汇聚器（只读）

聚合四个既有数据源产出指标报告，零埋点、不写业务状态、不进门禁链：
  1. logs/pre-tool/events.ndjson      → 准入拦截（allow/deny/ask、原因分布、熔断触发）
  2. sessions/sentinel-state.json     → 任务预算（riskEvents、startedAt）
  3. _archive/*/manifest.json         → 任务成功率、类型分桶、打包耗时/一次通过率
  4. opencode.db（v2 SQLite，只读副本）→ Token 用量（按任务起点过滤，缺库优雅降级）

输出: logs/metrics/report.json + report.md
退出码: 0=成功（部分数据源缺失仍成功，报告内标注）；1=无法产出任何数据
"""

from __future__ import annotations

import json
import shutil
import sqlite3
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
import tempfile
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SESSIONS = ROOT / ".harness/sessions"
EVENTS = ROOT / ".harness/logs/pre-tool/events.ndjson"
ARCHIVE = ROOT / ".harness/_archive"
OUT_DIR = ROOT / ".harness/logs/metrics"
OPENCODE_DB = Path.home() / ".local/share/opencode/opencode.db"


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def parse_iso_ms(s: str | None) -> int | None:
    if not s:
        return None
    try:
        return int(datetime.fromisoformat(s.replace("Z", "+00:00")).timestamp() * 1000)
    except ValueError:
        return None


def _logpath_to_iso(log_path: str) -> str | None:
    """build-20261209-201952.log → 2026-12-09T20:19:52（本机时区）。"""
    import re

    m = re.search(r"build-(\d{8})-(\d{6})\.log$", log_path)
    if not m:
        return None
    d, t = m.group(1), m.group(2)
    return f"{d[:4]}-{d[4:6]}-{d[6:8]}T{t[:2]}:{t[2:4]}:{t[4:6]}"


# ---------------------------------------------------------------------------
# 1. pre_tool 审计（events.ndjson）
# ---------------------------------------------------------------------------
DENY_CATEGORIES: list[tuple[str, str]] = [
    ("命中命令注入模式", "injection-command"),
    ("读取敏感路径", "sensitive-read"),
    ("denyWrite 规则", "deny-write"),
    ("二进制黑名单", "binary-blacklist"),
    ("受保护分支", "protected-branch"),
    ("命令替换内含被拒命令", "nested-substitution"),
]


def deny_category(reason: str) -> str:
    for needle, cat in DENY_CATEGORIES:
        if needle in reason:
            return cat
    return "other"


def collect_admission() -> dict:
    if not EVENTS.exists():
        return {"available": False}
    decisions = Counter()
    deny_patterns: Counter = Counter()
    breaker_trips = 0
    approvals_used = 0
    with EVENTS.open(encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                rec = json.loads(line)
            except json.JSONDecodeError:
                continue
            d = rec.get("decision")
            decisions[d] += 1
            for r in rec.get("reasons") or []:
                if d == "deny":
                    deny_patterns[deny_category(r)] += 1
                if "熔断" in r:
                    breaker_trips += 1
                if "已获人工批准" in r:
                    approvals_used += 1
    total = sum(decisions.values())
    return {
        "available": True,
        "total": total,
        "allow": decisions.get("allow", 0),
        "ask": decisions.get("ask", 0),
        "deny": decisions.get("deny", 0),
        "denyRate": round(decisions.get("deny", 0) / total, 4) if total else 0,
        "askRate": round(decisions.get("ask", 0) / total, 4) if total else 0,
        "denyPatterns": dict(deny_patterns.most_common(10)),
        "breakerTrips": breaker_trips,
        "approvalsUsed": approvals_used,
    }


# ---------------------------------------------------------------------------
# 2. 任务成功率与打包指标（_archive manifests）
# ---------------------------------------------------------------------------
def collect_tasks() -> dict:
    manifests = sorted(ARCHIVE.glob("*/manifest.json"))
    types: Counter = Counter()
    build_runs: list[int] = []  # 每任务打包次数（1 = 一次通过）
    build_seconds: list[float] = []
    for m in manifests:
        try:
            data = json.loads(m.read_text(encoding="utf-8"))
        except (json.JSONDecodeError, OSError):
            continue
        tid = data.get("taskId", "")
        types["bugfix" if tid.startswith("BUG") else "feat"] += 1
        bh = data.get("buildHistory") or []
        build_runs.append(len(bh))
        for b in bh:
            # logPath 形如 build-20261209-201952.log，文件名时间戳即打包起始时刻
            st = parse_iso_ms(_logpath_to_iso(b.get("logPath") or ""))
            fi = parse_iso_ms(b.get("finishedAt"))
            if st and fi and fi >= st:
                build_seconds.append((fi - st) / 1000)
    n = len(manifests)
    one_pass = sum(1 for x in build_runs if x == 1)
    return {
        "available": n > 0,
        "archived": n,
        "byType": dict(types),
        "buildOnePassRate": round(one_pass / len(build_runs), 4) if build_runs else None,
        "buildRunsAvg": round(sum(build_runs) / len(build_runs), 2) if build_runs else None,
        "buildSecondsAvg": round(sum(build_seconds) / len(build_seconds), 1) if build_seconds else None,
        "buildSecondsMax": round(max(build_seconds), 1) if build_seconds else None,
    }


# ---------------------------------------------------------------------------
# 3. sentinel 预算
# ---------------------------------------------------------------------------
def collect_budget() -> dict:
    sp = SESSIONS / "sentinel-state.json"
    if not sp.exists():
        return {"available": False}
    try:
        s = json.loads(sp.read_text(encoding="utf-8"))
    except (json.JSONDecodeError, OSError):
        return {"available": False}
    b = s.get("budget") or {}
    return {
        "available": True,
        "taskId": s.get("taskId"),
        "planGate": s.get("planGate"),
        "status": s.get("status"),
        "riskEvents": b.get("riskEvents", 0),
        "startedAt": b.get("startedAt"),
    }


# ---------------------------------------------------------------------------
# 4. Token 用量（opencode v2 SQLite，只读副本）
# ---------------------------------------------------------------------------
def collect_tokens(started_at_ms: int | None) -> dict:
    if not OPENCODE_DB.exists():
        return {"available": False, "reason": f"未找到 {OPENCODE_DB}"}
    tmp = Path(tempfile.mkdtemp()) / "oc.db"
    try:
        shutil.copy2(OPENCODE_DB, tmp)
        wal = OPENCODE_DB.with_suffix(".db-wal")
        if wal.exists():
            shutil.copy2(wal, tmp.with_suffix(".db-wal"))
        con = sqlite3.connect(f"file:{tmp}?mode=ro", uri=True)
        cur = con.cursor()
        # schema 探测：列存在才查（版本差异优雅降级）
        cols = {c[1] for c in cur.execute("PRAGMA table_info(session)").fetchall()}
        if not {"tokens_input", "time_created"} <= cols:
            return {"available": False, "reason": "schema 无 tokens 列"}
        q = (
            "SELECT COUNT(*), COALESCE(SUM(tokens_input),0), COALESCE(SUM(tokens_output),0),"
            " COALESCE(SUM(tokens_cache_read),0), COALESCE(SUM(tokens_cache_write),0),"
            " COALESCE(SUM(cost),0) FROM session"
        )
        args: list = []
        if started_at_ms:
            # time_created 为 TEXT ISO；用 datetime() 比较，失败则全量
            q += " WHERE time_created >= ?"
            args.append(datetime.fromtimestamp(started_at_ms / 1000, timezone.utc).isoformat())
        n, ti, to, cr, cw, cost = cur.execute(q, args).fetchone()
        return {
            "available": True,
            "scope": "sinceTaskStart" if started_at_ms else "allSessions",
            "sessions": n,
            "tokensInput": ti,
            "tokensOutput": to,
            "tokensCacheRead": cr,
            "tokensCacheWrite": cw,
            "tokensTotal": ti + to + cr + cw,
            "costUsd": round(cost, 4),
            "note": "cost 对免费模型恒为 0；reasoning 为 output 子集不参与求和",
        }
    except (sqlite3.Error, OSError) as e:
        return {"available": False, "reason": str(e)[:120]}
    finally:
        shutil.rmtree(tmp.parent, ignore_errors=True)


# ---------------------------------------------------------------------------
# 输出
# ---------------------------------------------------------------------------
def to_md(m: dict) -> str:
    lines = [
        "# harness 指标报告",
        "",
        f"- 生成时间：{m['generatedAt']}",
        "- 数据源：pre-tool 审计 / sentinel / _archive / opencode.db（只读）",
        "",
        "## 准入拦截（pre_tool）",
    ]
    a = m["admission"]
    if a.get("available"):
        lines += [
            f"- 命令总数：{a['total']}（allow {a['allow']} / ask {a['ask']} / deny {a['deny']}）",
            f"- deny 率：{a['denyRate']:.1%}，ask 率：{a['askRate']:.1%}",
            f"- 人工批准放行：{a['approvalsUsed']} 次，deny 熔断触发：{a['breakerTrips']} 次",
            f"- deny 原因分布：{json.dumps(a['denyPatterns'], ensure_ascii=False)}",
        ]
    else:
        lines.append("- （无审计数据）")
    lines.append("")
    lines.append("## 任务成功率（_archive）")
    t = m["tasks"]
    if t.get("available"):
        lines += [
            f"- 已归档任务：{t['archived']}（{json.dumps(t['byType'], ensure_ascii=False)}）",
            f"- 打包一次通过率：{t['buildOnePassRate'] if t['buildOnePassRate'] is not None else 'N/A'}",
            f"- 打包平均轮数：{t['buildRunsAvg']}",
            f"- 打包耗时平均/最大：{t['buildSecondsAvg']}s / {t['buildSecondsMax']}s",
        ]
    else:
        lines.append("- （无归档任务）")
    lines.append("")
    lines.append("## 任务预算（sentinel）")
    b = m["budget"]
    if b.get("available"):
        lines += [
            f"- 当前任务：`{b['taskId']}`（planGate={b['planGate']}, status={b['status']}）",
            f"- 高风险动作计数：{b['riskEvents']}",
            f"- 任务起点：{b['startedAt']}",
        ]
    else:
        lines.append("- （无活动任务）")
    lines.append("")
    lines.append("## Token 用量（opencode.db）")
    tk = m["tokens"]
    if tk.get("available"):
        lines += [
            f"- 范围：{tk['scope']}，会话数：{tk['sessions']}",
            f"- Token 合计：{tk['tokensTotal']}"
            f"（input {tk['tokensInput']} / output {tk['tokensOutput']}"
            f" / cache.read {tk['tokensCacheRead']} / cache.write {tk['tokensCacheWrite']}）",
            f"- 成本：${tk['costUsd']}（{tk['note']}）",
        ]
    else:
        lines.append(f"- 不可用：{tk.get('reason', '未知')}")
    lines.append("")
    lines.append("## 已知边界")
    lines.append("- 修复循环轮数（gate-fix-loop rounds）为插件内存态，重启清零，未入统计")
    lines.append("- 无对照数据，报告只呈现绝对值与趋势，不构造“无 harness 对比”")
    return "\n".join(lines)


def main() -> int:
    budget = collect_budget()
    started_ms = parse_iso_ms(budget.get("startedAt"))
    report = {
        "generatedAt": now_iso(),
        "admission": collect_admission(),
        "tasks": collect_tasks(),
        "budget": budget,
        "tokens": collect_tokens(started_ms),
    }
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    (OUT_DIR / "report.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    md = to_md(report)
    (OUT_DIR / "report.md").write_text(md, encoding="utf-8")
    print(md)
    if not any(
        x.get("available") for x in (report["admission"], report["tasks"], report["budget"])
    ):
        print("[FAIL] 所有数据源均缺失，无指标可产出", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
