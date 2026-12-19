# backend-java.md — 后端编码规范（Spring Boot 4 + Java 25）

> 适用范围：`app/backend/**`。蓝本：阿里巴巴 Java 开发手册（黄山版），裁剪至本项目技术栈。
> 标注【强制】的条目由 `review_gate.py` mechanical 阶段确定性检查（规则 ID 见括号）；
> 其余条目由 reviewer 语义审查参照执行。

## 0. 代码组织与包结构（新需求开工前必读）

根包 `com.gemform.qing`，按 Spring 分层分包（现状：业务类自 `web/` 起，随增长补齐其余层）：

- 分层归属：HTTP 入口 → `web/`（先例）；业务逻辑 → `service/`；数据访问 → `repository/`；持久化实体 → `entity/`；出参/入参对象 → `dto/`；领域模型 → `model/`。
- 【强制】依赖方向单向：`web → service → repository`，禁止反向或跨层（Controller 不得直接注入 Repository）。
- 【强制】新文件先找既有层归属（动手前 Glob 同类实现）；创建新包必须在需求文档"范围"章节声明。
- 包名全小写单数；一个包内类职责同质。
- **拆分优先**：既有类净增有效行 >50 行（CLASS-BLOAT 拦截）或新增独立职责时必须新建协作类（如 `XxxHelper` / `XxxFormatter` 归入对应层或 `service/`），原类只做接线。既有类允许少量修改用 `XxxHelper` 命名，不新建"上帝 Service"。
- **格式化**：Spotless + google-java-format AOSP（`mvn -q spotless:check` 门禁检查，`mvn spotless:apply` 修复）；禁止手改缩进/把多行拼成一行（CODE_SPEC §7）。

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

## 7. 数据库规约（蓝本：阿里手册数据库章节，适配 PostgreSQL）

- 表名/字段名全小写下划线（`user_profile`），禁用数据库保留字；布尔字段 `is_xxx` 命名，状态类字段 `status` 并在注释中枚举取值。
- 每表必备主键 `id` 与时间字段 `created_at` / `updated_at`（由 JPA 审计或实体基类统一填充，不散在各 Service 手写）。
- 唯一约束必须建唯一索引（`uk_<表缩写>_<字段>`），普通索引 `idx_<表缩写>_<字段>`；索引命名含字段缩写便于排查。
- 分页查询必须显式排序字段，不允许依赖默认顺序；`@Query` 写 JPQL/SQL 时注明意图，禁止 `SELECT *` 式全列拉取。
- 多表关联超过 3 个表时禁止用一条大 SQL 硬 join——拆 Repository 查询 + 内存组装，或引入视图（需在需求文档声明）。

## 8. 单元测试规约（JUnit 5）

- 测试类与被测类同包，命名 `XxxTest`；方法名表达"场景_期望"（`findAll_whenEmpty_returnsEmptyList`）。
- 一个测试方法只验证一个行为，结构 given / when / then 三段分明。
- 断言用 AssertJ（`assertThat`），禁止 `assertTrue(x.equals(y))` 这类失败信息为空的弱断言。
- 单元测试不依赖真实数据库/网络：Service 层 Mock 依赖（Mockito），Repository 层用 `@DataJpaTest`，全上下文用 `@SpringBootTest` 并注明必要性。
- 测试代码与生产代码适用同一份度量门禁，不为凑指标写空壳测试。
