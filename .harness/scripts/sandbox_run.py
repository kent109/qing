#!/usr/bin/env python3
# pyright: reportMissingImports=false

"""
sandbox_run.py — Docker 沙箱执行入口（WSL2 / Ubuntu）

只读根文件系统 + 只读源码挂载 + 配置驱动的可写构建目录。
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import re
import shlex
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from pathlib import Path

import docker
from docker.errors import ImageNotFound
from docker.types import Mount

PROJECT_ROOT = Path(__file__).resolve().parents[2]
CONFIG_PATH = PROJECT_ROOT / ".harness/configs/sandbox.json"

# ---------------------------------------------------------------------------
# 危险命令模式（纵深防御；pre_tool.py 已做准入，这里是第二道）
# ---------------------------------------------------------------------------
DANGEROUS_PATTERNS: list[tuple[str, str]] = [
    (r"rm\s+-rf\s+/\s*$", "rm -rf /"),
    (r":\s*\(\s*\)\s*\{\s*:\s*\|\s*:\s*&\s*\}\s*;", "fork bomb"),
    (r"\b(curl|wget)\b.*\|\s*(bash|sh|zsh|python)\b", "pipe to shell"),
    (r">\s*/dev/(sd|hd|nvme)", "redirect to block device"),
    (r"\bdd\b.*\bof=/dev/", "dd to device"),
    (r"\b(chmod|chown)\b.*-R\s+777\s+/", "recursive 777 on /"),
    (r"\bmkfs\.", "filesystem format"),
    (r"\b(shutdown|reboot|poweroff|halt)\b", "system power command"),
]

SHELL_OPERATOR_PATTERN = re.compile(r"(;|&&|\|\||\||`|\$\(|>\s*[^\s]|<\s*[^\s])")


# ---------------------------------------------------------------------------
# 配置加载
# ---------------------------------------------------------------------------
def load_config() -> dict:
    if not CONFIG_PATH.exists():
        raise SystemExit(f"沙箱配置不存在: {CONFIG_PATH}")
    return json.loads(CONFIG_PATH.read_text(encoding="utf-8"))


# ---------------------------------------------------------------------------
# 命令解析与消毒
# ---------------------------------------------------------------------------
def split_command(raw: list[str]) -> list[str]:
    """
    把外部传入的命令拆成 argv。

    不依赖 shell=True。如果传入的是单个字符串（如 "git log --oneline"），
    用 shlex.split 解析；如果传入的是多个参数，直接返回。
    """
    if len(raw) == 1 and " " in raw[0]:
        return shlex.split(raw[0])
    return raw


def sanitize(argv: list[str]) -> tuple[bool, str]:
    """
    纵深防御：阻断明显的危险命令和 shell 控制操作符。

    返回 (allowed, reason)。
    注意：这里不是主要安全边界。即使这里放过，容器配置仍然阻止网络、
    文件系统写入和权限提升。
    """
    joined = " ".join(argv)

    # 1. 阻断 shell 控制操作符（除非命令本身是解释器调用）
    if SHELL_OPERATOR_PATTERN.search(joined) and argv[0] not in ("bash", "sh", "zsh"):
        return False, f"命令包含 shell 控制操作符，拒绝执行: {joined[:120]}"

    # 2. 危险模式匹配
    for pattern, name in DANGEROUS_PATTERNS:
        if re.search(pattern, joined, re.IGNORECASE):
            return False, f"命中危险命令模式 [{name}]: {joined[:120]}"

    # 3. 解释器绕过检测：argv[0] 是解释器时，检查其参数中是否藏有危险字符串
    if argv[0] in ("python", "python3", "perl", "ruby", "node"):
        nested = " ".join(argv[1:])
        for pattern, name in DANGEROUS_PATTERNS:
            if re.search(pattern, nested, re.IGNORECASE):
                return False, f"解释器参数中命中危险模式 [{name}]: {nested[:120]}"

    return True, ""


# ---------------------------------------------------------------------------
# 容器配置：只读源码 + 可写构建目录
# ---------------------------------------------------------------------------
def build_mounts(cfg: dict) -> list[Mount]:
    mounts = [
        Mount(
            type="bind",
            source=str(PROJECT_ROOT),
            target="/workspace",
            read_only=True,
        )
    ]
    for entry in cfg.get("writablePaths", []):
        host_path = PROJECT_ROOT / entry["host"]
        host_path.mkdir(parents=True, exist_ok=True)
        mounts.append(
            Mount(
                type="bind",
                source=str(host_path),
                target=entry["container"],
                read_only=False,
            )
        )
    return mounts


def build_container_kwargs(cfg: dict, argv: list[str]) -> dict:
    res = cfg.get("resources", {})
    tmpfs_map = {"/tmp": f"rw,noexec,nosuid,size={res.get('tmpfsSize', '64m')}"}
    for entry in cfg.get("writablePaths", []):
        if entry.get("mode") == "tmpfs":
            tmpfs_map[entry["container"]] = (
                f"rw,noexec,nosuid,size={res.get('tmpfsSize', '64m')}"
            )

    return {
        "image": cfg.get("image", "python:3.12-slim"),
        "command": argv,
        "working_dir": "/workspace",
        "detach": False,
        "auto_remove": True,
        "network_disabled": True,
        "read_only": True,
        "mem_limit": res.get("memLimit", "512m"),
        "memswap_limit": res.get("memLimit", "512m"),
        "nano_cpus": res.get("nanoCpus", 500_000_000),
        "pids_limit": res.get("pidsLimit", 128),
        "cap_drop": ["ALL"],
        "security_opt": ["no-new-privileges"],
        # 以宿主机当前用户运行，解决可写 bind mount 的权限问题
        "user": f"{os.getuid()}:{os.getgid()}",
        "tmpfs": tmpfs_map,
        "mounts": build_mounts(cfg),
        "environment": {
            "HOME": "/tmp",
            "PYTHONDONTWRITEBYTECODE": "1",
        },
    }


# ---------------------------------------------------------------------------
# Docker 执行
# ---------------------------------------------------------------------------
def run_container(cfg: dict, argv: list[str], timeout: int) -> dict:
    client = docker.from_env()
    kwargs = build_container_kwargs(cfg, argv)
    # detach 模式自管生命周期：auto_remove 会在容器退出后立即删除，
    # 之后 logs() 报 409；SDK 5.x detach=False 时 containers.run 也可能返回 None。
    # 统一改为：detach 启动 → wait → remove 前读日志 → finally 强制清理。
    kwargs["detach"] = True
    kwargs.pop("auto_remove", None)
    container_holder: dict = {"c": None}

    def _run():
        c = client.containers.run(**kwargs)
        container_holder["c"] = c
        return c.wait()

    with concurrent.futures.ThreadPoolExecutor(max_workers=1) as ex:
        future = ex.submit(_run)
        try:
            result = future.result(timeout=timeout)
        except concurrent.futures.TimeoutError:
            c = container_holder.get("c")
            if c is not None:
                try:
                    c.kill()
                except Exception:
                    pass
                try:
                    c.remove(force=True)
                except Exception:
                    pass
            return {
                "status": "timeout",
                "exitCode": None,
                "stdout": "",
                "stderr": f"沙箱执行超时 ({timeout}s)，容器已强制销毁。",
            }
        except ImageNotFound:
            return {
                "status": "failed",
                "exitCode": None,
                "stdout": "",
                "stderr": f"沙箱镜像不存在: {cfg.get('image')}。请先 docker pull。",
            }
        except Exception as e:  # noqa: BLE001
            return {
                "status": "failed",
                "exitCode": None,
                "stdout": "",
                "stderr": f"沙箱启动失败: {e}",
            }

    exit_code = (result or {}).get("StatusCode", 1)
    c = container_holder["c"]
    try:
        out = c.logs(stdout=True, stderr=False)
        err = c.logs(stdout=False, stderr=True)
        stdout_text = (
            out.decode("utf-8", errors="replace") if isinstance(out, bytes) else str(out or "")
        )
        stderr_text = (
            err.decode("utf-8", errors="replace") if isinstance(err, bytes) else str(err or "")
        )
    except Exception:  # noqa: BLE001
        stdout_text, stderr_text = "", "沙箱日志读取失败"
    finally:
        try:
            c.remove(force=True)
        except Exception:
            pass

    return {
        "status": "passed" if exit_code == 0 else "failed",
        "exitCode": exit_code,
        "stdout": stdout_text,
        "stderr": stderr_text,
    }


# ---------------------------------------------------------------------------
# 主入口
# ---------------------------------------------------------------------------
def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--timeout", type=int, default=None)
    ap.add_argument("command", nargs=argparse.REMAINDER)
    args = ap.parse_args()

    cfg = load_config()
    timeout = args.timeout or cfg.get("defaultTimeout", 300)

    raw = args.command
    if raw and raw[0] == "--":
        raw = raw[1:]
    if not raw:
        print("sandbox_run.py: 未提供命令", file=sys.stderr)
        return 1

    argv = split_command(raw)
    allowed, reason = sanitize(argv)
    if not allowed:
        print(f"[DENY] {reason}", file=sys.stderr)
        return 2

    result = run_container(cfg, argv, timeout)
    if result["stdout"]:
        print(result["stdout"], end="")
    if result["stderr"]:
        print(result["stderr"], end="", file=sys.stderr)
    return 0 if result["status"] == "passed" else 1


if __name__ == "__main__":
    sys.exit(main())
