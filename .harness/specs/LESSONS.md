# LESSONS — 历史教训库

格式：每条教训三段式（症状 → 根因 → 规则），由 finalize_task.py 在任务归档时
从 `sessions/lessons_draft.md` 自动累积，planner 规划前必读本文件。

---

## seed-harness — 2026-12-09 — harness 开发过程种子教训

### 测试隔离：HARNESS_SENTINEL 进程内与子进程都要设

- **症状**：跑测试脚本后真实 sentinel-state.json 被污染（多了测试写入的字段）。
- **根因**：测试只给子进程传了 `HARNESS_SENTINEL` 环境变量，进程内直接调用
  sentinel 模块的代码仍写真实路径。
- **规则**：任何涉及 sentinel 的测试，`os.environ["HARNESS_SENTINEL"]` 与子进程
  env **两处都要设**；测试后 `git status` 检查 sessions/ 是否被污染。

### Windows：subprocess 不解析 .cmd 批处理

- **症状**：`subprocess.run(["mvn", ...])` 在 Windows 报 WinError 2。
- **根因**：CreateProcess 不做 `.cmd/.bat` 扩展名解析，`mvn` 实际是 `mvn.CMD`。
- **规则**：跨平台命令一律经 `build_debug.py` 的 `resolve_cmd()` 适配
  （win32 下 `./gradlew` → gradlew.bat、`mvn/pnpm/gradle` → shutil.which 全路径），
  配置文件里不再写 cmdWindows 双轨字段。

### opencode 2.x 插件契约

- **症状**：8 个插件全部加载失败（"Plugin export is not a function"）。
- **根因**：opencode 2.x 要求 default 导出为 `{ id, setup }` 对象，v1 裸函数导出
  不再被接受。
- **规则**：适配层插件导出一律 `{ id: "<name>", setup: <函数> }`；改动插件后用
  `opencode serve` 起服务查日志确认加载成功。

### 排障：先查进程存活，再信日志结论

- **症状**：claude-mem 加载失败的弹窗"删了还弹"。
- **根因**：修复前的旧 opencode 进程一直存活，内存中固化失败状态并反复热重载。
- **规则**：配置/插件类"改了不生效"问题，先 `Get-Process` 查残留进程杀掉重开，
  再验证；日志只反映磁盘状态，不反映运行中进程的内存状态。

### 角色注册：契约 frontmatter 是装饰，必须注册进工具自己的发现路径

- **症状**：`.harness/agents/*.md` 的 frontmatter（mode/permission/tools/model）
  全部未生效，四角色实际以通用子代理运行；`model: GLM-5.4` 注册后静默回退默认。
- **根因**：智能体工具只扫描自己的发现路径（opencode 是 opencode.json 的
  `agent` 键，`.opencode/agent/` 冷启动不扫描）；放在别处的契约文件只会被当作
  纯文本提示词读入，权限边界形同虚设。无效模型名不报错、静默丢弃。
- **规则**：换任何工具都要做"注册层对账"——用工具 API 核实每个角色真实注册
  （opencode：`GET /api/agent?location[directory]=<root>`，须带 location 参数）
  和模型名存在于 provider 列表；注册壳与契约分离，契约文件是唯一行为规范来源。
  ClaudeCode 同理：subagent 必须在 `.claude/agents/*.md`，写进 CLAUDE.md 的
  角色描述只是提示词。
