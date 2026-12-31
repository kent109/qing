# AGENTS.md

## 项目技术栈

- qing项目，中文名 `轻籁`，目录严格分开：后端 `app/backend`，前端 `app/frontend`，移动端 `app/android`。
- 后端：Spring Boot 4.1.2 + Java 25，Maven 3.9.16，包名 `com.gemform.qing`，artifactId `qing`，端口 8080。架构为`spring-boot-starter-webmvc` + `spring-boot-starter-data-jpa` + PostgreSQL 驱动。
- 前端：Vue 3.5 + TypeScript + Vite 7，pnpm 管理，不引入 UI 组件库，样式手写。
- 移动端：Kotlin Android 工程（Gradle），包名 `com.gemform.qing`，模块 `:app`；Windows 下直接用 `gradle` 命令，不用 `./gradlew`。
- 数据库只配 PostgreSQL（本机 5432），库名 `qing`，密码只从 `POSTGRES_PASSWORD` 环境变量读取，不写进仓库。不引入其他中间件。

## 启动应用

```powershell
# 后端（app/backend）
mvn clean package -DskipTests
java -jar target/qing-0.0.1-SNAPSHOT.jar

# 前端（app/frontend）
pnpm install
pnpm dev

# 移动端（app/android）
gradle :app:assembleRelease
```

- 前端 http://localhost:5173，`/api` 由 Vite 代理到 http://localhost:8080。
- 后端接口：`GET /api/hello`，返回 `message` / `database` / `timestamp`。

## 注意事项

- Hibernate 只建表不建库，首次需手动 `CREATE DATABASE qing`。库不存在时 Hikari 启动即失败。
- 启动后端前确认 `POSTGRES_PASSWORD` 已注入当前进程；缺失时占位符不会被解析，会直接以认证失败告终。密码值放根目录 `local.properties`（不入库），启动前注入：`$env:POSTGRES_PASSWORD = (((Get-Content local.properties) | Where-Object { $_ -match '^\s*POSTGRES_PASSWORD\s*=' }) -replace '^\s*POSTGRES_PASSWORD\s*=\s*','').Trim()`。
- pnpm 12 默认拦截依赖构建脚本，esbuild 需要放行。放行记录在 `app/frontend/pnpm-workspace.yaml` 的 `allowBuilds`，不要删。
- 常驻服务验证时放后台启动，用带短超时的 HTTP 请求确认，不要在前台阻塞等待。
- opencode 主流程模型固定 GLM-4.7-flash：LongCat 在长上下文下会把 tool call 退化成纯文本输出（教训见 `specs/LESSONS.md` opencode-first-run 节）；出现退化回合不要在原会话"继续"，开新会话重发。
- 需要用户决策时用**纯文本提问**，禁用 question 交互工具（跨版本答案事件丢失且无超时兜底）。
- 派发子 Agent 一律前台等待（task-gate 插件已强制 `background=false`）；判读文件/门禁状态以脚本退出码为准，不凭肉眼比对文件内容。
- 向 opencode 发续跑/恢复指令时，**必须列全剩余阶段的完整清单**（尤其 `deliver.py --preview` 与人工测试 + `manual_gate.py` 登记）：模型按指令字面执行，指令漏写的阶段不会自动补做；finalize 的 REQUIRED_GATES 会硬拦未登记的 manualGate，但 preview 提示是提示词级，漏写就没有。
- opencode 报 `Portable shell scanner cannot analyze command: invalid-structure` 时，说明命令含扫描器无法静态解析的结构（数组、嵌套引号、复合管道），**该形式永远不会被执行**：改用最简形式（如 `python .harness/scripts/xxx.py` 或单条无管道命令），同一形态最多重试 2 次，仍失败换用 harness 脚本或向用户上报，禁止无限重试。
- 多 worktree 并行开发时，第二个及以后的实例设 `HARNESS_PORT_OFFSET`（如 1000）：service 部署端口 = deploy_targets.json 的 `port` + 偏移。共享同一 PostgreSQL 与 8080 的外部集成需自行错开；前端 Vite proxy 仍指向 8080，并行时需按偏移调整其目标。

## .harness 目录说明

```
.harness/
├── agents/            角色契约（planner/coder/reviewer/verifier），定义职责、权限边界、输出纪律
├── skills/            按需加载的多步工作流（requirement-writing、bug-analysis）
├── specs/             稳定规范，人和 Agent 共读（CODE_SPEC / TEST_SPEC / REVIEW_SPEC / REQUEST_CLARIFY / ADAPTER_SPEC
├── policies/          程序化规则，补充收紧原生 permission（branch_guard.md，配置在 configs/branch_guard_config.json）
├── sandbox/           沙箱控制平面（policy.json：可写路径、网络白名单、二进制黑名单）
├── configs/           机器可读配置中心（code_metrics / doc_rules / build_stages / test_stages / deploy_targets / sandbox / branch_guard_config / archive）
├── scripts/           确定性执行脚本，全部以退出码驱动
│   ├── sandbox_run.py        Docker 沙箱执行入口
│   ├── untrusted_wrap.py     外部不可信内容包装（防提示注入；仅脚本侧反馈文件证据使用，Agent 不手动调用）
│   ├── validate_doc.py       需求/修复文档门禁
│   ├── plan_gate.py          计划门禁执行器（消费 validate_doc 退出码，驱动 planGate 转换）
│   ├── review_gate.py        审查门禁（mechanical：范围/格式/堆积/模式/栈规则 + finalize）
│   ├── test_gate.py          变更范围感知的测试门禁
│   ├── build_debug.py        变更范围感知打包执行器（按 diff 命中 sourceRoots 选栈，--all 全量 / --dry-run 预览）
│   ├── finalize_task.py      归档入口（四态 + 证据校验）
│   ├── manual_gate.py        人工本地测试门禁登记（approve/reject）
│   ├── approve_cmd.py        pre_tool ask 级命令白名单批准登记
│   ├── git_commit_push.py    安全 commit + push（白名单暂存：只提交 sentinel.changedFiles + 任务流程产物，白名单外文件 fail-closed 拒绝）
│   ├── deploy_gate.py        按技术栈拆分部署
│   ├── deliver.py            交付编排（preview：仅部署；全量：finalize → commit/push → deploy）
│   ├── quick_mode.py         quick 直改通道开关（--status/--on --confirm/--preview/--off，无 TTL，显式复位）
│   ├── archive.py            交付物归档与保留策略清理（超量/超龄归档转 _archive_evicted 备份，--restore 可拉回）
│   ├── query_db.py           只读数据库查询入口（SELECT 白名单+限行+超时，配置 configs/db.json，密码走 local.properties 的 DB_PASSWORD）
│   ├── metrics_report.py     指标汇聚器（只读聚合审计/sentinel/_archive/opencode.db → logs/metrics/）
│   ├── verify_agents.py      角色注册生效验证（起临时 serve 查 API，逐角色打印，日志 → logs/verify_agents.log）
│   └── check_metrics.py      度量实现（被 hooks/post_edit.py 调用）
├── hooks/             生命周期拦截逻辑的 Python 实现
│   ├── pre_tool.py           shell 命令准入规则引擎（分支保护、注入检测、denyWrite）
│   ├── post_edit.py          编辑后代码度量门禁
│   └── post_task.py          coding 收尾（文档复核 + 打包 + 状态更新）
├── sessions/          会话级状态与瞬态反馈
│   ├── sentinel-state.json   门禁状态机唯一事实来源
│   ├── quick-mode.flag       quick 模式开关（存在即生效，无 TTL；交付/放弃后 --off 删除）
│   ├── current_state.md      人读的轻量导航（post_task 和 finalize_task 重写）
│   ├── pending_*.md          各门禁失败反馈（review/test/build/deploy），修复后自动清除
│   └── lessons_draft.md      教训草稿（人工测试通过后主 Agent 提炼，finalize 归档并累积到 specs/LESSONS.md）
├── deliverables/      在途任务产出物（features/、bugfixes/），命名 FEAT|BUG-YYYYMMDD-NN-<slug>.md
├── _archive/          已完成任务的归档（文档 + 门禁结果 + manifest.json + lessons.md），保留策略见 configs/archive.json（maxArchives=200）
├── _archive_evicted/  保留策略淘汰的归档备份（首次淘汰时才创建，.gitignore 忽略，不入库；archive.py --restore <taskId> 可拉回）
├── logs/              运行时日志，不入库
└── build-artifacts/   构建产物（JAR/APK/dist），不入库，由 build_debug 产出、deploy_gate 消费

约定：taskId == deliverables 下文件名去掉 .md 后缀。所有拼路径的脚本依赖这一约定，不要单独解析文件名。
```

## 项目 Harness 导航

### 模式判定（每次开发任务开工前必做）
- 开工前先运行 `python .harness/scripts/quick_mode.py --status`（exit 0=quick 模式生效中，1=标准模式）：
  - 未开启 → 一律按下方标准 harness 流程（规划→确认→派发 coder→review/test/build→人工测试→归档交付）。
  - 已开启 → 按「quick 模式（直改通道）」执行，跳过需求文档 / plan_gate / 派发 coder / reviewer / verifier / 门禁 / 归档四态；仅保留下列纪律。若用户本次未表达 quick 意图，先向用户确认是延续 quick 还是复位（`--off`）。
- **用户口头说"本次不要走 harness 流程 / 直接改 / 用 quick 模式"时**：
  1. 不得直接改代码：先向用户复述将跳过项（需求文档、plan_gate、派发 coder、review/test 门禁、归档）与保留项（改完必须打包部署供人工验证、验证通过前不得提交、结束后复位），**等待用户明确确认**（纯文本提问；Trae/CodeBuddy 等 IDE 无机械弹窗能力，确认在对话内完成）；
  2. 用户确认后执行 `python .harness/scripts/quick_mode.py --on --confirm --note "<原因>"`（不带 `--confirm` 脚本会拒绝）；
  3. 期间主会话可直接编辑 `app/**`（opencode pre-tool-gate 识别 flag 放行；其他 IDE 本来无钩子），不建需求文档、不跑 review/test/build/plan 门禁；
  4. 改完运行 `python .harness/scripts/quick_mode.py --preview`：自动 `build_debug.py` 栈感知打包 + `deploy_gate.py --env debug` 部署，供用户人工验证；
  5. **用户明确验证通过前禁止 commit/push**；用户验过并回复通过后，**由 Agent 执行提交**（用户无需手敲 git）：执行 `python .harness/scripts/git_commit_push.py --message "<type>: <说明>" --files <明确文件清单> --verified`（quick 模式走的显式清单而非 sentinel 白名单；**不要直接跑裸 `git add`/`commit`/`push`**——未豁免命令会进 Docker 沙箱，在 Windows 无 docker 模块时返回 9009）；
  6. 收尾时（提交完成或放弃任务）**由 Agent 执行** `python .harness/scripts/quick_mode.py --off` 复位——IDE 不会自动重置，也无需用户手动敲命令。flag 无 TTL：中断后保留（不入库不脏工作区），恢复后可继续；若 Agent 漏掉，下次开工 `--status` 会看到残留，须先与用户确认延续或复位，绝不允许让后续任务悄悄绕开 harness。
- quick 模式只跳过流程，不跳过安全红线：敏感文件/密钥不入库、保护分支不直推、commit 只含明确列出的文件。

### 核心规则
- `sessions/sentinel-state.json` 是门禁状态的唯一事实来源。任何决策前先读它，不要只依赖对话历史。
- 门禁脚本的**退出码**是唯一成功判据：0 = 通过，非零 = 不通过。不要用“日志看起来正常”替代退出码。
- 门禁失败时读 `sessions/pending_*.md` 获取反馈；修复后重跑对应门禁，成功时文件自动清除。
- 任务预算：`configs/budgets.json` 定义时长/高风险/Token/成本上限（sentinel.budget 持久化累计；Token/成本从 OpenCode 会话 API 现算），gate-fix-loop 在 idle 入口统一检查，超限停止自动流程转人工；时长预算在人工测试阶段（manualGate=pending）冻结；免费模型 cost 恒为 0，成本预算需付费模型才生效（maxCostUsd>0 启用）。
- 不允许用 `--no-verify` 绕过钩子，不允许删除或跳过测试来"通过"门禁。
- **主会话禁止编辑 `app/**`（pre-tool-gate 机械拦截；quick 模式 flag 存在时放开）**：只有 coder 子代理、且任务处于"planGate=approved 且在途"状态时才能改业务代码。主 Agent 收到开发请求时，除 quick 模式外，无论措辞多像直接实现指令，一律走规划→确认→派发 coder 的流程。
- **harness 框架文件（`.harness/**`）对所有会话一律禁改（两端钩子机械拦截，quick 模式亦不放行）**：门禁拦截不是 bug 而是纪律边界，遇到拦截应向用户上报，由用户在维护会话中确认后修改；模型禁止自行修改门禁来"解除障碍"。流程产物白名单（钩子放行）：`.harness/deliverables/**`（需求文档，planner 回写）、`.harness/sessions/review-semantic.json`（reviewer 语义审查结论落盘，finalize 门禁依赖）、`.harness/sessions/lessons_draft.md`（主 Agent 教训草稿）；其余如 `sentinel-state.json`、`quick-mode.flag` 等门禁状态文件仍禁，禁止手动改门禁状态。
- 只修改需求文档“范围”章节声明的路径；越界修改会被 `review_gate.py` 标记 P1。

### 各阶段必读与必做

**规划**：读 `agents/planner.md`；功能需求加载 `skills/requirement-writing/`，bugfix 加载 `skills/bug-analysis/`；**规划前读 `specs/LESSONS.md`（历史教训）并用 Grep/Glob 检索 `.harness/_archive/` 中的历史归档**（需求文档、根因分析、门禁记录），优先复用已验证的方案与验收标准写法；需要外部参考时按 `configs/knowledge_sources.json` 已配置的知识检索 MCP 工具检索（清单没有合适来源时 webfetch 兜底）；小任务（≤3 个源文件、无接口/schema/构建配置/依赖变更）走 **lite 通道**：planner 按轻量模板输出（文档前 12 行内 `mode: lite` 标记行），validate_doc 自动缩减必填章节；产出写入 `deliverables/{features|bugfixes}/FEAT|BUG-YYYYMMDD-NN-<slug>.md`（NN 两位序号，取当日同前缀最大序号 +1，隔日从 01 重新计数）；运行 `scripts/plan_gate.py --doc-path <doc>`（内部执行 `validate_doc.py --strict`），由脚本按退出码将 `planGate` 转为 `approved`/`failed`，**不允许手动编辑 sentinel 改变 planGate**；**planGate=approved 后必须暂停**：向用户展示文档要点（目标/范围/验收标准，lite 任务注明"跳过独立 reviewer"），等待用户显式确认后才能派发 coder，不允许自动进入编码阶段。需求文档的产出与修订一律**整节回写**（planner 工作原则 10）：先定稿整节再单次 edit 替换，禁止逐句碎片编辑——单会话对同一文档的编辑次数预期 ≤ 章节数。

**编码**：读 `specs/CODE_SPEC.md`；每次编辑后 `post_edit.py` 会机械检查度量，违规即阻断；shell 命令经沙箱执行，`pre_tool.py` 返回 `deny` 时不要换写法绕过，作为阻塞点上报。

**审查**：先跑 `scripts/review_gate.py --phase mechanical`（含 FMT-CHECK 各栈格式化检查与 CLASS-BLOAT 既有文件净增拦截），通过后由 `reviewer` 做语义审查；`reviewGate == failed` 时读 `sessions/pending_review_failure.md`，由 `coder` 修复后重跑，循环上限由 `gate-fix-loop` 控制。**mechanical 通过后可与测试阶段并行**：在同一条消息里同时派发 `reviewer` 与 `verifier`（task-gate 已放行该并发对，其余组合仍禁止），两者都 passed 才进入打包。**lite 任务跳过独立 reviewer**：任务文档带 `mode: lite` 时，mechanical 通过后直接跑 `review_gate.py --phase finalize`（脚本自动识别 lite，无需 review-semantic.json），reviewGate 即 passed。

**测试**：读 `specs/TEST_SPEC.md`；由 `verifier` 执行 `scripts/test_gate.py`，按 `changeRoots` 自动选栈；`failed` 或 `not_run` 同等阻断，不允许静默跳过。

**打包**：执行 `hooks/post_task.py --task-id <ID> --doc-path <doc>`；退出码非零即失败。前置校验 `planGate=approved` 且 `testGate=passed`（pending/failed 均拒绝，测试必须先于打包）。`build_debug.py` 按本次 diff 命中各 stage `sourceRoots` 只构建受影响栈（无栈级命中回退全量，`--all` 强制全量），人工返工只改 Android 时不再重跑三栈。**调试实例锁产物（如 Windows 下 jar 被占用）无需人工处理**：build_debug 打包前会自动停止 deploy_gate 登记的调试实例，也可单独执行 `python .harness/scripts/stop_service.py`（白名单内，按 pid 文件精准停止）。编译错误由 `coder` 修复，环境类错误直接转人工。

**人工本地测试**：打包通过后执行 `scripts/deliver.py --task-id <ID> --preview`（本机 debug 部署，不归档不提交），请用户人工测试；结论经 `scripts/manual_gate.py --approve`（通过）或 `--reject --note "问题"`（不通过，写 `pending_manual_failure.md` 回 coder 修复）登记到 `manualGate`。**--reject 后必须先回写需求文档**：把用户指出的问题修订进文档对应章节（验收标准/范围），重跑 `plan_gate.py` 使修订获得批准，再派 coder 修复——pending 文件是瞬态反馈，文档才是验收标准的唯一事实来源，不回写则门禁校验的仍是旧标准。会话中用户对需求的补充、修正、新约束，同样由 planner 回写文档后再继续流程。

**归档与交付**：manualGate = approved 后、执行交付前，主 Agent 将本次任务教训提炼 1-3 条（症状→根因→规则，格式见 `specs/LESSONS.md`）写入 `.harness/sessions/lessons_draft.md`（可选但强烈推荐）；**LESSONS.md 容量纪律**：上限 50 条（finalize_task 固化时超限会 [WARN]）——提炼前若已达上限，先合并同类项/淘汰低频条目再交付（规划阶段全量读入的成本随条目线性增长；旧条目本质都在 `_archive/*/lessons.md` 可回溯，>50 条且合并扛不住时再考虑分域拆分或 DB+RAG）；四态就绪（review/test/build = passed 且 manualGate = approved）后执行 `scripts/deliver.py --task-id <ID> --env debug`，依次完成归档 → commit/push → debug 部署，失败即短路（finalize 会把 lessons_draft.md 累积到 `specs/LESSONS.md` 并随任务归档）。生产部署需手动 `--env production`，且 `sentinel.productionDeployApproved == true`。归档保留策略（`configs/archive.json`）：超量（>200）或超龄（>180 天）的旧归档不直接删除，由 `archive.py` 移入 `.harness/_archive_evicted/` 备份（gitignored，首次淘汰才创建）；需要时运行 `python .harness/scripts/archive.py --restore <taskId>` 拉回 `_archive/`。

**git 操作**：遵守 `policies/branch_guard.md` 的决策表；`git_commit_push.py` 会二次检查 git 仓库、remote、保护分支和敏感文件。**提交范围铁律**：无论标准流程还是 quick 模式，commit 只含 agent 本任务修改的文件（标准流程=sentinel.changedFiles+流程产物，quick=手动明确清单）；工作区中原有的非任务改动一律留在工作区，禁止顺手一起提交。

### 与插件的关系
`.opencode/plugins/` 负责“在什么时机调用门禁”：`gate-consumer` 拦截门禁脚本调用并消费退出码，`gate-fix-loop` 在会话 idle 时检测失败并注入修复循环，`state-injector` 在会话开始时注入 `current_state.md` 和 `sentinel` 关键字段。插件不替代脚本的业务判定——过/不过由 Python 脚本的退出码决定。
