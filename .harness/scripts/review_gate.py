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
from datetime import datetime, timezone
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from untrusted_wrap import wrap as wrap_untrusted

ROOT = Path(__file__).resolve().parents[2]
SESSIONS = ROOT / ".harness/sessions"
MECHANICAL = SESSIONS / "review-mechanical.json"
SEMANTIC = SESSIONS / "review-semantic.json"
FAILURE = SESSIONS / "pending_review_failure.md"
SENTINEL = SESSIONS / "sentinel-state.json"


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def load_sentinel() -> dict:
    if not SENTINEL.exists():
        return {}
    return json.loads(SENTINEL.read_text(encoding="utf-8"))


def save_sentinel(data: dict) -> None:
    SESSIONS.mkdir(parents=True, exist_ok=True)
    SENTINEL.write_text(
        json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8"
    )


def changed_files() -> list[str]:
    r = subprocess.run(
        ["git", "diff", "--name-only", "HEAD"],
        cwd=str(ROOT),
        capture_output=True,
        text=True,
    )
    return [l.strip() for l in r.stdout.splitlines() if l.strip()]


def changed_lines(file: str) -> list[dict]:
    """返回新增行的 (行号, 内容) 列表。"""
    r = subprocess.run(
        ["git", "diff", "-U0", "HEAD", "--", file],
        cwd=str(ROOT),
        capture_output=True,
        text=True,
    )
    lines, new_lineno = [], 0
    for line in r.stdout.splitlines():
        m = re.match(r"^@@ -\d+(?:,\d+)? \+(\d+)", line)
        if m:
            new_lineno = int(m.group(1)) - 1
            continue
        if line.startswith("+") and not line.startswith("+++"):
            new_lineno += 1
            lines.append({"line": new_lineno, "content": line[1:]})
        elif not line.startswith("-"):
            new_lineno += 1
    return lines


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


SECURITY_PATTERNS = [
    r"hasPermission\(",
    r"if\s*\(\s*!",
    r"validate\(",
    r"authenticate\(",
    r"authorize\(",
]
DEBUG_PATTERNS = [
    r"console\.log\(",
    r"System\.out\.print",
    r"System\.err\.print",
    r"print\(",
    r"debugger",
]
TODO_PATTERN = r"\b(TODO|FIXME|XXX)\b"
EVAL_PATTERN = r"\b(eval|exec)\s*\("


def check_lines(files: list[str]) -> list[dict]:
    findings = []
    for f in files:
        lines = changed_lines(f)
        for item in lines:
            content = item["content"]
            lineno = item["line"]

            if any(re.search(p, content) for p in SECURITY_PATTERNS):
                findings.append(
                    {
                        "severity": "P0",
                        "file": f,
                        "line": lineno,
                        "ruleId": "SECURITY-CHECK-REMOVED",
                        "message": "变更删除了安全校验或鉴权相关逻辑。",
                        "evidence": content.strip()[:160],
                    }
                )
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
    return findings


def mechanical_phase() -> int:
    files = changed_files()
    findings = check_scope(files, scope_roots()) + check_lines(files)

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
        "findings": findings,
        "verdict": "fail" if blocks else "pass",
        "finishedAt": now_iso(),
    }
    SESSIONS.mkdir(parents=True, exist_ok=True)
    MECHANICAL.write_text(
        json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8"
    )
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
    semantic = (
        json.loads(SEMANTIC.read_text(encoding="utf-8"))
        if SEMANTIC.exists()
        else {"verdict": "fail", "findings": []}
    )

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

    sentinel = load_sentinel()
    sentinel["reviewGate"] = overall
    save_sentinel(sentinel)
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
