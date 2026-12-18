# 教训草稿 — FEAT-20261218-02-ai-lrc-loading-anim

### isEnabled 对 RecyclerView 滑动无效，触摸拦截才是可靠手段

- **症状**：生成期间对 rvResults 设 isEnabled=false 期望禁滑动，人工测试实测列表仍可滑动、item 仍可点。
- **根因**：RecyclerView 重写 onTouchEvent 自行处理滚动手势，不检查 isEnabled；且 View.dispatchTouchEvent 仅在 ENABLED 状态才回调 OnTouchListener——isEnabled=false 反而会短路触摸拦截方案（两层机制互相抵消）。
- **规则**：Android 禁止 ViewGroup/列表交互一律用触摸消费（setOnTouchListener 按状态返回 true）或遮罩层，不要依赖 isEnabled；两者勿叠加使用，DISABLED 态会使 OnTouchListener 完全失效。

### 遮罩层必须按目标区域收窄，全覆盖遮罩会误杀退出入口

- **症状**：弹窗生成中要求禁输入框，遮罩 match_parent 全覆盖覆盖层，把底部按钮区一并拦截，btnCancel（唯一退出入口，setCancelable(false)）生成期间不可达，属行为回归。
- **根因**：遮罩插入位置取了包含按钮区的父容器（覆盖层 FrameLayout），覆盖范围大于需求声明的输入区。
- **规则**：插入遮罩/拦截层时，容器选择必须与需求声明的拦截范围严格对齐（本例用 0dp+weight=1 的 FrameLayout 包住滚动区后遮罩放容器内）；自查时明确列出「哪些区域应继续可交互」并逐一核对。

### 视觉资源内嵌文字时用 drawable-zh 变体承载多语言，勿走 strings.xml

- **症状**：AVD 徽标内嵌「生成中/Generating」文字（vector path），无法用字符串资源切换。
- **根因**：矢量 path 数据与语言资源体系无关，strings.xml 对其无作用。
- **规则**：内嵌文字的 vector 资源按 drawable-zh（及对应默认语言）目录放同 id 变体，系统按 locale 自动解析；contentDescription 仍用 strings.xml 补足无障碍。
