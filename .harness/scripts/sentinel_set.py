#!/usr/bin/env python3

"""
sentinel_set.py — 供插件等非 Python 宿主安全更新 sentinel 字段的薄封装

内部走 sentinel.update()（锁内读改写 + 原子写），替代插件直写文件，
消除并发丢更新与半写损坏。

用法:
    python sentinel_set.py <key>=<json_value> [<key>=<json_value> ...]
    json_value 解析失败时退化为原始字符串。

    python sentinel_set.py --cas <key> <max_age_seconds> <iso_timestamp>
    仅当 key 缺失或时间戳年龄超过 max_age_seconds 时写入；否则放弃并返回 3。
    供插件做"窗口内只注入一次"的原子去重。

退出码: 0=成功, 2=用法错误, 3=CAS 放弃（窗口内已有值）
"""

from __future__ import annotations

import json
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from sentinel import try_update, update as update_sentinel


def parse_value(raw: str):
    try:
        return json.loads(raw)
    except json.JSONDecodeError:
        return raw


def cas_write(key: str, max_age_seconds: float, value) -> bool:
    """时间戳 CAS：key 缺失或年龄超窗口才写入。"""

    def _mut(state) -> dict | None:
        old = state.get(key)
        if isinstance(old, str):
            try:
                age = (
                    datetime.now(timezone.utc)
                    - datetime.fromisoformat(old.replace("Z", "+00:00"))
                ).total_seconds()
                if age < max_age_seconds:
                    return None  # 窗口内已请求，放弃
            except ValueError:
                pass  # 旧值不可解析 → 视为过期，允许覆盖
        state[key] = value
        return state

    return try_update(_mut)


def main() -> int:
    import argparse

    ap = argparse.ArgumentParser(description="锁内更新 sentinel 字段")
    ap.add_argument(
        "pairs",
        nargs="*",
        help="key=json_value（json 解析失败退化为字符串）",
    )
    ap.add_argument(
        "--cas",
        nargs=3,
        metavar=("KEY", "MAX_AGE_SEC", "VALUE"),
        help="时间戳 CAS 写入：窗口内已有值则 exit 3",
    )
    args = ap.parse_args()

    if args.cas:
        key, max_age, value = args.cas
        ok = cas_write(key, float(max_age), parse_value(value))
        print("OK" if ok else "SKIP")
        return 0 if ok else 3

    if not args.pairs:
        ap.error("必须提供 key=json_value 或 --cas")

    updates = {}
    for p in args.pairs:
        key, _, raw = p.partition("=")
        if not key:
            print(f"invalid pair: {p}", file=sys.stderr)
            return 2
        updates[key] = parse_value(raw)

    update_sentinel(lambda s: s.update(updates) or s)
    print("OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
