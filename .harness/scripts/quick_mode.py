#!/usr/bin/env python3

"""quick_mode.py — harness 直改通道（quick 模式）开关与打包入口

quick 模式：用户明确要求「本次不走 harness」时，跳过需求文档 / plan_gate /
派发 coder / review+test 门禁 / 归档，主会话直接改代码；但保留三条纪律：
  1. 改完必须 --preview 打包并 debug 部署，交给用户人工验证；
  2. 用户明确验证通过前禁止 commit/push；通过后按明确文件清单提交（禁止全量 add）；
  3. 交付或放弃结束时 --off 复位（无 TTL；中断后 flag 保留，恢复后继续）。

用法:
  python .harness/scripts/quick_mode.py --status
  python .harness/scripts/quick_mode.py --on --confirm --note "用户要求不走 harness"
  python .harness/scripts/quick_mode.py --preview
  python .harness/scripts/quick_mode.py --off
退出码: 0=成功（--status 表示生效中）, 1=失败/未生效
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parents[2]
SCRIPTS = ROOT / ".harness/scripts"
SESSIONS = ROOT / ".harness/sessions"
FLAG = SESSIONS / "quick-mode.flag"
LOG = ROOT / ".harness/logs/quick-mode.log"


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def _log(event: str, detail: str = "") -> None:
    try:
        LOG.parent.mkdir(parents=True, exist_ok=True)
        with LOG.open("a", encoding="utf-8") as fh:
            fh.write(f"{now_iso()}\t{event}\t{detail}\n")
    except OSError:
        pass


def state() -> dict | None:
    if not FLAG.exists():
        return None
    try:
        data = json.loads(FLAG.read_text(encoding="utf-8"))
        if isinstance(data, dict):
            data.setdefault("enabled", True)
            return data
    except (OSError, json.JSONDecodeError):
        pass
    return {"enabled": True, "startedAt": "", "note": "(flag 文件异常，按生效处理)"}


def changed_app_files() -> list[str]:
    """工作区相对 HEAD 的 app/** 变更（修改 + 未跟踪），统一正斜杠相对路径。"""
    files: list[str] = []
    r = subprocess.run(
        ["git", "diff", "--name-only", "HEAD"],
        cwd=str(ROOT),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if r.returncode == 0:
        files += [l.strip().replace("\\", "/") for l in r.stdout.splitlines() if l.strip()]
    u = subprocess.run(
        ["git", "ls-files", "--others", "--exclude-standard"],
        cwd=str(ROOT),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if u.returncode == 0:
        files += [l.strip().replace("\\", "/") for l in u.stdout.splitlines() if l.strip()]
    return sorted({f for f in files if f.startswith("app/")})


def run_py(name: str, args: list[str]) -> subprocess.CompletedProcess:
    return subprocess.run(
        [sys.executable, str(SCRIPTS / name)] + args,
        cwd=str(ROOT),
        text=True,
        encoding="utf-8",
        errors="replace",
    )


def cmd_on(note: str, confirmed: bool) -> int:
    if not confirmed:
        print(
            "[DENY] 开启 quick 模式需用户明确确认：不得只凭一句口令直接开启——"
            "先向用户复述将跳过的环节并等待确认，用户确认后再执行 --on --confirm"
        )
        return 1
    existing = state()
    if existing:
        print("[INFO] quick 模式已处于开启状态:", json.dumps(existing, ensure_ascii=False))
        return 0
    SESSIONS.mkdir(parents=True, exist_ok=True)
    head = subprocess.run(
        ["git", "rev-parse", "--short", "HEAD"],
        cwd=str(ROOT),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    payload = {
        "enabled": True,
        "startedAt": now_iso(),
        "baseCommit": (head.stdout or "").strip(),
        "note": note,
    }
    FLAG.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    _log("on", note)
    print("[OK] quick 模式已开启（无 TTL，收尾时由 Agent 运行 --off 复位）")
    print("  修改完成 → python .harness/scripts/quick_mode.py --preview 打包并 debug 部署，供用户人工验证")
    print("  用户验证通过前禁止 commit/push；通过后由 Agent 按明确文件清单提交，再运行 --off 复位")
    return 0


def cmd_status() -> int:
    s = state()
    if not s:
        print(json.dumps({"active": False}, ensure_ascii=False))
        return 1
    print(json.dumps({"active": True, **s}, ensure_ascii=False))
    return 0


def cmd_preview() -> int:
    if not state():
        print("[DENY] quick 模式未开启：仅在用户确认后先运行 quick_mode.py --on --confirm --note ...")
        return 1
    files = changed_app_files()
    if not files:
        print("[DENY] 工作区没有 app/** 改动，无可打包内容")
        return 1
    print(f"[INFO] 本次改动（{len(files)} 个 app 文件）：")
    for f in files:
        print(f"  - {f}")

    print("[STEP 1/2] build_debug.py 栈感知打包…")
    b = run_py("build_debug.py", [])
    print((b.stdout or "").strip()[-2000:])
    if b.returncode != 0:
        err = (b.stderr or "").strip()[-1000:]
        if err:
            print(err, file=sys.stderr)
        print("[FAIL] 打包失败，未部署；修复后重跑 --preview")
        return b.returncode or 1

    quick_id = "QUICK-" + datetime.now().strftime("%Y%m%d-%H%M%S")
    print(f"[STEP 2/2] deploy_gate.py --env debug --task-id {quick_id}（debug 部署）…")
    d = run_py("deploy_gate.py", ["--env", "debug", "--task-id", quick_id])
    print((d.stdout or "").strip()[-2000:])
    if d.returncode != 0:
        err = (d.stderr or "").strip()[-1000:]
        if err:
            print(err, file=sys.stderr)
        print("[FAIL] 部署失败，修复后重跑 --preview")
        return d.returncode or 1

    _log("preview", quick_id + " " + ",".join(files))
    print("[PASS] 打包与 debug 部署完成（未提交）。")
    print("现在：请人工验证；用户明确验证通过前禁止 commit/push。")
    print("验证通过后由 Agent 执行：python .harness/scripts/git_commit_push.py"
          ' --message "<type>: <说明>" --files <明确文件清单> --verified'
          "（禁止全量 add / 裸 git add/commit/push——未豁免命令会进 Docker 沙箱失败），"
          "随后运行 quick_mode.py --off 复位；用户放弃则由 Agent 直接 --off 复位。")
    return 0


def cmd_off() -> int:
    if not FLAG.exists():
        print("[INFO] quick 模式本就未开启")
        return 0
    try:
        FLAG.unlink()
    except OSError as e:
        print(f"[FAIL] 清理 flag 失败: {e}", file=sys.stderr)
        return 1
    _log("off", "")
    print("[OK] quick 模式已复位（--off），后续任务回到标准 harness 流程")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description="harness quick 模式开关与打包入口")
    g = ap.add_mutually_exclusive_group(required=True)
    g.add_argument("--status", action="store_true", help="查询 quick 模式状态（exit 0=开启, 1=未开启）")
    g.add_argument("--on", action="store_true", help="开启 quick 模式（需用户确认后加 --confirm）")
    g.add_argument("--off", action="store_true", help="复位 quick 模式")
    g.add_argument("--preview", action="store_true", help="打包并 debug 部署供用户人工验证（quick 模式下）")
    ap.add_argument("--confirm", action="store_true", help="用户已确认跳过 harness 流程")
    ap.add_argument("--note", default="", help="开启原因/说明")
    args = ap.parse_args()

    if args.status:
        return cmd_status()
    if args.on:
        return cmd_on(args.note, args.confirm)
    if args.off:
        return cmd_off()
    if args.preview:
        return cmd_preview()
    return 1


if __name__ == "__main__":
    sys.exit(main())
