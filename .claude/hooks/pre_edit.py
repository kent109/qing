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
DEBUG_LOG = ROOT / ".harness/logs/hook-pre-edit.log"


def is_subagent(data: dict) -> bool:
    """子代理判定：环境变量优先，transcript 路径兜底。

    Claude Code 给子代理的工具执行环境注入 CLAUDE_CODE_CHILD_SESSION=1；
    部分版本的 hook 输入里 transcript_path 仍指向父会话，故不能只依赖路径。
    """
    if os.environ.get("CLAUDE_CODE_CHILD_SESSION", "") in ("1", "true", "True"):
        return True
    transcript = data.get("transcript_path") or ""
    if not transcript:
        return False
    tp = os.path.normcase(os.path.abspath(transcript))
    tp_name = os.path.basename(tp)
    return (
        f"{os.sep}subagents{os.sep}" in tp
        and tp_name.startswith("agent-")
        and tp_name.endswith(".jsonl")
    )


def debug(file_path: str, subagent: bool) -> None:
    try:
        DEBUG_LOG.parent.mkdir(parents=True, exist_ok=True)
        with DEBUG_LOG.open("a", encoding="utf-8") as fh:
            fh.write(f"file={file_path} subagent={subagent}\n")
    except Exception:
        pass


def main() -> int:
    try:
        data = json.load(sys.stdin)
    except Exception:
        return 0  # 解析失败不拦（fail-open，异常由 Claude Code 呈现）
    tool_input = data.get("tool_input") or {}
    # coder 子代理放行（与 opencode pre-tool-gate 仅拦主会话的语义对齐）
    subagent = is_subagent(data)
    file_path = tool_input.get("file_path") or tool_input.get("notebook_path") or ""
    if not file_path:
        return 0
    debug(file_path, subagent)
    p = os.path.normcase(os.path.abspath(file_path))
    # ── harness 自身保护：.harness/** 与 .claude/** 对主会话与子代理一律拦截，
    #    quick 模式也不放行——门禁维护只在用户确认后的维护会话（IDE 主会话）进行，
    #    模型遇拦截应上报用户，禁止自行修改门禁。
    #    窄口：.harness/deliverables/**（需求文档）放行——planner 回写文档并重跑
    #    plan_gate 是 harness 流程自身的环节，文档是验收标准的唯一事实来源。
    harness_roots = [
        os.path.normcase(str(ROOT / ".harness")),
        os.path.normcase(str(ROOT / ".claude")),
    ]
    deliverables_root = os.path.normcase(str(ROOT / ".harness/deliverables"))
    if not p.startswith(deliverables_root + os.sep) and any(
        p.startswith(r + os.sep) for r in harness_roots
    ):
        who = "子代理" if subagent else "主会话"
        print(
            f"[pre-tool-gate] harness 框架文件（.harness/**、.claude/**）不允许在 Claude Code "
            f"会话中修改（{who}均不可，quick 模式亦不放行）。\n"
            "门禁拦截不是 bug，是纪律边界：请向用户上报遇到的问题，"
            "由用户在维护会话中确认后修改。",
            file=sys.stderr,
        )
        return 2
    if subagent:
        return 0
    if QUICK_FLAG.exists():
        return 0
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
