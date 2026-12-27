# REVIEW_SPEC — 代码审查规则与判定标准

## 职责边界

本规范定义 `reviewer` 和 `review_gate.py` 的审查规则。
**不包含测试执行规则**——测试由 `TEST_SPEC.md` 和 `test_gate.py` 负责。

## 机械规则（`review_gate.py --phase mechanical` 执行）

| 规则 ID | 检查内容 | 严重级别 | 判定方式 |
|---|---|---|---|
| `SCOPE-OUT-OF-BOUNDS` | 变更文件超出 `sentinel.scopeRoots` 声明的路径 | P1 | 路径前缀匹配（scopeRoots 由 `validate_doc.py` 从文档"范围"章节提取写入） |
| `SECURITY-CHECK-REMOVED` | diff **删除行**中含 `hasPermission(` / `authenticate(` / `authorize(` / `checkToken(` / `requireRole(` / `isAuthenticated(` / `@PreAuthorize(` | P0 | diff 行级匹配 |
| `DEBUG-OUTPUT` | 新增 `console.log` / `System.out.print` / `print(` / `debugger` | P1 | 行匹配 |
| `TODO-FIXME` | 新增 `TODO` / `FIXME` / `XXX` 且无关联 issue 编号 | P2 | 行匹配 |
| `EMPTY-CATCH` | 已变更文件中存在空 `catch` / `except` 块（含"只删除 catch 体"形成的空块） | P0 | 新文件内容扫描 |
| `EVAL-EXEC` | 新增 `eval(` / `exec(` | P0 | 行匹配 |
| `ANY-CAST`（TypeScript） | 新增 `as any` | P1 | 行匹配 |
| `CONCURRENCY-EXECUTORS`（java/kt） | 新增 `Executors.newXxx` 创建线程池 | P1 | 行匹配（仅对应后缀的新增行） |
| `CONCURRENCY-BARE-THREAD`（java/kt） | 新增裸 `new Thread(...)` / `Thread(...)` | P1 | 行匹配（仅对应后缀的新增行） |
| `CONCURRENCY-GLOBAL-SCOPE`（kt） | 新增 `GlobalScope` 引用 | P1 | 行匹配 |
| `CLASS-BLOAT` | 既有源文件本次净增有效行 > 阈值（`code_metrics.json` 的 `max_existing_file_added_lines`，默认 50），应拆新协作类/助手类 | P1 | diff 行统计（新增文件豁免） |
| `FMT-CHECK` | 变更文件未通过各栈格式化器：前端 Prettier / 后端 Spotless / Android ktlint（只拦本次新增行） | P1 | 运行 formatter 检查（配置见 `configs/format_stages.json`） |

机械规则命中 `P0` 或 `P1` → `mechanicalVerdict = fail`；仅 `P2` → `pass`（记录不阻断）。
mechanical 结果包含 `relevantSpecs` 字段：按变更文件推断的栈规范清单（`specs/code/*.md`），
reviewer 应读取对应栈规范作为语义审查依据。

## 语义规则（`reviewer` 执行）

| 规则 ID | 检查内容 | 严重级别 |
|---|---|---|
| `LOGIC-UNREACHABLE-BRANCH` | 不可达分支、恒真/恒假条件 | P0 |
| `REQUIREMENT-DEVIATION` | 实现偏离验收标准的核心行为 | P0 |
| `SILENT-FAILURE` | 吞异常且无日志/无回退 | P1 |
| `DESIGN-BOUNDARY` | 跨层依赖、模块职责越界 | P1 |
| `AI-SLOP-FABRICATION` | 注释/文档声称的行为与代码不符 | P1 |
| `AI-SLOP-NOISE` | 叙述性注释、过度防御性检查、占位符文本 | P2 |
| `DRY-VIOLATION` | 同一逻辑在多处重复且可合并 | P2 |
| `REINVENTED-LOGIC` | 重新实现了项目已有组件/工具/样式（需求文档“既有实现与复用”已列出或同目录有明显先例），且无理由说明 | P2 |
| `RESPONSIBILITY-BLOAT` | 新增职责被堆进既有类而未拆新协作类/助手类（机械 `CLASS-BLOAT` 未拦下的语义变体：拆散到多个既有类各加 <50 行、既有类已近 300 行仍继续堆） | P1（严重）/ P2（可优化） |
| `TEST-PAIRING` | 新增/修改的 Service 方法或 Controller 接口在 diff 中无对应新增测试；bugfix 无回归测试（豁免情形见 backend-java.md §8.1，需文档注明） | P1 |
| `API-SHELL-DRIFT` | 违反统一响应体规范（backend-java.md §3a）：接口裸返回 List/Entity/Map 而非 `ApiResultDTO<T>`；errCode 硬编码绕过 `ErrorCode` 枚举单一来源；系统类错误把异常详情（堆栈/SQL/内部路径）暴露给用户而非固定文案 | P1 |
| `CONTROLLER-THIN` | Controller 不薄：方法体出现业务分支/数据加工/事务边界/直接调用 Repository，而非"校验→调用→包装"；或参数校验手写 if 判空链绕过 `@Valid` + Bean Validation（backend-java.md §3a） | P1 |

语义规则命中 `P0` 或 `P1` → `semanticVerdict = fail`；仅 `P2` → `pass`。

## 最终判定

`reviewGate = passed` **当且仅当**：
- `mechanicalVerdict == pass` **且** `semanticVerdict == pass`

任一为 `fail` → `reviewGate = failed`，写入 `pending_review_failure.md`。
