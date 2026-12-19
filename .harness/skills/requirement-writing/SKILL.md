---
name: requirement-writing
description: 将一句话需求扩展为可机械校验的需求文档。用于 planner 在生成或修订 deliverables/features/*.md 时加载；产出必须通过 validate_doc.py --strict，验收标准必须可执行。
---

# Requirement Writing

## 何时使用

- planner 收到新的功能需求，需要生成 `deliverables/features/FEAT-YYYYMMDD-NN-*.md`。
- 已有需求文档被 `validate_doc.py` 打回，需要按失败原因修订。
- 需求从 bugfix 升级为 feature，需要重新走完整规划。

**不要用于**：bug 根因分析与修复（加载 `bug-analysis`）；纯代码重构（无新行为，不需要需求文档）。

## 核心原则

1. **每一条功能需求必须使用 EARS 句式。** EARS 把模糊的需求约束为固定模板，让“可测试”成为句式本身的属性，而不是事后补写的验收标准[reference:0]。五种基本句式：
   - **Ubiquitous**：`The <system> shall <response>.`
   - **Event-driven**：`WHEN <trigger>, the <system> shall <response>.`
   - **State-driven**：`WHILE <state>, the <system> shall <response>.`
   - **Optional feature**：`WHERE <feature> is included, the <system> shall <response>.`
   - **Unwanted behaviour**：`IF <trigger>, THEN the <system> shall <response>.`
2. **验收标准从 EARS 语句 1:1 派生。** 每条 EARS 需求对应至少一条 Given/When/Then 或可直接执行的断言；EARS 钉住歧义，Gherkin 给出测试脚手架[reference:1]。
3. **不确定就停下来提问，不要用假设填满文档。** 假设必须显式标注 `[假设]`，并在文末汇总；P0 信息缺失时**不生成文档**，转入澄清请求（见 `planner.md` 的“触发提问的硬条件”）。
4. **非功能需求用结构化表格。** 性能、安全、兼容性等阈值型需求不强制 EARS，但必须有 `category` 和 `target` 两列[reference:2]。
5. **多属性条目一律用表格，不用编号堆叠。** 凡同一类对象带 3 个及以上并列属性
   （假设+依据+影响、风险+概率+影响+回滚、模块+变更+验收要点），用 Markdown 表格；
   只有顺序步骤和单属性罗列才用列表。表格让 planner/reviewer/coder 的逐行核对成本最低。
6. **文件变更清单要区分新增/修改**：新增逻辑优先规划到新类/新组件（见下文「涉及模块与接口变更」），
   避免把需求反复堆到既有类上；涉及界面的需求必须附「UI 细节核对」表，细节逐项列清并让用户确认。

## 文档结构（validate_doc.py 只认这些章节）

```markdown
# <需求标题>

## 背景与目标
<为什么做，解决什么问题，不写实现细节>

## 范围
<明确列出本次变更允许触碰的路径前缀，供 review_gate.py 做 SCOPE-OUT-OF-BOUNDS 检查>

## 非目标
<明确不做什么，防止范围蔓延>

## 涉及模块与接口变更

| 模块 / 文件 | 新增/修改 | 变更内容 | 验收要点 |
|---|---|---|---|
| `路径/新协作类.kt` | 新增类 | 职责边界（一句话）与归属包 | 可验证要点 |
| `路径/既有类.kt` | 修改（≤50 行） | 仅接线/少量修改，说明不放新逻辑的理由 | 可验证要点 |

> 拆分优先（CODE_SPEC §2）：新增逻辑 >50 行、新增 ≥2 个方法或独立职责 → 规划为新增协作类/助手类/子组件，既有类只做接线。
> 「范围」章节同时列出新增文件的路径，供 review_gate 的 SCOPE-OUT-OF-BOUNDS 与 CLASS-BLOAT 校验。

## UI 细节核对（涉及界面改动时必填）

| 项 | 细节 | 来源 |
|---|---|---|
| 位置/尺寸/间距 | 如「问号图标位于标题与已保存文字之间，marginStart 8dp」 | 用户明确 / [假设] |
| 颜色/图标 | 引用既有资源名或具体色值 | 用户明确 / [假设] |
| 文案 | 中英文完整文案或资源 key | 用户明确 / [假设] |
| 状态/可见性 | 空数据/无权限/加载中/已保存/未保存等 | 用户明确 / [假设] |
| 交互/返回行为 | 点击、返回键、弹窗关闭与保留、焦点与键盘 | 用户明确 / [假设] |
| 边界与时序 | 滚动位置、异步刷新先后、溢出与截断策略 | 用户明确 / [假设] |

> 人工验证的返工大多来自此处未确认清楚：不确定的写 `[假设]` 并在确认环节请用户逐条确认，禁止"看着做"。

## 功能需求（EARS）

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-AREA-001 | Event-driven | WHEN ... | must |
| REQ-AREA-002 | Unwanted | IF ... THEN ... | must |

## 验收标准（必须可执行）

- [ ] 给定 <前置条件>，当 <动作> 时，断言 <可观测结果>。验证：`<命令或断言>`
- [ ] ...

## 非功能需求

| category | target |
|---|---|
| performance | p95 < 500ms |

## 假设清单

| ID | 假设 | 依据 | 若错误的影响 |
|---|---|---|---|
| A-1 | [假设] ... | ... | ... |

## 风险与回滚方案

| ID | 风险 | 概率/影响 | 回滚方案 |
|---|---|---|---|
| R-1 | ... | ... | ... |