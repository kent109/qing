#!/usr/bin/env python3
"""Claude Code PreToolUse(Bash) 钩子 — bash 准入规则引擎包装

复用 .harness/hooks/pre_tool.py（sandbox policy + branch guard + 注入检测 +
denyWrite + 审计日志），本层只做 Claude Code hook JSON → argv 的转换，
以 JSON decision 为准：deny → exit 2 阻断并回传 reasons。
"""
from __future__ import annotations

import json
import subprocess
import sys
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parents[2]
PRE_TOOL = ROOT / ".harness/hooks/pre_tool.py"


def main() -> int:
    try:
        data = json.load(sys.stdin)
    except Exception:
        return 0
    command = (data.get("tool_input") or {}).get("command") or ""
    if not command.strip():
        return 0
    try:
        r = subprocess.run(
            [sys.executable, str(PRE_TOOL), command],
            cwd=str(ROOT),
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=30,
        )
    except Exception as e:  # noqa: BLE001 — 规则引擎异常时放行，不让钩子卡死开发
        print(f"[pre-tool-gate][WARN] 准入引擎异常，本次放行: {e}", file=sys.stderr)
        return 0
    try:
        verdict = json.loads(r.stdout)
    except Exception:
        return 0
    decision = verdict.get("decision")
    reasons = verdict.get("reasons") or []
    if decision == "deny":
        print("[pre-tool-gate] 命令被准入规则拒绝:\n- " + "\n- ".join(reasons or ["未知原因"]), file=sys.stderr)
        return 2
    if decision == "ask":
        print(
            json.dumps({
                "hookSpecificOutput": {
                    "hookEventName": "PreToolUse",
                    "permissionDecision": "ask",
                    "permissionDecisionReason": "；".join(reasons) or "准入规则要求人工确认",
                }
            }, ensure_ascii=False)
        )
        return 0
    return 0


if __name__ == "__main__":
    sys.exit(main())
