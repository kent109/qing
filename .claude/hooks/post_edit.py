#!/usr/bin/env python3
"""Claude Code PostToolUse(Edit|Write) 钩子 — CODE_SPEC 度量门禁包装

复用 .harness/hooks/post_edit.py（基线规则：只拦违规数相对 HEAD 恶化的文件）。
违规 → exit 2 把违规清单回传给模型（不回滚编辑，由模型自行修复）。
"""
from __future__ import annotations

import json
import subprocess
import sys
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parents[2]
POST_EDIT = ROOT / ".harness/hooks/post_edit.py"


def main() -> int:
    try:
        data = json.load(sys.stdin)
    except Exception:
        return 0
    file_path = (data.get("tool_input") or {}).get("file_path") or ""
    if not file_path:
        return 0
    try:
        r = subprocess.run(
            [sys.executable, str(POST_EDIT), file_path],
            cwd=str(ROOT),
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=60,
        )
    except Exception as e:  # noqa: BLE001
        print(f"[post-edit][WARN] 度量门禁异常，本次放行: {e}", file=sys.stderr)
        return 0
    if r.returncode != 0:
        print("[CODE_SPEC 度量门禁未通过]\n" + (r.stdout or r.stderr), file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
