#!/usr/bin/env python3

"""
post_task.py — 任务收尾编排器

流程:
  0. 文档门禁: validate_doc.py --strict
  1. 读 sentinel-state.json，确认 planGate == approved
  2. 调用 build_debug.py 执行打包
  3. 成功 → buildGate=passed，记录产物，更新 current_state.md，清除失败反馈
  4. 失败 → buildGate=failed，写 pending_build_failure.md，不标记任务完成
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
# untrusted_wrap.py 位于 .harness/scripts/，本文件在 hooks/，需把 scripts 目录也加入 sys.path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from untrusted_wrap import wrap as wrap_untrusted

ROOT = Path(__file__).resolve().parents[2]
SESSIONS = ROOT / ".harness/sessions"
SENTINEL = SESSIONS / "sentinel-state.json"
CURRENT_STATE = SESSIONS / "current_state.md"
BUILD_FAILURE = SESSIONS / "pending_build_failure.md"
DOC_FEEDBACK = SESSIONS / "pending_feedback.md"
VALIDATE_DOC = ROOT / ".harness/scripts/validate_doc.py"
BUILD_SCRIPT = ROOT / ".harness/scripts/build_debug.py"
MAX_HISTORY = 5


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def load_sentinel() -> dict:
    if not SENTINEL.exists():
        return {
            "planGate": "pending",
            "buildGate": "pending",
            "testGate": "pending",
            "history": [],
        }
    return json.loads(SENTINEL.read_text(encoding="utf-8"))


def save_sentinel(state: dict) -> None:
    SESSIONS.mkdir(parents=True, exist_ok=True)
    SENTINEL.write_text(
        json.dumps(state, ensure_ascii=False, indent=2), encoding="utf-8"
    )


# ---- 执行文档校验门禁 ----
def run_doc_gate(doc_path: str) -> None:
    """调用 validate_doc.py --strict；不通过则写入反馈并 SystemExit。"""
    result = subprocess.run(
        [sys.executable, str(VALIDATE_DOC), doc_path, "--strict"],
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        feedback = result.stdout or result.stderr
        SESSIONS.mkdir(parents=True, exist_ok=True)
        DOC_FEEDBACK.write_text(
            f"# 文档门禁未通过\n\n时间：{now_iso()}\n\n```\n{feedback}\n```\n",
            encoding="utf-8",
        )
        raise SystemExit(f"文档门禁未通过，已阻止进入 coding：\n{feedback}")


def run_build() -> dict:
    r = subprocess.run(
        [sys.executable, str(BUILD_SCRIPT)],
        capture_output=True,
        text=True,
    )
    try:
        return json.loads(r.stdout)
    except json.JSONDecodeError:
        return {
            "overall": "failed",
            "stages": [],
            "error": f"build_debug.py 输出无法解析: {r.stdout[:500]} / {r.stderr[:500]}",
        }


def write_build_failure(task_id: str, build: dict) -> None:
    failed = [s for s in build.get("stages", []) if s["status"] != "passed"]
    stage = failed[0] if failed else {}
    raw_tail = (stage.get("stderrTail") or "").strip()
    tail = wrap_untrusted(raw_tail[-1200:], f"build-{stage.get('name', 'unknown')}") if raw_tail else "（空）"
    hint = None
    cfg_path = ROOT / ".harness/configs/build_stages.json"
    if cfg_path.exists():
        cfg = json.loads(cfg_path.read_text(encoding="utf-8"))
        for s in cfg.get("stages", []):
            if s["name"] == stage.get("name"):
                hint = s.get("hint")
                break
    lines = [
        f"# 打包失败 — {task_id}",
        "",
        f"- 时间：{now_iso()}",
        f"- 整体结果：{build.get('overall')}",
        f"- 失败阶段：`{stage.get('name', 'unknown')}`",
        f"- 状态：{stage.get('status')}（exit={stage.get('exitCode')}，耗时 {stage.get('durationSec')}s）",
        f"- 完整日志：`{build.get('logPath', 'n/a')}`",
        "",
        "## 错误摘要",
        "```",
        (stage.get("error") or "（无 error 字段）"),
        "```",
        "",
        "## stderr 尾部",
        "```",
        tail,
        "```",
        "",
        "## 修复线索",
        hint or "（配置中未提供 hint，请检查该阶段命令与工作目录。）",
        "",
        "## 下一步",
        "- 修复后重新运行：`python .harness/scripts/post_task.py --task-id "
        + task_id
        + "`",
        "- 不要手动把 `buildGate` 改为 `passed`；门禁只认打包脚本的退出码。",
        "",
    ]
    BUILD_FAILURE.write_text("\n".join(lines), encoding="utf-8")


def update_current_state(task_id: str, state: dict) -> None:
    stage = "building"
    if state.get("buildGate") == "passed":
        stage = "built（待测试）"
    elif state.get("buildGate") == "failed":
        stage = "build-failed"

    last = (state.get("history") or [{}])[0] if state.get("history") else {}
    lines = [
        "# 当前状态",
        "",
        f"- 任务：`{task_id}`",
        f"- 阶段：**{stage}**",
        f"- planGate：`{state.get('planGate')}`",
        f"- buildGate：`{state.get('buildGate')}`",
        f"- testGate：`{state.get('testGate')}`",
        f"- 上次打包：{last.get('finishedAt', 'n/a')}（{last.get('overall', 'n/a')}）",
    ]
    if state.get("buildGate") == "failed":
        lines.append("- 阻塞：见 `.harness/sessions/pending_build_failure.md`")
    if state.get("buildGate") == "passed" and state.get("lastArtifacts"):
        lines.append("- 产物：")
        for a in state["lastArtifacts"]:
            lines.append(f"  - `{a}`")
    lines.append("")
    CURRENT_STATE.write_text("\n".join(lines), encoding="utf-8")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--task-id", required=True)
    ap.add_argument("--doc-path", required=True, help="待校验的需求/修复文档路径")
    ap.add_argument("--skip-build", action="store_true")
    args = ap.parse_args()

    # 0. 文档门禁
    run_doc_gate(args.doc_path)

    state = load_sentinel()
    state["taskId"] = args.task_id

    if state.get("planGate") != "approved":
        print(f"[DENY] planGate={state.get('planGate')}，未批准的计划不允许进入打包。")
        return 1

    state["buildGate"] = "running"
    save_sentinel(state)

    if args.skip_build:
        build = {"overall": "skipped", "stages": [], "artifacts": []}
    else:
        build = run_build()

    finished_at = now_iso()
    record = {
        "finishedAt": finished_at,
        "overall": build.get("overall"),
        "stages": [
            {"name": s["name"], "status": s["status"], "exitCode": s.get("exitCode")}
            for s in build.get("stages", [])
        ],
        "logPath": build.get("logPath"),
    }
    state.setdefault("history", []).insert(0, record)
    state["history"] = state["history"][:MAX_HISTORY]

    if build.get("overall") == "passed":
        state["buildGate"] = "passed"
        state["lastArtifacts"] = build.get("artifacts", [])
        state["lastBuildLog"] = build.get("logPath")
        if BUILD_FAILURE.exists():
            BUILD_FAILURE.unlink()
        update_current_state(args.task_id, state)
        save_sentinel(state)
        print(
            f"[PASS] 打包成功，产物 {len(state['lastArtifacts'])} 个，进入 built 阶段。"
        )
        return 0

    state["buildGate"] = "failed"
    state["lastArtifacts"] = []
    write_build_failure(args.task_id, build)
    update_current_state(args.task_id, state)
    save_sentinel(state)
    print("[FAIL] 打包失败，详情见 .harness/sessions/pending_build_failure.md")
    return 1


if __name__ == "__main__":
    sys.exit(main())
