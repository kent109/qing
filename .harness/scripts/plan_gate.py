#!/usr/bin/env python3

"""
plan_gate.py — 计划门禁执行器

消费 validate_doc.py --strict 的退出码并驱动 planGate 状态转换：
  exit 0    → planGate = approved，清除 pending_plan_failure.md
  exit 非零 → planGate = failed，写入 pending_plan_failure.md

taskId/docPath/scopeRoots 由 validate_doc 在校验通过时写入 sentinel。
不允许手动编辑 sentinel 来改变 planGate。

退出码: 0=approved, 1=failed, 2=输入错误
"""

from __future__ import annotations

import argparse
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from sentinel import update as update_sentinel

ROOT = Path(__file__).resolve().parents[2]
SESSIONS = ROOT / ".harness/sessions"
VALIDATE_DOC = ROOT / ".harness/scripts/validate_doc.py"
VALIDATE_KNOWLEDGE = ROOT / ".harness/scripts/validate_knowledge.py"
DOC_RULES = ROOT / ".harness/configs/doc_rules.json"
FEEDBACK = SESSIONS / "pending_plan_failure.md"
CURRENT_STATE = SESSIONS / "current_state.md"


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def update_current_state(state: dict) -> None:
    """规划门禁结束后重写人读导航，使 current_state.md 反映规划阶段。"""
    approved = state.get("planGate") == "approved"
    lines = [
        "# 当前状态",
        "",
        f"- 任务：`{state.get('taskId') or '（规划中）'}`",
        f"- 阶段：**{'plan-approved（待 coding）' if approved else 'plan-failed'}**",
        f"- planGate：`{state.get('planGate')}`",
        f"- reviewGate：`{state.get('reviewGate', 'pending')}`",
        f"- testGate：`{state.get('testGate', 'pending')}`",
        f"- buildGate：`{state.get('buildGate', 'pending')}`",
        f"- manualGate：`{state.get('manualGate', 'pending')}`",
    ]
    if not approved:
        lines.append("- 阻塞：见 `.harness/sessions/pending_plan_failure.md`")
    lines.append("")
    CURRENT_STATE.write_text("\n".join(lines), encoding="utf-8")


def main() -> int:
    ap = argparse.ArgumentParser(description="计划门禁：文档校验 → planGate 状态转换")
    ap.add_argument("--doc-path", required=True, help="需求/修复文档路径")
    args = ap.parse_args()

    doc_path = Path(args.doc_path)
    if not doc_path.is_absolute():
        doc_path = ROOT / doc_path
    if not doc_path.is_file():
        print(f"[DENY] 文档不存在: {doc_path}", file=sys.stderr)
        return 2

    detail = ""

    # 前置：知识源清单校验（planner 规划时将使用这些 MCP 检索源）
    rk = subprocess.run(
        [sys.executable, str(VALIDATE_KNOWLEDGE)],
        cwd=str(ROOT),
        capture_output=True,
        text=True, encoding="utf-8", errors="replace",
    )
    if rk.returncode != 0:
        detail += (rk.stdout or "") + (rk.stderr or "")
        print("[FAIL] 知识源清单校验未通过", file=sys.stderr)

    r = subprocess.run(
        [
            sys.executable, str(VALIDATE_DOC), str(doc_path),
            "--strict", "--config", str(DOC_RULES),
        ],
        cwd=str(ROOT),
        capture_output=True,
        text=True, encoding="utf-8", errors="replace",
    )
    detail += (r.stdout or "") + (r.stderr or "")

    if r.returncode != 0:
        state = update_sentinel(lambda s: s.update(planGate="failed") or s)
        SESSIONS.mkdir(parents=True, exist_ok=True)
        FEEDBACK.write_text(
            f"# 计划门禁未通过\n\n时间：{now_iso()}\n\n```\n{detail}\n```\n",
            encoding="utf-8",
        )
        update_current_state(state)
        print("[FAIL] 计划门禁未通过，详情见 .harness/sessions/pending_plan_failure.md")
        return 1

    def _approve(s: dict) -> dict:
        # 任务预算起点：计划批准即任务开工（gate-fix-loop 据此检查时长预算）
        b = s.get("budget") or {"riskEvents": 0}
        b.setdefault("startedAt", now_iso())
        # 新任务进入在途态：上一任务的 status="completed" 必须在此重置，
        # 否则 state-injector 按 ADAPTER_SPEC "completed → 静默" 不注入状态，
        # 且所有"在途"判定（pre-tool-gate fail-closed 等）读到陈旧值
        s.update(
            planGate="approved",
            approvedAt=now_iso(),
            status="in_progress",
            completedAt=None,
            budget=b,
        )
        return s

    state = update_sentinel(_approve)
    if FEEDBACK.exists():
        FEEDBACK.unlink()
    update_current_state(state)
    print("[PASS] 计划门禁通过，planGate=approved，可进入 coding。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
