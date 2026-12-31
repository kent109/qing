#!/usr/bin/env python3

"""
git_commit_push.py — 安全 commit + push（白名单暂存）

前置校验:
  1. 当前目录是 git 仓库
  2. 配置了 remote
  3. 当前分支不在保护分支列表中
  4. 标准流程：sentinel.changedFiles 已登记（提交范围的唯一事实来源，缺失即拒绝）
     quick 模式：--files 显式文件清单 + --verified（用户已明确验证通过）
  5. 敏感文件不在待提交列表中

提交范围（铁律）：只提交任务自身产物——
  a. 标准流程：sentinel.changedFiles（任务的产品代码变更集）+ 任务流程产物
     （deliverables/<taskId>.md、_archive/ 归档产物、specs/LESSONS.md）
  b. quick 模式：--files 给出的精确文件清单（禁止全量/通配）
工作区中非任务改动（其他在途任务、本地临时文件）一律留在工作区，
暂存后出现白名单外文件立即 deny（fail-closed）。

用法:
    python .harness/scripts/git_commit_push.py --message "feat: xxx" --task-id FEAT-...
    python .harness/scripts/git_commit_push.py --message "fix: xxx" --files <file1> <file2> --verified
（quick 模式不要直接跑 git add/commit/push：未豁免的命令会进 Docker 沙箱并在 Windows 失败。）
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from datetime import datetime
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


def preflight(quick: bool, explicit: bool, verified: bool) -> str:
    """返回当前分支名；任何前置校验失败直接 deny。"""
    if quick and not explicit:
        deny(
            "quick 模式生效中：本脚本按 sentinel 任务白名单提交，与 quick 的"
            "显式清单提交语义不匹配。请传 --files <明确文件清单> --verified "
            "（不要直接跑 git add/commit/push：会进入 Docker 沙箱而失败）。"
        )
    if quick and not verified:
        deny("quick 模式提交需用户明确验证通过后加 --verified，禁止绕过人工验证。")
    if explicit and not quick:
        deny("--files 显式清单提交仅允许 quick 模式；标准流程走 sentinel.changedFiles 白名单。")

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


def load_changed_files() -> list[str]:
    """sentinel.changedFiles —— 任务产品代码变更集（唯一事实来源）。
    不做任何 git diff 回退：回退等于把非任务改动卷进提交，正是本脚本要防的。"""
    sentinel_path = ROOT / ".harness/sessions/sentinel-state.json"
    if not sentinel_path.exists():
        deny("sentinel 不存在，无法确定任务变更集，拒绝提交（quick 模式请手动按清单提交）。")
    try:
        s = json.loads(sentinel_path.read_text(encoding="utf-8"))
    except ValueError:
        deny("sentinel-state.json 无法解析，拒绝提交。")
    v = s.get("changedFiles")
    if isinstance(v, list):
        raw = [str(x) for x in v if str(x).strip()]
    elif isinstance(v, str) and v.strip():
        raw = [v.strip()]
        if raw[0].startswith("["):
            try:
                raw = [str(x) for x in json.loads(raw[0])]
            except json.JSONDecodeError:
                pass
    else:
        raw = []
    if not raw:
        deny(
            "sentinel.changedFiles 未登记任务变更集，拒绝提交。\n"
            "提交范围必须是显式声明的清单（防止卷入工作区非任务改动）；"
            "请先由 coder/planner 阶段登记 changedFiles 再交付。"
        )
    return [f.strip().replace("\\", "/").lstrip("/") for f in raw if f.strip()]


FORBIDDEN_EXPLICIT_PREFIXES = (".harness/", ".opencode/", "key/")


def explicit_allow_rules(files: list[str]) -> tuple[set, list[str]]:
    """quick 模式显式清单：精确路径、禁止全量/通配与框架文件。"""
    if not files:
        deny("--files 不能为空：quick 模式必须给出明确文件清单。")
    exact: set[str] = set()
    for raw in files:
        f = raw.strip().replace("\\", "/").lstrip("/")
        if (
            not f
            or f.startswith("-")
            or any(c in f for c in "*?")
            or ".." in f.split("/")
            or f.startswith(FORBIDDEN_EXPLICIT_PREFIXES)
            or f in ("opencode.json", "AGENTS.md")
        ):
            deny(f"非法文件清单项（仅允许明确业务文件路径，禁止全量/通配/框架文件）: {raw}")
        exact.add(f)
    return exact, []


def build_allow_rules(task_id: str, explicit_files: list[str] | None = None) -> tuple[set, list[str]]:
    """返回 (精确文件白名单, 前缀白名单)。流程产物按需存在才入清单。"""
    if explicit_files is not None:
        return explicit_allow_rules(explicit_files)
    exact = set(load_changed_files())
    for sub in ("features", "bugfixes"):
        p = ROOT / f".harness/deliverables/{sub}/{task_id}.md"
        if p.exists():
            exact.add(str(p.relative_to(ROOT)).replace("\\", "/"))
    lessons = ROOT / ".harness/specs/LESSONS.md"
    if lessons.exists():
        exact.add(str(lessons.relative_to(ROOT)).replace("\\", "/"))
    # 归档产物：finalize_task 在 commit 前刚写入 _archive/（含本任务目录），
    # 新增文件必然来自本次 finalize，按前缀放行
    return exact, [".harness/_archive/"]


def stage_and_verify(exact: set, prefixes: list[str]) -> list[str]:
    """清空暂存区后按白名单逐文件 add，再 fail-closed 校验暂存集。"""
    # 清掉历史残留的暂存（此前 add -A 时代可能留下半暂存状态）；不动工作区
    run(["git", "reset"])
    staged_skipped: list[str] = []
    for f in sorted(exact):
        r = run(["git", "add", "--", f])
        if r.returncode != 0:
            if not (ROOT / f).exists():
                # changedFiles 里登记、磁盘上已不存在的路径：若是被任务删除的
                # 既有文件，上面 add 已暂存其删除；add 失败说明它从未被跟踪，
                # 无删除可暂存，跳过即可
                staged_skipped.append(f)
                continue
            deny(f"git add 失败: {f}\n{r.stderr}")

    r = run(["git", "diff", "--cached", "--name-only"])
    staged = [l.strip() for l in r.stdout.splitlines() if l.strip()]
    if staged_skipped:
        print(f"[INFO] 跳过 {len(staged_skipped)} 个不存在且未被跟踪的路径: {staged_skipped}")

    bad = [
        f for f in staged
        if f not in exact and not any(f.startswith(p) for p in prefixes)
    ]
    if bad:
        deny(
            "暂存区出现任务白名单外的文件（fail-closed），请检查后重新交付:\n"
            + "\n".join(bad)
        )
    return staged


def uncommitted_leftovers() -> list[str]:
    """提交后仍留在工作区的变更（应全部是非任务改动）。"""
    r = run(["git", "status", "--porcelain"])
    return [l for l in r.stdout.splitlines() if l.strip()]


def check_secrets(files: list[str]) -> None:
    import fnmatch

    for f in files:
        for pat in SECRET_PATTERNS:
            if fnmatch.fnmatch(Path(f).name, pat):
                deny(f"待提交文件中包含疑似敏感文件: {f}（匹配 {pat}）。")


def commit_and_push(message: str, task_id: str, explicit_files: list[str] | None = None) -> None:
    exact, prefixes = build_allow_rules(task_id, explicit_files)
    files = stage_and_verify(exact, prefixes)
    scope = "显式清单" if explicit_files is not None else "任务变更集+流程产物"
    if not files:
        print("[SKIP] 白名单范围内无变更，无需 commit。")
    else:
        check_secrets(files)
        r = run(["git", "commit", "-m", f"{message} [{task_id}]"])
        if r.returncode != 0:
            deny(f"git commit 失败:\n{r.stderr}")
        print(f"[OK] 已提交 {len(files)} 个文件（范围={scope}）。")

    leftovers = uncommitted_leftovers()
    if leftovers:
        print(
            f"[INFO] 以下 {len(leftovers)} 个变更留在工作区、未随任务提交"
            "（应为非本任务改动，请自行处理）:"
        )
        for l in leftovers[:30]:
            print(f"  {l}")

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
    ap.add_argument("--task-id", default="", help="标准流程必填；quick 模式可省略")
    ap.add_argument("--files", nargs="+", default=None, help="quick 模式显式文件清单（禁止全量/通配）")
    ap.add_argument("--verified", action="store_true", help="用户已明确验证通过（quick 模式必需）")
    args = ap.parse_args()

    quick = (ROOT / ".harness/sessions/quick-mode.flag").exists()
    if not args.task_id:
        if not quick:
            deny("标准流程必须提供 --task-id。")
        args.task_id = "QUICK-" + datetime.now().strftime("%Y%m%d-%H%M%S")

    branch = preflight(quick, args.files is not None, args.verified)
    print(f"[INFO] 当前分支: {branch}")
    commit_and_push(args.message, args.task_id, args.files)
    mark_pushed(args.task_id)
    print(f"[PASS] commit + push 完成: {args.task_id}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
