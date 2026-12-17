# AI 生成歌词：搜索页置顶插入、新建歌词弹窗入口、统一生成器与角标

taskId：`FEAT-20261217-02-ai-generated-lyrics`

```json clarify-request
{
  "status": "resolved",
  "understandingConfirmed": true,
  "blockedUntilAnswered": [],
  "questions": []
}
```

## 背景与目标

轻籁 Android 端已具备 AI 集成能力（FEAT-20261214-01：提供商选择、API KEY 加密存储、模型选择、连通性测试；FEAT-20261216-01：AI 启用开关）。当前 AI 能力仅限集成页自测，尚无业务消费方。歌词获取依赖 lrclib.net 搜索（`LrcSearchActivity`），搜不到歌词时用户只能手工新建（`PlayerActivity` 的「新建歌词」弹窗）。

本次新增「AI 生成歌词」能力，需求方提出 3 点：

1. 歌词搜索页（`LrcSearchActivity`）增加「AI 生成」按钮：调用 AI 生成带时间戳的 LRC 歌词并插入 RecyclerView 最顶部；要求 AI 同时返回专辑名与歌曲时长，未返回的部分显示「未知专辑」「未知时长」；AI 结果项右上角显示「AI生成」角标（仿照 `UnsupportedCornerLabel` 实现）。
2. 播放页（`PlayerActivity`）由「新建歌词」按钮打开的编辑弹窗（`LrcPreviewDialog`）中，在「保存」按钮旁增加「AI 生成」按钮，调用同一生成接口；无有效结果时弹 toast 提示。
3. 整理 AI 请求的 prompt 组织方式（当前歌词搜索是传歌手+歌名查询），并论证是否需要按语言环境翻译 prompt。

**prompt 与语言环境的规划结论（回应需求点 3）**：

- prompt 固定用英文模板（单条 user message），理由：格式约束指令的遵从度与协议兼容性最稳定，三家协议（OpenAI 兼容 / Google / Anthropic）均可直接承载同一段英文文本；不按 UI 语言环境翻译 prompt 本体。
- 歌词语言由 AI 根据歌曲名与歌手名自行决定（prompt 中明确「Never translate」约束）：中文歌出中文词、英文歌出英文词，与 App 语言设置无关。
- 语言环境只影响 UI 文案：按钮、toast、角标、「未知专辑」「未知时长」全部走 `strings.xml` 中英资源，随 `LanguageManager` 切换。
- AI 返回的元数据（专辑、时长）采用 LRC 标准元标签承载（`[al:专辑名]`、`[length:mm:ss]`），解析后从正文剥离；未返回即视为未知。选择 LRC 元标签而非 JSON 结构化输出的理由：响应天然是单块 LRC 文本，规避 markdown 围栏包裹 JSON 的常见退化输出。

目标：落地上述 3 点，形成第一个 AI 业务消费方；生成逻辑收敛为单一 `AiLrcGenerator`（前置校验 + prompt 构造 + 三协议请求/解析 + 元标签提取），两个入口共用，不重复造轮子。

## 需求方补充（第二轮）

1. **配置前置校验做成可跳转的引导弹窗**：点击「AI 生成」先判断 AI 能力开关；未开启时弹窗提示用户跳转「AI 集成」页面开启开关；开关已开但未设置提供商/模型时弹同类提示；不发起请求。
2. **网络请求控制**：设置超时避免长时间空转；退出 Activity（或弹窗关闭）时取消未完成的请求。

## 需求方补充（第三轮 · 人工测试反馈）

1. **双按钮禁用态着色统一**：搜索页「AI 生成」与「搜索」两个按钮在任一流程进行中（搜索进行中或 AI 生成进行中）被禁用时，两者的背景色与文字颜色须按同一套着色规则变化——沿用「点击搜索按钮」既有的 `colorPrimary` 半透明底（`0xCC`）+ `onPrimary` 半透明字（`0x99`）做法；不得出现 Material 默认禁用态黑底（当前点击「AI 生成」时两按钮变黑、点击「搜索」时「AI 生成」变黑，均属缺陷）。两个状态结束时两个按钮一并恢复原色。
2. **歌词编辑弹窗 AI 生成 loading 与光标控制**：`LrcPreviewDialog` 点击「AI 生成」期间须显示 loading 指示（复用弹窗内 progressBar），并让编辑区 `etLrcContent` 光标停止闪烁（`isCursorVisible=false`）；生成结束（成功或失败）后隐藏 loading 并恢复光标闪烁。
3. **loading 位置居中**（第四轮反馈）：歌词编辑弹窗的 loading 指示须位于弹窗可视区域正中央，不得贴近底部按钮区。
4. **prompt 相关性约束**（第四轮反馈）：当前生成歌词与输入的歌名/歌手完全不相干。须优化 prompt：明确要求歌词主题、意象、情绪围绕给定的歌名与歌手展开；当歌名/歌手信息不足以确定具体歌曲时，要求模型据此原创一首「主题紧扣歌名、风格贴合歌手」的歌词，禁止输出与歌名无关的通用套话歌词。保留格式/LRC/语言/Never translate 等既有约束。
5. **AI 生成成功后列表滚动到顶**（第五轮反馈）：`LrcSearchActivity` 生成成功并 `add(0, ...)` 置顶插入后，须参考 `AiModelSelectActivity` 的 `binding.rvModels.post { binding.rvModels.smoothScrollToPosition(0) }` 用法，让结果列表平滑滚动到顶部，确保新插入的 AI 项可见。
6. **搜索结果 item 改用卡片样式**（第五轮反馈）：歌词搜索结果 item（`item_lrc_search_result.xml`）改用 MainActivity 列表（如 `item_song.xml`）的卡片样式——外层 `CardView`（`layout_marginHorizontal=8dp`、`layout_marginVertical=4dp`、`cardCornerRadius=8dp`、`cardElevation=2dp`），内层内容区背景 `@color/recycler_item_bg`；保留既有全部 id（`tvTrackName`/`tvArtistName`/`tvAlbumName`/`tvDuration`/`ivModified`/`aiLabel`）与交互/角标行为。
7. **弹窗生成期间禁用保存**（第五轮反馈）：歌词编辑弹窗点击「AI 生成」后，`btnSave` 须设为不可用（`isEnabled=false`），生成结束（成功/失败/取消）后再恢复可用；避免生成中保存半状态内容。
8. **item 改短且左右与按钮对齐**（第六轮反馈）：搜索结果 item 高度缩短（收紧内边距/行距），左右边距改为与搜索按钮行一致（`layout_marginHorizontal="16dp"`），使 item 左右边缘与「AI 生成」「搜索」按钮行对齐。
9. **选中黄框刚好包住卡片 item**（第六轮反馈，第七轮修订）：点击 item 后的黄色选中框（`@drawable/bg_lrc_item_selected`）不追求外扩（外扩会被 CardView 圆角裁剪，视觉失败），改为「刚好包住卡片 item」——作为 card 的选中背景动态显隐：选中时显示、未选中时隐藏；黄框描边 2dp、颜色 `@color/quality_sq`、圆角与卡片一致（8dp），四边贴合卡片边缘、视觉上围绕整张卡片清晰可见。

## 范围

本次变更允许触碰的路径前缀（`review_gate.py` 按此做 SCOPE-OUT-OF-BOUNDS 前缀匹配）：

- `app/android/app/src/main/java/com/gemform/qing/util/ai/AiLrcGenerator.kt` — 新增：AI 歌词生成器（配置可用性校验、prompt、三协议请求与响应解析、`[al:]`/`[length:]` 元标签提取）
- `app/android/app/src/main/java/com/gemform/qing/ui/AiSetupDialog.kt` — 新增：AI 配置缺失引导对话框（提示前往「AI 集成」开启开关/补齐提供商与模型）
- `app/android/app/src/main/java/com/gemform/qing/model/LrcSearchResult.kt` — 新增 `isAiGenerated` 字段
- `app/android/app/src/main/java/com/gemform/qing/adapter/LrcSearchResultAdapter.kt` — 角标可见性绑定、未知专辑/未知时长显示
- `app/android/app/src/main/java/com/gemform/qing/widget/UnsupportedCornerLabel.kt` — 扩展 `labelText` 自定义属性（缺省「不支持」）
- `app/android/app/src/main/java/com/gemform/qing/activity/LrcSearchActivity.kt` — 「AI 生成」按钮、生成中状态、结果置顶插入
- `app/android/app/src/main/java/com/gemform/qing/activity/PlayerActivity.kt` — 「新建歌词」打开弹窗时传入歌曲信息以启用弹窗内 AI 按钮
- `app/android/app/src/main/java/com/gemform/qing/ui/LrcPreviewDialog.kt` — 新增「AI 生成」按钮与生成回调
- `app/android/app/src/main/res/layout/activity_lrc_search.xml` — 搜索按钮行改造为「AI 生成」+「搜索」双按钮
- `app/android/app/src/main/res/drawable/bg_lrc_item_selected.xml` — 选中黄框加大并外扩到 item 外侧
- `app/android/app/src/main/res/layout/item_lrc_search_result.xml` — item 右上角新增「AI生成」角标
- `app/android/app/src/main/res/layout/view_lrc_preview.xml` — 底部按钮区新增「AI 生成」按钮
- `app/android/app/src/main/res/values/attrs.xml` — 新增 `UnsupportedCornerLabel` declare-styleable（`labelText`）
- `app/android/app/src/main/res/values/strings.xml` — 新增 AI 生成歌词相关中文文案
- `app/android/app/src/main/res/values-en/strings.xml` — 同步新增英文文案（中英 key 集合一致）
- `app/android/app/src/main/res/raw/manual.md` — 手册补充「AI 生成歌词」说明
- `app/android/app/src/main/res/raw-en/manual.md` — 手册英文侧同步补充

## 非目标

- 非目标：不修改 `app/backend/**`、`app/frontend/**`、`.harness/**`。
- 非目标：不改动既有 AI 基础设施（`AiProviderRegistry`、`AiChatClient`、`AiModelRepository`、`AiSelectionStore`、`AiApiKeyStore` 的既有方法签名与存储键）。
- 非目标：不新增依赖（复用 OkHttp 5.5.1 / org.json）；不新增 Room 表/字段、不升级数据库版本。
- 非目标：不做流式输出、生成进度条分段、生成历史缓存或 AI 结果持久化；生成中仅用既有 progressBar/按钮禁用态表达。
- 非目标：不按 UI 语言翻译 prompt 本体（见背景与目标规划结论）；不实现「按 App 语言强制翻译歌词」。
- 非目标：不改动 `LrcFetcher`（lrclib 搜索）既有逻辑与 lrclib 结果项的展示。
- 非目标：不改动 `item_song.xml` 的「不支持」角标（组件扩展保持缺省行为不变）。
- 非目标：不新增 Android 单元测试（项目 Android 栈当前无测试资产，`test_gate.py` 判定为 `not_applicable`）。

## 涉及模块与接口变更

| 模块 | 变更 | 验收要点 |
|---|---|---|
| `AiLrcGenerator`（新增 object） | `suspend fun checkAvailability(context): Availability` 返回 `READY`/`AI_DISABLED`/`PROVIDER_OR_MODEL_MISSING`/`API_KEY_MISSING`；`generate(context, artist, title, callback): Call?`：构造 prompt → 按协议发请求 → 解析响应提取 LRC 正文与 `[al:]`/`[length:]` 元标签；`AiLrcResult(lrcContent, albumName: String?, durationSeconds: Double?)`；内部保留兜底校验，缺配置时回调失败且不发网络请求 | 三协议请求体与响应解析各自成立；prompt 含 `{artist}`/`{title}` 占位与「Never translate」约束；读取超时 90s；返回可取消 Call |
| `AiSetupDialog`（新增） | 静态方法 `show(activity, availability)`：按状态弹出引导对话框（标题 + 说明 + 「去设置」/「取消」），「去设置」启动 `AiIntegrationActivity` | 三个缺失状态各有对应提示文案；「取消」不跳转不请求 |
| `LrcSearchResult` | 新增 `val isAiGenerated: Boolean = false`；AI 结果 id 用负数时间戳（`-System.currentTimeMillis()`）避免与 lrclib 正数 id 冲突 | data class 相等性自动覆盖新字段；默认 false 不影响既有构造点 |
| `LrcSearchResultAdapter` | `bind` 内：`isAiGenerated` 控制 `aiLabel` 可见性；专辑名空白显示「未知专辑」；`duration < 0` 显示「未知」 | 普通结果项展示不变 |
| `UnsupportedCornerLabel` | `LABEL_TEXT` 常量改为可配置：新增 `labelText` 自定义属性（`obtainStyledAttributes` 读取，缺省「不支持」） | `item_song.xml` 不传属性时展示与现状完全一致 |
| `LrcSearchActivity` | 布局新增 `btnAiGenerate`；点击先 `checkAvailability`（缺失则弹 `AiSetupDialog` 引导），通过则发起生成；生成中禁用输入框与两个按钮并显示 progressBar；成功后结果 `add(0, ...)` 置顶插入；失败 toast；`onDestroy` 取消进行中的 Call；搜索态与生成态统一调用同一套双按钮着色方法 | 既有搜索流程不变；AI 项与普通项点击/长按行为一致；搜索中与生成中两按钮着色一致（非黑底） |
| `LrcPreviewDialog` | 新增可选参数（歌曲名/歌手名，非空时显示 `btnAiGenerate`）与宿主回调 `onAiGenerateClicked`；生成期间按钮禁用且文案切换为「正在生成」；宿主通过 `setGeneratedContent(text)` 把结果写入 `etLrcContent`；新增 `setAiGenerating(state)`（同步切换 loading 显隐与 `etLrcContent.isCursorVisible`）与 `dismiss()` 时的请求取消钩子 | 其他三个调用点（搜索页长按预览、播放页本地歌词编辑）不传参数则无 AI 按钮；生成中显示 loading 且光标停闪，结束后恢复 |
| `PlayerActivity` | `btnCreateLyrics` 点击打开弹窗时传入 `song.artist`/`song.title` 启用 AI 按钮；作为宿主承接弹窗的「AI 生成」回调：前置校验 → 发起生成 → 回填内容 / toast 失败；`onDestroy` 取消进行中的 Call | 既有保存/删除/空内容分支不变 |
| `activity_lrc_search.xml` | `btnSearch` 所在行改为水平 `LinearLayout`：「AI 生成」+「搜索」两个 `MaterialButton` 各占一半（`layout_weight=1`） | 双按钮均可容纳文案不截断 |
| `item_lrc_search_result.xml` | `border` FrameLayout 内新增 `UnsupportedCornerLabel`（id `aiLabel`，44dp，`top|end`，`app:labelText="@string/ai_lrc_tag"`，缺省 gone） | 与 `item_song.xml` 角标同尺寸同位置 |
| `view_lrc_preview.xml` | 底部按钮区新增 `btnAiGenerate`（TextButton，位于保存按钮左侧，缺省 gone）；歌词区新增 `progressBar` 作为 AI 生成 loading（缺省 gone） | 编辑态下按钮行排列为「AI生成｜保存｜取消」；生成中 loading 可见 |
| `values/attrs.xml` | `<declare-styleable name="UnsupportedCornerLabel">` + `labelText`（`format="string"`） | 编译通过 |
| `strings.xml` / `values-en/strings.xml` | 新增 `ai_generate`、`ai_generating`、`ai_lrc_tag`、`ai_lrc_unknown_album`、`ai_lrc_unknown_duration`、`ai_lrc_disabled`、`ai_lrc_no_model`、`ai_lrc_no_api_key`、`ai_lrc_empty_result`、`ai_lrc_failed`、`ai_setup_title`、`ai_setup_disabled_message`、`ai_setup_config_message`、`ai_setup_api_key_message`、`ai_go_to_settings` | 中英 key 集合一致；错误传输类文案复用既有 `ai_error_network`/`ai_error_http`/`ai_error_parse`/`ai_error_empty_response` |
| `raw/manual.md` / `raw-en/manual.md` | 歌词章节补充 AI 生成入口说明 | 中英同步 |

### prompt 模板（AiLrcGenerator 内常量，单条 user message）

```text
You are a professional lyricist. Write original, complete lyrics for a song titled "{title}" by artist "{artist}".

Relevance requirements (highest priority):
- The lyrics MUST be about this exact title and artist. Repeat the exact song title in the hook or chorus so it is unmistakably the subject.
- Build verses around imagery, mood and a story that fit the title and the artist style.
- If you do not know a real song with this title, still compose an original song whose theme is clearly derived from the title and whose tone suits the artist. NEVER fall back to generic filler lyrics unrelated to the title.

Strict rules:
1. Output plain LRC text only. No markdown code fences, no explanations, no extra commentary.
2. Write the lyrics in the language that matches the song title and artist name. Never translate the song into another language.
3. Optionally begin with LRC metadata tags, each on its own line, before any lyric line:
   [al:<album name>] — include only when you are confident about the actual album name; omit otherwise.
   [length:<mm:ss>] — the estimated total song duration.
4. After the metadata tags, output one lyric line per line, each prefixed with a millisecond timestamp tag [mm:ss.xxx], starting from [00:00.000] and advancing realistically across the estimated duration.
```

解析规则：`{title}`/`{artist}` 为 trim 后的输入；按行剥离 `[al:...]`/`[length:...]` 元标签行并提取值；`[length:mm:ss]` 折算秒数；剥离后正文须至少含 1 行匹配 `[mm:ss.xx(x)]` 时间戳，否则判为无效结果。请求参数：OpenAI 兼容与 Anthropic 带 `max_tokens=4096`，Google `generationConfig.maxOutputTokens=4096`；超时 connect 15s / read 90s。

## 既有实现与复用

| 范式文件 | 复用点 | 说明 |
|---|---|---|
| `app/android/app/src/main/java/com/gemform/qing/util/ai/AiChatClient.kt` | 三协议请求体构造（`buildOpenAiBody`/`buildGoogleBody`/`buildAnthropicBody`）、`chatUrl`/`extraHeaders` 鉴权头、enqueue + Call 取消范式 | `AiLrcGenerator` 仿写其请求构造；响应解析按协议新增（连通性测试只看状态码，本任务要取正文） |
| `app/android/app/src/main/java/com/gemform/qing/util/ai/AiSelectionStore.kt` + `AiApiKeyStore.kt` | `isAiEnabled`/`getProviderId`/`getModelId`/`read(providerId)` | 前置校验直接复用，不新键 |
| `app/android/app/src/main/java/com/gemform/qing/widget/UnsupportedCornerLabel.kt` + `item_song.xml` 用法（44dp / `top|end` / gone） | 梯形角标几何与挂载方式 | 同一组件扩展 `labelText` 属性，不建平行组件 |
| `app/android/app/src/main/java/com/gemform/qing/activity/LrcSearchActivity.kt` | `setSearchingState`（禁用态着色）、`progressBar` 显隐、`submitList` 列表更新 | AI 生成中状态沿用同一模式 |
| `app/android/app/src/main/java/com/gemform/qing/util/lyrics/LrcFetcher.kt` | OkHttp enqueue + `cancelAll` 请求生命周期范式 | `AiLrcGenerator` 的 Call 管理与 Activity `onDestroy` 取消沿用 |
| `app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` 的 `confirmDeleteModel` | AlertDialog 确认框范式（标题/正文/正向/负向按钮 + `danger_text`/`secondary` 配色） | `AiSetupDialog` 的「去设置」「取消」按钮排布仿写此范式 |
| `app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` | 「AI 集成」页面入口与 `AiSelectionStore`/`AiApiKeyStore` 读写位置 | 引导弹窗的「去设置」直接 `startActivity(AiIntegrationActivity::class.java)`，不改动该页面 |

## 功能需求（EARS）

### AI 生成器（AiLrcGenerator）

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-GEN-001 | Ubiquitous | The AiLrcGenerator shall 以输入框提供的歌手名与歌曲名填充 prompt 模板，向已选 AI 提供商发起一次对话请求，要求返回含 `[al:]`/`[length:]` 元标签与逐行时间戳的纯 LRC 文本。 | must |
| REQ-GEN-002 | Ubiquitous | The prompt shall 约束歌词语言跟随歌曲名与歌手名的语言（Never translate），且输出不带 markdown 围栏与解释文字。 | must |
| REQ-GEN-003 | Ubiquitous | The AiLrcGenerator shall 按提供商协议解析响应正文：OpenAI 兼容取 `choices[0].message.content`，Google 取 `candidates[0].content.parts[*].text`，Anthropic 取 `content[*].text`（type=text 拼接）。 | must |
| REQ-GEN-004 | Event-driven | WHEN 响应正文含 `[al:]` 元标签，the AiLrcGenerator shall 提取专辑名到 `AiLrcResult.albumName`；WHEN 含 `[length:mm:ss]` 元标签，shall 折算秒数到 `durationSeconds`。 | must |
| REQ-GEN-005 | Unwanted | IF 响应正文缺失 `[al:]` 或 `[length:]` 元标签，THEN the AiLrcGenerator shall 将对应字段置为 null，仍正常返回其余歌词正文。 | must |
| REQ-GEN-006 | Ubiquitous | The AiLrcResult.lrcContent shall 已剥离 `[al:]`/`[length:]` 元标签行。 | must |
| REQ-GEN-007 | Unwanted | IF 剥离元标签后的正文为空或不匹配任何 `[mm:ss.xx(x)]` 时间戳行，THEN the AiLrcGenerator shall 回调失败（无效结果文案）。 | must |
| REQ-GEN-008 | Unwanted | IF 调用方未做前置校验而直接调用生成接口，THEN the AiLrcGenerator shall 兜底校验失败、回调失败文案且不发起网络请求。 | must |
| REQ-GEN-009 | Ubiquitous | The AiLrcGenerator shall 提供 `suspend fun checkAvailability(context): Availability`，按「AI 开关 → 提供商/模型 → API KEY」顺序判定并返回对应状态，供宿主在点击入口时先行拦截。 | must |
| REQ-GEN-010 | Ubiquitous | The prompt shall 以最高优先级约束歌词主题紧扣给定歌名与歌手（副歌重复歌名、意象/情绪/故事贴合歌名与歌手风格），当无法对应真实歌曲时仍原创一首主题源自歌名的歌词，禁止输出与歌名无关的通用套话。 | must |

### 配置前置校验与引导（AiSetupDialog）

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-GATE-001 | Event-driven | WHEN 用户点击任一「AI 生成」入口，the system shall 先执行配置前置校验，校验通过才发起生成请求。 | must |
| REQ-GATE-002 | Unwanted | IF AI 能力开关处于关闭状态，THEN the system shall 弹出引导对话框，提示用户前往「AI 集成」开启开关，且不发起生成请求。 | must |
| REQ-GATE-003 | Unwanted | IF AI 能力开关已开启但未设置提供商或未设置模型，THEN the system shall 弹出引导对话框，提示用户前往「AI 集成」完成设置，且不发起生成请求。 | must |
| REQ-GATE-004 | Unwanted | IF 目标提供商未保存 API KEY，THEN the system shall 弹出引导对话框，提示前往「AI 集成」保存 API KEY，且不发起生成请求。 | must |
| REQ-GATE-005 | Event-driven | WHEN 用户在引导对话框点击「去设置」，the system shall 启动 `AiIntegrationActivity` 供其开启开关或补齐提供商/模型/API KEY。 | must |
| REQ-GATE-006 | Event-driven | WHEN 用户在引导对话框点击「取消」，the system shall 关闭对话框，不发起任何请求、不做页面跳转。 | must |
| REQ-GATE-007 | Ubiquitous | The 引导对话框 shall 区分三种缺失状态（开关未开/未设提供商或模型/未存 API KEY）给出各自文案，且均以「去设置」「取消」两个按钮结束。 | must |

### 网络请求控制

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-NET-001 | Ubiquitous | The AI 生成请求 shall 配置连接超时 15s、读取超时 90s；超时按失败回调结束等待，不允许长时间空转。 | must |
| REQ-NET-002 | Event-driven | WHEN 宿主 Activity 销毁，the system shall 取消进行中的生成请求 Call；WHEN 弹窗被关闭，shall 取消该弹窗发起的生成请求 Call。 | must |
| REQ-NET-003 | State-driven | WHILE 生成请求进行中，the system shall 禁用对应生成入口（按钮置灰 + 文案「正在生成」），杜绝并发重复请求。 | must |
| REQ-NET-004 | Unwanted | IF 请求已被取消，THEN the system shall 不再回调宿主 UI（不弹 toast、不改列表、不改弹窗内容）。 | must |
| REQ-NET-005 | State-driven | WHILE 搜索或 AI 生成任一流程进行中，the system shall 对「AI 生成」与「搜索」两个按钮统一施加既有搜索按钮的禁用着色（`colorPrimary` 底 `0xCC` alpha + `onPrimary` 字 `0x99` alpha），两流程结束时一并恢复，不得出现 Material 默认黑底禁用态。 | must |

### 歌词搜索页入口（LrcSearchActivity）

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-SRC-001 | Ubiquitous | The LrcSearchActivity shall 在搜索按钮旁显示「AI 生成」按钮。 | must |
| REQ-SRC-002 | Event-driven | WHEN 用户点击「AI 生成」且歌手名与歌曲名均为空白，the system shall toast 提示（复用既有 `artist_and_title_required`）且不发起请求。 | must |
| REQ-SRC-003 | Event-driven | WHEN 用户点击「AI 生成」且输入有效，the system shall 发起 AI 生成，期间禁用输入框与「AI 生成」「搜索」两个按钮、显示 progressBar，并将「AI 生成」按钮文案切换为「正在生成」。 | must |
| REQ-SRC-004 | Event-driven | WHEN 生成成功，the system shall 以负数唯一 id 构造 `LrcSearchResult(isAiGenerated=true)` 并插入列表顶部（index 0），既有列表项顺序不变。 | must |
| REQ-SRC-005 | Ubiquitous | The AI 结果项 shall 显示专辑名（AI 未返回时显示「未知专辑」）与时长（AI 未返回时显示「未知」），并在 item 右上角显示「AI生成」角标。 | must |
| REQ-SRC-006 | Event-driven | WHEN 生成失败或返回无效结果，the system shall toast 对应失败文案，恢复按钮可用态，且不改动当前列表。 | must |
| REQ-SRC-007 | Ubiquitous | The AI 结果项 shall 与普通搜索结果项交互一致：点击弹「使用歌词」确认后走既有保存流程，长按弹出预览编辑弹窗。 | must |
| REQ-SRC-008 | Event-driven | WHEN Activity 销毁时存在进行中的生成请求，the system shall 取消该 Call。 | must |
| REQ-SRC-009 | Event-driven | WHEN 用户点击「AI 生成」且配置前置校验未通过，the system shall 弹出引导对话框且不发起生成请求。 | must |
| REQ-SRC-010 | Event-driven | WHEN AI 生成成功并置顶插入结果，the system shall 参考 `AiModelSelectActivity` 用法以 `post { smoothScrollToPosition(0) }` 将结果列表平滑滚动到顶部，使新插入项可见。 | must |
| REQ-SRC-011 | Ubiquitous | The 歌词搜索结果 item shall 高度紧凑、左右边距与搜索按钮行对齐（`layout_marginHorizontal="16dp"`）。 | must |
| REQ-SRC-012 | State-driven | WHEN item 被选中，the system shall 显示「刚好包住卡片 item」的黄色选中框（2dp 描边、8dp 圆角、`@color/quality_sq`），作为卡片选中背景动态显隐、四边贴合卡片边缘；未选中时隐藏。 | must |

### 新建歌词弹窗入口（LrcPreviewDialog + PlayerActivity）

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-DLG-001 | State-driven | WHILE 弹窗由「新建歌词」按钮打开，the system shall 在保存按钮旁显示「AI 生成」按钮；WHILE 弹窗由其他入口打开，shall 不显示该按钮。 | must |
| REQ-DLG-002 | Event-driven | WHEN 用户点击弹窗内「AI 生成」，the system shall 由宿主 Activity 先执行配置前置校验，校验通过后以当前播放歌曲的歌手名与歌曲名发起生成。 | must |
| REQ-DLG-003 | Event-driven | WHEN 生成成功，the system shall 由宿主把歌词正文回填到弹窗编辑区 `etLrcContent` 并将光标置于末尾，弹窗保持打开（用户可继续编辑后手动保存）。 | must |
| REQ-DLG-004 | Event-driven | WHEN 生成失败或返回无效结果，the system shall 由宿主 toast 对应失败文案，弹窗保持打开且编辑区内容不变。 | must |
| REQ-DLG-005 | Unwanted | IF 生成过程中弹窗被关闭，THEN the system shall 取消进行中的 Call，不再回调 UI。 | must |
| REQ-DLG-006 | Event-driven | WHEN 用户点击弹窗内「AI 生成」且配置前置校验未通过，the system shall 弹出引导对话框且不发起生成请求。 | must |
| REQ-DLG-007 | State-driven | WHILE 弹窗内 AI 生成进行中，the system shall 显示 loading 指示且停止 `etLrcContent` 光标闪烁（`isCursorVisible=false`）；生成结束（成功/失败/取消）后 shall 隐藏 loading 并恢复光标闪烁。 | must |
| REQ-DLG-008 | State-driven | WHILE 弹窗内 AI 生成进行中，the system shall 在弹窗可视区域正中央显示 loading 指示（非贴近底部按钮区）。 | must |
| REQ-DLG-009 | State-driven | WHILE 弹窗内 AI 生成进行中，the system shall 将 `btnSave` 设为不可用（`isEnabled=false`）；生成结束（成功/失败/取消）后恢复可用。 | must |

### 角标组件（UnsupportedCornerLabel）

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-LBL-001 | Ubiquitous | The「AI生成」角标 shall 复用 `UnsupportedCornerLabel` 组件（等腰梯形贴合 item 右上角），通过新增 `labelText` 自定义属性配置文字。 | must |
| REQ-LBL-002 | Ubiquitous | The `labelText` 属性缺省值 shall 为「不支持」，`item_song.xml` 不传属性时角标展示与现状完全一致。 | must |
| REQ-LBL-003 | State-driven | WHILE 搜索结果项非 AI 生成，the system shall 隐藏 `aiLabel` 角标（gone）。 | must |

## 验收标准（必须可执行）

- [ ] AC1（编译通过）：在 `app/android` 执行 `gradle app:compileDebugKotlin`，退出码等于 0。验证：`gradle app:compileDebugKotlin`
- [ ] AC2（完整构建通过）：在 `app/android` 执行 `gradle app:assembleDebug`，退出码等于 0，且 `app/build/outputs/apk/debug/` 下存在 APK。验证：`gradle app:assembleDebug`
- [ ] AC3（AiLrcGenerator 存在且三协议解析齐备）：断言 `AiLrcGenerator.kt` 存在，含 `generate(`、`AiLrcResult`、`choices`、`candidates`、`[al:`、`[length:`，读取超时数值 >= 90000，含 `max_tokens` 与 `maxOutputTokens`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiLrcGenerator.kt').read_text(encoding='utf-8'); ks=['generate(','AiLrcResult','choices','candidates','[al:','[length:']; miss=[k for k in ks if k not in s]; assert not miss, miss; assert '90000' in s or '90, TimeUnit.SECONDS' in s; assert 'max_tokens' in s and 'maxOutputTokens' in s"`
- [ ] AC4（prompt 组织符合规划）：断言 `AiLrcGenerator.kt` 含 `{artist}` 与 `{title}` 占位符、`Never translate` 约束、`[00:00.000]` 起始时间戳约束。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiLrcGenerator.kt').read_text(encoding='utf-8'); assert '{artist}' in s and '{title}' in s; assert 'Never translate' in s; assert '[00:00.000]' in s"`
- [ ] AC5（配置可用性校验）：断言 `AiLrcGenerator.kt` 含 `checkAvailability` 与 `Availability` 状态（`AI_DISABLED`/`PROVIDER_OR_MODEL_MISSING`/`API_KEY_MISSING`/`READY`），并引用 `isAiEnabled`、`getProviderId`、`getModelId`、`AiApiKeyStore.read`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiLrcGenerator.kt').read_text(encoding='utf-8'); ks=['checkAvailability','Availability','AI_DISABLED','PROVIDER_OR_MODEL_MISSING','API_KEY_MISSING','READY','isAiEnabled','getProviderId','getModelId','AiApiKeyStore.read']; miss=[k for k in ks if k not in s]; assert not miss, miss"`
- [ ] AC6（元标签剥离与无效判定）：断言 `AiLrcGenerator.kt` 含剥离 `[al:]`/`[length:]` 行的逻辑与时间戳行判定（正文无时间戳行时回调失败，文案引用 `ai_lrc_empty_result`）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiLrcGenerator.kt').read_text(encoding='utf-8'); assert 'ai_lrc_empty_result' in s; assert 'Regex' in s or 'regex' in s.lower() or 'matches' in s"`
- [ ] AC7（模型新增字段）：断言 `LrcSearchResult.kt` 含 `val isAiGenerated: Boolean = false`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/model/LrcSearchResult.kt').read_text(encoding='utf-8'); assert 'isAiGenerated' in s and 'false' in s"`
- [ ] AC8（角标组件扩展且缺省不变）：断言 `UnsupportedCornerLabel.kt` 含 `obtainStyledAttributes` 与 `labelText`；`attrs.xml` 含 `declare-styleable name="UnsupportedCornerLabel"` 与 `labelText`；`item_song.xml` 不含 `labelText`。验证：`python -c "import pathlib; w=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/widget/UnsupportedCornerLabel.kt').read_text(encoding='utf-8'); assert 'obtainStyledAttributes' in w and 'labelText' in w; a=pathlib.Path('app/android/app/src/main/res/values/attrs.xml').read_text(encoding='utf-8'); assert 'UnsupportedCornerLabel' in a and 'labelText' in a; song=pathlib.Path('app/android/app/src/main/res/layout/item_song.xml').read_text(encoding='utf-8'); assert 'labelText' not in song"`
- [ ] AC9（搜索结果 item 挂载角标）：断言 `item_lrc_search_result.xml` 含 `com.gemform.qing.widget.UnsupportedCornerLabel`、id `aiLabel`、`app:labelText="@string/ai_lrc_tag"`、44dp、`visibility="gone"`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/item_lrc_search_result.xml').read_text(encoding='utf-8'); assert 'com.gemform.qing.widget.UnsupportedCornerLabel' in s; assert 'aiLabel' in s and '@string/ai_lrc_tag' in s; assert '44dp' in s; assert 'visibility=\"gone\"' in s"`
- [ ] AC10（adapter 绑定角标与未知态）：断言 `LrcSearchResultAdapter.kt` 含 `aiLabel` 可见性绑定（依据 `isAiGenerated`）、未知专辑文案 `ai_lrc_unknown_album`、未知时长判定（`duration < 0` 时显示 `ai_lrc_unknown_duration`）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/adapter/LrcSearchResultAdapter.kt').read_text(encoding='utf-8'); ks=['aiLabel','isAiGenerated','ai_lrc_unknown_album','ai_lrc_unknown_duration']; miss=[k for k in ks if k not in s]; assert not miss, miss; assert '< 0' in s.replace('＜','<') or '<0' in s"`
- [ ] AC11（搜索页双按钮布局）：断言 `activity_lrc_search.xml` 含 `btnAiGenerate` 且 text 为 `@string/ai_generate`，与 `btnSearch` 同处一个水平 `LinearLayout`（`btnAiGenerate` 声明先于 `btnSearch`），两者均含 `layout_weight`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_lrc_search.xml').read_text(encoding='utf-8'); assert 'btnAiGenerate' in s and '@string/ai_generate' in s; assert s.index('btnAiGenerate') < s.index('btnSearch'); assert s.count('layout_weight') >= 2"`
- [ ] AC12（搜索页生成流程）：断言 `LrcSearchActivity.kt` 引用 `AiLrcGenerator`、`checkAvailability`、`AiSetupDialog` 与 `ai_generating`，成功路径含置顶插入（`add(0,`），失败路径含 toast，`onDestroy` 中取消进行中的 Call。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/LrcSearchActivity.kt').read_text(encoding='utf-8'); ks=['AiLrcGenerator','checkAvailability','AiSetupDialog','ai_generating','add(0,','onDestroy']; miss=[k for k in ks if k not in s]; assert not miss, miss; assert 'Toast' in s"`
- [ ] AC13（弹窗 AI 按钮与参数化入口）：断言 `view_lrc_preview.xml` 含 `btnAiGenerate` 且缺省 `visibility="gone"`；`LrcPreviewDialog.kt` 新增构造参数（含 `aiArtist`/`aiTitle` 或等义命名，非空时 `btnAiGenerate` 可见）与宿主回调 `onAiGenerateClicked`；`PlayerActivity.kt` 的 `btnCreateLyrics` 点击块内传入了 `song.artist` 与 `song.title`；其余两个 `LrcPreviewDialog(` 调用点不传 AI 参数。验证：`python -c "import pathlib; x=pathlib.Path('app/android/app/src/main/res/layout/view_lrc_preview.xml').read_text(encoding='utf-8'); assert 'btnAiGenerate' in x and 'visibility=\"gone\"' in x; d=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/ui/LrcPreviewDialog.kt').read_text(encoding='utf-8'); assert 'aiArtist' in d and 'aiTitle' in d and 'onAiGenerateClicked' in d; p=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/PlayerActivity.kt').read_text(encoding='utf-8'); i=p.index('btnCreateLyrics.setOnClickListener'); blk=p[i:p.index('btnEnableLyrics')]; assert 'song.artist' in blk and 'song.title' in blk"`
- [ ] AC14（弹窗生成行为由宿主驱动）：断言 `LrcPreviewDialog.kt` 暴露 `setGeneratedContent`（写入 `etLrcContent` 并置光标）与 `setAiGenerating`（按钮禁用 + 「正在生成」文案），`PlayerActivity.kt` 引用 `AiLrcGenerator` 与 `ai_generating` 且失败路径 toast（引用 `ai_lrc_failed`），失败时不 dismiss 弹窗。验证：`python -c "import pathlib; d=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/ui/LrcPreviewDialog.kt').read_text(encoding='utf-8'); ks=['setGeneratedContent','setAiGenerating','btnAiGenerate']; miss=[k for k in ks if k not in d]; assert not miss, miss; assert 'etLrcContent' in d and 'setText' in d; p=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/PlayerActivity.kt').read_text(encoding='utf-8'); assert 'AiLrcGenerator' in p and 'ai_generating' in p and 'ai_lrc_failed' in p"`
- [ ] AC15（新增文案中英同步）：断言 `values/strings.xml` 与 `values-en/strings.xml` 均含 `ai_generate`、`ai_generating`、`ai_lrc_tag`、`ai_lrc_unknown_album`、`ai_lrc_unknown_duration`、`ai_lrc_disabled`、`ai_lrc_no_model`、`ai_lrc_no_api_key`、`ai_lrc_empty_result`、`ai_lrc_failed`，且中文 `ai_lrc_unknown_album` 含「未知专辑」、`ai_lrc_tag` 含「AI生成」。验证：`python -c "import pathlib; a=pathlib.Path('app/android/app/src/main/res/values/strings.xml').read_text(encoding='utf-8'); b=pathlib.Path('app/android/app/src/main/res/values-en/strings.xml').read_text(encoding='utf-8'); ks=['ai_generate','ai_generating','ai_lrc_tag','ai_lrc_unknown_album','ai_lrc_unknown_duration','ai_lrc_disabled','ai_lrc_no_model','ai_lrc_no_api_key','ai_lrc_empty_result','ai_lrc_failed']; miss=[k for k in ks if k not in a or k not in b]; assert not miss, miss; assert '未知专辑' in a and 'AI生成' in a"`
- [ ] AC16（手册同步更新）：断言 `raw/manual.md` 与 `raw-en/manual.md` 均含 AI 生成歌词相关说明（中文含「AI 生成」，英文含 AI generate 等表述）。验证：`python -c "import pathlib; c=pathlib.Path('app/android/app/src/main/res/raw/manual.md').read_text(encoding='utf-8'); assert 'AI 生成' in c; e=pathlib.Path('app/android/app/src/main/res/raw-en/manual.md').read_text(encoding='utf-8'); assert 'AI' in e and ('enerate' in e or 'AI lyrics' in e)"`
- [ ] AC17（新文件编码与换行）：断言 `AiLrcGenerator.kt` 为 UTF-8 无 BOM、CRLF 换行、文件结尾有换行。验证：`python -c "import pathlib; p=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiLrcGenerator.kt'); b=p.read_bytes(); assert b[:3]!=b'\xef\xbb\xbf' and b'\r\n' in b and b.endswith(b'\n')"`
- [ ] AC18（既有行为不变）：断言 `LrcSearchActivity.kt` 仍含 `LrcFetcher.searchLyrics`、`saveSelectedLyrics`、`onResultLongClick`；`PlayerActivity.kt` 仍含 `saveLyrics(`、`onEmptySave`；`item_song.xml` 的 `unsupportedLabel` 声明未改动宽度/位置属性。验证：`python -c "import pathlib; l=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/LrcSearchActivity.kt').read_text(encoding='utf-8'); assert 'LrcFetcher.searchLyrics' in l and 'saveSelectedLyrics' in l and 'onResultLongClick' in l; p=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/PlayerActivity.kt').read_text(encoding='utf-8'); assert 'saveLyrics(' in p and 'onEmptySave' in p; s=pathlib.Path('app/android/app/src/main/res/layout/item_song.xml').read_text(encoding='utf-8'); assert 'unsupportedLabel' in s and '44dp' in s"`
- [ ] AC19（既有 AI 基础设施零改动）：断言 `AiChatClient.kt`、`AiSelectionStore.kt`、`AiApiKeyStore.kt`、`AiProviderRegistry.kt` 本任务不修改（`git diff --name-only` 不含这四个文件）。验证：`git diff --name-only`
- [ ] AC20（引导对话框存在且三态文案齐备）：断言 `AiSetupDialog.kt` 存在，含 `show(`、三态分支（`AI_DISABLED`/`PROVIDER_OR_MODEL_MISSING`/`API_KEY_MISSING`）、「去设置」按钮回调启动 `AiIntegrationActivity`，并引用 `ai_setup_title`、`ai_setup_disabled_message`、`ai_setup_config_message`、`ai_setup_api_key_message`、`ai_go_to_settings`。验证：`python -c "import pathlib; p=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/ui/AiSetupDialog.kt'); assert p.exists(); s=p.read_text(encoding='utf-8'); ks=['AI_DISABLED','PROVIDER_OR_MODEL_MISSING','API_KEY_MISSING','AiIntegrationActivity','ai_setup_title','ai_setup_disabled_message','ai_setup_config_message','ai_setup_api_key_message','ai_go_to_settings']; miss=[k for k in ks if k not in s]; assert not miss, miss"`
- [ ] AC21（两入口都先校验后请求）：断言 `LrcSearchActivity.kt` 与 `PlayerActivity.kt` 均在发起生成前调用 `checkAvailability`，且未通过分支调用 `AiSetupDialog.show` 而不调用 `generate`。验证：`python -c "import pathlib; a=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/LrcSearchActivity.kt').read_text(encoding='utf-8'); b=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/PlayerActivity.kt').read_text(encoding='utf-8'); assert 'checkAvailability' in a and 'AiSetupDialog' in a; assert 'checkAvailability' in b and 'AiSetupDialog' in b"`
- [ ] AC22（超时配置）：断言 `AiLrcGenerator.kt` 配置连接超时 15s、读取超时 90s（数值可解析），且 `max_tokens`/`maxOutputTokens` 取 4096。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiLrcGenerator.kt').read_text(encoding='utf-8'); assert re.search(r'connectTimeout\(15', s) or '15, TimeUnit.SECONDS' in s; assert '90000' in s or '90, TimeUnit.SECONDS' in s; assert '4096' in s"`
- [ ] AC23（请求取消）：断言 `LrcSearchActivity.kt` 的 `onDestroy` 与 `PlayerActivity.kt` 的 `onDestroy` 均取消进行中的生成 Call，`LrcPreviewDialog.kt` 的关闭路径亦取消；取消后不弹 toast（`isCanceled` 判断存在）。验证：`python -c "import pathlib; a=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/LrcSearchActivity.kt').read_text(encoding='utf-8'); i=a.index('onDestroy'); assert 'cancel' in a[i:i+500].lower(); b=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/PlayerActivity.kt').read_text(encoding='utf-8'); j=b.index('onDestroy'); assert 'cancel' in b[j:j+800].lower(); d=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/ui/LrcPreviewDialog.kt').read_text(encoding='utf-8'); assert 'cancel' in d.lower()"`

- [ ] AC24（双按钮禁用态着色统一）：断言 `LrcSearchActivity.kt` 含统一着色方法 `setButtonDimmed`（含 `backgroundTintList`、`setTextColor`、`0xCC`、`0x99`），且搜索态与生成态均对 `btnSearch`、`btnAiGenerate` 两按钮各调用一次（方法名出现 >= 5 次：1 定义 + 4 调用）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/LrcSearchActivity.kt').read_text(encoding='utf-8'); assert s.count('setButtonDimmed(')>=5; assert 'backgroundTintList' in s and 'setTextColor' in s and '0xCC' in s and '0x99' in s"`
- [ ] AC25（弹窗 loading 与光标控制）：断言 `view_lrc_preview.xml` 含 `progressBar` 且缺省 gone；`LrcPreviewDialog.kt` 的 `setAiGenerating` 方法体同时引用 `progressBar`、`isCursorVisible` 与 `etLrcContent`。验证：`python -c "import pathlib; x=pathlib.Path('app/android/app/src/main/res/layout/view_lrc_preview.xml').read_text(encoding='utf-8'); assert 'progressBar' in x and 'visibility=\"gone\"' in x; d=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/ui/LrcPreviewDialog.kt').read_text(encoding='utf-8'); i=d.index('fun setAiGenerating'); blk=d[i:i+800]; assert 'progressBar' in blk and 'isCursorVisible' in blk and 'etLrcContent' in blk"`
- [ ] AC26（loading 居中）：断言 `view_lrc_preview.xml` 的 `progressBar` 使用居中约束（覆盖层 `FrameLayout` 或 `layout_gravity="center"`），不贴底、不在按钮区内。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/res/layout/view_lrc_preview.xml').read_text(encoding='utf-8'); i=s.index('ProgressBar'); blk=s[max(0,i-1200):i+400]; assert 'progressBar' in s and 'layout_gravity=\"center\"' in blk"`
- [ ] AC27（prompt 相关性约束）：断言 `AiLrcGenerator.kt` 的 PROMPT_TEMPLATE 含 Relevance requirements 段（要求歌词紧扣标题与歌手、hook/chorus 重复标题、禁止通用套话歌词），且保留 `{artist}`/`{title}`/`Never translate`/`[00:00.000]` 既有约束。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiLrcGenerator.kt').read_text(encoding='utf-8'); ks=['Relevance requirements','hook or chorus','generic filler','{artist}','{title}','Never translate','[00:00.000]']; miss=[k for k in ks if k not in s]; assert not miss, miss"`
- [ ] AC28（生成成功滚动到顶）：断言 `LrcSearchActivity.kt` 生成成功回调在 `add(0,` 置顶插入后有 `smoothScrollToPosition(0)` 且通过 `.post {` 包裹（参考 `AiModelSelectActivity`）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/LrcSearchActivity.kt').read_text(encoding='utf-8'); i=s.index('add(0,'); blk=s[i:i+500]; assert 'smoothScrollToPosition(0)' in blk and '.post' in blk"`
- [ ] AC29（item 卡片样式）：断言 `item_lrc_search_result.xml` 根元素为 `androidx.cardview.widget.CardView`，含 `cardCornerRadius="8dp"`、`cardElevation="2dp"`、`layout_marginHorizontal="16dp"`、`layout_marginVertical="4dp"`，内层背景 `@color/recycler_item_bg`，且保留 id `tvTrackName`/`tvArtistName`/`tvAlbumName`/`tvDuration`/`ivModified`/`aiLabel`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/item_lrc_search_result.xml').read_text(encoding='utf-8'); assert 'androidx.cardview.widget.CardView' in s; ks=['cardCornerRadius="8dp"','cardElevation="2dp"','layout_marginHorizontal="16dp"','layout_marginVertical="4dp"','@color/recycler_item_bg','tvTrackName','tvArtistName','tvAlbumName','tvDuration','ivModified','aiLabel']; miss=[k for k in ks if k not in s]; assert not miss, miss"`
- [ ] AC30（生成期间禁用保存）：断言 `LrcPreviewDialog.kt` 的 `setAiGenerating` 方法体内含 `btnSave.isEnabled = !generating`（或等义）且取消路径调用 `setAiGenerating(false)`。验证：`python -c "import pathlib; d=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/ui/LrcPreviewDialog.kt').read_text(encoding='utf-8'); i=d.index('fun setAiGenerating'); blk=d[i:i+700]; assert 'btnSave' in blk and 'isEnabled' in blk"`
- [ ] AC31（item 改短且左右对齐按钮）：断言 `item_lrc_search_result.xml` 根 CardView 含 `layout_marginHorizontal="16dp"`（与 activity_lrc_search.xml 按钮行 margin 一致），且内容区内边距/padding 收紧。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/item_lrc_search_result.xml').read_text(encoding='utf-8'); assert 'androidx.cardview.widget.CardView' in s; assert 'layout_marginHorizontal="16dp"' in s"`
- [ ] AC32（选中黄框贴合卡片）：断言 `bg_lrc_item_selected.xml` 为单层 `shape`（rectangle），含 `stroke` width >= 2dp、`corners android:radius="8dp"`、颜色 `@color/quality_sq`，不含 `layer-list`/负 `inset`；`item_lrc_search_result.xml` 中 `border` 为卡片内覆盖层。验证：`python -c "import pathlib,re; b=pathlib.Path('app/android/app/src/main/res/drawable/bg_lrc_item_selected.xml').read_text(encoding='utf-8'); assert 'shape' in b and 'layer-list' not in b and 'inset' not in b; m=re.search(r'android:width="(\d+)dp"',b); assert m and int(m.group(1))>=2; assert 'quality_sq' in b and '8dp' in b; s=pathlib.Path('app/android/app/src/main/res/layout/item_lrc_search_result.xml').read_text(encoding='utf-8'); assert 'android:id="@+id/border"' in s"`
## 非功能需求

| category | target |
|---|---|
| 兼容性 | minSdk 30 / targetSdk 37；复用 OkHttp/org.json，不新增依赖、不新增权限 |
| 性能 | 生成请求连接超时 15s / 读取超时 90s，超时即结束等待；响应解析在 OkHttp 回调线程完成，主线程只做 UI 更新；列表插入用 `submitList` 单次提交 |
| 安全 | 不打印 API KEY 明文；请求体只含歌手名与歌曲名，不携带本地歌曲路径等隐私信息 |
| 可维护性 | prompt 模板与解析规则集中在 `AiLrcGenerator` 单一 object；三协议差异不外泄到 UI 层 |
| 资源 | 新增字符串中英同步（AC15）；新增/修改文件 UTF-8 无 BOM、CRLF（AC17）；角标配色沿用既有 `songUnsupportedBg`/`songUnsupportedLabelText` |
| 可用性 | 生成中按钮禁用 + 文案反馈 + progressBar，杜绝重复点击引发并发请求 |

## 假设清单

| ID | 假设 | 依据 | 若错误的影响 |
|---|---|---|---|
| A-1 | [假设] 搜索页「AI 生成」按钮与「搜索」按钮同行双按钮布局（各占一半宽），位于输入框下方。 | 用户未指定位置；现有 `btnSearch` 独占一行，拆分双按钮是最小改动 | 若要标题栏图标入口等布局，改 `activity_lrc_search.xml` 与对应 AC11 即可 |
| A-2 | [假设] prompt 固定英文模板、不按 UI 语言环境翻译；歌词语言由 AI 按歌曲名/歌手名决定。 | 需求点 3 的规划论证（见背景与目标）；英文格式约束遵从度稳定，三家协议通用 | 若需求方要求 prompt 随 App 语言切换（中英双模板），需增加模板选择逻辑并改 AC4 |
| A-3 | [假设] AI 元数据（专辑/时长）用 LRC 标准元标签 `[al:]`/`[length:]` 承载，不用 JSON 结构化输出。 | 响应保持单块 LRC 文本，规避 markdown 围栏包 JSON 的退化输出；LRC 元标签是模型熟知的格式 | 若改 JSON 协议，解析与 AC6 相应重写；UI 行为不变 |
| A-4 | [假设] AI 结果项 id 取负数当前毫秒时间戳保证唯一；多次点击「AI 生成」会插入多个置顶项（不做去重/替换）。 | `LrcSearchResult.id: Long` 已定且 DiffUtil 依赖其唯一性；lrclib 真实 id 为正数 | 若要求只保留最新一条 AI 项，需增加「替换旧 AI 项」逻辑并补 AC |
| A-5 | [假设] 发起新搜索会清空列表（含既有 AI 项）；AI 项不做持久化，离开页面即消失。 | 既有 `startSearch` 已 `submitList(emptyList())`；歌词保存走 `.lrc` 文件，结果项本身无需留存 | 若要求保留 AI 项跨搜索存活，需改搜索清空逻辑 |
| A-6 | [假设] 前置校验（AI 开关关闭/未选模型/无 KEY）收敛在 `AiLrcGenerator` 内统一执行，两个入口共享同一套失败文案。 | FEAT-20261216-01 明确「业务侧拦截待后续需求」；本任务即首个业务消费方，收敛一处避免两入口各写一份 | 若要求入口各自定制文案/交互，改回调参数即可 |
| A-7 | [假设] 角标沿用 `songUnsupportedBg`/`songUnsupportedLabelText` 配色（灰底红字），仅文字不同。 | 用户要求「仿照 UnsupportedCornerLabel 实现」；不新增颜色资源 | 若要独立配色（如 AI 主题色），组件加颜色属性即可 |
| A-8 | [假设] 「未知专辑」「未知时长」的显示逻辑放 Adapter 层（有 Context 可取字符串资源）：专辑名空白显示未知专辑，`duration < 0`（AI 未返回时以 -1.0 哨兵）显示未知。 | `LrcSearchResult` 是无 Context 的纯数据类；Adapter 已负责 `formatDuration` 格式化 | 若哨兵值方案调整（如新增可空字段），改模型与 AC10 |
| A-9 | [假设] 弹窗内生成成功只填充编辑区、不自动保存，保存仍由用户点击「保存」触发（沿用既有 `onSave`/`onEmptySave` 分支）。 | 用户原话只要求「调同一个接口生成」并填充；自动保存会绕过用户对 AI 内容的确认 | 若要求生成后直接保存落盘，需改 `LrcPreviewDialog` 与 AC14 |
| A-10 | [假设] `LrcPreviewDialog` 以可选参数（artist/title，非空时启用 AI 按钮）区分入口；既有 3 个调用点中仅 `btnCreateLyrics` 传参。 | 用户明确「如果是点击新建歌词按钮打开的弹窗」才加按钮；参数化是最小侵入方案 | 若改为独立 Dialog 子类，改结构但行为一致 |
| A-11 | [假设] 不新增单元测试；`test_gate.py` 因 `app/src/test/**` 无测试资产判定 `not_applicable`。 | 同 FEAT-20261216-01 的 A-9；项目当前无 Android 测试资产 | 若后续补测试，`test_gate.py` 自动转为真实执行 |
| A-12 | [假设] 生成请求 `max_tokens`/`maxOutputTokens` 取 4096，覆盖完整 LRC 输出（歌词正文 + 元标签）。 | 歌词约 40-80 行，每行数十 token；4096 留有充足余量且在主流模型上限内 | 若用户选用小上限模型导致截断，截断正文仍含时间戳则照常展示，AC 不受影响 |
| A-13 | [假设] 配置缺失引导统一为一个对话框组件 `AiSetupDialog`（新建于 `ui/`），按三种缺失状态给不同文案，按钮为「去设置」+「取消」。 | 用户要求「弹窗提示用户跳转」而非 toast；三种状态文案不同但交互一致，单组件按状态分支成本最低 | 若需求方要求每个状态用不同弹窗样式，需拆成多个对话框 |
| A-14 | [假设] API KEY 缺失与「未设提供商/模型」归入同一类引导（同样跳转「AI 集成」页补齐），文案单独区分。 | 用户只点名提供商与模型；KEY 缺失同样导致请求不可用，同页可一并补齐 | 若 KEY 缺失要单独处理页跳转，可扩展 `AiSetupDialog` 分支 |
| A-15 | [假设] 「去设置」仅启动 `AiIntegrationActivity`（不 `finish()` 当前页）；用户返回后需重新点击「AI 生成」以重新校验。 | 最小侵入；两个入口都是 Activity/弹窗，跳转后自动重试会打断用户当前输入 | 若要求返回即自动重试生成，需在 `onResume` 记录待生成意图并重新校验 |
| A-16 | [假设] 前置校验放在点击入口处（宿主侧 `checkAvailability`），生成器内部保留同源兜底校验；二者共用同一 `Availability` 枚举与判定顺序。 | 用户明确「点击 AI 生成按钮时，先判断」；引导弹窗需要状态信息才能给文案 | 若校验下沉到生成器内部，宿主拿不到状态无法弹引导框 |

## 风险与回滚方案

| ID | 风险 | 概率/影响 | 回滚方案 |
|---|---|---|---|
| R-1 | 模型不遵守输出约束（漏时间戳、带围栏、夹带解释文字），解析失败率高 | 中/中 | 解析前做围栏剥离与行级容错（剥离元标签后按行保留）；无效结果走 REQ-GEN-007 失败提示；prompt 强约束 + AC4 断言锁住模板 |
| R-2 | 三协议响应结构差异导致某厂商解析错 | 中/中 | 三协议解析各自独立实现并以 `AiChatClient` 的请求构造为对齐基准（AC3 逐项断言）；联调时用集成页已配置的真实 KEY 逐厂商人工验证 |
| R-3 | 生成耗时偏长（>90s）或网络超时 | 中/低 | 90s 读取超时 + Call 可取消；失败 toast 引导重试；生成中按钮禁用避免重复排队 |
| R-4 | `UnsupportedCornerLabel` 扩展属性后 `item_song.xml` 既有角标回归 | 低/中 | 属性缺省值保持「不支持」（AC8 断言 `item_song.xml` 无 labelText 且既有 id/尺寸未动）；编译门禁兜底 |
| R-5 | DiffUtil 对负数 id 或新增字段的列表刷新异常 | 低/低 | data class 相等性自动覆盖 `isAiGenerated`；负 id 唯一性由时间戳保证（AC7/AC12 断言置顶插入路径） |
| R-6 | 响应被 `max_tokens` 截断，末行歌词不完整 | 低/低 | 截断正文仍含时间戳行则照常展示（用户可长按编辑补齐）；完全无效走失败提示；A-12 余量论证 |
| R-7 | 新增文件编码/换行不规范被 reviewer 记录 | 低/低 | AC17 断言拦截；写文件统一 CRLF、UTF-8 无 BOM |
| R-8 | 引导弹窗跳转「AI 集成」后用户返回，但两个入口未自动重试，需再点一次「AI 生成」 | 中/低 | A-15 已声明该行为；若要求自动重试，在 `onResume` 记录待生成意图并重新校验（改动集中在宿主） |
| R-9 | 生成请求在 Activity 销毁后才回调，误改已释放的 UI | 低/中 | REQ-NET-002/004：销毁即取消 Call，宿主回调前判 `isCanceled`（AC23 断言）；`AiLrcGenerator` 回调线程与 UI 分离，宿主统一在主线程更新 |

回滚（文件级还原，无数据库迁移、无依赖残留）：

1. 改动未提交：`git checkout -- <范围章节所列文件>`，并删除新增的 `app/android/app/src/main/java/com/gemform/qing/util/ai/AiLrcGenerator.kt`。
2. 改动已提交：`git revert <commit>`，或 `git checkout <变更前commit> -- <上述路径>`。
3. 还原后在 `app/android` 重新 `gradle app:assembleDebug` 确认构建恢复。
4. 本任务无存储键新增（不写 DataStore/Room/SharedPreferences），无残留状态需清理。

## 外部参考

- 无外部 wiki/MCP 参考。prompt 组织、元标签承载方式与语言环境结论为 planner 基于代码事实（`AiChatClient` 三协议请求构造、`LrcSearchResult`/`LrcSearchResultAdapter` 展示链路、`LanguageManager` 中英双语机制）与 LRC 格式标准元标签给出的选型建议，已作为 A-2/A-3 假设记录，待用户确认。
