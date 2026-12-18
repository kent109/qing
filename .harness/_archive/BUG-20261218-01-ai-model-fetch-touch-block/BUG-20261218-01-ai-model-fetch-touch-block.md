mode: lite

# BUG-20261218-01：AiModelSelectActivity 重新查询 loading 期间列表触摸未禁止

## 问题现象

| 维度 | 内容 |
|---|---|
| 期望行为 | 点击「重新查询」显示 loading 期间，模型列表不可滑动、item 点击/长按无响应 |
| 实际行为 | loading 期间列表仍可滑动，item 仍可点击/长按删除 |
| 环境信息 | Android 真机，qings debug APK（FEAT-20261218-02 交付后版本） |

复现路径：

1. 进入 AI 模型选择页（任一提供商）
2. 点击「重新查询」按钮，出现 loading
3. 滑动模型列表 → 列表仍滚动；点击/长按 item → 响应正常（bug）

## 根因分析（lite 附带说明，供 reviewer 复核）

| 层次 | 内容 |
|---|---|
| 直接原因 | `AiModelSelectActivity.setBelowDashEnabled(false)`（L233-L250）对 smartRefreshLayout 等视图设 `isEnabled=false`，但内层 RecyclerView（rvModels）的滑动由自身 `onTouchEvent` 处理、不检查 isEnabled；父容器 isEnabled 也不阻断子视图触摸分发，触摸拦截形同虚设 |
| 根本原因 | 参考范式本身存在缺口：FEAT-20261218-02 已实证并沉淀教训「isEnabled 对 RecyclerView 滑动无效，需触摸消费或遮罩拦截」，本页未同步该修复 |
| 逃逸原因 | 该页 loading 时序从未纳入「生成/查询中禁列表交互」的人工测试断言，视觉置灰掩盖了触摸未禁 |

## 修复方案

改动文件（1 个）：`app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt`

1. 新增私有状态标志 `listTouchBlocked`，在 `setBelowDashEnabled` 内统一翻转（enabled=false → true，enabled=true → false），自动覆盖全部 3 条恢复路径（onSuccess / onFailure / 30s fetchWatchdog，均为调用 setBelowDashEnabled(true) 的位置）
2. `setupModelList` 中为 rvModels 注册 `setOnTouchListener`：返回 `listTouchBlocked`（拦截时消费全部触摸 → 不可滑动、item 不可点），并加 `@SuppressLint("ClickableViewAccessibility")`（对齐 LrcSearchActivity.kt:122 / LrcPreviewDialog.kt:277 既有范式）
3. 保留现有 alpha 置灰视觉与 isEnabled 切换不变

## 范围

仅允许修改以下路径前缀：

- app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt

## 验收标准

- [ ] AC1 给定查询进行中，当滑动模型列表或点击/长按 item 时，断言无响应（触摸被消费）；查询结束（成功/失败/30s 超时看门狗三条路径）后列表恢复滑动与点击。验证：`gradle app:compileDebugKotlin` 退出码 0 + 代码断言（OnTouchListener 依据 listTouchBlocked 返回，标志在 setBelowDashEnabled 内统一翻转）。
- [ ] AC2 视觉置灰（alpha 0.4f）与既有 loading 行为（progressBar、按钮禁用）无回归。验证：人工测试判定，经 `python .harness/scripts/manual_gate.py --approve` 登记后视为通过。

## 回归风险

| ID | 风险 | 概率/影响 | 回滚方案 |
|---|---|---|---|
| R-1 | 标志翻转遗漏导致列表永久拦截 | 低/中（标志集中在 setBelowDashEnabled 翻转，覆盖全部路径） | 代码回退单文件即可 |

```json clarify-request
{
  "status": "resolved",
  "understandingConfirmed": true,
  "questions": []
}
```
