#!/usr/bin/env python3

"""
deploy_gate.py — 按技术栈拆分部署门禁（本地 debug 真实运行）

支持两种部署模式:
  - oneshot: 执行命令，退出码判定
  - service: 后台启动常驻进程，健康检查通过才算成功；重复部署先停旧进程

用法:
    python deploy_gate.py --env debug --task-id FEAT-...
"""

from __future__ import annotations

import argparse
import fnmatch
import glob as globmod
import json
import os
import shutil
import signal
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
import time
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from sentinel import load as load_sentinel, update as update_sentinel

ROOT = Path(__file__).resolve().parents[2]
CONFIG = ROOT / ".harness/configs/deploy_targets.json"
SESSIONS = ROOT / ".harness/sessions"
SENTINEL = SESSIONS / "sentinel-state.json"
FAILURE = SESSIONS / "pending_deploy_failure.md"
QUICK_FLAG = SESSIONS / "quick-mode.flag"


def now_iso() -> str:
    return datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds")


def load_config() -> dict:
    if not CONFIG.exists():
        raise SystemExit(f"部署配置不存在: {CONFIG}")
    return json.loads(CONFIG.read_text(encoding="utf-8"))


def run(cmd: list[str], cwd: Path, timeout: int = 300) -> subprocess.CompletedProcess:
    try:
        return subprocess.run(
            cmd, cwd=str(cwd), capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout
        )
    except subprocess.TimeoutExpired:
        return subprocess.CompletedProcess(
            cmd, returncode=124, stdout="", stderr=f"超时 {timeout}s"
        )


def expand_glob_args(cmd: list[str], cwd: Path) -> list[str]:
    """展开 target/*.jar 这类 glob，返回相对于 cwd 的路径。"""
    expanded = []
    for arg in cmd:
        if "*" in arg or "?" in arg:
            matches = sorted(globmod.glob(str(cwd / arg)))
            if matches:
                expanded.extend(os.path.relpath(m, cwd) for m in matches)
                continue
        expanded.append(arg)
    return expanded


def quick_changed_files() -> list[str]:
    """quick 模式：按当前工作区 app/** 变更（修改 + 未跟踪）选栈，不读取 sentinel。"""
    files: list[str] = []
    r = run(["git", "diff", "--name-only", "HEAD"], ROOT)
    if r.returncode == 0:
        files.extend(l.strip().replace("\\", "/") for l in r.stdout.splitlines() if l.strip())
    u = run(["git", "ls-files", "--others", "--exclude-standard"], ROOT)
    if u.returncode == 0:
        files.extend(l.strip().replace("\\", "/") for l in u.stdout.splitlines() if l.strip())
    return sorted({f for f in files if f.startswith("app/")})


def changed_files() -> list[str]:
    # quick 模式（sessions/quick-mode.flag 存在）：以当前工作区 app/** 变更为准，
    # 避免上一次标准任务的 sentinel.changedFiles 误选栈
    if QUICK_FLAG.exists():
        return quick_changed_files()
    # 优先读 sentinel.changedFiles（commit 后 git diff 为空）
    s = load_sentinel()
    v = s.get("changedFiles")
    if isinstance(v, list):
        return [str(x) for x in v if str(x).strip()]
    if isinstance(v, str) and v.strip():
        # 防御：写入方（如宿主 shell 吞引号）可能把数组写成字符串，尝试还原
        text = v.strip()
        if text.startswith("["):
            try:
                parsed = json.loads(text)
                if isinstance(parsed, list):
                    return [str(x) for x in parsed if str(x).strip()]
            except json.JSONDecodeError:
                pass
        return [text]
    if v:
        return [str(v)]
    # 回退：最近一次 commit
    r = run(["git", "diff", "--name-only", "HEAD~1"], ROOT)
    if r.returncode == 0:
        return [l.strip() for l in r.stdout.splitlines() if l.strip()]
    # 再回退：工作区
    r = run(["git", "diff", "--name-only"], ROOT)
    return [l.strip() for l in r.stdout.splitlines() if l.strip()]


def match_roots(files: list[str], roots: list[str]) -> list[str]:
    hits = []
    for f in files:
        for pat in roots:
            if fnmatch.fnmatch(f, pat) or fnmatch.fnmatch(f, pat.rstrip("/**") + "/*"):
                hits.append(f)
                break
    return hits


def check_approval(sentinel: dict, env_cfg: dict) -> bool:
    if not env_cfg.get("requiresApproval"):
        return True
    key = env_cfg.get("approvalKey")
    if not key:
        return False
    return sentinel.get(key) is True


def port_offset() -> int:
    """多 worktree 并行开发时的端口偏移：HARNESS_PORT_OFFSET 环境变量（非负整数，默认 0）。"""
    raw = os.environ.get("HARNESS_PORT_OFFSET", "").strip()
    try:
        return max(0, int(raw)) if raw else 0
    except ValueError:
        return 0


def apply_port(args_list: list[str], port: int) -> list[str]:
    """把 cmd / healthCheck 里的 {port} 占位符替换为生效端口。"""
    return [a.replace("{port}", str(port)) for a in args_list]


def _pid_alive(pid: int) -> bool:
    try:
        os.kill(pid, 0)
        return True
    except (OSError, SystemError, ValueError):
        # Python 3.12 起 Windows 上 os.kill 的部分错误以 SystemError 包装抛出
        # （"returned a result with an exception set"），仅接 OSError 会击穿。
        return False


def stop_existing(pid_file: Path) -> None:
    """停止旧进程：SIGTERM → 最多等 10 秒 → SIGKILL。
    Windows 上 os.kill 对已死进程抛 OSError(WinError 87) 而非
    ProcessLookupError，且 3.12 起部分错误被包装为 SystemError，
    所有信号调用统一按 (OSError, SystemError) 兜底。"""
    if not pid_file.exists():
        return
    try:
        pid = int(pid_file.read_text().strip())
    except ValueError:
        pid_file.unlink(missing_ok=True)
        return
    if _pid_alive(pid):
        try:
            os.kill(pid, signal.SIGTERM)
        except (OSError, SystemError):
            pass
        for _ in range(20):
            time.sleep(0.5)
            if not _pid_alive(pid):
                break
        if _pid_alive(pid):
            try:
                os.kill(pid, signal.SIGKILL)
            except (OSError, SystemError):
                pass
    pid_file.unlink(missing_ok=True)


def newest_source_mtime(root_globs: list[str]) -> float:
    """changeRoots 下最新源码修改时间——旧产物检测的基准。"""
    newest = 0.0
    for pattern in root_globs:
        base = pattern.replace("**", "").rstrip("/\\") or "."
        for p in (ROOT / base).rglob("*") if (ROOT / base).is_dir() else []:
            if p.is_file() and not any(
                part in ("build", "target", "dist", ".gradle", "node_modules")
                for part in p.parts
            ):
                try:
                    newest = max(newest, p.stat().st_mtime)
                except OSError:
                    pass
    return newest


def deploy_oneshot(target: dict, cwd: Path) -> dict:
    # 产物新鲜度校验：配置了 artifactGlob 的目标（如 android APK），
    # 产物必须存在且晚于 changeRoots 下任何源码修改，否则拒绝部署。
    # 没有 "部署" 动作的目标（cmd=["true"]）也必须过这道校验——
    # "打包成功即部署成功" 的前提是产物真的是新的。
    artifact_globs = target.get("artifactGlob", [])
    if artifact_globs:
        found: list[Path] = []
        for pat in artifact_globs:
            found.extend(p for p in cwd.glob(pat) if p.is_file())
        if not found:
            return {
                "name": target["name"],
                "status": "failed",
                "exitCode": 1,
                "error": f"未找到部署产物: {artifact_globs}（打包门禁未产出或未运行）",
            }
        src_mtime = newest_source_mtime(target.get("changeRoots", []))
        artifact = max(found, key=lambda p: p.stat().st_mtime)
        if src_mtime and artifact.stat().st_mtime < src_mtime:
            return {
                "name": target["name"],
                "status": "failed",
                "exitCode": 1,
                "error": (
                    f"产物 {artifact.name} 早于最新源码修改，拒绝部署旧包。"
                    f"请重跑打包门禁（post_task.py / build_debug.py）。"
                ),
            }
        # 物理动作：产物归档到 artifactRoot/<stack>/，与 build_debug 统一归档结构
        artifact_root = ROOT / ".harness/build-artifacts" / target["name"]
        artifact_root.mkdir(parents=True, exist_ok=True)
        dest = artifact_root / artifact.name
        shutil.copy2(artifact, dest)
        return {
            "name": target["name"],
            "status": "passed",
            "exitCode": 0,
            "note": target.get("note", ""),
            "artifact": str(dest.relative_to(ROOT)),
        }

    cmd = expand_glob_args(target["cmd"], cwd)
    r = run(cmd, cwd)
    if r.returncode != 0:
        return {
            "name": target["name"],
            "status": "failed",
            "exitCode": r.returncode,
            "stderrTail": r.stderr[-1000:],
        }
    return {
        "name": target["name"],
        "status": "passed",
        "exitCode": 0,
        "note": target.get("note", ""),
    }


def deploy_service(target: dict, cwd: Path) -> dict:
    pid_file = ROOT / target["pidFile"]
    log_file = ROOT / target["logFile"]
    log_file.parent.mkdir(parents=True, exist_ok=True)

    stop_existing(pid_file)

    pre = target.get("preCmd")
    if pre:
        r = run(expand_glob_args(pre, cwd), cwd)
        if r.returncode != 0:
            return {
                "name": target["name"],
                "status": "failed",
                "exitCode": r.returncode,
                "stderrTail": r.stderr[-1000:],
            }

    cmd = expand_glob_args(target["cmd"], cwd)
    base_port = target.get("port")
    off = port_offset()
    eff_port = (base_port + off) if isinstance(base_port, int) else None
    if eff_port:
        cmd = apply_port(cmd, eff_port)
    log_fh = open(log_file, "a", encoding="utf-8")
    proc = subprocess.Popen(
        cmd,
        cwd=str(cwd),
        stdout=log_fh,
        stderr=log_fh,
        start_new_session=True,
    )
    pid_file.write_text(str(proc.pid))

    health = target.get("healthCheck")
    if health and eff_port:
        health = apply_port(health, eff_port)
    timeout = target.get("healthCheckTimeout", 60)
    if health:
        deadline = time.time() + timeout
        while time.time() < deadline:
            if proc.poll() is not None:
                log_fh.close()
                return {
                    "name": target["name"],
                    "status": "failed",
                    "error": f"进程提前退出 exit={proc.returncode}，日志见 {log_file.relative_to(ROOT)}",
                }
            r = subprocess.run(health, capture_output=True, text=True, encoding="utf-8", errors="replace")
            if r.returncode == 0:
                log_fh.close()
                return {
                    "name": target["name"],
                    "status": "passed",
                    "pid": proc.pid,
                    "logFile": str(log_file.relative_to(ROOT)),
                }
            time.sleep(2)
        proc.terminate()
        log_fh.close()
        return {
            "name": target["name"],
            "status": "failed",
            "error": f"健康检查超时 {timeout}s，日志见 {log_file.relative_to(ROOT)}",
        }

    log_fh.close()
    return {
        "name": target["name"],
        "status": "passed",
        "pid": proc.pid,
        "logFile": str(log_file.relative_to(ROOT)),
    }


def write_failure(task_id: str, results: list[dict]) -> None:
    failed = [r for r in results if r["status"] == "failed"]
    if not failed:
        if FAILURE.exists():
            FAILURE.unlink()
        return
    lines = [f"# 部署失败 — {task_id}", f"\n时间：{now_iso()}\n"]
    for r in failed:
        lines += [
            f"## {r['name']} — failed",
            f"- exitCode: {r.get('exitCode')}",
            f"- error: {r.get('error', 'n/a')}",
            "```",
            (r.get("stderrTail") or r.get("error") or "（空）")[-1000:],
            "```",
            "",
        ]
    FAILURE.write_text("\n".join(lines), encoding="utf-8")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--env", required=True, choices=["debug", "production"])
    ap.add_argument("--task-id", required=True)
    args = ap.parse_args()

    cfg = load_config()
    env_cfg = cfg["environments"].get(args.env)
    if not env_cfg:
        raise SystemExit(f"未定义环境: {args.env}")

    sentinel = load_sentinel()
    if not env_cfg.get("autoOnPush") and not check_approval(sentinel, env_cfg):
        print(
            f"[DENY] 环境 {args.env} 未配置自动部署，且缺少审批状态 "
            f"`{env_cfg.get('approvalKey')}`。拒绝部署。",
            file=sys.stderr,
        )
        return 1

    files = changed_files()
    results = []
    for target in cfg["targets"]:
        if args.env not in target.get("environments", []):
            continue
        hits = match_roots(files, target.get("changeRoots", []))
        if not hits:
            results.append({"name": target["name"], "status": "not_applicable"})
            continue
        cwd = ROOT / target.get("cwd", ".")
        if not cwd.exists():
            cwd = ROOT
        mode = target.get("mode", "oneshot")
        if mode == "service":
            results.append(deploy_service(target, cwd))
        else:
            results.append(deploy_oneshot(target, cwd))

    overall = "passed"
    if any(r["status"] == "failed" for r in results):
        overall = "failed"

    SESSIONS.mkdir(parents=True, exist_ok=True)
    (SESSIONS / "deploy-gate-result.json").write_text(
        json.dumps(
            {
                "overall": overall,
                "env": args.env,
                "changedFiles": files,
                "targets": results,
                "finishedAt": now_iso(),
            },
            ensure_ascii=False,
            indent=2,
        ),
        encoding="utf-8",
    )
    write_failure(args.task_id, results)

    update_sentinel(lambda s: s.update(deployGate=overall) or s)

    print(json.dumps({"overall": overall, "targets": results}, ensure_ascii=False))
    return 0 if overall == "passed" else 1


if __name__ == "__main__":
    sys.exit(main())
