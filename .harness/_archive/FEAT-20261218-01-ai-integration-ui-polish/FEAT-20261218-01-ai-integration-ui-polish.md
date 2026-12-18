# AI 集成界面交互优化（弹窗留白、焦点清理、搜索返回、API KEY 说明气泡）

taskId：`FEAT-20261218-01-ai-integration-ui-polish`

```json clarify-request
{
  "status": "resolved",
  "understandingConfirmed": true,
  "blockedUntilAnswered": [],
  "questions": []
}
```

## 背景与目标

轻籁 Android 端 AI 集成相关页面（`AiIntegrationActivity`、`AiModelSelectActivity`、`AiProviderListDialog`）已具备提供商选择、API KEY 加密存储、模型查询与手动添加、连通性测试能力（见归档 `FEAT-20261214-01-ai-integration`、`FEAT-20261216-01-ai-integration-ui`）。需求方提出 4 点交互优化：

1. AI 提供商选择弹窗顶部增加 8dp 空白。
2. 点击「保存」「清除」时 API KEY 输入框清除焦点；点击「添加」「重新查询」时手动添加模型输入框清除焦点。
3. 选择模型 Activity 在搜索框处于搜索状态时，标题栏箭头与系统返回键先退出搜索状态，不关闭页面（参考 `MainActivity` 做法）。
4. AI 集成页在「API KEY」标题右侧、绿色「已保存」文字左侧（若有）放置 `ic_question` 问号图标；点击在图标上方弹出灰底面板与小三角的气泡，正文含《隐私政策》超链接，点击跳转到已有隐私政策 Activity 且不关闭气泡，底部「了解」按钮关闭气泡。

人工测试第 14 轮追加 3 点：

5. 气泡「了解」按钮文字改用 `@color/green_500`（第 15 轮定稿）。
6. AI 提供商弹窗调整展示顺序：openai、anthropic、google、minimax、moonshot、alibaba、zhipu、deepseek、bytedance、tencent、xiaomi、baidu、openrouter。
7. 选择模型页点「重新查询」loading 时，将虚线以下部分设为不可用（类似关闭 AI 集成开关的效果），输入框 hint 与「可用的模型」「暂无可用模型」文字同步改为明确的不可用色（专用 `ai_disabled_text`，第 16 轮定稿），并保证超时恢复可用、退出 Activity 取消查询。

目标：只改交互与文案展示，不改变 AI 凭据存储、网络协议、配置状态机等既有行为。

## 范围

本次变更允许触碰的路径前缀（`review_gate.py` 按此做 SCOPE-OUT-OF-BOUNDS 前缀匹配）：

- `app/android/app/src/main/res/layout/dialog_ai_provider_list.xml` — 需求 1：列表顶部空白从现有 8dp 增至 16dp（净增 8dp），底部 16dp 不变。
- `app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` — 需求 2：保存/清除按钮清除 API KEY 输入框焦点并隐藏输入法；需求 4：问号图标（无按下效果）与说明气泡的构建、超链接跳转、关闭逻辑；气泡正文 TextView 设置 `highlightColor = Color.TRANSPARENT`，去除《隐私政策》超链接的按下高亮；气泡 PopupWindow 设置 `isClippingEnabled = false`（窗口允许越出屏幕边界），气泡整体相对锚点下移 2dp（`TIP_SHIFT_DOWN_DP = 2f`，相对第 11 轮位置再上移 1dp）。
- `app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` — 需求 2：添加/重新查询按钮清除手动添加模型输入框焦点并隐藏输入法；需求 3：抽出 `exitSearchMode()` 并接入标题栏返回与系统返回；需求 7：`fetchModels(showLoading = true)`（重新查询/首次拉取）期间将虚线 `vDashDivider` 以下部分（搜索框、重新查询、手动添加模型、模型列表区）设为不可用（`isEnabled=false` + `alpha=0.4f`，类似关闭 AI 集成开关），成功/失败/超时恢复可用，约 30s 看门狗兜底强制恢复并取消请求，`onDestroy` 取消 `fetchCall`（既有实现保留）。
- `app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt` — 需求 6：**仅调整 `providers` 列表顺序**为 openai、anthropic、google、minimax、moonshot、alibaba、zhipu、deepseek、bytedance、tencent、xiaomi、baidu、openrouter；不改方法签名、存储键与网络协议；第一项仍为默认提供商（openai 不变）。
- `app/android/app/src/main/res/layout/activity_ai_integration.xml` — 需求 4：API KEY 标题行拆分为「标题 + 问号图标 + 绿色已保存文字 + 清除按钮」；问号图标 `background` 设为 `@null`，去掉点击按下/涟漪效果。
- `app/android/app/src/main/res/drawable/ic_question.xml` — 需求 4：复用需求方已放入工作区的图标资源，**不修改其内容**；需求方明确要求该文件随本任务一并提交（交付 commit 必须包含）。
- `app/android/app/src/main/res/layout/popup_api_key_tip.xml` — 需求 4：新增气泡内容布局（正文 + 底部「了解」按钮），中文长正文完整显示不截断；背景改用需求方提供的 `@drawable/bg_bubble`（矢量 layer-list，尖嘴距左 52dp），移除独立三角 View 与 backgroundTint；`bg_bubble.xml` 调整：圆角 18dp→12dp、尖嘴 28dp×22dp→20dp×12dp、主体 bottom 让位 22dp→12dp、fillColor 灰色 `#FFBDBDBD`；气泡宽度设为**屏幕宽度的 2/3**（参考 `MainActivity.showSortMenu()` 的 popupWidthPx 做法，由 `PopupWindow` 构造参数决定宽度，布局根与正文改 `match_parent`、移除 maxWidth/minWidth）；高度自适应内容：窗口高度 = 两遍测量值 + 12dp 余量（两遍测量 = EXACTLY 宽度首遍测完 `forceLayout()` 再测），移除第 12 轮根布局 `minHeight` 下限（按钮「只露出来一点点」真因不是窗口高度，minHeight 只会在按钮下方产生空白）；**「了解」按钮修复**：`btnApiKeyTipGotIt` 设 `android:paddingTop="0dp"`、`android:paddingBottom="0dp"`，覆写 Material3 `Widget.Material3.Button.TextButton` 样式自带的竖向 padding——TextButton 无背景、可见部分即文字，26dp 固定高度内文字被竖向 padding 挤压裁剪成一条缝，这才是「按钮只露出来一点点」的真因；正文 textSize 11sp→**13sp**（增大 2 个字号）、lineSpacingMultiplier 0.9、paddingTop 4dp/paddingBottom 2dp、按钮 26dp；文字深色 `#FF212121`，链接用主题 `privacy_link_color`；「了解」按钮文字改用 `@color/green_500`（第 15 轮定稿，替代 Material 主题色 `?attr/colorPrimary`）；不新增 `colors.xml` 资源。
- `app/android/app/src/main/res/drawable/bg_api_key_tip_arrow.xml` — 删除：改用 9-patch 气泡边框承载三角，不再使用独立三角 View。
- `app/android/app/src/main/res/drawable/bg_bubble.xml` — 复用需求方提供的矢量气泡（layer-list：圆角矩形主体；尖嘴距左 42dp）；按需求方本轮要求调整几何：圆角 18dp→12dp、尖嘴 28dp×22dp→20dp×12dp（中心距气泡左边缘 42+10=52dp）、主体 bottom 让位 22dp→12dp；主体 `solid` 与尖嘴 `path` 的 `fillColor` 保持灰色 `#FFBDBDBD`；该文件未跟踪，必须随本任务一并提交。
- `app/android/app/src/main/res/drawable/bubble.9.png` 与 `app/android/app/src/main/res/drawable-mdpi/bg_api_key_tip_bubble.9.png` — 已被需求方移除，不再使用。
- `app/android/app/src/main/res/values/colors.xml` / `app/android/app/src/main/res/values-night/colors.xml` — 需求 7：新增专用不可用文字色 `ai_disabled_text`（浅色主题浅灰、深色主题暗灰），供 loading 时 hint 与两个标签文字切换；第 16 轮定稿，替换与 `onSurfaceVariant` 过于接近的 `secondary`。
- `app/android/app/src/main/res/layout/activity_ai_model_select.xml` — 需求 7 第 17 轮：仅为包裹 `etCustomModel` 的 `TextInputLayout` 加 `android:id="@+id/tilCustomModel"`（供代码直接访问 hint 颜色 API）；**不改其它任何属性**（特别是不改 textSize/间距/文案/虚线）。
- `app/android/app/src/main/res/values/strings.xml` — 新增气泡正文、链接文案、「了解」等中文文案。
- `app/android/app/src/main/res/values-en/strings.xml` — 同步新增英文文案（中英 key 集合一致）。

## 非目标

- 非目标：不修改 `app/backend/**`、`app/frontend/**`、`.harness/**`。
- 非目标：不改动 `AiApiKeyStore`、`AiSelectionStore`、`AiProviderRegistry`、`AiChatClient`、`AiModelRepository` 的既有方法签名、存储键与网络协议（`AiProviderRegistry.providers` **列表顺序**允许按需求 6 调整）。
- 非目标：不新增依赖；不新增 Room 表/字段、不升级数据库版本。
- 非目标：不修改 `ic_question.xml` 的图形内容，也不新增重复的问号图标资源。
- 非目标：不改动「清除 API KEY」的确认弹窗流程、「添加模型」的输入过滤与查重逻辑、「重新查询」的网络请求逻辑。
- 非目标：不改变 `TitleBar` 组件自身实现、`AiProviderAdapter` 的项布局与选中态。
- 非目标：不新增 Android 单元测试（Android 栈当前无测试资产，`test_gate.py` 判定为 `not_applicable`，验证以 `gradle app:compileDebugKotlin` 为准）。

## 涉及模块与接口变更

| 模块 | 变更 | 验收要点 |
|---|---|---|
| `dialog_ai_provider_list.xml` | `paddingTop` 由 8dp 改为 16dp，`paddingBottom` 保持 16dp | 弹窗展开后首项上方留白 16dp |
| `AiIntegrationActivity.setupSaveKey()` | 「保存」「清除」的点击监听器入口先调用 `binding.etApiKey.clearFocus()` 并调用 `hideSoftInputFromWindow` 隐藏输入法，再执行原 `saveApiKey()`/`clearApiKey()` | 空 KEY 校验失败分支同样清除焦点 |
| `AiIntegrationActivity` 气泡 | 新增问号图标点击监听：以图标为锚点，在其**上方**弹出 `PopupWindow`，背景用需求方矢量图 `@drawable/bg_bubble`（尖嘴中心距气泡左边缘 52dp = 42dp 左偏移 + 10dp 半宽）；气泡宽度设为屏幕宽度的 2/3：`popupWidthPx = resources.displayMetrics.widthPixels * 2 / 3` 传入 `PopupWindow` 构造（参考 `MainActivity.showSortMenu()` 的 popupWidthPx 做法）；`apiKeyTipOffsets()` 用 `TIP_OFFSET_DP = 52f`、`xOff = anchor.width/2 - tipOffset`（**取消 6dp 左移，整体右移回正**），尖嘴对准问号顶部中心；高度自适应内容：窗口高度 = 两遍测量值 + 12dp 余量（不设 minHeight 下限，第 12 轮 minHeight 已证明只增加按钮下方空白），并保留 `isClippingEnabled = false`；`yOff` 用与窗口相同的最终高度计算，并整体**下移 2dp**（`TIP_SHIFT_DOWN_DP = 2f`，相对第 11 轮位置再上移 1dp）；`yOff` 保留图标上方约 4dp 间隙；正文 `SpannableStringBuilder` 中《隐私政策》用 `ClickableSpan` 设置为 `DocViewerActivity` + `DOC_PRIVACY` 跳转，样式沿用 `privacy_link_color`、无下划线、加粗；点击链接**不调用** `dismiss()`，从隐私政策页返回后气泡仍显示；「了解」按钮 `dismiss()` | 气泡显示正文原文、灰色面板与底部朝下小尖嘴；高度随内容自适应、按钮完整可见；点击链接跳转且气泡保留；点击「了解」关闭 |
| `AiIntegrationActivity.refreshApiKeyLabel()` | 不再把「已保存」 suffix 拼进 `tvApiKeyLabel`；改为未保存时 `tvApiKeySaved.gone`、已保存时 `tvApiKeySaved.visible` 并保持绿色 | 已保存/未保存两种状态下标题右侧顺序正确 |
| `activity_ai_integration.xml` | API KEY 标题行改为 `tvApiKeyLabel`（固定宽）→ `ivApiKeyQuestion`（`ic_question`，`background=@null`）→ `tvApiKeySaved`（green，缺省 gone）→ 占位 `View`（`layout_weight=1`）→ `btnClearKey`（保持缺省 gone） | 问号图标始终位于「API KEY」与「已保存」之间，点击无按下/涟漪效果 |
| `popup_api_key_tip.xml` / `bg_bubble.xml` | 气泡布局含 `tvApiKeyTipContent`、`btnApiKeyTipGotIt`，无独立三角 `View`；`bg_bubble.xml` 圆角 12dp、尖嘴 20dp×12dp（距左 42dp）、主体 bottom 让位 12dp、fillColor 灰 `#FFBDBDBD`；根与正文 `match_parent`（宽度由 `PopupWindow` 构造参数 = 屏幕宽 2/3 决定，参考 `MainActivity.showSortMenu()`），正文 13sp / lineSpacingMultiplier 0.9 / 深色字，按钮 26dp、`paddingTop/paddingBottom="0dp"`（覆写 TextButton 样式竖向 padding，「了解」文字完整显示不被裁），padding 4dp/2dp；高度自适应内容：窗口高度 = 两遍测量值 + 12dp 余量（无 minHeight 下限）；正文链接按下无高亮（`highlightColor` 透明）；不添加全屏遮罩 | 气泡宽度为屏幕 2/3、高度自适应且「了解」按钮完整可见、圆角与尖嘴变小、灰底配深色字与主题色链接清晰，尖嘴对准问号顶部中心，正文不截断 |
| `AiModelSelectActivity` | 抽出 `exitSearchMode()`（`setQuery("")` + `isIconified = true`），替换现有 4 处重复代码；标题栏返回回调改为「搜索态则 `exitSearchMode()`，否则 `finish()`」；新增 `onBackPressedDispatcher` 回调，仿 `MainActivity.setupBackPressHandler()` | 搜索态首次返回只退搜索；非搜索态返回结束 Activity |
| `AiModelSelectActivity` 焦点 | 「添加」「重新查询」点击监听器入口先调用 `binding.etCustomModel.clearFocus()` 并隐藏输入法 | 空模型名校验失败分支同样清除焦点 |
| `AiModelSelectActivity` loading 禁用 | `fetchModels(showLoading=true)` 时 `setBelowDashEnabled(false)`（搜索框/重新查询/添加模型/列表 `isEnabled=false` + `alpha=0.4f`；hint 与 `tvAvailableTitle`/`tvEmptyModels` 文字切 `@color/ai_disabled_text`，恢复 `@color/onSurfaceVariant`；hint 同设 `hintTextColor` + `defaultHintTextColor`），onSuccess/onFailure/看门狗超时恢复；约 30s `postDelayed` 看门狗兜底（cancel + 恢复）；`onDestroy` 保留 `fetchCall?.cancel()` | loading 期间虚线以下不可操作且置灰、hint 与两标签明显变灰；成功/失败/超时/退出均恢复或取消 |
| `AiProviderRegistry.providers` | 列表顺序调整为 openai、anthropic、google、minimax、moonshot、alibaba、zhipu、deepseek、bytedance、tencent、xiaomi、baidu、openrouter | 弹窗展示顺序与上述一致，第一项仍为默认提供商 |
| `values/strings.xml` / `values-en/strings.xml` | 新增 `ai_api_key_tip_content`、`ai_api_key_tip_learned` 等 key；正文含 `%1$s` 占位符承载《隐私政策》链接文案 | 中英 key 集合一致，占位符数量一致 |

## 既有实现与复用

| 范式文件 | 复用点 | 说明 |
|---|---|---|
| `app/android/app/src/main/java/com/gemform/qing/activity/MainActivity.kt`（`setupBackPressHandler()` / `exitSearchMode()`） | 「`searchView.isIconified == false` 时先退出搜索、否则回调默认返回」与 `setQuery("")` + `isIconified = true` 的两行退出逻辑 | `AiModelSelectActivity` 直接仿写，不引入新的搜索状态字段 |
| `app/android/app/src/main/java/com/gemform/qing/activity/PrivacyConsentController.kt`（`buildContentWithLink()`） | `SpannableStringBuilder` + `ClickableSpan` + `LinkMovementMethod` + `updateDrawState` 去下划线/设 `privacy_link_color` + 加粗 | 气泡《隐私政策》链接仿写，`docType` 固定为 `DOC_PRIVACY` |
| `app/android/app/src/main/java/com/gemform/qing/activity/DocViewerActivity.kt` | `EXTRA_DOC` / `DOC_PRIVACY` 常量与 `startActivity(Intent(...).putExtra(...))` | 已有隐私政策页，直接复用，不新建页面 |
| `app/android/app/src/main/java/com/gemform/qing/activity/ThemeSettingActivity.kt`（`themePopup` / `bottomPanelPopup`）、`MainActivity.kt`（`sortPopup`） | `PopupWindow` 构建、`isOutsideTouchable`、`showAsDropDown` 锚点定位、`dismiss()` 生命周期 | 气泡沿用既有 PopupWindow 范式（上方定位通过调整 `showAsDropDown` 的 y 偏移实现），不引入 DialogFragment；灰底为气泡面板自身背景，不是全屏遮罩 |
| `app/android/app/src/main/res/drawable/bg_sort_popup.xml` | 弹窗背景色与圆角写法 | 气泡圆角仿写，背景色改为中性浅灰；三角指针用独立 vector/drawable |
| `app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt`（`refreshApiKeyLabel()`） | `green_500` 作为「已保存」绿色 | 绿色文案使用 `ai_key_saved`（"已保存"），仅改为独立 `tvApiKeySaved` 承载；不使用 `ai_key_saved_suffix` |

## 功能需求（EARS）

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-SHEET-001 | Ubiquitous | The AI 提供商弹窗 shall 在列表顶部保留 16dp 空白（现有 8dp 基础上增加 8dp），底部保留 16dp。 | must |
| REQ-FOCUS-001 | Event-driven | WHEN 用户点击「保存」，the AI 集成页 shall 先清除 `etApiKey` 焦点并隐藏输入法，再执行保存逻辑（含空值校验失败分支）。 | must |
| REQ-FOCUS-002 | Event-driven | WHEN 用户点击「清除」，the AI 集成页 shall 先清除 `etApiKey` 焦点并隐藏输入法，再弹出清除确认框。 | must |
| REQ-FOCUS-003 | Event-driven | WHEN 用户点击「添加」，the 模型选择页 shall 先清除 `etCustomModel` 焦点并隐藏输入法，再执行添加逻辑（含空值校验失败分支）。 | must |
| REQ-FOCUS-004 | Event-driven | WHEN 用户点击「重新查询」，the 模型选择页 shall 先清除 `etCustomModel` 焦点并隐藏输入法，再发起查询。 | must |
| REQ-BACK-001 | State-driven | WHILE 搜索框处于展开搜索状态，WHEN 用户点击标题栏返回箭头，the 模型选择页 shall 清空查询并收起搜索框，且不调用 `finish()`。 | must |
| REQ-BACK-002 | State-driven | WHILE 搜索框处于展开搜索状态，WHEN 用户按系统返回键，the 模型选择页 shall 清空查询并收起搜索框，且不结束 Activity。 | must |
| REQ-BACK-003 | State-driven | WHILE 搜索框已收起，WHEN 用户点击标题栏返回箭头或按系统返回键，the 模型选择页 shall 结束 Activity 并返回上一页。 | must |
| REQ-TIP-001 | Ubiquitous | The AI 集成页 shall 在「API KEY」标题右侧、「已保存」绿字左侧显示 `ic_question`；未保存时「已保存」不显示，问号图标仍显示。 | must |
| REQ-TIP-002 | Event-driven | WHEN 用户点击问号图标，the AI 集成页 shall 在该图标上方弹出 `PopupWindow`，气泡使用需求方提供的矢量图 `@drawable/bg_bubble`（fillColor 灰 `#FFBDBDBD`、圆角 12dp、尖嘴 20dp×12dp、深色文字），宽度为屏幕宽度的 2/3，高度自适应内容（窗口高度 = 两遍测量值 + 12dp 余量）且窗口不被屏幕裁剪压缩（`isClippingEnabled = false`），底部「了解」按钮完整可见（按钮 `paddingTop/paddingBottom=0dp`，26dp 高度内文字完整显示不被裁剪），气泡相对锚点整体下移 2dp（相对第 11 轮再上移 1dp），按固定 52dp 尖嘴偏移使尖嘴朝下对准该图标顶部中心，正文 13sp 完整显示不截断，正文显示「API KEY 加密存储在应用数据，仅用于用户个人使用，本应用不会收集和上传，参考《隐私政策》」。 | must |
| REQ-TIP-003 | Optional feature | WHERE 气泡正文显示《隐私政策》，the AI 集成页 shall 以 `privacy_link_color`、无下划线、加粗的可点击 span 呈现该文案，点击后以 `DOC_PRIVACY` 打开 `DocViewerActivity`，且不调用 `dismiss()`、从隐私政策页返回后气泡仍显示，按下时无高亮（正文 TextView `highlightColor` 设为 `Color.TRANSPARENT`）。 | must |
| REQ-TIP-005 | Ubiquitous | The 气泡面板 shall 使用中性浅灰背景色（如 `#FFE0E0E0`），不添加全屏遮罩。 | must |
| REQ-TIP-006 | Ubiquitous | The 问号图标 shall 点击时无按下/涟漪效果（`background=@null`），但仍可点击弹出气泡。 | must |
| REQ-TIP-007 | Ubiquitous | The 气泡 shall 使用需求方提供的矢量图 `@drawable/bg_bubble.xml`（fillColor 灰 `#FFBDBDBD`、圆角 12dp、尖嘴 20dp×12dp、深色文字），宽度为屏幕宽度的 2/3（参考 `MainActivity.showSortMenu()` 的宽度做法），高度自适应内容（窗口高度 = 两遍测量值 + 12dp 余量）、窗口不越屏裁剪（`isClippingEnabled = false`）且底部「了解」按钮完整可见（按钮竖向 padding 0dp，文字不被裁），气泡整体下移 2dp（相对第 11 轮再上移 1dp），尖嘴中心距气泡左边缘固定 52dp 并对准问号图标顶部中心，正文 13sp 完整可见、不截断、不缺失尖嘴。 | must |
| REQ-TIP-004 | Event-driven | WHEN 用户点击气泡底部「了解」，the AI 集成页 shall 关闭气泡且不触发其他动作。 | must |
| REQ-TIP-008 | Ubiquitous | The 气泡「了解」按钮文字 shall 使用 `@color/green_500`（第 15 轮定稿），不再使用固定深色 `#FF212121` 或主题色 `?attr/colorPrimary`（正文仍为深色）。 | must |
| REQ-ORDER-001 | Ubiquitous | The AI 提供商选择弹窗 shall 按固定顺序展示：openai、anthropic、google、minimax、moonshot、alibaba、zhipu、deepseek、bytedance、tencent、xiaomi、baidu、openrouter。 | must |
| REQ-LOAD-001 | Event-driven | WHEN 用户点击「重新查询」并进入 loading（`fetchModels(showLoading=true)`），the 模型选择页 shall 将虚线 `vDashDivider` 以下部分（搜索框、重新查询按钮、手动添加模型输入框与按钮、模型列表区）设为不可用（`isEnabled=false` 且 `alpha=0.4f`，类似关闭 AI 集成开关的效果），且输入框 hint、「可用的模型」（`tvAvailableTitle`）、「暂无可用模型」（`tvEmptyModels`）文字同步改为明确的不可用色（专用 `@color/ai_disabled_text`），恢复时还原 `@color/onSurfaceVariant`；`TextInputLayout` 的 `hintTextColor` 与 `defaultHintTextColor` 均需设置（第 16 轮定稿）。 | must |
| REQ-LOAD-002 | Event-driven | WHEN 查询成功、失败或超时，the 模型选择页 shall 恢复虚线以下部分可用；另设约 30s 看门狗兜底，回调丢失时强制恢复可用并取消请求。 | must |
| REQ-LOAD-003 | Event-driven | WHEN 用户退出模型选择 Activity，the 页面 shall 取消进行中的模型查询（`fetchCall?.cancel()`）与相关协程，避免回调泄漏。 | must |

## 验收标准（必须可执行）

- [ ] 给定 AI 集成页打开提供商弹窗，断言列表 `paddingTop` 等于 16dp 且 `paddingBottom` 等于 16dp。验证：`grep -n 'paddingTop="16dp"\|paddingBottom="16dp"' app/android/app/src/main/res/layout/dialog_ai_provider_list.xml` 两行均命中。
- [ ] 给定 API KEY 输入框已获焦点，当点击「保存」，断言 `etApiKey.hasFocus()` 返回 false（含空 KEY 校验失败场景）。验证：`grep -c 'etApiKey.clearFocus()' app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` 返回值 >= 2、`grep -c 'hideSoftInputFromWindow' app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` 返回值 >= 1，且人工测试点击后输入框失焦、软键盘收起。
- [ ] 给定 API KEY 输入框已获焦点，当点击「清除」，断言 `etApiKey.hasFocus()` 返回 false、输入法隐藏且确认框正常弹出。验证：人工测试 + `grep -n 'btnClearKey' app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` 命中 clearFocus 调用。
- [ ] 给定手动添加模型输入框已获焦点，当点击「添加」或「重新查询」，断言 `etCustomModel.hasFocus()` 返回 false。验证：`grep -c 'etCustomModel.clearFocus()' app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` 返回值 >= 2、`grep -c 'hideSoftInputFromWindow' app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` 返回值 >= 1，且人工测试两项均失焦并收起软键盘。
- [ ] 给定搜索框处于搜索状态，当点击标题栏箭头，断言 Activity 未结束、`searchView.isIconified` 等于 true 且查询文本为空。验证：`grep -n 'setOnBackClickListener' app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` 命中 `exitSearchMode()` 分支，且人工测试页面保留。
- [ ] 给定搜索框处于搜索状态，当按系统返回键，断言先退出搜索状态、Activity 未结束；再次按返回键才结束。验证：`grep -n 'onBackPressedDispatcher.addCallback' app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` 命中，且人工测试两步行为。
- [ ] 给定搜索框已收起，当点击标题栏箭头或按系统返回键，断言 Activity 结束并返回 AI 集成页。验证：人工测试 + `grep -n 'finish()' app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` 命中。
- [ ] 给定未保存 API KEY，当进入 AI 集成页，断言「API KEY」右侧显示问号图标、「已保存」文字不可见。验证：`grep -n 'ivApiKeyQuestion\|tvApiKeySaved' app/android/app/src/main/res/layout/activity_ai_integration.xml` 命中，且人工测试可见性。
- [ ] 给定已保存 API KEY，当进入 AI 集成页，断言绿色「已保存」文字位于问号图标右侧。验证：人工测试 + `grep -n 'tvApiKeySaved' app/android/app/src/main/res/layout/activity_ai_integration.xml` 命中。
- [ ] 给定问号图标可见，当点击它，断言气泡显示于图标上方、宽度为屏幕宽度的 2/3、高度自适应内容（窗口高度 = 两遍测量值 + 12dp 余量）且底部「了解」按钮完整可见（按钮 26dp 高度、竖向 padding 0dp，「了解」文字完整显示）、使用需求方矢量图 `@drawable/bg_bubble`（圆角 12dp、尖嘴 20dp×12dp、fillColor 灰色）、尖嘴对准问号顶部中心（无额外左右偏移）、正文 13sp 完整显示不截断、点击图标无按下/涟漪效果、正文包含「API KEY 加密存储在应用数据，仅用于用户个人使用，本应用不会收集和上传，参考《隐私政策》」、底部显示「了解」。验证：`grep -n 'TIP_OFFSET_DP\|widthPixels \* 2 / 3' app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` 命中、`grep -n 'popupHeightPx\|measureApiKeyTipContent' app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` 命中显式高度（两遍测量值 + 余量常量，无 minHeight 下限）、`grep -n 'android:minHeight' app/android/app/src/main/res/layout/popup_api_key_tip.xml` 返回空（无 minHeight）、`grep -n 'btnApiKeyTipGotIt' -A6 app/android/app/src/main/res/layout/popup_api_key_tip.xml` 命中 `paddingTop="0dp"` 与 `paddingBottom="0dp"`、`grep -n 'forceLayout' app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` 命中两遍测量、`grep -n 'isClippingEnabled = false' app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` 命中（窗口不越屏裁剪）、`grep -n 'TIP_SHIFT_DOWN_DP = 2f' app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` 命中（整体下移 2dp，相对上一版再上移 1dp）、`grep -n 'bg_bubble\|android:radius="12dp"\|android:textSize="13sp"' app/android/app/src/main/res/layout/popup_api_key_tip.xml app/android/app/src/main/res/drawable/bg_bubble.xml` 命中，且 `grep -n 'android:background="@null"' app/android/app/src/main/res/layout/activity_ai_integration.xml` 命中，且人工测试视觉、尖嘴指向与「了解」按钮完整可见。
- [ ] 给定气泡已显示，当手指按下《隐私政策》链接，断言无按下高亮。验证：`grep -n 'highlightColor = Color.TRANSPARENT' app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` 命中，且人工测试按下无背景变化。
- [ ] 给定气泡已显示，当点击《隐私政策》，断言以 `DOC_PRIVACY` 打开 `DocViewerActivity` 隐私政策页面，且气泡未调用 `dismiss()`、从隐私政策页返回后气泡仍可见。验证：`grep -n 'DOC_PRIVACY' app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` 命中，且人工测试跳转与返回后气泡状态。
- [ ] 给定气泡已显示，当点击「了解」，断言气泡消失且页面状态未变。验证：`grep -n 'dismiss()' app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` 命中，且人工测试气泡关闭。
- [ ] 给定中英语言切换，断言 `values/strings.xml` 与 `values-en/strings.xml` 的 `ai_api_key_tip_` 前缀 key 数量相等且 >= 2。验证：`grep -c 'name="ai_api_key_tip_' app/android/app/src/main/res/values/strings.xml` 与 `grep -c 'name="ai_api_key_tip_' app/android/app/src/main/res/values-en/strings.xml` 返回值相等。
- [ ] 给定气泡显示，断言「了解」按钮文字为 `@color/green_500` 而非固定黑。验证：`grep -n 'green_500' app/android/app/src/main/res/layout/popup_api_key_tip.xml` 命中 `btnApiKeyTipGotIt`，且人工测试按钮文字为绿色。
- [ ] 给定打开 AI 提供商弹窗，断言展示顺序为 openai、anthropic、google、minimax、moonshot、alibaba、zhipu、deepseek、bytedance、tencent、xiaomi、baidu、openrouter。验证：`grep -n 'providerId = PROVIDER_' app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt` 输出顺序与上述一致，且人工测试弹窗顺序相同。
- [ ] 给定点击「重新查询」loading，断言虚线以下部分不可操作且置灰，hint 与「可用的模型」「暂无可用模型」文字为明确的不可用色。验证：`grep -n 'setBelowDashEnabled\|alpha = 0.4f' app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` 命中、`grep -n 'ai_disabled_text' app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` 命中颜色切换、`grep -n 'binding.tilCustomModel' app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` 命中（禁止再用 `etCustomModel.parent as? TextInputLayout`）、`grep -n 'android:id="@+id/tilCustomModel"' app/android/app/src/main/res/layout/activity_ai_model_select.xml` 命中、`grep -n 'hintTextColor\|defaultHintTextColor\|tvAvailableTitle\|tvEmptyModels' app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` 命中、`grep -n 'ai_disabled_text' app/android/app/src/main/res/values/colors.xml app/android/app/src/main/res/values-night/colors.xml` 均命中，且人工测试 loading 时 hint/两标签明显变灰、结束后还原。
- [ ] 给定查询超时或回调丢失，断言控件恢复可用。验证：`grep -n 'postDelayed\|30_000\|30000' app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` 命中看门狗，且 `grep -n 'fetchCall?.cancel()' app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` 命中（onDestroy 取消查询）。
- [ ] 给定改动全部落盘，在 `app/android` 执行 `gradle app:assembleDebug`，断言 exit code 0 且 APK 产物存在并新于源码。验证：`gradle app:assembleDebug`。
- [ ] 给定任务归档完成，断言 `ic_question.xml` 已随本任务提交。验证：`git show --stat HEAD` 输出包含 `ic_question.xml`。

## 非功能需求

| category | target |
|---|---|
| compatibility | 仅改 Android 端；不新增依赖、不升 minSdk/targetSdk |
| maintainability | 单类有效行数 <= 300、单方法 <= 50 行、圈复杂度 <= 10；`AiIntegrationActivity` 气泡逻辑拆为独立私有方法 |
| i18n | 新增文案全部进 `values/strings.xml` 与 `values-en/strings.xml`，key 集合一致 |
| security | 气泡文案不展示真实 API KEY；不改变 `AiApiKeyStore` 加密存储路径 |

## 假设清单

| ID | 假设 | 依据 | 若错误的影响 |
|---|---|---|---|
| A-1 | 「顶部增加 8dp 空白」=`paddingTop` 从现有 8dp 改为 16dp（净增 8dp） | `dialog_ai_provider_list.xml` 当前已有 `paddingTop="8dp"`；若为总数 8dp 则无需改动，与「增加」语义冲突 | 视觉留白不符，需将目标值改回 8dp 并重跑门禁 |
| A-2 | 问号图标位于 API KEY 标题行的标题与「已保存」之间，且未保存时仍显示 | 需求原文「'已保存'绿字的左边(如果有)」限定的是绿字位置，问号图标为常驻 | 未保存态图标缺失，需调整可见性 |
| A-3 | 点击《隐私政策》不关闭气泡，仅以 `DOC_PRIVACY` 启动 `DocViewerActivity`；返回原页后气泡仍显示 | 需求方本轮明确反馈「不是关闭气泡，而是跳转到新的activity展示隐私政策」 | 若需关闭气泡，在链接点击回调补 `dismiss()` 并重跑门禁 |
| A-4 | 气泡定位为问号图标上方，底部三角尖端朝下指向图标 | 需求方本轮明确反馈「气泡定位为问号图标的上方」 | 若改回下方，需调整定位偏移与三角朝向 |
| A-5 | 气泡正文与「了解」按钮文案新增到中英 `strings.xml`，不复用隐私弹窗的 `privacy_dialog_content_full` | 气泡文案为 API KEY 专用说明，与隐私弹窗正文不同 | 若复用既有文案，需调整 key 与文本断言 |
| A-9 | 气泡 `bg_bubble.xml` 主体与尖嘴 fillColor 改灰 `#FFBDBDBD`（中性灰适配黑白主题），不再叠加 `backgroundTint`；正文深色 `#FF212121`；「了解」按钮文字用 `@color/green_500`（第 15 轮定稿，替代主题色）；链接用主题 `privacy_link_color` | 人工测试反馈「bg_bubble 的 fillColor 改成灰色，适配黑白」与「文字是黑色的，需要改成Material button的颜色」→ 第 15 轮定稿「直接使用color/green_500」 | 对比不足时调整灰度值或按钮色取值，重跑门禁 |
| A-10 | 提供商弹窗顺序 = `AiProviderRegistry.providers` 列表顺序，按需求方第 14 轮指定：openai、anthropic、google、minimax、moonshot、alibaba、zhipu、deepseek、bytedance、tencent、xiaomi、baidu、openrouter；第一项仍为默认提供商（openai 不变） | 需求方明确给出 13 家顺序 | 顺序不符则重排列表并重跑门禁 |
| A-11 | 「虚线以下的部分」= 搜索框、重新查询按钮、手动添加模型输入框与按钮、模型列表区（不含顶部 logo/厂商名/虚线）；控件禁用方式仿 `applyAiEnabledState`：`isEnabled=false` + `alpha=0.4f`；输入框 hint 与 `tvAvailableTitle`/`tvEmptyModels` 文字在禁用时切专用 `@color/ai_disabled_text`、恢复 `@color/onSurfaceVariant`（第 16 轮定稿）；第 15 轮使用的 `secondary` 与 `onSurfaceVariant` 过于接近（浅色 #625B71 vs #49454F、深色 #CCC2DC vs #CAC4D0 几乎无差别）导致视觉上未变化，故新增 `ai_disabled_text`（浅色浅灰、深色暗灰）；hint 同时设置 `TextInputLayout.hintTextColor` 与 `defaultHintTextColor`，且**必须通过显式 id `binding.tilCustomModel` 访问 TIL**——第 16 轮 `(etCustomModel.parent as? TextInputLayout)` 恒为 null（Material TIL 内部把 EditText 包在 `FrameLayout` 里，`parent` 是 FrameLayout 而非 TIL），导致 TIL 侧颜色设置从未执行、hint 无变化（第 17 轮定稿）；不新增遮罩 View；超时恢复依赖 OkHttp onFailure（connect 15s/read 20s）+ 30s 看门狗兜底 | 需求方反馈「点重新查询在loading时，可以将虚线以下的部分设为不可用(类似关闭AI集成开关)，需要做好超时恢复可用及退出activity取消查询」与「输入框hint字体、可用的模型、暂无可用模型，字体也改成不可用的颜色」（第 16 轮重申未生效） | 若不可用色深浅仍需调整，改 `ai_disabled_text` 两主题取值重跑门禁 |
| A-7 | 隐藏输入法沿用项目既有 `InputMethodManager.hideSoftInputFromWindow(view.windowToken, 0)` 范式（`LrcSearchActivity` / `FeedbackActivity`），在 `clearFocus()` 之后调用 | 人工测试反馈「清除输入框焦点时，也要隐藏输入法」；项目已有同类实现 | 软键盘仍不收起，需改 `windowToken` 来源 |
| A-8 | 尖嘴偏移固定 52dp（42dp 左偏移 + 10dp 半宽），无额外左右偏移：`xOff = anchor.width/2 - 52*density`；气泡宽度 = 屏幕宽 2/3，高度自适应内容 = 两遍测量值 + 12dp 余量（移除第 12 轮的 minHeight 下限）；「了解」按钮只露出来一点点的**真因**：`btnApiKeyTipGotIt` 使用 Material3 `Widget.Material3.Button.TextButton` 样式（自带竖向 padding，无背景、可见部分即文字），26dp 固定高度内文字被竖向 padding 挤压裁成一条缝——与窗口高度无关（第 9-12 轮 WRAP_CONTENT / 测量值+12dp / 关裁剪 / minHeight 四种高度策略下症状完全相同，且第 12 轮 minHeight 只在按钮下方产生空白、按钮仍是缝，与「多出来的空白都在按钮的底部」反馈吻合）；修复 = 按钮 `paddingTop/paddingBottom="0dp"` 覆写样式 padding；保留 `isClippingEnabled = false`；气泡整体下移 2dp（`TIP_SHIFT_DOWN_DP = 2f`，相对第 11 轮再上移 1dp）；正文链接按下无高亮（`highlightColor = Color.TRANSPARENT`） | 人工测试反馈「虽然气泡窗口高度变大了，‘了解’按钮还是只露出来一点点。多出来的空白都在按钮的底部」 | 按钮文字仍被裁则改 `layout_height="wrap_content"` + `minHeight="26dp"` 自适应字体缩放；下限空白若需恢复可重加 minHeight |
| A-6 | 「灰底背景」= 气泡面板本身为中性灰 `#FFBDBDBD`，不添加全屏半透明遮罩 | 需求方本轮进一步指定 fillColor 改灰适配黑白 | 若灰度需调整，改 `bg_bubble.xml` 两处 fillColor 并重跑门禁 |

## 风险与回滚方案

| ID | 风险 | 概率/影响 | 回滚方案 |
|---|---|---|---|
| R-1 | 拆分 API KEY 标题行导致「已保存」绿色文字位置或可见性回归 | 中/中 | 回退 `activity_ai_integration.xml` 标题行与 `refreshApiKeyLabel()` 至原 Spannable 写法 |
| R-2 | `PopupWindow` 在旋转/重建后泄漏或锚点错位 | 低/中 | `onDestroy` 中 `dismiss()`；回退气泡相关新增文件与监听 |
| R-3 | `onBackPressedDispatcher` 回调与 `TitleBar` 返回箭头双重消费返回事件 | 中/中 | 统一走 `exitSearchMode()` 判据；回调只在搜索态拦截，其余交给默认返回 |
| R-4 | 中英 `strings.xml` 不同步造成英文界面 key 缺失 | 低/低 | 同步补齐英文 key 后重跑 `gradle app:assembleDebug` |
| R-5 | `ic_question.xml` 在归档提交时遗漏（需求方明确要求提交） | 中/中 | 交付前确认 `git show --stat HEAD` 包含该资源，遗漏则补提交；不新建替代图标 |
| R-6 | 气泡位置/高度/字号在人工视觉下仍不达预期 | 中/中 | 位置由 `TIP_OFFSET_DP = 52f` 控制并整体下移 `TIP_SHIFT_DOWN_DP = 2f`；高度 = 两遍测量值 + 12dp 余量 且 `isClippingEnabled = false`，`yOff` 与窗口高度同源；「了解」按钮竖向 padding 0dp 防文字裁剪；字号 13sp；人工测试确认后微调 |
| R-7 | 重新查询 loading 禁用态在回调丢失时无法恢复，控件一直不可用 | 低/中 | 30s 看门狗强制恢复 + `fetchCall.cancel()`；onSuccess/onFailure 均恢复；退出页面由 onDestroy 取消 |
