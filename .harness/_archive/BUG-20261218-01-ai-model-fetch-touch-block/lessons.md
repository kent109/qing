# 教训草稿 — BUG-20261218-01-ai-model-fetch-touch-block

### 同类禁用缺陷排查时先全局检索 isEnabled 禁列表的存量实现

- **症状**：FEAT-20261218-02 修复「isEnabled 对 RecyclerView 滑动无效」教训并沉淀到 LESSONS.md 当天，用户即发现 AiModelSelectActivity「重新查询」loading 存在完全相同的缺陷——教训只修了当前任务触碰的页面，同范式的存量实现未同步。
- **根因**：`setBelowDashEnabled` 范式（isEnabled=false + alpha）曾被多个任务复制引用（AiModelSelectActivity / AiIntegrationActivity），教训沉淀时只按「本次任务范围」修复，没有对存量引用做一次全局 grep 排查。
- **规则**：沉淀「某机制无效」类教训后，立即用 Grep 全局检索该机制的其他使用点（如 `isEnabled = false` + RecyclerView 组合），同类缺陷随本次任务一并修复或显式登记为待办；否则同一教训会以新 bug 的形式在相邻页面再次付费。
