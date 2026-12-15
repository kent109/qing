#!/usr/bin/env python3
"""
agent_watch.py — 实时查看 opencode 各 agent 会话的当前进展

用法:
    python .harness/scripts/agent_watch.py             # 单次快照：显示最近 30 分钟活跃的会话
    python .harness/scripts/agent_watch.py --watch 5   # 每 5 秒刷新，Ctrl+C 退出
    python .harness/scripts/agent_watch.py --tail 10   # 每会话显示最近 10 条消息（默认 5）

数据源: opencode 本地 SQLite（只读），工具名已被新版本匿名化，
因此用 assistant 文字摘要 + 工具状态还原"正在做什么"。
"""

import argparse
import datetime
import json
import sqlite3
import sys
import time

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

DB = r"C:\Users\Administrator\.local\share\opencode\opencode.db"
ACTIVE_WINDOW_MS = 30 * 60 * 1000  # 30 分钟内有更新的会话视为活跃


def ts(ms: int) -> str:
    return datetime.datetime.fromtimestamp(ms / 1000).strftime("%H:%M:%S")


def snapshot(tail: int) -> str:
    con = sqlite3.connect(f"file:{DB}?mode=ro", uri=True)
    cur = con.cursor()
    now_ms = int(time.time() * 1000)
    lines = []
    rows = cur.execute(
        "select id, slug, agent, time_created, time_updated from session_v2 "
        "where time_updated > ? order by time_updated desc limit 8",
        (now_ms - ACTIVE_WINDOW_MS,),
    ).fetchall()
    if not rows:
        return "（最近 30 分钟无活跃会话）"
    for sid, slug, agent, tc, tu in rows:
        age = (now_ms - tu) / 60000
        state = "● 运行中" if age < 3 else f"○ 静默 {age:.0f} 分钟"
        nmsg = cur.execute(
            "select count(*) from session_message where session_id=?", (sid,)
        ).fetchone()[0]
        lines.append(
            f"=== {slug} [{agent}] {state} | {ts(tc)}→{ts(tu)} | 消息 {nmsg} 条"
        )
        msgs = cur.execute(
            "select id, data, time_created from session_message "
            "where session_id=? order by seq desc limit ?",
            (sid, tail),
        ).fetchall()
        for mid, data, mtc in reversed(msgs):
            d = json.loads(data)
            ag = d.get("agent") or d.get("role") or "?"
            text = ""
            ntools = 0
            last_tool = ""
            for (pd,) in cur.execute(
                "select data from session_part where message_id=? order by ordinal", (mid,)
            ).fetchall():
                p = json.loads(pd)
                if p.get("type") == "tool":
                    ntools += 1
                    last_tool = p.get("state", {}).get("status", "")
                elif p.get("type") == "text" and not text:
                    text = (p.get("text") or "").strip().replace("\n", " ")[:90]
            seg = f"  {ts(mtc)} [{ag}]"
            if text:
                seg += f" {text}"
            if ntools:
                seg += f"  ⚙{ntools}:{last_tool}"
            lines.append(seg)
        lines.append("")
    con.close()
    return "\n".join(lines)


def main() -> int:
    ap = argparse.ArgumentParser(description="opencode agent 进度监控")
    ap.add_argument("--watch", type=int, metavar="SEC", help="循环刷新间隔秒数")
    ap.add_argument("--tail", type=int, default=5, help="每会话显示最近 N 条消息")
    args = ap.parse_args()
    if not args.watch:
        print(snapshot(args.tail))
        return 0
    try:
        while True:
            print("\n" + "=" * 60)
            print(f"刷新于 {datetime.datetime.now().strftime('%H:%M:%S')}（Ctrl+C 退出）")
            print(snapshot(args.tail))
            time.sleep(args.watch)
    except KeyboardInterrupt:
        return 0


if __name__ == "__main__":
    sys.exit(main())
