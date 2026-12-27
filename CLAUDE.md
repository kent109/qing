@AGENTS.md

## Claude Code 适配说明

- 本项目的 harness 门禁通过 `.claude/settings.json` 的 hooks 生效（首次启动会提示批准项目 hooks，需允许）：
  - `PreToolUse(Edit|Write)` → 主会话禁编辑 `app/**`（quick 模式 flag 存在时放行），与 opencode pre-tool-gate 等价；`.harness/**` 与 `.claude/**` 为框架文件，所有会话（含子代理）一律禁改，quick 模式亦不放行
  - `PreToolUse(Bash)` → bash 准入规则引擎（分支保护 / 注入检测 / denyWrite），复用 `.harness/hooks/pre_tool.py`
  - `PostToolUse(Edit|Write)` → CODE_SPEC 度量门禁，复用 `.harness/hooks/post_edit.py`
  - `SessionStart` → 注入 `current_state.md` 与 sentinel 门禁状态
  - `Stop` → 检查 `pending_*.md` 未消化反馈，存在则阻止停止并注入修复指令（对应 gate-fix-loop）
- 需求写作 / bug 分析技能以 `.claude/skills/` 形式挂载，内容引用 `.harness/skills/` 下同一份工作流，避免双份维护
- 门禁脚本的退出码是唯一成功判据（0=通过）；不要绕过 hooks（含 `--no-verify` 类行为）
- **门禁拦截不是 bug，是纪律边界**：coder/子代理遇到门禁拦截（编辑被拒、度量不过、范围越界）应向用户上报，禁止自行修改 harness 框架文件（`.harness/**`、`.claude/**`）来"解除障碍"；harness 维护由用户在维护会话中确认后进行
- **Bash 命令形态约束（Windows 预检）**：禁止复合命令中多次 `cd`（会触发"changes folder more than once"预检弹窗，无法记忆放行）；工具命令优先用目标路径参数替代 cd——如 `unzip -d <目标目录>`、`mvn -f <pom路径>`、`gradle -p <项目目录>`、`git -C <目录>`；临时文件用绝对路径（`/tmp` 或 `$CLAUDE_PROJECT_DIR` 下），不进 `.m2`/安装目录翻包
