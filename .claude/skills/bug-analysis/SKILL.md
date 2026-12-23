---
name: bug-analysis
description: 系统化 bug 根因分析与修复。用于 bugfix 任务开始时强制加载，要求先稳定复现、定位最近变更、提出并验证假设，根因确认前禁止修改代码。产出须通过 validate_doc.py 和 test_gate.py 的回归要求。
---

完整阅读项目根下的 `.harness/skills/bug-analysis/SKILL.md`，严格按其流程执行：

1. 根因确认前禁止修改任何代码；先稳定复现、定位最近变更、提出并验证假设。
2. 按 SKILL.md 模板产出修复文档，写入 `.harness/deliverables/bugfixes/BUG-YYYYMMDD-NN-<slug>.md`。
3. 产出后运行 `python .harness/scripts/plan_gate.py --doc-path <doc>`，以退出码为准（0=通过）。
