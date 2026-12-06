#!/usr/bin/env python3

"""
pre_tool.py — shell 命令准入规则引擎

由 .opencode/plugins/pre-tool-gate/index.ts 在 bash 工具执行前调用。
读取 sandbox/policy.json 与 policies/branch_guard.md，
对命令做确定性判断，输出 JSON 决策供插件消费。

退出码: 0=allow, 1=deny, 2=ask（插件也可直接读 stdout JSON）
"""

from __future__ import annotations

import hashlib
import json
import re
import shlex
import sys
from datetime import datetime, timezone
from pathlib import Path

POLICY_PATH = Path(".harness/sandbox/policy.json")
BRANCH_GUARD_PATH = Path(".harness/policies/branch_guard.md")
AUDIT_PATH = Path("/var/tmp/harness-pre-tool/events.ndjson")


# ---------------------------------------------------------------------------
# 规则加载
# ---------------------------------------------------------------------------
def load_policy() -> dict:
    if not POLICY_PATH.exists():
        return {}
    return json.loads(POLICY_PATH.read_text(encoding="utf-8"))


def load_branch_guard() -> dict:
    if not BRANCH_GUARD_PATH.exists():
        return {}
    text = BRANCH_GUARD_PATH.read_text(encoding="utf-8")
    m = re.search(r"```json\s+branch-guard-config\s*\n(.*?)```", text, re.DOTALL)
    if not m:
        return {}
    try:
        return json.loads(m.group(1))
    except json.JSONDecodeError:
        return {}


# ---------------------------------------------------------------------------
# 命令解析
# ---------------------------------------------------------------------------
def split_pipeline(command: str) -> list[str]:
    """把 'a && b | c; d' 拆成独立命令段，忽略引号内的分隔符。"""
    segments, buf, quote = [], [], None
    i = 0
    while i < len(command):
        ch = command[i]
        if quote:
            if ch == quote:
                quote = None
            buf.append(ch)
        elif ch in ("'", '"'):
            quote = ch
            buf.append(ch)
        elif command[i : i + 2] in ("&&", "||"):
            segments.append("".join(buf).strip())
            buf = []
            i += 1
        elif ch in ("|", ";", "\n"):
            segments.append("".join(buf).strip())
            buf = []
        else:
            buf.append(ch)
        i += 1
    if buf:
        segments.append("".join(buf).strip())
    return [s for s in segments if s]


def tokenize(segment: str) -> list[str]:
    """用 shlex 切词；失败时退回简单 split（引号不闭合等异常命令）。"""
    try:
        return shlex.split(segment, posix=True)
    except ValueError:
        return segment.split()


def extract_redirect_targets(segment: str) -> list[str]:
    """提取 > / >> / 2> 等重定向目标（写操作的关键信号）。"""
    return re.findall(r"(?:^|\s)\d?>>?\s*([^\s;|&]+)", segment)


def is_write_like(cmd_name: str, args: list[str]) -> list[str]:
    """粗略识别命令的写目标路径（用于 denyWrite 检查）。"""
    targets = []
    if cmd_name in ("touch", "mkdir", "rm", "cp", "mv", "tee", "dd"):
        targets.extend(a for a in args if not a.startswith("-"))
    if cmd_name in ("git",) and args[:1] in (["reset"], ["checkout"]):
        targets.extend(a for a in args[1:] if not a.startswith("-"))
    return targets


# ---------------------------------------------------------------------------
# 判定逻辑
# ---------------------------------------------------------------------------
def match_deny_binary(cmd_name: str, policy: dict) -> str | None:
    denied = (policy.get("binaries") or {}).get("deny", [])
    if cmd_name in denied:
        return f"命令 {cmd_name} 在沙箱二进制黑名单中"
    return None


def match_deny_write(paths: list[str], policy: dict) -> str | None:
    deny_patterns = (policy.get("filesystem") or {}).get("denyWrite", [])
    for p in paths:
        for pat in deny_patterns:
            if _glob_match(p, pat):
                return f"写入目标 {p} 命中 denyWrite 规则 {pat}"
    return None


def _glob_match(path: str, pattern: str) -> bool:
    """简化版 glob：支持 ** 和 *，大小写敏感。"""
    import fnmatch

    if pattern.startswith("**/"):
        return fnmatch.fnmatch(path, pattern[3:]) or fnmatch.fnmatch(path, pattern)
    return fnmatch.fnmatch(path, pattern)


def check_git_operation(tokens: list[str], guard: dict) -> tuple[str, str] | None:
    """
    返回 (decision, reason) 或 None。
    解析 git 子命令与 refspec，对照 roles 决策表。
    """
    if not tokens or tokens[0] != "git":
        return None
    args = tokens[1:]
    if not args:
        return None

    sub = args[0]
    roles = guard.get("roles", {})
    deny_cfg = guard.get("deny", {})

    def role_of(ref: str) -> str | None:
        for role, patterns in roles.items():
            for pat in patterns:
                if _glob_match(ref, pat):
                    return role
        return None

    if sub == "push":
        force = any(a in ("--force", "-f", "--force-with-lease") for a in args)
        refspec = next((a for a in args[1:] if ":" in a or not a.startswith("-")), "")
        target_ref = refspec.split(":")[-1] if ":" in refspec else refspec
        role = role_of(target_ref) if target_ref else None
        if role and (force and role in deny_cfg.get("forcePush", [])):
            return ("deny", f"git push --force 到受保护分支 {target_ref} (role={role})")
        if role and role in deny_cfg.get("push", []):
            return ("deny", f"git push 到受保护分支 {target_ref} (role={role})")
        if role:
            return ("ask", f"git push 到受保护分支 {target_ref}，需人工确认")
        return ("allow", "git push 到非保护分支")

    if sub == "reset" and "--hard" in args:
        return ("ask", "git reset --hard 可能丢失未提交变更，需人工确认")

    if sub == "branch" and any(a in ("-D", "-d", "--delete") for a in args):
        ref = next((a for a in args[1:] if not a.startswith("-")), "")
        role = role_of(ref) if ref else None
        if role and role in deny_cfg.get("deleteBranch", []):
            return ("deny", f"删除受保护分支 {ref} (role={role})")
        return ("allow", "删除非保护分支")

    if sub == "clean" and any(a in ("-fdx", "-fd", "-x") for a in args):
        return ("ask", "git clean 会删除未跟踪文件，需人工确认")

    return None

# 循环检测：简单内存存储，记录同一命令在同一 cwd 下的执行次数，超过阈值则判定为循环
COMMAND_HISTORY = {}  # 简单内存存储，会话级
LOOP_THRESHOLD = 3     # 同一命令重复 3 次即判定为循环

def detect_loop(command: str, cwd: str) -> bool:
    # 使用 cwd + command 的哈希作为唯一标识
    key = hashlib.sha256(f"{cwd}::{command}".encode()).hexdigest()
    count = COMMAND_HISTORY.get(key, 0) + 1
    COMMAND_HISTORY[key] = count
    return count >= LOOP_THRESHOLD

def decide(command: str, policy: dict, guard: dict) -> tuple[str, list[str]]:
    reasons: list[str] = []
    decision = "allow"

    if detect_loop(command, str(Path.cwd())):
        return "deny", [f"检测到循环模式：命令 '{command[:50]}...' 在近期已重复执行 {LOOP_THRESHOLD} 次，疑似陷入无效循环，已阻断。"]

    for segment in split_pipeline(command):
        tokens = tokenize(segment)
        if not tokens:
            continue
        cmd_name = tokens[0]

        # 1. 二进制黑名单
        r = match_deny_binary(cmd_name, policy)
        if r:
            return "deny", [r]

        # 2. denyWrite 路径
        redirects = extract_redirect_targets(segment)
        write_targets = redirects + is_write_like(cmd_name, tokens[1:])
        r = match_deny_write(write_targets, policy)
        if r:
            return "deny", [r]

        # 3. git 分支保护
        g = check_git_operation(tokens, guard)
        if g:
            g_decision, g_reason = g
            if g_decision == "deny":
                return "deny", [g_reason]
            if g_decision == "ask" and decision == "allow":
                decision, reasons = "ask", reasons + [g_reason]

    return decision, reasons


# ---------------------------------------------------------------------------
# 审计与输出
# ---------------------------------------------------------------------------
def audit(command: str, decision: str, reasons: list[str]) -> None:
    AUDIT_PATH.parent.mkdir(parents=True, exist_ok=True)
    record = {
        "ts": datetime.now(timezone.utc).isoformat(),
        "command": command,
        "decision": decision,
        "reasons": reasons,
        "cwd": str(Path.cwd()),
    }
    with AUDIT_PATH.open("a", encoding="utf-8") as f:
        f.write(json.dumps(record, ensure_ascii=False) + "\n")


def main() -> int:
    command = sys.argv[1] if len(sys.argv) > 1 else ""
    if not command.strip():
        print(json.dumps({"decision": "allow", "reasons": []}))
        return 0

    policy, guard = load_policy(), load_branch_guard()
    decision, reasons = decide(command, policy, guard)
    audit(command, decision, reasons)
    print(json.dumps({"decision": decision, "reasons": reasons}, ensure_ascii=False))
    return {"allow": 0, "deny": 1, "ask": 2}[decision]


if __name__ == "__main__":
    sys.exit(main())
