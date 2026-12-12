#!/usr/bin/env python3

"""deliver.py — 交付编排

两种模式:
  --preview : 仅部署 debug 供人工本地测试（前置: buildGate=passed），
              不归档不提交。人工测试结论经 manual_gate.py 登记。
  缺省      : 全量交付 finalize → commit/push → deploy
              （finalize 前置: review/test/build passed + manualGate approved）
所有步骤幂等，可重跑；任一步失败即短路。
"""

from __future__ import annotations

import argparse
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPTS = ROOT / ".harness/scripts"
sys.path.insert(0, str(SCRIPTS))
from sentinel import load as load_sentinel  # noqa: E402


def run(name: str, args: list[str]) -> None:
    r = subprocess.run(
        [sys.executable, str(SCRIPTS / name)] + args,
        capture_output=True,
        text=True, encoding="utf-8", errors="replace",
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
    ap.add_argument("--preview", action="store_true",
                    help="仅部署 debug 供人工本地测试，不归档不提交")
    args = ap.parse_args()

    if args.preview:
        # preview 模式：打包必须已通过（部署消费 build-artifacts 产物），
        # 部署后人工测试，结论经 manual_gate.py 登记，再走全量 deliver
        state = load_sentinel()
        if state.get("buildGate") != "passed":
            print(
                f"[DENY] buildGate={state.get('buildGate')}，打包未通过，"
                f"无部署产物可预览。请先运行 post_task.py 完成打包。"
            )
            return 1
        run("deploy_gate.py", ["--env", args.env, "--task-id", args.task_id])
        print(
            "[NEXT] preview 部署完成（未提交）。请人工本地测试：\n"
            "  通过 → python .harness/scripts/manual_gate.py --approve\n"
            "  不通过 → python .harness/scripts/manual_gate.py --reject --note \"问题\"\n"
            "批准后重新运行 deliver.py（不带 --preview）完成归档与提交。"
        )
        return 0

    message = args.message or auto_message(args.task_id)

    # 1. 归档（finalize_task.py 内部检查四态和证据；已完成则跳过）
    run("finalize_task.py", ["--task-id", args.task_id])
    # 2. commit + push（内部检查 git 前置条件、保护分支、敏感文件）
    run("git_commit_push.py", ["--message", message, "--task-id", args.task_id])
    # 3. 按技术栈部署（内部按 changeRoots 选择命中的栈）
    run("deploy_gate.py", ["--env", args.env, "--task-id", args.task_id])

    print(f"[PASS] 交付完成: {args.task_id} (env={args.env})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
