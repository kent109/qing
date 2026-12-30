#!/usr/bin/env python3

"""
finalize_task.py — 任务最终化

前置检查: reviewGate / testGate / buildGate 全部 == passed，
manualGate == approved（人工本地测试通过）。
通过则调用 archive.py 归档，并将 sentinel 标记为 completed。

教训固化（可选，不阻塞归档）：归档前若存在 sessions/lessons_draft.md
（人工测试通过后由主 Agent 提炼，格式见 specs/LESSONS.md），则追加到
specs/LESSONS.md（按 taskId 去重）、复制到归档目录、删除草稿。
"""

from __future__ import annotations

import argparse
import shutil
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from sentinel import exists as sentinel_exists, load as load_sentinel, update as update_sentinel

ROOT = Path(__file__).resolve().parents[2]
SESSIONS = ROOT / ".harness/sessions"
ARCHIVE = ROOT / ".harness/scripts/archive.py"
CURRENT_STATE = SESSIONS / "current_state.md"
LESSONS = ROOT / ".harness/specs/LESSONS.md"
LESSONS_DRAFT = SESSIONS / "lessons_draft.md"
ARCHIVE_ROOT = ROOT / ".harness/_archive"

REQUIRED_GATES = {
    "reviewGate": "passed",
    "testGate": "passed",
    "buildGate": "passed",
    "manualGate": "approved",
}


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def solidify_lessons(task_id: str) -> None:
    """把 lessons_draft.md 固化进 LESSONS.md 与归档目录。缺草稿则跳过。"""
    if not LESSONS_DRAFT.exists():
        return
    draft = LESSONS_DRAFT.read_text(encoding="utf-8").strip()
    if not draft:
        LESSONS_DRAFT.unlink()
        return

    # 幂等：LESSONS.md 已有该任务的条目则不重复追加
    existing = LESSONS.read_text(encoding="utf-8") if LESSONS.exists() else ""
    if f"## {task_id}" in existing:
        print(f"[SKIP] LESSONS.md 已含 {task_id} 条目，跳过累积")
    else:
        LESSONS.parent.mkdir(parents=True, exist_ok=True)
        with LESSONS.open("a", encoding="utf-8") as f:
            if existing:
                f.write("\n---\n\n")
            f.write(f"## {task_id} — {now_iso()[:10]}\n\n{draft}\n")
        print(f"[OK] 教训已累积到 specs/LESSONS.md")

    # 归档目录存在则放一份副本（在 archive.py 成功之后调用，此处存在即放）
    target = ARCHIVE_ROOT / task_id
    if target.is_dir():
        shutil.copyfile(LESSONS_DRAFT, target / "lessons.md")
        print(f"[OK] 教训已随任务归档: _archive/{task_id}/lessons.md")

    LESSONS_DRAFT.unlink()

    # 容量纪律：LESSONS.md 会被规划阶段全量读入，条目超限先警告提示合并
    # （不阻断交付——教训簿记不应卡住任务收尾；合并动作由主 Agent 按
    # AGENTS.md 归档交付纪律执行：合并同类项/淘汰低频条目，旧条目本质
    # 都在 _archive/*/lessons.md 中可回溯）
    if LESSONS.exists():
        count = sum(
            1 for line in LESSONS.read_text(encoding="utf-8").splitlines()
            if line.startswith("## ")
        )
        if count > 50:
            print(
                f"[WARN] LESSONS.md 已达 {count} 条（上限 50），请在下次交付前"
                "合并同类项/淘汰低频条目——规划阶段全量读入的成本随条目线性增长"
            )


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
        text=True, encoding="utf-8", errors="replace",
    )
    if r.returncode != 0:
        print(f"[FAIL] 归档失败:\n{r.stdout}\n{r.stderr}", file=sys.stderr)
        return 1

    # 归档成功后再固化教训，才能把 lessons.md 放进归档目录
    solidify_lessons(args.task_id)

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
