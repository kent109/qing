# frontend-vue-ts.md — 前端编码规范（Vue 3.5 + TypeScript + Vite 7）

> 适用范围：`app/frontend/**`。本项目**不引入 UI 组件库，样式手写**——这条是项目级约定，
> 任何"引入 Element/Naive/Ant"的写法都属需求偏离。
> 标注【强制】的条目由 `review_gate.py` mechanical 阶段确定性检查；其余由 reviewer 语义审查参照执行。

## 0. 代码组织与目录结构（新需求开工前必读）

现状：`src/` 平铺（App.vue / main.ts / style.css），项目早期**不预先建空目录**——目录随第一个成员出现而建立：

- 第一个业务组件 → `src/components/`；页面级视图 → `src/views/`；后端接口封装 → `src/api/`；共享类型 → `src/types/`。
- 归属判定：复用性组件（无业务语义）进 `components/`；仅单页使用的私有组件与该页面同目录；类型被 ≥2 个文件引用才进 `types/`，否则就地定义。
- 【强制】新文件先 Glob 同类实现找归属；创建新顶层目录必须在需求文档"范围"章节声明。
- 目录名小写连字符（kebab-case）；一个目录内文件职责同质。
- **拆分优先**：既有文件净增有效行 >50 行（CLASS-BLOAT 拦截）或新增独立职责时新建组件/工具函数（如 `src/utils/` 或同目录私有组件），原文件只做接线。
- **格式化**：Prettier 为准（`app/frontend/.prettierrc`：单引号、无分号、printWidth 100）；检查 `pnpm exec prettier --check <文件>`，修复 `pnpm exec prettier --write <文件>`（CODE_SPEC §7）。

## 1. TypeScript

- `tsconfig.json` 已开 `strict`，代码必须通过 `vue-tsc --noEmit`（build 命令第一环）。
- 【强制】禁止 `as any`（ANY-CAST 已拦）；类型不明时收窄类型或定义接口，不用 any 兜底。
- 类型导入用 `import type { X } from ...`，避免运行时副作用引入。
- 公开函数/导出函数显式返回类型；模块内部小函数可推断，但导出 API 必须标注。
- 接口/类型命名 UpperCamelCase；枚举值与常量 `UPPER_SNAKE_CASE` 或 lowerCamelCase 视既有代码而定，**先看邻居**。

## 2. Vue 3 Composition API（含官方风格指南裁剪）

- 组件一律 `<script setup lang="ts">`；不使用 Options API 混写。
- `defineProps<T>()` 用泛型接口声明 props，不传运行时对象数组；`defineEmits<T>()` 同理。
- 状态：`ref` 为主；`reactive` 仅用于聚合对象。派生数据用 `computed`，**不把可派生值存成冗余 state**。
- props 单向数据流：子组件不得直接修改 props（需要回传用 emit）。
- `v-for` 必须带 `:key`（用稳定业务 id，不用数组下标，除非列表静态）。
- 【强制】`v-if` 与 `v-for` 不在同一元素上（Vue 3 中 `v-if` 优先级更高，语义易错）。
- 模板中 prop 名 / 事件名用 kebab-case（`:model-name`、`@item-click`）；指令一律用缩写（`:` / `@` / `#`），不混用全称与缩写。
- 多 attribute 的元素每个 attribute 独占一行（官方风格指南强烈推荐，diff 友好）。

## 3. 组件与文件

- 组件文件名 PascalCase 且多词（`ModelCard.vue`，禁 `Card.vue` 这类单词名）。
- SFC 结构顺序：`<template>` → `<script setup>` → `<style>`。
- 单组件有效行数超 300（总纲阈值）考虑拆子组件，不硬拆空壳。

## 4. 样式（手写规范）

- 样式写在 SFC 的 `<style scoped>`；公共样式进全局样式文件并在入口引入。
- 颜色 / 间距 / 圆角优先用既有 CSS 变量；新增变量先查是否已有语义等价变量。
- class 命名统一 BEM（`block__element--modifier`）：组件根即 block，状态/变体用 `--` 修饰；全局样式类加 `g-` 前缀避免与组件样式冲突。不引入 Tailwind/UI 库。

## 5. 网络与状态

- 所有请求走 `/api` 前缀（Vite 代理到 8080），封装统一的请求函数与错误处理；不在组件里散落裸 `fetch` 各写一套错误处理。
- `GET /api/hello` 返回 `message` / `database` / `timestamp` / `gitCommit`，契约变更必须走需求文档。

## 6. 通用（总纲重申）

- 禁 `console.log` 残留（DEBUG-OUTPUT 已拦）、禁 `eval/exec`、禁硬编码凭证。
- 文件结尾统一换行；编码 UTF-8 无 BOM。
