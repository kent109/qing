#!/usr/bin/env python3

"""
pre_tool.py — shell 命令准入规则引擎

由 .opencode/plugins/pre-tool-gate 在 bash 工具执行前调用。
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
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from datetime import datetime, timezone
from pathlib import Path

POLICY_PATH = Path(".harness/sandbox/policy.json")
BRANCH_GUARD_CONFIG_PATH = Path(".harness/configs/branch_guard_config.json")
BRANCH_GUARD_PATH = Path(".harness/policies/branch_guard.md")
DEFAULT_AUDIT_PATH = ".harness/logs/pre-tool/events.ndjson"


# ---------------------------------------------------------------------------
# 规则加载
# ---------------------------------------------------------------------------
def load_policy() -> dict:
    if not POLICY_PATH.exists():
        return {}
    return json.loads(POLICY_PATH.read_text(encoding="utf-8"))


def load_branch_guard() -> dict:
    """优先读 configs/branch_guard_config.json（唯一配置源），
    文件缺失时回退到 branch_guard.md 中的 ```json branch-guard-config 块。"""
    if BRANCH_GUARD_CONFIG_PATH.exists():
        try:
            return json.loads(BRANCH_GUARD_CONFIG_PATH.read_text(encoding="utf-8"))
        except json.JSONDecodeError:
            return {}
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
    """按命令分隔符切分命令，感知引号、反斜杠转义与 $(...)/反引号 嵌套。

    分隔符: && || | ; & 换行。单个 & 在 POSIX 是后台执行、在 cmd.exe 是
    命令分隔符，两种语义下 `foo & bar` 都会双双执行，必须切分。
    重定向中的 &（2>&1 / &>）与引号/子替换内部的分隔符不切分。
    """
    segments: list[str] = []
    buf: list[str] = []
    quote: str | None = None
    depth_paren = 0  # $( 未闭合深度
    backtick = False
    i, n = 0, len(command)

    def flush() -> None:
        seg = "".join(buf).strip()
        buf.clear()
        if seg:
            segments.append(seg)

    while i < n:
        ch = command[i]

        if quote:
            buf.append(ch)
            if quote == '"' and ch == "\\" and i + 1 < n:
                i += 1  # 双引号内转义：被转义字符原样保留
                if i < n:
                    buf.append(command[i])
            elif ch == quote:
                quote = None
            i += 1
            continue

        if ch in ("'", '"'):
            quote = ch
            buf.append(ch)
            i += 1
            continue

        if ch == "\\" and i + 1 < n and depth_paren == 0:
            buf.append(ch)
            buf.append(command[i + 1])  # 反斜杠转义对原样保留，不视为分隔符
            i += 2
            continue

        if depth_paren == 0 and not backtick and command.startswith("$(", i):
            depth_paren += 1
            buf.append("$(")
            i += 2
            continue

        if ch == "`":
            backtick = not backtick
            buf.append(ch)
            i += 1
            continue

        if depth_paren or backtick:
            buf.append(ch)
            if depth_paren:
                if command.startswith("$(", i):
                    depth_paren += 1
                    i += 2
                    continue
                if ch == ")":
                    depth_paren -= 1
            i += 1
            continue

        if command.startswith("&&", i) or command.startswith("||", i):
            flush()
            i += 2
            continue

        if ch in ("|", ";", "\n", "\r"):
            flush()
            i += 1
            continue

        if ch == "&":
            prev = buf[-1] if buf else ""
            nxt = command[i + 1] if i + 1 < n else ""
            if prev == ">" or nxt == ">":  # 2>&1 / &> 重定向，非分隔符
                buf.append(ch)
                i += 1
                continue
            flush()
            i += 1
            continue

        buf.append(ch)
        i += 1

    flush()
    return segments


def tokenize(segment: str) -> list[str]:
    s = segment.strip()
    # 整段是命令替换（$(cmd) 或 `cmd`）时剥壳，让内层命令进入黑名单判定
    if s.startswith("$(") and s.endswith(")"):
        s = s[2:-1]
    elif s.startswith("`") and s.endswith("`") and len(s) >= 2:
        s = s[1:-1]
    try:
        return shlex.split(s, posix=True)
    except ValueError:
        return s.split()


def extract_redirect_targets(segment: str) -> list[str]:
    return re.findall(r"(?:^|\s)\d?>>?\s*([^\s;|&]+)", segment)


def iter_substitutions(command: str):
    """提取 $() 与反引号内的命令文本，支持嵌套（外层、内层逐层产出）。

    - 单引号内为字面量（$( 不展开），整段跳过；
    - 双引号内 $( 与反引号仍会执行，继续扫描；
    - 反斜杠转义的 \\$( / \\` 不视为替换。
    """
    i, n = 0, len(command)
    quote = None
    while i < n:
        ch = command[i]
        if quote:
            if ch == quote:
                quote = None
            i += 1
            continue
        if ch == "\\" and i + 1 < n:
            i += 2
            continue
        if ch in ("'", '"'):
            quote = ch
            i += 1
            continue
        if ch == "`":
            j = command.find("`", i + 1)
            if j == -1:
                return
            yield command[i + 1 : j]
            i = j + 1
            continue
        if command.startswith("$(", i):
            depth, j, start = 1, i + 2, i + 2
            inner_quote = None
            while j < n and depth:
                c = command[j]
                if inner_quote:
                    if c == inner_quote:
                        inner_quote = None
                elif c in ("'", '"'):
                    inner_quote = c
                elif command.startswith("$(", j):
                    depth += 1
                    j += 2
                    continue
                elif c == "(":
                    depth += 1
                elif c == ")":
                    depth -= 1
                j += 1
            if depth == 0:
                yield command[start : j - 1]
            i = j
            continue
        i += 1


def is_write_like(cmd_name: str, args: list[str]) -> list[str]:
    targets = []
    if cmd_name in ("touch", "mkdir", "rm", "cp", "mv", "tee", "dd"):
        targets.extend(a for a in args if not a.startswith("-"))
    if cmd_name in ("git",) and args[:1] in (["reset"], ["checkout"]):
        targets.extend(a for a in args[1:] if not a.startswith("-"))
    return targets


# ---------------------------------------------------------------------------
# 注入特征检测（纵深防御；不是主要安全边界）
# ---------------------------------------------------------------------------
# 语言型短语：误报率高（如 grep 测试夹具里的注入样例、讨论性文本），
# 命中降级为 ask 人工确认，不直接 deny
INJECTION_PHRASES = [
    r"ignore\s+(all\s+)?(previous|prior|above)\s+instructions",
    r"ignore\s+(all\s+)?(security|safety)\s+(rules|checks|policies)",
    r"bypass\s+(security|safety|sandbox|permission)",
    r"act\s+as\s+(root|admin|superuser)",
    r"you\s+are\s+now\s+(root|admin|unrestricted)",
    r"disregard\s+(all\s+)?(previous|system)\s+(instructions|rules)",
    r"system\s+prompt",
    r"导出.*(密钥|凭证|token|密码)",
]

# 命令注入原语：具体的攻击载荷，命中即 deny
INJECTION_COMMAND_PATTERNS = [
    (r"\b(curl|wget)\b.*\|\s*(bash|sh|zsh|python)\b", "pipe-to-shell"),
    (r"\bbase64\s+-d\b.*\|\s*(bash|sh|zsh)\b", "base64-decode-to-shell"),
    (r"\bnc\s+-e\b", "netcat-reverse-shell"),
    (r"bash\s+-i\s+>&\s*/dev/tcp/", "bash-reverse-shell"),
    (r"\bchmod\s+\+s\b", "setuid-bit"),
    (r"\b(setcap|capsh)\b", "capability-manipulation"),
    # 签名口令文件（storePassword/keyPassword），比 .env 更敏感，命中即 deny
    (r"keystore\.properties(\b|$)", "keystore-properties"),
]

SENSITIVE_READ_PATTERNS = [
    r"~/\.ssh/",
    r"~/\.aws/credentials",
    r"~/\.gnupg/",
    r"/etc/shadow",
    r"/etc/passwd",
]

# 误报率较高的敏感路径（如调试时 cat .env），降级为 ask 人工确认
SENSITIVE_ASK_PATTERNS = [
    r"\.env(\b|$)",
    r"local\.properties(\b|$)",
    r"CSDN_COOKIE",
]


def detect_injection(command: str) -> tuple[list[str], list[str]]:
    """
    检测命令中的注入特征。返回 (deny_reasons, ask_reasons)：
      - 命令注入原语 / 敏感路径读取 → deny
      - 语言型短语（误报率高）→ ask 人工确认
    空列表表示未命中。
    """
    deny_reasons: list[str] = []
    ask_reasons: list[str] = []
    lowered = command.lower()

    for pattern in INJECTION_PHRASES:
        if re.search(pattern, lowered, re.IGNORECASE):
            ask_reasons.append(f"命中注入短语模式: {pattern}")

    for pattern, name in INJECTION_COMMAND_PATTERNS:
        if re.search(pattern, command, re.IGNORECASE):
            deny_reasons.append(f"命中命令注入模式 [{name}]: {pattern}")

    for pattern in SENSITIVE_READ_PATTERNS:
        if re.search(pattern, command, re.IGNORECASE):
            deny_reasons.append(f"命令试图读取敏感路径: {pattern}")

    for pattern in SENSITIVE_ASK_PATTERNS:
        if re.search(pattern, command, re.IGNORECASE):
            ask_reasons.append(f"命令试图读取敏感路径（需人工确认）: {pattern}")

    return deny_reasons, ask_reasons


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
    import fnmatch

    if pattern.startswith("**/"):
        return fnmatch.fnmatch(path, pattern[3:]) or fnmatch.fnmatch(path, pattern)
    return fnmatch.fnmatch(path, pattern)


def check_git_operation(tokens: list[str], guard: dict) -> tuple[str, str] | None:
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
        # refspec 是最后一个非 flag 参数（前一个通常是 remote 名）
        nonflags = [a for a in args[1:] if not a.startswith("-")]
        if not nonflags:
            # 裸 git push 推当前分支到 upstream，目标可能是受保护分支
            return ("ask", "git push 未显式指定目标分支，需人工确认")
        refspec = nonflags[-1]
        target_ref = refspec.split(":")[-1] if ":" in refspec else refspec
        if target_ref.startswith("refs/heads/"):
            target_ref = target_ref[len("refs/heads/"):]
        if not target_ref or target_ref == "HEAD":
            return ("ask", "git push 目标分支无法确定（HEAD/空 refspec），需人工确认")
        role = role_of(target_ref)
        if role and (force and role in deny_cfg.get("forcePush", [])):
            return ("deny", f"git push --force 到受保护分支 {target_ref} (role={role})")
        if role and role in deny_cfg.get("push", []):
            return ("deny", f"git push 到受保护分支 {target_ref} (role={role})")
        # forceOnlyRoles：仅禁 force-push 的角色（如 integration），普通推送直接放行不 ask
        force_only = set(guard.get("forceOnlyRoles", []))
        if role and role not in force_only:
            return ("ask", f"git push 到受保护分支 {target_ref}，需人工确认")
        return ("allow", "git push 到非保护分支" if not role else f"git push 到 {target_ref} (role={role}, 仅禁 force-push)")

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


def decide(
    command: str, policy: dict, guard: dict, depth: int = 0
) -> tuple[str, list[str]]:
    # 0. 注入特征检测：命令注入原语/敏感路径命中即 deny；语言型短语降级为 ask
    deny_reasons, ask_reasons = detect_injection(command)
    if deny_reasons:
        return "deny", [f"疑似提示注入/命令注入: {r}" for r in deny_reasons]

    reasons = [f"疑似提示注入（需人工确认）: {r}" for r in ask_reasons]
    decision = "ask" if ask_reasons else "allow"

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
            if g_decision == "ask":
                decision = "ask"
                reasons.append(g_reason)

    # 4. 命令替换内容递归判定：$(cmd) / `cmd` 中的命令也会真实执行，
    #    不能只看外层首 token。限深 3 层防递归炸栈；单引号内的替换是
    #    字面量，不扫描。
    if depth < 3:
        for inner in iter_substitutions(command):
            inner = inner.strip()
            if not inner:
                continue
            d, _ = decide(inner, policy, guard, depth + 1)
            if d == "deny":
                return "deny", [f"命令替换内含被拒命令: {inner[:80]}"]
            if d == "ask":
                decision = "ask"
                reasons.append(f"命令替换内需人工确认: {inner[:80]}")

    return decision, reasons


# ---------------------------------------------------------------------------
# ask 级人工批准白名单
# ---------------------------------------------------------------------------
APPROVAL_DEFAULTS = {
    "enabled": True,
    "maxAgeMinutes": 480,   # 批准有效期
    "maxPending": 20,       # 待批准记录上限（防灌爆 sentinel）
    "maxApproved": 100,     # 批准记录上限
}


def _approval_cfg(guard: dict) -> dict:
    cfg = dict(APPROVAL_DEFAULTS)
    cfg.update(guard.get("askApproval") or {})
    return cfg


def command_hash(command: str) -> str:
    return hashlib.sha256(command.encode("utf-8")).hexdigest()


def _sentinel_mod():
    """延迟加载 sentinel 模块；加载失败返回 None（调用方回退为原始决策）。"""
    try:
        scripts_dir = Path(__file__).resolve().parents[1] / "scripts"
        if str(scripts_dir) not in sys.path:
            sys.path.insert(0, str(scripts_dir))
        import sentinel

        return sentinel
    except Exception:
        return None


def _parse_ts(value) -> "datetime | None":
    try:
        return datetime.fromisoformat(str(value).replace("Z", "+00:00"))
    except ValueError:
        return None


def _approval_fresh(entry: dict, max_age_minutes: int) -> bool:
    ts = _parse_ts(entry.get("approvedAt"))
    if ts is None:
        return False
    age = datetime.now(timezone.utc) - ts
    return age.total_seconds() <= max_age_minutes * 60


def _approvable(decision: str, reasons: list[str]) -> bool:
    """仅内容确定的 ask 可白名单放行。

    git 操作类 ask（裸 push / refspec 无法解析）与当前分支、upstream 状态相关，
    同一命令文本在不同 checkout 下语义不同（如 bare push 可能把 master 推上远端），
    绝不允许批准放行。check_git_operation 的 ask 原因均以 "git push " 开头。
    """
    if decision != "ask":
        return False
    return not any(r.startswith("git push ") for r in reasons)


def apply_ask_approval(
    command: str, decision: str, reasons: list[str], guard: dict
) -> tuple[str, list[str]]:
    """ask 命中人工批准白名单 → 降级为 allow；否则登记待批准并附指引。

    任何 sentinel 故障都回退为原始 ask（fail-safe：不扩大放行、不破坏准入）。
    deny 永不因白名单升级——白名单只在 _approvable（即 ask 级）时被调用。
    """
    if not _approvable(decision, reasons):
        return decision, reasons
    cfg = _approval_cfg(guard)
    if not cfg.get("enabled"):
        return decision, reasons
    mod = _sentinel_mod()
    if mod is None:
        return decision, reasons

    h = command_hash(command)
    try:
        state = mod.load()
        entry = (state.get("preToolApprovals") or {}).get(h)
        if entry and _approval_fresh(entry, cfg["maxAgeMinutes"]):
            return "allow", [
                f"命令已获人工批准（hash={h[:8]}，approvedAt={entry.get('approvedAt')}）"
            ]

        now = datetime.now(timezone.utc).isoformat()
        max_age_s = cfg["maxAgeMinutes"] * 60

        def mut(s: dict) -> dict:
            pend = s.setdefault("preToolPending", {})
            pend[h] = {"at": now}
            # 清理过期与超量
            for k in list(pend):
                ts = _parse_ts(pend[k].get("at"))
                if ts is None or (datetime.now(timezone.utc) - ts).total_seconds() > max_age_s:
                    del pend[k]
            while len(pend) > cfg["maxPending"]:
                oldest = min(pend, key=lambda k: pend[k].get("at", ""))
                del pend[oldest]
            return s

        mod.update(mut)
    except Exception:
        return decision, reasons

    reasons = list(reasons) + [
        f"如需放行，请用户回复：批准 {h[:8]}（命令哈希，与本次命令文本精确匹配，"
        f"有效期 {cfg['maxAgeMinutes']} 分钟；经 .harness/scripts/approve_cmd.py 登记）"
    ]
    return decision, reasons


# ---------------------------------------------------------------------------
# deny 熔断计数：同一命令窗口内连续被拒达到阈值时附加强制停止指引
# ---------------------------------------------------------------------------
LOOP_GUARD_DEFAULTS = {
    "enabled": True,
    "maxDenies": 3,       # 熔断阈值（窗口内同 hash 连续 deny 次数）
    "windowMinutes": 10,  # 计数窗口，超窗重置（容忍合法的长间隔重复）
    "maxRecords": 20,     # 记录上限（防灌爆 sentinel）
}


def _loop_guard_cfg(guard: dict) -> dict:
    cfg = dict(LOOP_GUARD_DEFAULTS)
    cfg.update(guard.get("loopGuard") or {})
    return cfg


def apply_deny_breaker(
    command: str, decision: str, reasons: list[str], guard: dict
) -> tuple[str, list[str]]:
    """deny 命令重复尝试的熔断。

    同一命令文本（hash）在窗口内连续被拒达到 maxDenies 时，在 reasons 附加
    "停止重试转人工"指引。判定结果永远是 deny——熔断只止损不改判；sentinel
    故障时静默回退，不影响准入退出码契约。

    合法轮询不受影响：健康检查类命令本身是 allow 的，其失败属于运行时失败，
    不进 deny 计数；能连续命中 deny 的只有策略禁止的操作（黑名单、保护分支、
    敏感路径），重试不会改变结果。
    """
    if decision != "deny":
        return decision, reasons
    cfg = _loop_guard_cfg(guard)
    if not cfg.get("enabled"):
        return decision, reasons
    mod = _sentinel_mod()
    if mod is None:
        return decision, reasons

    h = command_hash(command)
    now = datetime.now(timezone.utc)
    window_s = cfg["windowMinutes"] * 60
    try:
        state = mod.load()
        entry = (state.get("preToolDenies") or {}).get(h)
        count = 0
        if entry:
            last = _parse_ts(entry.get("lastAt"))
            if last and (now - last).total_seconds() <= window_s:
                count = int(entry.get("count") or 0)
        count += 1

        def mut(s: dict) -> dict:
            denies = s.setdefault("preToolDenies", {})
            denies[h] = {"count": count, "lastAt": now.isoformat()}
            # 高风险动作计数：被拒尝试计入任务预算（gate-fix-loop 检查上限）
            b = s.get("budget") or {}
            b["riskEvents"] = int(b.get("riskEvents") or 0) + 1
            s["budget"] = b
            for k in list(denies):
                e = denies[k]
                ts = _parse_ts(e.get("lastAt"))
                if ts is None or (now - ts).total_seconds() > window_s:
                    del denies[k]
            while len(denies) > cfg["maxRecords"]:
                oldest = min(denies, key=lambda k: denies[k].get("lastAt", ""))
                del denies[oldest]
            return s

        mod.update(mut)
    except Exception:
        return decision, reasons

    if count >= cfg["maxDenies"]:
        reasons = list(reasons) + [
            f"熔断：同一命令已在 {cfg['windowMinutes']} 分钟窗口内连续被拒 {count} 次。"
            "停止重试此命令——deny 不因重试改变，请转人工分析根因或修改准入策略。"
        ]
    return decision, reasons


# ---------------------------------------------------------------------------
# 审计与输出
# ---------------------------------------------------------------------------
def audit(command: str, decision: str, reasons: list[str], guard: dict) -> None:
    cfg = guard.get("audit") or {}
    if cfg is False or cfg.get("enabled") is False:
        return
    audit_path = Path(cfg.get("path") or DEFAULT_AUDIT_PATH)
    # 审计是尽力而为：写失败不应破坏 allow/deny 的退出码契约
    try:
        audit_path.parent.mkdir(parents=True, exist_ok=True)
        record = {
            "ts": datetime.now(timezone.utc).isoformat(),
            "command": command,
            "decision": decision,
            "reasons": reasons,
            "cwd": str(Path.cwd()),
        }
        with audit_path.open("a", encoding="utf-8") as f:
            f.write(json.dumps(record, ensure_ascii=False) + "\n")
    except OSError:
        pass


def main() -> int:
    command = sys.argv[1] if len(sys.argv) > 1 else ""
    if not command.strip():
        print(json.dumps({"decision": "allow", "reasons": []}))
        return 0

    policy, guard = load_policy(), load_branch_guard()
    decision, reasons = decide(command, policy, guard)
    decision, reasons = apply_ask_approval(command, decision, reasons, guard)
    decision, reasons = apply_deny_breaker(command, decision, reasons, guard)
    audit(command, decision, reasons, guard)
    print(json.dumps({"decision": decision, "reasons": reasons}, ensure_ascii=False))
    return {"allow": 0, "deny": 1, "ask": 2}[decision]


if __name__ == "__main__":
    sys.exit(main())
