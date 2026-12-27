#!/usr/bin/env python3

"""
build_debug.py — 确定性打包执行器（变更范围感知）

按 build_stages.json 串行执行阶段，逐条检查退出码与产物。
变更范围感知：默认只构建 sourceRoots 被本次 diff 命中的栈（人工验证只改
Android 时不再连带重跑 backend/frontend）；diff 不命中任何栈时回退全量；
--all 强制全量构建，--dry-run 只输出选中的栈不执行。
输出 JSON 结果到 stdout，完整日志写入 .harness/logs/。
退出码: 0=全部成功, 1=有失败/超时/产物缺失。
"""

from __future__ import annotations

import argparse
import fnmatch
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
DEPLOY_CONFIG = ROOT / ".harness/configs/deploy_targets.json"


def stop_running_services(stages: list[dict], log_fh) -> list[dict]:
    """打包前停止 deploy_gate 登记的本地调试服务。

    背景（两次实证的卡点）：deliver.py --preview 启动的调试实例会锁住
    target/*.jar，下一次 mvn clean 第一步就删不掉产物导致打包失败；
    而沙箱白名单不含 taskkill，模型无法自行终止进程。
    deploy_gate 的 stop_existing 在部署阶段才执行，永远晚于打包——
    所以必须在打包前主动清理。

    安全边界：PID 只来自 harness 自己登记的 pid 文件
    （deploy_targets.json 的 pidFile），不接受外部传入，杜绝误杀
    IDE 语言服务等非 harness 进程。"""
    if not DEPLOY_CONFIG.exists():
        return []
    try:
        targets = json.loads(DEPLOY_CONFIG.read_text(encoding="utf-8")).get("targets", [])
    except (json.JSONDecodeError, OSError):
        return []
    pid_by_name = {t.get("name"): t.get("pidFile") for t in targets if t.get("pidFile")}

    from deploy_gate import stop_existing, _pid_alive

    stopped: list[dict] = []
    for stage in stages:
        rel = pid_by_name.get(stage["name"])
        if not rel:
            continue
        pid_file = ROOT / rel
        pid = None
        if pid_file.exists():
            try:
                pid = int(pid_file.read_text().strip())
            except ValueError:
                pid = None
        stop_existing(pid_file)
        alive = pid is not None and _pid_alive(pid)
        entry = {"target": stage["name"], "pid": pid, "stopped": pid is not None and not alive}
        stopped.append(entry)
        log_fh.write(f"[pre-stop] {stage['name']}: pid={pid} stopped={entry['stopped']}\n")
    return stopped


def changed_files() -> list[str]:
    """本次工作区变更文件（相对 HEAD 的修改 + 未跟踪文件），统一正斜杠相对路径。"""
    files: list[str] = []
    r = subprocess.run(
        ["git", "diff", "--name-only", "HEAD"],
        cwd=str(ROOT),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if r.returncode != 0:
        r = subprocess.run(
            ["git", "diff", "--name-only"],
            cwd=str(ROOT),
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
    files.extend(l.strip().replace("\\", "/") for l in r.stdout.splitlines() if l.strip())
    u = subprocess.run(
        ["git", "ls-files", "--others", "--exclude-standard"],
        cwd=str(ROOT),
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    files.extend(
        l.strip().replace("\\", "/") for l in u.stdout.splitlines() if l.strip()
    )
    return sorted(set(files))


def match_roots(files: list[str], roots: list[str]) -> list[str]:
    """返回命中 roots 的变更文件。roots 支持目录前缀（app/backend/src）与 glob。"""
    hits: list[str] = []
    for f in files:
        for raw in roots:
            p = raw.replace("\\", "/").rstrip("/")
            if not p:
                continue
            if any(ch in p for ch in "*?["):
                if fnmatch.fnmatch(f, p):
                    hits.append(f)
                    break
            elif f == p or f.startswith(p + "/"):
                hits.append(f)
                break
    return hits


def select_stages(stages: list[dict], files: list[str], force_all: bool) -> tuple[list[dict], dict]:
    """按变更文件选栈。返回 (selected, meta)。"""
    if force_all:
        return list(stages), {"mode": "all", "changedFiles": len(files)}
    selected = []
    hit_map: dict[str, list[str]] = {}
    for stage in stages:
        hits = match_roots(files, stage.get("sourceRoots", []))
        if hits:
            selected.append(stage)
            hit_map[stage["name"]] = hits
    if not selected:
        # 无栈级源码命中（例如仅改文档 / harness 脚本 / 资源外文件）：
        # 回退全量，保持交付产物完整与产物新鲜度判据语义不变
        return list(stages), {"mode": "fallback-all", "changedFiles": len(files)}
    skipped = [s["name"] for s in stages if s not in selected]
    return selected, {
        "mode": "changed-only",
        "changedFiles": len(files),
        "hits": hit_map,
        "skippedStages": skipped,
    }


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def resolve_cmd(cmd: list[str], cwd: Path) -> list[str]:
    """Windows 适配：./gradlew 替换为 gradlew.bat；PATH 上的命令
    （如 mvn 实为 mvn.cmd 批处理）经 which 解析为带扩展名的完整路径，
    否则 CreateProcess 直接 spawn 会报 WinError 2。
    批处理文件（.bat/.cmd）必须经 cmd.exe /c 包装执行——直接 spawn
    会静默瞬退（exit=0、零输出、30ms），打包根本没发生。"""
    if sys.platform == "win32" and cmd and cmd[0] == "./gradlew":
        bat = cwd / "gradlew.bat"
        if bat.exists():
            return ["cmd", "/c", str(bat)] + cmd[1:]
    if sys.platform == "win32" and cmd:
        which = shutil.which(cmd[0])
        if which:
            cmd = [which] + cmd[1:]
    if sys.platform == "win32" and cmd and cmd[0].lower().endswith((".bat", ".cmd")):
        return ["cmd", "/c"] + cmd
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


def newest_source_mtime(root_globs: list[str]) -> float:
    """stage sourceRoots 下最新源码修改时间（排除构建产物目录）。
    产物新鲜度的正确判据：产物 mtime >= 最新源码 mtime。
    既拦"旧包当新包"（源码已改、构建没跑），又不误伤 gradle UP-TO-DATE
    的合法缓存复用（源码没变、产物不重写）。"""
    newest = 0.0
    for pattern in root_globs:
        base = ROOT / pattern.replace("**", "").rstrip("/\\") or ROOT
        if not base.is_dir():
            continue
        for p in base.rglob("*"):
            if p.is_file() and not any(
                part in ("build", "target", "dist", ".gradle", "node_modules")
                for part in p.parts
            ):
                try:
                    newest = max(newest, p.stat().st_mtime)
                except OSError:
                    pass
    return newest


def archive_artifacts(stage: dict, artifacts: list[str]) -> list[str]:
    """将构建产物复制到 artifactRoot（统一交付归档）。
    目录结构：<stack>/<相对 stage cwd 的路径>，保留内部层次
    （如 frontend/dist/assets/*.js → build-artifacts/frontend/assets/*.js），
    dist 这类带相对引用的产物不能拍平。同名覆盖。返回归档相对路径列表。"""
    cfg = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
    artifact_root = ROOT / cfg.get("artifactRoot", ".harness/build-artifacts")
    artifact_root.mkdir(parents=True, exist_ok=True)
    stack = stage.get("name", "unknown")
    cwd_prefix = (stage.get("cwd", "").strip("/") + "/") or ""
    archived: list[str] = []
    for rel in artifacts:
        src = ROOT / rel
        if not src.is_file():
            continue
        rel_in_stack = rel.replace("\\", "/")
        if cwd_prefix and rel_in_stack.startswith(cwd_prefix):
            rel_in_stack = rel_in_stack[len(cwd_prefix):]
        dest = artifact_root / stack / rel_in_stack
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dest)
        archived.append(str(dest.relative_to(ROOT)))
    return archived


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
    started_wall = time.time()  # 产物新鲜度基准（墙钟，跨进程可比）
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

    # 产物新鲜度校验（正确判据 = 产物晚于最新源码修改）：
    # 批处理瞬退、缓存假命中、跳过真实构建都会在这里被拦下。
    if r.returncode == 0 and artifacts:
        source_roots = stage.get("sourceRoots", [])
        if source_roots:
            src_mtime = newest_source_mtime(source_roots)
            stale = [
                a for a in artifacts
                if src_mtime and (ROOT / a).stat().st_mtime < src_mtime
            ]
            stale_reason = f"产物早于最新源码修改（源 mtime={src_mtime:.0f}）"
        else:
            stale = [
                a for a in artifacts
                if (ROOT / a).stat().st_mtime < started_wall - 1
            ]
            stale_reason = "产物早于本次构建开始时间（未配置 sourceRoots，退回构建起点判据）"
        if stale:
            return {
                "name": name,
                "status": "failed",
                "exitCode": 0,
                "durationSec": duration,
                "error": (
                    f"{stale_reason}，疑似旧包/构建未实际执行: {stale}。"
                    f"命令 {' '.join(cmd)} 疑似未真实运行（duration={duration}s）。"
                ),
                "stdoutTail": r.stdout[-1500:],
                "stderrTail": r.stderr[-1500:],
                "artifacts": [],
            }

    archived: list[str] = []
    if r.returncode == 0 and artifacts:
        archived = archive_artifacts(stage, artifacts)
        log_fh.write(f"archived: {archived}\n")

    return {
        "name": name,
        "status": "passed" if r.returncode == 0 else "failed",
        "exitCode": r.returncode,
        "durationSec": duration,
        "error": None if r.returncode == 0 else f"退出码 {r.returncode}",
        "stdoutTail": r.stdout[-1500:],
        "stderrTail": r.stderr[-1500:],
        "artifacts": artifacts,
        "archived": archived,
    }


def main() -> int:
    ap = argparse.ArgumentParser(description="确定性打包执行器（变更范围感知）")
    ap.add_argument("--all", action="store_true", help="忽略变更范围，强制构建全部栈")
    ap.add_argument("--dry-run", action="store_true", help="只输出选中的栈，不执行构建")
    args = ap.parse_args()

    if not CONFIG_PATH.exists():
        print(json.dumps({"overall": "failed", "error": f"配置不存在: {CONFIG_PATH}"}))
        return 1

    cfg = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
    all_stages = cfg["stages"]
    files = changed_files()
    selected, meta = select_stages(all_stages, files, args.all)

    if args.dry_run:
        print(
            json.dumps(
                {
                    "dryRun": True,
                    "selectedStages": [s["name"] for s in selected],
                    "meta": meta,
                },
                ensure_ascii=False,
                indent=2,
            )
        )
        return 0

    log_dir = ROOT / cfg.get("logDir", ".harness/logs")
    log_dir.mkdir(parents=True, exist_ok=True)
    ts = datetime.now().strftime("%Y%m%d-%H%M%S")
    log_path = log_dir / f"build-{ts}.log"

    started_at = now_iso()
    results: list[dict] = []

    with log_path.open("w", encoding="utf-8") as log_fh:
        log_fh.write(
            f"build_debug started at {started_at}; "
            f"selection={meta.get('mode')} selected={[s['name'] for s in selected]} "
            f"skipped={meta.get('skippedStages', [])}\n"
        )
        stopped_services = stop_running_services(selected, log_fh)
        for stage in selected:
            res = run_stage(stage, log_fh)
            results.append(res)
            if res["status"] != "passed" and not cfg.get("continueOnFailure", False):
                log_fh.write(f"\n[STOP] 阶段 {res['name']} 失败，终止后续阶段。\n")
                break

    finished_at = now_iso()
    overall = (
        "passed"
        if all(r["status"] == "passed" for r in results)
        and len(results) == len(selected)
        else "failed"
    )
    output = {
        "overall": overall,
        "selection": meta,
        "startedAt": started_at,
        "finishedAt": finished_at,
        "logPath": str(log_path.relative_to(ROOT)),
        "stages": results,
        "stoppedServices": stopped_services,
        "artifacts": [a for r in results for a in r["artifacts"]],
    }
    print(json.dumps(output, indent=2))
    return 0 if overall == "passed" else 1


if __name__ == "__main__":
    sys.exit(main())
