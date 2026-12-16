# AI 集成页 UI 优化：提供商 logo、AI 启用开关、清除确认、模型页厂商标题

taskId：`FEAT-20261216-01-ai-integration-ui`

```json clarify-request
{
  "status": "resolved",
  "understandingConfirmed": true,
  "blockedUntilAnswered": [],
  "questions": []
}
```

## 背景与目标

轻籁（qing）Android 端的 AI 集成能力已在 FEAT-20261214-01 落地（设置页入口、提供商选择、API KEY 加密保存、模型选择、连通性测试）。本次为同一页面的 UI 优化迭代，需求方提出 4 点：

1. AI 提供商选择弹窗的每个 item 文字左侧加该公司小 logo（尽量生成或搜索到）。
2. 「AI 集成」页面标题栏最右侧加一个开关，表示是否启用 AI 能力（默认开启）；关闭后页面内容不响应触摸事件（参考均衡器 Activity 的实现思路）。
3. 点击「清除」按钮先弹确认对话框（参考长按删除模型的确认框），提示清除 API KEY 会同时清除已选择模型、需重新配置。
4. 「选择模型」页面最顶部水平居中显示当前厂商名称（直接取厂商弹窗的 logo 及文本），底下加一条水平虚线。

目标：在不改动 AI 业务逻辑（模型拉取、连通性测试、DataStore 键结构）的前提下，完成上述 4 项 UI 交互与视觉优化，保持既有 13 个提供商配置与既有 `ai_*` 文案体系不破坏。

## 范围

本次变更允许触碰的路径前缀（`review_gate.py` 按此做 SCOPE-OUT-OF-BOUNDS 前缀匹配）：

- `app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt` — 标题栏右侧加 AI 启用开关；关闭时内容不响应触摸；「清除」改为先弹确认框
- `app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` — 顶部居中显示厂商 logo + 名称，下方加水平虚线
- `app/android/app/src/main/java/com/gemform/qing/activity/AiProviderListDialog.kt` — 提供商 item 绑定 logo（构造参数不变，logo 由 Adapter 按 providerId 解析）
- `app/android/app/src/main/java/com/gemform/qing/adapter/AiProviderAdapter.kt` — item 绑定 logo ImageView
- `app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt` — 新增 `logoRes` 字段（13 个 provider 各指向一个 drawable 资源）
- `app/android/app/src/main/java/com/gemform/qing/util/ai/AiSelectionStore.kt` — 新增 `ai_enabled` boolean 键的读写（默认 true）
- `app/android/app/src/main/res/drawable/ic_ai_logo_*.xml` — 新增 13 个厂商 logo 矢量 drawable（`ic_ai_logo_openai.xml` 等）
- `app/android/app/src/main/res/drawable/bg_ai_logo_circle.xml` — 新增 logo 圆形底背景（可选，若采用圆形底）
- `app/android/app/src/main/res/drawable/bg_ai_dash_divider.xml` — 新增水平虚线 drawable
- `app/android/app/src/main/res/layout/activity_ai_integration.xml` — 新增 AI 启用开关、内容禁用遮罩
- `app/android/app/src/main/res/layout/activity_ai_model_select.xml` — 新增顶部厂商 logo + 名称 + 虚线
- `app/android/app/src/main/res/layout/item_ai_provider.xml` — 新增 logo ImageView
- `app/android/app/src/main/res/values/strings.xml` — 新增 AI 启用开关、清除确认相关中文文案
- `app/android/app/src/main/res/values-en/strings.xml` — 同步新增英文文案（中英 key 集合一致）
- `app/android/app/src/main/res/raw/manual.md` — 「AI 集成」章节补充启用开关与清除确认说明
- `app/android/app/src/main/res/raw-en/manual.md` — 「AI Integration」章节同步补充

## 非目标

- 非目标：不修改 `app/backend/**`、`app/frontend/**`、`.harness/**`。
- 非目标：不改动 AI 业务逻辑（模型拉取、缓存覆盖、连通性测试请求体、API KEY 加密存储）。
- 非目标：不改动 `AiProvider` 既有字段（providerId/displayName/baseUrl/modelPath/openaiCompatible/extraHeaders/chatPath）的语义与取值。
- 非目标：不引入网络图片加载库（Glide 已用于封面，但 logo 走本地 drawable，不新增网络请求）。
- 非目标：不新增 Room 表/字段，不升级数据库版本。
- 非目标：不新增 Android 单元测试（项目 Android 栈当前无测试资产，`test_gate.py` 判定为 `not_applicable`）。
- 非目标：不改动设置页既有 item 顺序与 AI 集成入口位置。
- 非目标：不实现「AI 启用」开关对其他业务模块（歌词/封面/推荐）的实际拦截——本期只做 AI 集成页内的内容禁用，业务侧拦截待后续需求。

## 涉及模块与接口变更

| 模块 | 变更 | 验收要点 |
|---|---|---|
| `AiProviderRegistry` | `AiProvider` data class 新增 `logoRes: Int` 字段；13 个 provider 各赋一个 `R.drawable.ic_ai_logo_*` | 编译通过；13 个 logo 资源均存在；既有字段不变 |
| `AiProviderAdapter` | `bind` 内按 `provider.providerId` 设置 `ivLogo.setImageResource(...)`（logo 资源由 `AiProvider.logoRes` 提供） | item 左侧显示 logo；对钩选中态不变 |
| `AiProviderListDialog` | 构造与调用不变；logo 解析下沉到 Adapter/Registry，不在 Dialog 内硬编码 | 复用既有 `AiProviderAdapter(providers, currentProviderId, onSelected, highlightColor)` 签名 |
| `AiIntegrationActivity` | 标题栏右侧 `addViewToRight` 加 `SwitchMaterial`；新增 `applyAiEnabledState()` 控制内容禁用；`clearApiKey()` 改为先弹确认框 | 开关默认开启；关闭后内容不响应触摸；清除需二次确认 |
| `AiSelectionStore` | 新增 `AI_ENABLED`（`booleanPreferencesKey("ai_enabled")`）与 `isAiEnabled()/saveAiEnabled()` | 默认 true；读写异常吞掉不阻断 UI（与既有范式一致） |
| `AiModelSelectActivity` | 顶部新增水平居中 `ImageView`（logo）+ `TextView`（displayName）+ 虚线 View；`onCreate` 按 `providerId` 解析并填充 | logo 与名称与提供商弹窗一致；虚线在标题下方 |
| `activity_ai_integration.xml` | 新增 `switchAiEnable`（右侧）；内容区外包一层可拦截触摸的遮罩 View（默认 gone） | 开关位于标题栏最右侧；遮罩覆盖内容区 |
| `activity_ai_model_select.xml` | 新增 `ivProviderLogo`、`tvProviderName`、`vDashDivider` | 水平居中；虚线在厂商名下方 |
| `item_ai_provider.xml` | 新增 `ivLogo`（24dp，在文字左侧） | 文字左移后仍单行省略 |
| `strings.xml` / `values-en/strings.xml` | 新增 `ai_enable`、`ai_enable_desc`、`ai_clear_key_title`、`ai_clear_key_message`、`ai_clear_key_confirm`、`ai_clear_key_cancel` | 中英 key 集合一致 |

## 既有实现与复用

| 范式文件 | 复用点 | 说明 |
|---|---|---|
| `app/android/app/src/main/res/layout/item_setting.xml` | `SwitchMaterial` 右侧开关的既有写法（id `switchButton`） | 本次标题栏开关沿用同一控件与 `wrap_content` 尺寸 |
| `app/android/app/src/main/java/com/gemform/qing/activity/LyricsOptionsActivity.kt` | `booleanPreferencesKey` + `runBlocking` 读 DataStore + `setOnCheckedChangeListener` 写回 | 开关状态读写范式（含 `applicationContext` 取进程级单例 DataStore） |
| `app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt` | `confirmDeleteModel` 的 AlertDialog 写法（标题/消息/删除/取消 + `danger_text` + `TextAppearance_Qing_Dialog_Message`） | 本次「清除 API KEY」确认框仿写此范式 |
| `app/android/app/src/main/java/com/gemform/qing/activity/EqualizerActivity.kt` | 标题栏右侧 `addViewToRight` 加自定义 View 的既有用法 | 本次 AI 启用开关用同一入口挂到标题栏右侧 |
| `app/android/app/src/main/res/layout/activity_ai_integration.xml` | 根 `FrameLayout` + 内容 `LinearLayout` + `progressBar` 的既有结构 | 遮罩 View 作为 FrameLayout 直接子节点叠加在内容之上 |

## 功能需求（EARS）

### 提供商 logo

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-LOGO-001 | Ubiquitous | The system shall 在提供商选择弹窗的每个 item 文字左侧显示该厂商的小 logo。 | must |
| REQ-LOGO-002 | Ubiquitous | The system shall 为 13 个预置提供商各提供一个本地矢量 drawable 作为 logo（命名 `ic_ai_logo_<providerId>`）。 | must |
| REQ-LOGO-003 | State-driven | WHILE 某 providerId 无对应 logo 资源，the system shall 隐藏该 item 的 logo 位（不显示空白占位）。 | must |
| REQ-LOGO-004 | Ubiquitous | logo 资源集中由 `AiProvider.logoRes` 字段提供，Adapter 不硬编码 providerId → drawable 映射。 | must |

### AI 启用开关

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-SWITCH-001 | Ubiquitous | The 「AI 集成」页标题栏最右侧 shall 显示一个开关，表示是否启用 AI 能力。 | must |
| REQ-SWITCH-002 | State-driven | WHILE 用户未设置过 AI 启用状态，the system shall 让开关默认开启。 | must |
| REQ-SWITCH-003 | Event-driven | WHEN 用户切换开关，the system shall 把新状态持久化到 DataStore（键 `ai_enabled`）。 | must |
| REQ-SWITCH-004 | State-driven | WHILE AI 能力处于关闭状态，the system shall 让页面内容（提供商/模型/API KEY/测试连通）不响应触摸事件。 | must |
| REQ-SWITCH-005 | State-driven | WHILE AI 能力处于关闭状态，the system shall 让页面内容视觉上呈禁用态（降低不透明度）。 | must |
| REQ-SWITCH-006 | Event-driven | WHEN 用户重新打开 AI 能力，the system shall 恢复内容可交互并恢复视觉不透明度。 | must |
| REQ-SWITCH-007 | Unwanted | IF AI 能力处于关闭状态，THEN 「清除」「保存」「测试连通」「选择模型」「选择提供商」的点击均不产生任何业务动作。 | must |

### 清除确认

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-CLEAR-001 | Event-driven | WHEN 用户点击「清除」按钮，the system shall 先弹出确认对话框，不立即删除 API KEY。 | must |
| REQ-CLEAR-002 | Ubiquitous | 确认对话框 shall 提示「清除 API KEY 会同时清除已选择模型，需重新配置」。 | must |
| REQ-CLEAR-003 | Event-driven | WHEN 用户在确认对话框点击「删除」，the system shall 执行与既有 `clearApiKey()` 相同的删除逻辑（`AiApiKeyStore.delete` + `AiSelectionStore.clearModelId` + 刷新 UI）。 | must |
| REQ-CLEAR-004 | Event-driven | WHEN 用户在确认对话框点击「取消」，the system shall 关闭对话框且不删除任何数据。 | must |
| REQ-CLEAR-005 | Unwanted | IF 「清除」按钮处于隐藏状态（未保存 API KEY），THEN 不显示确认入口。 | must |

### 模型页厂商标题

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-MODEL-HEADER-001 | Ubiquitous | The 「选择模型」页最顶部 shall 水平居中显示当前厂商的 logo 与名称。 | must |
| REQ-MODEL-HEADER-002 | Ubiquitous | 厂商 logo 与名称 shall 与提供商选择弹窗中同一 providerId 的 logo 与 displayName 完全一致。 | must |
| REQ-MODEL-HEADER-003 | Ubiquitous | 厂商名称下方 shall 显示一条水平虚线，作为标题与内容区的分隔。 | must |
| REQ-MODEL-HEADER-004 | State-driven | WHILE 顶部厂商标题区可见，the system shall 保持既有搜索/添加/列表的布局与交互不变。 | must |

## 验收标准（必须可执行）

- [ ] AC1（logo 资源齐全）：断言 `app/android/app/src/main/res/drawable/` 下存在 13 个 `ic_ai_logo_*.xml`，命名覆盖 `openai`、`google`、`anthropic`、`moonshot`、`zhipu`、`minimax`、`alibaba`、`deepseek`、`bytedance`、`tencent`、`baidu`、`xiaomi`、`meituan`。验证：`python -c "import pathlib; d=pathlib.Path('app/android/app/src/main/res/drawable'); ids=['openai','google','anthropic','moonshot','zhipu','minimax','alibaba','deepseek','bytedance','tencent','baidu','xiaomi','meituan']; miss=[i for i in ids if not list(d.glob('ic_ai_logo_'+i+'.xml'))]; assert not miss, miss"`
- [ ] AC2（Registry 暴露 logoRes）：断言 `AiProviderRegistry.kt` 的 `AiProvider` data class 含 `logoRes` 字段，且 13 个 provider 条目均含 `logoRes = R.drawable.ic_ai_logo_*`。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt').read_text(encoding='utf-8'); assert 'logoRes' in s; assert s.count('ic_ai_logo_')>=13, s.count('ic_ai_logo_')"`
- [ ] AC3（Adapter 绑定 logo）：断言 `AiProviderAdapter.kt` 含 `ivLogo` 与 `setImageResource`，且 `item_ai_provider.xml` 含 `ivLogo`。验证：`python -c "import pathlib; a=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/adapter/AiProviderAdapter.kt').read_text(encoding='utf-8'); assert 'ivLogo' in a and 'setImageResource' in a; x=pathlib.Path('app/android/app/src/main/res/layout/item_ai_provider.xml').read_text(encoding='utf-8'); assert 'ivLogo' in x"`
- [ ] AC4（item 布局 logo 在文字左侧）：断言 `item_ai_provider.xml` 中 `ivLogo` 的声明顺序在 `tvProviderName` 之前，且 `ivLogo` 宽高为 `24dp`。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/res/layout/item_ai_provider.xml').read_text(encoding='utf-8'); assert s.index('ivLogo') < s.index('tvProviderName'); m=re.search(r'ivLogo.*?layout_width=\"([^\"]+)\".*?layout_height=\"([^\"]+)\"', s, re.S); assert m and m.group(1)=='24dp' and m.group(2)=='24dp', m.groups() if m else None"`
- [ ] AC5（开关状态存储）：断言 `AiSelectionStore.kt` 含 `booleanPreferencesKey("ai_enabled")` 与 `isAiEnabled`/`saveAiEnabled`（或等价方法名），默认值为 `true`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiSelectionStore.kt').read_text(encoding='utf-8'); assert 'booleanPreferencesKey' in s and 'ai_enabled' in s; assert 'true' in s; assert 'isAiEnabled' in s or 'getAiEnabled' in s"`
- [ ] AC6（关闭后内容禁用）：断言 `AiIntegrationActivity.kt` 含 `applyAiEnabledState`（或等价方法），其中设置内容容器 `isEnabled`/`alpha` 与遮罩 `visibility`；`activity_ai_integration.xml` 含遮罩 View（id 含 `disableMask` 或 `overlay`）。验证：`python -c "import pathlib; a=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); assert 'applyAiEnabledState' in a or 'refreshAiEnabled' in a; assert 'alpha' in a; x=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'disableMask' in x or 'overlay' in x.lower()"`
- [ ] AC7（遮罩拦截触摸）：断言遮罩 View 含 `android:clickable="true"` 与 `android:focusable="true"`（用于吞掉触摸事件），默认 `android:visibility="gone"`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); i=s.lower().index('disablemask') if 'disablemask' in s.lower() else s.lower().index('overlay'); blk=s[max(0,i-200):i+400]; assert 'clickable=\"true\"' in blk; assert 'visibility=\"gone\"' in blk, blk"`
- [ ] AC9（清除确认对话框）：断言 `AiIntegrationActivity.kt` 的 `clearApiKey` 改为先弹 `AlertDialog`，含 `ai_clear_key_title`/`ai_clear_key_message` 与「删除」「取消」按钮；确认后才调用 `AiApiKeyStore.delete`。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); i=s.index('clearApiKey'); blk=s[i:i+900]; assert 'AlertDialog' in blk; assert 'ai_clear_key_title' in blk and 'ai_clear_key_message' in blk; assert 'AiApiKeyStore.delete' in blk"`
- [ ] AC10（清除确认文案中英对齐）：断言 `values/strings.xml` 与 `values-en/strings.xml` 均含 `ai_clear_key_title`、`ai_clear_key_message`、`ai_clear_key_confirm`、`ai_clear_key_cancel`，且中文 message 含「已选择模型」字样。验证：`python -c "import pathlib; a=pathlib.Path('app/android/app/src/main/res/values/strings.xml').read_text(encoding='utf-8'); b=pathlib.Path('app/android/app/src/main/res/values-en/strings.xml').read_text(encoding='utf-8'); ks=['ai_clear_key_title','ai_clear_key_message','ai_clear_key_confirm','ai_clear_key_cancel']; miss=[k for k in ks if k not in a or k not in b]; assert not miss, miss; assert '已选择模型' in a"`
- [ ] AC11（模型页顶部厂商 logo + 名称）：断言 `activity_ai_model_select.xml` 含 `ivProviderLogo` 与 `tvProviderName`，且 `AiModelSelectActivity.kt` 含 `setImageResource` 与 `displayName` 的填充逻辑。验证：`python -c "import pathlib; x=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'ivProviderLogo' in x and 'tvProviderName' in x; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); assert 'ivProviderLogo' in s and 'tvProviderName' in s; assert 'displayName' in s"`
- [ ] AC12（模型页虚线）：断言 `activity_ai_model_select.xml` 含 `vDashDivider`，其 background 为 `@drawable/bg_ai_dash_divider`，且 `bg_ai_dash_divider.xml` 含 `android:dashWidth` 与 `android:dashGap`。验证：`python -c "import pathlib; x=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'vDashDivider' in x and 'bg_ai_dash_divider' in x; d=pathlib.Path('app/android/app/src/main/res/drawable/bg_ai_dash_divider.xml').read_text(encoding='utf-8'); assert 'dashWidth' in d and 'dashGap' in d"`
- [ ] AC13（厂商标题水平居中）：断言 `activity_ai_model_select.xml` 中承载 `ivProviderLogo`/`tvProviderName` 的容器 `android:gravity="center_horizontal"`（或根布局 `gravity="center"`），且位于 `searchView` 所在行之前（声明顺序更靠前）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert s.index('ivProviderLogo') < s.index('searchView'); blk=s[s.index('ivProviderLogo')-600:s.index('ivProviderLogo')+100]; assert 'center_horizontal' in blk or 'center' in blk, blk"`
- [ ] AC14（文案中英 key 集合一致）：断言 `values/strings.xml` 与 `values-en/strings.xml` 的 AI 相关 key 集合（`ai_*` 与 `title_ai_*`）完全一致。验证：`python -c "import re,io; f=lambda p:set(k for k in re.findall(r'<string name=\"([^\"]+)\"',io.open(p,encoding='utf-8').read()) if k.startswith('ai_') or k.startswith('title_ai')); a=f('app/android/app/src/main/res/values/strings.xml'); b=f('app/android/app/src/main/res/values-en/strings.xml'); assert a==b, (a-b,b-a)"`
- [ ] AC15（编译通过）：在 `app/android` 执行 `gradle app:compileDebugKotlin`，退出码等于 `0`。验证：`gradle app:compileDebugKotlin; echo "exit=$LASTEXITCODE"`
- [ ] AC16（完整构建通过）：在 `app/android` 执行 `gradle app:assembleDebug`，退出码等于 `0`，且 `app/build/outputs/apk/debug/` 下存在 APK 文件。验证：`gradle app:assembleDebug; echo "exit=$LASTEXITCODE"; Get-ChildItem -Recurse app/build/outputs/apk -Filter *.apk`
- [ ] AC17（manual 同步更新）：断言 `raw/manual.md` 与 `raw-en/manual.md` 的 AI 集成章节均含「启用」开关与「清除」确认的说明。验证：`python -c "import pathlib; c=pathlib.Path('app/android/app/src/main/res/raw/manual.md').read_text(encoding='utf-8'); assert '启用' in c and '清除' in c; e=pathlib.Path('app/android/app/src/main/res/raw-en/manual.md').read_text(encoding='utf-8'); assert 'enable' in e.lower() and 'clear' in e.lower()"`
- [ ] AC18（既有 AI 业务逻辑不变）：断言 `AiIntegrationActivity.kt` 仍含 `AiChatClient.test`、`AiSelectionStore.clearModelId`、`AiApiKeyStore.read`，`AiModelSelectActivity.kt` 仍含 `AiModelRepository.fetchModels` 与 `confirmDeleteModel`。验证：`python -c "import pathlib; a=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); assert 'AiChatClient.test' in a and 'clearModelId' in a and 'AiApiKeyStore.read' in a; m=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); assert 'fetchModels' in m and 'confirmDeleteModel' in m"`
- [ ] AC19（新增文件编码与换行）：断言本次新增的 `ic_ai_logo_*.xml`、`bg_ai_dash_divider.xml` 均为 UTF-8 无 BOM、CRLF 换行、文件结尾有换行。验证：`python -c "import pathlib; files=list(pathlib.Path('app/android/app/src/main/res/drawable').glob('ic_ai_logo_*.xml'))+[pathlib.Path('app/android/app/src/main/res/drawable/bg_ai_dash_divider.xml')]; assert files; bad=[]; [bad.append(str(p)) for p in files if p.read_bytes()[:3]==b'\xef\xbb\xbf' or b'\r\n' not in p.read_bytes() or not p.read_bytes().endswith(b'\n')]; assert not bad, bad"`
- [ ] AC20（开关默认开启语义）：断言 `AiSelectionStore.kt` 读取 `ai_enabled` 时缺省回退为 `true`（即 `?: true` 或等价写法）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/util/ai/AiSelectionStore.kt').read_text(encoding='utf-8'); assert '?: true' in s or '?:true' in s, s[s.index('ai_enabled')-200:s.index('ai_enabled')+400]"`
- [ ] AC21（开关挂载无 parent 冲突）：断言 `AiIntegrationActivity.kt` 中 `addViewToRight` 的参数不是布局中已声明 id 的同一个 View（即不能对 `binding.switchAiEnable` 调用 `addViewToRight`）；开关要么在代码中 `new` 后挂载，要么在布局中声明后不再重复挂载。验证：`python -c "import pathlib,re; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); i=s.index('addViewToRight'); blk=s[i:i+120]; assert 'binding.switchAiEnable' not in blk, blk; assert 'SwitchMaterial' in s"`
- [ ] AC22（提供商 logo 使用既有图片）：断言 `app/android/app/src/main/res/drawable/` 下存在 13 个既有图片（`openai.png`、`google.png` 等，按厂商 providerId 命名），`AiProvider.logoRes` 指向这些既有资源而非新增的 `ic_ai_logo_*` 矢量 drawable。验证：`python -c "import pathlib,re; d=pathlib.Path('app/android/app/src/main/res/drawable'); ids=['openai','google','anthropic','moonshot','zhipu','minimax','alibaba','deepseek','bytedance','tencent','baidu','xiaomi','meituan']; pngs=[i+'.png' for i in ids]; miss=[p for p in pngs if not list(d.glob(p))]; assert not miss, miss"`
- [ ] AC23（提供商弹窗 item logo 无圆底）：断言 `item_ai_provider.xml` 的 `ivLogo` 无 `android:background` 属性（或 `android:background=@null`），logo 直接显示图片，无圆形底背景。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/res/layout/item_ai_provider.xml').read_text(encoding='utf-8'); assert 'android:background' not in s or 'background' in s[s.find('ivLogo'):s.find('tvProviderName')]`"
- [ ] AC24（AI 集成页标题栏开关存在）：断言 `AiIntegrationActivity.kt` 在 `onCreate` 中调用 `setupAiEnableSwitch()`，该方法创建 `SwitchMaterial` 并挂到标题栏右侧（或直接使用布局中的 `switchAiEnable`）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); assert 'setupAiEnableSwitch' in s; assert 'SwitchMaterial' in s; assert 'addViewToRight' in s or 'switchAiEnable' in s"`
- [ ] AC25（AI 集成页开关关闭后内容禁用）：断言 `applyAiEnabledState()` 对内容区可交互控件设置 `isEnabled=false`、内容区 `alpha=0.4f`、遮罩 View 可见（`disableMask.visibility = View.VISIBLE`）；**不得对 etApiKey 设置 `isFocusable`**（`isFocusable=false` 会联动清除 `focusableInTouchMode` 且恢复 `isFocusable=true` 不会还原，导致重新启用后点击输入框不弹输入法）。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); i=s.index('applyAiEnabledState'); blk=s[i:i+700]; assert 'isEnabled = false' in blk or 'isEnabled=false' in blk; assert 'alpha' in blk; assert 'disableMask.visibility = View.VISIBLE' in blk; j=s.index('etApiKey.isFocusable'); assert j<i or j>i+700"`
- [ ] AC26（模型页顶部虚线样式——只用短横）：断言 `activity_ai_model_select.xml` 含 `vDashDivider` 且其 `android:background="@drawable/bg_ai_dash_divider"`；`bg_ai_dash_divider.xml` 为 `shape line` + `dashWidth`/`dashGap`（纯短横，无圆点/PathDashPathEffect），线色为 `@color/divider_color`（昼 #1f000000 / 夜 #33ffffff，values-night 已有定义，黑夜模式清晰可见）；view 与 drawable 高度 2dp（避免 shape line 居中裁剪）；`AiModelSelectActivity.kt` 不再用代码绘制虚线（无 `PathDashPathEffect`）。验证：`python -c "import pathlib; x=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_model_select.xml').read_text(encoding='utf-8'); assert 'vDashDivider' in x and 'bg_ai_dash_divider' in x; d=pathlib.Path('app/android/app/src/main/res/drawable/bg_ai_dash_divider.xml').read_text(encoding='utf-8'); assert 'dashWidth' in d and 'dashGap' in d and '@color/divider_color' in d; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); assert 'PathDashPathEffect' not in s"`
- [ ] AC27（手动添加模型置顶）：断言手动添加后自定义模型显示在列表最顶部（按 `createdAt` 降序，自定义模型优先），且添加成功后滚动到顶部。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); assert 'smoothScrollToPosition(0)' in s or 'scrollToPosition(0)' in s"`
- [ ] AC28（输入框限制——API KEY 与模型名禁中文）：断言 `AiIntegrationActivity.kt` 含 `InputFilter` 应用到 `etApiKey`（禁中文，只允许数字/字母/ASCII 可打印符号），`etApiKey` 的 `android:inputType="textPassword"`；`AiModelSelectActivity.kt` 含 `InputFilter` 应用到 `etCustomModel`。验证：`python -c "import pathlib; a=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); assert 'InputFilter' in a and 'etApiKey.filters' in a.replace(' ','') or 'etApiKey' in a and 'filters = arrayOf' in a; x=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'textPassword' in x; m=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt').read_text(encoding='utf-8'); assert 'InputFilter' in m"`
- [ ] AC29（API KEY 眼睛图标切换密文——独立 ImageView 叠加方案，on=密文，初始密文）：断言 `activity_ai_integration.xml`：etApiKey 的 TextInputLayout 外包一层 `FrameLayout`，其内含独立 `ImageView`（id=ivKeyEye，`layout_gravity="end|center_vertical"`，初始 `src=@drawable/ic_cipher_on`），TextInputLayout 自身不含 `endIconMode="custom"`；`etApiKey` 为 `android:inputType="textPassword"` 且 `android:paddingEnd`（≥44dp）；`AiIntegrationActivity.kt`：初始态为**密文**（`transformationMethod = PasswordTransformationMethod.getInstance()`）且眼睛为 `ic_cipher_on`；`binding.ivKeyEye.setOnClickListener` 点击后切**明文**（`null` + `ic_cipher_off`），再点击回密文（`PasswordTransformationMethod` + `ic_cipher_on`）——即眼睛 on ⇔ 密文，off ⇔ 明文，初始密文。验证：`python -c "import pathlib; x=pathlib.Path('app/android/app/src/main/res/layout/activity_ai_integration.xml').read_text(encoding='utf-8'); assert 'ivKeyEye' in x and 'ic_cipher_on' in x and 'textPassword' in x and 'endIconMode=\"custom\"' not in x; a=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt').read_text(encoding='utf-8'); assert 'ivKeyEye.setOnClickListener' in a.replace(' ','') and 'ic_cipher_on' in a and 'ic_cipher_off' in a and 'PasswordTransformationMethod.getInstance()' in a and 'setEndIconOnClickListener' not in a"`
- [ ] AC31（BottomSheetDialog 不被输入法顶起）：断言 `AiProviderListDialog.kt` 对 dialog window 设置了 `setSoftInputMode` 且含 `SOFT_INPUT_ADJUST_NOTHING`（含 SOFT_INPUT_STATE_ALWAYS_HIDDEN 更佳），使输入法显示时打开弹窗不向上腾挪。验证：`python -c "import pathlib; s=pathlib.Path('app/android/app/src/main/java/com/gemform/qing/activity/AiProviderListDialog.kt').read_text(encoding='utf-8'); assert 'setSoftInputMode' in s and 'SOFT_INPUT_ADJUST_NOTHING' in s"`

## 非功能需求

| category | target |
|---|---|
| 兼容性 | minSdk 30 / targetSdk 37；新增 drawable 为矢量图，无密度分包；不引入新依赖 |
| 性能 | logo 为本地矢量 drawable，无网络请求；开关状态读取走既有 DataStore 进程级单例（`applicationContext.aiDataStore`），不新建 DataStore 实例 |
| 可维护性 | 13 个 provider 的 logo 资源集中在 `AiProvider.logoRes` 字段；新增厂商只改 Registry 一处 |
| 可访问性 | 开关与 logo 均有可读语义（logo 的 `contentDescription` 用厂商 displayName；开关用既有 `ai_enable` 文案） |
| 资源 | 新增 drawable 命名遵循 `ic_*` / `bg_*`；新增文件 UTF-8 无 BOM、CRLF |
| 安全 | 不打印 API KEY 明文；清除确认不改变既有加密存储行为 |

## 假设清单

| ID | 假设 | 依据 | 若错误的影响 |
|---|---|---|---|
| A-1 | [假设] logo 采用「代码生成矢量 drawable」方案（13 个 `ic_ai_logo_*.xml`，按厂商主色 + 字母/几何图形绘制），不内置 PNG、不做运行时网络加载。 | 用户原话「最好能生成或搜索到」；项目规范「不引入其他中间件」「drawable 命名 `ic_*`」；矢量图无密度分包、离线可维护 | 若需求方要求真实厂商商标图，需替换为授权素材（PNG/矢量），结构不变 |
| A-2 | [假设] 13 个 logo 的具体图形/配色由 coder 按公开品牌主色自行设计（如 OpenAI 黑、Google 四色简化、Anthropic 橙等），不逐像素复刻官方商标。 | 用户未指定素材来源；自行生成可规避版权风险 | 若需求方对某厂商 logo 有指定样式，只需替换对应 drawable |
| A-3 | [假设] AI 启用开关状态复用既有 `aiDataStore`（`ai_settings`），新增 `booleanPreferencesKey("ai_enabled")`，默认 `true`；不新建 DataStore 文件。 | `QingDataStores.kt` 已定义 `aiDataStore`；`AiSelectionStore` 已用 `stringPreferencesKey`，扩展 boolean 键是同文件自然延伸 | 若要求独立存储文件，需改 `QingDataStores.kt` 新增委托 |
| A-4 | [假设] 关闭 AI 能力后「内容不响应触摸」的实现方式为：在 `activity_ai_integration.xml` 根 `FrameLayout` 内叠加一个透明遮罩 View（默认 gone），关闭时显示并 `clickable=true` 吞掉触摸，同时把内容容器 `alpha` 降到 0.4f。 | 用户要求「参考均衡器 activity 实现」；均衡器遮罩在外部库内，本仓库无现成遮罩可复用，遮罩 + alpha 是项目内既有「置灰禁用」范式（`refreshModelRow` 用 `alpha=0.4f`） | 若需求方要求保留滚动但禁止点击，可改为 `onInterceptTouchEvent` 方案 |
| A-5 | [假设] 开关挂载点用 `TitleBar.addViewToRight(view)`，开关为 `SwitchMaterial`，尺寸与 `item_setting.xml` 的 `switchButton` 一致。 | `TitleBar` 右侧容器默认 `gone`，需 `addViewToRight` 触发显示；`EqualizerActivity` 已用同入口挂右侧自定义 View | 若要求开关带文字标签，需改为自定义布局（含 `TextView`） |
| A-6 | [假设] 「清除」确认框复用 `confirmDeleteModel` 的 AlertDialog 范式：标题 `ai_clear_key_title`、正文 `ai_clear_key_message`、正向按钮「删除」（危险色 `danger_text`）、负向按钮「取消」（`secondary`），正文用 `TextAppearance_Qing_Dialog_Message`。 | 用户原话「参考长按删除模型」；`AiModelSelectActivity.confirmDeleteModel` 是项目内既有确认框范式 | 若需求方要求按钮文案为「确定」而非「删除」，改 string 即可 |
| A-7 | [假设] 模型页顶部厂商标题区的 logo 直接复用 `AiProvider.logoRes`（与提供商弹窗同一资源），名称用 `AiProvider.displayName`；标题区位于 TitleBar 之下、搜索行之上。 | 用户原话「直接取厂商弹窗的 logo 及文本」；`AiModelSelectActivity` 已持有 `providerId`，可经 `AiProviderRegistry.byId` 解析 | 若要求标题区可点击重新选择厂商，需加点击事件 |
| A-8 | [假设] 水平虚线用新增 drawable `bg_ai_dash_divider.xml`（`line` 形状 + `dashWidth`/`dashGap`），颜色取 `@color/divider`，高度 1dp。 | 项目 drawable 目录无现成 dash drawable；`vert_divider.xml` 是实线，不能直接复用 | 若需求方要求虚线间距/颜色不同，只改 drawable |
| A-9 | [假设] 本任务不新增 Android 单元测试；`test_gate.py` 因 `app/src/test/**` 无测试资产判定 `not_applicable`，不阻断。 | `TEST_SPEC.md`：栈内无测试资产时 `not_applicable`；项目当前无 `app/src/test` | 若后续补测试，`test_gate.py` 会自动转为真实执行 |
| A-10 | [假设] 新增文案 key 统一 `ai_` 前缀（`ai_enable`/`ai_enable_desc`/`ai_clear_key_*`），中英同步写入 `values/strings.xml` 与 `values-en/strings.xml`。 | `specs/code/android-kotlin.md` §6：字符串必须同步 `values-en`，漏译会被验收断言拦下 | 若命名风格调整，需同步改两文件与代码引用 |

## 风险与回滚方案

| ID | 风险 | 概率/影响 | 回滚方案 |
|---|---|---|---|
| R-1 | 13 个 logo 图形工作量大，coder 产出样式不统一 | 中/低 | 统一用「圆形底 + 首字母」模板批量生成；单个不达标只换对应 drawable |
| R-2 | 遮罩 View 遮挡导致内容无法滚动（若内容超高） | 低/中 | 遮罩仅在关闭态显示；开启态 `gone`，不影响滚动；若仍误挡，改 `onInterceptTouchEvent` 方案 |
| R-3 | 开关状态读取用 `runBlocking` 在主线程，极端情况下卡顿 | 低/低 | 复用 `LyricsOptionsActivity` 既有 `runBlocking` 范式；DataStore 读取为本地 IO，耗时可忽略 |
| R-4 | `AiProvider` 新增 `logoRes` 字段后，既有构造调用漏改导致编译错误 | 中/低 | 字段给默认值 `logoRes: Int = 0` 或逐条补；编译门禁（AC2/AC15）会拦 |
| R-5 | 清除确认框与既有 `clearApiKey` 逻辑重复/遗漏步骤 | 中/中 | 确认框只包一层，删除逻辑仍走既有 `clearApiKey()` 方法体，不复制实现 |
| R-6 | 模型页顶部标题区挤压搜索行空间，小屏显示异常 | 低/中 | 标题区高度固定（logo 24dp + 名称 + 虚线），搜索行下移；若空间不足，缩小 logo 至 20dp |
| R-7 | 新增 drawable 编码/BOM/换行不符合规范被 reviewer 记录 | 低/低 | AC19 断言拦截；写文件时统一 CRLF、UTF-8 无 BOM |

回滚（文件级还原，无数据库迁移、无依赖残留）：

1. 改动未提交：`git checkout -- app/android/app/src/main/java/com/gemform/qing/activity/AiIntegrationActivity.kt app/android/app/src/main/java/com/gemform/qing/activity/AiModelSelectActivity.kt app/android/app/src/main/java/com/gemform/qing/adapter/AiProviderAdapter.kt app/android/app/src/main/java/com/gemform/qing/util/ai/AiProviderRegistry.kt app/android/app/src/main/java/com/gemform/qing/util/ai/AiSelectionStore.kt app/android/app/src/main/res/layout/activity_ai_integration.xml app/android/app/src/main/res/layout/activity_ai_model_select.xml app/android/app/src/main/res/layout/item_ai_provider.xml app/android/app/src/main/res/values/strings.xml app/android/app/src/main/res/values-en/strings.xml app/android/app/src/main/res/raw/manual.md app/android/app/src/main/res/raw-en/manual.md`，并删除新增的 `ic_ai_logo_*.xml`、`bg_ai_dash_divider.xml`。
2. 改动已提交：`git revert <commit>`，或 `git checkout <变更前commit> -- <上述路径>`。
3. 还原后在 `app/android` 重新 `gradle app:assembleDebug` 确认构建恢复。
4. 开关状态键 `ai_enabled` 会留在 `ai_settings` DataStore 中，不影响功能（默认 true 回退）；如需彻底清理，卸载重装应用即可。

## 外部参考

- 无外部 wiki/MCP 参考。logo 方案为 planner 基于项目规范（`specs/code/android-kotlin.md` §6「drawable 命名 `ic_*`」、AGENTS.md「不引入其他中间件」）与用户「最好能生成或搜索到」的表述给出的选型建议，已作为 A-1/A-2 假设记录，待用户确认。
