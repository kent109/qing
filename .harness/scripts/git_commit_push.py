#!/usr/bin/env python3

"""
git_commit_push.py — 安全 commit + push

前置校验:
  1. 当前目录是 git 仓库
  2. 配置了 remote
  3. 当前分支不在保护分支列表中
  4. 工作区有变更（否则无提交内容，直接跳过 commit）
  5. 敏感文件不在待提交列表中

用法:
    python git_commit_push.py --message "feat: xxx" --task-id FEAT-...
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from sentinel import exists as sentinel_exists, update as update_sentinel

ROOT = Path(__file__).resolve().parents[2]

# 兜底集合：配置读取失败时使用（不含 develop——integration 角色允许普通推送，
# 见 policies/branch_guard.md）。事实来源是 branch_guard_config.json。
PROTECTED_BRANCHES_FALLBACK = {"main", "master", "prod", "production"}


def protected_branches() -> set:
    """保护分支 = branch_guard_config.json 中 deny.push 各角色的分支并集。
    禁止在本脚本硬编码分支名单（develop 曾因硬编码被误保护，2026-12-15）。"""
    branches = set()
    try:
        cfg = json.loads(
            (ROOT / ".harness/configs/branch_guard_config.json").read_text(encoding="utf-8")
        )
        for role in cfg.get("deny", {}).get("push", []):
            branches.update(cfg.get("roles", {}).get(role, []))
    except (OSError, ValueError, AttributeError):
        return set(PROTECTED_BRANCHES_FALLBACK)
    return branches


def branch_is_protected(branch: str, protected: set) -> bool:
    if branch in protected:
        return True
    # 通配模式（preview/* 等）：前缀匹配
    return any(p.endswith("/*") and branch.startswith(p[:-1]) for p in protected)

SECRET_PATTERNS = [
    ".env",
    ".env.*",
    "*.key",
    "*.pem",
    "credentials.json",
    "secrets.yaml",
    "id_rsa",
    "*.p12",
    "*.pfx",
]


def run(cmd: list[str], check: bool = False) -> subprocess.CompletedProcess:
    return subprocess.run(
        cmd, cwd=str(ROOT), capture_output=True, text=True, encoding="utf-8", errors="replace", check=check
    )


def deny(reason: str) -> None:
    print(f"[DENY] {reason}", file=sys.stderr)
    sys.exit(1)


def preflight() -> str:
    """返回当前分支名；任何前置校验失败直接 deny。"""
    r = run(["git", "rev-parse", "--is-inside-work-tree"])
    if r.returncode != 0:
        deny("当前目录不是 git 仓库，无法提交。")

    r = run(["git", "remote"])
    if not r.stdout.strip():
        deny("未配置 git remote，无法 push。")

    r = run(["git", "rev-parse", "--abbrev-ref", "HEAD"])
    if r.returncode != 0:
        deny("无法获取当前分支名。")
    branch = r.stdout.strip()
    if branch_is_protected(branch, protected_branches()):
        deny(
            f"当前分支 `{branch}` 是保护分支，禁止直接提交/推送。"
            f"请切换到 feature 分支，通过 PR 合并。"
        )
    return branch


def stage_files() -> list[str]:
    """git add -A 并返回暂存的文件列表。"""
    run(["git", "add", "-A"])
    r = run(["git", "diff", "--cached", "--name-only"])
    return [l.strip() for l in r.stdout.splitlines() if l.strip()]


def check_secrets(files: list[str]) -> None:
    import fnmatch

    for f in files:
        for pat in SECRET_PATTERNS:
            if fnmatch.fnmatch(Path(f).name, pat):
                deny(f"待提交文件中包含疑似敏感文件: {f}（匹配 {pat}）。")


def commit_and_push(message: str, task_id: str) -> None:
    files = stage_files()
    if not files:
        print("[SKIP] 工作区无变更，无需 commit。")
    else:
        check_secrets(files)
        r = run(["git", "commit", "-m", f"{message} [{task_id}]"])
        if r.returncode != 0:
            deny(f"git commit 失败:\n{r.stderr}")
        print(f"[OK] 已提交 {len(files)} 个文件。")

    # 注意：不要覆写 sentinel.changedFiles —— 那是任务的产品代码变更集，
    # deploy_gate 依赖它匹配部署目标；这里覆写会让部署静默 not_applicable（假绿）

    # 新分支无 upstream 时裸 git push 会失败；显式带 --set-upstream 推当前分支
    upstream = run(["git", "rev-parse", "--abbrev-ref", "--symbolic-full-name", "@{u}"])
    if upstream.returncode == 0:
        r = run(["git", "push"])
    else:
        branch = run(["git", "rev-parse", "--abbrev-ref", "HEAD"]).stdout.strip()
        r = run(["git", "push", "--set-upstream", "origin", branch])
    if r.returncode != 0:
        deny(f"git push 失败:\n{r.stderr}")
    print("[OK] 已推送到远程。")


def mark_pushed(task_id: str) -> None:
    if not sentinel_exists():
        return
    update_sentinel(lambda s: s.update(gitCommitted=True, gitPushed=True) or s)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--message", required=True)
    ap.add_argument("--task-id", required=True)
    args = ap.parse_args()

    branch = preflight()
    print(f"[INFO] 当前分支: {branch}")
    commit_and_push(args.message, args.task_id)
    mark_pushed(args.task_id)
    print(f"[PASS] commit + push 完成: {args.task_id}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
