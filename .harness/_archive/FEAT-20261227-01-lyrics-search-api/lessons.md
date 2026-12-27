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
