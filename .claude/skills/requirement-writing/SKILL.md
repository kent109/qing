---
name: requirement-writing
description: 将一句话需求扩展为可机械校验的需求文档。用于 planner 在生成或修订 deliverables/features/*.md 时加载；产出必须通过 validate_doc.py --strict，验收标准必须可执行。
---

完整阅读项目根下的 `.harness/skills/requirement-writing/SKILL.md`，严格按其流程执行：

1. 按 SKILL.md 的模板与要求产出需求文档，写入 `.harness/deliverables/features/FEAT-YYYYMMDD-NN-<slug>.md`（NN 取当日同前缀最大序号 +1）。
2. 产出后运行 `python .harness/scripts/plan_gate.py --doc-path <doc>`，以退出码为准（0=通过）。
3. planGate=approved 后暂停，向用户展示文档要点（目标/范围/验收标准），等待用户显式确认后才能派发编码。
