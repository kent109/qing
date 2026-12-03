"""
任务完成：校验文档/自动构建/测试/归档/更新状态
"""

import subprocess


def varify_doc(doc_path: str) -> None:
    result = subprocess.run(
        ["python", ".harness/scripts/validate_doc.py", doc_path, "--strict"],
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        # 不弹审批，直接把错误列表作为反馈写回 Planner 的下一轮输入
        feedback = result.stdout
        # e.g. 追加到 .harness/sessions/pending_feedback.md 或直接返回给 agent
        raise SystemExit(f"文档门禁未通过，已阻止进入 coding：\n{feedback}")
    # exit 0 才允许后续"计划门禁"状态转换
