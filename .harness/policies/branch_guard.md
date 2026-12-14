# Branch Guard — 分支保护策略

## 目的

防止 Agent 直接向受保护分支提交、强制推送或删除分支。
策略文本本身只是“建议”，**强制执行由 `hooks/pre_tool.py` 在 Git 工具边界完成**。

## 受保护分支

| 角色 | 分支 | 允许 Agent 直接操作 |
|---|---|---|
| production | `main`, `master` | **否** |
| preview | `staging`, `preview/*` | **否** |
| archive | `release`, `release/*`, `archive/*` | **否** |
| integration | `develop` | 允许普通推送（forceOnlyRoles），禁止 force-push |
| feature | `feat/*`, `fix/*`, `chore/*` | 允许 |

## 操作决策表

| 操作 | 受保护分支 | 决策 |
|---|---|---|
| `git push` / `git push --force` | production, preview, archive | **拒绝** |
| `git push --force` | integration（develop） | **拒绝** |
| `git reset --hard` 后推送 | 任何受保护分支 | **拒绝** |
| 删除分支 (`git branch -D` / `git push --delete`) | production, archive | **拒绝** |
| 普通提交 / 推送 | feature、integration、其余非保护分支 | 允许，记录审计事件 |

## ask 级人工批准（哈希白名单）

`ask` 决策分两类，处理方式不同：

| 类型 | 来源 | 可批准放行 |
|---|---|---|
| 内容确定型 | 注入短语命中、命令替换内容 | **是**——同一命令文本语义固定 |
| 状态相关型 | git push 目标不明确（裸 push / HEAD） | **否**——与当前分支/upstream 相关，同一文本在不同 checkout 下语义不同 |

内容确定型 ask 的流程：

1. pre_tool 登记命令 SHA256 到 sentinel `preToolPending`，并在原因中给出 `批准 <hash前8位>` 指引
2. 人工确认后运行 `python .harness/scripts/approve_cmd.py <hash前缀> [--note "备注"]`
3. 批准后同一命令文本在 `askApproval.maxAgeMinutes` 内自动放行，审计记录批准时间

配置见 `configs/branch_guard_config.json` 的 `askApproval`（enabled / maxAgeMinutes / maxPending / maxApproved）。**deny 级决策永不因批准放行**。

## 执行契约

`pre_tool.py` 在收到 Git 工具调用时，**必须解析实际将发生的操作**，而不是依赖 Agent 对命令的自然语言描述。
例如，`git push origin HEAD:main` 即使当前本地分支是 `feat/foo`，仍然是对受保护分支的推送，**必须拒绝**。

拒绝时返回结构化信息：

```text
DENIED git push --force origin HEAD:main
role=production
reason=protected-branch-force-push
next=请推送到 feat/* 分支并创建 Pull Request
audit=.harness/logs/pre-tool/events.ndjson