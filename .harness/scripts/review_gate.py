#!/usr/bin/env python3

"""
review_gate.py — 代码审查门禁

两阶段:
  --phase mechanical  运行确定性机械检查，写 review-mechanical.json
  --phase finalize    读取 review-semantic.json，合并机械结果，判定 reviewGate

退出码: 0=passed, 1=failed, 2=输入缺失/错误
"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from datetime import datetime, timezone
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from sentinel import load as load_sentinel, update as update_sentinel
from untrusted_wrap import wrap as wrap_untrusted
from build_debug import resolve_cmd as resolve_stack_cmd

ROOT = Path(__file__).resolve().parents[2]
SESSIONS = ROOT / ".harness/sessions"
MECHANICAL = SESSIONS / "review-mechanical.json"
SEMANTIC = SESSIONS / "review-semantic.json"
FAILURE = SESSIONS / "pending_review_failure.md"
DELIVERABLES = ROOT / ".harness/deliverables"

import re


def is_lite_task() -> bool:
    """任务文档前 12 行含 "mode: lite" 标记行即为轻量任务（跳过独立语义审查）。"""
    task_id = load_sentinel().get("taskId") or ""
    if not task_id:
        return False
    for sub in ("features", "bugfixes"):
        p = DELIVERABLES / sub / f"{task_id}.md"
        if p.exists():
            head = p.read_text(encoding="utf-8", errors="replace").splitlines()[:12]
            return any(re.match(r"^mode:\s*lite\s*$", ln) for ln in head)
    return False


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def changed_files() -> list[str]:
    r = subprocess.run(
        ["git", "diff", "--name-only", "HEAD"],
        cwd=str(ROOT),
        capture_output=True,
        text=True, encoding="utf-8", errors="replace",
    )
    return [l.strip() for l in r.stdout.splitlines() if l.strip()]


def diff_lines(file: str) -> tuple[list[dict], list[dict]]:
    """返回 (新增行, 删除行) 列表，每项为 {line, content}。"""
    r = subprocess.run(
        ["git", "diff", "-U0", "HEAD", "--", file],
        cwd=str(ROOT),
        capture_output=True,
        text=True, encoding="utf-8", errors="replace",
    )
    added: list[dict] = []
    removed: list[dict] = []
    new_lineno = old_lineno = 0
    for line in r.stdout.splitlines():
        m = re.match(r"^@@ -\d+(?:,(\d+))? \+(\d+)", line)
        if m:
            old_lineno = int(m.group(1) or 1) - 1
            new_lineno = int(m.group(2)) - 1
            continue
        if line.startswith("+") and not line.startswith("+++"):
            new_lineno += 1
            added.append({"line": new_lineno, "content": line[1:]})
        elif line.startswith("-") and not line.startswith("---"):
            old_lineno += 1
            removed.append({"line": old_lineno, "content": line[1:]})
        else:
            new_lineno += 1
            old_lineno += 1
    return added, removed


def added_line_ranges(file: str) -> set[int]:
    """工作区相对 HEAD 的新增行号集合（-U0 hunk）；未跟踪文件视为整文件新增。"""
    path = ROOT / file
    if not path.is_file():
        return set()
    r = subprocess.run(
        ["git", "diff", "-U0", "HEAD", "--", file],
        cwd=str(ROOT),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if not r.stdout.strip():
        tracked = subprocess.run(
            ["git", "ls-files", "--error-unmatch", file],
            cwd=str(ROOT),
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        if tracked.returncode != 0:
            try:
                n = len(path.read_text(encoding="utf-8", errors="replace").splitlines())
            except OSError:
                return set()
            return set(range(1, n + 1))
        return set()
    lines: set[int] = set()
    for ln in r.stdout.splitlines():
        m = re.match(r"^@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@", ln)
        if m:
            start = int(m.group(1))
            count = int(m.group(2) if m.group(2) is not None else 1)
            lines.update(range(start, start + count))
    return lines


# ---- CLASS-BLOAT：既有源文件净增行数阈值（CODE_SPEC §2 拆分优先） ----
BLOAT_SOURCE_SUFFIXES = {".java", ".kt", ".ts", ".tsx", ".js", ".jsx", ".vue", ".py"}
METRICS_CFG_PATH = ROOT / ".harness/configs/code_metrics.json"


def _is_effective_line(content: str) -> bool:
    s = content.strip()
    if not s:
        return False
    return not s.startswith(("#", "//", "/*", "*", "<!--"))


def check_class_bloat(files: list[str]) -> list[dict]:
    """既有文件净增有效行超过阈值 → P1：优先新建协作类/助手类承接新增逻辑。"""
    try:
        cfg = json.loads(METRICS_CFG_PATH.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return []
    limit = int(cfg.get("max_existing_file_added_lines", 50))
    findings: list[dict] = []
    for f in files:
        path = ROOT / f
        if path.suffix.lower() not in BLOAT_SOURCE_SUFFIXES or not path.is_file():
            continue
        # 新文件（HEAD 中不存在）本身就是"新建类"，不受此规则约束
        tracked = subprocess.run(
            ["git", "cat-file", "-e", f"HEAD:{f}"],
            cwd=str(ROOT),
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        if tracked.returncode != 0:
            continue
        added, removed = diff_lines(f)
        net = sum(1 for i in added if _is_effective_line(i["content"])) - sum(
            1 for i in removed if _is_effective_line(i["content"])
        )
        if net > limit:
            findings.append(
                {
                    "severity": "P1",
                    "file": f,
                    "line": 0,
                    "ruleId": "CLASS-BLOAT",
                    "message": (
                        f"既有文件本次净增有效行 {net} > {limit}：优先新建协作类/助手类承接新增逻辑，"
                        f"原类只做接线，按各栈规范 §0 归入对应包（CODE_SPEC §2 拆分优先）。"
                    ),
                    "evidence": f"net_added_effective_lines={net} (limit={limit})",
                }
            )
    return findings


# ---- FMT-CHECK：各栈格式化器检查（配置见 configs/format_stages.json） ----
FORMAT_CONFIG_PATH = ROOT / ".harness/configs/format_stages.json"
ANSI_RE = re.compile(r"\x1b\[[0-9;]*m")
MAX_FMT_FINDINGS_PER_STAGE = 20


def _run_format_cmd(cmd: list[str], cwd: Path, timeout: int) -> subprocess.CompletedProcess | None:
    try:
        return subprocess.run(
            cmd,
            cwd=str(cwd),
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
        )
    except (OSError, subprocess.TimeoutExpired):
        return None


def check_format(files: list[str]) -> list[dict]:
    """按栈运行格式化器检查；Android 走 ktlint 报告模式，只拦本次新增行的违规。"""
    if not FORMAT_CONFIG_PATH.exists():
        return []
    try:
        cfg = json.loads(FORMAT_CONFIG_PATH.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return []
    findings: list[dict] = []
    for stage in cfg.get("stages", []):
        prefix = stage.get("prefix", "")
        exts = {e.lower() for e in stage.get("extensions", [])}
        hits = [
            f for f in files
            if f.startswith(prefix) and Path(f).suffix.lower() in exts
        ]
        if not hits:
            continue
        cwd = (ROOT / stage["cwd"]).resolve()
        name = stage.get("name", "unknown")
        timeout = int(stage.get("timeout", 300))
        hint = stage.get("hint", "")
        if stage.get("mode") == "report":
            r = _run_format_cmd(resolve_stack_cmd(list(stage["cmd"]), cwd), cwd, timeout)
            report = ROOT / stage.get("report", "")
            combined = "" if r is None else ((r.stdout or "") + "\n" + (r.stderr or ""))
            if r is None or (r.returncode != 0 and "KtLint found code style violations" not in combined):
                findings.append(
                    {
                        "severity": "P1",
                        "file": hits[0],
                        "line": 0,
                        "ruleId": "FMT-CHECK",
                        "message": f"格式化检查无法执行（{name} 命令启动失败、超时或环境错误），不能用旧报告误判。",
                        "evidence": (combined.strip()[-300:] or " ".join(stage["cmd"])[:200]),
                    }
                )
                continue
            if not report.is_file():
                findings.append(
                    {
                        "severity": "P1",
                        "file": hits[0],
                        "line": 0,
                        "ruleId": "FMT-CHECK",
                        "message": f"格式化检查未生成报告（{name}），无法判定格式。",
                        "evidence": f"report missing: {stage.get('report')}",
                    }
                )
                continue
            ranges = {f: added_line_ranges(f) for f in hits}
            stage_blocks = 0
            for raw in report.read_text(encoding="utf-8", errors="replace").splitlines():
                line = ANSI_RE.sub("", raw).strip()
                m = re.match(r"^(.*):(\d+):(\d+): (.*?) \(([^)]+)\)\s*$", line)
                if not m:
                    continue
                raw_path = m.group(1).replace("\\", "/")
                try:
                    rel = Path(raw_path).resolve().relative_to(ROOT.resolve()).as_posix()
                except ValueError:
                    rel = raw_path
                if rel not in ranges:
                    continue
                added_set = ranges[rel]
                lineno = int(m.group(2))
                if added_set and lineno not in added_set:
                    continue  # 既有历史违规（不在本次新增行）不阻断
                findings.append(
                    {
                        "severity": "P1",
                        "file": rel,
                        "line": lineno,
                        "ruleId": "FMT-CHECK",
                        "message": (
                            f"格式化违规（{name} / {m.group(5)}）：{m.group(4)}。"
                            + (f" 修复：{hint}" if hint else "")
                        ),
                        "evidence": line[:200],
                    }
                )
                stage_blocks += 1
                if stage_blocks >= MAX_FMT_FINDINGS_PER_STAGE:
                    break
            continue

        rel_hits = [
            Path(ROOT / f).resolve().relative_to(cwd).as_posix() for f in hits
        ]
        cmd = list(stage["cmd"])
        if "{FILES}" in cmd:
            i = cmd.index("{FILES}")
            cmd = cmd[:i] + rel_hits + cmd[i + 1:]
        r = _run_format_cmd(resolve_stack_cmd(cmd, cwd), cwd, timeout)
        if r is None or r.returncode != 0:
            tail = ""
            if r is not None:
                tail = ((r.stdout or "") + "\n" + (r.stderr or "")).strip()[-400:]
            findings.append(
                {
                    "severity": "P1",
                    "file": hits[0],
                    "line": 0,
                    "ruleId": "FMT-CHECK",
                    "message": (
                        f"格式化检查未通过（{name}）："
                        + ("命令启动失败或超时" if r is None else "文件未按格式化器规范")
                        + (f"。修复：{hint}" if hint else "")
                    ),
                    "evidence": tail or " ".join(cmd)[:200],
                }
            )
    return findings


def scope_roots() -> list[str]:
    """从 sentinel 或需求文档读取范围声明；缺省返回空（不检查范围）。"""
    sentinel = load_sentinel()
    return sentinel.get("scopeRoots", [])


def check_scope(files: list[str], roots: list[str]) -> list[dict]:
    if not roots:
        return []
    findings = []
    for f in files:
        if not any(f.startswith(r.rstrip("/")) for r in roots):
            findings.append(
                {
                    "severity": "P1",
                    "file": f,
                    "line": 0,
                    "ruleId": "SCOPE-OUT-OF-BOUNDS",
                    "message": f"变更文件不在声明的范围内: {roots}",
                }
            )
    return findings


# 删除行中命中即视为"移除了安全校验"（只匹配明确的校验/鉴权调用，
# 不做 `if (!` 这类泛匹配——它会命中几乎所有新增/重构代码，P0 误报泛滥）
SECURITY_REMOVAL_PATTERNS = [
    r"hasPermission\(",
    r"authenticate\(",
    r"authorize\(",
    r"checkToken\(",
    r"requireRole\(",
    r"isAuthenticated\(",
    r"@PreAuthorize\(",
]
DEBUG_PATTERNS = [
    r"console\.log\(",
    r"System\.out\.print",
    r"System\.err\.print",
    r"\bprint\(",
    r"debugger",
]
TODO_PATTERN = r"\b(TODO|FIXME|XXX)\b"
EVAL_PATTERN = r"\b(eval|exec)\s*\("
ANY_CAST_PATTERN = r"\bas\s+any\b"


def check_removed_lines(files: list[str]) -> list[dict]:
    """SECURITY-CHECK-REMOVED：只检查 diff 删除行。"""
    findings = []
    for f in files:
        _, removed = diff_lines(f)
        for item in removed:
            if any(re.search(p, item["content"]) for p in SECURITY_REMOVAL_PATTERNS):
                findings.append(
                    {
                        "severity": "P0",
                        "file": f,
                        "line": item["line"],
                        "ruleId": "SECURITY-CHECK-REMOVED",
                        "message": "变更删除了安全校验或鉴权相关逻辑。",
                        "evidence": item["content"].strip()[:160],
                    }
                )
    return findings


def check_added_lines(files: list[str]) -> list[dict]:
    findings = []
    for f in files:
        added, _ = diff_lines(f)
        contents = [i["content"] for i in added]
        for idx, content in enumerate(contents):
            lineno = added[idx]["line"]

            if any(re.search(p, content) for p in DEBUG_PATTERNS):
                findings.append(
                    {
                        "severity": "P1",
                        "file": f,
                        "line": lineno,
                        "ruleId": "DEBUG-OUTPUT",
                        "message": "新增调试输出。",
                        "evidence": content.strip()[:160],
                    }
                )
            if re.search(TODO_PATTERN, content) and not re.search(
                r"(TODO|FIXME|XXX)\s*[\(\[]\s*#?\d+", content
            ):
                findings.append(
                    {
                        "severity": "P2",
                        "file": f,
                        "line": lineno,
                        "ruleId": "TODO-FIXME",
                        "message": "新增 TODO/FIXME 且未关联 issue 编号。",
                        "evidence": content.strip()[:160],
                    }
                )
            if re.search(EVAL_PATTERN, content):
                findings.append(
                    {
                        "severity": "P0",
                        "file": f,
                        "line": lineno,
                        "ruleId": "EVAL-EXEC",
                        "message": "新增 eval/exec 调用。",
                        "evidence": content.strip()[:160],
                    }
                )
            if re.search(ANY_CAST_PATTERN, content):
                findings.append(
                    {
                        "severity": "P1",
                        "file": f,
                        "line": lineno,
                        "ruleId": "ANY-CAST",
                        "message": "新增 TypeScript `as any` 断言。",
                        "evidence": content.strip()[:160],
                    }
                )
    return findings


EMPTY_CATCH_PATTERNS = [
    # Java/TS：catch 块体为空（花括号内无任何语句）
    r"catch\s*\([^)]*\)\s*\{\s*\}",
    # Python：except 子句体只有一条 pass
    r"except\b[^\n:]*:\s*\n\s*pass\s*$",
    r"except\b[^\n:]*:\s*pass\s*$",
]


def check_empty_catch(files: list[str]) -> list[dict]:
    """EMPTY-CATCH：对已变更文件的当前内容全文扫描。
    纯 diff 行级检测抓不到"只删了 catch 体"的空块，必须看新文件。"""
    findings = []
    for f in files:
        path = ROOT / f
        if not path.is_file():
            continue  # 删除的文件无需检查
        try:
            text = path.read_text(encoding="utf-8")
        except OSError:
            continue
        for pat in EMPTY_CATCH_PATTERNS:
            for m in re.finditer(pat, text, re.MULTILINE):
                lineno = text.count("\n", 0, m.start()) + 1
                findings.append(
                    {
                        "severity": "P0",
                        "file": f,
                        "line": lineno,
                        "ruleId": "EMPTY-CATCH",
                        "message": "存在空 catch/except 块。",
                        "evidence": m.group(0).strip()[:160],
                    }
                )
    return findings


# ---- 栈级机械规则（方案 B：specs/code/*.md 的【强制】条目确定性化） ----
# 每条规则只在对应后缀的新增行上生效，避免跨栈误报。
STACK_RULES: dict[str, list[dict]] = {
    ".java": [
        {"re": r"Executors\s*\.\s*new", "severity": "P1", "ruleId": "CONCURRENCY-EXECUTORS",
         "message": "禁止用 Executors 工厂创建线程池，必须显式 ThreadPoolExecutor 七参数构造（specs/code/backend-java.md §1）。"},
        {"re": r"\bnew\s+Thread\s*\(", "severity": "P1", "ruleId": "CONCURRENCY-BARE-THREAD",
         "message": "禁止裸 new Thread 启动线程（specs/code/backend-java.md §1）。"},
    ],
    ".kt": [
        {"re": r"\bGlobalScope\b", "severity": "P1", "ruleId": "CONCURRENCY-GLOBAL-SCOPE",
         "message": "禁止 GlobalScope 协程，用 viewModelScope/lifecycleScope（specs/code/android-kotlin.md §2）。"},
        {"re": r"Executors\s*\.\s*new", "severity": "P1", "ruleId": "CONCURRENCY-EXECUTORS",
         "message": "禁止用 Executors 工厂创建线程池（specs/code/android-kotlin.md §2）。"},
        {"re": r"\bThread\s*[\(\{]", "severity": "P1", "ruleId": "CONCURRENCY-BARE-THREAD",
         "message": "禁止裸 Thread 启动线程，用协程（specs/code/android-kotlin.md §2）。"},
    ],
}

STACK_SPEC_MAP = [
    ("app/backend", "specs/code/backend-java.md"),
    ("app/frontend", "specs/code/frontend-vue-ts.md"),
    ("app/android", "specs/code/android-kotlin.md"),
]


def check_stack_patterns(files: list[str]) -> list[dict]:
    findings = []
    for f in files:
        rules = STACK_RULES.get(Path(f).suffix.lower())
        if not rules:
            continue
        added, _ = diff_lines(f)
        for item in added:
            for rule in rules:
                if re.search(rule["re"], item["content"]):
                    findings.append(
                        {
                            "severity": rule["severity"],
                            "file": f,
                            "line": item["line"],
                            "ruleId": rule["ruleId"],
                            "message": rule["message"],
                            "evidence": item["content"].strip()[:160],
                        }
                    )
    return findings


def relevant_specs(files: list[str]) -> list[str]:
    """按变更文件推断本次应加载的栈规范，供 reviewer 按需取用。"""
    return [spec for prefix, spec in STACK_SPEC_MAP if any(f.startswith(prefix) for f in files)]


# scope 检查豁免：.harness 的运行时状态/日志/构建产物由门禁脚本在流程内合法写入
# （plan_gate 写 current_state.md、validate_doc 写 sentinel 等），
# 不属于产品代码范围；deliverables 文档与 specs/policies 仍受范围约束
SCOPE_EXEMPT_PREFIXES = (
    ".harness/sessions/",
    ".harness/logs/",
    ".harness/build-artifacts/",
)


def mechanical_phase() -> int:
    files = changed_files()
    scope_files = [
        f for f in files if not f.startswith(SCOPE_EXEMPT_PREFIXES)
    ]
    # 未跟踪的新增源码文件（coder 新建类后尚未 git add）：纳入格式化/堆积检查，
    # 不纳入范围检查（避免需求文档等未跟踪文件被误判越界）
    untracked = subprocess.run(
        ["git", "ls-files", "--others", "--exclude-standard"],
        cwd=str(ROOT),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    new_app_files = [
        l.strip().replace("\\", "/")
        for l in (untracked.stdout or "").splitlines()
        if l.strip().replace("\\", "/").startswith("app/")
        and (ROOT / l.strip()).is_file()
        and l.strip().replace("\\", "/") not in files
    ]
    findings = (
        check_scope(scope_files, scope_roots())
        + check_removed_lines(files)
        + check_added_lines(files)
        + check_empty_catch(files)
        + check_stack_patterns(files)
        + check_class_bloat(scope_files)
        + check_format(scope_files + new_app_files)
    )

    # 包装来自 diff 的 evidence（属于被测代码，不可信）
    for f in findings:
        raw = (f.get("evidence") or "").strip()
        if raw:
            f["evidence"] = wrap_untrusted(raw[:500], f"diff-{f['ruleId']}")

    blocks = [f for f in findings if f["severity"] in ("P0", "P1")]
    result = {
        "phase": "mechanical",
        "taskId": load_sentinel().get("taskId"),
        "changedFiles": files,
        "relevantSpecs": relevant_specs(files),
        "findings": findings,
        "verdict": "fail" if blocks else "pass",
        "finishedAt": now_iso(),
    }
    # 预提取统一 diff（-U8 上下文），作为 reviewer 的唯一审查范围工件——
    # reviewer 读这一个文件即可，不需要自己跑 git diff 或整文件浏览
    try:
        patch = subprocess.run(
            ["git", "diff", "-U8", "HEAD"],
            capture_output=True, text=True, encoding="utf-8", errors="replace",
            timeout=60,
        )
        untracked = subprocess.run(
            ["git", "ls-files", "--others", "--exclude-standard"],
            capture_output=True, text=True, encoding="utf-8", errors="replace",
            timeout=30,
        )
        parts = [patch.stdout or ""]
        for uf in [l for l in (untracked.stdout or "").splitlines() if l.strip()]:
            p = ROOT / uf
            if p.is_file() and p.stat().st_size < 200_000:
                content = p.read_text(encoding="utf-8", errors="replace")
                parts.append(f"\n--- 新增文件（完整内容）: {uf} ---\n{content}\n")
        (SESSIONS / "review-diff.patch").write_text(
            "".join(parts), encoding="utf-8"
        )
        result["scopeArtifact"] = ".harness/sessions/review-diff.patch"
    except Exception as e:  # noqa: BLE001 — patch 提取失败不阻断 mechanical
        result["scopeArtifactError"] = str(e)
    SESSIONS.mkdir(parents=True, exist_ok=True)
    MECHANICAL.write_text(
        json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    # 失败反馈文件：按 AGENTS.md 契约，fail 必须落 pending_review_failure.md
    if blocks:
        lines = [
            "# 审查门禁未通过（mechanical）",
            "",
            f"时间：{now_iso()}",
            "",
        ]
        for b in blocks:
            lines.append(
                f"- **[{b['severity']}] {b['ruleId']}**"
                f" `{b['file']}:{b.get('line', 0)}` — {b['message']}"
            )
            if b.get("evidence"):
                lines.append(f"  - evidence: {b['evidence']}")
        lines.append("")
        lines.append(
            "修复后重跑 `python .harness/scripts/review_gate.py --phase mechanical`。"
        )
        FAILURE.write_text("\n".join(lines) + "\n", encoding="utf-8")
    elif FAILURE.exists():
        FAILURE.unlink()
    print(
        json.dumps(
            {"phase": "mechanical", "verdict": result["verdict"], "blocks": len(blocks)}
        )
    )
    return 0 if result["verdict"] == "pass" else 1


def finalize_phase() -> int:
    mechanical = (
        json.loads(MECHANICAL.read_text(encoding="utf-8"))
        if MECHANICAL.exists()
        else {"verdict": "fail", "findings": []}
    )
    lite = is_lite_task()
    if SEMANTIC.exists():
        semantic = json.loads(SEMANTIC.read_text(encoding="utf-8"))
    elif lite:
        # lite 通道：不派发 reviewer，机械检查通过即视为审查通过
        semantic = {"verdict": "pass", "findings": [], "skipped": "lite"}
    else:
        semantic = {"verdict": "fail", "findings": []}

    all_findings = mechanical.get("findings", []) + semantic.get("findings", [])
    overall = (
        "pass"
        if mechanical.get("verdict") == "pass" and semantic.get("verdict") == "pass"
        else "fail"
    )

    result = {
        "phase": "finalize",
        "taskId": load_sentinel().get("taskId"),
        "overall": overall,
        "mechanicalVerdict": mechanical.get("verdict"),
        "semanticVerdict": semantic.get("verdict"),
        "lite": lite,
        "findings": all_findings,
        "finishedAt": now_iso(),
    }
    SESSIONS.mkdir(parents=True, exist_ok=True)
    (SESSIONS / "review-gate-result.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8"
    )

    if overall == "fail":
        blocks = [f for f in all_findings if f.get("severity") in ("P0", "P1")]
        lines = [f"# 代码审查未通过 — {result['taskId']}", f"\n时间：{now_iso()}\n"]
        for f in blocks:
            raw_evidence = (f.get("evidence") or "").strip()
            evidence = (
                wrap_untrusted(raw_evidence[:500], f"review-{f['ruleId']}")
                if raw_evidence
                else "n/a"
            )
            lines += [
                f"## {f['severity']} — {f['ruleId']}",
                f"- 位置：`{f['file']}:{f['line']}`",
                f"- 说明：{f['message']}",
                "",
                evidence,
                "",
            ]
        FAILURE.write_text("\n".join(lines), encoding="utf-8")
    else:
        if FAILURE.exists():
            FAILURE.unlink()

    # sentinel 语义统一为 passed/failed（与 testGate/buildGate、finalize_task
    # 的 REQUIRED_GATES 对齐；演练发现的命名不一致会在归档处 DENY）
    update_sentinel(
        lambda s: s.update(
            reviewGate="passed" if overall == "pass" else "failed"
        )
        or s
    )
    print(json.dumps({"phase": "finalize", "overall": overall}))
    return 0 if overall == "pass" else 1


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--phase", choices=["mechanical", "finalize"], required=True)
    ap.add_argument("--task-id", help="仅用于日志；实际从 sentinel 读取")
    args = ap.parse_args()
    return mechanical_phase() if args.phase == "mechanical" else finalize_phase()


if __name__ == "__main__":
    sys.exit(main())
