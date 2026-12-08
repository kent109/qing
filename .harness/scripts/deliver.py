#!/usr/bin/env python3

"""deliver.py — 极简交付编排：finalize → commit/push → deploy（步骤幂等，可重跑）"""

from __future__ import annotations

import argparse
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPTS = ROOT / ".harness/scripts"


def run(name: str, args: list[str]) -> None:
    r = subprocess.run(
        [sys.executable, str(SCRIPTS / name)] + args,
        capture_output=True,
        text=True,
    )
    if r.returncode != 0:
        print(f"[FAIL] {name}:\n{r.stdout}\n{r.stderr}", file=sys.stderr)
        sys.exit(r.returncode)
    print(f"[OK] {name}")
    if r.stdout.strip():
        print(r.stdout.strip())


def auto_message(task_id: str) -> str:
    """从归档或需求文档标题自动生成 commit message。"""
    candidates = [
        ROOT / f".harness/_archive/{task_id}/{task_id}.md",
        ROOT / f".harness/deliverables/features/{task_id}.md",
        ROOT / f".harness/deliverables/bugfixes/{task_id}.md",
    ]
    for p in candidates:
        if p.exists():
            first = p.read_text(encoding="utf-8").splitlines()[0]
            title = first.lstrip("# ").strip()
            prefix = "fix" if task_id.startswith("BUG-") else "feat"
            return f"{prefix}: {title}"
    return f"chore: deliver {task_id}"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--task-id", required=True)
    ap.add_argument("--message", help="缺省时从需求文档标题自动生成")
    ap.add_argument("--env", default="debug", choices=["debug", "production"])
    args = ap.parse_args()

    message = args.message or auto_message(args.task_id)

    # 1. 归档（finalize_task.py 内部检查三态和证据；已完成则跳过）
    run("finalize_task.py", ["--task-id", args.task_id])
    # 2. commit + push（内部检查 git 前置条件、保护分支、敏感文件）
    run("git_commit_push.py", ["--message", message, "--task-id", args.task_id])
    # 3. 按技术栈部署（内部按 changeRoots 选择命中的栈）
    run("deploy_gate.py", ["--env", args.env, "--task-id", args.task_id])

    print(f"[PASS] 交付完成: {args.task_id} (env={args.env})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
