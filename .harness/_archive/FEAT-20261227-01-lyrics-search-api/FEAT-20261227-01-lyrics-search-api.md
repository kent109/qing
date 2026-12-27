# FEAT-20261227-01 后端封装歌词搜索接口（供 Android 调用）

## 背景与目标

当前 `app/android` 的歌词搜索（`util/lyrics/LrcFetcher.kt` 的 `searchLyrics(artist, title)`）直接调用第三方服务 `https://lrclib.net/api/search`，存在三个问题：

1. 上游地址、超时、User-Agent 散落在客户端代码中，不可配置、不可统一治理；
2. 第三方服务的可用性、限流、字段变更风险直接暴露在客户端；
3. 上游失败时的错误语义无法与后端其他接口统一。

本次目标：在 `app/backend` 中封装一个歌词搜索 HTTP 接口 `GET /api/lyrics/search`，由后端代理调用 lrclib，按最新后端规范（`backend-java.md` §3a）输出统一响应壳与错误码，并做参数校验、结果过滤。本次只修改 backend 代码，不改 Android。

## 范围

**分层声明**：本次为外部服务封装，需要防腐败层（ACL），按 `backend-java.md` §0 采用 **DDD 四层轨**：`interfaces/`（HTTP 适配）→ `application/`（用例编排）→ `domain/`（值对象与端口）→ `infrastructure/`（上游实现）。新增顶层包 `interfaces/`、`application/`、`domain/`、`infrastructure/`，均在 `com.gemform.qing` 下；`interfaces` 下另设 `common` 子包承载统一响应壳、错误码与全局异常处理器（后续接口复用）。

**允许触碰的路径前缀（scopeRoots）**：

- app/backend/src/main/java/com/gemform/qing/domain/lyric/
- app/backend/src/main/java/com/gemform/qing/application/lyric/
- app/backend/src/main/java/com/gemform/qing/infrastructure/lyricfetcher/
- app/backend/src/main/java/com/gemform/qing/interfaces/lyric/
- app/backend/src/main/java/com/gemform/qing/interfaces/common/
- app/backend/src/test/java/com/gemform/qing/application/lyric/
- app/backend/src/test/java/com/gemform/qing/infrastructure/lyricfetcher/
- app/backend/src/test/java/com/gemform/qing/interfaces/lyric/
- app/backend/src/main/resources/application.yml（仅追加 qing.lyrics.* 配置）
- app/backend/src/main/java/com/gemform/qing/QingApplication.java（仅追加 @ConfigurationPropertiesScan）
- app/backend/pom.xml（仅追加 spring-boot-starter-validation 依赖，版本由 parent 管理）

**新增文件清单（全部为新增）**：

| 层 | 文件（相对 `app/backend/src/main/java/com/gemform/qing/`） | 职责 |
|---|---|---|
| domain | `domain/lyric/SearchQuery.java` | 查询值对象：artist/title/limit，空白归一化 + 业务校验（至少一项、limit 1..50） |
| domain | `domain/lyric/LyricsResult.java` | 结果值对象：id/trackName/artistName/albumName/duration/syncedLyrics |
| domain | `domain/lyric/LyricsSourcePort.java` | 上游端口：`sourceId()` + `search(SearchQuery)` |
| domain | `domain/lyric/LyricsParameterException.java` | 查询参数业务异常 → 400 / LYRIC_1101 |
| domain | `domain/lyric/LyricsSourceException.java` | 上游失败异常 → 503 / LYRIC_1102 |
| domain | `domain/lyric/CommonParameterException.java` | 通用参数异常（继承 LyricsParameterException）→ 400 / COMMON_1001；供 domain 直接被调用时的兜底校验，与 Bean Validation 边界校验语义一致 |
| application | `application/lyric/LyricsSearchService.java` | 应用服务接口（Service 接口与实现分文件） |
| application | `application/lyric/LyricsSearchServiceImpl.java` | 用例编排：构造 SearchQuery → 按 default-source-id 选源 → 过滤空 syncedLyrics → limit 截断 |
| infrastructure | `infrastructure/lyricfetcher/LyricsSourceProperties.java` | `@ConfigurationProperties(prefix="qing.lyrics")`：defaultSourceId + sources 列表（支持多源） |
| infrastructure | `infrastructure/lyricfetcher/LrclibRawResult.java` | lrclib 响应 record（容忍未知字段） |
| infrastructure | `infrastructure/lyricfetcher/LrclibSourceAdapter.java` | 端口实现（sourceId=lrclib）：RestClient + JdkClientHttpRequestFactory，带 User-Agent |
| interfaces/common | `interfaces/common/ApiResultDTO.java` | 统一响应壳（code/message/data/errors）+ success/fail 静态工厂 |
| interfaces/common | `interfaces/common/ErrorInfo.java` | 错误信息（errCode/msgCn/msgEn） |
| interfaces/common | `interfaces/common/ErrorCode.java` | 错误码枚举单一来源（COMMON_1001 / COMMON_1004 / LYRIC_1101 / LYRIC_1102 / SYSTEM_1000） |
| interfaces/common | `interfaces/common/GlobalExceptionHandler.java` | `@RestControllerAdvice`：BindException→400、LyricsParameterException→400、NoResourceFoundException→404、LyricsSourceException→503、Exception→500 |
| interfaces/lyric | `interfaces/lyric/LyricsSearchQueryDTO.java` | 请求 DTO：artist/title/limit + Bean Validation 注解 |
| interfaces/lyric | `interfaces/lyric/LyricsResultDTO.java` | 出参 DTO record，含 `from(domain)` 静态映射 |
| interfaces/lyric | `interfaces/lyric/LyricsController.java` | `GET /api/lyrics/search` 薄控制器 |

**测试文件（新增）**：

| 文件（相对 `app/backend/src/test/java/com/gemform/qing/`） | 覆盖 |
|---|---|
| `application/lyric/LyricsSearchServiceImplTest.java` | 空参数、limit 越界、多源选择、过滤空 syncedLyrics、limit 截断、空结果、上游异常上抛、无匹配源启动失败 |
| `infrastructure/lyricfetcher/LrclibSourceAdapterTest.java` | JDK `HttpServer` 本地打桩（A-7 兜底）：正常解析、空数组、非 2xx/IO 异常、未知字段容忍、URL/UA 断言、尾斜杠归一、失败日志不含歌词正文 |
| `interfaces/lyric/LyricsControllerTest.java` | standalone MockMvc + GlobalExceptionHandler：成功壳、空数组、缺参 400/LYRIC_1101、limit 非法 400/COMMON_1001、参数超长 400/COMMON_1001、上游失败 503/LYRIC_1102、未知异常 500/SYSTEM_1000、未匹配路由 404/COMMON_1004 |

**修改文件**：

| 文件 | 改动 |
|---|---|
| `app/backend/src/main/resources/application.yml` | 追加 qing.lyrics.default-source-id 与 qing.lyrics.sources 列表（当前仅 lrclib 一项），不改既有配置行 |
| `app/backend/src/main/java/com/gemform/qing/QingApplication.java` | 追加 `@ConfigurationPropertiesScan` 注解与 import（净增 2 行），启用 LyricsSourceProperties 绑定 |
| `app/backend/pom.xml` | 追加 `spring-boot-starter-validation` 依赖（`scope` 默认 compile，版本由 parent `spring-boot-starter-parent` 管理），不改动其他依赖 |

## 非目标

- 不修改 `app/android` 任何代码（Android 切换调用另行立项）。
- 不做缓存、限流、自动降级重试；多源切换只预留配置与选择能力，本次仅实现 lrclib 一个适配器。
- 不引入鉴权（与现有 `/api/hello` 一致，后续需要时再加）。
- 不落库；除 `spring-boot-starter-validation`（§3a 强制 Bean Validation 所需，版本由 parent 管理）外不新增其他依赖（Jackson 由 `spring-boot-starter-webmvc` 传递，测试用 JDK `HttpServer` 打桩无需额外依赖）。
- 不返回 `plainLyrics`（纯文本歌词），仅返回 `syncedLyrics`（与客户端当前使用一致）。

## 接口契约（本任务核心）

### 请求

`GET /api/lyrics/search?artist={artist}&title={title}&limit={limit}`

| 参数 | 必填 | 约束 | 说明 |
|---|---|---|---|
| artist | 与 title 至少一个非空白 | ≤200 字符 | 歌手名，trim 后传给上游 artist_name |
| title | 与 artist 至少一个非空白 | ≤200 字符 | 歌名，trim 后传给上游 track_name |
| limit | 否 | 1..50，默认 20 | 返回条数上限，Bean Validation 校验 |

### 成功响应（HTTP 200）

```json
{
  "code": 0,
  "message": "success",
  "data": [
    {
      "id": 7603058,
      "trackName": "Hey Jude",
      "artistName": "The Beatles",
      "albumName": "Singles",
      "duration": 426.0,
      "syncedLyrics": "[00:00.10] Hey Jude\n..."
    }
  ],
  "errors": []
}
```

- `data` 保持上游相关度顺序；`syncedLyrics` 空白（null 或 trim 后为空）的条目在应用层过滤；无结果返回空数组 `[]`（非 null）。
- 字段名与 Android `LrcSearchResult` 现有解析字段一致，后续切换调用无需改解析。

### 失败响应（HTTP 状态码 + 响应壳）

HTTP 状态码表达传输层结果，业务结果由 `code` 表达；失败时 `code=1`、`message="failed"`、`data=null`、`errors` 非空。

错误码编号规则：同一功能共用一个数字段并连续编号（歌词功能为 `LYRIC_11xx`，新增按序递增），通用参数错误用 `COMMON_1001`，通用框架错误用 `COMMON_1004`，未知异常用 `SYSTEM_1000`。

| 场景 | HTTP | errCode | msgCn / msgEn |
|---|---|---|---|
| artist 与 title 均为空白 | 400 | LYRIC_1101 | 请至少填写歌手或歌名 / Please provide artist or title |
| limit 非数字 / 越界 / 超长参数 | 400 | COMMON_1001 | 请求参数不合法 / Invalid request parameters |
| 上游超时 / 非 2xx / 解析失败 | 503 | LYRIC_1102 | 歌词服务暂不可用，请稍后重试 / Lyrics service unavailable, please try again later |
| 请求未匹配任何路由（`NoResourceFoundException`） | 404 | COMMON_1004 | 资源不存在 / Resource not found |
| 未知异常 | 500 | SYSTEM_1000 | 系统繁忙，请稍后再试 / System busy, please try again later |

> `COMMON_1004` 只用于保住框架层语义：新增 `@RestControllerAdvice` 的 `Exception` 兜底会把 `NoResourceFoundException` 升级为 500，必须显式映射回 404，避免改变既有路径的 404 行为。

示例（503）：

```json
{
  "code": 1,
  "message": "failed",
  "data": null,
  "errors": [
    {
      "errCode": "LYRIC_1102",
      "msgCn": "歌词服务暂不可用，请稍后重试",
      "msgEn": "Lyrics service unavailable, please try again later"
    }
  ]
}
```

### 上游调用

- 上游地址：`{source.base-url}/api/search`，查询参数 `track_name`（title 非空时）与 `artist_name`（artist 非空时），均 URL 编码；不传空参数。
- 请求头：`User-Agent` 取配置值。
- 超时：connect-timeout / read-timeout 取配置值，超时统一映射 LYRIC_1102。默认值按实测取 `15s` / `30s`：lrclib 单次 `/api/search` 响应 83KB~482KB，本机到上游的 TCP/TLS 握手与传输耗时波动极大（0.5s~21s，A-12），2s/5s 的初值会把正常请求误判为超时。
- 解析：使用 RestClient 的 Jackson 3 消息转换器；上游新增未知字段不得导致解析失败。

### 配置（支持多源切换）

```yaml
qing:
  lyrics:
    default-source-id: lrclib
    sources:
      - id: lrclib
        base-url: "https://lrclib.net"
        connect-timeout: 15s
        read-timeout: 30s
        user-agent: "Qing/1.0 (lyrics-search-proxy)"
```

- `default-source-id` 指定当前启用的源；`sources` 为源列表，每项含 id / base-url / connect-timeout / read-timeout / user-agent。
- 当前仅实现 `lrclib` 适配器（`sourceId()="lrclib"`）；后续新增源 = 新增适配器 Bean + 追加 sources 条目 + 改 default-source-id，接口契约不变。
- `default-source-id` 找不到对应适配器时应用启动失败（快速失败，日志给出缺失 id）。

## 涉及模块与接口变更

| 模块 / 文件 | 新增/修改 | 变更内容 | 验收要点 |
|---|---|---|---|
| `domain/lyric/SearchQuery.java` | 新增 record | 空白归一化（trim，null→空串）；at-least-one 校验；limit 默认 20、范围 1..50，越界抛 LyricsParameterException | 归一化/校验分支由 ServiceImplTest 覆盖 |
| `domain/lyric/LyricsResult.java` | 新增 record | 六字段不可变值对象 | 字段齐全、顺序固定 |
| `domain/lyric/LyricsSourcePort.java` | 新增接口 | `String sourceId()` + `List<LyricsResult> search(SearchQuery)`；不依赖 Spring/HTTP 类型 | 接口无框架 import |
| `domain/lyric/LyricsParameterException.java` | 新增异常 | 继承 RuntimeException | 映射 400 / LYRIC_1101 |
| `domain/lyric/LyricsSourceException.java` | 新增异常 | 继承 RuntimeException，message 不含歌词全文 | 映射 503 / LYRIC_1102 |
| `application/lyric/LyricsSearchService.java` | 新增接口 | `List<LyricsResult> search(String artist, String title, Integer limit)` | 接口与实现分文件 |
| `application/lyric/LyricsSearchServiceImpl.java` | 新增类 | 构造时校验 default-source-id 有实现；search：SearchQuery → 选源 → 过滤空 syncedLyrics → limit 截断 → 空集合 | ServiceImplTest 全覆盖 |
| `infrastructure/lyricfetcher/LyricsSourceProperties.java` | 新增 record | `@ConfigurationProperties(prefix="qing.lyrics")`：defaultSourceId + List<Source>（id/baseUrl/connectTimeout/readTimeout/userAgent） | 配置绑定成功 |
| `infrastructure/lyricfetcher/LrclibRawResult.java` | 新增 record | 上游响应映射：id/trackName/artistName/albumName/duration/syncedLyrics | 未知字段容忍 |
| `infrastructure/lyricfetcher/LrclibSourceAdapter.java` | 新增类 | sourceId=lrclib；RestClient 构造（baseUrl/超时/UA，**baseUrl 去掉尾部 `/` 再拼 `/api/search`，避免 `//`**）；GET /api/search；RestClientException→日志+ LyricsSourceException | AdapterTest 断言 URL/UA/异常/尾斜杠归一 || `interfaces/common/ApiResultDTO.java` | 新增 record | code/message/data/errors + `success(data)` / `fail(errors)` | 成功/失败壳字段正确 |
| `interfaces/common/ErrorInfo.java` | 新增 record | errCode/msgCn/msgEn | 三字段齐全 |
| `interfaces/common/ErrorCode.java` | 新增枚举 | 五项错误码 + HTTP 状态 + 双语文案 | 单一来源，无硬编码字符串 |
| `interfaces/common/GlobalExceptionHandler.java` | 新增类 | BindException→400/COMMON_1001（逐字段 errors）；CommonParameterException→400/COMMON_1001；LyricsParameterException→400/LYRIC_1101；**NoResourceFoundException→404/COMMON_1004**（保住框架层 404 语义，避免被 Exception 兜底升级为 500）；LyricsSourceException→503/LYRIC_1102（log.error 留档）；Exception→500/SYSTEM_1000（固定文案，log.error 带堆栈） | ControllerTest 覆盖各分支 |
| `interfaces/lyric/LyricsSearchQueryDTO.java` | 新增 record | artist/title `@Size(max=200)`，limit `@Min(1) @Max(50)`；Controller 用 `@Valid @ModelAttribute` 触发校验（§3a 强制 Bean Validation，由新增 `spring-boot-starter-validation` 提供，版本随 parent） | 绑定与校验生效 |
| `interfaces/lyric/LyricsResultDTO.java` | 新增 record | 六字段 + `from(LyricsResult)` | 字段与领域对象一致 |
| `interfaces/lyric/LyricsController.java` | 新增类 | `@Valid @ModelAttribute` 接参 → 调应用服务 → `LyricsResultDTO::from` → `ApiResultDTO.success`；方法体 ≤10 行、无业务分支 | CONTROLLER-THIN 合规 |
| `application.yml` | 修改（+8 行） | 追加 qing.lyrics.default-source-id 与 sources 列表 | 配置键存在 |
| `QingApplication.java` | 修改（+2 行） | 追加 `@ConfigurationPropertiesScan` | 配置绑定生效 |
| `pom.xml` | 修改（+4 行） | 追加 `spring-boot-starter-validation`（无 `<version>`，随 parent 管理） | §3a Bean Validation 可编译生效 |

> 拆分优先：全部新逻辑落在新建类；既有 `HelloController` 不改动。

## 功能需求（EARS）

| ID | 句式 | 需求语句 | MoSCoW |
|---|---|---|---|
| REQ-LYRIC-001 | Event-driven | WHEN 客户端以非空白 artist 或 title 调用 GET /api/lyrics/search，后端 shall 返回 HTTP 200 与 ApiResultDTO，code=0、message="success"、errors=[]、data 为结果数组。 | must |
| REQ-LYRIC-002 | Event-driven | WHEN 返回结果，后端 shall 使每个元素含 id/trackName/artistName/albumName/duration/syncedLyrics 六字段。 | must |
| REQ-LYRIC-003 | Unwanted | IF artist 与 title 均为空白（或缺失），THEN 后端 shall 返回 HTTP 400、code=1、errors 含 LYRIC_1101。 | must |
| REQ-LYRIC-004 | Event-driven | WHEN 请求带 limit，后端 shall 仅接受 1..50 的整数，缺省取 20。 | must |
| REQ-LYRIC-005 | Unwanted | IF limit 为非数字或超出 1..50（或 artist/title 超长），THEN 后端 shall 返回 HTTP 400、code=1、errors 含 COMMON_1001。 | must |
| REQ-LYRIC-006 | Event-driven | WHEN 后端请求上游，后端 shall 以 trim 后的 title 作为 track_name、artist 作为 artist_name（为空则不传），并带配置的 User-Agent。 | must |
| REQ-LYRIC-007 | Event-driven | WHEN 上游返回结果数组，后端 shall 过滤 syncedLyrics 空白条目、保持上游顺序、按 limit 截断。 | must |
| REQ-LYRIC-008 | Event-driven | WHEN 上游无匹配结果，后端 shall 返回 HTTP 200、code=0、data=[]。 | must |
| REQ-LYRIC-009 | Unwanted | IF 上游超时、非 2xx 或解析失败，THEN 后端 shall 返回 HTTP 503、code=1、errors 含 LYRIC_1102，且文案为固定双语提示。 | must |
| REQ-LYRIC-010 | Unwanted | IF 发生未知异常，THEN 后端 shall 返回 HTTP 500、code=1、errors 含 SYSTEM_1000，固定文案且不包含堆栈/SQL/内部路径。 | must |
| REQ-LYRIC-011 | Ubiquitous | 后端 shall 通过 qing.lyrics.default-source-id 与 qing.lyrics.sources[].* 配置上游与超时，并支持按 sourceId 选择适配器。 | must |
| REQ-LYRIC-012 | Unwanted | IF 上游调用失败，THEN 后端 shall 记录含 artist/title/limit 的 WARN 日志，且不打印 syncedLyrics 正文。 | must |
| REQ-LYRIC-013 | Ubiquitous | 后端 shall 仅新增 `spring-boot-starter-validation`（§3a Bean Validation 强制项，版本随 parent），其余不引入新依赖；HTTP 调用使用 Spring RestClient，JSON 使用其 Jackson 3 消息转换器。 | must |
| REQ-LYRIC-014 | Ubiquitous | 后端 shall 容忍上游响应中的未知字段（忽略），不因字段增减而解析失败。 | must |
| REQ-LYRIC-015 | Unwanted | IF default-source-id 无对应适配器实现，THEN 应用 shall 启动失败并输出明确错误（快速失败）。 | must |
| REQ-LYRIC-016 | Unwanted | IF 请求路径未匹配任何路由（`NoResourceFoundException`），THEN 后端 shall 返回 HTTP 404、code=1、errors 含 COMMON_1004，不得被全局兜底升级为 500。 | must |
| REQ-LYRIC-017 | Ubiquitous | 配置项 `qing.lyrics.sources[].base-url` 带尾部 `/` 时，后端 shall 归一化后再拼 `/api/search`，不得产生 `//api/search`。 | must |

## 验收标准（必须可执行）

- [ ] 给定 `mvn test` 基线绿，当发送 `GET /api/lyrics/search?artist=The+Beatles&title=Hey+Jude` 时，断言 HTTP 200、`$.code=0`、`$.message="success"`、`$.errors` 为空数组、`$.data[0].trackName` 存在。验证：`LyricsControllerTest.search_whenValidRequest_returnsSuccessShellWithData`。
- [ ] 给定成功响应，当检查 data 元素时，断言恰好含 id/trackName/artistName/albumName/duration/syncedLyrics 六字段（不含 plainLyrics）。验证：同上用例 `jsonPath("$.data[0].plainLyrics").doesNotExist()`。
- [ ] 给定 artist 与 title 均缺失，当发送 `GET /api/lyrics/search` 时，断言 HTTP 400、`$.code=1`、`$.data` 为 null、`$.errors[0].errCode="LYRIC_1101"`。验证：`LyricsControllerTest.search_whenBothParamsBlank_returns400Lyric1101`。
- [ ] 给定 artist 与 title 均为空白字符串，当发送 `GET /api/lyrics/search?artist=&title=` 时，断言同上（400 / LYRIC_1101）。验证：`LyricsSearchServiceImplTest.search_whenBothBlank_throwsLyricsParameterException` + ControllerTest。
- [ ] 给定 limit=0，当发送请求时，断言 HTTP 400、`$.errors[0].errCode="COMMON_1001"`。验证：`LyricsControllerTest.search_whenLimitOutOfRange_returns400Common1001`。
- [ ] 给定 limit=51 与 limit=abc，当发送请求时，断言同上（400 / COMMON_1001）。验证：同上用例参数化覆盖。
- [ ] 给定 limit 缺省，当服务处理时，断言默认取 20。验证：`LyricsSearchServiceImplTest.search_whenLimitNull_usesDefault20`。
- [ ] 给定上游返回 3 条结果（其中 1 条 syncedLyrics 为空白）且 limit=2，当服务处理时，断言返回 2 条、不含空白 syncedLyrics、顺序与上游一致。验证：`LyricsSearchServiceImplTest.search_whenSyncedLyricsBlank_filtersAndKeepsOrder`。
- [ ] 给定上游返回空数组，当服务处理时，断言返回空集合（非 null）。验证：`LyricsSearchServiceImplTest.search_whenSourceReturnsEmpty_returnsEmptyList`。
- [ ] 给定上游返回 500，当适配器处理时，断言抛出 LyricsSourceException。验证：`LrclibSourceAdapterTest.search_whenUpstreamFails_throwsLyricsSourceException`。
- [ ] 给定上游超时（IO 异常），当适配器处理时，断言统一抛出 LyricsSourceException。验证：`LrclibSourceAdapterTest.search_whenUpstreamIoFails_throwsLyricsSourceException`。
- [ ] 给定上游响应含未知字段（instrumental/hasWordSync/plainLyrics/lyricsfile），当适配器解析时，断言正常解析且已知字段值正确。验证：`LrclibSourceAdapterTest.search_whenPayloadHasUnknownFields_ignoresThem`。
- [ ] 给定适配器发起请求，当断言请求时，断言 URL 为 `/api/search` 且含 `track_name`/`artist_name`（空白参数不出现），请求头含配置的 User-Agent。验证：`LrclibSourceAdapterTest.search_whenRequestBuilt_usesTrackAndArtistParamsAndUserAgent`。
- [ ] 给定上游调用失败，当适配器记录日志时，断言 WARN 日志含 artist/title/limit，且不含 syncedLyrics 正文。验证：`LrclibSourceAdapterTest.search_whenUpstreamFails_logsContextWithoutLyrics`（Logback ListAppender）。
- [ ] 给定上游抛 LyricsSourceException，当请求到达 controller 时，断言 HTTP 503、`$.code=1`、`$.errors[0].errCode="LYRIC_1102"`、`$.errors[0].msgCn` 为固定文案。验证：`LyricsControllerTest.search_whenUpstreamFails_returns503Lyric1102`。
- [ ] 给定未知异常（服务抛 IllegalStateException），当请求到达 controller 时，断言 HTTP 500、`$.errors[0].errCode="SYSTEM_1000"`、响应体不含异常 message。验证：`LyricsControllerTest.search_whenUnexpectedException_returns500System1000`。
- [ ] 给定配置两个 source（lrclib 与 mock）且 default-source-id=lrclib，当服务搜索时，断言只调用 lrclib 适配器。验证：`LyricsSearchServiceImplTest.search_whenMultipleSources_selectsDefaultSource`。
- [ ] 给定 default-source-id 无对应适配器，当构造服务时，断言抛 IllegalStateException。验证：`LyricsSearchServiceImplTest.construct_whenDefaultSourceMissing_throwsIllegalState`。
- [ ] 给定 application.yml，当检查配置时，断言 `qing.lyrics.default-source-id`、`qing.lyrics.sources[0].id/base-url/connect-timeout/read-timeout/user-agent` 六个键均存在。验证：对每个键各跑一次 `Select-String -Path app/backend/src/main/resources/application.yml -Pattern "<键名>"`，均命中 ≥1 行（不采用合并 pattern 计行数的代理判据）。
- [ ] 给定 `qing.lyrics.sources[0].base-url` 以 `/` 结尾（如 `https://lrclib.net/`），当适配器构造请求 URI 时，断言 path 为 `/api/search` 且不含 `//api/search`。验证：`LrclibSourceAdapterTest.search_whenBaseUrlHasTrailingSlash_usesSingleSlashPath`。
- [ ] 给定请求路径未匹配任何路由（`NoResourceFoundException`），当全局异常处理器处理时，断言 HTTP 404、`code=1`、`errors[0].errCode="COMMON_1004"`。验证：`LyricsControllerTest.handleNoResourceFound_whenUnmappedPath_returns404Common1004`。
- [ ] 给定 application.yml，当检查超时默认值时，断言 `qing.lyrics.sources[0].connect-timeout=15s`、`read-timeout=30s`（与 A-12 实测依据一致）。验证：`Select-String -Path app/backend/src/main/resources/application.yml -Pattern "connect-timeout|read-timeout"` 输出含 `15s` 与 `30s`。
- [ ] 给定 artist 长度 201 字符，当发送请求时，断言 HTTP 400、`$.errors[0].errCode="COMMON_1001"`（Bean Validation 边界拦截，服务未被调用）。验证：`LyricsControllerTest.search_whenArtistTooLong_returns400Common1001`。
- [ ] 给定本次变更，当执行 `mvn test` 时，断言退出码 0。验证：`mvn test`。
- [ ] 给定本次变更，当执行 `mvn spotless:check` 时，断言退出码 0。验证：`mvn spotless:check`。
- [ ] 给定本次变更，当检查依赖时，断言 pom.xml 仅新增 `spring-boot-starter-validation` 一项（无 `<version>`），无其他依赖改动。验证：`git diff app/backend/pom.xml` 仅含该 artifactId。

## 非功能需求

| category | target |
|---|---|
| performance | 单次搜索后端处理（不含上游网络）p95 < 50ms；connect-timeout 默认 15s、read-timeout 默认 30s，可配置（取值依据 A-12 的实测分布） |
| reliability | 上游超时/非 2xx/解析失败统一 503 + LYRIC_1102；后端自身不因上游失败返回 500；未知异常 500 + SYSTEM_1000 |
| security | 不打印歌词正文；系统错误不返回堆栈/SQL/内部路径；User-Agent 可配置；无鉴权（与 /api/hello 一致） |
| compatibility | data 元素字段名与 Android 现有解析一致（id/trackName/artistName/albumName/duration/syncedLyrics） |
| maintainability | 新代码全部位于四个新顶层包（interfaces 含 common 子包）；类 ≤15 方法、≤300 有效行、方法 ≤50 行、圈复杂度 ≤10；Service 接口与实现分文件 |

## 假设清单

| ID | 假设 | 依据 | 若错误的影响 |
|---|---|---|---|
| A-1 | [假设] lrclib `/api/search` 支持 `track_name` + `artist_name` 组合查询 | 实测 `?track_name=Hey+Jude&artist_name=The+Beatles` 返回结果 | 改用 `q` 拼接，URL 构造微调 |
| A-2 | [假设] 响应壳字段名 code/message/data/errors 与 `backend-java.md` §3a 完全一致 | 规范原文 | 与前端/Android 约定不一致需调整 |
| A-3 | [已决] 错误码取值 COMMON_1001 / COMMON_1004 / LYRIC_1101 / LYRIC_1102 / SYSTEM_1000；同一功能共用数字段连续编号（用户指定），通用参数与系统段保留 COMMON_10xx / SYSTEM_10xx | 用户反馈"同一功能不要浪费号段"；规范格式 `<前缀>_<4位数字>` | 需全局统一重编号 |
| A-4 | [假设] 上游失败统一 503（不区分超时与上游 5xx） | 用户确认 | 需拆分错误码与状态码 |
| A-5 | [假设] `@Valid @ModelAttribute` 对 record 请求 DTO 的绑定与校验在 Spring Boot 4.1.2 可用 | Spring 6.1+ 支持 record 构造器绑定 | 若不可用，请求 DTO 改为可变 class（字段与注解不变） |
| A-6 | [假设] Jackson 3 消息转换器默认忽略未知字段；已按兜底方案在 `LrclibRawResult` 显式加 `@JsonIgnoreProperties(ignoreUnknown = true)`，不依赖转换器默认值 | Spring Boot 默认关闭 FAIL_ON_UNKNOWN_PROPERTIES | 若注解不可用，改为自定义反序列化或 `Map` 取值 |
| A-7 | [假设] 适配器自建 `JdkClientHttpRequestFactory` 会覆盖 `MockRestServiceServer` 绑定，故测试改用 JDK `com.sun.net.httpserver.HttpServer` 本地打桩（A-7 兜底路径） | 自测阶段核验 | 若 HttpServer 打桩不稳定，改为可注入 `ClientHttpRequestFactory` 的设计 |
| A-8 | [假设] artist/title 上限 200 字符满足业务 | 常规歌名/歌手名长度 | 调整 @Size 上限 |
| A-9 | [假设] `qing.lyrics.default-source-id` 键名可被后续多源方案沿用 | 用户要求支持多源切换 | 改键名需同步配置与文档 |
| A-10 | [假设] 本次仅后端改动，Android 切换调用另行立项 | 用户明确"暂时只修改 backend 代码" | 需追加 Android 改动与联调验收 |
| A-11 | [已决] 新增 `spring-boot-starter-validation`（4.1.2，Maven Central 有该构件）以满足 §3a Bean Validation 强制要求；`spring-boot-starter-webmvc` 本身不传递 validation | coder 核验本地 `~/.m2` 无 jakarta.validation / hibernate-validator 8+ / starter-validation；webfetch 确认 Central 存在 4.1.2 pom | 若构建环境离线取不到构件，回退为 domain 手工校验（删 pom 依赖 + DTO 注解），错误码契约不变 |
| A-12 | [已决] 默认超时取 `connect-timeout: 15s` / `read-timeout: 30s`（初稿 2s/5s 偏小，二稿 5s/30s 的 connect 仍偏小） | 本机人工验证两轮实测：① 直连 lrclib 同一 URL 6 次全部 200，耗时 0.5s~16.5s（83KB 响应），说明握手/传输耗时波动远大于初值；② 经后端 7 次失败中 **4 次为 `HttpConnectTimeoutException`（连接超时）、3 次为读超时（30s 断流）**，连接超时是当前 503 的主因，故 connect 提到 15s；read 保持 30s（覆盖 83KB~482KB 传输） | 若后续上游变快或加缓存，可回调默认值（仅改配置）；最坏单请求占用线程 45s |

## 风险与回滚方案

| ID | 风险 | 概率/影响 | 回滚方案 |
|---|---|---|---|
| R-1 | 统一响应壳与最新规范理解偏差（如 errors 空值/字段名） | 中/中 | reviewer 按 §3a 审查；调整 ApiResultDTO/ErrorInfo 定义即可，接口路径不变 |
| R-2 | RestClient + JdkClientHttpRequestFactory 超时行为差异 | 低/中 | AdapterTest 覆盖超时路径；必要时换 ClientHttpRequestFactory 实现 |
| R-3 | 多源配置预留过度设计 | 低/低 | 保持 sources 列表与 default-source-id，不新增路由器；后续按需演进 |
| R-4 | 上游限流导致频繁 503 | 中/中 | 本次不做缓存；后续加缓存层，接口契约不变 |
| R-5 | record 请求 DTO 绑定失败 | 低/低 | 改为可变 class，验收标准不变 |
| R-6 | 新增 `spring-boot-starter-validation` 首次构建需联网下载，离线构建环境失败 | 低/中 | 回退 domain 手工校验（删 pom 依赖与 DTO 注解），HTTP 状态与 errCode 契约不变 |
| R-7 | `@Valid @ModelAttribute` 与 domain `SearchQuery` 双重校验产生语义分歧（字段级 400/COMMON_1001 vs 业务级 400/LYRIC_1101） | 低/低 | 边界只拦字段级（长度、范围、类型），跨字段业务规则只在 domain；GlobalExceptionHandler 按异常类型区分映射 |

## 外部参考

- **backend-java.md §3a（2026-12-27 更新）**（来源：`.harness/specs/code/backend-java.md`）：统一响应壳 ApiResultDTO<T>（code/message/data/errors）、ErrorInfo 三字段、ErrorCode 枚举单一来源、Controller 薄层 + Bean Validation、HTTP 状态与业务 code 分离。本次严格按此实现。
- **lrclib API 实测**（来源：webfetch 实测响应）：`GET https://lrclib.net/api/search?track_name=Hey+Jude&artist_name=The+Beatles` 返回 JSON 数组，元素含 id/name/trackName/artistName/albumName/duration/instrumental/hasWordSync/plainLyrics/syncedLyrics/lyricsfile；上游要求带 User-Agent。仅引用字段名用于映射，不粘贴原始响应。

## 待确认的设计点（已按用户回复收敛）

| # | 设计点 | 结论 |
|---|---|---|
| 1 | 响应是否含 plainLyrics | 用户确认：不含 |
| 2 | RESTful 响应与错误码 | 按最新 §3a：ApiResultDTO 壳 + ErrorCode 枚举（COMMON_1001/COMMON_1004/LYRIC_1101/LYRIC_1102/SYSTEM_1000） |
| 3 | limit 范围 | 用户确认：默认 20、1..50 |
| 4 | 上游查询参数 | 用户确认：track_name + artist_name 拼接传给上游 |
| 5 | 鉴权 | 用户确认：暂不加，后续再加 |
| 6 | 多源配置 | 用户确认：qing.lyrics.sources[].id/base-url/...，当前默认 lrclib，支持按 default-source-id 切换 |
| 7 | Bean Validation 依赖缺失（`spring-boot-starter-webmvc` 不传递 validation） | 主 Agent 决定：新增 `spring-boot-starter-validation`（§3a 为强制项），不采用"删依赖、domain 手工校验"的降级方案；错误码与状态码契约不变 |

## 机器可读澄清块

```json clarify-request
{
  "requestId": "CLARIFY-20261227-01",
  "status": "closed",
  "understandingConfirmed": true,
  "questions": [
    {
      "id": "Q1",
      "priority": "P1",
      "title": "响应是否只含六字段（不含 plainLyrics）",
      "dimension": "interface-contract",
      "options": ["仅六字段", "追加 plainLyrics"],
      "recommended": "仅六字段",
      "answered": true,
      "answer": "仅六字段"
    },
    {
      "id": "Q2",
      "priority": "P1",
      "title": "RESTful 响应与错误码设计",
      "dimension": "interface-contract",
      "options": ["ApiResultDTO 壳 + ErrorCode 枚举", "裸返回 List + Map 错误"],
      "recommended": "ApiResultDTO 壳 + ErrorCode 枚举",
      "answered": true,
      "answer": "按 backend-java.md §3a 统一响应壳与错误码"
    },
    {
      "id": "Q3",
      "priority": "P2",
      "title": "limit 默认值与范围",
      "dimension": "interface-contract",
      "options": ["默认 20，范围 1..50", "其他"],
      "recommended": "默认 20，范围 1..50",
      "answered": true,
      "answer": "默认 20，范围 1..50"
    },
    {
      "id": "Q4",
      "priority": "P1",
      "title": "上游查询参数",
      "dimension": "interface-contract",
      "options": ["track_name+artist_name", "q 拼接"],
      "recommended": "track_name+artist_name",
      "answered": true,
      "answer": "track_name+artist_name 拼接传给三方"
    },
    {
      "id": "Q5",
      "priority": "P2",
      "title": "配置键命名与多源切换",
      "dimension": "config",
      "options": ["qing.lyrics.sources[].id + default-source-id", "单一 lrclib 前缀"],
      "recommended": "qing.lyrics.sources[].id + default-source-id",
      "answered": true,
      "answer": "sources.id=lrclib，base-url 等字段，支持多源切换"
    },
    {
      "id": "Q6",
      "priority": "P2",
      "title": "接口是否需要鉴权",
      "dimension": "security",
      "options": ["暂不需要", "需要"],
      "recommended": "暂不需要",
      "answered": true,
      "answer": "暂时无鉴权，后续再加"
    }
  ],
  "defaultAssumptions": [
    {
      "id": "A-1",
      "content": "lrclib 支持 track_name + artist_name 组合查询",
      "basis": "实测响应",
      "impactIfWrong": "改用 q 拼接，URL 构造微调"
    },
    {
      "id": "A-4",
      "content": "上游失败统一 503",
      "basis": "用户确认",
      "impactIfWrong": "拆分错误码与状态码"
    },
    {
      "id": "A-10",
      "content": "本次仅后端改动，Android 切换另行立项",
      "basis": "用户明确“暂时只修改 backend 代码”",
      "impactIfWrong": "需追加 Android 改动与联调验收"
    }
  ],
  "blockedUntilAnswered": []
}
```
