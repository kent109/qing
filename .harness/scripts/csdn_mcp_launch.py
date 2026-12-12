#!/usr/bin/env python3

"""
csdn_mcp_launch.py — csdn-mcp stdio 启动器

读根目录 local.properties（不入库），把其中键值注入子进程环境变量，
再以透传 stdio 的方式启动 node 入口（MCP JSON-RPC 走 stdin/stdout）。

由 opencode.json 的 mcp.servers.csdn 调用：
  command: ["python", ".harness/scripts/csdn_mcp_launch.py"]

Cookie 轮换 / 路径变更只改 local.properties，不动 opencode.json。
"""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PROPS = ROOT / "local.properties"
REQUIRED = ("CSDN_MCP_INDEX", "CSDN_COOKIE")


def load_props() -> dict[str, str]:
    if not PROPS.exists():
        print(f"[DENY] 配置文件不存在: {PROPS}", file=sys.stderr)
        sys.exit(1)
    props: dict[str, str] = {}
    for line in PROPS.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, _, value = line.partition("=")
        props[key.strip()] = value.strip()
    return props


def main() -> int:
    props = load_props()
    missing = [k for k in REQUIRED if not props.get(k)]
    if missing:
        print(f"[DENY] local.properties 缺少必填项: {missing}", file=sys.stderr)
        return 1

    index = Path(props["CSDN_MCP_INDEX"])
    if not index.is_file():
        print(f"[DENY] csdn-mcp 入口不存在: {index}", file=sys.stderr)
        return 1

    node = shutil.which("node")
    if not node:
        print("[DENY] 未找到 node 可执行文件", file=sys.stderr)
        return 1

    env = os.environ.copy()
    env.update(props)  # 全量注入，CSDN_USERNAME 等可选项随文件追加即生效
    # 不额外建管道：子进程继承本进程 stdin/stdout，stdio MCP 协议透传
    return subprocess.call([node, str(index)], env=env)


if __name__ == "__main__":
    sys.exit(main())
