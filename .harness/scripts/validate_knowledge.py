#!/usr/bin/env python3

"""
validate_knowledge.py — 知识检索源清单校验

校验 .harness/configs/knowledge_sources.json 的结构与 opencode.json 的一致性：
  - 顶层字段与 sources 数组非空
  - 每条 source 的必填字段齐全、id 唯一且为 slug、工具名符合 <server>_<tool> 约定
  - server 必须在 opencode.json 的 mcp.servers 中已配置且未禁用

退出码: 0=通过, 1=校验失败
"""

from __future__ import annotations

import json
import re
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
KNOWLEDGE = ROOT / ".harness/configs/knowledge_sources.json"
OPENCODE = ROOT / "opencode.json"

SOURCE_KEYS = ("id", "platform", "server", "tools", "scope", "usage")
ID_RE = re.compile(r"^[a-z][a-z0-9-]*$")


def fail(errors: list[str], msg: str) -> None:
    errors.append(msg)


def validate() -> list[str]:
    errors: list[str] = []

    if not KNOWLEDGE.is_file():
        return [f"清单不存在: {KNOWLEDGE}"]
    try:
        cfg = json.loads(KNOWLEDGE.read_text(encoding="utf-8"))
    except json.JSONDecodeError as e:
        return [f"JSON 解析失败: {e}"]

    if not isinstance(cfg.get("description"), str) or not cfg["description"].strip():
        fail(errors, "顶层 description 缺失或为空")
    sources = cfg.get("sources")
    if not isinstance(sources, list) or not sources:
        return errors + ["sources 必须是非空数组"]

    seen_ids: set[str] = set()
    for i, src in enumerate(sources):
        tag = f"sources[{i}]"
        if not isinstance(src, dict):
            fail(errors, f"{tag}: 必须是对象")
            continue
        for key in SOURCE_KEYS:
            if key not in src:
                fail(errors, f"{tag}: 缺少必填字段 {key}")
        sid = src.get("id")
        if not isinstance(sid, str) or not ID_RE.match(sid or ""):
            fail(errors, f"{tag}.id 不是合法 slug（小写字母开头，仅小写字母/数字/连字符）: {sid!r}")
        elif sid in seen_ids:
            fail(errors, f"{tag}.id 重复: {sid}")
        else:
            seen_ids.add(sid)

        server = src.get("server")
        if not isinstance(server, str) or not server.strip():
            fail(errors, f"{tag}.server 缺失或为空")
            continue

        tools = src.get("tools")
        if not isinstance(tools, dict):
            fail(errors, f"{tag}.tools 必须是对象（含 search/read）")
            continue
        for tkey in ("search", "read"):
            tname = tools.get(tkey)
            if not isinstance(tname, str) or not tname.strip():
                fail(errors, f"{tag}.tools.{tkey} 缺失或为空")
            elif not tname.startswith(f"{server}_"):
                fail(
                    errors,
                    f"{tag}.tools.{tkey} 不符合 <server>_<tool> 命名约定: {tname!r} 应以 {server!r}_ 开头",
                )

        for key in ("platform", "scope", "usage"):
            val = src.get(key)
            if key in src and (not isinstance(val, str) or not val.strip()):
                fail(errors, f"{tag}.{key} 存在但为空")

    # 与 opencode.json 交叉校验：server 必须已配置且未禁用
    try:
        oc = json.loads(OPENCODE.read_text(encoding="utf-8"))
    except (json.JSONDecodeError, OSError) as e:
        return errors + [f"opencode.json 读取失败，无法交叉校验 server: {e}"]
    servers = (oc.get("mcp") or {}).get("servers") or {}
    for sid in sorted(seen_ids):
        src = next(s for s in sources if s.get("id") == sid)
        server = src.get("server", "")
        entry = servers.get(server)
        if entry is None:
            fail(errors, f"source {sid!r} 的 server {server!r} 未在 opencode.json mcp.servers 中配置")
        elif entry.get("enabled") is False:
            fail(errors, f"source {sid!r} 的 server {server!r} 在 opencode.json 中被禁用 (enabled=false)")

    return errors


def main() -> int:
    errors = validate()
    if errors:
        print(f"[FAIL] knowledge_sources.json 校验未通过（{len(errors)} 处）：")
        for e in errors:
            print(f"  - {e}")
        return 1
    n = len(json.loads(KNOWLEDGE.read_text(encoding="utf-8")).get("sources", []))
    print(f"[PASS] knowledge_sources.json 校验通过（{n} 个知识源，与 opencode.json 一致）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
