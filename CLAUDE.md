@AGENTS.md

## Claude Code 适配说明

- 本项目的 harness 门禁通过 `.claude/settings.json` 的 hooks 生效（首次启动会提示批准项目 hooks，需允许）：
  - `PreToolUse(Edit|Write)` → 主会话禁编辑 `app/**`（quick 模式 flag 存在时放行），与 opencode pre-tool-gate 等价
  - `PreToolUse(Bash)` → bash 准入规则引擎（分支保护 / 注入检测 / denyWrite），复用 `.harness/hooks/pre_tool.py`
  - `PostToolUse(Edit|Write)` → CODE_SPEC 度量门禁，复用 `.harness/hooks/post_edit.py`
  - `SessionStart` → 注入 `current_state.md` 与 sentinel 门禁状态
  - `Stop` → 检查 `pending_*.md` 未消化反馈，存在则阻止停止并注入修复指令（对应 gate-fix-loop）
- 需求写作 / bug 分析技能以 `.claude/skills/` 形式挂载，内容引用 `.harness/skills/` 下同一份工作流，避免双份维护
- 门禁脚本的退出码是唯一成功判据（0=通过）；不要绕过 hooks（含 `--no-verify` 类行为）
