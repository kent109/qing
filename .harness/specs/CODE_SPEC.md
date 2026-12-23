# CODE_SPEC — 编码规范总纲（跨栈通用）

> 本文件是所有栈的**通用约束**；每个技术栈的详细规范见 `specs/code/` 目录，**按变更范围按需加载**：
>
> | 栈 | 规范文件 | 加载条件（需求文档"范围"声明或 patch 涉及） |
> |---|---|---|
> | 后端（Spring Boot 4 + Java 25） | `specs/code/backend-java.md` | `app/backend/**` |
> | 前端（Vue 3.5 + TS） | `specs/code/frontend-vue-ts.md` | `app/frontend/**` |
> | 移动端（Kotlin + Android） | `specs/code/android-kotlin.md` | `app/android/**` |
>
> coder 开工前必须读总纲 + 本次变更涉及的栈规范（多栈都改就都读）；
> reviewer 同样按 patch 涉及的栈加载对应规范作为审查依据。

## 1. 结构性硬约束（check_metrics / post_edit 确定性执行）

| 指标 | 上限 | 判定方式 |
|---|---|---|
| 单个类的方法数 | 15 | AST（py）/ 块扫描（java/kt/ts/vue） |
| 单个类的有效行数（不含空行与注释） | 300 | AST / 块扫描 |
| 单个函数 / 方法长度 | 50 行 | AST / 块扫描 |
| 圈复杂度（单函数） | 10 | mccabe / 正则近似 |
| 单个文件的顶层类/函数总数 | 20 | AST / 块扫描 |

**含义**：任何一项超限，代表该单元已经承载了过多职责。**不允许通过拆出空壳类或转发方法来"绕过"阈值**——脚本同时检查"转发类"模式（类中超过 60% 的方法只有一行转发调用），命中即视为违规。

覆盖范围：`.py` / `.java` / `.kt` / `.ts` / `.tsx` / `.js` / `.jsx` / `.vue`。
每次编辑由 `post_edit.py` 对被编辑文件即时检查；`check_metrics.py` 对全仓扫描。

## 2. 分层与依赖约束

- 【强制】新需求开发先检索既有包/目录归属：动手前 Glob 同类实现，新文件**优先放入既有结构**，不另起炉灶。
- 【强制】创建**新包 / 新顶层目录**必须有明确的功能域理由，并列入需求文档"范围"章节声明；各栈的既有包结构与归属判定顺序见对应栈规范的"代码组织"节。
- **拆分优先（防职责堆积）**：新增逻辑应优先新建协作类/助手类/子组件（按各栈 §0 归属落包：Android `util/<域>`、后端 `service/`+`dto/`、前端 `components/` 或同目录私有组件），既有类只做接线调用。
- 【强制】既有源文件本次变更**净增有效行不得超过 50 行**（`CLASS-BLOAT`，review_gate mechanical 拦截，阈值见 `configs/code_metrics.json`）。超过时必须拆分：预计新增 >50 行、新增 ≥2 个方法或承担新的独立职责 → 新建类；planner 必须在需求文档"涉及模块与接口变更"中列出新增文件，reviewer 按此语义审查职责归属。
- `app/backend/` 不得导入 `app/frontend/` 的任何模块。
- `app/**/domain/` 不得导入 `app/**/infrastructure/` 或框架特定模块。
- **后端分层双轨制**（细则见 `specs/code/backend-java.md` §0）：默认轨 `web → service → repository`；需求文档"范围"章节显式声明采用 DDD 分层时，按四顶层包 `interfaces / application / domain / infrastructure` 组织，依赖方向 `interfaces → application → domain` 与 `infrastructure → domain`（依赖倒置）——reviewer 按声明轨执行依赖审查，声明轨与实际包结构不一致记 P1。
- 接口（Protocol / ABC / interface）定义与实现必须分文件；**一个文件不得同时包含接口定义和其唯一实现**（除非实现是纯内存测试替身）。

## 3. 验收标准的编码对应

需求文档中的每一条验收标准，**必须能在代码中找到至少一个对应的可执行断言**。如果某条验收标准无法映射到断言，`coder` 应在回复中明确标注，而不是假装覆盖。

## 4. 禁止模式（全栈通用，mechanical 已拦）

- 禁止 `except Exception: pass` / 空 `catch` 块（EMPTY-CATCH）。
- 禁止在业务代码中使用 `eval` / `exec`（EVAL-EXEC）。
- 禁止硬编码凭证、密钥、令牌；所有敏感值必须来自环境变量或配置中心。
- 禁止调试输出残留进提交：`console.log` / `System.out/err` / 裸 `print(` / `debugger`（DEBUG-OUTPUT）。
- 禁止新增无类型注解的公开函数/方法（Python 的 `def f(x):` 视为违规）。

## 5. 文件物理约定（全栈）

- 编码 UTF-8 无 BOM；换行符与所在目录既有文件保持一致（本仓为 CRLF）。
- 文件结尾统一换行。

## 6. 提交信息（Conventional Commits）

- 格式 `<type>: <一句话祈使句>`，type 取 `feat` / `fix` / `refactor` / `docs` / `test` / `chore` / `style`；一次提交只承载一个意图。
- 说明"为什么改"优先于"改了什么"；多文件任务取主导意图定 type。

## 7. 格式化（各栈 formatter 为唯一标准）

- 【强制】格式化以各栈确定性 formatter 为准，**禁止手工/IDE 自定义格式**（禁止把原本多行代码拼成一行、不可手改缩进/换行）：
  - 前端：Prettier（`app/frontend/.prettierrc`），检查 `pnpm exec prettier --check <文件>`，修复 `pnpm exec prettier --write <文件>`。
  - 后端：Spotless + google-java-format AOSP（`app/backend/pom.xml`），检查 `mvn -q spotless:check`，修复 `mvn spotless:apply`。
  - Android：ktlint（`app/android/.editorconfig`，android_studio 风格、max_line_length=120），检查 `gradle app:ktlintCheck`（格式化门禁仅拦本次新增行的违规，存量历史违规不阻断）；修复按报告的行号与规则逐条修正新增行（折行/缩进/尾逗号），**禁止整仓运行 `gradle app:ktlintFormat`**（会重排存量文件、产生与需求无关的大 diff）。
- review_gate mechanical 的 `FMT-CHECK` 只对本次变更文件（Android 为变更文件的新增行）执行格式化检查，失败 P1；其他 IDE（CodeBuddy 等）改坏的格式同样会被拦下。
- 换行符、编码遵循 §5；formatter 配置改动需随需求文档声明。
