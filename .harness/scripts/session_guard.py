#!/usr/bin/env python3
"""session_guard.py -- 判定 opencode 会话身份（主会话 / 子代理及其角色）

输入: sys.argv[1] = sessionID
输出: JSON {"agent": str, "is_main": bool} 到 stdout；退出码恒为 0。
     查询失败时输出 {"agent": "unknown", "is_main": null}，由调用方决定降级策略。

原理: opencode.db 的 session_v2 表记录了 agent 名与 parent_id。
     主会话 agent=build/plan 等、parent_id 为 NULL；
     task 派发的子代理 agent=coder/planner/... 且 parent_id 指向主会话。
"""
import json
import os
import sqlite3
import sys

DB_CANDIDATES = [
    os.environ.get("OPENCODE_DB"),
    os.path.join(os.environ.get("USERPROFILE", ""), ".local", "share", "opencode", "opencode.db"),
    os.path.join(os.environ.get("HOME", ""), ".local", "share", "opencode", "opencode.db"),
]


def main() -> int:
    if len(sys.argv) < 2:
        print(json.dumps({"agent": "unknown", "is_main": None}))
        return 0
    sid = sys.argv[1].strip()

    db_path = next((p for p in DB_CANDIDATES if p and os.path.isfile(p)), None)
    if not db_path:
        print(json.dumps({"agent": "unknown", "is_main": None}))
        return 0

    agent, parent_id = None, None
    for table in ("session_v2", "session"):
        try:
            con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
            cur = con.cursor()
            row = cur.execute(
                f"select agent, parent_id from {table} where id = ?", (sid,)
            ).fetchone()
            con.close()
            if row:
                agent, parent_id = row[0], row[1]
                break
        except Exception:
            continue

    if agent is None and parent_id is None:
        print(json.dumps({"agent": "unknown", "is_main": None}))
        return 0

    agent = (agent or "").lower()
    is_main = parent_id is None
    print(json.dumps({"agent": agent, "is_main": is_main}))
    return 0


if __name__ == "__main__":
    sys.exit(main())
