#!/usr/bin/env python3

"""
test_gate.py — 变更范围感知的测试门禁

由 verifier 调用（或由主 Agent 通过 task 工具触发）。
读取 test_stages.json，用 git diff 检测本次变更命中的技术栈，
只对命中的栈执行测试，输出四态结果。
退出码: 0=全部 passed/not_applicable, 1=有 failed/not_run。
"""

from __future__ import annotations

import fnmatch
import json
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from datetime import datetime, timezone
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from sentinel import update as update_sentinel
from untrusted_wrap import wrap as wrap_untrusted
from build_debug import resolve_cmd

ROOT = Path(__file__).resolve().parents[2]
CONFIG = ROOT / ".harness/configs/test_stages.json"
SESSIONS = ROOT / ".harness/sessions"
RESULT_PATH = SESSIONS / "test-gate-result.json"
FAILURE_PATH = SESSIONS / "pending_test_failure.md"


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def changed_files() -> list[str]:
    r = subprocess.run(
        ["git", "diff", "--name-only", "HEAD"],
        cwd=str(ROOT),
        capture_output=True,
        text=True, encoding="utf-8", errors="replace",
    )
    if r.returncode != 0:
        r = subprocess.run(
            ["git", "diff", "--name-only"],
            cwd=str(ROOT),
            capture_output=True,
            text=True, encoding="utf-8", errors="replace",
        )
    return [l.strip() for l in r.stdout.splitlines() if l.strip()]


def match_roots(files: list[str], roots: list[str]) -> list[str]:
    hits = []
    for f in files:
        for pat in roots:
            if fnmatch.fnmatch(f, pat) or fnmatch.fnmatch(f, pat.rstrip("/**") + "/*"):
                hits.append(f)
                break
    return hits


def has_test_assets(stage: dict) -> bool:
    """栈内是否存在测试资产（如 testSources 命中的文件）。"""
    cwd = (ROOT / stage["cwd"]).resolve()
    for pat in stage.get("testSources", []):
        if any(cwd.glob(pat)):
            return True
    return False


def class_selectors(stage_cwd: str, hits: list[str]) -> list[str]:
    """class 模式选择器：从变更文件推导测试类全限定名（逗号分隔给 surefire）。

    安全语义：仅当全部命中文件都能映射到测试类时才返回非空——
    命中 src/main 主代码（或其他无法映射的文件）时返回空列表，
    走 defaultCmd 全量测试，避免定向运行漏测主代码变更的影响面。
    """
    prefix = stage_cwd.strip("/") + "/"
    selectors = []
    for f in hits:
        rel = f[len(prefix):] if f.startswith(prefix) else f
        if rel.startswith("src/main/"):
            return []
        picked = None
        for marker in ("src/test/java/", "src/test/kotlin/"):
            i = rel.find(marker)
            if i >= 0 and rel.endswith((".java", ".kt")):
                seg = rel[i + len(marker):]
                picked = seg.rsplit(".", 1)[0].replace("/", ".")
                break
        if not picked:
            return []  # 存在无法映射的变更文件 → 全量
        selectors.append(picked)
    return selectors


def run_stage(stage: dict, hits: list[str]) -> dict:
    name = stage["name"]
    cwd = (ROOT / stage["cwd"]).resolve()
    timeout = stage.get("timeout", 600)

    if not hits:
        return {
            "name": name,
            "status": "not_applicable",
            "reason": "变更未命中 changeRoots",
            "exitCode": None,
        }

    if not has_test_assets(stage):
        return {
            "name": name,
            "status": "not_applicable",
            "reason": "变更命中该栈，但栈内尚无测试资产（testSources 为空）",
            "exitCode": None,
        }

    cmd = stage.get("defaultCmd")
    scoped = stage.get("scopedCmd")
    selector = None
    if scoped and stage.get("selectorMode") == "files":
        cmd = [c.replace("{CHANGED_FILES}", " ".join(hits)) for c in scoped]
        cmd = " ".join(cmd).split()
    elif scoped and stage.get("selectorMode") == "class":
        selectors = class_selectors(stage["cwd"], hits)
        if selectors:
            selector = ",".join(selectors)
            cmd = [c.replace("{SELECTOR}", selector) for c in scoped]
            cmd = " ".join(cmd).split()
    # OS 适配：Windows 下 ./gradlew → gradlew.bat、mvn/pnpm → which 解析全路径
    cmd = resolve_cmd(cmd, cwd)

    try:
        r = subprocess.run(
            cmd, cwd=str(cwd), capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout
        )
    except subprocess.TimeoutExpired:
        return {
            "name": name,
            "status": "failed",
            "exitCode": None,
            "selector": selector,
            "error": f"超时 {timeout}s",
            "stderrTail": "",
        }
    except Exception as e:  # noqa: BLE001
        return {
            "name": name,
            "status": "not_run",
            "exitCode": None,
            "selector": selector,
            "error": f"启动失败: {e}",
            "stderrTail": "",
        }

    if r.returncode != 0:
        return {
            "name": name,
            "status": "failed",
            "exitCode": r.returncode,
            "selector": selector,
            "stdoutTail": r.stdout[-1200:],
            "stderrTail": r.stderr[-1200:],
        }
    return {"name": name, "status": "passed", "exitCode": 0, "selector": selector}


def write_failure(results: list[dict], task_id: str) -> None:
    failed = [r for r in results if r["status"] in ("failed", "not_run")]
    if not failed:
        if FAILURE_PATH.exists():
            FAILURE_PATH.unlink()
        return
    lines = [f"# 测试门禁未通过 — {task_id}", f"\n时间：{now_iso()}\n"]
    for r in failed:
        raw_tail = (r.get("stderrTail") or r.get("stdoutTail") or "").strip()
        # 来自被测代码的输出，包装后再写入反馈文件
        tail = wrap_untrusted(raw_tail[-1000:], f"test-{r['name']}") if raw_tail else "（空）"
        lines += [
            f"## {r['name']} — {r['status']}",
            f"- exitCode: {r.get('exitCode')}",
            f"- error: {r.get('error', 'n/a')}",
            "```",
            tail,
            "```",
            "",
        ]
    lines += [
        "## 下一步",
        "修复后重新运行 `python .harness/scripts/test_gate.py --task-id ...`。",
    ]
    FAILURE_PATH.write_text("\n".join(lines), encoding="utf-8")


def main() -> int:
    import argparse

    ap = argparse.ArgumentParser()
    ap.add_argument("--task-id", required=True)
    args = ap.parse_args()

    cfg = json.loads(CONFIG.read_text(encoding="utf-8"))
    files = changed_files()
    results = []
    for stage in cfg["stages"]:
        # changeRoots 相对 stage cwd（如 app/backend）书写，changedFiles 是仓库相对路径，
        # 匹配前必须拼接 cwd 前缀，否则全部栈静默 not_applicable（演练发现的真 bug）
        roots = [
            f"{stage['cwd'].strip('/')}/{p}"
            for p in stage.get("changeRoots", [])
        ]
        hits = match_roots(files, roots)
        results.append(run_stage(stage, hits))

    overall = "passed"
    if any(r["status"] in ("failed", "not_run") for r in results):
        overall = "failed"

    output = {
        "overall": overall,
        "changedFiles": files,
        "stages": results,
        "finishedAt": now_iso(),
    }
    SESSIONS.mkdir(parents=True, exist_ok=True)
    RESULT_PATH.write_text(
        json.dumps(output, ensure_ascii=False, indent=2), encoding="utf-8"
    )

    # 登记任务变更集到 sentinel：git_commit_push 的白名单暂存以此作为提交范围
    # 的唯一事实来源（此前该字段从未被写入，deploy_gate 一直靠 git diff 回退）
    update_sentinel(lambda s: s.update(testGate=overall, changedFiles=files) or s)

    write_failure(results, args.task_id)
    print(json.dumps({"overall": overall}, ensure_ascii=False))
    return 0 if overall == "passed" else 1


if __name__ == "__main__":
    sys.exit(main())
