# android-kotlin.md — 移动端编码规范（Kotlin + Android）

> 适用范围：`app/android/**`。除通用 Kotlin 惯例外，本文件沉淀了**本项目已验证的既有范式**——
> 写代码前先看同类文件（既有 Activity / 布局 / drawable），能复用必须复用。
> 标注【强制】的条目由 `review_gate.py` mechanical 阶段确定性检查；其余由 reviewer 语义审查参照执行。

## 0. 代码组织与包结构（新需求开工前必读）

本项目包结构按**类型 + 功能域**混合组织，既有顶层包（`com.gemform.qing` 下）：
`activity`（UI 壳）、`ui`（通用/页面子组件，如 ui/player）、`adapter`、`viewmodel`、`model`、
`repository` + `database`（数据访问）、`service`、`manager`、`playback` / `equalizer` / `widget`
（独立域）、`util`（工具，按域建子包：ai / cover / datastore / diag / event / lang / lyrics / sort / compat）。

- 【强制】新文件**先找既有包归属**：动手前 Glob 同类实现，放进同类文件所在的包；禁止把新类堆在根包。
- 【强制】创建**新包/新顶层目录**必须在需求文档"范围"章节声明——理由是明确的功能域（如 AI 能力 → `util/ai`），不允许"随手新建"。
- 归属判定顺序：独立子系统 → 顶层域包（先例 `playback`/`equalizer`）；工具能力 → `util/<域>` 子包（先例 `util/ai`）；UI 壳 → `activity/`；可复用视图 → `ui/`；数据访问 → `repository/`（持久化实体配套 `database/`）。
- 包名全小写单数、按功能域命名；一个包内的类职责同质，发现包内混杂两种职责时先与用户确认再重组。
- **拆分优先**：既有类净增有效行 >50 行（CLASS-BLOAT 拦截）或新增独立职责时，新建协作类/助手类（Activity 只做 UI 壳，逻辑下沉到 `util/` 域包或同功能域的独立类），原类只做接线。
- **格式化**：ktlint 为准（`app/android/.editorconfig`：android_studio 风格、max_line_length=120）；检查 `gradle app:ktlintCheck`（FMT-CHECK 只拦本次新增行的违规），修复按报告行号逐条修正新增行；**禁止整仓运行 `gradle app:ktlintFormat`**（会重排存量文件、产生与需求无关的大 diff）（CODE_SPEC §7）。

## 1. Kotlin 惯用

- `val` 优先于 `var`；不可变集合优先（`listOf` / `mapOf`）。
- 数据载体用 `data class`；有限状态用 `sealed class/interface`。
- 慎用 `!!` 非空断言：连续出现 2 处以上说明空安全建模有问题，改用 `?.let` / `?:` / 提前校验。
- 不写无用的 `toString()` / `getter`；用 Kotlin 属性语法。

## 2. 并发与异步

- 【强制】禁止 `GlobalScope`（CONCURRENCY-GLOBAL-SCOPE）：协程一律用 `viewModelScope` / `lifecycleScope`，或自定义 `CoroutineScope`。
- 【强制】禁止裸 `Thread(...)` / `Executors.newXxx`（CONCURRENCY-BARE-THREAD / CONCURRENCY-EXECUTORS，JVM 通用）；异步用协程。
- 主线程禁止网络请求与数据库 IO；挂起函数在 `Dispatchers.IO` 上执行重操作。
- `runBlocking` 只允许出现在测试代码，生产代码禁用。

## 3. 生命周期与内存

- 不持有静态 `Context` / `Activity` 引用（内存泄漏）。
- 观察 LiveData/Flow 用生命周期感知方式（`repeatOnLifecycle` / `observe`）。
- `onDestroy` 释放的协程/监听器/回调必须对应释放。

## 4. 数据与持久化

- 偏好存储用 DataStore，遵循项目既有 `QingDataStores.kt` 顶层委托模式；不新建 SharedPreferences 写法。
- 数据库用 Room；新增表/DAO 必须在需求文档"数据模型变更"章节声明。
- 网络请求遵循既有范式：`OkHttp` 异步 `Callback` + `runOnUiThread` / `Handler(mainLooper).post`（参考 `util/UpdateHelper.kt`、`util/FeedbackHelper.kt`）；新增统一封装优先扩展 `util/ai/` 下既有模式。

## 5. 页面与组件范式（本项目既有，必须先看邻居）

- 列表选择页：卡片 + 单选对钩 + 静态回调回传（参考 `GenreSelectActivity` / `LanguageChooseActivity`）。
- 底部弹窗：`BottomSheetDialog` + `R.style.BottomSheetDialogTheme`（参考 `AlbumInfoDialog`）。
- 顶部搜索：`androidx.appcompat.widget.SearchView` + `@style/searchStyle`（参考 `activity_main.xml`）。
- 设置项：`SettingItem` + `item_setting.xml`，图标背景色复用既有 `bg_setting_icon_1..14`，不新增第 15 色。

## 6. 资源命名与多语言（本项目硬约定）

- 布局：`activity_*` / `fragment_*` / `dialog_*` / `item_*`；drawable：`ic_*`（图标）/ `bg_*`（背景）。
- 字符串资源一律进 `values/strings.xml` 并带业务前缀（如 `ai_` / `title_`）；**必须同步补充 `values-en/strings.xml`**（中英 key 集合一致），漏译会被验收断言拦下。
- 新增文件统一 UTF-8 **无 BOM**、**CRLF** 换行（与全仓既有文件一致；BOM/编码问题曾被 reviewer 记录为生成痕迹）。

## 7. 通用（总纲重申）

- 禁 `Log.d/System.out` 调试残留进提交（DEBUG-OUTPUT 已拦）。
- 禁硬编码密钥/URL 凭证；敏感值进 `local.properties`（不入库）并通过 BuildConfig 注入。
