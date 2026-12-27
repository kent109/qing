# LESSONS — 历史教训库

格式：每条教训三段式（症状 → 根因 → 规则），由 finalize_task.py 在任务归档时
从 `sessions/lessons_draft.md` 自动累积，planner 规划前必读本文件。

---

## seed-harness — 2026-12-09 — harness 开发过程种子教训

### 测试隔离：HARNESS_SENTINEL 进程内与子进程都要设

- **症状**：跑测试脚本后真实 sentinel-state.json 被污染（多了测试写入的字段）。
- **根因**：测试只给子进程传了 `HARNESS_SENTINEL` 环境变量，进程内直接调用
  sentinel 模块的代码仍写真实路径。
- **规则**：任何涉及 sentinel 的测试，`os.environ["HARNESS_SENTINEL"]` 与子进程
  env **两处都要设**；测试后 `git status` 检查 sessions/ 是否被污染。

### Windows：subprocess 不解析 .cmd 批处理

- **症状**：`subprocess.run(["mvn", ...])` 在 Windows 报 WinError 2。
- **根因**：CreateProcess 不做 `.cmd/.bat` 扩展名解析，`mvn` 实际是 `mvn.CMD`。
- **规则**：跨平台命令一律经 `build_debug.py` 的 `resolve_cmd()` 适配
  （win32 下 `./gradlew` → gradlew.bat、`mvn/pnpm/gradle` → shutil.which 全路径），
  配置文件里不再写 cmdWindows 双轨字段。

### 构建工具选项串台：Maven 命令混入 Gradle 选项

- **症状**：backend 测试门禁 `mvn test` 失败，exit 非零，误诊为版本/依赖问题。
- **根因**：`test_stages.json` 的 backend 命令含 `--no-daemon`——这是 Gradle 选项，
  Maven 3.x/4.x 均无此参数（也无 daemon 概念），mvn 直接解析报错。
- **规则**：`--no-daemon` 只允许出现在 gradlew 命令中；为 mvn 写命令时逐项核对
  参数归属（mvn 的等价物是 `-o`/`-llr` 等，构建优化通常不需要）；
  门禁配置中的每条命令都应在目标工具上实际试跑过再入库。

### Windows：subprocess text=True 必须显式 encoding

- **症状**：`build_debug.py` 打包阶段崩溃——Maven 输出含中文（git commit message）
  时 UnicodeDecodeError。
- **根因**：`subprocess.run(text=True)` 未指定 encoding，Windows 默认按 GBK 解码
  子进程的 UTF-8 输出；全 harness 11 个脚本 18 处同模式，属于系统性隐患。
- **规则**：所有 `subprocess.run(pipes, text=True)` 一律补
  `encoding="utf-8", errors="replace"`（replace 保证日志噪音不炸门禁）；
  新增脚本 code review 时核查此项。

### Python 3.12：Windows os.kill 错误被包装为 SystemError

- **症状**：deploy_gate.py 探活 `os.kill(pid, 0)` 崩溃，`except OSError` 接不住。
- **根因**：CPython 3.12 起 Windows 上 os.kill 的部分错误以 SystemError 包装抛出
  （"returned a result with an exception set"），原注释记载的 OSError(WinError 87)
  行为已变，catch 范围失效。
- **规则**：Windows 上所有 os.kill 调用（探活、SIGTERM、SIGKILL）统一按
  `(OSError, SystemError)` 兜底；升级 CPython 版本后需复查平台相关异常类型。

### opencode 2.x 插件契约

- **症状**：8 个插件全部加载失败（"Plugin export is not a function"）。
- **根因**：opencode 2.x 要求 default 导出为 `{ id, setup }` 对象，v1 裸函数导出
  不再被接受。
- **规则**：适配层插件导出一律 `{ id: "<name>", setup: <函数> }`；改动插件后用
  `opencode serve` 起服务查日志确认加载成功。

### 排障：先查进程存活，再信日志结论

- **症状**：claude-mem 加载失败的弹窗"删了还弹"。
- **根因**：修复前的旧 opencode 进程一直存活，内存中固化失败状态并反复热重载。
- **规则**：配置/插件类"改了不生效"问题，先 `Get-Process` 查残留进程杀掉重开，
  再验证；日志只反映磁盘状态，不反映运行中进程的内存状态。

### 角色注册：契约 frontmatter 是装饰，必须注册进工具自己的发现路径

- **症状**：`.harness/agents/*.md` 的 frontmatter（mode/permission/tools/model）
  全部未生效，四角色实际以通用子代理运行；`model: GLM-5.4` 注册后静默回退默认。
- **根因**：智能体工具只扫描自己的发现路径（opencode 是 opencode.json 的
  `agent` 键，`.opencode/agent/` 冷启动不扫描）；放在别处的契约文件只会被当作
  纯文本提示词读入，权限边界形同虚设。无效模型名不报错、静默丢弃。
- **规则**：换任何工具都要做"注册层对账"——用工具 API 核实每个角色真实注册
  （opencode：`GET /api/agent?location[directory]=<root>`，须带 location 参数）
  和模型名存在于 provider 列表；注册壳与契约分离，契约文件是唯一行为规范来源。
  ClaudeCode 同理：subagent 必须在 `.claude/agents/*.md`，写进 CLAUDE.md 的
  角色描述只是提示词。

---

## opencode-first-run — 2026-12-12 — opencode 首次实跑排障教训

### 权限规则求值顺序：last-match-wins

- **症状**：planner/主 Agent 写 `.harness/deliverables` 被拦；subagent 派发全部被拒，
  主 Agent 只能亲自规划；coder 尚未开工但按配置也必然被拦。
- **根因**：opencode 权限数组是**最后匹配的规则生效**（官方文档明确），
  而全部配置都是"具体 allow 在前、`**` 兜底 deny 在后"，allow 被兜底覆盖。
- **规则**：opencode.json 所有权限数组一律**宽规则在前、具体例外在后**
  （`edit ** deny` → 敏感目录 deny → 具体目录 allow）；
  `subagent *` deny 必须在四个角色 allow 之前。

### 模型退化：LongCat 长上下文下把 tool call 当文本输出

- **症状**：模型打印"历史内容记录：thinking/text/tool_use {...}"（自造的中文标签 +
  仿 JSON），回合就此结束；用户回复"继续"后复发（退化回合进入上下文自我强化）。
- **根因**：LongCat-2.5 在 harness 会话的长上下文（三份 spec + 多插件注入 + 大工具列表）
  下偶发退化成"叙述式输出"而非结构化 tool call；端点原生 function calling 单测正常，
  是长上下文稳定性问题；"继续"救不回来，因为先例已在上下文中。
- **规则**：主流程固定 GLM-4.7-flash（实测稳定）；出现退化回合后**不要在原会话继续**，
  开新会话重发；升级 opencode 版本可降低解析层风险。

### 后台派发子代理导致主会话 idle 停摆

- **症状**：主 Agent 说"已启动 planner 子代理在后台规划/我先等 planner 结果"后回合结束，
  子代理完成后无人唤醒，流程永久停在 idle；gate-fix-loop 也不注入（无失败门禁）。
- **根因**：opencode 2.3+ subagent 工具支持 `background: true`，模型自选后台模式；
  文档声称"子代理完成后通知父会话"，实测通知不可靠；主会话 idle 后没有任何机制续跑。
- **规则**：task-gate 插件在 `tool.execute.before` 强制改写 `background=false`
  （机制兜底，不依赖模型自觉）；AGENTS.md 核心规则同时声明前台派发。

### 交互组件不可靠时用纯文本提问

- **症状**：主 Agent 用 opencode 2.5 原生 question 工具提问，用户作答后无任何反应；
  DB 中 question 工具永远 `running`，答案未产生任何消息。
- **根因**：跨版本升级后交互组件（question 工具）的答案事件丢失，且无超时兜底。
- **规则**：AGENTS.md 约定需要用户决策时**用纯文本提问**，禁用 question 交互工具；
  遇到卡住的 question，先 Esc 中断再以普通消息回答。

### 竞态：误判子代理未落盘导致重复派发

- **症状**：主 Agent 读到旧版文档后认定"修订未落盘"，重复派发第二个 planner，
  两个子代理并行编辑同一文件。
- **根因**：后台派发下主 Agent 在子代理仍在工作时读取文件，读到中间态；
  加上 LongCat 前次中断留下的"修订可能未落盘"记忆。
- **规则**：判读文件状态以**门禁脚本输出为准**（validate_doc/plan_gate 的退出码），
  不凭肉眼比对；同一文档同一时间只允许一个 planner 持有（前台派发天然满足）。
  task-gate 插件机制兜底：强制前台派发（`background=false`）+ 并发拦截
  （同一时刻只允许一个子代理，活跃标记带 30 分钟陈旧豁免防中断卡死）。

---

## FEAT-20261212-0001-hello-git-commit — 2026-12-12

### Windows ??????subprocess ? print ???? UTF-8

- **??**?`build_debug.py` ????? `UnicodeDecodeError: 'gbk' codec can't decode byte 0x93`?Maven ????? git commit message??? `encoding="utf-8"` ??? `UnicodeEncodeError: 'gbk' codec can't encode character '?'`?? GBK ????? gradle ????????????? `failed`??? unknown????????
- **??**?Windows ? `subprocess.run(text=True)` ????? ANSI?GBK?????????`print(json.dumps(..., ensure_ascii=False))` ?????????GBK?????????Maven/Gradle???? UTF-8 ??? `?` ??????????
- **??**?harness ????? `subprocess.run(text=True)` ??? `encoding="utf-8", errors="replace"`?? stdout ?? JSON ?? `ensure_ascii=True`??????????? `sys.stdout.reconfigure(encoding="utf-8", errors="replace")`??????????????????????????????

### Maven 3.x ? `--no-daemon` ??

- **??**?`test_stages.json` ? backend ?? `mvn test --no-daemon` ???? `Unrecognized option: --no-daemon`?????????`test_gate.py` ? `failed`??? Maven 3.6.3 ? 3.9.16 ??????
- **??**?`--no-daemon` ? Maven 4 ????Maven 3.x?? 3.9.16?????`mvn` ? 3.x ??????????? harness ??????????
- **??**?Maven 3.x ???? `--no-daemon`????? daemon ???? `-B`?batch?? 3.x ?????????/?????? `mvn --help` ????????????????

### Spring Boot 4.x ?????? classpath ? git.properties

- **??**?`git-commit-id-maven-plugin` ??? `git.properties` ??? `target/classes`?? `application.yml` ? `${git.commit.id.abbrev:unknown}` ????? `unknown`?
- **??**?Spring Boot 4.1.2 ?????????? `application.*`??????? classpath ? `git.properties`???????
- **??**??? `git-commit-id-maven-plugin` ??? `application.yml` ???? `spring.config.import: "optional:classpath:git.properties"`?`optional:` ????? git ??????????????

### reviewer ? shell ? JSON ?? BOM ?????

- **??**?reviewer ? `edit` ??? `.harness/sessions/**` ????? shell ???? `review-semantic.json`?????? UTF-8 BOM ????? ANSI ???????`review_gate.py` ? `utf-8` ??? `Unexpected UTF-8 BOM`?finalize ???
- **??**?PowerShell `>` ?????????? ANSI ??????? BOM?Python ? `open(encoding="utf-8")` ??? BOM?
- **??**?`.harness/sessions/` ?? JSON ??????? Python?`io.open(..., encoding="utf-8", newline="
")`?? `write` ???????? shell ????`review_gate.py` ????? `utf-8-sig` ?? BOM?

---

## build-fraud — 2026-12-15 — 打包门禁物理层被穿透（旧包当新包）

### Windows 批处理文件被 subprocess 直接 spawn 会静默瞬退

- **症状**：build 日志 `[android] gradlew.bat :app:assembleDebug` 显示 `exit=0 duration=0.03s`、
  零输出——gradle 根本没执行，但门禁通过。
- **根因**：Windows 下 CreateProcess 直接 spawn .bat/.cmd 会瞬退（cmd /c 才是正解）；
  且 build_stages 违反了项目自己的约定（app/android/AGENTS.md 明确
  "Windows 用 gradle，不用 ./gradlew"，本机 gradlew.bat 配合空 JAVA_HOME 静默瞬退）。
- **规则**：build_debug.resolve_cmd 对 .bat/.cmd 一律 `cmd /c` 包装执行；
  构建命令遵循各子项目 AGENTS.md 的约定（android 用 `gradle app:assembleDebug`，
  无单元测试的栈用 `compileDebugKotlin` 做验证）。

### 打包/部署门禁必须校验产物新鲜度，不能只看退出码

- **症状**：三态全绿后让用户人工测试，装上的是旧 APK；build-artifacts 目录甚至为空。
- **根因**：android 部署 cmd 是 `["true"]`（空操作），"打包成功即部署成功"无物理动作；
  build_debug 只查产物存在性不查新鲜度，旧 APK 恰好存在即通过。
- **规则**：新鲜度的正确判据 = **产物 mtime >= 最新源码修改时间**
  （build_stages 的 sourceRoots vs 产物；deploy_gate 对配置 artifactGlob 的目标
  做同样校验，旧包拒绝部署）。既能拦"构建没跑"，又不误伤 UP-TO-DATE 缓存复用；
  有产物语义的部署必须有物理动作（归档到 build-artifacts）。

---

## FEAT-20261216-01-ai-integration-ui — 2026-12-17

# Lessons Draft — 2026-12-16（harness 维护轮，随下次任务 finalize 归档）

## opencode V1 插件钩子在 V2 被静默忽略：加载成功 ≠ 钩子生效

- **症状**：8 个插件全部"加载成功"（reconciliation 14 plugins 无报错），但 pre-tool 审计
  连续 5 天零增长、主会话越权 edit app/** 无人拦截、state-injector 无注入——全部门禁
  钩子从未运行，流程"看起来正常"全靠主会话模型自觉。
- **根因**：opencode V2 迁移指南明文 "V1 plugin implementations do not run in V2"。
  此前适配只改了导出形状（{ id, setup }），setup 返回的 V1 风格钩子表被 V2 静默忽略。
- **规则**：升级宿主工具后必须做**钩子链健康检查**（触发一次工具调用，核对审计日志/
  探针日志是否增长），不能以"插件加载无报错"替代。审计日志停更是门禁链死亡的唯一
  可见信号，建议 metrics_report 增加 audit 新鲜度检查。

## opencode 2.5.1 edit/shell 走 Code Mode，绕过 tool 钩子；权限评估层是唯一可靠拦截点

- **症状**：迁移 V2 API 后 read 的 tool.execute.before 正常触发，但 edit/write/shell
  完全不触发（探针实证）；主会话可编辑 app/**，还可用 shell 改文件绕过。
- **根因**：2.5.1 的写类工具经 Code Mode（模型写代码直调工具函数）执行，不走
  tool.execute.before；权限评估层（permission.evaluate）对一切工具必经，事件含
  agent/action/resources/effect 且可变。
- **规则**：工具层拦截（tool.execute.before）在 Code Mode 架构下只对部分工具有效，
  **写操作拦截必须放权限评估层**：evaluate 钩子内按 agent/action/resources 判定并
  改写 event.effect="deny"。bash 准入链（pre_tool.py）也应挂在这里而非工具钩子。
  顺带：shell 的权限 action 名是 "shell" 而非 "execute"（Code Mode 自身的评估
  未见触发，build 禁 execute 是防御性配置）。

## 插件进程 cwd ≠ 项目根：路径必须以 ctx.location.directory 为基准

- **症状**：post_edit.py 报 "can't open file 'C:\Users\Administrator\.harness\...'"。
- **根因**：opencode server 进程从主目录启动时，插件内 process.cwd() 是主目录；
  所有相对路径（.harness/...）与 spawnSync cwd 全部错位。
- **规则**：插件内一律 ROOT = ctx.location.directory，文件读取用 join(ROOT,...)，
  spawnSync 显式传 cwd: ROOT。另：Windows 下 spawnSync 必须加 windowsHide: true，
  否则每次调用闪现 cmd 窗口。

## 埋没的错误路径靠"激活"才暴露

- **症状**：metrics-gate 一直调用 .harness/scripts/post_edit.py，实际文件在 hooks/。
- **根因**：插件创建时写错路径，但 V1 时代钩子从未触发，错误被静默掩埋；V2 迁移
  钩子复活后立即暴露。
- **规则**：长期未执行的代码路径（门禁钩子、兜底分支）不能视为"正确"，恢复启用时
  按新代码做对账（路径、依赖、契约逐项核实）。

## 模型免费通道不适配 harness 的请求体量

- **症状**：opencode 官方网关免费额度一天耗尽、OpenRouter 免费档 50 次/天、
  GLM-4.7-flash 免费版持续排队（"该模型当前访问量过大"）。
- **根因**：harness 单任务全链 470+ 次请求（planner 220 轮 + coder 82 + ……），
  免费通道按请求计数/共享池限流，必然撞墙。
- **规则**：harness 长期运行必须使用官方直连付费 API（智谱/DeepSeek 等国内直连优先）；
  排队型错误（访问量过大）会被 session.retry 放大为重复叙述文本，误判为模型退化。

---

## FEAT-20261217-02-ai-generated-lyrics — 2026-12-17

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

---

## FEAT-20261218-01-ai-integration-ui-polish — 2026-12-18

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

---

## FEAT-20261218-02-ai-lrc-loading-anim — 2026-12-18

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

---

## BUG-20261218-01-ai-model-fetch-touch-block — 2026-12-18

# 教训草稿 — BUG-20261218-01-ai-model-fetch-touch-block

### 同类禁用缺陷排查时先全局检索 isEnabled 禁列表的存量实现

- **症状**：FEAT-20261218-02 修复「isEnabled 对 RecyclerView 滑动无效」教训并沉淀到 LESSONS.md 当天，用户即发现 AiModelSelectActivity「重新查询」loading 存在完全相同的缺陷——教训只修了当前任务触碰的页面，同范式的存量实现未同步。
- **根因**：`setBelowDashEnabled` 范式（isEnabled=false + alpha）曾被多个任务复制引用（AiModelSelectActivity / AiIntegrationActivity），教训沉淀时只按「本次任务范围」修复，没有对存量引用做一次全局 grep 排查。
- **规则**：沉淀「某机制无效」类教训后，立即用 Grep 全局检索该机制的其他使用点（如 `isEnabled = false` + RecyclerView 组合），同类缺陷随本次任务一并修复或显式登记为待办；否则同一教训会以新 bug 的形式在相邻页面再次付费。

---

## FEAT-20261227-01-lyrics-search-api — 2026-12-27

# 教训草稿 — FEAT-20261227-01-lyrics-search-api

## 预览部署会锁住构建产物，重新打包前必须先停实例

- **症状**：`post_task.py` 打包失败，`mvn clean` 报 `Failed to delete app/backend/target/qing-0.0.1-SNAPSHOT.jar: 另一个程序正在使用此文件`；主会话与 coder 都停不掉该 java 进程（`Stop-Process` 被沙箱路由进 Docker、`taskkill` 返回 9009）。
- **根因**：`deliver.py --preview` 以 `java -jar target/*.jar` 启动调试实例，Windows 下 JVM 持有 jar 写/删锁；而 `build_stages.json` 的后端命令是 `mvn clean package`，第一步就撞锁。`exemptPrefixes` 未包含进程终止命令，Agent 无法自停。
- **规则**：任何"部署过再改代码/配置重新打包"的场景，打包前先执行 `python .harness/scripts/stop_service.py`（按 pid 文件精准停止），并确认 `Get-Process` 查不到该 pid；不要指望 `mvn` 自己处理占用。

## 外部 HTTP 调用的超时默认值要用实测分布定，不能拍脑袋

- **症状**：接口偶发 503 `LYRIC_1102`，日志为 `ResourceAccessException`；同一 URL 有时 1s 成功、有时 30s 超时，被误判为"参数没传对"。
- **根因**：初值 `connect-timeout: 2s` / `read-timeout: 5s` 完全脱离实际——实测 lrclib 单次握手 0.5s~16.5s、响应体 83KB~482KB、端到端 0.5s~21s；改到 5s 后统计日志，7 次失败中 **4 次是 `HttpConnectTimeoutException`**（连接超时是主因，且失败很快，最容易被误读为参数问题）。
- **规则**：涉及第三方 HTTP 调用的超时，先跑 5~10 次真实请求测出"握手耗时"与"最大响应体传输耗时"分布，再分别定 connect/read 默认值；connect 依据握手分布，read 依据最大响应体；改完必须用日志按异常类型（connect vs read）复核，不能只看"成功率好像高了"。

## 必须由 Agent 落盘的门禁产物，要同步加入写保护白名单

- **症状**：`review_gate.py --phase finalize` 判 `semanticVerdict=fail`，实际 reviewer 已完成语义审查（verdict=pass），只是结论文件没写进去。
- **根因**：`reviewer` 契约要求写 `.harness/sessions/review-semantic.json`，但 `.harness/**` 对所有 Agent 一律禁改（pre-tool-gate 硬拦），主会话代写同样被拦；finalize 只认文件存在。
- **规则**：新增"Agent 必须产出并落盘到 `.harness/sessions/` 的制品"时，必须同一次改动里把它加入 pre-tool-gate 白名单（与 `lessons_draft.md` 同级）；否则该门禁在真实流程里永远过不去，只能靠人工代写。
