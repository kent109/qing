# adapter_spec — 智能体适配层契约

harness 的分层铁律：**业务判断与状态机在 Python 策略层，工具特有交互在适配层**。
更换智能体工具（opencode → Claude Code / Cursor / 其他）时，只允许重写适配层，
策略层脚本、配置、规范、状态机一律不动。

## 适配层允许做的事（穷举，禁止扩展）

适配层插件只承担五类职责，全部是"拦截 → 调 Python → 按退出码/文件路由"：

| # | 职责 | 当前实现 | 调用的策略层入口 |
|---|---|---|---|
| 1 | 命令准入与改写 | pre-tool-gate（危险模式检查）、sandbox-bridge（沙箱改写）、gate-consumer（门禁脚本同步执行）、task-gate（参数补全） | `hooks/pre_tool.py`（退出码 0/1/2 = allow/deny/ask）、`scripts/sandbox_run.py` |
| 2 | 编辑度量 | metrics-gate | `hooks/post_edit.py` |
| 3 | 修复循环编排 | gate-fix-loop | 读 `sessions/sentinel-state.json` + `sessions/pending_*.md`，写经 `scripts/sentinel_set.py`（CAS/字段更新） |
| 4 | 状态注入 | state-injector | 读 `sessions/current_state.md` + sentinel 摘要 |
| 5 | 不可信输出包装 | untrusted-wrapper | `scripts/untrusted_wrap.py` |

## 禁止事项

1. **禁止业务判定**：门禁过/不过由 Python 脚本退出码决定；适配层只做状态路由
   （读 sentinel 字段分发提示），不得实现"这个失败该不该重试"之类的业务逻辑。
   允许的例外：轮数上限（maxRounds）、预算熔断（分支 0）、去重窗口这类**机制性护栏**。
2. **禁止直写 sentinel-state.json**：所有写操作经 `sentinel.py`（锁内原子写）或
   `sentinel_set.py`（CAS）委托——插件进程无法共享 Python 文件锁。
3. **禁止绕过退出码**：不解析脚本 stdout 里的成功字样作为判据，只认退出码。
4. **禁止在适配层积累业务知识**：门禁语义、验收标准、角色契约只存在于
   specs/ 与 agents/，适配层提示词只做"路由与指引"。

## 状态路由表（修复循环的唯一分发依据）

适配层在会话 idle 时按以下顺序检查 sentinel（分支 0 优先）：

1. **预算超限**（时长/高风险/Token/成本，`configs/budgets.json`）→ 单次通知转人工，
   写 `budgetNotifiedAt` 防重复
2. **有 failed 门禁 + 对应 pending_*.md 存在** → 注入修复提示，轮数 ≤
   GATE_CONFIG[gate].maxRounds；buildGate 环境类失败直接转人工
3. **三绿 + manualGate=pending** → 注入 preview 部署提示
   （`previewHintAt` CAS 去重，30 分钟窗口）
4. **四态就绪（manualGate=approved）** → 注入 deliver 编排提示
   （`finalizeRequestedAt` CAS 去重，5 分钟窗口）
5. **status=completed** → 静默

## 迁移映射（更换智能体工具时的对照）

| 适配层机制 | opencode | Claude Code | 备注 |
|---|---|---|---|
| 命令前置拦截 | tool.execute.before + permission | PreToolUse hook（支持 deny/ask） | 职责 1 |
| 编辑后钩子 | tool.execute.after | PostToolUse hook | 职责 2 |
| idle 修复循环 | session.idle + session.prompt 注入 | Stop hook（可阻断并回灌上下文） | 职责 3，语义需按工具重设计 |
| 状态注入 | system 消息改写 | SessionStart hook（additionalContext） | 职责 4 |
| 子 Agent 派生 | task 工具 + agents/*.md | Task agents（CLAUDE.md/角色文件） | 角色契约本身可移植 |

## 已知耦合点清单（迁移时必须处理）

1. **injectPrompt**：修复循环的提示注入 API（`client.session.prompt`）是 opencode 专有
2. **提示词中的工具措辞**：agents/*.md 与插件提示里的 "task 工具"、"子 Agent" 等措辞
   隐含 opencode 的编排机制（agents/*.md 仅 1 处，成本极低）
3. **metrics_report.py 的 opencode.db**：Token 用量数据源
   （`OPENCODE_DB`，缺库优雅降级），换工具需替换数据源

## 新增适配层代码的检查清单

- [ ] 只做拦截/路由，无业务判断（允许机制性护栏）
- [ ] sentinel 写操作全部经 sentinel.py / sentinel_set.py
- [ ] 消费退出码而非 stdout 文本
- [ ] 新提示词不含门禁业务语义，只含路由指引与文件指针
- [ ] 大输出遵循"落盘 + 指针"模式（全文进 pending_*.md，提示只带 slice 与文件路径）
