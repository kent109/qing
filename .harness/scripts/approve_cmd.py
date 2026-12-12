#!/usr/bin/env python3

"""
approve_cmd.py — pre_tool ask 级人工批准的登记入口

用法:
  python .harness/scripts/approve_cmd.py <hash前缀(>=8位)> [--note "备注"]

流程: pre_tool 对 ask 级命令（内容确定型）登记 SHA256 到 sentinel 的
preToolPending，并在 ask 原因中给出 "批准 <hash前8位>" 指引；人工确认后
运行本脚本把哈希移入 preToolApprovals（带时间戳，超过 askApproval.maxAgeMinutes
自动失效）。批准只对**同一命令文本**生效，deny 级决策永不因批准放行。

状态相关型 ask（git push 目标不明确等）不登记、不可批准——同一文本
在不同 checkout 下语义不同，批准会造成绕过。

退出码: 0=批准成功, 1=前缀无匹配, 2=参数错误或前缀歧义
"""

from __future__ import annotations

import json
import sys
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))
import sentinel  # noqa: E402

MIN_PREFIX = 8
DEFAULT_MAX_APPROVED = 100


def _max_approved() -> int:
    try:
        cfg = json.loads(
            (ROOT / ".harness/configs/branch_guard_config.json").read_text(encoding="utf-8")
        )
        return int((cfg.get("askApproval") or {}).get("maxApproved", DEFAULT_MAX_APPROVED))
    except Exception:
        return DEFAULT_MAX_APPROVED


def main(argv: list[str]) -> int:
    args = [a for a in argv if a != "--note"]
    note = ""
    if "--note" in argv:
        i = argv.index("--note")
        if i + 1 < len(argv):
            note = argv[i + 1]
    if not args:
        print("用法: approve_cmd.py <hash前缀(>=8位)> [--note \"备注\"]", file=sys.stderr)
        return 2

    prefix = args[0].strip().lower()
    if len(prefix) < MIN_PREFIX:
        print(f"前缀至少 {MIN_PREFIX} 位十六进制字符", file=sys.stderr)
        return 2
    if not all(c in "0123456789abcdef" for c in prefix):
        print("前缀只能是十六进制字符", file=sys.stderr)
        return 2

    max_approved = _max_approved()

    def mut(state: dict) -> dict:
        pend = state.setdefault("preToolPending", {})
        matches = [h for h in pend if h.startswith(prefix)]
        if not matches:
            raise LookupError("no match")
        if len(matches) > 1:
            raise ValueError(f"ambiguous:{len(matches)}")
        h = matches[0]
        appr = state.setdefault("preToolApprovals", {})
        appr[h] = {
            "approvedAt": datetime.now(timezone.utc).isoformat(),
            "note": note,
        }
        while len(appr) > max_approved:
            oldest = min(appr, key=lambda k: appr[k].get("approvedAt", ""))
            del appr[oldest]
        del pend[h]
        return state

    try:
        sentinel.update(mut)
    except LookupError:
        print("未找到匹配的待批准命令（可能已过期清理或已批准）", file=sys.stderr)
        return 1
    except ValueError as e:
        print(f"前缀歧义：命中 {str(e).split(':')[1]} 个待批准命令，请用更长前缀", file=sys.stderr)
        return 2

    print(f"已批准 {prefix}（对同一命令文本生效，有效期见 askApproval.maxAgeMinutes）")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
