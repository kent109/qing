# test_spec — 测试门禁规范

## 判定标准

每个被触发的技术栈只允许四种状态：`passed` / `failed` / `not_run` / `not_applicable`。
**不允许使用"应该通过""预计正常"这类模糊描述。** 未运行必须说明原因和剩余风险，不适用必须说明判定依据。

## 后端（Spring Boot）

- 默认命令：`mvn test --no-daemon`
- 范围选择（class 模式）：变更全部为 `src/test` 测试源文件时，按包路径推导测试类全限定名，走 `mvn test -Dtest=<FQCN>[,<FQCN>...] --no-daemon` 定向运行；变更命中 `src/main` 或含无法映射的文件时，一律回退全量，避免漏测主代码影响面。
- 分层要求：单元测试（不连库、不发 HTTP）作为默认门禁；涉及 JPA 查询、事务、Security 切片的场景，`test` 中应包含对应切片测试。
- 合格标准：命令退出码 0，且测试报告目录存在（`build/test-results/test/`）。
- 若变更涉及数据库迁移或对外 API 契约，`test_spec` 要求在验收标准中标注为需要集成测试覆盖；若未覆盖，标记 `DATA-GAP`，不自行补测。

## 前端

- 默认命令：`pnpm test`（vitest）
- 范围选择：使用 `pnpm vitest related {CHANGED_FILES} --run` 只跑受影响的测试。
- 合格标准：退出码 0，且测试运行器输出中无 failed 用例。
- 若栈内尚无任何测试资产（`testSources` 无命中文件），`test_gate.py` 将该栈标记为 `not_applicable`；新增测试资产后该豁免自动失效。

## Android

- 默认命令：`./gradlew :app:testDebugUnitTest --no-daemon`（配置统一为 POSIX 写法；Windows 由 `resolve_cmd` 自动转换为 `gradlew.bat`，其余命令经 which 解析 .cmd/.bat 全路径）。
- 范围：本地单元测试（`src/test/`）。instrumented 测试（`src/androidTest/`，需要设备/模拟器）**不纳入默认门禁**，除非需求明确要求且环境已声明可用。
- 合格标准：退出码 0，且 `app/build/test-results/testDebugUnitTest/` 存在。

## 不适用与未运行

- `not_applicable`：变更文件未命中该栈的 `changeRoots`，或该栈内没有任何测试资产。两种情况都必须在结果中说明判定依据。
- `not_run`：命中且存在测试资产，但环境不可用（如 Android SDK 缺失、依赖未安装）。**`not_run` 阻断完成状态**，必须在 `pending_test_failure.md` 中记录原因，不允许静默跳过。
