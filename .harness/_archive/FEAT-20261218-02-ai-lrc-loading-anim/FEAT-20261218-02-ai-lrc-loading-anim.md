# AI 生成歌词 loading 动画替换与交互优化

## 背景与目标

FEAT-20261217-02 已交付 AI 生成歌词能力，当前歌词搜索页（LrcSearchActivity）与歌词编辑弹窗（LrcPreviewDialog）在 AI 生成期间使用系统默认圆形 ProgressBar 作为 loading，观感与项目调性不符。用户已拷入一套 AVD 动画资源（流动彩色描边徽标，内嵌「生成中/Generating」文字）。本任务目标：

1. 将两处 AI 生成 loading 替换为该动画徽标；
2. 歌词搜索页 AI 生成期间禁止结果列表交互（参考 AiModelSelectActivity 重新查询时的禁用方式）；
3. 歌词搜索结果 item 中，选中态描边（bg_lrc_item_selected）与「AI生成」角标重叠时描边显示在角标之上。

## 范围

仅允许修改以下路径前缀：

- app/android/app/src/main/res/layout/activity_lrc_search.xml
- app/android/app/src/main/res/layout/view_lrc_preview.xml
- app/android/app/src/main/res/layout/item_lrc_search_result.xml
- app/android/app/src/main/java/com/gemform/qing/activity/LrcSearchActivity.kt
- app/android/app/src/main/java/com/gemform/qing/ui/LrcPreviewDialog.kt
- app/android/app/src/main/res/animator/anim_loading_flow.xml（用户已拷入，随任务入库，不改内容）
- app/android/app/src/main/res/drawable/avd_loading_badge.xml（用户已拷入，随任务入库，不改内容）
- app/android/app/src/main/res/drawable/avd_loading_border.xml（用户已拷入，随任务入库，不改内容）
- app/android/app/src/main/res/drawable/ic_loading_badge.xml（用户已拷入，随任务入库，不改内容）
- app/android/app/src/main/res/drawable/ic_loading_border.xml（用户已拷入，随任务入库，不改内容）
- app/android/app/src/main/res/drawable-zh/ic_loading_badge.xml（用户已拷入，随任务入库，不改内容）
- app/android/app/src/main/res/drawable-zh/ic_loading_border.xml（用户已拷入，随任务入库，不改内容）
- app/android/app/src/main/res/values/colors.xml（loading_flow_* / loading_bg / loading_text 色值随任务入库）
- app/android/app/src/main/res/values-night/colors.xml（同上深色变体）
- app/android/app/src/main/res/values/strings.xml（loading_generating / loading_indicator_desc 随任务入库）
- app/android/app/src/main/res/values-en/strings.xml（同上英文变体）

## 非目标

- 不修改普通搜索（btnSearch）的 loading 行为，原 ProgressBar 在搜索流程保持不变。
- 不修改 AI 生成按钮生成中切换文案为「生成中」（ai_generating）的既有行为。
- 不修改 AiModelSelectActivity、AiIntegrationActivity 等其他页面的 loading。
- 不修改 anim_loading_flow / avd_loading_badge 等用户拷入的动画资源内容。
- 不引入新依赖、不改构建配置。

## 既有实现与复用

| 文件 | 复用方式 |
|---|---|
| app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt（setBelowDashEnabled，L233-L250） | 直接仿写：isEnabled=false + alpha=0.4f 的区域禁用范式，歌词页生成期间对 rvResults / smartRefreshLayout 施加同一处理 |
| app/android/app/src/main/res/layout/item_lrc_search_result.xml（border 等界覆盖层，L81-L95） | 在现有结构上调整声明顺序，不改变 border/aiLabel 各自的属性 |
| app/android/app/src/main/java/com/gemform/qing/activity/LrcSearchActivity.kt（setGeneratingState，L207-L220） | 现有 loading 显隐与状态切换点，动画启停与列表禁用挂入同一处 |
| app/android/app/src/main/java/com/gemform/qing/ui/LrcPreviewDialog.kt（setAiGenerating，L371-L388） | 现有 loading 显隐点，徽标替换后动画启停与输入遮罩挂入同一处 |
| .harness/specs/LESSONS.md「CardView 圆角裁剪」条目 | border 保持 CardView 等界覆盖层结构，禁止负 inset 外扩 |

用户已拷入、coder 直接引用（不改内容）的资源：

| 资源 | 说明 |
|---|---|
| res/animator/anim_loading_flow.xml | objectAnimator，trimPathOffset 0→1，2400ms 无限循环 |
| res/drawable/ic_loading_badge.xml | 76x40dp 徽标矢量（底色 + 4 段彩色描边 + 英文文字），默认语言用 |
| res/drawable-zh/ic_loading_badge.xml | 中文「生成中」变体，按系统语言自动生效 |
| res/drawable/avd_loading_badge.xml | AVD，驱动 ic_loading_badge 四段描边流动 |
| res/drawable/ic_loading_border.xml / drawable-zh 变体 / avd_loading_border.xml | 无文字描边版本，本次未使用，仅随任务入库 |

## 功能需求（EARS）

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-LOAD-001 | Event-driven | WHEN 用户在歌词搜索页点击「AI生成」且前置校验通过发起生成请求，the LrcSearchActivity shall 在页面中央（原 ProgressBar 同位置）显示 avd_loading_badge 动画徽标并启动描边流动动画；WHEN 生成结束（成功/失败/取消），shall 隐藏徽标并停止动画。 | must |
| REQ-LOAD-002 | State-driven | WHILE 歌词编辑弹窗处于 AI 生成中状态，the LrcPreviewDialog shall 将原 ProgressBar loading 替换为 avd_loading_badge 动画徽标（显示于歌词区中央，即原 progressBar 位置），生成结束或弹窗取消路径复位时隐藏徽标并停止动画。 | must |
| REQ-LOAD-003 | Ubiquitous | The LrcSearchActivity shall 保留普通搜索（btnSearch）进行中的原 ProgressBar 加载指示，搜索流程不受本任务影响。 | must |
| REQ-BLOCK-001 | State-driven | WHILE 歌词搜索页 AI 生成进行中，the LrcSearchActivity shall 禁止结果列表交互（滑动、item 点击均不响应）：拦截 rvResults 的触摸事件（setOnTouchListener 返回 true 消费，配合状态标志位）并保留 alpha 置灰视觉；WHEN 生成结束（成功/失败/取消），shall 恢复列表可交互。注：首轮实现仅用 isEnabled=false，人工测试证实对 RecyclerView 滑动无效（RecyclerView.onTouchEvent 不检查 isEnabled），必须用触摸消费方式。 | must |
| REQ-BLOCK-002 | State-driven | WHILE 歌词编辑弹窗处于 AI 生成中状态，the LrcPreviewDialog shall 禁止歌词输入框（etLrcContent）的点击事件：用透明遮罩 View（clickable=true、focusable=false、默认 gone）拦截歌词输入区的触摸，遮罩仅覆盖歌词滚动区（ScrollView 范围），不得覆盖底部按钮区（btnCancel 生成中保持可点，保留退出入口），遮罩位于 loadingBadge 之下；WHEN 生成结束/取消，shall 隐藏遮罩恢复输入区交互。参考项目既有范式「遮罩层拦截触摸事件实现禁用」，禁止直接改 EditText 的 isFocusable/isEnabled（焦点联动副作用）。 | must |
| REQ-BORDER-001 | Ubiquitous | The 歌词搜索结果 item shall 在选中态下将描边覆盖层（border / bg_lrc_item_selected）绘制于「AI生成」角标（aiLabel）之上：XML 中 border 声明顺序置于 aiLabel 之后。 | must |

## 验收标准（必须可执行）

- [ ] AC1 给定代码合并完成，当执行 `gradle app:assembleDebug` 时，断言构建成功且产物 APK 生成。验证：构建门禁退出码 0。
- [ ] AC2 给定 activity_lrc_search.xml，当检查 AI 生成 loading 视图时，断言存在引用 `@drawable/avd_loading_badge` 的 ImageView（居中、默认 gone），且原 progressBar 仅由搜索流程（startSearch）控制。验证：XML 属性断言 + LrcSearchActivity 中搜索路径仍引用 progressBar。
- [ ] AC3 给定 LrcSearchActivity.kt 与 LrcPreviewDialog.kt，当检查生成状态切换逻辑时，断言徽标显示处调用动画 start()、隐藏处调用 stop()（AVD 不会自动循环播放，必须显式启停）。验证：代码断言。
- [ ] AC4 给定 view_lrc_preview.xml，当检查弹窗 loading 视图时，断言原 ProgressBar 已替换为 avd_loading_badge 徽标，LrcPreviewDialog.setAiGenerating 与取消路径复位均控制该徽标显隐与动画启停。验证：XML 属性断言 + 代码断言。
- [ ] AC5 给定 LrcSearchActivity.kt，当 AI 生成进行中时，断言 rvResults 的触摸事件被消费（setOnTouchListener 依据生成状态返回 true）且 alpha 置灰为 0.4f，生成结束恢复为 false / 1f，列表恢复滑动与点击。验证：代码断言。
- [ ] AC8 给定 view_lrc_preview.xml 与 LrcPreviewDialog.kt，当 AI 生成进行中时，断言歌词输入区存在透明遮罩 View（clickable=true、生成中 visible、结束/取消 gone），点击输入框区域无焦点/输入法响应，且底部按钮区不被遮罩覆盖（btnCancel 可点击退出）。验证：XML 属性断言 + 代码断言 + 人工测试。
- [ ] AC6 给定 item_lrc_search_result.xml，当检查子视图声明顺序时，断言 border（选中描边覆盖层）声明位于 aiLabel 之后（同层级容器按声明顺序绘制，后声明者在上层）。验证：XML 结构断言。
- [ ] AC7 给定中文语言环境，当徽标显示时，断言文字随 drawable-zh 资源变体显示为「生成中」。验证：`powershell -Command "Test-Path 'app/android/app/src/main/res/drawable-zh/ic_loading_badge.xml'"` 输出 True。徽标观感、列表置灰效果、描边与角标的叠加关系等视觉项由人工测试最终判定，经 `python .harness/scripts/manual_gate.py --approve` 登记后视为通过。

## 非功能需求

| category | target |
|---|---|
| performance | 不新增主线程阻塞操作；动画时长 2400ms/循环由资源文件决定，代码不干预 |
| compatibility | minSdk 30 支持 AnimatedVectorDrawable；AVD 显式 start()/stop() 兼容全部目标版本 |

## 假设清单

| ID | 假设 | 依据 | 若错误的影响 |
|---|---|---|---|
| A-1 | 徽标内嵌文字随系统语言自动切换（默认英文 Generating，drawable-zh 为「生成中」），无需代码处理 | drawable-zh 目录提供同 id 资源变体 | 中文环境显示英文文案，需人工测试反馈后调整 |
| A-2 | 生成中按钮文案仍切换为「生成中」（既有行为保留），与徽标文字并存可接受 | 现有 setGeneratingState / setAiGenerating 行为 | 用户确认后可改为按钮文案保持「AI生成」 |
| A-3 | ic_loading_border / avd_loading_border（无文字版本）本次无使用场景，仅保留入库 | 用户未指定其用途 | 后续任务另派场景 |
| A-4 | 徽标显示位置沿用原 ProgressBar 位置（页面/歌词区居中覆盖层） | 用户表述「替换掉 loading」，未提位置变化 | 人工测试反馈后回写文档调整 |
| A-5 | 置灰范围仅限结果列表（rvResults + smartRefreshLayout），不包含输入框与按钮区（按钮已有独立禁用/置灰逻辑） | 参考 setBelowDashEnabled 但只取列表禁用语义 | 人工测试反馈后扩大置灰范围 |

## 风险与回滚方案

| ID | 风险 | 概率/影响 | 回滚方案 |
|---|---|---|---|
| R-1 | AVD 在 ImageView 中不自动播放，视觉上静止 | 中/低（AC3 已强制显式 start()/stop()） | 确认启停调用；仍异常时回退为 ProgressBar |
| R-2 | 描边绘制到角标上层后描边横穿角标区域，视觉突兀 | 低/低（描边仅 2dp、透明填充，角标主体仍可见） | 人工测试判定，不满意时改为缩小角标或描边避让，回写文档 |
| R-3 | 触摸拦截与 SmartRefreshLayout 手势状态冲突（恢复后滑动失灵） | 低/中 | 拦截仅作用于 rvResults 的 OnTouchListener（返回值随状态切换），不改 SRL 手势开关；异常时人工测试反馈定位 |
| R-4 | 弹窗遮罩层级错位：遮罩误覆盖按钮区或挡住 loadingBadge | 低/中（首轮实现已发生误覆盖，修订为仅覆盖歌词滚动区） | 遮罩置于独立于按钮区的容器层级、loadingBadge 之下；异常时人工测试反馈 |

## 澄清记录

需求来源为用户三条明确指令（动画替换、生成中禁列表滑动、描边层级），无阻塞性未决问题，澄清阶段已关闭：

```json clarify-request
{
  "status": "resolved",
  "understandingConfirmed": true,
  "questions": []
}
```
