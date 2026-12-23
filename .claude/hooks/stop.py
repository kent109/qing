#!/usr/bin/env python3
"""Claude Code Stop 钩子 — 未消化门禁反馈检查

对应 opencode gate-fix-loop 的启动环节：sessions/ 下存在 pending_*.md 时
阻止停止（exit 2），把反馈文件清单回传给模型进入修复循环。
"""
from __future__ import annotations

import sys
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parents[2]
SESSIONS = ROOT / ".harness/sessions"


def main() -> int:
    try:
        pending = sorted(p.name for p in SESSIONS.glob("pending_*.md"))
    except Exception:
        return 0
    if pending:
        print(
            "[gate-fix-loop] 存在未消化的门禁反馈，任务未完成，不应停止:\n- "
            + "\n- ".join(pending)
            + "\n请逐个读取反馈文件，修复后重跑对应门禁脚本（退出码 0 为通过）。",
            file=sys.stderr,
        )
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
