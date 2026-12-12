# /api/hello 返回体增加 gitCommit 字段（构建期注入）

taskId：`FEAT-20261212-0001-hello-git-commit`

## 背景与目标

`GET /api/hello` 是项目唯一的后端探针型接口（`AGENTS.md` 后端接口清单），当前返回体含 `message` / `database` / `timestamp` 三个键，无法反映当前运行产物由哪个代码版本构建。运维与联调时需要一种无需登录仓库即可确认「线上/本机跑的是哪次提交」的手段。

目标：在 `/api/hello` 返回体中新增 `gitCommit` 字段，值为构建时读取的短 commit hash（7 位十六进制），使接口调用方能直接读到产物对应的代码版本。该值在构建期一次性读取并固化进产物，运行时不执行任何 git 命令。

## 范围

本次变更允许触碰的路径前缀（`review_gate.py` 按此做 SCOPE-OUT-OF-BOUNDS 前缀匹配）：

- `app/backend/pom.xml` — 新增 `git-commit-id-maven-plugin`，构建期生成 `git.properties`
- `app/backend/src/main/java/com/gemform/qing/web/HelloController.java` — 返回体新增 `gitCommit` 键
- `app/backend/src/main/resources/application.yml` — 新增 `qing.git.commit` 配置项，绑定 `git.properties` 中的 `git.commit.id.abbrev`
- `app/backend/src/test/java/com/gemform/qing/web/HelloControllerTest.java` — 新增单元测试（新增测试资产后 `test_gate.py` 后端栈由 `not_applicable` 变为真实执行 `mvn test`）

## 非目标

- 非目标：不修改 `app/frontend/**`、`app/android/**`、`.harness/**`（含 `build_stages.json`、`test_stages.json`、`deploy_targets.json`）。
- 非目标：不修改 `GET /api/hello` 既有 `message` / `database` / `timestamp` 三键的语义与取值。
- 非目标：不新增接口端点，不新增数据库迁移，不引入除 `git-commit-id-maven-plugin` 以外的构建插件或运行时依赖。
- 非目标：不改动部署健康检查逻辑（`curl -f http://localhost:8080/api/hello` 仍成立）。

## 功能需求（EARS）

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-HELLO-001 | Ubiquitous | The backend service shall include a `gitCommit` key in the JSON response of `GET /api/hello`. | must |
| REQ-HELLO-002 | Ubiquitous | The value of `gitCommit` shall be the 7-character hexadecimal short commit hash of the git revision from which the artifact was built. | must |
| REQ-HELLO-003 | Event-driven | WHEN the Maven build runs in a git working tree, the build shall execute `git rev-parse --short HEAD` once and write the result into the artifact as `git.properties` (`git.commit.id.abbrev`). | must |
| REQ-HELLO-004 | Unwanted | IF the build cannot obtain git revision information (non-git directory, shallow clone without HEAD, or git binary unavailable), THEN the backend shall return `gitCommit` equal to `unknown` and shall keep HTTP status `200`. | must |
| REQ-HELLO-005 | Ubiquitous | The backend service shall not invoke any git command at request time; `gitCommit` shall be read from build-time configuration only. | must |
| REQ-HELLO-006 | Ubiquitous | The backend service shall keep the existing keys `message`, `database`, `timestamp` unchanged in name and semantics. | must |

## 验收标准（必须可执行）

- [ ] AC1（字段存在且为 7 位十六进制）：启动后端（`POSTGRES_PASSWORD` 已注入进程）后执行 `curl -s http://localhost:8080/api/hello`，断言响应体包含键 `gitCommit`，且其值匹配正则 `^[0-9a-f]{7}$`。验证：`curl -s http://localhost:8080/api/hello | python -c "import sys,json,re; d=json.load(sys.stdin); assert re.fullmatch(r'[0-9a-f]{7}', d['gitCommit']), d"`
- [ ] AC2（值等于当前 HEAD 短 hash）：在 `app/backend` 执行 `git rev-parse --short HEAD` 得到 `EXPECTED`，断言 AC1 响应体中 `gitCommit` 等于 `EXPECTED`。验证：`$env:EXPECTED = (git rev-parse --short HEAD); (Invoke-WebRequest http://localhost:8080/api/hello).Content | python -c "import sys,json,os; assert json.load(sys.stdin)['gitCommit'] == os.environ['EXPECTED']"`
- [ ] AC3（既有契约不变）：AC1 响应体的键集合等于 {`message`, `database`, `timestamp`, `gitCommit`}，且 `message` 等于 `Hello from Qing`，`database` 以 `PostgreSQL ` 开头或等于 `unavailable`，`timestamp` 为非空字符串。验证：`curl -s http://localhost:8080/api/hello | python -c "import sys,json; d=json.load(sys.stdin); assert set(d)=={'message','database','timestamp','gitCommit'}; assert d['message']=='Hello from Qing'"`
- [ ] AC4（构建产物含 git.properties）：在 `app/backend` 执行 `mvn clean package -DskipTests` 后，断言 `target/classes/git.properties` 存在且包含键 `git.commit.id.abbrev`。验证：`python -c "import pathlib; p=pathlib.Path('target/classes/git.properties'); assert p.exists(); assert 'git.commit.id.abbrev=' in p.read_text(encoding='utf-8')"`
- [ ] AC5（单元测试通过）：在 `app/backend` 执行 `mvn test --no-daemon`，退出码等于 `0`，且 `target/surefire-reports/` 目录存在。验证：`mvn test --no-daemon; echo "exit=$LASTEXITCODE"`
- [ ] AC6（降级值 unknown）：在非 git 目录中执行构建（将 `app/backend` 复制到无 `.git` 的临时目录后运行 `mvn clean package -DskipTests`），断言产出的 `git.properties` 中 `git.commit.id.abbrev` 缺失或为 `unknown`，且启动后 `curl -s http://localhost:8080/api/hello` 的 `gitCommit` 等于 `unknown`、HTTP 状态码等于 `200`。验证：`curl -s -o $null -w "%{http_code}" http://localhost:8080/api/hello`
- [ ] AC7（运行时不调用 git）：断言 `HelloController` 源码中不含 `ProcessBuilder`、`Runtime.getRuntime().exec`、`git` 命令行调用。验证：`grep -nE "ProcessBuilder|getRuntime\(\)\.exec|rev-parse" app/backend/src/main/java/com/gemform/qing/web/HelloController.java; echo "exit=$LASTEXITCODE"`（期望 `exit=1`，即无匹配）

## 非功能需求

| category | target |
|---|---|
| 构建可重复性 | 同一 commit 重复执行 `mvn clean package -DskipTests`，产物 `git.properties` 的 `git.commit.id.abbrev` 相等 |
| 运行时开销 | 请求路径不新增外部进程调用；`/api/hello` p95 响应时间与变更前一致（无 git 子进程） |
| 兼容性 | `GET /api/hello` 既有三键契约不变，前端经 Vite 代理消费零适配 |
| 降级安全 | 无 git 环境构建不失败（`git-commit-id-maven-plugin` `failOnNoGitDirectory=false`），接口仍返回 `200` |

## 假设清单

- [假设] `git-commit-id-maven-plugin` 采用 `io.github.git-commit-id:git-commit-id-maven-plugin` 的 Spring Boot 4.x 兼容版本（6.x 线），`failOnNoGitDirectory` 置 `false`、`failOnUnableToExtractRepoInfo` 置 `false`，`abbrev` 长度取默认 7。（依据：Spring Boot 4.1.2 属新主版本，旧坐标 `pl.project13.maven` 已停止维护；若错误，影响：构建插件坐标与配置项需按实际可用版本调整。）
- [假设] `git.properties` 由插件生成到 `target/classes/git.properties`，Spring Boot 自动加载该文件，`application.yml` 中以 `qing.git.commit: ${git.commit.id.abbrev:unknown}` 绑定，冒号后 `unknown` 为占位默认值。（依据：Spring Boot 默认加载 classpath 根 `git.properties`；若错误，影响：配置键名或默认值需调整。）
- [假设] `HelloController` 通过构造器注入 `Environment`（或 `@Value("${qing.git.commit}")`）读取 `qing.git.commit`，在 `hello()` 与降级分支共用的返回体构造处统一加入 `gitCommit`。（依据：现有类已用构造器注入 `JdbcTemplate`，沿用同风格；若错误，影响：注入方式需改为静态 `@Value` 或 `Environment`。）
- [假设] 新增单测 `HelloControllerTest` 直接 `new HelloController(mockJdbcTemplate, "abc1234")` 注入固定 `gitCommit` 值，用 Mockito 模拟 `JdbcTemplate` 抛 `DataAccessException` 覆盖降级分支，不连真实 PostgreSQL。（依据：`TEST_SPEC.md` 要求单元测试不连库；若错误，影响：测试需改为切片测试。）
- [假设] 本机 `git` 在 PATH 上且 `app/backend` 位于 git 工作树内（`git rev-parse --short HEAD` 可执行）。（依据：项目根为 git 仓库，remote 为 `origin`；若错误，影响：AC1/AC2 需改用 AC6 降级路径验证。）
- [假设] 构建脚本 `build_stages.json` 的 backend 命令 `mvn clean package -DskipTests` 无需修改：`git-commit-id-maven-plugin` 绑定到 Maven 生命周期，随 `package` 自动执行；`mvn` 在 Windows 为 `mvn.cmd`，由 `build_debug.py` 的 `resolve_cmd()` 适配，配置不写双轨字段。（依据：`LESSONS.md`「Windows：subprocess 不解析 .cmd 批处理」；若错误，影响：需在 `build_stages.json` 增加环境变量或参数。）

## 风险与回滚方案

- 风险 R1：`git-commit-id-maven-plugin` 版本与 Spring Boot 4.1.2 / Java 25 不兼容，导致构建失败。缓解：先固定一个明确版本号（不用 `LATEST`），AC5/AC4 在打包门禁中暴露；若不兼容则回退到方案 (b) `properties-maven-plugin` + `exec-maven-plugin`。
- 风险 R2：非 git 环境构建时插件行为差异（抛错 vs 写 `unknown`）。缓解：显式设置 `failOnNoGitDirectory=false` 与 `failOnUnableToExtractRepoInfo=false`，AC6 固定降级断言。
- 风险 R3：`git.properties` 未被打进最终 jar（资源过滤/打包排除）。缓解：AC4 直接断言 `target/classes/git.properties` 存在；若 jar 内缺失，需在 `pom.xml` 确认资源包含。
- 风险 R4：新增测试资产使后端栈从 `not_applicable` 变为真实执行 `mvn test`，若测试写得依赖真实库会失败。缓解：测试用 Mockito，不连库（`TEST_SPEC.md` 单元测试要求）。
- 风险 R5：`gitCommit` 值在运行时被误改为每次执行 git。缓解：AC7 用 `grep` 断言源码无 `ProcessBuilder` / `exec` / `rev-parse`。
- 回滚（文件级还原，无数据库迁移、无依赖残留）：
  1. 改动未提交：`git checkout -- app/backend/pom.xml app/backend/src/main/java/com/gemform/qing/web/HelloController.java app/backend/src/main/resources/application.yml`，并删除新增的 `app/backend/src/test/java/com/gemform/qing/web/HelloControllerTest.java`。
  2. 改动已提交：`git revert <commit>`，或 `git checkout <变更前commit> -- <上述路径>`。
  3. 还原后在 `app/backend` 重新 `mvn clean package -DskipTests` 并重启后端；`git-commit-id-maven-plugin` 随 `pom.xml` 还原一并移除，无残留配置。

## 外部参考

- 历史归档 `.harness/_archive/BUG-20261209-0001-hello-db-degraded/BUG-20261209-0001-hello-db-degraded.md`：同文件（`HelloController.java`）的降级响应先例，本文档沿用其 clarify-request 块结构、EARS 验收标准写法与「探针接口保持 200」的契约约定。该归档与本次需求同文件不同关注点，无冲突。
- 未使用外部 wiki / MCP 检索：本次为常规构建期元数据注入，方案成熟，`knowledge_sources.json` 仅配置 CSDN（覆盖本人已发布文章，与本主题无关），故未检索，未引入外部内容。

```json clarify-request
{
  "requestId": "CLARIFY-20261212-01",
  "status": "resolved",
  "understandingConfirmed": true,
  "questions": [
    {
      "id": "Q1",
      "priority": "P1",
      "title": "gitCommit 注入方式选型",
      "dimension": "implementation-approach",
      "options": [
        "(a) git-commit-id-maven-plugin 生成 git.properties",
        "(b) properties-maven-plugin + exec-maven-plugin 执行 git 命令",
        "(c) Spring Boot build-info / InfoContributor"
      ],
      "recommended": "(a) git-commit-id-maven-plugin",
      "answered": true,
      "answer": "需求方授权规划决策；定为 (a)，理由：标准插件、随 Maven 生命周期执行、原生支持 abbrev=7 与无 git 目录降级，无需手写 exec 逻辑"
    },
    {
      "id": "Q2",
      "priority": "P1",
      "title": "无法获取 git 信息时的降级值",
      "dimension": "acceptance-criteria",
      "options": ["unknown", "null（不包含该键）", "构建失败"],
      "recommended": "unknown",
      "answered": true,
      "answer": "需求方授权规划决策；定为 unknown，保持 HTTP 200 与既有三键契约不变，构建不因缺 git 失败"
    },
    {
      "id": "Q3",
      "priority": "P1",
      "title": "是否新增后端单元测试",
      "dimension": "test-strategy",
      "options": ["新增（声明 src/test/** 入范围，test_gate 变为真实 mvn test）", "不新增（保持 not_applicable，标记 DATA-GAP）"],
      "recommended": "新增",
      "answered": true,
      "answer": "需求方要求走完整流程不跳门禁；新增 Mockito 单测覆盖 gitCommit 字段与降级分支，解除历史 DATA-GAP"
    }
  ],
  "defaultAssumptions": [],
  "blockedUntilAnswered": []
}
```
