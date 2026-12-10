#!/usr/bin/env python3

"""
finalize_task.py — 任务最终化

前置检查: reviewGate / testGate / buildGate 全部 == passed，
manualGate == approved（人工本地测试通过）。
通过则调用 archive.py 归档，并将 sentinel 标记为 completed。
"""

from __future__ import annotations

import argparse
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from sentinel import exists as sentinel_exists, load as load_sentinel, update as update_sentinel

ROOT = Path(__file__).resolve().parents[2]
SESSIONS = ROOT / ".harness/sessions"
ARCHIVE = ROOT / ".harness/scripts/archive.py"
CURRENT_STATE = SESSIONS / "current_state.md"

REQUIRED_GATES = {
    "reviewGate": "passed",
    "testGate": "passed",
    "buildGate": "passed",
    "manualGate": "approved",
}


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--task-id", required=True)
    args = ap.parse_args()

    if not sentinel_exists():
        print("[DENY] sentinel-state.json 不存在", file=sys.stderr)
        return 1
    sentinel = load_sentinel()

    if sentinel.get("status") == "completed":
        print(f"[SKIP] 任务 {args.task_id} 已完成归档，跳过。")
        return 0

    pending = [
        g for g, expected in REQUIRED_GATES.items()
        if sentinel.get(g) != expected
    ]
    if pending:
        print(f"[DENY] 以下门禁未通过，不允许归档: {pending}", file=sys.stderr)
        return 1

    r = subprocess.run(
        [sys.executable, str(ARCHIVE), "--task-id", args.task_id],
        capture_output=True,
        text=True,
    )
    if r.returncode != 0:
        print(f"[FAIL] 归档失败:\n{r.stdout}\n{r.stderr}", file=sys.stderr)
        return 1

    sentinel = update_sentinel(
        lambda s: s.update(status="completed", completedAt=now_iso()) or s
    )

    CURRENT_STATE.write_text(
        f"# 当前状态\n\n- 任务：`{args.task_id}`\n- 阶段：**completed**\n"
        f"- 归档：`.harness/_archive/{args.task_id}/`\n- 完成时间：{sentinel['completedAt']}\n",
        encoding="utf-8",
    )
    print(f"[PASS] 任务已归档并标记完成: {args.task_id}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
