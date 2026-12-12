#!/usr/bin/env python3

"""
build_debug.py — 确定性打包执行器

串行执行 build_stages.json 中的每个阶段，逐条检查退出码与产物。
输出 JSON 结果到 stdout，完整日志写入 .harness/logs/。
退出码: 0=全部成功, 1=有失败/超时/产物缺失。
"""

from __future__ import annotations

import json
import shutil
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
import time
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]  # .harness/scripts/ -> 项目根
CONFIG_PATH = ROOT / ".harness/configs/build_stages.json"


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def resolve_cmd(cmd: list[str], cwd: Path) -> list[str]:
    """Windows 适配：./gradlew 替换为 gradlew.bat；PATH 上的命令
    （如 mvn 实为 mvn.cmd 批处理）经 which 解析为带扩展名的完整路径，
    否则 CreateProcess 直接 spawn 会报 WinError 2。"""
    if sys.platform == "win32" and cmd and cmd[0] == "./gradlew":
        bat = cwd / "gradlew.bat"
        if bat.exists():
            return [str(bat)] + cmd[1:]
    if sys.platform == "win32" and cmd:
        which = shutil.which(cmd[0])
        if which:
            return [which] + cmd[1:]
    return cmd


def collect_artifacts(cwd: Path, patterns: list[str]) -> list[str]:
    """按 glob 收集产物，返回相对项目根的路径列表。"""
    found: list[str] = []
    for pat in patterns:
        base = cwd
        # 支持 dist/**/* 这种递归模式
        for p in base.glob(pat):
            if p.is_file():
                try:
                    found.append(str(p.relative_to(ROOT)))
                except ValueError:
                    found.append(str(p))
    return sorted(set(found))


def run_stage(stage: dict, log_fh) -> dict:
    name = stage["name"]
    cwd = (ROOT / stage["cwd"]).resolve()
    # 命令统一为 POSIX 写法（./gradlew），Windows 适配由 resolve_cmd 完成
    base_cmd = stage["cmd"]
    cmd = resolve_cmd(base_cmd, cwd)
    timeout = stage.get("timeout", 300)

    log_fh.write(f"\n===== [{name}] {now_iso()} =====\n")
    log_fh.write(f"cwd: {cwd}\ncmd: {' '.join(cmd)}\n")
    log_fh.flush()

    if not cwd.exists():
        return {
            "name": name,
            "status": "failed",
            "exitCode": None,
            "durationSec": 0.0,
            "error": f"工作目录不存在: {cwd}",
            "stdoutTail": "",
            "stderrTail": "",
            "artifacts": [],
        }

    started = time.monotonic()
    try:
        r = subprocess.run(
            cmd,
            cwd=str(cwd),
            capture_output=True,
            text=True, encoding="utf-8", errors="replace",
            timeout=timeout,
        )
    except subprocess.TimeoutExpired as e:
        duration = round(time.monotonic() - started, 2)
        out = (e.stdout or "") if isinstance(e.stdout, str) else ""
        err = (e.stderr or "") if isinstance(e.stderr, str) else ""
        log_fh.write(f"TIMEOUT after {timeout}s\n{out}\n{err}\n")
        return {
            "name": name,
            "status": "timeout",
            "exitCode": None,
            "durationSec": duration,
            "error": f"超时 {timeout}s",
            "stdoutTail": out[-1500:],
            "stderrTail": err[-1500:],
            "artifacts": [],
        }
    except Exception as e:  # noqa: BLE001 — 启动失败也要被记录
        duration = round(time.monotonic() - started, 2)
        log_fh.write(f"LAUNCH_ERROR: {e}\n")
        return {
            "name": name,
            "status": "failed",
            "exitCode": None,
            "durationSec": duration,
            "error": f"启动失败: {e}",
            "stdoutTail": "",
            "stderrTail": "",
            "artifacts": [],
        }

    duration = round(time.monotonic() - started, 2)
    log_fh.write(f"exit={r.returncode} duration={duration}s\n")
    log_fh.write(f"--- stdout ---\n{r.stdout}\n--- stderr ---\n{r.stderr}\n")
    log_fh.flush()

    artifacts = collect_artifacts(cwd, stage.get("artifacts", []))
    if r.returncode == 0 and stage.get("artifacts") and not artifacts:
        return {
            "name": name,
            "status": "failed",
            "exitCode": 0,
            "durationSec": duration,
            "error": f"命令成功但未找到期望产物: {stage['artifacts']}",
            "stdoutTail": r.stdout[-1500:],
            "stderrTail": r.stderr[-1500:],
            "artifacts": [],
        }

    return {
        "name": name,
        "status": "passed" if r.returncode == 0 else "failed",
        "exitCode": r.returncode,
        "durationSec": duration,
        "error": None if r.returncode == 0 else f"退出码 {r.returncode}",
        "stdoutTail": r.stdout[-1500:],
        "stderrTail": r.stderr[-1500:],
        "artifacts": artifacts,
    }


def main() -> int:
    if not CONFIG_PATH.exists():
        print(json.dumps({"overall": "failed", "error": f"配置不存在: {CONFIG_PATH}"}))
        return 1

    cfg = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
    log_dir = ROOT / cfg.get("logDir", ".harness/logs")
    log_dir.mkdir(parents=True, exist_ok=True)
    ts = datetime.now().strftime("%Y%m%d-%H%M%S")
    log_path = log_dir / f"build-{ts}.log"

    started_at = now_iso()
    results: list[dict] = []

    with log_path.open("w", encoding="utf-8") as log_fh:
        log_fh.write(f"build_debug started at {started_at}\n")
        for stage in cfg["stages"]:
            res = run_stage(stage, log_fh)
            results.append(res)
            if res["status"] != "passed" and not cfg.get("continueOnFailure", False):
                log_fh.write(f"\n[STOP] 阶段 {res['name']} 失败，终止后续阶段。\n")
                break

    finished_at = now_iso()
    overall = (
        "passed"
        if all(r["status"] == "passed" for r in results)
        and len(results) == len(cfg["stages"])
        else "failed"
    )
    output = {
        "overall": overall,
        "startedAt": started_at,
        "finishedAt": finished_at,
        "logPath": str(log_path.relative_to(ROOT)),
        "stages": results,
        "artifacts": [a for r in results for a in r["artifacts"]],
    }
    print(json.dumps(output, indent=2))
    return 0 if overall == "passed" else 1


if __name__ == "__main__":
    sys.exit(main())
