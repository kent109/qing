# backend-java.md — 后端编码规范（Spring Boot 4 + Java 25）

> 适用范围：`app/backend/**`。蓝本：阿里巴巴 Java 开发手册（黄山版），裁剪至本项目技术栈。
> 标注【强制】的条目由 `review_gate.py` mechanical 阶段确定性检查（规则 ID 见括号）；
> 其余条目由 reviewer 语义审查参照执行。

## 0. 代码组织与包结构（新需求开工前必读）

根包 `com.gemform.qing`。**分层模式双轨制**，由需求文档显式选择，新顶层包必须在"范围"章节声明：

**默认轨（Spring 惯例分层）**——薄业务 / 简单 CRUD / lite 任务：

- HTTP 入口 → `web/`；业务逻辑 → `service/`；数据访问 → `repository/`；持久化实体 → `entity/`；出入参 → `dto/`；领域模型 → `model/`。

**DDD 轨（经典四层）**——满足任一判据时采用：多数据源 / 复杂用例编排 / 外部服务需要防腐败层（ACL）/ 文档显式声明采用 DDD（lite 任务不套四层）：

- `interfaces/`：Controller + 请求/响应 DTO（量大可再分 `rest/` 子包）。
- `application/`：应用服务（用例编排、事务边界）。【强制】薄层——只做协调，业务规则下沉 domain；出现 if/else 业务分支即为腐化信号，应迁入 domain。
- `domain/`：聚合根、实体、值对象、领域服务、**仓储接口**（repository 接口定义在此，供 application 编排调用）。
- `infrastructure/`：仓储实现（JPA）、外部 API 客户端、防腐转换（先例：外部歌词源封装 → `infrastructure/lyricfetcher/`）。

- 【强制】新文件动手前 Glob 同类实现找既有层归属；创建新顶层包必须在需求文档"范围"章节声明。
- 包名全小写单数；一个包内类职责同质；层内再按业务域建子包（如 `domain/lyric/`）。
- **第三级角色子包（规模触发，非一刀切）**：主结构始终是 `层/业务域/类`；单域包内类数 > 8 或出现混杂角色时，才建角色子包——如 `interfaces/lyric/dto/`（接口出入参）、`domain/lyric/exception/`（异常）、`domain/lyric/enums/`（领域枚举）、`domain/lyric/model/`（聚合与值对象）。
- **归属原则（跟随使用方）**：接口 DTO 归对应业务域包，跨域共享的才进 `common/`（先例：`interfaces/common/` 的 ApiResultDTO / ErrorCode / GlobalExceptionHandler）；领域枚举进所在领域包，全局枚举进 common。
- 【强制】**禁止新建全局顶级类型包**（`dto/`、`vo/`、`entity/`、`enums/` 等 type-first 组织）——按类型分包会把一个功能的代码切散到多个顶级包，破坏包即模块的边界与 §6 依赖方向约束；类型视角通过第三级角色子包与命名约定（DTO 后缀等）满足。
- **拆分优先**：既有类净增有效行 >50 行（CLASS-BLOAT 拦截）或新增独立职责时必须新建协作类（如 `XxxHelper` / `XxxFormatter` 归入对应层或 `service/`），原类只做接线。既有类允许少量修改用 `XxxHelper` 命名，不新建"上帝 Service"。
- **格式化**：Spotless + google-java-format AOSP（`mvn -q spotless:check` 门禁检查，`mvn spotless:apply` 修复）；禁止手改缩进/把多行拼成一行（CODE_SPEC §7）。

## 1. 并发与线程

- 【强制】禁止使用 `Executors.newFixedThreadPool` / `newSingleThreadExecutor` / `newCachedThreadPool` / `newScheduledThreadPool` 创建线程池（CONCURRENCY-EXECUTORS）——默认无界队列 / 无界线程数会导致 OOM。
- 【强制】线程池一律**集中在 config 类以 Spring Bean 定义、注入使用**，禁止业务代码中散落 `new ThreadPoolExecutor` / `new ThreadPoolTaskExecutor`。Bean 定义必须显式设定全部参数（七参数语义不豁免）：
  - 线程数：CPU 密集型 ≈ N+1，IO 密集型 ≈ 2N（N = 核数），取值旁注释依据；数量必须设上限；
  - 队列**必须有界且设上限**（如 `LinkedBlockingQueue(200)`），禁止无界队列；
  - 拒绝策略显式指定（默认 `CallerRunsPolicy`，或按业务语义选择），禁止默认 abort 不处理；
  - 线程命名（自定义 `ThreadFactory`），便于 jstack 排障。
- 【强制】禁止裸 `new Thread(...)` 启动线程（CONCURRENCY-BARE-THREAD）。业务代码通过**构造注入 `Executor`** 或 `@Async("poolName")` 使用线程池，不得自行创建。
- IO 密集且无需背压控制的场景优先虚拟线程（`spring.threads.virtual.enabled=true` 或 `Thread.ofVirtual()`），不占用池化物理线程。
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

### DDD 轨补充（仅需求文档声明 DDD 分层时生效）

- `@Transactional` 标在 **application 层应用服务方法**上（用例 = 一个事务边界），显式 `rollbackFor = Exception.class`；domain 与 interfaces 层不出现事务注解。
- Controller 不返回 domain 聚合/实体：interfaces 层 DTO 出入参，application 负责模型转换。
- domain 纯净性：不依赖 infrastructure / 其他任何层，不用 Spring Web 注解；务实裁剪——允许 JPA `@Entity` 直接标注 domain 实体（避免双模型映射），但仓储必须"接口在 domain、实现在 infrastructure"（依赖倒置）。
- 外部服务调用一律封装在 infrastructure 的客户端类内，经防腐层转换为 domain 模型；domain/application 不出现 RestTemplate/WebClient/OkHttp 直接调用。

## 3a. 统一响应体与错误码（interfaces 层，RESTful API）

### RESTful 语义

- 路径名词复数、HTTP 动词表操作（GET 查 / POST 建 / PUT 全量改 / PATCH 局部改 / DELETE 删），资源嵌套表从属（`/api/lyrics/{id}/sources`）。
- HTTP 状态码表达**传输层**结果：2xx 成功、4xx 客户端错误（参数非法 / 资源不存在 / 未授权）、5xx 系统错误；**业务**结果由响应体 `code` 表达，两者不混用——不出现"HTTP 200 但 body 报参数错误"的设计。

### Controller 薄层与参数校验

- 【强制】Controller 是**薄层**：只做"接收请求 → 参数校验 → 调用 application/service → 包装响应壳"，方法体一般不超过 10 行；业务逻辑（业务分支、数据加工、事务边界、直接调用 Repository）一律下沉，Controller 出现 if/else 业务分支即职责越界信号。
- 【强制】参数校验用 Bean Validation：请求 DTO 字段标 `@NotNull` / `@NotBlank` / `@Size` / `@Pattern` / `@Min` / `@Max` 等约束注解，Controller 方法参数标 `@Valid`（嵌套对象在字段上递归标注 `@Valid`；分组校验用 `@Validated`）；禁止手写 if 判空校验链。
- 校验失败由全局异常处理器统一处理（`MethodArgumentNotValidException` → HTTP 400 + 参数错误码，`errors` 逐字段列出问题），不散落在各 Controller。

### 统一响应壳 ApiResultDTO\<T\>

- 【强制】所有接口一律返回 `ApiResultDTO<T>`（四字段：`Integer code`、`String message`、`T data`、`List<ErrorInfo> errors`），禁止裸返回 `List` / `Entity` / `Map`。
- 成功：`code=0 && message="success" && errors` 为空，`data` 承载数据；统一用静态工厂 `ApiResultDTO.success(data)` 构造，不散落手写。
- 失败：`code=1`（默认；可按错误码细分业务码）`&& message="failed"`（默认值）`&& errors` 非空，`data=null`；统一用 `ApiResultDTO.fail(...)`。
- 【强制】Controller 不自行 try/catch 拼响应壳——全局异常处理器 `@RestControllerAdvice` 统一兜底：业务异常映射对应错误码，未知异常统一映射 `SYSTEM_1000`。
- 分页等复合数据的内层结构另行定义，外层壳不变。

### ErrorInfo 与错误码

- `ErrorInfo` 三字段：`String errCode`、`String msgCn`、`String msgEn`（双语文案与 Android 端 `values-en` 对齐）。
- 【强制】errCode 全部集中定义在**单一来源**：推荐 `ErrorCode` 枚举（属性：errCode / 默认 msgCn / 默认 msgEn）；需要跨端共享时由构建导出 json，禁止两端各自硬编码字符串。
- 错误码格式：`<功能前缀>_<4位数字>`（如 `LOGIN_1105`、`LYRIC_1201`、`SYSTEM_1000`），枚举内按功能模块分区并注释。
- 【强制】系统类错误（`SYSTEM_` 前缀：数据库崩溃、依赖服务不可用等）的 `msgCn`/`msgEn` 必须是固定文案（如"系统繁忙，请稍后再试" / "System busy, please try again later"），不得把异常详情（堆栈 / SQL / 内部路径）返回给用户——详情一律 `log.error` 留档（安全规约：防信息泄露）。
- 新增错误码属于接口契约变更，必须写入需求文档。

## 4. 命名与结构

- 类名 UpperCamelCase；常量 `UPPER_SNAKE_CASE`；方法/变量 lowerCamelCase；包名全小写。
- 【强制】缩写词在**类名中全大写**（DTO / VO / ACL / API / URL / ID 等），如 `LyricSearchDTO`、`UserDTO`，禁止 `XxxDto` / `XxxVo` 混写；在方法/变量中按单词处理（lowerCamelCase），如 `userId`、`parseUrl`，禁止 `userID` / `parseURL`。
- Service 接口与实现分文件，实现类后缀 `Impl`（或按项目既有后缀）。
- REST 接口路径名词复数 + 动作子资源（`/api/models/{id}`），遵循 `GET /api/hello` 既有契约风格。

## 5. 集合与通用

- 集合初始化指定容量（预估大小已知时）：`new ArrayList<>(expectedSize)`。
- `Arrays.asList` 产物不可增删；需要可变集合用 `new ArrayList<>(...)`。
- 遍历中不修改原集合（用 `Iterator.remove` / `removeIf` / 收集到新集合）。

## 6. 分层与依赖（总纲重申，按需求文档声明的轨执行）

- `app/backend/` 不得导入 `app/frontend/` 任何模块。
- **默认轨**：依赖单向 `web → service → repository`，禁止反向或跨层（Controller 不得直接注入 Repository）。
- **DDD 轨**：`interfaces → application → domain`；`infrastructure → domain`（依赖倒置，实现 domain 仓储接口）。【强制】`interfaces` 不得 import `infrastructure`；`application` 不得 import `interfaces`；`domain` 不依赖任何其他层。

## 7. 数据库规约（蓝本：阿里手册数据库章节，适配 PostgreSQL）

- 表名/字段名全小写下划线（`user_profile`），禁用数据库保留字；布尔字段 `is_xxx` 命名，状态类字段 `status` 并在注释中枚举取值。
- 每表必备主键 `id` 与时间字段 `created_at` / `updated_at`（由 JPA 审计或实体基类统一填充，不散在各 Service 手写）。
- 唯一约束必须建唯一索引（`uk_<表缩写>_<字段>`），普通索引 `idx_<表缩写>_<字段>`；索引命名含字段缩写便于排查。
- 分页查询必须显式排序字段，不允许依赖默认顺序；`@Query` 写 JPQL/SQL 时注明意图，禁止 `SELECT *` 式全列拉取。
- 多表关联超过 3 个表时禁止用一条大 SQL 硬 join——拆 Repository 查询 + 内存组装，或引入视图（需在需求文档声明）。

## 8. 单元测试规约（JUnit 5）

### 8.1 覆盖要求（强制）

- 【强制】**需求开发必须新增测试用例**：新增或修改的 Service 方法、Controller 接口，必须在同一次 diff 中新增对应测试（TEST-PAIRING，reviewer 按 diff 做实现/测试配对检查，新增实现无新增测试记 P1）。
- 【强制】**bugfix 必须补回归测试**：修复类变更至少新增一条覆盖修复场景的测试（先证 bug 存在，再证已修复）。
- 纯 DTO/常量/配置类变更可豁免配对，但需在需求文档"文件变更清单"中注明。

### 8.2 写法规约

- 测试类与被测类同包，命名 `XxxTest`；方法名表达"场景_期望"（`findAll_whenEmpty_returnsEmptyList`）。
- 一个测试方法只验证一个行为，结构 given / when / then 三段分明。
- 断言用 AssertJ（`assertThat`），禁止 `assertTrue(x.equals(y))` 这类失败信息为空的弱断言。
- 单元测试不依赖真实数据库/网络：Service 层 Mock 依赖（Mockito），Repository 层用 `@DataJpaTest`，全上下文用 `@SpringBootTest` 并注明必要性。
- 测试代码与生产代码适用同一份度量门禁，不为凑指标写空壳测试。
