# /api/hello 数据库不可用时缺少结构化降级响应

taskId：`BUG-20261209-0001-hello-db-degraded`

## 澄清记录

- 需求理解确认：`GET /api/hello` 在数据库连接异常或查询失败时，当前把 `DataAccessException` 直接上抛并返回 HTTP `500` 错误页；本任务改为返回结构化 JSON（`message`/`timestamp` 语义不变，`database` 字段携带降级标记），范围限定单文件。
- 已确认信息（来源：需求方原话，缺陷事实已确认，无需再验证）：
  - 缺陷位置：`app/backend/src/main/java/com/gemform/qing/web/HelloController.java` 的 `hello()` 方法（L22-L29）。
  - 现象与预期行为见"问题现象"章节。
  - 范围约束：只允许修改上述单文件，不新增类、不改其他接口。
- 待澄清问题：无 P0/P2 遗留。唯一方案分叉（降级 HTTP 状态码取 `200` 还是 `503`）由需求方授权作为规划决策（决策 D1，理由见"修复方案"），已闭环。
- 历史归档检索：规划前已用 Grep 检索 `.harness/_archive/`（关键词 hello、api/hello、降级、degraded），无同类历史归档可复用。
- 生成者：planner；生成时间：2026-12-09（Asia/Shanghai）。

```json clarify-request
{
  "requestId": "CLARIFY-20261209-01",
  "status": "resolved",
  "understandingConfirmed": true,
  "questions": [
    {
      "id": "Q1",
      "priority": "P1",
      "title": "数据库不可用时 /api/hello 降级响应的 HTTP 状态码",
      "dimension": "acceptance-criteria",
      "options": ["200 + database=unavailable 降级标记", "503 + 错误体"],
      "recommended": "200 + database=unavailable 降级标记",
      "answered": true,
      "answer": "需求方授权规划决策；定为 200 + 降级标记，理由见修复方案决策 D1"
    }
  ],
  "defaultAssumptions": [],
  "blockedUntilAnswered": []
}
```

## 问题现象

**期望**：数据库连接异常或查询失败时，`GET /api/hello` 仍返回 HTTP `200` 与结构化 JSON：`message` 与 `timestamp` 语义不变，`database` 字段携带降级标记 `unavailable`。

**实际**：`DataAccessException` 直接上抛至 Spring MVC 默认异常处理，接口返回 HTTP `500` 与默认错误页（含堆栈信息），无结构化降级响应。

**复现路径**（修复前现象，可稳定重复）：

1. 对照场景：PostgreSQL 运行中，在 `app/backend` 启动后端（确认 `POSTGRES_PASSWORD` 已注入进程），执行 `curl -s -w "\n%{http_code}" http://localhost:8080/api/hello`，返回 `200`，`database` 为 `PostgreSQL <版本>`。
2. 保持后端运行，停止本机 PostgreSQL 服务（Windows 示例：`net stop postgresql-x64-17`，服务名以本机安装为准；或直接终止 postgres 进程）。
3. 再次执行步骤 1 的命令：返回 HTTP `500`，响应体为 Spring 默认错误响应（含异常堆栈痕迹），无 `message`/`database`/`timestamp` 结构化字段——即本缺陷现象。

**复现窗口说明**：`AGENTS.md` 指出库不可用时 Hikari 启动即失败，因此必须先启动后端、后停库；该复现与并发、时序无关，结果稳定。

**环境信息**：Spring Boot 4.1.2、Java 25、PostgreSQL 本机 5432、HikariCP 默认配置、Windows 本机开发环境。引入点判定：规划阶段不运行 shell，未做 git 取证；从实现现状看异常上抛路径自该接口实现起即存在，按"非回归、长期存在"记录，修复时无需追溯引入 commit。

## 根因分析

### 直接原因

`HelloController.hello()`（`app/backend/src/main/java/com/gemform/qing/web/HelloController.java` L22-L29）对 `jdbcTemplate.queryForObject(...)`（L23-L24）未做任何异常处理；数据库连接异常或查询失败时 `DataAccessException` 沿调用栈上抛，由 Spring MVC 默认异常处理转换为 HTTP `500` 错误页。

### 根本原因

接口定位与实现错误语义不一致：`/api/hello` 被项目约定为探针型接口（`AGENTS.md` 后端接口清单），"数据库版本展示"是附加信息而非强依赖；实现却将其视为强依赖，缺少"附加信息获取失败时降级输出"的错误处理约定。编码规范（`code_spec.md`）也未对"探针接口不得因依赖故障返回 500 堆栈页"作出约束，缺口由此保留。

### 逃逸原因

- `app/backend/src/test/` 当前无任何测试资产，`test_gate.py` 对后端栈判 `not_applicable`，异常路径从未被自动化覆盖。
- 既有验收只覆盖"数据库正常"的单一 happy path，未包含"依赖不可用"场景。
- 评审未把"异常上抛 → 500 堆栈页"列为接口检查项。

## 范围

- 允许修改的唯一文件：`app/backend/src/main/java/com/gemform/qing/web/HelloController.java`
- 非目标：不新增任何类（含测试类、配置类）；不修改其他 Java 文件、前端、移动端、构建脚本与依赖；不新增接口端点；不引入数据库迁移。

## 修复方案

改动文件：`app/backend/src/main/java/com/gemform/qing/web/HelloController.java`（唯一文件）。

改动逻辑：

1. `hello()` 内将 `jdbcTemplate.queryForObject(...)` 包入 `try/catch`，捕获类型为 `org.springframework.dao.DataAccessException`；非数据访问异常不走降级分支，仍按原有 `500` 路径暴露。
2. 正常路径返回体不变：`message` 为 `Hello from Qing`，`database` 为 `PostgreSQL ` + server_version，`timestamp` 为 `OffsetDateTime.now().toString()`。
3. 降级路径返回体：`message` 为 `Hello from Qing`，`database` 为 `unavailable`，`timestamp` 为 `OffsetDateTime.now().toString()`；HTTP 状态保持 `200`。
4. 降级分支用 SLF4J 记录一条 WARN 日志（在本类内新增 `private static final Logger` 字段，不新增类；slf4j 由 spring-boot-starter-logging 提供，无新依赖），内容包含异常类名与异常消息。
5. 不改动 `@RequestMapping("/api")`、`@GetMapping("/hello")`、方法签名与其他成员。

决策 D1 —— 降级 HTTP 状态取 `200` + 降级标记，而非 `503`，理由：

1. `/api/hello` 是本项目唯一的后端探针型接口：`200` + 标记可区分两类故障域——应用进程不可达（连接拒绝）与应用存活但数据库不可用（`200` 且 `database` 为 `unavailable`），便于前端与运维定位。
2. 保持既有成功契约（HTTP `200` + 三字段 JSON）不变，前端经 Vite 代理消费同一接口，零适配；`AGENTS.md` 记录的接口契约未定义 `503` 行为，引入它会扩大变更面。
3. 项目当前无负载均衡、K8s 探针等依赖 `503` 重试/摘除语义的消费方。若未来需要严格健康检查语义，另立任务新增独立端点（已列入非目标）。

决策 D2 —— 降级标记值取 `unavailable`（需求方示例值），为精确字符串，供脚本与前端匹配。

## 假设清单

无未验证假设。决策 D1、D2 为已采纳的显式规划决策，验收标准按其固化；复现操作中停止 PostgreSQL 服务的具体方式（服务名差异）只影响复现步骤，不影响任何验收断言。

## 验收标准

- AC1（数据库正常）：`curl -s -w "\n%{http_code}" http://localhost:8080/api/hello` 输出的末行等于 `200`，且响应体包含键 `message`（值 `Hello from Qing`）、键 `database`（值以 `PostgreSQL ` 开头）、键 `timestamp`（非空字符串）。
- AC2（数据库不可用）：按"问题现象→复现路径"步骤 2 使数据库不可用后，保持后端运行，执行 `curl -s -w "\n%{http_code}" http://localhost:8080/api/hello`，输出的末行等于 `200`，且响应体中 `database` 键值等于 `unavailable`，`message` 与 `timestamp` 键存在，`message` 值仍为 `Hello from Qing`。
- AC3（降级响应形态）：AC2 场景下执行 `curl -s -D - http://localhost:8080/api/hello`，断言响应头 `Content-Type` 包含 `application/json`，且响应体不包含 `DataAccessException`、`Whitelabel`、`<html` 中任一子串。
- AC4（字段集合一致）：AC1 与 AC2 两种场景下，响应 JSON 的键集合都等于 {`message`、`database`、`timestamp`}，无缺失、无新增。
- AC5（故障恢复）：恢复 PostgreSQL 服务（必要时重启后端）后，执行 `curl -s http://localhost:8080/api/hello`，断言 `database` 键值恢复为以 `PostgreSQL ` 开头，且 HTTP 状态码等于 `200`。

## 回归证据（交付时填写，本章先固定证据口径）

- 原始复现路径验证结果：重跑"问题现象→复现路径"步骤 1→2→3，修复后步骤 3 的输出满足 AC2 与 AC3，记录实际命令输出作为证据。
- 自动化测试：本次范围禁止新增测试文件（不新增类），且 `app/backend/src/test/` 当前无测试资产，`test_gate.py` 后端栈判定为 `not_applicable`（依据：testSources 为空）。按 `test_spec.md` 规则标记 `DATA-GAP`：降级路径暂无自动化回归覆盖，回归证据依赖 AC1–AC5 手动执行输出。建议后续任务补充 `HelloController` 单测（模拟 `JdbcTemplate` 抛出 `DataAccessException`，断言降级返回体）以解除 `DATA-GAP`。
- 关联路径检查：`HelloController` 仅暴露 `/api/hello` 一个端点，无其他接口受影响；前端成功契约未变，前端零改动。

## 回归风险与回滚方案

风险：

- R1 降级后数据库故障不再表现为 `500`，仅凭状态码监控数据库健康的脚本会失去信号 → 缓解：`unavailable` 为精确可检索标记；本接口当前无此类消费方。
- R2 捕获范围若写成 `Exception` 全量会掩盖编程缺陷 → 约束：只捕获 `org.springframework.dao.DataAccessException`（写入修复方案，语义审查对照）。
- R3 正常路径取值回归 → AC1/AC4 固定字段集合与取值；查询逻辑本身不动，仅外层包 `try/catch`。
- R4 降级不可追溯 → WARN 日志（含异常类名与消息）写入修复方案。

回滚（文件级还原）：

1. 改动未提交：`git checkout -- app/backend/src/main/java/com/gemform/qing/web/HelloController.java`，单文件还原。
2. 改动已提交：`git revert <commit>`（该 commit 仅含此单文件改动），或 `git checkout <修复前commit> -- app/backend/src/main/java/com/gemform/qing/web/HelloController.java`。
3. 还原后在 `app/backend` 重新 `mvn clean package -DskipTests` 并重启后端。无数据库迁移、无依赖与配置变更，以上即完整回滚。
