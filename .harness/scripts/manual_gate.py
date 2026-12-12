#!/usr/bin/env python3

"""
manual_gate.py — 人工本地测试门禁的登记入口

背景: 编译/测试/review/冒烟只验证机器可判定的质量属性，业务正确性需要
人工在 preview 部署（deliver.py --preview，本机 debug，不提交）上测试。
人工测试结论经本脚本写入 manualGate，成为 finalize 归档的前置条件。

用法:
  python .harness/scripts/manual_gate.py --approve [--note "备注"]
      人工测试通过 → manualGate=approved，允许进入归档+提交
  python .harness/scripts/manual_gate.py --reject --note "问题描述"
      人工测试不通过 → manualGate=failed，写 pending_manual_failure.md，
      由 gate-fix-loop 引导回 coder 修复，重走门禁后重新 preview 部署测试

退出码: 0=登记成功, 2=参数错误
"""

from __future__ import annotations

import argparse
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from sentinel import update  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
FEEDBACK = ROOT / ".harness/sessions/pending_manual_failure.md"


def main() -> int:
    ap = argparse.ArgumentParser(description="人工本地测试门禁登记")
    g = ap.add_mutually_exclusive_group(required=True)
    g.add_argument("--approve", action="store_true", help="人工测试通过")
    g.add_argument("--reject", action="store_true", help="人工测试不通过")
    ap.add_argument("--note", default="", help="备注 / 问题描述")
    args = ap.parse_args()

    now = datetime.now(timezone.utc).isoformat()
    note = args.note.strip()

    if args.reject and not note:
        print("[DENY] --reject 必须附带 --note 说明问题，供 coder 修复", file=sys.stderr)
        return 2

    def mut(state: dict) -> dict:
        state["manualGate"] = "approved" if args.approve else "failed"
        state["manualGateAt"] = now
        if note:
            state["manualGateNote"] = note
        return state

    update(mut)

    if args.approve:
        print(f"[PASS] manualGate=approved（{now}）。可执行全量 deliver.py 完成归档与提交。")
        return 0

    lines = [
        f"# 人工测试未通过 — manualGate=failed",
        f"\n时间：{now}\n",
        f"\n## 问题描述\n\n{note}\n",
        "\n## 下一步\n\n"
        "由 coder 修复问题后，重走 review/test/build 门禁，"
        "再 `deliver.py --preview` 部署并重新人工测试。\n",
    ]
    FEEDBACK.write_text("\n".join(lines), encoding="utf-8")
    print("[FAIL] manualGate=failed，问题已记录到 .harness/sessions/pending_manual_failure.md")
    return 0


if __name__ == "__main__":
    sys.exit(main())
