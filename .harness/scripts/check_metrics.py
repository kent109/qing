"""
check_metrics.py — 全仓结构性度量扫描（对照 code_metrics.json 阈值，按退出码驱动）

复用 post_edit.py 的多语言度量实现（Python AST / Java·Kotlin·TS·Vue 块扫描）。
分工：post_edit.py 由编辑钩子对"被编辑文件"即时检查；本脚本做全仓体检（人工/度量报告调用）。

退出码: 0=通过, 1=存在违规
"""

import sys
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "hooks"))
from post_edit import check_file  # noqa: E402

SCANNED_SUFFIXES = {".py", ".java", ".kt", ".ts", ".tsx", ".js", ".jsx", ".mjs", ".vue"}
# 构建产物与依赖目录不扫（产物超阈值是噪音，不是代码问题）
EXCLUDED_PARTS = {"build", ".gradle", "node_modules", "dist", "target", ".idea"}


def iter_app_files():
    for p in Path("app").rglob("*"):
        if not p.is_file() or p.suffix.lower() not in SCANNED_SUFFIXES:
            continue
        if any(part in EXCLUDED_PARTS for part in p.parts):
            continue
        yield p


def main() -> int:
    import subprocess

    sys.path.insert(0, str(Path(__file__).resolve().parent))
    from post_edit import main as post_edit_main  # noqa: E402

    # 全仓存量体检报告（信息性）：不受基线影响，如实呈现历史债务
    total = 0
    scanned = 0
    for f in iter_app_files():
        scanned += 1
        try:
            total += len(check_file(f))
        except (OSError, SyntaxError, ValueError) as e:
            print(f"METRICS_ERROR {f}: {e}")

    # 门禁判定（基线语义）：只看相对 HEAD 恶化的变更文件
    r = subprocess.run(
        ["git", "diff", "--name-only", "HEAD"],
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    changed = [l.strip() for l in r.stdout.splitlines() if l.strip()]
    u = subprocess.run(
        ["git", "ls-files", "--others", "--exclude-standard"],
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    changed += [l.strip() for l in u.stdout.splitlines() if l.strip()]

    argv_backup = sys.argv
    sys.argv = ["check_metrics"] + [
        c for c in changed
        if Path(c).suffix.lower() in SCANNED_SUFFIXES and Path(c).is_file()
    ]
    try:
        gate_rc = post_edit_main()
    finally:
        sys.argv = argv_backup

    print(f"\n[INFO] 全仓扫描：{scanned} 个文件，存量违规 {total} 条（历史债务，不阻断）。")
    if gate_rc != 0:
        print("[FAIL] 变更文件的违规数相对 HEAD 恶化，阻断。")
        return 1
    print("代码度量门禁通过（变更文件无恶化）。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
