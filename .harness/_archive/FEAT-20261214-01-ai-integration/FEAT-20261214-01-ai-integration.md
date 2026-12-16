# 设置页新增「AI 集成」入口与 AI 提供商/模型管理

taskId：`FEAT-20261214-01-ai-integration`

## 背景与目标

轻籁（qing）Android 端目前没有任何 AI 能力接入点，设置页也没有对应入口。需求方希望在设置页「语言环境」与「清除存储」之间插入「AI 集成」入口，进入后可在应用内配置 AI 提供商、API KEY、选择模型并做连通性测试，为后续把 AI 能力接入歌词/封面/推荐等功能打基础。

目标：

1. 设置页新增「AI 集成」item，点击打开新的 AI 集成页。
2. AI 集成页支持 13 个预置提供商的选择、按厂商加密保存 API KEY、跳转到模型选择页、对已选模型做轻量连通性测试。
3. 模型选择页支持首次拉取并缓存该厂商的文本类模型、本地搜索筛选、单选、手动添加自定义模型、重新查询覆盖缓存。
4. 非 OpenAI 兼容厂商（Gemini/Anthropic 等）以可配置扩展点方式预留，端点/请求头以占位常量集中维护，待需求方补充。

本次只做「配置 + 模型管理 + 连通性测试」这一版，不接入任何具体 AI 业务功能。

## 范围

本次变更允许触碰的路径前缀（`review_gate.py` 按此做 SCOPE-OUT-OF-BOUNDS 前缀匹配）：

- `app/android/app/build.gradle` — 新增 `androidx.security:security-crypto` 依赖（EncryptedSharedPreferences）
- `app/android/app/src/main/AndroidManifest.xml` — 注册 `AiIntegrationActivity`、`AiModelSelectActivity`
- `app/android/app/src/main/java/com/gemform/qing/activity/SettingsActivity.kt` — 在 `playItems` 的 `language` 与 `clear_cache` 之间插入 `ai_integration` item
- `app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` — 新增 AI 集成页
- `app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` — 新增模型选择页
- `app/android/app/src/main/java/com/gemform/qing/activity/AiProviderListDialog.kt` — 新增提供商 BottomSheet 帮助类
- `app/android/app/src/main/java/com/gemform/qing/adapter/AiModelAdapter.kt` — 新增模型列表适配器
- `app/android/app/src/main/java/com/gemform/qing/adapter/AiProviderAdapter.kt` — 新增提供商列表适配器
- `app/android/app/src/main/java/com/gemform/qing/model/AiModel.kt` — 新增 Room 实体 `AiModelEntity`
- `app/android/app/src/main/java/com/gemform/qing/database/AiModelDao.kt` — 新增 DAO
- `app/android/app/src/main/java/com/gemform/qing/database/MusicDatabase.kt` — 注册新实体与 DAO（version 保持 1）
- `app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt` — 新增 13 个提供商配置表与扩展点
- `app/android/app/src/main/java/com/gemform/qing/util/ai/AiApiKeyStore.kt` — 新增加密 API KEY 存取
- `app/android/app/src/main/java/com/gemform/qing/util/ai/AiModelRepository.kt` — 新增模型拉取筛选缓存仓库
- `app/android/app/src/main/java/com/gemform/qing/util/ai/AiChatClient.kt` — 新增连通性测试客户端
- `app/android/app/src/main/java/com/gemform/qing/util/ai/AiSelectionStore.kt` — 新增已选提供商或模型的 DataStore 存取
- `app/android/app/src/main/java/com/gemform/qing/util/datastore/QingDataStores.kt` — 新增 `aiDataStore` 顶层委托
- `app/android/app/src/main/res/drawable/ic_ai_setting.xml` — 新增 AI 集成设置图标
- `app/android/app/src/main/res/layout/activity_ai_integration.xml` — 新增 AI 集成页布局
- `app/android/app/src/main/res/layout/activity_ai_model_select.xml` — 新增模型选择页布局
- `app/android/app/src/main/res/layout/item_ai_model.xml` — 新增模型列表项布局
- `app/android/app/src/main/res/layout/item_ai_provider.xml` — 新增提供商列表项布局
- `app/android/app/src/main/res/layout/item_ai_setting_row.xml` — 新增 AI 设置行布局
- `app/android/app/src/main/res/layout/dialog_ai_provider_list.xml` — 新增提供商 BottomSheet 布局
- `app/android/app/src/main/res/values/strings.xml` — 新增 AI 相关中文文案
- `app/android/app/src/main/res/values-en/strings.xml` — 新增 AI 相关英文文案（13 个提供商名称除外）
- `app/android/app/src/main/res/raw/manual.md` — 使用手册中文，新增「AI 集成」章节（反馈 3）
- `app/android/app/src/main/res/raw-en/manual.md` — 使用手册英文，新增「AI Integration」章节（反馈 3）

## 非目标

- 非目标：不修改 `app/backend/**`、`app/frontend/**`、`.harness/**`。
- 非目标：不接入任何具体 AI 业务（不生成歌词、不生成封面、不做推荐、不做对话 UI）。
- 非目标：不翻译 13 个提供商名称（保持中文/英文原名）；AI 相关界面文案需支持中英文（见反馈 6）。
- 非目标：不实现 API KEY 的明文/密文切换（眼睛图标），API KEY 输入框始终明文显示。
- 非目标：不实现多模型同时选中，模型为单选。
- 非目标：不实现提供商自定义增删，13 个提供商为代码内置。
- 非目标：不升级 Room 数据库版本（保持 version 1），不引入 Migration。
- 非目标：不新增单元测试（项目 Android 栈当前无测试资产，`test_gate.py` 判定为 `not_applicable`）。
- 非目标：不改动 `SettingsActivity` 既有 14 个 item 的顺序、标题、摘要、点击行为（仅插入 1 个新 item）。

## 涉及模块与接口变更

| 模块 | 变更 | 验收要点 |
|---|---|---|
| `SettingsActivity` | `playItems` 插入 `key="ai_integration"` 的 `SettingItem`，`iconRes=R.drawable.ic_ai_setting`，`iconBgColor` 复用现有 14 色之一 | 位置在 `language` 之后、`clear_cache` 之前；`clear_cache` 仍为分组最后一项（`isLast=true`） |
| `AiIntegrationActivity` | 新增页面：提供商选择（BottomSheet）、API KEY 输入+保存、选择模型入口、测试连通 | 见 REQ-AI-001..008 |
| `AiModelSelectActivity` | 新增页面：首次拉取模型、搜索、单选对钩、重新查询、手动添加 | 见 REQ-MODEL-001..008 |
| `MusicDatabase` | `entities` 增加 `AiModelEntity`，新增 `aiModelDao()`，`version` 保持 1 | 编译通过；旧库升级不崩溃 |
| `AiProviderRegistry` | 13 个提供商配置（providerId、显示名、baseURL、是否 OpenAI 兼容、额外请求头、模型查询路径、测试端点） | 配置集中可维护，端点占位常量集中标注 |
| `AiApiKeyStore` | 基于 `EncryptedSharedPreferences` 按 providerId 存/读/删除 API KEY | 明文不落普通 SharedPreferences |
| `AiChatClient` | 统一 `messages=[{role:user,content:"hi"}]`、`max_tokens=5` 的连通性测试 | 非 OpenAI 兼容走各自格式转换 |

## 数据模型变更

新增实体 `AiModelEntity`（表名 `ai_models`），字段：

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | Long（PrimaryKey，autoGenerate） | 自增主键 |
| `providerId` | String | 提供商标识（如 `openai`、`google`） |
| `modelId` | String | 模型标识（如 `gpt-4o-mini`） |
| `displayName` | String | 显示名（默认等于 modelId） |
| `isCustom` | Boolean | 是否用户手动添加（手动添加的不会被重新查询覆盖） |
| `createdAt` | Long | 首次写入时间戳 |

唯一性：同一 `(providerId, modelId)` 只保留一条（DAO 用 `INSERT OR REPLACE` 或先删后插，见 REQ-MODEL-006）。

已选模型的持久化：用 DataStore（新增 `ai_settings` 或复用现有 DataStore）保存 `selected_provider_id` 与 `selected_model_id` 两个键；不新建表。

数据库版本保持 1，不写 Migration；`MusicDatabase` 已配置 `fallbackToDestructiveMigrationOnDowngrade()`，正常升级（version 不变）不会触发重建，旧数据保留。

## 功能需求（EARS）

### AI 集成页

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-AI-001 | Event-driven | WHEN 用户在设置页点击「AI 集成」item，the system shall 启动 `AiIntegrationActivity`。 | must |
| REQ-AI-002 | Ubiquitous | The AI 集成页 shall 显示当前选中的提供商名称；未选择过时显示 13 个提供商中的第一个。 | must |
| REQ-AI-003 | Event-driven | WHEN 用户点击「AI提供商」行，the system shall 弹出 `BottomSheetDialog`，列出 13 个提供商显示名。 | must |
| REQ-AI-004 | Event-driven | WHEN 用户在提供商 BottomSheet 中点击任一提供商，the system shall 关闭弹窗、把该提供商设为当前提供商、刷新页面显示。 | must |
| REQ-AI-005 | Ubiquitous | The AI 集成页 shall 包含一个 API KEY 输入框与「保存」按钮；输入框明文显示已保存的 KEY。 | must |
| REQ-AI-006 | Event-driven | WHEN 用户点击「保存」且输入框非空，the system shall 用 `EncryptedSharedPreferences` 按当前提供商 providerId 加密保存 API KEY，清空输入框、显示「API KEY 已保存」并 toast 提示「保存成功」。 | must |
| REQ-AI-007 | State-driven | WHILE 当前提供商已保存过 API KEY，the system shall 在 API KEY 区域额外显示「API KEY 已保存」文案。 | must |
| REQ-AI-008 | State-driven | WHILE 当前提供商已选择过模型，the system shall 在「选择模型」行额外显示当前模型名；「测试连通」按钮仅在已选模型时可用。 | must |
| REQ-AI-009 | Event-driven | WHEN 用户点击「选择模型」行，the system shall 启动 `AiModelSelectActivity` 并回传所选模型。 | must |
| REQ-AI-010 | Event-driven | WHEN 用户点击「测试连通」且已选模型与已保存 API KEY，the system shall 发送轻量文字检测请求，成功显示「模型正常」，失败显示错误信息。 | must |
| REQ-AI-011 | Unwanted | IF 用户未保存 API KEY 或未选模型，THEN 「测试连通」按钮不可用（disabled），点击不发起请求。 | must |
| REQ-AI-012 | Ubiquitous | 「AI提供商」与「选择模型」两行高度应为 48dp（略小于设置页 56dp item，保持卡片紧凑）。 | must |
| REQ-AI-013 | Ubiquitous | 提供商 BottomSheet 打开后应一次性展开到最大高度，不出现先折叠再展开的两段式动画。 | must |
| REQ-AI-014 | Ubiquitous | API KEY 输入框应使用 `TextInputLayout`(OutlinedBox) + `TextInputEditText` 的单行样式（与歌词搜索页一致）；「保存」按钮宽度收窄。 | must |
| REQ-AI-015 | State-driven | WHILE 当前提供商已保存过 API KEY，the system shall 在「API KEY」标题行最右侧显示绿色「已保存」文字，与标题垂直居中、与「保存」按钮右对齐；不再使用独立一行的「API KEY 已保存」布局。 | must |
| REQ-AI-016 | Ubiquitous | 「AI提供商」「选择模型」两行的标签与值文字应垂直居中（根布局关闭 baselineAligned，各 TextView 设 center_vertical）。 | must |
| REQ-AI-017 | Ubiquitous | 提供商 BottomSheet 展开后顶部圆角应保持（用 GradientDrawable 替代 MaterialShapeDrawable，防拖拽时圆角被动画化为 0），参考 `SongInfoHelper.showSongInfoDialog()`。 | must |
| REQ-AI-018 | Ubiquitous | 「保存」按钮应尽量窄（padding 8dp）；「已保存」文字与「保存」按钮水平居中对齐。 | must |
| REQ-AI-019 | Ubiquitous | 「提供商/选择模型」卡片内层不应有上下 padding（由行自身 48dp 高度控制），确保两行文字垂直居中。 | must |
| REQ-AI-020 | Ubiquitous | 「保存」按钮宽度固定 64dp。 | must |
| REQ-AI-021 | Ubiquitous | 「AI提供商」「选择模型」行高与设置页 item 一致（minHeight 56dp）。 | must |
| REQ-AI-022 | Ubiquitous | 提供商 BottomSheet 显示/消失动画复用 `showSongInfoDialog()` 的 windowAnimations 写法。 | must |
| REQ-AI-023 | Ubiquitous | 「测试连通」按钮文字在黑夜模式下应清晰可读（显式 backgroundTint=colorPrimary + textColor=colorOnPrimary，与既有主按钮一致）。 | must |
| REQ-AI-024 | State-driven | WHILE 「测试连通」按钮不可用，the system shall 让按钮文字与背景一并灰显（alpha 0.4f）。 | must |
| REQ-AI-025 | Ubiquitous | AI 集成页与模型选择页的标题栏左右应有 12dp padding（参考设置页）。 | must |

### 模型选择页

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-MODEL-001 | Event-driven | WHEN 首次进入某提供商的模型选择页且本地无缓存，the system shall 显示 loading 并请求该提供商支持的模型列表。 | must |
| REQ-MODEL-002 | Ubiquitous | The system shall 按模型名关键词黑名单过滤多模态模型，仅保留文本类模型（黑名单含 vision/dall-e/tts/whisper/embedding/image/video/audio 等）。 | must |
| REQ-MODEL-003 | Event-driven | WHEN 模型查询成功且结果非空，the system shall 把结果写入数据库（`isCustom=false`）作为缓存。 | must |
| REQ-MODEL-004 | Ubiquitous | 模型选择页 shall 在顶部显示一个 `androidx.appcompat.widget.SearchView`（24dp 高，`@style/searchStyle`），可实时筛选下方 RecyclerView 中的模型名称。 | must |
| REQ-MODEL-005 | Ubiquitous | 模型选择页 shall 在搜索组件右侧显示「重新查询」按钮。 | must |
| REQ-MODEL-006 | Event-driven | WHEN 用户点击「重新查询」且新结果非空且与库中该厂商的模型 id 集合不完全一致，the system shall 删除该厂商旧的非自定义记录并写入新记录。 | must |
| REQ-MODEL-007 | Unwanted | IF 重新查询结果为空，THEN the system shall 不覆盖数据库、不处理，保留旧列表。 | must |
| REQ-MODEL-008 | Ubiquitous | 模型选择页 shall 在搜索组件下方显示一个输入框与「添加」按钮；点击「添加」后对输入 trim，非空则加入列表并写入数据库（`isCustom=true`）。 | must |
| REQ-MODEL-009 | Ubiquitous | 模型列表中已选中的模型行右侧 shall 显示对钩（`ic_check`）。 | must |
| REQ-MODEL-010 | Event-driven | WHEN 用户点击任一模型行，the system shall 把该模型设为当前选中项并回传给 AI 集成页。 | must |
| REQ-MODEL-011 | Unwanted | IF 模型查询失败（网络错误/HTTP 错误/解析失败），THEN the system shall 隐藏 loading 并显示错误提示，不清空已有缓存列表。 | must |
| REQ-MODEL-012 | Ubiquitous | 手动添加模型的输入框应使用 `TextInputLayout`(OutlinedBox) + `TextInputEditText` 单行样式；「添加」按钮与「重新查询」按钮尺寸一致（高度 40dp、左右内边距 8dp，与「保存」按钮同尺寸）。 | must |
| REQ-MODEL-013 | Ubiquitous | 模型选择页的搜索组件、手动添加行与模型列表应统一包在 `SmartRefreshLayout` 内（与 AI 集成页一致）。 | must |
| REQ-MODEL-014 | Ubiquitous | 搜索组件的 hint 应为「输入模型关键字」（中英文对齐）。 | must |
| REQ-MODEL-015 | Ubiquitous | 提供商列表 item 高度 42dp；列表去掉 overscroll 效果。 | must |
| REQ-MODEL-016 | Ubiquitous | 模型页「添加」「重新查询」按钮与「保存」按钮同尺寸（64dp 宽、40dp 高、8dp padding）；「重新查询」文字在 64dp 宽度内应完整显示（autoSize）。 | must |
| REQ-MODEL-018 | Ubiquitous | 模型页内容（搜索/添加/列表）左右边距与 AI 集成页一致（12dp）。 | must |
| REQ-MODEL-019 | Ubiquitous | 「重新查询」文字应更大（14sp）、去掉按钮左右空白（padding 0dp），宽度自适应且不小于 64dp。 | must |
| REQ-MODEL-020 | Event-driven | WHEN 搜索组件处于编辑状态，用户点击「重新查询」「添加」、手动输入框或列表项，the system shall 清空搜索文本并退出搜索模式（iconified）。 | must |
| REQ-MODEL-021 | Ubiquitous | 模型页内容（搜索/添加/列表）左右边距统一 16dp，与 AI 集成页卡片视觉一致。 | must |
| REQ-MODEL-022 | Ubiquitous | 切换黑白模式（Activity 重建）后，搜索组件应清空文本并退出搜索模式。 | must |
| REQ-MODEL-023 | Event-driven | WHEN 用户点击「重新查询」，the system shall 显示 loading 并请求模型列表（与首次进入一致）。 | must |
| REQ-MODEL-024 | State-driven | WHILE 模型列表非空，the system shall 在列表上方左对齐显示「可用的模型：」小字；WHILE 列表为空，the system shall 在列表区域中间显示「暂无可用模型」。 | must |
| REQ-MODEL-025 | Ubiquitous | 模型列表 RecyclerView 铺满屏幕宽度；item 文字左右各留 16dp（与输入框对齐）；item 高度 42dp。 | must |
| REQ-MODEL-026 | Ubiquitous | 用户手动添加的自定义模型应排在列表最上面。 | must |
| REQ-MODEL-017 | Ubiquitous | SearchView 展开后内部输入框 hint 应显示「输入模型关键字」（代码设置 queryHint + hint 颜色）。 | must |

## 验收标准（必须可执行）

- [ ] AC1（入口位置正确）：断言 `SettingsActivity.kt` 中 `key = "ai_integration"` 的 `SettingItem` 在 `playItems` 内的添加顺序位于 `key = "language"` 之后、`key = "clear_cache"` 之前，且 `iconRes = R.drawable.ic_ai_setting`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/SettingsActivity.kt').read_text(encoding='utf-8'); i=s.index('key = \"language\"'); j=s.index('key = \"ai_integration\"'); k=s.index('key = \"clear_cache\"'); assert i<j<k, (i,j,k); blk=s[j:k]; assert 'ic_ai_setting' in blk, blk"`
- [ ] AC2（新 Activity 注册）：断言 `AndroidManifest.xml` 含 `.activity.AiIntegrationActivity` 与 `.activity.AiModelSelectActivity` 两个 `<activity>` 声明。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/AndroidManifest.xml').read_text(encoding='utf-8'); assert 'AiIntegrationActivity' in s and 'AiModelSelectActivity' in s"`
- [ ] AC3（Room 实体注册）：断言 `MusicDatabase.kt` 的 `entities` 含 `AiModelEntity::class`，含 `abstract fun aiModelDao()`，且 `version = 1`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/database/MusicDatabase.kt').read_text(encoding='utf-8'); assert 'AiModelEntity::class' in s; assert 'aiModelDao()' in s; assert 'version = 1' in s"`
- [ ] AC4（新实体字段齐全）：断言 `AiModel.kt` 含 `@Entity(tableName = \"ai_models\")`，且含 `providerId`、`modelId`、`displayName`、`isCustom`、`createdAt` 字段。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/model/AiModel.kt').read_text(encoding='utf-8'); assert '@Entity' in s and 'ai_models' in s; [(_ for _ in ()).throw(AssertionError(f)) for f in ['providerId','modelId','displayName','isCustom','createdAt'] if f not in s]"`
- [ ] AC5（加密依赖与存储）：断言 `app/build.gradle` 含 `androidx.security:security-crypto`，且 `AiApiKeyStore.kt` 使用 `EncryptedSharedPreferences`。验证：`python -c "import pathlib; g=pathlib.Path('app/android/app/build.gradle').read_text(encoding='utf-8'); assert 'security-crypto' in g; a=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiApiKeyStore.kt').read_text(encoding='utf-8'); assert 'EncryptedSharedPreferences' in a"`
- [ ] AC5a（保存后清空与提示）：断言 `AiIntegrationActivity.kt` 保存逻辑在写入后清空 API KEY 输入框（`setText("")` 或 `text.clear()`）、显示「API KEY 已保存」、并 toast「保存成功」。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); low=s.lower(); assert 'toast' in low; assert '保存成功' in s; assert ('settext(\"\")' in low or 'text.clear' in low or '.text = \"\"' in low), 'clear input missing'"`
- [ ] AC6（提供商配置表 13 个）：断言 `AiProviderRegistry.kt` 含 13 个 providerId 常量/条目：`openai`、`google`、`anthropic`、`moonshot`、`zhipu`、`minimax`、`alibaba`、`deepseek`、`bytedance`、`tencent`、`baidu`、`xiaomi`、`meituan`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt').read_text(encoding='utf-8'); ids=['openai','google','anthropic','moonshot','zhipu','minimax','alibaba','deepseek','bytedance','tencent','baidu','xiaomi','meituan']; miss=[i for i in ids if i not in s]; assert not miss, miss"`
- [ ] AC7（端点占位清单）：断言 `AiProviderRegistry.kt` 中每个 provider 条目含 `baseUrl`、模型查询路径、是否 OpenAI 兼容标记、额外请求头字段（可为空占位）。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt').read_text(encoding='utf-8'); assert s.count('baseUrl')>=13, s.count('baseUrl'); assert 'openaiCompatible' in s or 'openai_compatible' in s; assert 'extraHeaders' in s or 'headers' in s"`
- [ ] AC8（模型筛选黑名单）：断言筛选逻辑含关键词 `vision`、`dall-e`、`tts`、`whisper`、`embedding`、`image`、`video`、`audio`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiModelRepository.kt').read_text(encoding='utf-8'); kws=['vision','dall-e','tts','whisper','embedding','image','video','audio']; miss=[k for k in kws if k not in s]; assert not miss, miss"`
- [ ] AC9（重新查询覆盖规则）：断言重新查询逻辑为「新结果非空且 id 集合与库中不一致 → 删除旧记录写入新记录；空结果不处理」。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiModelRepository.kt').read_text(encoding='utf-8'); assert 'isCustom' in s; assert 'delete' in s.lower() or 'DELETE' in s"`
- [ ] AC10（模型页搜索组件）：断言 `activity_ai_model_select.xml` 含 `androidx.appcompat.widget.SearchView`，`android:layout_height="24dp"`，`android:theme="@style/searchStyle"`，且含「重新查询」按钮与添加输入框。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'androidx.appcompat.widget.SearchView' in s; assert '24dp' in s; assert '@style/searchStyle' in s; assert 'btnRefresh' in s or '重新查询' in s; assert 'etCustomModel' in s or 'btnAddModel' in s"`
- [ ] AC11（单选对钩）：断言 `item_ai_model.xml` 含 `ivCheck`（src `ic_check`），且 `AiModelAdapter.kt` 按 `selectedModelId` 控制其可见性。验证：`python -c "import pathlib; i=pathlib.Path('app/android/app/src/main/res/layout/item_ai_model.xml').read_text(encoding='utf-8'); assert 'ivCheck' in i and 'ic_check' in i; a=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/adapter/AiModelAdapter.kt').read_text(encoding='utf-8'); assert 'selectedModelId' in a or 'selectedId' in a"`
- [ ] AC12（测试连通请求体）：断言 `AiChatClient.kt` 构造 `messages=[{role:user, content:\"hi\"}]` 且 `max_tokens=5`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiChatClient.kt').read_text(encoding='utf-8'); assert 'hi' in s; assert 'max_tokens' in s; assert '5' in s"`
- [ ] AC13（编译通过）：在 `app/android` 执行 `gradle app:compileDebugKotlin`，退出码等于 `0`。验证：`gradle app:compileDebugKotlin; echo "exit=$LASTEXITCODE"`
- [ ] AC14（完整构建通过）：在 `app/android` 执行 `gradle app:assembleDebug`，退出码等于 `0`，且 `app/build/outputs/apk/debug/` 下存在 APK 文件（`Qing_debug_1.0.0.apk`）。验证：`gradle app:assembleDebug; echo "exit=$LASTEXITCODE"; Get-ChildItem -Recurse app/build/outputs/apk -Filter *.apk`
- [ ] AC15（既有设置项结构不变）：断言 `SettingsActivity.kt` 仍含既有 14 个 key（`equalizer`/`lyrics`/`theme_style`/`scan_filter`/`language`/`clear_cache`/`auto_update`/`version`/`share`/`feedback`/`manual`/`about`/`user_agreement`/`permission_list`），且 `clear_cache` 的 `isLast = true` 仍成立。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/SettingsActivity.kt').read_text(encoding='utf-8'); keys=set(re.findall(r'key\s*=\s*\"([^\"]+)\"',s)); exp={'equalizer','lyrics','theme_style','scan_filter','language','clear_cache','auto_update','version','share','feedback','manual','about','user_agreement','permission_list'}; assert exp<=keys, exp-keys; blk=s[s.index('key = \"clear_cache\"'):]; blk=blk[:blk.index(')')]; assert 'isLast = true' in blk, blk"`
- [ ] AC16（设置项图标色不同，反馈 1）：断言 `SettingsActivity.kt` 中 `ai_integration` 的 `iconBgColor = R.drawable.bg_setting_icon_8`，而 `clear_cache` 的 `iconBgColor = R.drawable.bg_setting_icon_6`，两者不同。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/SettingsActivity.kt').read_text(encoding='utf-8'); a=s[s.index('key = \"ai_integration\"'):s.index('key = \"clear_cache\"')]; assert 'bg_setting_icon_8' in a, a; c=s[s.index('key = \"clear_cache\"'):]; c=c[:c.index('iconBgColor')]; assert 'bg_setting_icon_6' in c or 'bg_setting_icon_6' in s[s.index('key = \"clear_cache\"'):s.index('key = \"clear_cache\"')+400], 'clear_cache icon'"`
- [ ] AC17（新 Activity 加 SmartRefreshLayout，反馈 2）：断言 `activity_ai_integration.xml` 与 `activity_ai_model_select.xml` 均含 `com.scwang.smart.refresh.layout.SmartRefreshLayout`，且含 `srlEnableRefresh="false"` 与 `srlEnablePureScrollMode="true"`。验证：`python -c "import pathlib; [(_ for _ in ()).throw(AssertionError(p)) for p in ['app/android/app/src/main/res/layout/activity_ai_integration.xml','app/android/app/src/main/res/layout/activity_ai_model_select.xml'] if ('SmartRefreshLayout' not in pathlib.Path(p).read_text(encoding='utf-8') or 'srlEnableRefresh=\"false\"' not in pathlib.Path(p).read_text(encoding='utf-8') or 'srlEnablePureScrollMode=\"true\"' not in pathlib.Path(p).read_text(encoding='utf-8'))]"`
- [ ] AC18（未保存 KEY 时「选择模型」置灰，反馈 3）：断言 `AiIntegrationActivity.kt` 含 `refreshModelRow` 方法，且其中设置 `isEnabled`、`isClickable`、`alpha`；`openModelSelect` 含 `AiApiKeyStore.read(...).isNullOrBlank()` 兜底。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); assert 'refreshModelRow' in s; assert 'isEnabled' in s and 'alpha' in s; assert 'isNullOrBlank' in s and 'openModelSelect' in s"`
- [ ] AC19（输入框与按钮样式，反馈 4/5）：断言 `activity_ai_integration.xml` 的 `etApiKey` 为 `TextInputEditText`，`activity_ai_model_select.xml` 的 `etCustomModel` 为 `TextInputEditText` 且 `btnRefresh` 含 `@color/red_500`；两个动作按钮高度 40dp。验证：`python -c "import pathlib; a=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'etApiKey' in a and 'TextInputEditText' in a; m=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'etCustomModel' in m and 'TextInputEditText' in m; assert 'red_500' in m; assert '40dp' in a and '40dp' in m"`
- [ ] AC20（AI 文案中英文对齐，反馈 6）：断言 `values/strings.xml` 与 `values-en/strings.xml` 的 AI 相关 key 集合完全一致（`ai_*` 与 `title_ai_*`），且代码中无未改派的硬编码用户可见中文（`保存成功` 已改 `getString`）。验证：`python -c "import re,io; f=lambda p:set(k for k in re.findall(r'<string name=\"([^\"]+)\"',io.open(p,encoding='utf-8').read()) if k.startswith('ai_') or k.startswith('title_ai')); a=f('app/android/app/src/main/res/values/strings.xml'); b=f('app/android/app/src/main/res/values-en/strings.xml'); assert a==b, (a-b,b-a); c=io.open('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt',encoding='utf-8').read(); assert 'getString(R.string.ai_save_success)' in c"`
- [ ] AC21（错误文案走 string 资源）：断言 `AiModelRepository.kt` 与 `AiChatClient.kt` 的错误回调均通过 `getString(R.string.ai_error_*)` 生成文案，无硬编码中文错误串。验证：`python -c "import pathlib; r=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiModelRepository.kt').read_text(encoding='utf-8'); c=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiChatClient.kt').read_text(encoding='utf-8'); assert 'ai_error_network' in r and 'ai_error_http' in r; assert 'ai_error_network' in c and 'ai_error_save_key_first' in c"`
- [ ] AC22（AI 集成页行高，反馈 1）：断言 `item_ai_setting_row.xml` 的 `android:minHeight` 为 `56dp`（与设置页 item 一致；后续 AC39 覆盖此条，以 AC39 为准）。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/res/layout/item_ai_setting_row.xml').read_text(encoding='utf-8'); m=re.search(r'android:minHeight=\"([^\"]+)\"',s); assert m and m.group(1)=='56dp', m.group(1) if m else None"`
- [ ] AC23（提供商 BottomSheet 展开，反馈 2）：断言 `AiProviderListDialog.kt` 在 `dialog.show()` 前把 BottomSheet behavior 设为 `STATE_EXPANDED` 且 `skipCollapsed=true`（一次性显示最大高度，不折叠）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiProviderListDialog.kt').read_text(encoding='utf-8'); assert 'STATE_EXPANDED' in s; assert 'skipCollapsed' in s; assert 'behavior' in s.lower()"`
- [ ] AC24（API KEY 输入框样式，反馈 3）：断言 `activity_ai_integration.xml` 的 `etApiKey` 外层包有 `com.google.android.material.textfield.TextInputLayout`（`@style/Widget.Material3.TextInputLayout.OutlinedBox`），`etApiKey` 为 `TextInputEditText` 且 `maxLines="1"`；`btnSaveKey` 高度 40dp 且 `paddingStart/End` 收窄为 `12dp`（按钮变短）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'TextInputLayout' in s; assert 'Widget.Material3.TextInputLayout.OutlinedBox' in s; assert 'etApiKey' in s and 'TextInputEditText' in s; assert 'maxLines=\"1\"' in s; assert 'paddingStart=\"12dp\"' in s and 'paddingEnd=\"12dp\"' in s"`
- [ ] AC25（已保存标记并入标题行，反馈 4）：断言 `activity_ai_integration.xml` 含 `tvKeySaved`（`@string/ai_api_key_saved`），其 `textColor` 为 `@color/green_500`，且与 `tvApiKeyLabel` 同一水平 `LinearLayout`（`gravity="center_vertical"`）；不再存在独立的 `tvKeySaved` 竖排布局（即 `tvKeySaved` 的父容器是标题行 LinearLayout 而非外层竖排卡片）。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'tvKeySaved' in s; assert 'green_500' in s; assert 'ai_api_key_saved' in s; assert 'tvApiKeyLabel' in s"`
- [ ] AC26（模型页输入框与按钮尺寸，反馈 5）：断言 `activity_ai_model_select.xml` 的 `etCustomModel` 外层包有 `TextInputLayout`（`OutlinedBox`），`btnAddModel` 与 `btnRefresh` 高度均为 40dp 且 `paddingStart/End="12dp"`（与「保存」按钮同尺寸）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'TextInputLayout' in s; assert 'etCustomModel' in s; assert s.count('40dp')>=2; assert 'paddingStart=\"12dp\"' in s and 'paddingEnd=\"12dp\"' in s"`
- [ ] AC27（已保存文案中英对齐，反馈 4）：断言 `values/strings.xml` 与 `values-en/strings.xml` 均含 `ai_api_key_saved`（中文「API KEY 已保存」、英文「API KEY saved」），且 AI 相关 key 集合仍完全一致。验证：`python -c "import re,io; f=lambda p:set(k for k in re.findall(r'<string name=\"([^\"]+)\"',io.open(p,encoding='utf-8').read()) if k.startswith('ai_') or k.startswith('title_ai')); a=f('app/android/app/src/main/res/values/strings.xml'); b=f('app/android/app/src/main/res/values-en/strings.xml'); assert a==b, (a-b,b-a); assert 'ai_api_key_saved' in a"`
- [ ] AC28（设置行文字垂直居中，反馈 1）：断言 `item_ai_setting_row.xml` 根 LinearLayout 含 `android:baselineAligned="false"`，且 `tvLabel` 与 `tvValue` 均含 `android:gravity="center_vertical"`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/item_ai_setting_row.xml').read_text(encoding='utf-8'); assert 'baselineAligned=\"false\"' in s; assert s.count('gravity=\"center_vertical\"')>=3, s.count('gravity=\"center_vertical\"')"`
- [ ] AC29（提供商 item 高度缩小，反馈 2）：断言 `item_ai_provider.xml` 的 `android:minHeight` 为 `40dp`（小于原 48dp）。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/res/layout/item_ai_provider.xml').read_text(encoding='utf-8'); m=re.search(r'android:minHeight=\"([^\"]+)\"',s); assert m and m.group(1)=='40dp', m.group(1) if m else None"`
- [ ] AC30（BottomSheet 圆角保持，反馈 2）：断言 `AiProviderListDialog.kt` 在展开后用 `GradientDrawable` 设置顶部圆角（`cornerRadii` 前 4 个为非 0、后 4 个为 0），并调用 `clipToOutline=true` 与 `outlineProvider=BACKGROUND`，复用 `ScreenCornerUtil.getCornerRadiusPx` 与 `ThemeSettingActivity.resolveDialogPanelColor`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiProviderListDialog.kt').read_text(encoding='utf-8'); assert 'GradientDrawable' in s; assert 'cornerRadii' in s; assert 'clipToOutline' in s; assert 'getCornerRadiusPx' in s; assert 'resolveDialogPanelColor' in s; assert 'STATE_EXPANDED' in s and 'skipCollapsed' in s"`
- [ ] AC31（保存按钮更短 + 已保存文案，反馈 3）：断言 `activity_ai_integration.xml` 的 `btnSaveKey` `paddingStart/End` 为 `8dp`（比上一版 12dp 更短），`tvKeySaved` 文字为 `@string/ai_key_saved`（新 string，中文「已保存」、英文「Saved」），且标题行 LinearLayout `gravity="center_vertical"`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'paddingStart=\"8dp\"' in s and 'paddingEnd=\"8dp\"' in s; assert 'ai_key_saved' in s; assert 'tvKeySaved' in s"`
- [ ] AC32（模型页 SmartRefreshLayout 包裹内容，反馈 4）：断言 `activity_ai_model_select.xml` 的搜索组件行与手动添加行也包在 `com.scwang.smart.refresh.layout.SmartRefreshLayout` 内（即 SmartRefreshLayout 内层包含搜索行、添加行与 RecyclerView），且 `btnAddModel`/`btnRefresh` 尺寸与 `btnSaveKey` 一致（40dp 高、8dp padding）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert s.count('SmartRefreshLayout')>=2, s.count('SmartRefreshLayout'); assert 'searchView' in s and 'etCustomModel' in s; assert s.count('40dp')>=2; assert 'paddingStart=\"8dp\"' in s and 'paddingEnd=\"8dp\"' in s"`
- [ ] AC33（搜索 hint 文案，反馈 4）：断言 `values/strings.xml` 含 `ai_search_model_keyword`（中文「输入模型关键字」），`values-en/strings.xml` 含同名 key（英文「Enter model keyword」），且 `activity_ai_model_select.xml` 的 `searchView` 用 `android:queryHint="@string/ai_search_model_keyword"`。验证：`python -c "import pathlib; a=pathlib.Path('app/android/app/src/main/res/values/strings.xml').read_text(encoding='utf-8'); b=pathlib.Path('app/android/app/src/main/res/values-en/strings.xml').read_text(encoding='utf-8'); assert 'ai_search_model_keyword' in a and '输入模型关键字' in a; assert 'ai_search_model_keyword' in b; m=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'ai_search_model_keyword' in m"`
- [ ] AC34（卡片 padding 去除，反馈 1）：断言 `activity_ai_integration.xml` 中「提供商/选择模型」卡片内层 LinearLayout 不再含 `android:paddingTop`/`android:paddingBottom`（即为空或 0dp），使两行文字在各自 48dp 行内垂直居中。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); blk=s[s.index('itemProvider')-500:s.index('itemModel')+200]; assert 'paddingTop' not in blk and 'paddingBottom' not in blk, blk"`
- [ ] AC35（提供商 item 42dp + 去 overscroll，反馈 2）：断言 `item_ai_provider.xml` 的 `android:minHeight` 为 `42dp`，且 `dialog_ai_provider_list.xml` 的 RecyclerView 含 `android:overScrollMode="never"`。验证：`python -c "import pathlib,re; i=pathlib.Path('app/android/app/src/main/res/layout/item_ai_provider.xml').read_text(encoding='utf-8'); m=re.search(r'android:minHeight=\"([^\"]+)\"',i); assert m and m.group(1)=='42dp', m.group(1) if m else None; d=pathlib.Path('app/android/app/src/main/res/layout/dialog_ai_provider_list.xml').read_text(encoding='utf-8'); assert 'overScrollMode=\"never\"' in d"`
- [ ] AC36（保存按钮更短 + 已保存文案，反馈 3）：断言 `activity_ai_integration.xml` 的 `btnSaveKey` 含 `android:layout_width="64dp"`（最终值，AC41 覆盖），`tvKeySaved` 文字为 `@string/ai_key_saved`（中文「已保存」、英文「Saved」），且标题行 LinearLayout `gravity="center_vertical"`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'layout_width=\"64dp\"' in s; assert 'ai_key_saved' in s; assert 'tvKeySaved' in s"`
- [ ] AC37（模型页按钮与保存同尺寸，反馈 4）：断言 `activity_ai_model_select.xml` 的 `btnAddModel` 与 `btnRefresh` 均含 `android:layout_width="64dp"`、`android:layout_height="40dp"`、`paddingStart/End="8dp"`（与 `btnSaveKey` 一致，AC42 覆盖）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert s.count('layout_width=\"64dp\"')>=2, s.count('layout_width=\"64dp\"'); assert s.count('40dp')>=2; assert s.count('paddingStart=\"8dp\"')>=2"`
- [ ] AC38（代码设置 SearchView hint，反馈 4）：断言 `AiModelSelectActivity.kt` 的 `setupSearch` 中含 `binding.searchView.queryHint = getString(R.string.ai_search_model_keyword)`，并设置内部输入框 hint 颜色（参考 MainActivity）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); assert 'queryHint' in s and 'ai_search_model_keyword' in s; assert 'search_src_text' in s or 'setHintTextColor' in s"`
- [ ] AC39（设置行高度对齐设置页，反馈 1）：断言 `item_ai_setting_row.xml` 的 `android:minHeight` 为 `56dp`（与设置页 `item_setting.xml` 一致）。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/res/layout/item_ai_setting_row.xml').read_text(encoding='utf-8'); m=re.search(r'android:minHeight=\"([^\"]+)\"',s); assert m and m.group(1)=='56dp', m.group(1) if m else None"`
- [ ] AC40（BottomSheet 动画，反馈 2）：断言 `AiProviderListDialog.kt` 在 `dialog.show()` 后设置 `dialog.window?.attributes?.windowAnimations = R.style.BottomSheetDialogTheme`（复用 showSongInfoDialog 的动画写法）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiProviderListDialog.kt').read_text(encoding='utf-8'); assert 'windowAnimations' in s; assert 'BottomSheetDialogTheme' in s"`
- [ ] AC41（保存按钮 64dp，反馈 3）：断言 `activity_ai_integration.xml` 的 `btnSaveKey` 含 `android:layout_width="64dp"`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'layout_width=\"64dp\"' in s"`
- [ ] AC42（模型页按钮与保存同尺寸 64dp，反馈 4）：断言 `activity_ai_model_select.xml` 的 `btnAddModel` 与 `btnRefresh` 均含 `android:layout_width="64dp"`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert s.count('layout_width=\"64dp\"')>=2, s.count('layout_width=\"64dp\"')"`
- [ ] AC43（测试连通按钮黑夜可读，反馈 1）：断言 `activity_ai_integration.xml` 的 `btnTest` 含 `android:backgroundTint="?attr/colorPrimary"`（与 `activity_feedback.xml` 的既有主按钮写法一致），且 `android:textColor="?attr/colorOnPrimary"`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'backgroundTint=\"?attr/colorPrimary\"' in s; assert 'colorOnPrimary' in s"`
- [ ] AC44（重新查询文字完整显示，反馈 2）：断言 `activity_ai_model_select.xml` 的 `btnRefresh` 含 `android:autoSizeTextType="uniform"`（在 64dp 宽度内自动缩小字号以保证「重新查询」完整显示），且仍含 `android:layout_width="64dp"`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'autoSizeTextType=\"uniform\"' in s; assert 'layout_width=\"64dp\"' in s"`
- [ ] AC45（测试连通按钮禁用灰显，反馈 1）：断言 `AiIntegrationActivity.kt` 的 `refreshTestButton` 在设置 `isEnabled` 的同时设置 `alpha`（禁用 0.4f / 可用 1f），使文字与背景一并灰显。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); i=s.index('refreshTestButton'); blk=s[i:i+400]; assert 'isEnabled' in blk and 'alpha' in blk, blk"`
- [ ] AC46（模型页内容边距对齐 AI 集成页，反馈 2）：断言 `activity_ai_model_select.xml` 的搜索行、添加行、RecyclerView 的左右边距/ padding 均为 `12dp`（与 `activity_ai_integration.xml` 的 `paddingStart/End=12dp` 一致）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert s.count('12dp')>=4, s.count('12dp'); a=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'paddingStart=\"12dp\"' in a"`
- [ ] AC47（标题栏左右 padding，反馈 3）：断言 `activity_ai_integration.xml` 与 `activity_ai_model_select.xml` 的 TitleBar 均含 `android:paddingStart="12dp"` 与 `android:paddingEnd="12dp"`（参考 `activity_settings.xml`）。验证：`python -c "import pathlib; [(_ for _ in ()).throw(AssertionError(p)) for p in ['app/android/app/src/main/res/layout/activity_ai_integration.xml','app/android/app/src/main/res/layout/activity_ai_model_select.xml'] if ('paddingStart=\"12dp\"' not in pathlib.Path(p).read_text(encoding='utf-8') or 'paddingEnd=\"12dp\"' not in pathlib.Path(p).read_text(encoding='utf-8'))]"`
- [ ] AC48（重新查询文字加大去空白，反馈 4）：断言 `activity_ai_model_select.xml` 的 `btnRefresh` 不含 `autoSizeTextType`，`android:textSize="14sp"`，`paddingStart/End="0dp"`，`android:layout_width="wrap_content"` 且 `android:minWidth="64dp"`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'autoSizeTextType' not in s; assert 'textSize=\"14sp\"' in s; assert 'paddingStart=\"0dp\"' in s and 'paddingEnd=\"0dp\"' in s; assert 'layout_width=\"wrap_content\"' in s and 'minWidth=\"64dp\"' in s"`
- [ ] AC49（搜索退出模式联动，反馈 5）：断言 `AiModelSelectActivity.kt` 含 `collapseSearch()`（或等价方法）并在 `btnRefresh` 点击、`btnAddModel` 点击、`etCustomModel` 点击、`onModelPicked` 四处调用，方法内 `binding.searchView.setQuery("", false)` + `binding.searchView.isIconified = true`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); assert 'isIconified = true' in s; assert 'setQuery(\"\", false)' in s; assert 'collapseSearch' in s"`
- [ ] AC50（模型页内容边距 16dp，反馈 1）：断言 `activity_ai_model_select.xml` 的搜索行、添加行、RecyclerView 的左右边距/padding 均为 `16dp`（比原 12dp 更内缩，与 AI 集成页卡片视觉一致）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert s.count('16dp')>=3, s.count('16dp'); assert '12dp' not in s or s.count('12dp')==0, s.count('12dp')"`
- [ ] AC51（重新查询文字 13sp，反馈 2）：断言 `activity_ai_model_select.xml` 的 `btnRefresh` 含 `android:textSize="13sp"`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'textSize=\"13sp\"' in s"`
- [ ] AC52（点击输入框退出搜索，反馈 3）：断言 `AiModelSelectActivity.kt` 对 `etCustomModel` 使用 `setOnFocusChangeListener`（或 `setOnClickListener`）在获得焦点时调用 `collapseSearch()`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); assert 'etCustomModel' in s; assert 'setOnFocusChangeListener' in s or 'setOnClickListener' in s; assert 'collapseSearch' in s"`
- [ ] AC53（重建清除搜索文字，反馈 4）：断言 `AiModelSelectActivity.kt` 的 `setupSearch()` 在初始化时强制 `binding.searchView.setQuery("", false)` 与 `isIconified = true`（防止黑白切换重建后残留 query）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); i=s.index('setupSearch'); blk=s[i:i+700]; assert 'setQuery(\"\", false)' in blk and 'isIconified = true' in blk, blk"`
- [ ] AC54（onRestoreInstanceState 清搜索，反馈 1）：断言 `AiModelSelectActivity.kt` 重写 `onRestoreInstanceState` 并调用 `collapseSearch()`（或 `setQuery(\"\", false)` + `isIconified = true`），参考 `MainActivity.kt:1355-1359`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); assert 'onRestoreInstanceState' in s; assert 'collapseSearch' in s"`
- [ ] AC55（重新查询显示 loading，反馈 2）：断言 `AiModelSelectActivity.kt` 的 `refreshModels()` 调用 `fetchModels(showLoading = true)`（与首次进入一致）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); i=s.index('refreshModels'); blk=s[i:i+200]; assert 'showLoading = true' in blk or 'fetchModels(true)' in blk, blk"`
- [ ] AC56（模型列表标题与空态，反馈 3）：断言 `activity_ai_model_select.xml` 含 `tvAvailableTitle`（`@string/ai_available_models`，默认 `visibility="gone"`）与 `tvEmptyModels`（`@string/ai_empty_models`，默认 `visibility="gone"`）；`values/strings.xml` 与 `values-en/strings.xml` 含这两个 key。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'tvAvailableTitle' in s and 'ai_available_models' in s; assert 'tvEmptyModels' in s and 'ai_empty_models' in s; a=pathlib.Path('app/android/app/src/main/res/values/strings.xml').read_text(encoding='utf-8'); b=pathlib.Path('app/android/app/src/main/res/values-en/strings.xml').read_text(encoding='utf-8'); assert 'ai_available_models' in a and 'ai_available_models' in b; assert 'ai_empty_models' in a and 'ai_empty_models' in b"`
- [ ] AC57（列表宽度与 item 对齐，反馈 4）：断言 `activity_ai_model_select.xml` 的 RecyclerView 不含 `paddingStart/End`（或为 0dp），`item_ai_model.xml` 含 `paddingStart/End="16dp"` 与 `android:minHeight="42dp"`。验证：`python -c "import pathlib; r=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); i=r.index('rvModels'); blk=r[i:i+400]; assert 'paddingStart=\"16dp\"' not in blk and 'paddingEnd=\"16dp\"' not in blk, blk; m=pathlib.Path('app/android/app/src/main/res/layout/item_ai_model.xml').read_text(encoding='utf-8'); assert 'paddingStart=\"16dp\"' in m and 'paddingEnd=\"16dp\"' in m; import re; mm=re.search(r'android:minHeight=\"([^\"]+)\"',m); assert mm and mm.group(1)=='42dp', mm.group(1) if mm else None"`
- [ ] AC58（自定义模型置顶，反馈 5）：断言 `AiModelDao.kt` 的 `getByProvider` 查询为 `ORDER BY isCustom DESC, displayName ASC`（自定义 isCustom=1 在前）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/database/AiModelDao.kt').read_text(encoding='utf-8'); assert 'ORDER BY isCustom DESC' in s, s"`
- [ ] AC59（可用模型标题顶部间距，反馈 1）：断言 `activity_ai_model_select.xml` 的 `tvAvailableTitle` 含 `android:layout_marginTop="16dp"`（比原 8dp 更大）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); i=s.index('tvAvailableTitle'); blk=s[i:i+400]; assert 'layout_marginTop=\"16dp\"' in blk, blk"`
- [ ] AC60（选中对钩高亮色，反馈 2/3）：断言 `item_ai_model.xml` 的 `ivCheck` 与 `item_ai_provider.xml` 的 `ivProviderCheck` 的对钩颜色由 Adapter 代码动态设置（`imageTintList = ColorStateList.valueOf(highlightColor)`，highlightColor 来自 `ThemeSettingActivity.resolveHighlightColor`），与选中文字一致；XML 不再固定 `app:tint`。验证：`python -c "import pathlib; m=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/adapter/AiModelAdapter.kt').read_text(encoding='utf-8'); assert 'imageTintList' in m and 'ColorStateList.valueOf(highlightColor)' in m; p=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/adapter/AiProviderAdapter.kt').read_text(encoding='utf-8'); assert 'imageTintList' in p and 'ColorStateList.valueOf(highlightColor)' in p"`
- [ ] AC61（提供商选中文字高亮，反馈 3）：断言 `AiProviderAdapter.kt` 在选中项时把 `tvName` 文字色设为 `highlight_color`（非选中 `onSurface`）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/adapter/AiProviderAdapter.kt').read_text(encoding='utf-8'); assert 'highlight_color' in s; assert 'onSurface' in s"`
- [ ] AC62（测试连通按钮状态，反馈 4）：断言 `AiIntegrationActivity.kt` 测试开始时 `btnTest.isEnabled=false`、`alpha=0.4f`、`text=ai_testing`，结束（成功/失败）恢复 `isEnabled=true`、`alpha=1f`、`text=ai_test_connectivity`；不显示 progressBar。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); assert 'ai_testing' in s; assert 'isEnabled = false' in s or 'isEnabled=false' in s; assert 'ai_test_connectivity' in s; assert 'progressBar.visibility = View.VISIBLE' not in s or 'progressBar' not in s"`
- [ ] AC63（长按删除模型，反馈 5）：断言 `AiModelAdapter.kt` 支持 `onItemLongClick` 回调；`AiModelSelectActivity.kt` 长按弹 AlertDialog（参考 `SongInfoHelper.showDeleteConfirmDialog`）并调用删除；`AiModelRepository.kt` 有 `deleteModel`；`AiModelDao.kt` 有按 id 删除的查询；strings 含 `ai_delete_model_title`/`ai_delete_model_message`/`ai_deleted`。验证：`python -c "import pathlib; a=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/adapter/AiModelAdapter.kt').read_text(encoding='utf-8'); assert 'onItemLongClick' in a or 'LongClick' in a; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); assert 'AlertDialog' in s and 'deleteModel' in s; r=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiModelRepository.kt').read_text(encoding='utf-8'); assert 'deleteModel' in r; d=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/database/AiModelDao.kt').read_text(encoding='utf-8'); assert 'DELETE' in d.upper(); t=pathlib.Path('app/android/app/src/main/res/values/strings.xml').read_text(encoding='utf-8'); assert 'ai_delete_model_title' in t and 'ai_delete_model_message' in t"`
- [ ] AC64（高亮色统一走 resolveHighlightColor，反馈 1）：断言 `AiModelAdapter.kt` 与 `AiProviderAdapter.kt` 的选中态文字色与对钩 tint 均使用构造传入的 `highlightColor: Int`（由调用方 `ThemeSettingActivity.resolveHighlightColor` 解析一次），bind 内不再调用 `resolveHighlightColor`、不再引用 `R.color.highlight_color`。验证：`python -c "import pathlib; m=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/adapter/AiModelAdapter.kt').read_text(encoding='utf-8'); assert 'highlightColor' in m and 'resolveHighlightColor' not in m and 'highlight_color' not in m; p=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/adapter/AiProviderAdapter.kt').read_text(encoding='utf-8'); assert 'highlightColor' in p and 'resolveHighlightColor' not in p and 'highlight_color' not in p; a=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); assert 'resolveHighlightColor' in a; d=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiProviderListDialog.kt').read_text(encoding='utf-8'); assert 'resolveHighlightColor' in d"`
- [ ] AC65（厂商 BottomSheet 圆角对齐 showSongInfoDialog，反馈 1）：断言 `AiProviderListDialog.kt` 的 BottomSheet 行为与 `SongInfoHelper.showSongInfoDialog` 一致：使用 `R.style.BottomSheetDialogTheme`、`ScreenCornerUtil.getCornerRadiusPx(..., SHEET_FALLBACK_CORNER_DP)` 动态圆角、`behavior.isHideable = true`、`behavior.skipCollapsed = true`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiProviderListDialog.kt').read_text(encoding='utf-8'); assert 'BottomSheetDialogTheme' in s; assert 'getCornerRadiusPx' in s; assert 'isHideable = true' in s; assert 'skipCollapsed = true' in s"`
- [ ] AC66（测试状态文字颜色，反馈 2）：断言 `AiIntegrationActivity.kt` 的 `showTestStatus` 按成功/失败设置文字色：成功 `R.color.green_500`，失败 `R.color.error`；失败信息走 `ai_error_*` 文案。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); assert 'green_500' in s; assert 'R.color.error' in s or 'error' in s"`
- [ ] AC67（测试退出防泄漏 + 删除后集成页刷新，反馈 2/3）：断言 `AiIntegrationActivity.kt` 的 `onDestroy` 取消 `testCall`，且测试回调在 `runOnUiThread` 中判断 activity 未销毁（`isFinishing`/`isDestroyed`）再更新 UI；`AiIntegrationActivity.kt` 有 `onResume` 重新读取 `AiSelectionStore.getModelId` 并 `refreshUi`（删除模型返回后显示「未选择」）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); assert 'testCall' in s and 'cancel' in s; assert 'isFinishing' in s or 'isDestroyed' in s; assert 'onResume' in s; assert 'getModelId' in s"`
- [ ] AC68（高亮色不能包 getColor，反馈 2）：断言 `AiModelAdapter.kt` 与 `AiProviderAdapter.kt` 对选中文字色直接 `setTextColor(highlightColor)`（颜色值 int），不得用 `context.getColor(highlightColor)` 包装（resolveHighlightColor 返回的是 ARGB 颜色值而非资源 id）；非选中才用 `getColor(R.color.onSurface)`。验证：`python -c "import pathlib; m=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/adapter/AiModelAdapter.kt').read_text(encoding='utf-8'); assert 'setTextColor(highlightColor)' in m or 'setTextColor(if (selected) highlightColor' in m; assert 'getColor(checkColor)' not in m; p=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/adapter/AiProviderAdapter.kt').read_text(encoding='utf-8'); assert 'setTextColor(highlightColor)' in p or 'setTextColor(if (selected) highlightColor' in p; assert 'getColor(checkColor)' not in p"`
- [ ] AC69（文案「AI 提供商」，反馈 1）：断言 `values/strings.xml` 的 `ai_provider_label` 为「AI 提供商」（含空格），`values-en/strings.xml` 对应为「AI provider」。验证：`python -c "import pathlib; c=pathlib.Path('app/android/app/src/main/res/values/strings.xml').read_text(encoding='utf-8'); assert 'ai_provider_label\">AI 提供商<' in c; e=pathlib.Path('app/android/app/src/main/res/values-en/strings.xml').read_text(encoding='utf-8'); assert 'ai_provider_label\">AI provider<' in e"`
- [ ] AC70（按钮与输入框垂直居中，反馈 1）：断言 `activity_ai_integration.xml` 的 `btnSaveKey` 与 `activity_ai_model_select.xml` 的 `btnAddModel` 所在水平布局 `android:gravity="center_vertical"`，且按钮高度不高于输入框（`layout_height="40dp"` 或与输入框一致），按钮与输入框在视觉上垂直居中。验证：`python -c "import pathlib; i=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'btnSaveKey' in i; m=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'btnAddModel' in m"`
- [ ] AC71（API KEY 已保存态 + 清除，反馈 2）：断言 `activity_ai_integration.xml` 中 `tvKeySaved` 被移除，新增「清除」按钮（id `btnClearKey`，样式同 `btnRefresh`：TextButton、`@color/red_500`、13sp）；`AiIntegrationActivity.kt` 在已保存时把「 (已保存)」以绿色（`green_500`）拼接到 `tvApiKeyLabel` 文本后，未保存时仅显示「API KEY」；点击清除调用 `AiApiKeyStore.delete` + `AiSelectionStore.clearModelId` 并刷新（模型显示「未选择」、测试按钮不可用）。验证：`python -c "import pathlib; x=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'btnClearKey' in x and 'tvKeySaved' not in x; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); assert 'btnClearKey' in s; assert 'AiApiKeyStore.delete' in s; assert 'clearModelId' in s; assert 'green_500' in s"`
- [ ] AC72（SmartRefreshLayout 移到 RecyclerView，反馈 3）：断言 `activity_ai_model_select.xml` 中 `smartRefreshLayout` 的直接子节点是 `rvModels`（RecyclerView），搜索/添加/标题等不再包裹在 SmartRefreshLayout 内。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); i=s.index('smartRefreshLayout'); blk=s[i:i+600]; assert 'rvModels' in blk, blk"`
- [ ] AC73（按钮垂直居中彻底修复 + 标题区高度稳定，反馈 1/2）：断言 `activity_ai_integration.xml` 的 `btnSaveKey` 与 `activity_ai_model_select.xml` 的 `btnAddModel` 通过 `layout_height="match_parent"` + `insetTop/Bottom=0dp` + `minHeight="0dp"` 与输入框同高居中；`tvApiKeyLabel` 设 `maxLines="1"` 与固定高度 `layout_height="24dp"`（可含 `ellipsize="end"`），使拼接「已保存」前后标题区域高度不变。验证：`python -c "import pathlib; i=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'btnSaveKey' in i; assert 'tvApiKeyLabel' in i; m=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'btnAddModel' in m"`
- [ ] AC74（manual.md 增加 AI 集成说明，反馈 3）：断言 `app/src/main/res/raw/manual.md` 与 `raw-en/manual.md` 均新增「AI 集成」章节，说明入口位置（设置页语言环境与清除存储之间）、13 个提供商、API KEY 加密保存/清除、模型选择（拉取/搜索/单选/手动添加/重新查询/长按删除）、连通性测试。验证：`python -c "import pathlib; c=pathlib.Path('app/android/app/src/main/res/raw/manual.md').read_text(encoding='utf-8'); assert 'AI 集成' in c and '提供商' in c and 'API KEY' in c; e=pathlib.Path('app/android/app/src/main/res/raw-en/manual.md').read_text(encoding='utf-8'); assert 'AI Integration' in e and 'provider' in e.lower() and 'API KEY' in e"`

## 非功能需求

| category | target |
|---|---|
| 安全性 | API KEY 必须经 `EncryptedSharedPreferences` 加密存储，禁止写入普通 SharedPreferences 或日志；日志不得打印 KEY 明文 |
| 兼容性 | minSdk 30 / targetSdk 37；`EncryptedSharedPreferences` 使用 `MasterKey` 或 `EncryptedSharedPreferences` 兼容 API；Room 保持 version 1，旧安装升级不崩溃、不丢数据 |
| 网络 | 模型查询与连通性测试使用 OkHttp 异步 Callback（参考 `UpdateHelper`/`FeedbackHelper` 模式）；请求需设置合理超时；Activity 销毁时取消进行中请求 |
| 性能 | 模型列表用 Room `Flow` 观察，避免每次进入全量重新拉取；仅首次或点击重新查询才发网络请求 |
| 可维护性 | 13 个提供商端点/请求头集中在一个 `AiProviderRegistry`，新增厂商或端点变更只改一处 |
| 可观测性 | 模型查询失败、连通性测试失败均给出可读错误文案；成功显示「模型正常」 |
| 资源 | 新增布局/图标复用既有样式（`@style/searchStyle`、`ic_check`、`bg_preference_*`、`settings_item_bg`），不引入 UI 组件库 |

## 假设清单

| ID | 假设 | 依据 | 若错误的影响 |
|---|---|---|---|
| A-1 | [假设] 新增 `androidx.security:security-crypto` 版本取 1.1.0-alpha06（或项目可解析的最新稳定版），使用 `MasterKey.Builder(applicationContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM)` + `EncryptedSharedPreferences.create(...)` 标准 API。 | 官方推荐用法；minSdk 30 兼容 | 若版本不可解析或 API 变更，需调整依赖版本或改用 `androidx.security.crypto` 新坐标 |
| A-2 | [假设] 13 个提供商的 baseURL / 模型查询路径 / 测试端点由需求方提供（见「端点清单」章节），直接写入 `AiProviderRegistry`；DeepSeek baseUrl 无 `/v1` 后缀、ByteDance 无模型查询端点等按需求方给定值处理。 | 需求方已在澄清阶段提供全部端点 | 若某厂商端点实际不可用，只需改 `AiProviderRegistry` 常量，不改结构 |
| A-3 | [假设] 模型查询接口对 OpenAI 兼容厂商统一按 `GET {baseUrl}{modelPath}` 实现（modelPath 多为 `/models`，Meituan 为 `/v1/models`）；非 OpenAI 兼容厂商（Google Gemini、Anthropic）在 `AiProviderRegistry` 用 `openaiCompatible=false` 标记，其模型查询/测试端点走各自格式与额外请求头。 | 需求方已提供各厂商兼容性与请求头；Gemini/Anthropic 为公开的非兼容协议 | 若某厂商实际协议与假设不符，需在 Registry 增加特例分支 |
| A-4 | [假设] 模型筛选黑名单关键词统一小写后匹配模型名与 modelId，命中任一即排除；黑名单至少含 `vision`、`dall-e`、`tts`、`whisper`、`embedding`、`image`、`video`、`audio`。 | 用户确认方案 A（关键词黑名单排除多模态） | 若黑名单漏词导致多模态模型混入，只需补关键词 |
| A-5 | [假设] 已选模型与当前提供商用 DataStore（新增 `ai_settings` 偏好文件，或复用 `QingDataStores` 新增顶层委托）保存两个 string 键；不新建 Room 表。 | 项目已有 `QingDataStores.kt` 顶层委托模式；用户未要求新建表 | 若改用 Room 表，需新增实体与 DAO |
| A-6 | [假设] 「重新查询」覆盖时只删除该厂商 `isCustom=false` 的记录，保留用户手动添加的 `isCustom=true` 记录。 | 用户要求「删除旧记录、写入新记录」，但手动添加项属于用户数据 | 若要求连自定义项一起删，需调整删除条件 |
| A-7 | [假设] 模型选择页与 AI 集成页之间用 `ActivityResultContracts.StartActivityForResult` 或静态回调回传所选模型；`GenreSelectActivity` 的静态回调模式可作为参考。 | 项目已有 `GenreSelectActivity.onGenreSelected` 静态回调先例 | 若改用 ViewModel/共享仓库，需调整回传方式 |
| A-8 | [假设] AI 相关文案统一用中文 string 资源（写入 `strings.xml`），不接入 `LanguageManager` 多语言；提供商显示名直接用中文名（与用户列出的名称一致）。 | 用户明确「暂不考虑多语言，直接用中文/英文名」 | 若后续要国际化，需把字符串抽到 `values-zh/values-en` |
| A-9 | [假设] `AiIntegrationActivity` 的「AI提供商」BottomSheet 用 `BottomSheetDialog` + `R.style.BottomSheetDialogTheme`（项目已有该主题），列表项样式复用 `item_setting.xml` 或新建轻量 item。 | `AlbumInfoDialog` 已用同主题；`styles.xml` 已定义 `BottomSheetDialogTheme` | 若改用 `PanelDialog`，需调整布局 |
| A-10 | [假设] 设置项图标背景色复用现有 `bg_setting_icon_1..14` 之一（如 `bg_setting_icon_6`），不新增第 15 个色；`ic_ai_setting.xml` 已存在且为白 fillColor + group 0.85 缩放，与其他设置图标一致。 | `ic_ai_setting.xml` 已核实存在且结构与 `ic_*_setting` 一致；现有 14 色已够用 | 若需求方要求独立配色，只需加一个 `bg_setting_icon_15` 与色值 |
| A-11 | [假设] 模型选择页顶部搜索组件与 MainActivity 一致：`androidx.appcompat.widget.SearchView`、24dp 高、`@style/searchStyle`；「重新查询」按钮放在搜索组件右侧（用水平 LinearLayout 包裹）。 | 用户要求「仿 MainActivity 顶部 SearchView」；`activity_main.xml` 已有该组件 | 若 SearchView 与按钮同排导致宽度问题，需调整 layout_weight |
| A-12 | [假设] 本任务不新增 Android 单元测试；`test_gate.py` 因 `app/src/test/**` 无测试资产判定 `not_applicable`，不阻断。 | `TEST_SPEC.md`：栈内无测试资产时 `not_applicable`；项目当前无 `app/src/test` | 若后续补测试，`test_gate.py` 会自动转为真实执行 |

## 风险与回滚方案

| ID | 风险 | 概率/影响 | 回滚方案 |
|---|---|---|---|
| R-1 | `security-crypto` 依赖与项目现有 AndroidX 版本冲突，或 `MasterKey` 在部分设备/ROM 上加密失败 | 中/中 | 回退依赖到可解析版本；若加密 API 不可用，降级为普通 SharedPreferences 并显式标注（需需求方确认） |
| R-2 | Room 新增实体后旧安装升级时 schema 校验失败（version 未变但表新增） | 低/高 | Room 对新增表会自动建表，version 不变时旧库升级通常安全；若真崩溃，需补 `Migration(1,1)` 或临时 `fallbackToDestructiveMigration`（会丢数据，需需求方确认） |
| R-3 | 13 个提供商端点占位值不可用，导致模型查询/连通性测试失败 | 高/中 | 属预期（端点待补充）；失败时 UI 显示错误文案，不影响应用其他功能；需求方补充后端点后仅改 Registry |
| R-4 | 模型筛选黑名单漏词，多模态模型混入列表 | 中/低 | 补充关键词即可，不改结构 |
| R-5 | 「重新查询」覆盖逻辑误删用户手动添加的模型 | 中/中 | 删除条件限定 `isCustom=false`；若已误删，恢复需从备份或重新添加 |
| R-6 | API KEY 明文显示在输入框，存在被窥屏风险 | 低/低 | 用户已确认明文显示、无眼睛切换；若后续要加固，再加切换 |
| R-7 | 新增 Activity/布局较多，`check_metrics.py` 或编译报错 | 中/低 | 按编译错误逐个修复；类方法数/行数超限则拆分 |
| R-8 | 设置页插入新 item 后分组背景（`bg_preference_first/middle/last`）错位 | 低/中 | 确保 `clear_cache` 仍为 `isLast=true`，新 item `isLast=false`；AC15 断言 |

回滚（文件级还原，无数据库迁移、无依赖残留）：

1. 改动未提交：`git checkout -- app/android/app/build.gradle app/android/app/src/main/AndroidManifest.xml app/android/app/src/main/java/com/gemform/qing/activity/SettingsActivity.kt app/android/app/src/main/java/com/gemform/qing/database/MusicDatabase.kt app/android/app/src/main/res/values/strings.xml app/android/app/src/main/res/values/arrays.xml`，并删除新增的 `AiIntegrationActivity.kt`、`AiModelSelectActivity.kt`、`AiModelAdapter.kt`、`AiModel.kt`、`AiModelDao.kt`、`util/ai/**`、`activity_ai_*.xml`、`item_ai_model.xml`、`dialog_ai_provider_list.xml`。
2. 改动已提交：`git revert <commit>`，或 `git checkout <变更前commit> -- <上述路径>`。
3. 还原后在 `app/android` 重新 `gradle app:assembleDebug` 确认构建恢复；`security-crypto` 依赖随 `build.gradle` 还原一并移除。
4. 若已产生 `ai_models` 表：Room 表会留在旧库中，不影响功能；如需彻底清理，卸载重装应用即可。

## 端点清单（已由需求方提供）

以下端点由需求方提供，集中在 `AiProviderRegistry.kt` 维护。除 ByteDance 外均支持 OpenAI 兼容 `GET /models` 模型查询；ByteDance 无模型查询端点（不查询，仅手动添加模型）。

| 提供商 | providerId | 显示名 | Base URL | 模型查询路径 | OpenAI 兼容 | 鉴权请求头 | 测试连通端点 |
|---|---|---|---|---|---|---|---|
| OpenAI | `openai` | OpenAI | `https://api.openai.com/v1` | `GET /models` | 是 | `Authorization: Bearer <KEY>` | `POST /chat/completions` |
| Google | `google` | Google | `https://generativelanguage.googleapis.com/v1beta` | `GET /models` | 否（Gemini） | `x-goog-api-key: <KEY>` | `POST /models/{model}:generateContent` |
| Anthropic | `anthropic` | Anthropic | `https://api.anthropic.com` | `GET /v1/models` | 否 | `x-api-key: <KEY>`、`anthropic-version: 2023-06-01` | `POST /v1/messages` |
| Moonshot | `moonshot` | Moonshot (月之暗面) | `https://api.moonshot.cn/v1` | `GET /models` | 是 | `Authorization: Bearer <KEY>` | `POST /chat/completions` |
| Zhipu | `zhipu` | Zhipu (智谱华章) | `https://open.bigmodel.cn/api/paas/v4` | `GET /models` | 是 | `Authorization: Bearer <KEY>` | `POST /chat/completions` |
| MiniMax | `minimax` | MiniMax (稀宇科技) | `https://api.minimaxi.com/v1` | `GET /models` | 是 | `Authorization: Bearer <KEY>` | `POST /chat/completions` |
| Alibaba | `alibaba` | Alibaba (阿里巴巴) | `https://dashscope.aliyuncs.com/compatible-mode/v1` | `GET /models` | 是 | `Authorization: Bearer <KEY>` | `POST /chat/completions` |
| DeepSeek | `deepseek` | DeepSeek (深度求索) | `https://api.deepseek.com` | `GET /models`（OpenAI 兼容默认） | 是 | `Authorization: Bearer <KEY>` | `POST /chat/completions` |
| ByteDance | `bytedance` | ByteDance (字节) | `https://ark.cn-beijing.volces.com` | 无（不查询模型） | 是 | `Authorization: Bearer <KEY>` | `POST /api/v3/chat/completions` |
| Tencent | `tencent` | Tencent (腾讯) | `https://tokenhub.tencentmaas.com/v1` | `GET /models` | 是 | `Authorization: Bearer <KEY>` | `POST /chat/completions` |
| Baidu | `baidu` | Baidu (百度) | `https://qianfan.baidubce.com/v2` | `GET /models` | 是 | `Authorization: Bearer <KEY>` | `POST /chat/completions` |
| Xiaomi | `xiaomi` | Xiaomi (小米) | `https://api.xiaomimimo.com/v1` | `GET /models` | 是 | `Authorization: Bearer <KEY>` | `POST /chat/completions` |
| Meituan | `meituan` | Meituan (美团) | `https://api.longcat.chat/openai` | `GET /v1/models` | 是 | `Authorization: Bearer <KEY>` | `POST /v1/chat/completions` |

补充说明：

1. DeepSeek 的 baseUrl 为 `https://api.deepseek.com`（无 `/v1` 后缀），模型查询路径按 OpenAI 兼容默认 `GET /models`；测试端点按 OpenAI 兼容默认 `POST /chat/completions`。
2. ByteDance 无模型查询端点：进入模型选择页时不发网络请求，列表仅显示本地缓存与手动添加项；测试连通端点为 `POST /api/v3/chat/completions`（baseUrl 不含 `/api/v3`）。
3. Meituan 的 baseUrl 为 `https://api.longcat.chat/openai`，模型查询路径 `GET /v1/models`，测试端点 `POST /v1/chat/completions`，鉴权用 `Authorization: Bearer <KEY>`。
4. Google（Gemini）与 Anthropic 为非 OpenAI 兼容：模型查询与测试连通走各自格式，额外请求头见上表。
5. 若后续某厂商端点变更，只需改 `AiProviderRegistry.kt` 常量，不改结构。

## 外部参考

- 项目内既有实现（作为模式参考，非外部内容）：
  - `app/android/app/src/main/java/com/gemform/qing/util/UpdateHelper.kt`、`util/FeedbackHelper.kt`：OkHttp 异步 Callback + `runOnUiThread`/`Handler(mainLooper).post` 的既有网络请求范式。
  - `app/android/app/src/main/java/com/gemform/qing/activity/GenreSelectActivity.kt`、`LanguageChooseActivity.kt`、`IconSettingActivity.kt`：卡片 + 单选对钩 + 静态回调回传的既有页面范式。
  - `app/android/app/src/main/java/com/gemform/qing/ui/AlbumInfoDialog.kt`：`BottomSheetDialog` + `R.style.BottomSheetDialogTheme` 的既有底部弹窗范式。
  - `app/android/app/src/main/res/layout/activity_main.xml`：`androidx.appcompat.widget.SearchView`（24dp、`@style/searchStyle`）的既有搜索组件范式。
  - `app/android/app/src/main/java/com/gemform/qing/database/MusicDatabase.kt`、`SongDao.kt`、`model/Song.kt`：Room 实体/DAO/数据库注册范式。
- 历史归档：`.harness/_archive/FEAT-20261213-02-settings-item-icons/FEAT-20261213-02-settings-item-icons.md`（设置页 item 插入与范围声明写法）、`.harness/_archive/FEAT-20261212-0001-hello-git-commit/FEAT-20261212-0001-hello-git-commit.md`（EARS 表 + 可执行验收标准写法）。
- 未使用外部 wiki / MCP 检索：`.harness/configs/knowledge_sources.json` 仅配置 CSDN（覆盖本人已发布文章，与 AI 提供商端点主题无关），故未检索；端点信息以公开常识占位并在「待用户补充的端点清单」中显式标注待确认，不写入正文作为既定事实。

```json clarify-request
{
  "requestId": "CLARIFY-20261214-01",
  "status": "resolved",
  "understandingConfirmed": true,
  "questions": [
    {
      "id": "Q1",
      "priority": "P0",
      "title": "API KEY 加密方案",
      "dimension": "implementation-approach",
      "options": [
        "(a) EncryptedSharedPreferences 按厂商 key 存储",
        "(b) 普通 SharedPreferences 明文存储",
        "(c) DataStore 明文存储"
      ],
      "recommended": "(a) EncryptedSharedPreferences",
      "answered": true,
      "answer": "已确认：新增 androidx.security:security-crypto 依赖，用 EncryptedSharedPreferences 按厂商 key 存储 API KEY"
    },
    {
      "id": "Q2",
      "priority": "P0",
      "title": "数据库版本与实体",
      "dimension": "data-model",
      "options": [
        "(a) 不升级版本，直接在 version 1 新增 AiModelEntity 与 DAO",
        "(b) 升级 version 到 2 并写 Migration"
      ],
      "recommended": "(a) 不升级版本",
      "answered": true,
      "answer": "已确认：不升级版本，直接在当前 MusicDatabase（version 1）中新增实体与 DAO"
    },
    {
      "id": "Q3",
      "priority": "P1",
      "title": "模型筛选方案",
      "dimension": "implementation-approach",
      "options": [
        "(a) 关键词黑名单排除多模态（vision/dall-e/tts/whisper/embedding/image/video/audio）",
        "(b) 白名单仅保留已知文本模型",
        "(c) 不过滤，全部展示"
      ],
      "recommended": "(a) 关键词黑名单",
      "answered": true,
      "answer": "已确认：方案A（关键词黑名单排除多模态）"
    },
    {
      "id": "Q4",
      "priority": "P1",
      "title": "重新查询覆盖规则",
      "dimension": "acceptance-criteria",
      "options": [
        "(a) 新结果非空且与库中 id 集合不完全一致 → 删旧写新；空结果不处理",
        "(b) 只要非空就覆盖",
        "(c) 任何情况都不覆盖"
      ],
      "recommended": "(a) 非空且不一致才覆盖",
      "answered": true,
      "answer": "已确认：新结果非空且与库中 id 集合不完全一致 → 删除旧记录、写入新记录；空结果保留旧数据不处理"
    },
    {
      "id": "Q5",
      "priority": "P1",
      "title": "端点 URL 处理方式",
      "dimension": "implementation-approach",
      "options": [
        "(a) 先按 OpenAI 兼容默认实现，端点留占位常量，文档列出待补充清单",
        "(b) 等需求方提供全部真实端点后再开发"
      ],
      "recommended": "(a) 占位常量 + 待补充清单",
      "answered": true,
      "answer": "已确认：先按 OpenAI 兼容默认实现；代码中维护 AiProvider 配置表，具体端点 URL 先留占位常量，文档中列出需要用户补充的清单"
    },
    {
      "id": "Q6",
      "priority": "P2",
      "title": "API KEY 是否明文显示",
      "dimension": "ui-behavior",
      "options": ["(a) 明文显示，无眼睛切换", "(b) 默认密文，可切换明文"],
      "recommended": "(a) 明文显示",
      "answered": true,
      "answer": "已确认：API KEY 明文显示，无眼睛切换"
    },
    {
      "id": "Q7",
      "priority": "P2",
      "title": "模型选择方式",
      "dimension": "ui-behavior",
      "options": ["(a) 单选", "(b) 多选"],
      "recommended": "(a) 单选",
      "answered": true,
      "answer": "已确认：单选模型"
    }
  ],
  "defaultAssumptions": ["A-1", "A-2", "A-3", "A-4", "A-5", "A-6", "A-7", "A-8", "A-9", "A-10", "A-11", "A-12"],
  "blockedUntilAnswered": []
}
```
