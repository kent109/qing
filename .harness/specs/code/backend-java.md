# backend-java.md — 后端编码规范（Spring Boot 4 + Java 25）

> 适用范围：`app/backend/**`。蓝本：阿里巴巴 Java 开发手册（黄山版），裁剪至本项目技术栈。
> 标注【强制】的条目由 `review_gate.py` mechanical 阶段确定性检查（规则 ID 见括号）；
> 其余条目由 reviewer 语义审查参照执行。

## 1. 并发与线程

- 【强制】禁止使用 `Executors.newFixedThreadPool` / `newSingleThreadExecutor` / `newCachedThreadPool` / `newScheduledThreadPool` 创建线程池（CONCURRENCY-EXECUTORS）。必须显式 `new ThreadPoolExecutor(...)` 七参数构造，明确 corePoolSize / maximumPoolSize / keepAliveTime / workQueue / RejectedExecutionHandler。
- 【强制】禁止裸 `new Thread(...)` 启动线程（CONCURRENCY-BARE-THREAD）。Spring 环境下用 `@Async` + 自定义线程池 Bean，或虚拟线程（`Thread.ofVirtual()`，Java 21+ 可用）。
- 线程池必须命名（自定义 `ThreadFactory`），便于 jstack 排障。
- `@Async` 方法不得放在同一个类内部自调用（代理失效）；返回值用 `CompletableFuture`。

## 2. 异常与日志

- 不吞异常：`catch` 块体不得为空（EMPTY-CATCH，总纲级已拦）；捕获后必须记日志或抛出带上下文的异常。
- 日志用占位符 `log.info("msg {}", arg)`，禁止字符串拼接与 `System.out/err`（DEBUG-OUTPUT 已拦）。
- 异常不用于流程控制；`catch (Exception e)` 兜底时必须 `log.error("context", e)` 保留堆栈。
- 不要 `return null` 表示"无数据"：集合返回空集合（`List.of()` / `Collections.emptyList()`），可选值用 `Optional`。

## 3. Spring / JPA 特化

- 依赖注入用**构造器注入**，不用字段注入（`@Autowired` 直接标字段）。
- `@Transactional` 标注在 Service 写方法上，显式 `rollbackFor = Exception.class`；只读查询不标注（或标 `readOnly = true`）；`@Transactional` 不标在 Controller / 私有方法（自调用代理失效）。
- Controller 不返回 JPA Entity：以 DTO 出参入参，防止懒加载序列化异常与字段泄露。
- 警惕 JPA N+1：列表查询的关联数据用 `JOIN FETCH` 或 `@EntityGraph`，不在循环里逐条查库。
- 数据库访问一律参数绑定（JPA 方法参数 / `@Query`），禁止字符串拼接 SQL。
- Repository 方法名遵循 Spring Data 命名约定（`findByXxxAndYyy`），复杂查询用 `@Query` 并写 JPQL/原生 SQL 注明意图。

## 4. 命名与结构

- 类名 UpperCamelCase；常量 `UPPER_SNAKE_CASE`；方法/变量 lowerCamelCase；包名全小写。
- Service 接口与实现分文件，实现类后缀 `Impl`（或按项目既有后缀）。
- REST 接口路径名词复数 + 动作子资源（`/api/models/{id}`），遵循 `GET /api/hello` 既有契约风格。

## 5. 集合与通用

- 集合初始化指定容量（预估大小已知时）：`new ArrayList<>(expectedSize)`。
- `Arrays.asList` 产物不可增删；需要可变集合用 `new ArrayList<>(...)`。
- 遍历中不修改原集合（用 `Iterator.remove` / `removeIf` / 收集到新集合）。

## 6. 分层与依赖（总纲重申）

- `app/backend/` 不得导入 `app/frontend/` 任何模块。
- domain 层不导入 infrastructure / 框架特定模块。
