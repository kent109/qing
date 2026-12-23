#!/usr/bin/env python3
"""Claude Code SessionStart 钩子 — 注入 harness 状态

与 opencode state-injector 等价：把 current_state.md 与 sentinel 关键门禁
字段、quick 模式状态注入会话上下文。
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parents[2]
STATE_MD = ROOT / ".harness/sessions/current_state.md"
SENTINEL = ROOT / ".harness/sessions/sentinel-state.json"
QUICK_FLAG = ROOT / ".harness/sessions/quick-mode.flag"
GATE_KEYS = (
    "taskId", "status", "docPath", "planGate", "reviewGate",
    "testGate", "buildGate", "manualGate", "deployGate",
)


def main() -> int:
    parts: list[str] = ["[harness 状态注入]"]
    if QUICK_FLAG.exists():
        parts.append(
            "quick 模式生效中（主会话可直接编辑 app/**，改完必须 "
            "quick_mode.py --preview 打包验证，用户确认通过后才能提交，收尾 --off 复位）"
        )
    else:
        parts.append("标准 harness 模式：主会话禁编辑 app/**，走规划→确认→派发 coder 流程")
    try:
        s = json.loads(SENTINEL.read_text(encoding="utf-8"))
        gates = {k: s[k] for k in GATE_KEYS if k in s}
        parts.append("sentinel: " + json.dumps(gates, ensure_ascii=False))
    except Exception:
        pass
    try:
        md = STATE_MD.read_text(encoding="utf-8")
        if md.strip():
            parts.append(md)
    except Exception:
        pass
    print(
        json.dumps(
            {
                "hookSpecificOutput": {
                    "hookEventName": "SessionStart",
                    "additionalContext": "\n".join(parts),
                }
            },
            ensure_ascii=False,
        )
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
