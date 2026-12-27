#!/usr/bin/env python3

"""
stop_service.py — 停止 deploy_gate 启动的本地调试服务

解决 Windows 上"调试实例锁住 jar/APK → mvn clean / gradle 删不掉产物"的打包卡点：
打包前先停掉 deploy_gate 以 pid 文件登记的常驻进程。

用法:
    python .harness/scripts/stop_service.py                 # 停所有登记中的服务（backend/frontend）
    python .harness/scripts/stop_service.py --target backend  # 只停指定目标

安全边界：
  PID 来源仅限 deploy_gate 自己写入的 pid 文件（configs/deploy_targets.json 的 pidFile），
  不接受 --pid 等外部传入的进程号——杜绝误杀非 harness 进程（如 IDE 语言服务）。
  命令以 python .harness/scripts/ 前缀在沙箱白名单内，opencode 可原生执行，无需人工审批。

退出码: 0=全部已停止/本无运行进程, 1=存在无法终止的进程。
输出 JSON 到 stdout（供门禁脚本与模型判读）。
"""

from __future__ import annotations

import argparse
import json
import sys

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from deploy_gate import ROOT, load_config, stop_existing


def main() -> int:
    ap = argparse.ArgumentParser(description="停止 deploy_gate 登记的本地调试服务")
    ap.add_argument("--target", action="append", default=[], help="只处理指定目标（可多次传入），默认全部")
    args = ap.parse_args()

    cfg = load_config()
    targets = cfg.get("targets", [])
    if args.target:
        targets = [t for t in targets if t.get("name") in set(args.target)]
        missing = set(args.target) - {t.get("name") for t in targets}
        if missing:
            print(json.dumps({"overall": "failed", "error": f"未知部署目标: {sorted(missing)}"}, ensure_ascii=False))
            return 1

    results = []
    for t in targets:
        pid_file_rel = t.get("pidFile")
        if not pid_file_rel:
            continue  # oneshot 类目标（如 android）无常驻进程
        pid_file = ROOT / pid_file_rel
        pid = None
        if pid_file.exists():
            try:
                pid = int(pid_file.read_text().strip())
            except ValueError:
                pid = None
        stop_existing(pid_file)
        alive = False
        if pid is not None:
            from deploy_gate import _pid_alive

            alive = _pid_alive(pid)
        results.append({
            "target": t["name"],
            "pid": pid,
            "stopped": pid is not None and not alive,
            "note": "" if pid is not None else "无运行中的服务（pid 文件不存在）",
        })

    overall = "passed" if all(r["stopped"] or r["pid"] is None for r in results) else "failed"
    print(json.dumps({"overall": overall, "results": results}, ensure_ascii=False, indent=2))
    return 0 if overall == "passed" else 1


if __name__ == "__main__":
    sys.exit(main())
