#!/usr/bin/env python3
"""Claude Code PreToolUse(Edit|Write) 钩子 — 主会话禁编辑 app/**

与 opencode pre-tool-gate 语义一致：quick 模式 flag 存在时放行，
否则命中 app/** 即阻断（exit 2，stderr 反馈给模型）。
stdin: Claude Code hook JSON（tool_input.file_path）
"""
from __future__ import annotations

import json
import os
import sys
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parents[2]
QUICK_FLAG = ROOT / ".harness/sessions/quick-mode.flag"


def main() -> int:
    try:
        data = json.load(sys.stdin)
    except Exception:
        return 0  # 解析失败不拦（fail-open，异常由 Claude Code 呈现）
    tool_input = data.get("tool_input") or {}
    # coder 子代理放行：子代理 transcript 位于 <session>/subagents/agent-*.jsonl
    #（与 opencode pre-tool-gate 仅拦主会话的语义对齐）
    transcript = data.get("transcript_path") or ""
    tp = os.path.normcase(os.path.abspath(transcript)) if transcript else ""
    tp_name = os.path.basename(tp)
    is_subagent = (
        f"{os.sep}subagents{os.sep}" in tp
        and tp_name.startswith("agent-")
        and tp_name.endswith(".jsonl")
    )
    if is_subagent:
        return 0
    file_path = tool_input.get("file_path") or tool_input.get("notebook_path") or ""
    if not file_path:
        return 0
    if QUICK_FLAG.exists():
        return 0
    p = os.path.normcase(os.path.abspath(file_path))
    app_root = os.path.normcase(str(ROOT / "app"))
    if p.startswith(app_root + os.sep):
        print(
            "[pre-tool-gate] 主会话禁止编辑 app/**。两条合法路径：\n"
            "1. quick 模式（仅限用户明确要求跳过 harness 并确认后）："
            "python .harness/scripts/quick_mode.py --on --confirm --note \"原因\"\n"
            "2. 标准流程：规划需求文档 → plan_gate → 用户确认 → 派发 coder 子代理修改",
            file=sys.stderr,
        )
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
