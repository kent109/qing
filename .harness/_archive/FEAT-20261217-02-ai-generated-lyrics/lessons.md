# 教训草稿 — FEAT-20261217-02-ai-generated-lyrics

本任务经 7 轮人工测试返工后通过，沉淀以下可复用经验。

## UI 反馈必须落到可验证的验收标准，避免反复猜测

- 症状：人工测试连续反馈「按钮黑底」「loading 太靠下」「歌词不相干」「卡片样式不对」「item 不对齐」「黄框位置/大小不对」等视觉问题，早期按文字描述修完后仍返工。
- 根因：早期验收标准偏功能断言（关键词/方法存在），对视觉只写形容词（居中、加大、落在外部），无可执行的几何/属性断言，也没指向参考实现。
- 修正：每轮 reject 都回写成带参考范式的可执行断言，例如「参考 AiModelSelectActivity 的 post { smoothScrollToPosition(0) }」「参考 item_song.xml 的 CardView 属性」「layout_gravity=center」「layout_marginHorizontal=16dp 与按钮行对齐」，派发 coder 时直接给参考文件路径与行号。
- 规则：涉及视觉/布局的人工反馈，回写需求时优先给「参考文件 + 具体属性/数值 + 可执行断言」而非形容词。

## CardView 圆角裁剪使「描边外扩到 item 外」不可行

- 症状：选中黄框要求「四边落在 item 外面」，先做 1dp 内描边（看不见），再做 layer-list + 负 inset -2dp 外扩（仍被 CardView 圆角裁剪），连续两轮返工。
- 根因：CardView 会按 cardCornerRadius 裁剪子 view，超出卡片边界的描边都会被裁掉；负 inset 只改 drawable 内部绘制区域，无法突破视图边界。
- 修正：改为「选中框刚好包住卡片」——单层 shape 描边（2dp、圆角 8dp），承载 view（border FrameLayout）提升为 CardView 直接子级、match_parent、clickable=false 作等界覆盖层，描边贴卡片内缘显示，点击穿透到 CardView root。
- 规则：CardView 内做外扩描边类视觉时，用卡片等界覆盖层画贴合内缘的描边，不要指望负 inset 突破圆角裁剪；需求方说「落在 item 外面」时先确认与裁剪机制兼容性，必要时回写为「贴合卡片边缘」。

## 人工反馈的「参考 X 做法」要落到具体文件与断言

- 症状：反馈提到「参考 AiModelSelectActivity 滚动到顶」「改用 MainActivity 卡片样式」「参照点击搜索按钮的做法」，只转述文字容易形似神不似。
- 修正：回写需求时先读参考文件对应代码（AiModelSelectActivity:206 的 post smoothScrollToPosition、item_song.xml 的 CardView 属性、setSearchingState 的 dimmed 着色），把参考点写成可断言的数值/方法名。
- 规则：收到「参考/仿照/参照 X」类反馈，先定位并读取 X 的具体实现，再回写文档与验收标准，禁止仅凭描述转述。

## AI 生成 prompt 质量类反馈难以静态验证

- 症状：反馈「生成的歌词完全不相干」，prompt 优化后无法用静态断言保证效果，只能人工判定。
- 修正：把「主题紧扣歌名/歌手、副歌重复歌名、禁止通用套话」写成 prompt 文本断言（REQ-GEN-010 / AC27），效果交人工测试最终判定；如实说明无法取得 WorkBuddy 内部实现细节，采用通用 prompt 工程做法。
- 规则：生成质量类需求，静态门禁只锁「约束是否写进 prompt」，生成效果明确标注为人工判定项，不承诺静态断言能保证生成质量。
