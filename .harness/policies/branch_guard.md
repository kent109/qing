# Branch Guard — 分支保护策略

## 目的

防止 Agent 直接向受保护分支提交、强制推送或删除分支。
策略文本本身只是“建议”，**强制执行由 `hooks/pre_tool.py` 在 Git 工具边界完成**。

## 受保护分支

| 角色 | 分支 | 允许 Agent 直接操作 |
|---|---|---|
| production | `main`, `master` | **否** |
| preview | `staging`, `preview/*` | **否** |
| archive | `release/*`, `archive/*` | **否** |
| integration | `develop` | 仅允许普通提交，禁止 force-push |
| feature | `feat/*`, `fix/*`, `chore/*` | 允许 |

## 操作决策表

| 操作 | 受保护分支 | 决策 |
|---|---|---|
| `git push` / `git push --force` | production, preview, archive | **拒绝** |
| `git push --force` | integration | **拒绝** |
| `git reset --hard` 后推送 | 任何受保护分支 | **拒绝** |
| 删除分支 (`git branch -D` / `git push --delete`) | production, archive | **拒绝** |
| 普通提交 | integration | 允许，记录审计事件 |
| 普通提交 / 推送 | feature | 允许，记录审计事件 |

## 执行契约

`pre_tool.py` 在收到 Git 工具调用时，**必须解析实际将发生的操作**，而不是依赖 Agent 对命令的自然语言描述。
例如，`git push origin HEAD:main` 即使当前本地分支是 `feat/foo`，仍然是对受保护分支的推送，**必须拒绝**。

拒绝时返回结构化信息：

```text
DENIED git push --force origin HEAD:main
role=production
reason=protected-branch-force-push
next=请推送到 feat/* 分支并创建 Pull Request
audit=/var/tmp/harness-git-guard/events.ndjson