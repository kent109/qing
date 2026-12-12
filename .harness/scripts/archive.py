#!/usr/bin/env python3

"""
archive.py — 交付物归档

把一个已完成任务的文档、门禁结果、manifest 归档到 _archive/{taskId}/。
归档是"移动"而非"复制"：deliverables/ 中的文档归档后从活目录移除。
带保留策略：maxArchives / maxAgeDays 任一触发即清理最旧归档。

用法:
    python archive.py --task-id FEAT-20261203-0001-sales-report
"""

from __future__ import annotations

import argparse
import json
import shutil
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from datetime import datetime, timedelta, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SESSIONS = ROOT / ".harness/sessions"
DELIVERABLES = ROOT / ".harness/deliverables"
CONFIG_PATH = ROOT / ".harness/configs/archive.json"
SENTINEL = SESSIONS / "sentinel-state.json"


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def load_config() -> dict:
    defaults = {
        "archiveRoot": ".harness/_archive",
        "maxArchives": 50,
        "maxAgeDays": 180,
        "onCleanup": "delete",
    }
    if CONFIG_PATH.exists():
        defaults.update(json.loads(CONFIG_PATH.read_text(encoding="utf-8")))
    return defaults


def git_commit() -> str:
    try:
        r = subprocess.run(
            ["git", "rev-parse", "--short", "HEAD"],
            cwd=str(ROOT),
            capture_output=True,
            text=True, encoding="utf-8", errors="replace",
        )
        return r.stdout.strip() or "unknown"
    except Exception:
        return "unknown"


def find_deliverable(task_id: str) -> Path | None:
    """按 taskId 在 features/bugfixes 下查找文档。"""
    for sub in ("features", "bugfixes"):
        p = DELIVERABLES / sub / f"{task_id}.md"
        if p.exists():
            return p
    return None


def collect_gate_results() -> dict:
    """收集三个门禁的结果文件内容。"""
    out = {}
    for name in (
        "review-gate-result.json",
        "review-semantic.json",
        "test-gate-result.json",
    ):
        p = SESSIONS / name
        if p.exists():
            try:
                out[name] = json.loads(p.read_text(encoding="utf-8"))
            except json.JSONDecodeError:
                out[name] = {"_raw": p.read_text(encoding="utf-8")[:2000]}
    return out


def build_manifest(task_id: str, doc: Path, gates: dict, sentinel: dict) -> dict:
    return {
        "taskId": task_id,
        "archivedAt": now_iso(),
        "gitCommit": git_commit(),
        "sourceDoc": str(doc.relative_to(ROOT)),
        "gateVerdicts": {
            "reviewGate": sentinel.get("reviewGate"),
            "testGate": sentinel.get("testGate"),
            "buildGate": sentinel.get("buildGate"),
        },
        "artifacts": sentinel.get("lastArtifacts", []),
        "buildHistory": (sentinel.get("history") or [])[:3],
        "files": [],
    }


def archive_task(task_id: str, cfg: dict) -> int:
    archive_root = ROOT / cfg["archiveRoot"]
    target = archive_root / task_id

    doc = find_deliverable(task_id)
    if doc is None:
        print(f"[FAIL] 未在 deliverables/ 中找到 {task_id}.md", file=sys.stderr)
        return 1

    # 幂等：已存在则先移除旧归档，重新生成
    if target.exists():
        shutil.rmtree(target)
    target.mkdir(parents=True)

    sentinel = (
        json.loads(SENTINEL.read_text(encoding="utf-8")) if SENTINEL.exists() else {}
    )
    gates = collect_gate_results()
    manifest = build_manifest(task_id, doc, gates, sentinel)

    # 1. 移动需求文档
    shutil.move(str(doc), str(target / doc.name))
    manifest["files"].append(doc.name)

    # 2. 复制门禁结果（保留 sessions 中的原件，供追溯）
    for name, content in gates.items():
        dst = target / name
        dst.write_text(
            json.dumps(content, ensure_ascii=False, indent=2), encoding="utf-8"
        )
        manifest["files"].append(name)

    # 3. 写 manifest
    (target / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    manifest["files"].append("manifest.json")

    print(
        f"[OK] 已归档到 {target.relative_to(ROOT)}（{len(manifest['files'])} 个文件）"
    )
    return 0


def cleanup(cfg: dict) -> None:
    """按 maxArchives / maxAgeDays 清理最旧归档。"""
    archive_root = ROOT / cfg["archiveRoot"]
    if not archive_root.exists():
        return

    archives = sorted(
        (p for p in archive_root.iterdir() if p.is_dir()),
        key=lambda p: p.stat().st_mtime,
    )

    to_remove: list[Path] = []

    # 按数量清理
    max_n = cfg.get("maxArchives", 50)
    if len(archives) > max_n:
        to_remove.extend(archives[: len(archives) - max_n])

    # 按时间清理
    max_age = cfg.get("maxAgeDays", 180)
    cutoff = datetime.now(timezone.utc) - timedelta(days=max_age)
    for p in archives:
        mtime = datetime.fromtimestamp(p.stat().st_mtime, tz=timezone.utc)
        if mtime < cutoff and p not in to_remove:
            to_remove.append(p)

    for p in to_remove:
        if cfg.get("onCleanup") == "compress":
            shutil.make_archive(
                str(p), "gztar", root_dir=str(p.parent), base_dir=p.name
            )
            shutil.rmtree(p)
            print(f"[CLEAN] 已压缩 {p.name}")
        else:
            shutil.rmtree(p)
            print(f"[CLEAN] 已删除 {p.name}")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--task-id", required=True)
    ap.add_argument("--no-cleanup", action="store_true")
    args = ap.parse_args()

    cfg = load_config()
    rc = archive_task(args.task_id, cfg)
    if rc == 0 and not args.no_cleanup:
        cleanup(cfg)
    return rc


if __name__ == "__main__":
    sys.exit(main())
