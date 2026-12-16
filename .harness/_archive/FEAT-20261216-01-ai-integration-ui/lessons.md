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
