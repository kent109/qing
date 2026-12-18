# 教训草稿 — FEAT-20261218-01-ai-integration-ui-polish

### 症状多轮不变时先怀疑诊断方向，而不是改动力度

- **症状**：气泡「了解」按钮只露出来一点点，连续 4 轮调 PopupWindow 高度（WRAP_CONTENT → 显式高度+12dp → 关屏幕裁剪 → minHeight 160dp）人工测试症状完全不变。
- **根因**：按钮从未被窗口裁切——Material3 `Widget.Material3.Button.TextButton` 自带竖向 padding，26dp 固定高度内文字被挤压裁成一条缝；窗口加大后空白全在按钮下方，正是旁证。
- **规则**：UI 视觉缺陷若多次针对性修改后症状**完全不变**（而非减轻），立即停止沿同一方向加大力度，改为枚举症状的其他可能来源（控件自身 padding/高度、绘制层、主题样式），并用「变量改动后哪部分视觉跟着变」定位真实归属。

### Material TextInputLayout 的子 View parent 不是 TIL

- **症状**：两轮给 hint 设置 `hintTextColor` / `defaultHintTextColor`（改为明显不同的灰色）后，人工测试「手动添加模型名」hint 在 loading 时仍无变化。
- **根因**：Material `TextInputLayout` 把 `TextInputEditText` 包在内部 `FrameLayout`（mInputFrame）里，`etCustomModel.parent as? TextInputLayout` 恒为 null，`?.let { ... }` 整块静默跳过；只有作用在 EditText 上的 `setHintTextColor` 执行，而 TIL 绘制的 hint 不受它影响。
- **规则**：需要访问 Material 复合控件的容器 API 时，一律在 XML 给容器加显式 id 并用 `binding.xxx` 访问；禁止依赖 `child.parent as? 容器类型` 强转。静默 `as? + ?.let` 的 null 分支一旦发生就是无声失败，关键设置要么用非空 binding，要么加显式失败反馈。

### 禁用/状态色要用专用资源并覆盖深浅两套主题

- **症状**：第 15 轮已把 hint/标签文字切为「不可用色」`secondary`，人工测试反馈「没有变化」。
- **根因**：`secondary` 与 `onSurfaceVariant` 在两套主题下都太接近（浅色 #625B71 vs #49454F、深色 #CCC2DC vs #CAC4D0），视觉上几乎无差别。
- **规则**：表示禁用/不可用/弱化的颜色必须定义专用资源（如 `ai_disabled_text`），并在 `values/colors.xml` 与 `values-night/colors.xml` 各给一个明显区分的取值；不要复用语义相近的主题色。Material 输入框 hint 颜色需同时设置 `hintTextColor` 与 `defaultHintTextColor` 才能覆盖聚焦/非聚焦两种状态。
