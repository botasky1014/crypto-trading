# 版本兼容性验证

本文件记录版本组合的实测结论，对应 design.md 2.2 的 A4 和第 15 节的 Q1、Q7。

## P0-T06：Boot 4.1 + Spring Cloud 2025.1 + Spring Cloud Alibaba 2025.1（2026-11-23）

**结论：兼容，A4 成立。** 示例服务 `hello` 启动正常、注册到 Nacos、配置可以动态刷新，启动日志里没有 Spring 或 Nacos 的 WARN / ERROR，Spring Cloud 的兼容性校验通过。不需要退回 Boot 4.0.x。

### 实际版本组合

| 组件 | 版本 | 来源 |
| --- | --- | --- |
| JDK | Temurin 25.0.5.1 | Gradle Toolchain |
| Spring Boot | 4.1.3 | `libs.versions.toml` |
| Spring Framework | 7.0.11 | Boot BOM |
| Spring Cloud | 2025.1.5（`spring-cloud-commons` / `spring-cloud-context` 5.0.5） | Spring Cloud BOM |
| Spring Cloud Alibaba | 2025.1.0.0（`spring-cloud-starter-alibaba-nacos-discovery` / `-config`） | SCA BOM |
| Nacos 客户端 | 3.1.1 | SCA BOM |
| Nacos 服务端 | 3.3.0（`nacos/nacos-server:v3.3.0`，单机，开启鉴权） | Compose `core` |
| Tomcat | 11.0.27 | Boot BOM |
| Jackson | 3.1.8 | Boot BOM |

SCA 2025.1.0.0 的 starter 声明依赖 `spring-cloud-commons` / `spring-cloud-context` 5.0.0，Gradle 按"取最高版本"解析为 Spring Cloud 2025.1.5 对应的 5.0.5（`./gradlew :services:hello:dependencies --configuration runtimeClasspath` 中显示 `5.0.0 -> 5.0.5`）。没有被降级。

Nacos 客户端 3.1.1 比服务端 3.3.0 旧，属于官方支持的"旧客户端连新服务端"，通过 gRPC（9848）连接正常。

### 验证过程

前提：`scripts/dev.sh up core`。它会创建命名空间 `dev`，并发布初始配置 `deploy/nacos/dev/hello.yaml`（`hello.greeting: Hello from Nacos`）。

| 检查项 | 方法 | 结果 |
| --- | --- | --- |
| 启动 | `./gradlew :services:hello:bootRun` | `Started HelloApplication in 1.22 seconds`；没有 Spring 或 Nacos 的 WARN / ERROR（JDK 的 `Unsafe` 提示见下文） |
| 兼容性校验确实生效 | 用 `--spring.cloud.compatibility-verifier.compatible-boot-versions=3.5.x` 启动 | 启动失败：`Spring Boot [4.1.3] is not compatible with this Spring Cloud release train`。说明校验在运行，正常启动时是通过了校验，而不是没有执行 |
| 读取 Nacos 配置 | `curl -s localhost:8090/hello` | `{"greeting":"Hello from Nacos"}` |
| 服务注册 | 日志 `nacos registry, DEFAULT_GROUP hello 192.168.188.153:8090 register finished`；Nacos API `GET /nacos/v3/admin/ns/instance/list?namespaceId=dev&serviceName=hello` | 实例 `healthy: true`、`ephemeral: true`。控制台 http://localhost:8849 的"服务列表"（命名空间 `dev`）中同样可以看到 |
| 动态刷新 | 不重启服务，通过 Nacos API（与控制台"编辑配置"相同）把 `hello.greeting` 改为 `Changed without restart`，再 `curl` | 约 1 秒内返回新值；日志 `Refresh keys changed: [hello.greeting]` |
| 虚拟线程 | `spring.threads.virtual.enabled: true` | 请求由 `tomcat-handler-*` 虚拟线程处理 |

验证结束后已把 `hello.greeting` 恢复为初始值。

### 实现上需要注意的地方

- **动态刷新用可变的 `@ConfigurationProperties` 类。** Spring Cloud 收到配置变化后，会对 `@ConfigurationProperties` bean 重新绑定。重新绑定靠 setter，用构造器绑定的 record 不会更新，要么改用普通类，要么加 `@RefreshScope`。`hello` 用的是普通类（`HelloProperties`）。
- **单元测试里关掉 Nacos。** `spring.config.import: nacos:hello.yaml` 是必选导入，Nacos 不可用时启动直接失败（这是想要的效果）。不连 Nacos 的切片测试（`@WebMvcTest`）要设置 `spring.cloud.nacos.config.enabled=false`、`spring.cloud.nacos.discovery.enabled=false`、`spring.config.on-not-found=ignore`。
- **Nacos 鉴权。** 服务端开启了鉴权。服务使用最小权限账号 `svc-dev`（配置只读、注册读写），密码是 `.env.local` 的 `NACOS_SERVICE_PASSWORD`，由 `bootRun` 自动读取。账号划分和权限实测见 P0-T06 的说明。改用 `svc-dev` 后重新验证过：启动、注册（`healthy: true`）、动态刷新都正常。
- **JDK 的 `sun.misc.Unsafe` 提示。** 启动时 stderr 有 4 行 `WARNING: A terminally deprecated method in sun.misc.Unsafe has been called ...`，来自 nacos-client 内部打包的 Guava（`com.alibaba.nacos.shaded.com.google.common...`）。这是 JDK 25 对已弃用 API 的提示，不影响运行，也不是 Spring Cloud 兼容性问题。将来某个 JDK 版本移除这些方法时，需要 nacos-client 升级。

## P1-T02：MyBatis-Plus 测试切片（Q7）与 Spring Security 7（2026-11-26）

**结论：MyBatis-Plus 3.5.18.1 有 Boot 4 专用的测试切片，注解是 `@MybatisPlusTest`**（包 `com.baomidou.mybatisplus.test.autoconfigure`），在 `mybatis-plus-spring-boot4-starter-test` 里。用不着 `@SpringBootTest` 这种替代做法。

### MyBatis-Plus 的 Boot 4 模块

| 用途 | artifact（版本由 `mybatis-plus-bom` 管理） |
| --- | --- |
| 运行时 | `com.baomidou:mybatis-plus-spring-boot4-starter`（依赖 MyBatis 3.5.19、mybatis-spring 4.1.0） |
| 分页、防全表更新删除插件 | `com.baomidou:mybatis-plus-jsqlparser`（JSqlParser 5.4）。3.5.9 起这两个插件从核心包移到这里，不加这个依赖就找不到类 |
| 测试切片 | `com.baomidou:mybatis-plus-spring-boot4-starter-test`（`@MybatisPlusTest`、`@AutoConfigureMybatisPlus`） |

`mybatis-plus-boot-starter`、`mybatis-plus-spring-boot3-starter` 是 Boot 2 / 3 用的，不要引错。

### Mapper 测试的写法（各服务照此编写）

```java
@MybatisPlusTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class XxxMapperTest {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));
    ...
}
```

- 放在 `integrationTest` 测试套件里（需要 Docker）。依赖有 `mybatis-plus-spring-boot4-starter-test`、`spring-boot-testcontainers`、`testcontainers-junit-jupiter`、`testcontainers-postgresql`（Testcontainers 2.0.5 的类是 `org.testcontainers.postgresql.PostgreSQLContainer`），运行时还要 `postgresql` 和 `flyway-database-postgresql`。
- 切片会导入 DataSource、事务、MyBatis-Plus 和 Flyway（可选）的自动配置。表结构由服务自己的 Flyway 脚本创建，和生产一致。每个测试在一个事务里执行，结束后回滚。
- 必须写 `@AutoConfigureTestDatabase(replace = NONE)`，否则切片会去找嵌入式数据库。
- 测试源码里要有一个 `@SpringBootConfiguration`（服务的启动类就行），切片从它所在的包开始扫描 `@Mapper`。
- common-mybatis 把自己的自动配置注册给了 `@MybatisPlusTest`（`META-INF/spring/com.baomidou.mybatisplus.test.autoconfigure.AutoConfigureMybatisPlus.imports`），所以切片里的插件和审计字段自动填充和服务里一样。
- 实测（`libs/common-mybatis` 的 `SampleItemMapperTest`，7 个测试）：
  - 插入、更新时自动填充；
  - `TIMESTAMPTZ` 和 `Instant` 互相转换不丢失精度（微秒）；
  - `NUMERIC(38,18)` 和 `BigDecimal` 互相转换正确；
  - 乐观锁冲突时返回 0 行；
  - 分页的总数和偏移正确；
  - 全表 `UPDATE` / `DELETE` 被拒绝。
  
  日志里没有 MyBatis-Plus、Flyway、Testcontainers 的警告（只有 JDK 提示 Mockito 动态加载了 agent）。
- **注意一级缓存：** 同一个事务（同一个 SqlSession）里对同一行执行两次 `selectById`，返回的是同一个对象。所以测试乐观锁冲突时，要自己构造一个持有旧 `version` 的实体，模拟另一个写入者；再查一次不能得到"旧数据"。

### Spring Security 7（Boot 4.1.3 自带）的行为变化

这些变化在写测试和排查问题时会碰到：

- **`FACTOR_BEARER` 权限。** 用 Bearer 令牌认证后，除了 `ROLE_*` / `SCOPE_*`，Spring Security 7 还会自动加一个 `FACTOR_BEARER` 权限，标记这次认证用的是哪种因素（7.0 的多因素认证模型）。`hasRole` 判断不受影响；断言权限列表时要把它过滤掉。
- **`WWW-Authenticate` 带资源元数据地址。** 401 响应头是 `Bearer resource_metadata="http://<host>/.well-known/oauth-protected-resource"`（RFC 9728）。框架会匿名提供这个元数据端点，内容是 `resource`、`bearer_methods_supported` 等，不含密钥。
- **`AuthenticationEntryPoint` / `AccessDeniedHandler` 会抛 `ServletException`。** 委托给 `BearerTokenAuthenticationEntryPoint` 的实现需要声明这个异常。
- Boot 4 的 starter 名称：运行时用 `spring-boot-starter-security-oauth2-resource-server`，测试用 `spring-boot-starter-security-oauth2-resource-server-test`（里面带 spring-security-test，提供 `jwt()`、`@WithMockUser`）。`@WebMvcTest` 会导入 `OAuth2ResourceServerAutoConfiguration`。
- 用真实 Keycloak 26.8.2 的令牌测过（`hello`，`issuer-uri` 取默认值）：签名校验、issuer 校验、角色映射都正常，启动日志里没有 WARN（也没有 "generated security password"）。

## P1-T03：springdoc-openapi 与 Boot 4.1（2026-11-30）

**结论：springdoc-openapi 3.2.0 在 Boot 4.1.3 上可用。** account 的 `/v3/api-docs` 正常生成（OpenAPI 3.1），包含 `/api/me`、`/api/me/preferences` 和 OAuth2 授权码安全方案；启动日志没有 WARN。

| 版本 | 构建所用的 Boot（pom 的 parent） | 结论 |
| --- | --- | --- |
| 3.1.1 | 4.1.0 | 可用，但不是 4.1 线的最新版 |
| **3.2.0** | 4.1.2 | **选用** |
| 3.2.1（目前最新） | 4.2.0 | 以 Boot 4.2 为目标，暂不升级 |

- 用 `springdoc-openapi-bom` 导入 `platform/`，子项目不写版本。
- 业务服务只引入 `springdoc-openapi-starter-webmvc-api`（只有 `/v3/api-docs`，没有 Swagger UI）；Swagger UI 由 gateway 聚合（P1-T04）。
- **启动 WARN：** 没有显式设置 `springdoc.api-docs.enabled` 时，springdoc 启动会打印 `SpringDoc /v3/api-docs endpoint is enabled by default. To disable it in production...`。本项目的 `/v3/api-docs` 需要开着（gateway 聚合，design.md 8.2 允许匿名访问），所以在配置里显式写 `springdoc.api-docs.enabled: true`，WARN 就没有了。
- **Jackson 2 和 3 并存。** springdoc 3.2.0 依赖 swagger-core-jakarta 2.2.55，后者内部用 Jackson 2（`com.fasterxml.jackson.core:jackson-databind`，由 Boot BOM 统一到 2.21.8）生成 OpenAPI 文档；服务自己的接口仍由 Boot 的 Jackson 3（`tools.jackson.core:jackson-databind` 3.1.8）序列化。两者包名不同，互不影响。注解包 `com.fasterxml.jackson.annotation` 两个版本共用（`@JsonValue` 等照常生效）。

### MyBatis-Plus：自定义 INSERT 也会自动填充

`@Insert("INSERT ... ON CONFLICT (user_id) DO NOTHING") int insertIfAbsent(UserProfile profile)` 这样的自定义方法，只要实体是唯一参数（不加 `@Param`），MyBatis-Plus 同样会调用 `MetaObjectHandler.insertFill`，审计字段和 `version` 都会被填好（`AccountMapperTest` 验证）。所以"并发安全的首次创建"可以用 `ON CONFLICT DO NOTHING` 实现，不用"普通 INSERT + 捕获主键冲突"——后者在 PostgreSQL 里会让整个事务作废。

字段的 `null` 值默认不会被 `updateById` 写入（`FieldStrategy.NOT_NULL`）。需要能改回 `NULL` 的字段要加 `@TableField(updateStrategy = FieldStrategy.ALWAYS)`。

## P1-T04：Spring Cloud Gateway Server WebFlux 5.0.5（2026-11-30）

**结论：Spring Cloud Gateway 5.0.5（Spring Cloud 2025.1.5）、springdoc webflux-ui 3.2.0、Spring Cloud LoadBalancer 加 Nacos 服务发现，在 Boot 4.1.3 上可用。** gateway 启动没有 WARN / ERROR（处理方式见下面），`lb://account` 通过 Nacos 找到实例，动态刷新正常。

需要注意的地方（都已经在 gateway 里处理）：

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 下游收不到 `X-Forwarded-For` | Spring Cloud Gateway 5 只有在设置了 `spring.cloud.gateway.server.webflux.trusted-proxies` 时才添加 `X-Forwarded-*`；来源地址不在信任范围内时，还会删掉请求里已有的这些头 | 在 Nacos `gateway.yaml` 中设为回环地址加私有网段 |
| 限流的桶是"每个用户、每条路由"一个 | 自带的 `RedisRateLimiter` 的键是 `request_rate_limiter.{<路由 ID>.<键>}.tokens` / `.timestamp` | 写了 `UserRateLimiter`，复用同一个 Lua 脚本（bean `redisRequestRateLimiterScript`，参数依次是速率、容量、空字符串（表示用 Redis 的 `TIME`）、请求令牌数），键是 `gw:rl:{<sub>}:*` |
| 429 和 401 没有响应体 | `RequestRateLimiter` 和 Spring Security 都只设状态码，然后调用 `setComplete()` | 在最前面加一个 WebFilter，用响应装饰器补上 Problem Details |
| Swagger UI 的 OAuth2 回调地址不匹配 | springdoc 在 WebFlux 下把 Swagger UI 放在 `/webjars/swagger-ui/` | `springdoc.webjars.prefix` 设为空，Swagger UI 改到 `/swagger-ui/` |
| 启动时 ERROR `Unable to load io.netty.resolver.dns.macos.MacOSDnsServerAddressStreamProvider` | macOS 上缺少 Netty 的原生 DNS 解析库 | 只在 Mac 上构建时加 `io.netty:netty-resolver-dns-native-macos::osx-<架构>` |
| 启动时 3 条 WARN `HV000271: Using @Valid on a container (java.util.List) is deprecated`（routes / predicates / filters） | Hibernate Validator 9 对 Spring Cloud Gateway 自己的 `GatewayProperties` / `RouteDefinition` 的写法提示弃用 | 是库内部的写法，只把 `CascadingMetaDataBuilder` 这一个 logger 调到 ERROR；Spring Cloud Gateway 改掉之后删除这项设置（升级 Spring Cloud 时检查） |
| 用普通 `JsonMapper` 序列化 `ProblemDetail` 时，`code`、`traceId` 没有被展开到顶层 | 展开靠的是 `ProblemDetailJacksonMixin`，Boot 的 `JsonMapper` 里已经注册了（`JacksonAutoConfiguration.JsonProblemDetailsConfiguration`，条件只有 classpath 上有 `ProblemDetail`） | 生产代码注入 Boot 的 `JsonMapper`；单元测试自己 new 的 mapper 要手动加这个 mixin |

- 属性前缀是 `spring.cloud.gateway.server.webflux.*`（4.x 的 `spring.cloud.gateway.*` 已改名）。starter 是 `spring-cloud-starter-gateway-server-webflux`。
- 同时引入 `caffeine`，LoadBalancer 用它缓存实例列表；不引入的话启动时有 WARN。
- 自定义 `RateLimiter` 和 `KeyResolver` 的 bean 要标 `@Primary`：`RedisRateLimiter` 是条件 bean，不会因为有了别的 `RateLimiter` 就不创建，`RequestRateLimiter` 过滤器工厂需要唯一的默认值。

## P1-T06：前端构建与类型生成（2026-11-30）

| 组件 | 版本 | 结论 |
| --- | --- | --- |
| node-gradle（`com.github.node-gradle.node`） | 7.1.0 | 和 Gradle 9、配置缓存一起使用没有问题。`download = false` 时不会往项目里加仓库，所以不和 `FAIL_ON_PROJECT_REPOS` 冲突。注意：默认的 `pnpmSetup` 会用 npm 往 `web/.gradle` 里装最新版 pnpm，不管 `packageManager` 写的是哪个版本，所以要禁用这个任务，改用 corepack 的 pnpm |
| openapi-typescript | 7.13.0 | 它声明的 peer 依赖是 `typescript ^5.x`，在 TypeScript 6.0.3 下生成也正常；pnpm 会报 peer 不匹配的提示 |
| springdoc 3.2.0 + swagger-core 2.2.55 | — | 默认把所有属性都当成可选、都不能为 `null`，不识别 JSpecify 的 `@Nullable`（它是 TYPE_USE 注解，在字段的 `getAnnotatedType()` 上，不在字段本身上）。common-web 的 `NullabilityModelConverter`（实现 swagger 的 `ModelConverter`，springdoc 自动注册这类 bean）把规则改成和代码一致。OpenAPI 3.1 下用 `type: [X, "null"]` 表示可为空；有 `enum` 的属性还要把 `null` 加进 `enum`，否则 openapi-typescript 生成的类型里没有 `\| null` |

## P2-T02：Spring Cloud Vault 5.0.4（2026-12-01）

**结论：Spring Cloud Vault 5.0.4（Spring Cloud 2025.1.5，spring-vault-core 4.0.5）在 Boot 4.1.3 上可用。** 用 config data 导入 KV v2 secret、AppRole 登录都正常（`alpaca-spring-boot-starter` 的 `integrationTest`，Testcontainers 2.0.5 的 `testcontainers-vault`，镜像 `hashicorp/vault:2.2.2`）。

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `spring.config.import: vault://secret/crypto-trading/alpaca?prefix=alpaca.` 读不到任何值，日志 `Path segment must not contain control characters` | 5.0.4 能从查询串里解析出 `prefix`，但构造 `KeyValueSecretBackendMetadata` 时用的是带查询串的整个路径，请求的路径变成 `secret/crypto-trading/alpaca?prefix=alpaca.` | 不用 `?prefix=`。导入写成 `vault://secret/crypto-trading/alpaca`，字段成为顶层属性 `key-id` / `secret-key`；starter 的 `AlpacaVaultCredentials`（`EnvironmentPostProcessor`，最低优先级）提供 `alpaca.key-id=${key-id:}`、`alpaca.secret-key=${secret-key:}`。以后升级 Spring Cloud Vault 时再检查是否修复 |
| 读取被拒（403）、AppRole 登录失败时启动并不失败，只有 INFO `Vault location [...] not resolvable` 和一条 WARN | `spring.cloud.vault.fail-fast` 默认为 `false`，导入结果为空 | starter 的 live 保护要求 `alpaca.key-id` / `alpaca.secret-key` 非空，启动仍然失败，并由 `FailureAnalyzer` 给出说明；根因看前面的 403 / `invalid role or secret ID` 日志 |
| classpath 上有 Spring Cloud Vault、但没有配置 Vault 时启动失败：`Cannot create authentication mechanism for TOKEN` | `VaultAutoConfiguration` 默认启用、默认 TOKEN 认证 | 不连 Vault 的测试和程序设置 `spring.cloud.vault.enabled=false` |

- KV v2 的路径写法和 CLI 一样（`secret/crypto-trading/alpaca`，不写 `data/`）。Spring Cloud Vault 先用 `sys/internal/ui/mounts` 判断挂载点的版本，再去读 `secret/data/...`；只有 `default` 策略的身份也能查到挂载点信息，所以 403 只发生在读数据这一步。
- 服务配置（P3 起，order / market-data / ledger）：

  ```yaml
  spring:
    config:
      import:
        - nacos:<服务名>.yaml
        - vault://secret/crypto-trading/alpaca
    cloud:
      vault:
        uri: ${VAULT_ADDR:http://127.0.0.1:8200}
        authentication: APPROLE
        app-role:
          role-id: ${VAULT_ROLE_ID_<SVC>}
          secret-id: ${VAULT_SECRET_ID_<SVC>}
  ```

## P2-T03：Spring Framework 7.0.11 的 RestClient 与 HTTP Interface（2026-12-01）

**结论：用 HTTP Interface + RestClient + JDK HttpClient 调用 Alpaca REST 可行**（`alpaca-spring-boot-starter`，WireMock 3.13.2 standalone 测试）。

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `RestClient.Builder.messageConverters(...)` 编译时警告"已弃用并将移除" | Spring 7 改用 `HttpMessageConverters` 构建器 | 改用 `configureMessageConverters(c -> c.withJsonConverter(new JacksonJsonHttpMessageConverter(mapper)))` |
| 自定义 `ClientRequestObservationConvention` 拿到的 `uriTemplate` 里带着 baseUrl（`http://localhost:50221/v2/orders/{orderId}`）和查询串模板 | RestClient 把 baseUrl 拼到模板前面；HTTP Interface 把 `@RequestParam` 也写进模板 | 生成标签时去掉 scheme、主机和 `?` 之后的部分 |
| ArchUnit 分层规则把 HTTP Interface 客户端判为"client 依赖 service 层" | 规则用 `..service..` 匹配包，命中了 Spring 的 `org.springframework.web.service.annotation` | 规则只匹配 `com.cryptotrading..` 下的包 |

- WireMock 选用 `org.wiremock:wiremock-standalone`：它把 Jetty 和 Jackson 2 都 shade 进去了，不会和 Boot 4 的 Jackson 3、Jetty 版本冲突。4.0 还是 beta，暂时不用。
- JDK `HttpClient` 设为 HTTP/1.1：默认的 HTTP/2 在明文 HTTP 下要做 h2c 升级，对 alpaca-mock 和 WireMock 没有好处。
- 路径变量中的 `/` 会被编码成 `%2F`（`DefaultUriBuilderFactory` 的 `TEMPLATE_AND_VALUES` 模式），所以 `getAsset("BTC/USD")` 发出去的是 `/v2/assets/BTC%2FUSD`；查询参数里的 `/` 和 `,` 也会被编码，服务端解码后能还原。

## P2-T05：Resilience4j 2.3.0（2026-12-02）

**结论：Resilience4j 2.3.0 的核心模块（circuitbreaker、retry、bulkhead、micrometer）在 Boot 4.1.3 / Micrometer 1.17 上可用。** 版本由 Spring Cloud 2025.1.5 BOM 管理。starter 直接使用这些模块，没有用 Spring Boot 自动配置模块。

- 编译警告 `unknown enum constant When.MAYBE`：Resilience4j 的类上有 JSR-305 注解，而编译 classpath 上没有 `javax.annotation.meta.When`。以 `compileOnly` 引入 `com.google.code.findbugs:jsr305:3.0.2` 后警告消失。
- `TaggedCircuitBreakerMetrics` / `TaggedBulkheadMetrics` / `TaggedRetryMetrics` 绑定到 Boot 的 `MeterRegistry` 后，`/actuator/prometheus` 中出现 `resilience4j_circuitbreaker_state`、`resilience4j_bulkhead_*`、`resilience4j_retry_calls`。
- `CircuitBreakerConfig.recordException(predicate)`：不满足谓词的异常算作**成功**（不是忽略）。这里正好需要这样：4xx 和 429 说明对方正常。


## P2-T07：alpaca-mock 用到的 Jib 3.5.5、Tomcat、Jackson 3（2026-12-06）

**Jib 3.5.5（Gradle 插件）**
- 不能在模块的 `plugins {}` 里用版本目录的 alias 单独加载：插件会进入这个模块自己的类加载器，和 build-logic 加载的 Spotless 不在同一个，构建报 `Cannot set the value of task ':…:spotlessJava' property 'taskService'`。做法：把 `com.google.cloud.tools:jib-gradle-plugin` 加到 build-logic 的依赖里，用约定插件 `crypto-trading.container-image` 应用（P9 给服务加镜像时也用它）。
- 不支持配置缓存（执行时读取 `Task.project`）。约定插件把 `jib*` 任务标为 `notCompatibleWithConfigurationCache`，只有执行这些任务的构建不使用配置缓存。
- `jibDockerBuild` 在 Gradle daemon 的 PATH 里找 `docker`；Docker Desktop 的 `~/.docker/bin` 可能不在里面（报 `Cannot run program "docker"`）。`scripts/dev.sh` 用 `-Djib.dockerClient.executable="$(command -v docker)"` 传入完整路径。
- 基础镜像 `eclipse-temurin:25.0.5.1_2-jre-noble`，平台只设 `linux/arm64`（P9-T01 再加 amd64）。镜像里没有 curl / wget，Compose 健康检查用 bash 的 `/dev/tcp` 请求 `/actuator/health/readiness`。

**Tomcat（Boot 4.1.3 自带）**
- 路径里编码的斜杠（`GET /v2/assets/BTC%2FUSD`，starter 的 `getAsset(Symbol)` 就这样发）默认被 Tomcat 拒绝（400）。连接器设 `setEncodedSolidusHandling(PASS_THROUGH)` 后，Spring MVC（PathPatternParser）把它当作一个路径段，路径变量解码为 `BTC/USD`。
- 第二个端口（8098）用 `TomcatServletWebServerFactory.addAdditionalConnectors`，Boot 4 中这个类在 `org.springframework.boot.tomcat.servlet`。

**Jackson 3**
- `DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES` 默认开启：JSON 里**缺少**的字段，如果对应 record 的基本类型组件（`double`、`long`、`boolean`），也会报 `Cannot map null into type …`。mock 的 `POST /admin/faults` 改用全是包装类型的请求 record。
- 同样的原因，starter 的 `OrderbookUpdate`（`boolean reset`）遇到不带 `r` 的订单簿增量消息时解码失败，这条消息被丢掉（P2-T09 确认真实行情的增量都不带 `r`）。mock 的回放测试发现了这个问题。已修复：改用 `@JsonCreator` 构造器接收 `Boolean`，缺少时按 false 处理。starter 测试补了一条不带 `r` 的增量。
- `@JsonValue` 的枚举也按这个值反序列化（`"market-data"` → `StreamName.MARKET_DATA`）。

**Error Prone 2.53.0**：给 `OrderbookUpdate` 加的 `@JsonCreator` 最初写成静态工厂方法（参数上带 `@JsonProperty`），编译时 `StringConcatToTextBlock` 检查崩溃（`NoSuchElementException`，具体原因没有深查）。改成非规范构造器后正常。

## P2-T08：Spring Shell 4.0.4（2026-12-06）

**结论：Spring Shell 4.0.4（基于 Boot 4.0.10 / Spring Framework 7.0.11 构建）在 Boot 4.1.3 上可用。** BOM `org.springframework.shell:spring-shell-dependencies` 导入到 `platform/`。

- 4.x 的 API 和 3.x 完全不同：注解在 `org.springframework.shell.core.command.annotation`（`@Command(name = "...")`、`@Option(longName = ...)`、`@Argument(index = ...)`、`@Arguments`），命令方法可以接收 `CommandContext`（输出用 `outputWriter()`，输入用 `inputReader()`），返回值会打印出来。所有 bean 上带 `@Command` 的方法都会被注册。
- 运行器只有两种，由 `spring.shell.interactive.enabled` 决定：交互（JLine，忽略程序参数）或非交互（把全部参数拼成一条命令，`--target=…` 也算进去）。probe 替换了同名 bean `springShellApplicationRunner`，按参数选择运行器。
- 非交互运行器的 `InputReader` 不支持读取（`readInput` 抛 `UnsupportedOperationException`），需要输入时自己读标准输入。
- 交互模式（JLine 3.30.17）要求标准输入是终端；接的是管道时，会一直等待，没有输出。
- JLine 的 FFM 终端会触发 JDK 的 restricted method 警告，加 `--enable-native-access=ALL-UNNAMED` 后消失。
- `spring-shell-jline` 在 starter 里是 runtime 依赖，要在编译时使用 `PromptProvider`、`AttributedString`，需要显式声明。

**同一个 JVM 里跑两个 Spring Boot 应用（probe 的测试里启动 alpaca-mock）**：两个模块的类路径根目录都有 `application.yml`，只会读到排在前面的那个（probe 的）。所以 mock 的上下文用 `--spring.config.name=<不存在的名字>`，不读任何 `application.yml`，所需配置都用命令行参数传入（优先级最高，`SpringApplicationBuilder.properties(...)` 是默认属性，优先级最低，会被 yml 覆盖）。被依赖模块的 `implementation` 依赖不在测试的编译 classpath 上，取端口用 `local.server.port` 属性，不用 `WebServerApplicationContext`。

## P3-T01：Kafka 4.4.0、Apicurio Registry 3.3.6、kafbat Kafka UI 1.5.1（2026-12-06）

镜像都有 `linux/arm64`：`apache/kafka:4.4.0`（Alpine，自带 JDK 25）、`apicurio/apicurio-registry:3.3.6` 和 `apicurio/apicurio-registry-ui:3.3.6`（UBI，后端 JDK 21）、`kafbat/kafka-ui:v1.5.1`（JDK 25）。

**Kafka（KRaft 单节点）**
- 两个监听器：`HOST://localhost:9092` 给宿主机上的服务（发布到 `127.0.0.1:9092`），`INTERNAL://kafka:19092` 给容器（Kafka UI、`scripts/kafka-topics.sh`）。控制器监听 9093，不发布。
- `CLUSTER_ID` 写死在 Compose 里（`kafka-storage.sh random-uuid` 生成）：数据卷 `kafka-data` 第一次启动时格式化，以后重启复用，Topic 不丢。
- `auto.create.topics.enable=false`：Topic 只由 `scripts/kafka-topics.sh` 按 design.md 6.2 创建，拼错 Topic 名会直接报错，而不是悄悄建一个 1 分区的新 Topic。Kafka Streams 的内部 Topic 通过 AdminClient 创建，不受影响。
- 健康检查只检查端口（`nc -z`）：Kafka 的命令行工具每次都会启动一个 JVM，放在健康检查里会周期性占用约 200 MiB。
- 启动日志里有一条 CDS 共享归档的 `[error]`（`Mismatched values for property jdk.module.addmods`），是镜像自身的问题，不影响运行。

**Apicurio Registry 3.x**
- 3.x 的控制台是**单独的镜像**（nginx），后端镜像只提供 REST API。端口表只给 Apicurio 一个端口（8088），所以控制台发布到 8088，并在它的 nginx 里加了 `location /apis/`（`deploy/compose/apicurio/ui-proxy.conf`）转发到后端，控制台和 API 同源，不需要 CORS。宿主机上的服务用 `http://localhost:8088/apis/registry/v3`（Confluent 兼容接口 `http://localhost:8088/apis/ccompat/v7`）；容器内用 `http://apicurio:8080/...`。
- 存储：`APICURIO_STORAGE_KIND=sql`、`APICURIO_STORAGE_SQL_KIND=postgresql`，JDBC URL 带 `currentSchema=apicurio`，用户 `apicurio`（P0-T04 的初始化脚本已经建好角色和 schema）。首次启动自动建表。
- 健康检查在管理端口 9000（`/health/ready`），8080 上没有。
- JVM：镜像的 `run-java.sh` 默认加 `-XX:+UseParallelGC` 和 `MaxRAMPercentage=80`；GC 要用 `GC_CONTAINER_OPTIONS` 改，堆在 `JAVA_OPTS_APPEND` 里写 `-Xms/-Xmx`（排在后面，覆盖百分比）。
- 控制台首页请求 `/apis/registry/v3/admin/usage/summary` 返回 409（没有启用使用统计），浏览器控制台有一条错误，不影响使用。

**Kafka UI（kafbat）**
- `KAFKA_CLUSTERS_0_SCHEMAREGISTRY=http://apicurio:8080/apis/ccompat/v7`：通过 Apicurio 的 Confluent 兼容接口解码 Avro。`/api/clusters/local/schemas` 能正常返回（目前为空），说明连接正常。
- Kafka UI 只认 Confluent 的消息格式（魔数字节 + 4 字节 Schema ID，ID 要能在 ccompat 接口查到）。**P3-T02 已确认**：Apicurio 3.3.6 序列化器的默认写法就是这种格式，Kafka UI 能解码；另外需要 `KAFKA_CLUSTERS_0_DEFAULTVALUESERDE=SchemaRegistry`，见下一节。

## P3-T02：Avro 1.12.2、Apicurio 序列化器 3.3.6、Spring Kafka 4.1.3（2026-12-06）

**Avro 代码生成：`com.github.davidmc24.gradle.plugin.avro` 1.9.1**
- 项目已停止开发（最后版本 2023 年），但在 Gradle 9.9.2 上可用，配置缓存也没问题。放在 build-logic 依赖里，由约定插件 `crypto-trading.avro-schema` 应用。
- 插件自带 avro-compiler 1.11.3；build-logic 另外依赖 `org.apache.avro:avro-compiler:1.12.2`，把它升到和运行时（Apicurio 3.3.6 用的 Avro 1.12.2）一致。
- 输出目录改到 `build/generated/sources/avro/main`：默认的 `build/generated-main-avro-java` 不在 Error Prone / NullAway 的排除路径（`.*/build/generated/.*`）里，生成代码会被 NullAway 检查。
- 设置：`stringType = String`、`enableDecimalLogicalType = true`、不生成 setter。生成类型：`decimal` → `BigDecimal`，`timestamp-micros` → `Instant`，`uuid` → `java.util.UUID`。

**Avro 1.12 的两个坑**
- **类白名单：** Avro 1.12 读取数据时只实例化被信任的类，生成的事件类不在默认名单里，读取时报 `SecurityException: Forbidden ... This class is not trusted`。`libs/events-schema` 的 `EventClasses.trust()` 把 `com.cryptotrading.events` 加入全局名单；common-kafka 的自动配置在启动时调用，纯单元测试要自己调。
- **`avro.java.string`：** `stringType = String` 时，生成类里的 Schema 给每个普通字符串字段加了 `"avro.java.string": "String"` 属性。序列化器（`auto-register=false`）按"生成类的 Schema 文本"去 Apicurio 查版本；如果注册的是不带这个属性的 `.avsc`，就查不到，发送时报 `Could not resolve artifact reference by content`。序列化器的 `apicurio.registry.canonicalize=true` 也不会去掉这个属性。解决：`.avsc` 文件里显式写上这个属性，并且字段内的键顺序和 Avro 输出一致（`name`、`type`、`doc`、`default`），让文件压缩后与 `getClassSchema().toString()` 逐字相同；`SchemaFilesTest` 检查这一点。集成测试最初直接注册 `getClassSchema()`，没有暴露这个问题，改成和脚本一样注册 `.avsc` 文件。
- `decimal`（scale 18）：小数位少于 18 位的值按 scale 18 编码，读回来时 scale 是 18（`0.5` → `0.500000000000000000`），所以比较只能用 `compareTo` / `Decimals.eq`；多于 18 位直接报 `AvroTypeException`，不会悄悄舍入。

**Apicurio 序列化器 3.3.6**
- 默认 HTTP 客户端是 Vert.x 4.5（基于 Netty 4.1），而 Spring Boot 4.1 管理的 Netty 是 4.2。common-kafka 排除了 `apicurio-registry-java-sdk-adapter-vertx`、`kiota-http-vertx` 和 `io.vertx`，改用 JDK HttpClient 适配器（`apicurio.registry.http.adapter=JDK`）。依赖少了很多，也没有 Netty。
- 默认的 `TopicIdStrategy` 把制品命名为 `<topic>-value`，分组 `default`。`DeadLetterAwareTopicIdStrategy` 让 `<topic>.DLT` 使用源 Topic 的制品，死信主题不需要单独注册 Schema。
- 消息格式：魔数字节 0 + 4 字节 ID，放在消息体里，不用消息头；这个 ID 能通过 ccompat `/schemas/ids/{id}` 查到（集成测试断言）。
- 自动注册关闭（`auto-register=false`）时，序列化器按内容查找已注册的版本，找到后缓存。
- REST API v3：`POST /groups/default/artifacts?ifExists=FIND_OR_CREATE_VERSION&canonical=true` 一次完成"建制品 / 找到相同版本 / 追加版本"，`dryRun=true` 只检查不写入。**违反兼容性规则时返回 400**（`RuleViolationException`），不是 409。

**Spring Kafka 4.1.3（Boot 4.1.3 自带，kafka-clients 4.2.2，连 Kafka 4.4.0 broker 正常）**
- `DefaultErrorHandler` + `DeadLetterPublishingRecoverer`：监听器失败按 `crypto-trading.kafka.retry`（默认共 3 次、间隔 1 秒）重试，之后发到 `<topic>.DLT` 的同一分区，带 `kafka_dlt-*` 异常头。反序列化失败（`ErrorHandlingDeserializer`）不重试，原始字节直接进 DLT。
- 死信生产者另建：值可能是 Avro 对象（监听器失败），也可能是原始字节（反序列化失败），用 `DelegatingByTypeSerializer`（`byte[]` → `ByteArraySerializer`，`SpecificRecord` → Apicurio）。配置取自 Boot 的 `ProducerFactory.getConfigurationProperties()`，所以 Testcontainers 的 `@ServiceConnection` 地址也生效。
- Boot 会把唯一的 `CommonErrorHandler` bean 装到默认的监听器容器工厂上。

**kafbat Kafka UI 1.5.1**：即使 ccompat 里有 `<topic>-value`，值的反序列化器默认仍选 String，Avro 显示为乱码。Compose 设 `KAFKA_CLUSTERS_0_DEFAULTVALUESERDE=SchemaRegistry` 后默认解码；键仍是 String。实测 `md.trades` 的消息解码为 JSON，`price` 显示 `98765.123456789012345678`，`x-leader-epoch` 消息头可见。

**MyBatis：库里的 Mapper**：`consumed_event` 的 Mapper 不能用 `@MapperScan` 或 `MapperFactoryBean` 注册，否则 MyBatis-Plus 的自动扫描（`@ConditionalOnMissingBean(MapperFactoryBean / MapperScannerConfigurer)`）会关闭，服务自己的 `@Mapper` 都扫不到。`ConsumedEventStore` 在构造时直接 `Configuration.addMapper(...)`，再从 `SqlSessionTemplate` 取 Mapper，照样加入 Spring 事务。包私有的 Mapper 接口可以正常代理。

## P3-T03：ShedLock 7.11.0、Redis Testcontainers（2026-12-06）

**ShedLock 7.11.0**（`shedlock-spring`、`shedlock-provider-jdbc-template`，BOM 导入 `platform/`）
- 最新的 7.12.0 基于 Spring Framework 7.1 / Boot 4.2 构建；7.11.0 是最后一个基于 Spring 7.0（7.0.10，Boot 4.1.2）的版本，和 springdoc 一样用它。在 Boot 4.1.3 上可用。
- `JdbcTemplateLockProvider` 设 `usingDbTime()`：锁的时间用 PostgreSQL 的时钟，不受各实例时钟偏差影响。表 `shedlock` 由服务的 Flyway 创建。
- market-data 没有用 `@SchedulerLock` 注解，而是 `LockingTaskExecutor.executeWithLock(...)`：同一个锁既用于定时任务，也用于启动时的那次同步（注解靠 AOP 代理，类内部调用不生效）。`TaskResult.wasExecuted()` 区分"执行了"和"被别的实例占着"。
- **坑：不要删除 `shedlock` 表的行。** JDBC 提供者在内存里记住"这个锁的行已经插入"，之后只做 `UPDATE`；行被删除后 `UPDATE` 一行也匹配不到，锁永远拿不到（直到进程重启）。测试里要释放锁就 `UPDATE shedlock SET lock_until = locked_at`。

**Redis 测试容器**：`com.redis:testcontainers-redis`（Boot BOM 管理）的 `RedisContainer` 支持 `@ServiceConnection`，镜像用 Compose 的 `redis:8.8.4-alpine`。starter 的 Alpaca 令牌桶（Redis）在集成测试里用的是真实实现。

**Spring Data Redis**：`MessageListener.onMessage` 的 `pattern` 参数带 JSpecify `@Nullable`，实现类要照样标注，否则 NullAway 报错。

## P3-T04：Spring Integration 7.1.3 的 Leader 选举与 JDBC 锁（2026-12-06）

Boot 4.1.3 管理的版本，只引入 `spring-integration-jdbc`（带 core），不用 `spring-boot-starter-integration`：后者的自动配置会建 errorChannel、轮询器和任务调度器，服务用不到。`LockRegistryLeaderInitiator` 和 `DefaultLockRepository` 不需要 `@EnableIntegration`。

- **锁的工作方式（看源码确认）：** Leader 每个心跳调用一次 `tryLock`，`DefaultLockRepository.acquire` 用 `UPDATE ... WHERE CLIENT_ID=? OR EXPIRED_AFTER<?` 续期，失败再 `INSERT`；非 Leader 在 `tryLock(heartbeat)` 里按 `idleBetweenTries` 反复尝试。`onGranted` 抛异常时，初始化器解锁并调用 `onRevoked`，稍后重试。
- **释放顺序：** `stop()` 取消选举线程，线程在 `finally` 里**先解锁、后**调用 `onRevoked`。所以优雅停机时旧 Leader 的"停止工作"可能晚于新 Leader 的"开始工作"（对 Alpaca 这种只允许一条连接的资源不行）。common-leader 的 `LeaderElection` 先发布 Revoked 事件，再停止初始化器，最后 `DefaultLockRepository.close()` 删除本实例的锁记录。
- **时间：** `INT_LOCK` 的列是 `TIMESTAMP`（无时区），查询参数是 `LocalDateTime.now(ZoneOffset.UTC)`，用的是**各实例自己的时钟**（不是数据库时钟）。实例之间时钟偏差要远小于锁 TTL（10 秒）；本机和 K8s 节点有 NTP，没问题。表结构照抄 Spring Integration 的 `schema-postgresql.sql`，不改成 `TIMESTAMPTZ`。
- `DefaultLockRepository` 要注册成 bean：它在 `afterSingletonsInstantiated` 里从上下文取事务管理器，启动时（`SmartLifecycle`）检查 `INT_LOCK` 是否存在，表不存在就启动失败。`LockRegistryLeaderInitiator` 不注册成 bean，由 `LeaderElection` 管理，这样也不会发布 Spring Integration 自己的 `OnGrantedEvent`。
- `JdbcLockRegistry` 把锁名转成 UUID 存进 `LOCK_KEY CHAR(36)`，任意字符串的角色名都可以。

**测试中的坑**
- 集成测试的 `@SpringBootApplication` 不能放在库自己的包里：组件扫描会把自动配置里的嵌套 `@Configuration` 当成普通配置，在 DataSource 定义之前处理，`@ConditionalOnBean(DataSource)` 不成立，选举不会启动（日志里什么都没有）。服务的根包和库不同，不受影响。
- `@LeaderOnly` 的 bean 是 CGLIB 代理，测试里直接读它的实例字段读到的是代理对象自己的空字段。
- "Leader 崩溃"用独立 JVM 模拟：`ProcessBuilder` 以当前测试的 `java.class.path` 启动应用，`destroyForcibly()`（SIGKILL），锁不会释放，另一个实例在 TTL 之后接管。

## P3-T05：行情流接入中遇到的问题（2026-12-06）

- **NullAway 与生成的 Avro 类：** 生成类在 `com.cryptotrading.events` 下，属于 `NullAway:AnnotatedPackages`，没有任何 JSpecify 注解，NullAway 认为 builder 的参数都不能为 null，可空字段（`takerSide`、`vwap`、`tradeCount`）设不了 null。java-conventions 加 `NullAway:UnannotatedSubPackages=com.cryptotrading.events`，把生成代码当作未标注代码。
- **Nacos 配置变化与 `@ConfigurationProperties`：** Nacos 推送后 Spring Cloud 发布 `EnvironmentChangeEvent`，`ConfigurationPropertiesRebinder` 也是这个事件的监听器，和业务监听器的先后不保证。需要立即用新值的监听器直接 `Binder.get(environment).bind(...)` 读取，不读属性对象。
- **Nacos 优雅停机：** Spring Cloud Alibaba 2025.1 的 `NacosGracefulShutdownDelegate` 在停机时先注销实例，再固定等待 10 秒（日志 `Graceful shutdown wait time is 10000`），然后才轮到其他 `SmartLifecycle`（包括 common-leader 释放锁）。所以 market-data 优雅停机时，新 Leader 在发出停止信号约 10.5 秒后才接管；这 10 秒里旧 Leader 继续工作，行情不中断。从旧 Leader 释放锁到新 Leader 当选是 0.5 秒。

## P3-T06：订单簿相关的几点（2026-12-06）

- **`@LeaderOnly` + `@Scheduled`：** 两个后处理器的先后不确定，所以加了测试（common-leader `LeaderOnlyScheduledTest`）：调度器拿到的是代理，非 Leader 时方法不执行，当选后开始执行。可以放心组合使用。
- **Redis ZSet 整体替换：** `StringRedisTemplate.execute(SessionCallback)` 里 `multi()` → `delete` → `zadd` → `exec()`，读者看不到写了一半的订单簿。ZSet 的 score 是 double，只用来排序；精确的价格和数量放在 member 里（`价格:数量`）。
- **Mockito 与接口默认方法：** `AlpacaMarketDataApi.getLatestOrderbooks(Collection<Symbol>)` 是默认方法，mock 不会执行它（直接返回 null），测试要对这个重载打桩，而不是对它内部调用的 `getLatestOrderbooks(String)`。
- 订单簿重建用 REST 快照：REST 快照和流的增量之间有时间差，但增量是"把某价位设为某数量"（不是加减），之后的增量会覆盖，误差会自行消失；下一次校验仍会检查。

## P3-T07：Kafka Streams、TimescaleDB 连续聚合、Spring Boot 的过滤器自动装配（2026-12-07）

**Spring Boot 4.1 会把唯一的 `RecordFilterStrategy` bean 用到所有监听器上。** `KafkaAnnotationDrivenConfiguration` 注入 `ObjectProvider<RecordFilterStrategy>`，有唯一一个时设到默认的 `ConcurrentKafkaListenerContainerFactory`。common-kafka 起初把 `LeaderEpochFilter` 注册成 bean，于是没写 `filter` 的监听器也在过滤，而且所有监听器共用一个实例，导致合法消息被丢弃（P3-T07 实测）。做法：不要把 `RecordFilterStrategy` 注册成 bean；需要过滤的监听器用 `filter = "#{...}"`（SpEL 可以返回实例）。`CommonKafkaAutoConfigurationTest` 断言默认工厂上没有过滤器。

**Spring Kafka：`@KafkaListener(id = "...")` 不写 `groupId` 时，消费组就是 `id`**（`idIsGroup` 默认 true），而不是 `spring.kafka.consumer.group-id`。要用统一的消费组就显式写 `groupId`。

**Kafka Streams 4.2（kafka-clients 4.2.2）**
- 输出消息默认带上触发它的输入消息的全部消息头。聚合结果因此带着某一分钟 K 线的 `x-leader-epoch`，被下游的 epoch 过滤当成旧 Leader 的消息。拓扑在 `to()` 之前用一个 `FixedKeyProcessor` 换掉消息头。
- `FixedKeyProcessorContext.recordMetadata()` 提供当前记录的 Topic 和分区（处理器内做按分区的判断要用它）。
- 同一台机器上跑两个实例时 `state.dir` 不能共用（目录锁），market-data 设为 `${java.io.tmpdir}/kafka-streams/market-data-${server.port}`。
- `Stores.inMemoryWindowStore` 不占 RocksDB 的本地内存，靠 changelog 主题恢复；保留时间要不小于窗口大小 + 宽限。
- 反序列化失败默认会让流停止，设 `deserialization.exception.handler=LogAndContinueExceptionHandler`（4.x 的属性名，去掉了 `default.`）。
- 重新计算：停掉应用后 `kafka-streams-application-reset.sh --application-id <id> --input-topics <topic> --to-earliest --force`，它会删掉 changelog 主题。
- Kafka Streams 的内部主题（changelog）由它自己用 AdminClient 创建，不受 `auto.create.topics.enable=false` 影响。

**TimescaleDB 2.32 + Flyway 12.4**
- 连续聚合不能在事务里创建：Flyway 用同名的脚本配置文件 `V4__bar_1d.sql.conf`（`executeInTransaction=false`）。
- market 角色的连接 `search_path` 只有 `market`（Hikari `schema`），TimescaleDB 的函数在 `public`，SQL 里要写 `public.create_hypertable`、`public.time_bucket`、`public.first`、`public.last`、`public.add_continuous_aggregate_policy`，手动刷新是 `CALL public.refresh_continuous_aggregate(...)`。
- 连续聚合里可以用 `FILTER (WHERE ...)`（VWAP 只按有 VWAP 的分钟加权）。
- **实时聚合只补水位线之后的桶。** 已物化的天在底层分钟数据变化后，查询结果仍是旧的物化值，直到下一次刷新（策略每 10 分钟刷新最近 3 天）。所以当天的日 K 线总是实时的，补进来的往日分钟会在 10 分钟内反映到 `bar_1d`。集成测试因此给日 K 线用独立的交易对和过去的整天，避免其他测试的数据干扰。
- 主键里带分区时间列（`symbol, start_time`）的超表可以用 `INSERT ... ON CONFLICT ... DO UPDATE`。

## P3-T08：WebFlux WebSocket 与 Spring MVC 共存于同一个 Tomcat 端口（2026-12-07）

**结论：可以共存，用同一个端口（8082），停止条件未触发。** Spring Boot 一个应用只启动一种 Web 栈（有 `DispatcherServlet` 时是 Servlet），不会为 WebFlux 再起 Reactor Netty。做法是把 WebFlux 的 `HttpHandler` 包成 Servlet 注册到 Tomcat：

- 依赖只加 `org.springframework:spring-webflux`（不加 `spring-boot-starter-webflux`，避免带进 Reactor Netty 和响应式自动配置）。Web 应用类型仍是 SERVLET，Spring MVC、Spring Security（Servlet）都不受影响。
- `ServletRegistrationBean<TomcatHttpHandlerAdapter>`，`HttpHandler` 由 `WebHttpHandlerBuilder.webHandler(...)` 构建，`setAsyncSupported(true)`。
- **映射必须是路径通配**：写 `/ws` 时 `ServletHttpHandlerAdapter.init` 报 `Expected a single Servlet mapping: either the default Servlet mapping ... or a path based mapping`。用 `/ws/*`，按 Servlet 规范它也匹配 `/ws`；`/ws/其他` 在处理器里返回 404。
- **Spring Framework 7 删掉了 `TomcatRequestUpgradeStrategy`**（以及 Jetty 之外各容器的专用策略），改用 `StandardWebSocketUpgradeStrategy`（JSR-356）。Spring Boot 4.1 在 classpath 有 `tomcat-embed-websocket` 时自动给 Tomcat 加 `WsSci`，`ServerContainer` 可用，不需要额外配置。
- Spring Security 的 Servlet 过滤器链也作用于这个 Servlet，所以 `/ws` 要放行：common-web 新增 `crypto-trading.security.anonymous-paths`（服务追加的匿名路径列表，启动时读取），market-data 配了 `/ws`。
- Gateway（Spring Cloud Gateway Server WebFlux）用普通的 `lb://market-data` 路由即可：请求带 `Upgrade: websocket` 时 `WebsocketRoutingFilter` 自动把 http 换成 ws。`/ws` 在 gateway 的安全规则里匿名，路由不加 `RequestRateLimiter`（没有用户可作限流键）。

**Reactor：慢客户端的背压。** 每个连接的输出是 `Flux.interval(250ms).onBackpressureDrop().concatMap(tick -> 待发数据, 0)`：`concatMap` 的 prefetch 为 0 时只在下游要数据时才取下一个 tick，Tomcat 的 WebSocket 发送端写完一条才要下一条，所以客户端读得慢时 tick 被丢弃、待发数据只按频道保留最新值。`Flux.interval` 没有需求时会报溢出错误，必须接 `onBackpressureDrop()`。

**Spring Kafka：一个监听器读多个 Topic、按事件类型分发时，参数写 `ConsumerRecord<String, Object>`，用 `record.value()` 分发。** 起初参数声明为 `Object`，实测监听方法拿到的不是 Avro 事件对象，所有消息都落进了 `switch` 的 `default` 分支被忽略（没有任何报错）。改成 `ConsumerRecord` 后正常；`default` 分支现在记一条 debug 日志。

**alpaca-mock 的时间戳比真实时间晚 0～60 秒。** 回放时按整分钟平移时间戳（让 K 线仍从整分开始），所以对着 mock 看到的 `md_e2e_latency_seconds` 是平移的余数（本次实测约 6.3～6.6 秒，各消息一致），不是处理延迟；连真实行情时才是真实值。订阅时补发的缓存值不计入这个指标。

**Jackson 3：** 读字符串节点用 `JsonNode.asString()` / `isString()`（Jackson 2 中对应 `asText()` / `isTextual()`）。

**本机没有 websocat：** `brew install websocat` 需要用户自己执行；验证改用 Node 22+ 自带的 `WebSocket`（`node ws-client.mjs`）。

## P3-T09：浏览器连接 WebSocket、OpenAPI 中的金额类型（2026-12-07）

**Spring Cloud Gateway 5.0 的 WebSocket 来源校验。** `WebsocketRoutingFilter` 默认只允许与网关同源的页面握手，其他 `Origin` 直接 403（日志 `Rejecting WebSocket handshake from origin ...`，DEBUG 级别），不会转发到后端。Node / curl 不带 `Origin`，所以 P3-T08 的验证没有暴露；浏览器（Vite 在 5173）才会遇到。配置 `spring.cloud.gateway.server.webflux.websocket.allowed-origins`（或 `allowed-origin-patterns`），本项目写在 Nacos `gateway.yaml`，值与 CORS 一致。不要关掉这个校验：票据在 URL 里，校验 Origin 是防跨站 WebSocket 劫持的一层。

**springdoc 把 `BigDecimal` 描述成 `number`。** 项目的 Jackson 把它写成字符串（`JacksonConventions`），文档与实际不符，openapi-typescript 生成 `number`。common-web 增加 `DecimalAsStringModelConverter`（`ModelConverter` bean，springdoc 自动注册），输出 `{"type":"string","format":"decimal"}`；可空字段仍由 `NullabilityModelConverter` 加上 `null`。

**MSW 3 模拟 WebSocket：** `ws.link('ws://api.test/ws').addEventListener('connection', ({ client }) => ...)` 在 Vitest + jsdom 下可用（拦截全局 `WebSocket`），URL 带查询参数也能匹配，`client.url.searchParams` 取票据，`client.send` / `client.close(code)` 模拟服务端。

**`Intl.NumberFormat.format` 接受十进制字符串**（ECMA-402 NumberFormat v3，Node 22 / 现代浏览器），`'12345678901234567.89'` 按原样格式化、不丢精度；TypeScript 6 的 lib 只声明了 `number | bigint`，`shared/utils/decimal.ts` 里做了一次类型转换。

## P3-T10：Lightweight Charts 5.3、ECharts 6.1（2026-12-07）

- **Lightweight Charts 5.3.0**：序列用 `chart.addSeries(CandlestickSeries, ...)`（v4 的 `addCandlestickSeries` 已删除）。`series.update(item, true)` 可以修改已画出的较早数据点（`historicalUpdate`），但不能插入新的较早时间点，那种情况只能 `setData` 全部重画。时间是 UTC 秒，默认按 UTC 显示，本地时间要自己写 `timeScale.tickMarkFormatter` 和 `localization.timeFormatter`；`TickMarkType` 是 `const enum`，在 `isolatedModules` 下直接用数字（0 年、1 月、2 日、3 时间、4 带秒）。颜色解析不支持 oklch，项目的令牌先经 canvas 换算成 rgba。成交量序列要设 `lastValueVisible: false`、`priceLineVisible: false`，否则价格轴上会多一个成交量标签。
- **许可**：Apache 2.0，要求在代码里保留 NOTICE 的署名声明，并在页面上提供指向 tradingview.com 的链接；npm 包里没有 NOTICE 文件，署名写在 `CandleChart.vue` 的注释里，页面上保留 `layout.attributionLogo`（默认开启，显示 "Charting by TradingView" 链接）。
- **ECharts 6.1.0**：按需引入 `echarts/core` + `echarts/charts`（`LineChart`）+ `echarts/components`（`GridComponent`、`TooltipComponent`）+ `echarts/renderers`（`CanvasRenderer`），`echarts.use([...])`。容器尺寸变化要自己调 `chart.resize()`（`ResizeObserver`）。
- **jsdom 没有 canvas**：两个图表库在 Vitest 里用 `vi.mock` 换成记录调用的假实现；`HTMLCanvasElement.prototype.getContext` 返回 null（jsdom 会打印 "Not implemented"），测试里 `vi.spyOn(...).mockReturnValue(null)`。`ResizeObserver` 用 `vi.stubGlobal` 补上。
- **Playwright**：`getByRole('radio', { name: '5m' })` 默认按子串匹配，会同时匹配 "15m"，要加 `exact: true`。

## P3-T11：多进程故障切换测试、Grafana 大盘（2026-12-07）

- **非优雅停止要用独立进程。** 同一个 JVM 里关闭 Spring 上下文是优雅停机，会主动释放 Leader 锁，测不到"锁等 TTL 过期"的路径。测试用 `ProcessBuilder` 启动服务（`java -cp <服务运行时 classpath> com.cryptotrading.marketdata.MarketDataApplication --...`），用 `Process.destroyForcibly()`（SIGKILL）模拟 `kill -9`。子进程的环境变量只保留 `PATH`、`HOME` 等几个，避免本机的 `ALPACA_TARGET`、密码等改变配置。
- **不要用测试套件的 classpath 启动服务。** 它包含 `integrationTest` 的类，`@SpringBootApplication` 的组件扫描会把其他测试里嵌套的 `@TestConfiguration`（例如 `OrderBookIntegrationTest.Leadership`）当成普通配置加载。Gradle 把 `sourceSets.main.runtimeClasspath` 作为系统属性传给测试（`CommandLineArgumentProvider`，同时声明为任务输入）。
- **跨项目取另一个模块的可执行 jar**：在 alpaca-mock 声明 `consumable('bootJarElements')` 并把 `bootJar` 加为它的产物，market-data 用一个只解析的配置依赖 `project(path: ':tools:alpaca-mock', configuration: 'bootJarElements')`，不直接引用别的项目的任务（配置缓存和项目隔离都不允许）。Spring Boot 4.1 的 Gradle 插件不再提供可被其他项目使用的 `bootArchives` 变体。
- **mock 只开一个端口**：`--mock.websocket-port=-1` 时不加第二个连接器，REST 和两个流都在 `server.port` 上（README 说明两个端口提供相同接口）。
- **Grafana**：`state-timeline` 面板用值映射把 `leader_active` 显示成 Leader 时间线。annotation 用 `increase(leader_change_total[1m]) > 0` 标出切换。刚启动的实例如果在第一次抓取前就当选，`increase()` 看不到这次切换（序列第一次出现时已经是 1），所以"切换次数"可能少算刚启动时的那一次；故障切换时接管的实例早已运行，可以计入。
- **浏览器面板（及任何被隐藏的标签页）里 `requestAnimationFrame` 不执行**，`useMarketStream` 的每帧合并不会写入，页面看起来"停了"。消息其实照常到达（`message` 事件仍然触发），显示出来就恢复。验证实时性时要让页面可见，或者在页面里直接记录 WebSocket 消息。
- **TimescaleDB 连续聚合的 watermark 只前进不后退。** 刷新策略运行后，watermark 之前的时间段只从物化结果读取（实时聚合只补 watermark 之后的部分）。所以之后再写入的过去日期，要等下一次刷新才可见。对空表执行 `refresh_continuous_aggregate(..., NULL, NULL)` 只会清空物化结果，watermark 不变，这些日期会直接查不到。测试过去的日期时要先刷新这段时间；检查实时聚合要用当天的 K 线（策略窗口截止到 1 小时前，当天的桶不会被物化）。生产中的影响：跨过零点的回填会让前一天的日 K 线最多晚 10 分钟（一个策略周期）才更新，这在 design.md 的设计之内。

## P3-T12：Kafka Streams 窗口宽限与回填（2026-12-07）

- **流时间按分区计算，被分区里的每条记录推进。** 一条记录所在的窗口在"窗口结束时间 + 宽限 ≤ 流时间"之后被丢弃（`Skipping record for expired window` / `expired segment`）。同一个分区里先到的实时 K 线，或者另一个交易对的回填，都会把流时间推到现在。所以宽限必须覆盖回填上限加最大窗口，不能只按"预计的停机时长"取值。
- 已存在的 changelog 主题保留时间不会因为宽限变长而自动更新：Kafka Streams 只在创建内部主题时设置 `retention.ms`（存储保留时间加 `windowstore.changelog.additional.retention.ms`，默认 1 天）。旧主题按原来的 6 小时宽限算是约 31 小时，仍然大于新的 25 小时窗口保留，所以不用处理。

## P3 阶段验收：测试里的超时与等待（2026-12-07）

- 本机全量构建时内存紧张（Compose、服务、浏览器加上 Gradle 并行的测试 JVM 和 Testcontainers，swap 会用到 7～8 GB），线程可能停顿几秒；只压满 CPU 不会出现这种情况。测试里的时间限制按这一点来定：
  - 等待（awaitility `atMost`）的上限给足，例如 30 秒。条件满足时立即结束，不会让测试变慢。
  - 客户端超时只在专门测试超时的用例里调短，其他用例保持宽松。
  - 不要断言"某件事在 N 毫秒内发生"这类上限；要检查的状态（如失败计数被重置）直接断言状态本身。


## P4-T01：Outbox（PostgreSQL 18 + Spring Kafka 4.1.3 + Kafka 客户端 4.2.2，2026-12-07）

- **按 key 保序与多实例并发要一起考虑。** 只用 `ORDER BY id LIMIT n FOR UPDATE SKIP LOCKED` 取一批时，实例 B 会跳过 A 锁住的消息去发同一 key 后面的消息，顺序就乱了；如果再过滤掉"前面还有未发消息"的行，B 拿到的批次又几乎全被过滤掉（A 发完一批立刻取下一批，B 很难抢到）。最终做法：第一条语句只取"本 key 第一条待发"的消息（`NOT EXISTS` 更早的 `PENDING`）并 `SKIP LOCKED`，第二条语句用普通 `FOR UPDATE` 补上这些 key 后面的消息（别人拿不到它们，不会等待）。这样不同 key 分到不同实例，同一 key 只在一个实例里按顺序发送。代价：同一 key 积压很多时，查询要逐行检查 `NOT EXISTS`（部分索引 `(topic, msg_key, id) WHERE status = 'PENDING'`），只在 Kafka 长时间不可用后才会出现。
- **事务提交顺序与 id 顺序。** id 在插入时分配，两个并发事务可能"小 id 后提交"。业务里先做条件更新（行锁）再写 Outbox，同一账户的两个事务就会串行，id 顺序等于提交顺序；`OutboxWriter` 的注释写明了这一点。
- **Topic 不存在时**，Kafka 4.2 客户端在 `max.block.ms` 内返回 `UnknownTopicOrPartitionException`（不是 `TimeoutException`）。投递用自己的 `KafkaTemplate`（复制服务的生产者配置，`max.block.ms` / `request.timeout.ms` 为 `send-timeout` 的一半，`delivery.timeout.ms` = `send-timeout`，默认 10 秒），同一批里一个 Topic 出现这两种错误后，其余发往该 Topic 的消息直接记为失败，不再逐条阻塞。
- Spring Kafka 默认的 `LoggingProducerListener` 会把每次发送失败连同消息内容记成 ERROR；投递模板换成空的 `ProducerListener`，由调度器自己记日志（不含消息内容）。
- **Payload 用 Avro single-object 编码**（`BinaryMessageEncoder`，带写入方 Schema 指纹）。读出时用生成类自己的 `SpecificData`（含 decimal 等逻辑类型）。指纹不匹配时解码失败，消息按普通失败重试、计入 `outbox_stuck_current`，不会被误读。滚动升级改了 Schema 时，新旧实例各自能解码自己写的消息，失败的那条退避后会被另一种实例取走；只有旧实例全部下线而旧消息还没发出时才会卡住（正常情况下消息几秒内就发出）。`payload_type` 只接受 `com.cryptotrading.events` 下实现 `SpecificRecord` 的类。
- **trace 上下文**：写入时用 Micrometer Tracing 的 `Propagator.inject` 把当前上下文存成消息头，投递时 `extract` 出来作为 `outbox send` span 的父级，在这个 span 里调用 `KafkaTemplate.send`（P8 开启 Kafka 观测后，生产者 span 是它的子 span，并覆盖 `traceparent`）。W3C `traceparent` 的标志位可能是 `03`（采样 + 随机 trace id，Trace Context Level 2），测试不要写死 `01`。依赖都是 `compileOnly`，没有 Micrometer Tracing 时用空实现。
- **测试**：`KafkaConsumer` 的构造参数里传入的反序列化器实例不会被消费者 `configure`，要自己调 `configure(config, false)`。第二个实例用 `SpringApplicationBuilder` 在同一个 JVM 里再启动一个应用上下文（连同一个 PostgreSQL 和 Kafka），比手工 new 一个调度器更接近真实部署。common-kafka 的两个集成测试在 classpath 上都有 PostgreSQL 驱动，原有的 `KafkaTestApplication` 排除了 `DataSourceAutoConfiguration`；Outbox 的测试应用放在库包之外（`com.cryptotrading.outboxit`），避免两个 `@SpringBootApplication` 互相扫描。

## P4-T02：ledger 表结构（PostgreSQL 18、MyBatis-Plus 3.5.18.1，2026-12-07）

- **`FREEZE` 是 PostgreSQL 保留字**（`type_func_name_keyword`），`CREATE TABLE freeze` 报 `syntax error at or near "freeze"`。表名改为 `balance_freeze`；写成 `"freeze"` 也能用，但以后每条 SQL 都要加引号，容易漏。新表名先查 PostgreSQL 的 SQL Key Words 附录。
- **MyBatis 没有 `java.util.UUID` 的类型处理器**：实体里的 `UUID` 字段插入时报 `Type handler was null on parameter mapping`。common-mybatis 的 `UuidTypeHandler`（`setObject` / `getObject(..., UUID.class)`，PostgreSQL 驱动原生支持）通过 MyBatis-Plus 的 `ConfigurationCustomizer` 为所有服务注册；不用再在 SQL 里写 `CAST(... AS uuid)`。
- 只追加表用 `BEFORE UPDATE OR DELETE` 行级触发器拒绝修改；`TRUNCATE` 不触发行级触发器，测试里清表用 `TRUNCATE`。
- 没有 `@TableId` 的实体（复合主键 `account_balance`）可以用 `BaseMapper.insert` 和条件查询，按主键的方法（`selectById` 等）不能用，以后写自己的 SQL。
- Mockito：已经 `willThrow` 的方法不能再用 `given(mock.method())` 改桩（调用本身会抛异常），要用 `willReturn(...).given(mock).method()`。

## P4-T03：jqwik 1.10.2、账本并发（2026-12-07）

- **jqwik 1.10.2 在 JUnit 6.0.3 平台上可用**：它按 JUnit Platform 1.14 构建，但 Boot 4.1 管理的 JUnit 6 平台能发现并运行它的引擎，Jupiter 测试照常运行（同一模块里实测两种引擎都执行）。版本不在 Spring Boot BOM 里，由 `platform/` 约束。
- **jqwik 不支持 Spring 测试扩展**：属性测试自己用 `SpringApplicationBuilder`（`WebApplicationType.NONE`，配置作为命令行参数传入，优先级高于 `application.yml`）在 `@BeforeContainer` 中启动服务、`@AfterContainer` 关闭，每次尝试前清表。
- jqwik 把失败的样本写到模块目录下的 `.jqwik-database`，下次先重放；已加入 `.gitignore`。
- **`@DynamicPropertySource` 来不及关闭 Vault / Nacos 的配置导入**：`spring.config.import` 在它之前处理，`spring.cloud.vault.enabled=false` 必须放在 `@TestPropertySource(locations = "classpath:no-nacos.properties")` 里（报错 `Cannot configure RoleId`）。
- **MyBatis 里的 `UPDATE ... RETURNING`** 写成 `@Select`，必须加 `@Options(flushCache = TRUE, useCache = false)`，否则同一事务里相同参数的第二次调用会命中会话缓存、不执行更新。
- **加锁顺序与排序规则**：Java 的 `String.compareTo` 是 UTF-16 码元序，和 PostgreSQL 默认排序规则（glibc / ICU 的语言排序，会忽略 `-` 等符号）不一定一致。`SELECT ... FOR UPDATE` 要和 Java 里的加锁顺序一致，就写 `ORDER BY user_id COLLATE "C", asset COLLATE "C"`。
- **测试之间的连带失败**：并发测试失败后线程池 `shutdownNow` 并不会中止正在执行的数据库事务，下一个测试 `TRUNCATE` 时可能和这些残留事务死锁。看到这种连带失败，先修第一个失败。
- **Gradle 守护进程找不到 `pnpm`**（`A problem occurred starting process 'command 'pnpm''`）：Java 启动外部命令时按守护进程自己启动时的 PATH 查找，fnm 的 `fnm_multishells/<id>` 目录是每个 shell 临时的，旧 shell 结束后守护进程里的 PATH 就失效了。`./gradlew --stop` 后重新构建即可。

## P4-T04：Keycloak 26.8 服务客户端、Spring Security 7.1 OAuth2 Client（2026-12-07）

- **realm 文件里出现 `clientScopes`，Keycloak 导入时就不再创建默认的 client scope**（`profile`、`email`、`roles`、`basic` 等）。所以不能只在手写的 realm 文件里加三个 internal scope；要在运行中的 Keycloak 里创建，再用 `scripts/keycloak-export.sh` 整体导出（文件因此从约 300 行变成约 3000 行）。
- 导出脚本只保留 `admin`、`alice` 两个用户，服务账号用户（`service-account-svc-*`）不在文件里；导入时 Keycloak 会为 `serviceAccountsEnabled` 的 client 自动创建服务账号用户。用临时容器导入验证过，client_credentials 正常。
- client_credentials 令牌的 `sub` 来自 `basic` scope（Keycloak 25 起），去掉 `basic` 令牌就没有 `sub`。服务 client 只保留 `basic` 和 internal scope，令牌没有 `realm_access`，服务账号不会因为默认角色 `user` 拿到用户权限。
- **Keycloak 镜像里没有 `awk`**；`kcadm.sh` 的 CSV 输出用 bash 的 `while IFS=, read` 处理。kcadm 的登录配置默认写在容器的 `~/.keycloak/kcadm.config`，脚本用 `--config <临时文件>` 并在结束时删除。
- **macOS 自带 bash 3.2**（`/usr/bin/env bash` 找到的是它）：没有关联数组（`local -A`），脚本只用普通数组。
- **Spring Security 7.1 的 `OAuth2ClientHttpRequestInterceptor`** 给 `RestClient` 加令牌：client_credentials 要用 `setPrincipalResolver` 固定一个主体（否则按当前登录用户分别缓存令牌），`setAuthorizationFailureHandler(authorizationFailureHandler(clientService))` 在对方返回 401 / 403 时删除缓存的令牌。默认时钟偏差 60 秒：`expires_in` 小于 60 的令牌每次都会重新获取。
- **LoadBalancer**：不要定义 `@LoadBalanced RestClient.Builder` bean（会替换 Spring Boot 的 `RestClient.Builder`，Alpaca starter 等所有 RestClient 都会去做服务发现）；`InternalHttpClients` 只给自己的客户端加 Spring Cloud 的 `DeferringLoadBalancerInterceptor`。
- 测试：`WebTestClient` 把 `//internal/...` 当成协议相对 URL（主机名 `internal`），多余斜杠的情况放在单元测试里测。用 `admin-cli` 的密码模式拿到的用户令牌没有 `realm_access`（作用域不同），只适合测"没有 internal scope"，不能代表前端用户令牌。

## P4-T05：开户流程（2026-12-07）

- **MapStruct 把 record 上的 `withXxx(...)` 方法当成目标属性**（`Unmapped target property: "withFundingStatus"`，因为开了 `unmappedTargetPolicy=ERROR`）。映射目标 record 上不要加 `with*` 复制方法，在 service 里重新构造。
- **Keycloak 的 `admin-cli` 用密码模式拿到的令牌没有 `sub`**（没有 `basic` scope），服务会返回 401 `Access token has no subject`。要用真实用户令牌就走前端（`web` client，授权码 + PKCE）；在浏览器页面里可以从 `sessionStorage` 的 `oidc.user:*` 取到令牌做调试。
- **`ProfileServiceImpl.getOrCreate` 不能整体加 `@Transactional`**：开户要在档案提交之后、事务之外调用 ledger（否则 ledger 慢或挂了会占着数据库事务，失败还会回滚档案）。用 `TransactionTemplate` 包住建档案的部分。

## P4-T06：管理员补发（2026-12-07）

- 本地 Keycloak 的 `admin-cli` 用密码模式拿到的令牌既没有 `sub` 也没有 realm 角色（Keycloak 26 的精简令牌），不能用来调 `/api/admin/**`；联调时用浏览器以 `admin` 登录 web，再从页面 `sessionStorage`（`oidc.user:*`）取令牌。
- account 新加的消费组 `account` 第一次启动时从 `ledger.events` 最早的消息读起（`auto-offset-reset=earliest`），历史上的开户 `ALLOCATE` 只会命中已是 `FUNDED` 的用户，条件更新不生效，只多写 `consumed_event` 行。
- 不连 Kafka 的 account 集成测试设 `spring.kafka.listener.auto-startup=false`，直接调用监听器 bean 测完整流程。

## P4-T08：平台对账（2026-12-07）

- ShedLock 的 `JdbcTemplateLockProvider` + `usingDbTime()` 用 `timezone('utc', CURRENT_TIMESTAMP)` 写和比较锁时间，存进 `TIMESTAMPTZ` 时按会话时区解释，和 SQL 里的 `now()` 不是同一个时间基准（JVM 时区不是 UTC 时相差若干小时）。测试里要模拟"别的实例持有锁"，用 `LockProvider.lock(...)` 拿锁、`SimpleLock.unlock()` 释放，不要手写 `INSERT ... lock_until = now() + ...`（锁会实际多占几个小时，后面的测试都拿不到锁）。释放锁仍可用 `UPDATE shedlock SET lock_until = locked_at`。
- `./gradlew bootRun --args='--x=a b'` 会按空格拆参数，cron 这类带空格的值用环境变量传（如 `LEDGER_RECONCILE_CRON='0 * * * * *'`）。
- Nacos 里的 `ledger.yaml` 是 P4-T02 时发布的版本（`dev.sh` 不覆盖已有配置），缺少 P4-T04 加的 `provision`；本任务联调前按仓库文件重新发布（值与代码默认值相同）。

## P5-T01：Spring Boot 4.1 gRPC、protobuf Gradle 插件 0.10.1（2026-12-07）

- **gRPC 已并入 Spring Boot 4.1**：starter 是 `spring-boot-starter-grpc-server`（`spring-boot-grpc-server` + spring-grpc-core 1.1.2 + grpc-java 1.84.1，由 Boot 的 BOM 管理），测试 starter 是 `spring-boot-starter-grpc-server-test`（**不是** `spring-boot-starter-grpc-test`，后者不存在）。配置前缀仍是 `spring.grpc.server.*`：`port`（默认 9090）、`reflection.enabled`（默认开）、`health.*`；`servlet.enabled` 默认关闭，所以和 Spring MVC 同时存在时 gRPC 仍跑在独立的 Netty 端口上。
- 实现 `XxxImplBase` 的类加 `org.springframework.grpc.server.service.@GrpcService` 即注册。异常映射用 `GrpcExceptionHandler` bean（`handleException` 返回 `StatusException`，不处理时返回 `null`）。
- 测试：`@SpringBootTest(properties = "spring.grpc.server.port=0")` + `@LocalGrpcServerPort`（`org.springframework.boot.grpc.test.autoconfigure`），用 `ManagedChannelBuilder.forAddress("localhost", port).usePlaintext()` 连真实端口。
- 指标：观测导出的是 `grpc_server_seconds`（标签 `rpc_service`、`rpc_method`、`grpc_status_code`）和 `grpc_server_active_seconds`，不是 design.md 9.3 写的 `grpc_server_processing_duration_seconds`。
- **protobuf 插件**：`com.google.protobuf:protobuf-gradle-plugin:0.10.1` 放进 build-logic，约定插件 `crypto-trading.grpc-proto` 应用。protoc 和 `protoc-gen-grpc-java` 是按平台下载的二进制（osx-aarch_64、linux-aarch_64、linux-x86_64 都有），版本写在版本目录里，必须与 Boot 管理的运行时（protobuf-java 4.36.2、grpc 1.84.1）一致。生成代码在 `build/generated/sources/proto`，不经过 Error Prone / NullAway（java-conventions 已排除 `build/generated`）。grpc 生成器加 `option '@generated=omit'`，避免 `javax.annotation.Generated`。
- grpcurl（`brew install grpcurl`，1.9.4）按 proto JSON 映射解析请求：`string` 字段不能传数字（`"user_id":1` 报 `expecting string`）。

## P5-T03：Spring Boot 4.1 gRPC 客户端（2026-12-07）

- starter `spring-boot-starter-grpc-client`。通道按名字配置：`spring.grpc.client.channel.<名字>.target`（如 `static://localhost:9095`，默认明文），代码里注入 `GrpcChannelFactory`，`createChannel("risk")` 后用生成的 `RiskServiceGrpc.newBlockingStub(channel)`；每次调用 `withDeadlineAfter(...)`，deadline 会随请求传给服务端。失败抛 `StatusRuntimeException`（`DEADLINE_EXCEEDED`、`UNAVAILABLE` 等）。
- 集成测试里的假服务端用 grpc-java 自己的 `ServerBuilder.forPort(0).addService(...).build().start()`（`integrationTestImplementation 'io.grpc:grpc-netty'`，版本由 Boot 管理），再用 `@DynamicPropertySource` 把 `spring.grpc.client.channel.risk.target` 指向 `static://127.0.0.1:<端口>`。
- 依赖 `spring-cloud-starter-vault-config` 后，切片测试（`@WebMvcTest`）也会初始化 Vault：测试资源 `no-nacos.properties` 要加 `spring.cloud.vault.enabled=false`，否则报 `Cannot configure RoleId`。

## P5-T10：Spring Cloud Contract 5.0.3（Gradle 9.9、Boot 4.1，2026-12-08）

- **不在 Spring Cloud 2025.1.5 的 BOM 里**，platform 单独导入 `org.springframework.cloud:spring-cloud-contract-dependencies:5.0.3`。Gradle 插件 `org.springframework.cloud:spring-cloud-contract-gradle-plugin:5.0.3`（插件 id `org.springframework.cloud.contract`）支持 Gradle 9.9 和配置缓存。
- 插件要从 build-logic 的约定插件里应用；在模块的 `plugins {}` 里直接写会报 "Plugin not found"。
- **插件自己用 `testing.suites.register("contractTest", JvmTestSuite)` 注册套件**，所以 `test-conventions` 不能再创建同名套件，只能用 `matching { it.name == 'contractTest' }` 去配置。
- 插件的任务有 `generateContractTests`、`copyContracts`、`generateClientStubs`、`verifierStubsJar`、`contractTest`（`check` 依赖 `contractTest`）。stubs jar 里的路径是 `META-INF/<group>/<artifact>/<version>/{contracts,mappings}/<消费方>/`。
- **`copyContracts` 会读 `contractTestRuntimeClasspath`**。所以把另一个模块的 stubs jar 放进 `contractTestRuntimeOnly`，在两个服务互为生产方和消费方（order ↔ ledger）时任务依赖会成环。做法：单独建一个可解析的配置，只加到 `contractTest` 任务的 classpath。
- classpath 带来 RestAssured spring-mock-mvc 5.5.7 和 WireMock 3.13.2。生成的 MockMvc 测试用 `RestAssuredMockMvc.mockMvc(...)`，`postProcessors(jwt()...)` 可以给每个请求加令牌。
- **消息契约不需要消息中间件**：生成的测试注入 `ContractVerifierMessaging`、`ContractVerifierObjectMapper`。自动配置里的 NoOp 实现只在缺 bean 时生效，自己提供这两个 bean，`receive` 返回 `ContractVerifierMessage`（覆盖 `convert`，原样返回）即可。
- 消费方不需要 Spring：JUnit 5 的 `StubRunnerExtension` 可以设置 `messageVerifierSender(...)`，`trigger(label)` 时把 stub 消息交给它；REST stub 用 `findStubUrl("<artifact>")` 取 WireMock 地址。


## P8-T01：Loki 3.7、Tempo 3.1、Alloy 1.22、OTel Collector 0.166（2026-12-10）

版本来源：各项目 GitHub Releases 的最新稳定版（Loki v3.7.11 2026-11-27、Tempo v3.1.1 2026-10-21、Alloy v1.22.0 2026-11-13），OTel Collector 用 Docker Hub `otel/opentelemetry-collector-contrib` 的最新标签 0.166.0（2026-11-25）。四个镜像都有 `linux/arm64`（`docker manifest inspect` 确认）。Collector 用 contrib 发行版，因为 P8-T02 的尾部采样处理器只在 contrib 里。

- **Tempo 3 单进程模式**：`-target=all`，不需要 Kafka（3.x 的分布式部署才要 `ingest.kafka`）。2.x 的 `ingester`、`compactor` 配置块已删除，保留期改写在 `backend_scheduler.provider.compaction.compaction.block_retention` 和 `backend_worker.compaction.block_retention`。空闲时后台任务每 15 秒记一条 `no jobs found`（warn / error 级别），是正常现象。没有配置 `metrics_generator.storage.path` 时启动日志提示 metrics generator 未启用，也是预期（P8-T01 不开，省内存）。
- **镜像里没有 shell**：Loki、Tempo、Collector 的镜像都没有 `sh` / `wget` / `curl`。Tempo 二进制自带 `-health`（探测 `/ready`），健康检查直接用它；Loki 和 Collector 没有健康检查子命令，所以 `obs` 里加了一个一次性容器 `obs-healthcheck-tools`（`busybox:1.38.0-musl`，静态链接），把 busybox 复制到数据卷，两者挂载后用 `/hc/busybox wget` 检查。`docker compose up --wait` 把正常退出的一次性容器当作成功。Alloy 镜像是 Ubuntu，有 bash，用 `/dev/tcp` 检查 `/-/ready`。
- **Collector 0.166**：`otlp` 导出器改名为 `otlp_grpc`（旧名仍可用，但启动时报 deprecated 警告）；自身指标用 `service.telemetry.metrics.readers[].pull.exporter.prometheus`（8888）。配置可以先用 `otelcol-contrib validate --config=...` 检查。
- **Prometheus 3.16**：Exemplar 仍要 `--enable-feature=exemplar-storage`（启动日志 `Experimental in-memory exemplar storage enabled`）。
- **Loki 3.7**：结构化元数据默认开启（schema v13 + tsdb）。`trace_id` 放结构化元数据而不是标签（每个请求一个值，做标签会让流数爆炸），查询写 `{service_name="x"} | trace_id="..."`。保留期要同时设 `limits_config.retention_period` 和 `compactor.retention_enabled` + `delete_request_store: filesystem`。`-verify-config` 可以离线检查配置。
- **Grafana 13 数据源关联**：
  - Loki 派生字段用 `matcherType: label`、`matcherRegex: trace_id`（按结构化元数据匹配），`url: "$${__value.raw}"`——provisioning 文件里 `$` 会被当作环境变量展开，必须写成 `$$`。派生字段由前端处理，经 `/api/ds/query` 查询时返回的字段上看不到链接，要在 Explore 里看。
  - Tempo `tracesToLogsV2` 用 `tags: [{key: service.name, value: service_name}]` + `filterByTraceID`，生成的查询是 `{service_name="<服务>"} | ... contains "<traceId>" ... or trace_id="<traceId>"`，所以 Loki 的 `service_name` 标签必须等于 span 的 `service.name`（`spring.application.name`）。P8-T03 改为自定义查询：Trace 级的按钮用的是根 span 的服务（gateway），查不到其他服务的日志。
  - 经 `/api/ds/query` 按 ID 查 Trace 时 `queryType` 要写 `traceId`；写 `traceql` 会把 ID 当成 TraceQL 解析，返回 400。
- **Alloy 1.22**：`local.file_match` → `discovery.relabel`（从 `__path__` 取文件名作为 `service_name`）→ `loki.source.file`。不要设 `tail_from_end = true`：新出现的文件会从末尾开始读，丢掉文件创建到被发现之间（最多一个 `sync_period`）写入的行；读取位置存在 `--storage.path`（数据卷 `alloy-data`），重启不会重复发送。`alloy fmt` 用制表符缩进，仓库文件用空格，内容一致即可。

## P8-T02：Micrometer Tracing 1.7 + OpenTelemetry 1.62、datasource-micrometer 2.3、Collector 尾部采样（2026-12-10）

版本来源：Micrometer Tracing、OpenTelemetry 由 Spring Boot 4.1.3 BOM 管理（1.7.3 / 1.62.0）；datasource-micrometer 2.3.1 取自 Maven Central（2026-12-10 的最新版，按 Boot 4.1.2 构建），`net.ttddyy.observation:datasource-micrometer-bom` 进 `platform`。

- **Boot 4.1 的模块拆分**：链路的自动配置在 `spring-boot-micrometer-tracing-opentelemetry`（依赖 `spring-boot-opentelemetry`），但它不带 `micrometer-tracing-bridge-otel` 和 OTLP 导出器，要自己加（starter `spring-boot-starter-opentelemetry` 会加，但同时带 `micrometer-registry-otlp`，把指标也推给 OTLP，所以不用）。导出地址属性是 `management.opentelemetry.tracing.export.otlp.endpoint`（不是 Boot 3 的 `management.otlp.tracing.endpoint`），没设置时不创建导出器。`opentelemetry-exporter-otlp` 默认用 OkHttp 发送，排除 `opentelemetry-exporter-sender-okhttp`、改用 `opentelemetry-exporter-sender-jdk`，少一个依赖。
- **采样**：`management.tracing.sampling.probability` 默认 0.1，服务端设成 1.0，由 Collector 尾部采样；Exemplar 默认只带已采样的 Trace（`management.tracing.exemplars.include=sampled-traces`），服务端全采样后每个桶都有 Exemplar。
- **Observation 过滤**：`management.observations.enable.<前缀>=false` 关闭整类 Observation（span 和指标一起没了）；按上下文过滤用 `ObservationPredicate` bean（Boot 自动注册到 `ObservationRegistry`）。`Tracer.NOOP.currentSpan()` 返回 no-op span 而不是 null；OTel 桥接在没有 span 时返回 null。Predicate 在 Observation 创建时调用，这时上下文里只有显式设置的父 Observation（datasource-micrometer 会把查询的父设为连接 Observation，被丢弃的父是 `Observation.NOOP`），所以判断"是否在 span 内"要同时看 `Tracer.currentSpan()`。
- **Spring Kafka 4.1**：`KafkaRecordSenderContext.getDestination()` / `KafkaRecordReceiverContext.getSource()` 是 Topic 名，按 Topic 过滤 Observation 用它们。
- **RestClient**：`RestClient.builder()` 自己创建时默认不带 Observation，要 `.observationRegistry(...)`（Boot 注入的 `RestClient.Builder` 已经设好）。common-web 的 `InternalHttpClients` 现在传入 `ObservationRegistry`。
- **Spring gRPC（Boot 4.1）**：客户端、服务端 Observation 默认开启（`spring.grpc.{client,server}.observation.enabled`），span 名为 `crypto.risk.RiskService/Check`，W3C 上下文经 metadata 传播，不需要额外配置。
- **Spring Cloud Gateway 2025.1**：每个请求有服务端 span（`http get`，没有路由模板）和路由的客户端 span（`HTTP GET`），后端服务的 span 挂在后者下面。
- **datasource-micrometer 2.3**：属性 `jdbc.includes`（只留 `CONNECTION`、`QUERY`，不记 `FETCH` / 结果集）、`jdbc.datasource-proxy.include-parameter-values=false`（参数值不进 span）、`jdbc.opentelemetry.metrics.enabled=false`。span 名为 `connection` / `query`，SQL 在属性 `jdbc.query[0]`。
- **Collector `tail_sampling`（0.166）**：策略之间是"或"（任一策略要保留就保留）；`probabilistic` 按 trace ID 哈希，同一 Trace 的决定稳定；`decision_cache` 让决定之后到达的 span 沿用决定（下单几小时后的成交回报仍属同一 Trace）。配置里可以用 `${env:OTEL_SAMPLING_PERCENTAGE:-10}` 默认值语法。指标 `otelcol_processor_tail_sampling_count_traces_sampled{policy,decision}` 可以核对各策略的命中数。
- **Tempo 查询**：`GET /api/v2/traces/<id>` 查不到时返回 200 和 `{"trace":{}}`，不是 404，脚本判断时要看 `trace.resourceSpans`。


## P8-T03：Spring Boot 4.1 ECS 日志字段、Keycloak 26.8 JSON 日志与事件（2026-12-10）

没有新增依赖版本（`micrometer-tracing-bridge-otel` 由 runtimeOnly 改为 implementation，版本仍由 Spring Boot BOM 管理）。

- **Spring Boot 4.1 的 ECS 格式**：MDC 的键按点号嵌套（`ContextPairs.nested`），`user.id` 输出为 `"user":{"id":...}`。Micrometer Tracing 往 MDC 里放的是 `traceId` / `spanId`，原样输出就不是 ECS 字段。`logging.structured.json.rename.traceId=trace.id` 可以改名，但输出是扁平的 `"trace.id"` 键，和其他嵌套字段不一致；改用自己的 `io.micrometer.tracing.otel.bridge.Slf4JEventListener("trace.id", "span.id")` bean（Boot 的同类型 bean 是 `@ConditionalOnMissingBean`，自动配置要排在 `OpenTelemetryTracingAutoConfiguration` 之前），输出为 `"trace":{"id":...},"span":{"id":...}`，Micrometer 的旧键不再出现。
- **按 profile 加默认值**：`EnvironmentPostProcessor` 没有声明顺序时排在配置数据处理之后，这时 `application.yml`、环境变量里的 profile 都已确定，可以用 `environment.matchesProfiles("dev")` 判断。`logging.file.name` 里可以用 `${CRYPTO_TRADING_LOG_DIR:logs}` 这样的占位符；`bootRun` 的工作目录是模块目录，所以日志目录由 Gradle 以绝对路径传入。`SPRING_PROFILES_INCLUDE` 环境变量与 `application.yml` 的 `spring.profiles.active` 叠加，不会替换 `mock` / `paper`。
- **MDC 与 try-with-resources**：`MDC.putCloseable` 在 `catch` 块执行前就已关闭，所以 catch 里的错误日志没有该字段。要让错误日志也带 `order.id`，把整个 try / catch 放进 `LogFields.withOrderId(id, ...)`。
- **Keycloak 26.8 日志**：`KC_LOG=console,file`、`KC_LOG_FILE`、`KC_LOG_FILE_OUTPUT=json`、`KC_LOG_FILE_JSON_FORMAT=ecs`。Quarkus 的 ECS 输出是扁平键（`"log.level"`、`"log.logger"`），Loki 的 `| json` 解析后是 `log_level`、`log_logger`。文件默认 10 MB 滚动、保留 5 个（`keycloak.json.1` …，不匹配 Alloy 的 `*.json`）。`jboss-logging` 事件监听器默认把成功事件记为 DEBUG，26.x 的 SPI 选项写法是 `KC_SPI_EVENTS_LISTENER__JBOSS_LOGGING__SUCCESS_LEVEL=info`（双下划线分隔 SPI、提供者和选项名）。用户事件和管理事件的开关是 realm 设置（`eventsEnabled` / `adminEventsEnabled`），本项目的 realm 文件里已经打开；管理事件的日志只有操作类型、资源路径等，不含 representation；用户事件里的 `token_id`、`refresh_token_id` 是令牌的 `jti`（ID），不是令牌本身。
- **Keycloak 容器日志的采集方式**：Docker Desktop for Mac 的容器日志在虚拟机里，Alloy 只能经 Docker socket（`discovery.docker` + `loki.source.docker`）读取，等于把宿主机 Docker 的控制权交给 Alloy。改为让 Keycloak 写文件到绑定挂载的仓库 `logs/`（Docker Desktop 的文件共享会映射权限，容器内的 keycloak 用户可写），和服务日志走同一条 Alloy 管道。
- **Grafana 13 的 Tempo → Loki 自定义查询**：`tracesToLogsV2.customQuery: true` + `query: '{service_name=~".+"} | trace_id="$${__trace.traceId}"'`（provisioning 文件里 `$` 写成 `$$`），Trace 上的按钮名从 "Logs for this trace" 变成 "Related logs"，span 上的链接也用这个查询。数据源 provisioning 只在 Grafana 启动时读取，改后要重启容器（仪表盘是每 30 秒重新加载）。

## P8-T04：Micrometer 指标的注册与 Prometheus 导出（2026-12-10）

没有新增依赖版本（common-observability 的测试加了 `micrometer-registry-prometheus`，版本由 Spring Boot BOM 管理；新增 Gradle 插件 `java-test-fixtures`，Gradle 自带）。

- **同名 Gauge 只认第一次注册**：Micrometer 按名字和标签去重，第二次 `Gauge.builder(...).register` 返回已有的 Gauge，新传入的对象不会被读取。所以带 Gauge 的门面（`LedgerMetrics`、`AuditMetrics`、`StrategyMetrics`）在服务里必须是一个 bean；只有计数器、计时器的门面（`MarketMetrics`、`AccountMetrics`）可以多次创建，`Counter.builder(...).register` 每次返回同一个计数器。
- **计时器的 Prometheus 类型**：没打开 `percentiles-histogram` 的 Timer 导出为 `summary`（只有 `_count`、`_sum`，另有 `_max` gauge），不能跨实例算分位数。Spring gRPC 的 `grpc.server` Observation 默认就是这样；`management.metrics.distribution.percentiles-histogram.grpc.server=true` 后为 `histogram`，名字和标签不变。
- **Kafka 客户端指标的标签**：Spring Kafka 把 Kafka 客户端指标交给 Micrometer（`kafka_consumer_*`、`kafka_producer_*`、`kafka_stream_*`），标签含 `client_id`、`spring_id`（`kafkaConsumerFactory.consumer-<消费组>-<n>`），Streams 还有 `process_id`（UUID）、`thread_id`；Spring Kafka 监听器的 Observation 指标 `spring_kafka_listener_*` 带 `messaging_kafka_consumer_group`。消费组随机的监听器（market-data 推送、strategy 运行时）因此每个进程一组新的序列，重启后旧序列在 Prometheus 中过期，不随用户或订单增长。
- **Prometheus 文本格式**：计数器的 `# TYPE` 行就是带 `_total` 的名字（`# TYPE trade_orders_total counter`）；Histogram 的 `# TYPE` 是基础名，样本为 `_bucket` / `_count` / `_sum`，`_max` 是单独的 gauge 族。

## P8-T05：中间件 exporter（2026-12-10）

| 组件 | 版本 | 来源 |
| --- | --- | --- |
| postgres_exporter | `quay.io/prometheuscommunity/postgres-exporter:v0.21.1` | GitHub prometheus-community/postgres_exporter 最新正式版（2026-11-18），镜像含 `linux/arm64` |
| redis_exporter | `oliver006/redis_exporter:v1.99.0-alpine` | GitHub oliver006/redis_exporter 最新正式版（2026-11-24），含 `linux/arm64` |
| kafka_exporter | `danielqsj/kafka-exporter:v1.12.0` | GitHub danielqsj/kafka_exporter 最新正式版（2026-12-03），含 `linux/arm64` |

- **postgres_exporter 与 PostgreSQL 18**：`stat_statements` 收集器调用 `pg_stat_statements(boolean)`，需要 `shared_preload_libraries` 含 `pg_stat_statements`、在被连接的库里 `CREATE EXTENSION`，并且登录角色对扩展所在 schema 有 USAGE（否则报"函数不存在"，不是"权限不足"）。`pg_monitor` 角色足够读统计视图和 `pg_stat_statements`。PostgreSQL 不允许新建 `pg_` 开头的角色。
- **kafka_exporter 与 Kafka 4.4（KRaft）**：Kafka 4 去掉了很旧的协议版本，exporter 用 `--kafka.version=3.9.0` 声明协议版本后可以正常读 Topic offset 和消费组积压（KRaft 下消费组由 broker 管理，exporter 不需要 ZooKeeper）。
- **redis_exporter 与 Redis 8.8**：`REDIS_PASSWORD` 环境变量即可认证，`INFO` 各项正常导出。
- **Nacos 3.3 与 Keycloak 26.8 自带的指标**：Nacos 的 `/nacos/actuator/prometheus` 在 8848 端口（开了鉴权也不需要令牌）；Keycloak 的 `/metrics` 在管理端口 9000（`KC_METRICS_ENABLED=true`）。

## P8-T06：大盘相关（2026-12-10）

- **postgres_exporter `--collector.stat_statements.include_query`**：查询文本不是每个序列的标签，而是单独的 `pg_stat_statements_query_id{queryid, query}`。`pg_stat_statements` 只规范化普通语句（常量换成 `$1`），工具语句（`ALTER ROLE ... PASSWORD '...'`、`SET` 等）按原文记录（`pg_stat_statements.track_utility` 默认 `on`），所以打开后密码会进 Prometheus。本项目不打开 `include_query`，并设 `pg_stat_statements.track_utility=off`。
- **从 Prometheus 删除序列**：需要 `--web.enable-admin-api`（本项目平时不开）。`delete_series` + `clean_tombstones` 后样本立即查不到，但 head 块索引里的标签值（`/api/v1/label/<名字>/values`、`/api/v1/series`）要到下一次 head 压缩（约 2 小时）才消失，WAL 中的序列记录要到 checkpoint；要立刻彻底清除只能删数据卷。
- **Prometheus `up` 的标签**：`honor_labels: true` 只影响抓到的样本；Prometheus 自己生成的 `up`、`scrape_*` 只带目标标签。要按 `application` 看 `up`，目标文件里要写这个标签。
- **Micrometer 虚拟线程指标**（`io.micrometer:micrometer-java21`，版本由 Micrometer BOM 管理，JDK 25）：Spring Boot 在它在 classpath 上时自动注册 `VirtualThreadMetrics`，导出 `jvm_threads_virtual_live_threads{scheduling_status="mounted|queued"}`、`jvm_threads_virtual_parallelism`、`jvm_threads_virtual_pinned_seconds`（summary）、`jvm_threads_virtual_submit_failed_total`；pinned 和提交失败来自 JFR 事件流。
- **Grafana 13 面板时间覆盖**：`timeFrom: "now/d"` 让面板只看"今天到现在"，`$__range` 随之变成今天的长度；面板标题右侧默认显示 "Today so far"，会挤掉窄面板的标题，用 `hideTimeOverride: true` 隐藏。
- **kiosk 模式截图**：`?kiosk` 隐藏导航和变量以外的界面，长大盘要把视口调高或滚动后分段截图。

## P9-T01：Jib 3.5.5 多平台镜像、JDK 25 AOT 缓存、前端镜像（2026-12-10）

**Jib 3.5.5**
- `jibDockerBuild` 只能构建一个平台（镜像要装进本机 Docker，一个标签只放一个平台），配置两个平台会报错；`jib`（直接推送仓库）可以构建多平台，推出的是清单列表。约定插件按命令行任务名切换：任务里有 `jib` 时用 `arm64` + `amd64`，否则用本机架构。用一次性的 `registry:3` 验证：`./gradlew :services:risk:jib -Pimage.registry=localhost:5001/ct -Djib.allowInsecureRegistries=true` 推出 `linux/arm64`、`linux/amd64` 两个清单，amd64 镜像的配置里 `architecture: amd64`、入口参数和 `org.opencontainers.image.source` 标签都正确。不需要 QEMU（Jib 不在镜像里运行命令）。
- `to.image` 不带标签时，Jib 把 `latest` 当作主标签，`to.tags` 只是额外标签（`jibDockerBuild` 同时打出 `:latest` 和 `:dev`）。约定插件把标签写进 `to.image`，不用 `to.tags`。
- GitHub Actions 中 `docker/login-action` 把凭据写进 `~/.docker/config.json`，Jib 直接读取。
- 镜像约 640–850 MB（Temurin JRE noble 约 280 MB + 依赖）。
- `-XX:MaxRAMPercentage=75`：`docker run -m 512m` 时 `MaxHeapSize` = 384 MB。gateway 镜像以 `--network host` 连 Compose `core` 启动 2.5 秒，`/actuator/health` 为 `UP`，`docker stats` 约 280 MiB。Docker Desktop 的 host 网络让容器能访问宿主机发布在 127.0.0.1 上的端口，但宿主机访问不到容器里监听的端口（健康检查在容器内用 bash `/dev/tcp`）。

**JDK 25 AOT 缓存（JEP 514 命令行简化、JEP 515 方法剖析）**
- 生成缓存必须**运行一次应用**（训练运行）：`java -XX:AOTCacheOutput=app.aot ...`，JVM 退出时写缓存；运行时 `-XX:AOTCache=app.aot`。缓存与 JDK 构建、CPU 架构、classpath（路径、jar 的大小和修改时间）绑定，arm64 和 amd64 要各训练一次，并且要在与运行时完全相同的镜像文件布局中训练。
- **Jib 默认的分层布局不能用**：classpath 里有目录 `/app/classes`、`/app/resources`，训练时报 `Cannot have non-empty directory in paths`。`containerizingMode = 'packaged'`（模块打成 `/app/classpath/<模块>-plain.jar`）可以。
- 实测（alpaca-mock，packaged 布局，镜像内训练，`-Dspring.context.exit=onRefresh`，`--cpus=2 -m 768m`）：缓存 61 MB；完整启动 0.78 秒 → 0.44 秒（3 次一致）。
- **服务不能脱离中间件训练**：account 在读取 Vault 配置（`spring.config.import`）时就失败退出；gateway 一直重试连接 Nacos。要训练，必须连着中间件运行，或者为每个服务加一个关闭 Nacos、Vault、数据库、Kafka 的训练 profile（覆盖到的类也更少）。
- **Jib 不能执行训练**：Jib 只组装文件层，不运行任何命令。可行的做法只有在 Jib 之外：(a) 在 Jib 镜像上再用 Dockerfile `RUN` 训练（每个架构一次，amd64 / arm64 要原生运行器或 QEMU，还要上面的训练 profile）；(b) 部署时训练（例如首个 Pod 或 Job 连真实中间件训练后把缓存写进卷，之后的副本读取）。两者都超出 P9-T01 的范围。**用户决定放弃 AOT 缓存**（2026-12-10，design.md 10.4 已修改）；以后要重新考虑时，从这里的实测出发。

**前端镜像**
- `node:26.15.0-alpine3.24`（当前 LTS，`lts-alpine` 与 `lithium-alpine` 同一摘要）只在构建机平台运行（`--platform=$BUILDPLATFORM`），最终阶段 `nginxinc/nginx-unprivileged:1.30.6-alpine-slim` 只 COPY，所以 `docker buildx build --platform linux/amd64,linux/arm64` 不需要模拟。官方 `nginx` 镜像以 root 启动，改为非 root 需要在最终阶段 `RUN` 修改权限（跨平台时要模拟），所以用 unprivileged 版本（uid 101，监听 8080）。
- Vite 在构建时读取 `VITE_*`，环境变量优先于 `web/.env`。为了不让空值覆盖 `web/.env`，Dockerfile 在构建前 `unset` 没有传值的构建参数；已验证不传参数时全部来自 `web/.env`，只传 `VITE_OIDC_AUTHORITY` 时只有它被替换。
- Node 25 起不再附带 corepack，构建阶段 `npm install --global corepack@0.36.0` 后按 `packageManager` 使用 pnpm 12.21.0。
- **GHCR 首次推送的竞争**（CI 运行 48516763855，提交 `6a2da0c`）：用 `GITHUB_TOKEN` 第一次推送某个镜像时，GHCR 由第一个请求创建包（自动关联到仓库，公开仓库的包默认公开），Jib 同时上传的其他层可能在包建好前到达而被拒（account、market-data 报 "perhaps you should make sure you have permissions"，包的创建时间与失败时间相差不到 1 秒；gateway、audit-service、ledger 同一次运行成功）。包建好以后不再出现。工作流的 Jib 步骤因此加了 `--continue`，失败后等 15 秒重试一次（已推送的层会跳过）。新增服务时第一次推送可能用到这次重试。

## P9-T02：k3d 5.9.0、k3s v1.37.3、Helm 4.3.3（2026-12-10）

- 工具：Homebrew 的 k3d 5.9.0（默认 k3s 是 v1.36.4，配置文件里固定为 `rancher/k3s:v1.37.3-k3s1`，stable 频道）、Helm 4.3.3；kubectl 用 Docker Desktop 自带的 v1.36.1（与 1.37 相差一个小版本，在支持范围内）。
- 配置文件 `apiVersion: k3d.io/v1alpha5`；`--registry-config` 指向的文件被复制成节点的 `/etc/rancher/k3s/registries.yaml`，containerd 拉 ghcr.io 时带上其中的凭据。验证：节点内 `crictl pull ghcr.io/k3d-io/k3d-tools:5.9.0` 成功；本项目不存在的标签返回 `NotFound`（匿名请求在取令牌时就是 `DENIED` / 403）。
- **k3s 1.37 自带 Gateway API CRD**：`kube-system` 下有 HelmChart `gateway-api-crd`（`gateway-api-crd-1.7.1.tgz`），创建集群后有 10 个 `gateway.networking.k8s.io` CRD。P9-T06 安装 Envoy Gateway 时要确认它和自带的 CRD 版本是否冲突，必要时用 `--disable=gateway-api-crd`（`k3s server --help` 列出的可选值：coredns、servicelb、traefik、local-storage、metrics-server、runtimes、gateway-api-crd）或让 Envoy Gateway 不装 CRD。
- `k3d image import` 导入本地镜像后，Pod 设 `imagePullPolicy: IfNotPresent` 即可运行（alpaca-mock 启动 1.07 秒，web 的 `/healthz` 正常）。
- Alpine 镜像里 `localhost` 解析为 `::1`，web 的 Nginx 只监听 IPv4 的 8080，所以在 Pod 里 `wget localhost:8080` 被拒绝；用 `127.0.0.1` 或 Pod IP（探针就是这样）正常。

## P9-T03：CloudNativePG 1.30.2、Strimzi 1.3.1、基础设施 Chart（2026-12-10）

- **TimescaleDB 与 CNPG：** CNPG 自己的扩展镜像 `timescaledb-oss`（`cloudnative-pg/postgres-extensions-containers`）用 PGDG 的 Apache-2.0 版本构建，没有连续聚合，market-data 的 `bar_1d`（V4）用不了；`timescale/timescaledb-ha` 镜像 CNPG 维护者明确不支持。**用户决定（2026-12-10）：** 自建镜像 `deploy/postgres/Dockerfile`：`ghcr.io/cloudnative-pg/postgresql:18.7-standard-trixie` + Timescale 官方 apt 源（packagecloud，trixie，有 arm64）的 `timescaledb-2-postgresql-18=2.32.1~debian13-1807` 和 loader。实测：`SHOW timescaledb.license` 为 `timescale`，在临时 schema 中建超表和连续聚合成功后删除。
  - 这个包带着所有更早 2.x 版本的库（约 400 MB，用于原地升级旧集群），只保留当前版本后镜像从 1.6 GB 降到约 1.0 GB（基础镜像本身 955 MB）。
  - **CNPG 从镜像标签读取 PostgreSQL 主版本**：标签 `dev` 或提交 SHA 会被拒绝（`spec.imageName: Invalid value ... invalid version tag`），所以标签是 `deploy/postgres/VERSION` 的 `18.7-timescaledb-2.32.1`，CI 推送 `<VERSION>-<提交 SHA>`。
  - CI 在 amd64 运行器上构建 arm64 镜像要执行 `apt-get`，加了 `docker/setup-qemu-action`（web 镜像的 Node 阶段在构建机平台运行，不需要）。
  - CNPG 的 `pg_stat_statements` 由参数 `pg_stat_statements.*` 自动加入 `shared_preload_libraries`，结果为 `timescaledb,pg_stat_statements`。
  - CNPG 的 `bootstrap.initdb` 必须有属主角色（这里叫 `crypto`，不给服务用）；服务的角色、schema、`search_path`、只读默认值和 `REVOKE` 由 `postgres-init` Job（`deploy/helm/infra/files/postgres-init.sh`，幂等）完成，结果与 Compose 一致。CNPG 的声明式角色 / `Database` 资源表达不了 `ALTER ROLE ... SET` 和 `REVOKE ... FROM PUBLIC`，所以没有用。
- **Strimzi：** 正式版 1.3.1（2026-11-04）只支持 Kafka 4.3.x，支持 4.4.0 的 1.4.0 只有 rc1。**用户决定（2026-12-10）：** k3d 用 Strimzi 1.3.1 + Kafka 4.3.2，Compose 和测试仍用 4.4.0（4.4 客户端连 4.3 broker 兼容）。Strimzi 1.x 只有 `kafka.strimzi.io/v1` API，KRaft 必须用 `KafkaNodePool`（这里一个 `dual` 池，controller + broker）。Chart 来自 `oci://quay.io/strimzi-helm/strimzi-kafka-operator`，Operator 默认只看安装它的命名空间（`ct-infra`）。Topic Operator 按 `deploy/kafka/topics.txt` 生成的 18 个 `KafkaTopic`（含 `.DLT`）全部 Ready，分区 6、保留时间与 `scripts/kafka-topics.sh` 一致。
- **Helm 4 跟随 Chart 内的符号链接**（只打 INFO 日志）：`deploy/helm/infra/files/` 里的链接指向 realm 文件、Nacos 初始配置、Avro Schema 和共用脚本，不复制。P9-T05 的 Argo CD 只允许指向仓库内部的链接，这些都在仓库内。
- **初始化 Job 不可变：** 已存在的 Job 不能改 `spec.template`（`field is immutable`），Helm 升级会失败。所以 Job 名是 `<名称>-<哈希>`，哈希取整个渲染后的 Job spec（含镜像、命令、从 ConfigMap 挂载的脚本 / 配置 / Schema 的哈希注解）和密钥值的哈希（`install-infra.sh` 传入 `infra.secretsChecksum`）：内容不变就不重跑，变了就是新 Job、旧的由 Helm 删除。没有用 Helm hook：Argo CD 会把 post-install hook 当作 PostSync，要等全部资源健康后才运行，而 Keycloak 和 Apicurio 要等 `postgres-init` 建好角色才能就绪，会互相等待。失败的升级留下的 Job 不在发布里，`install-infra.sh` 会删除。
- **依赖顺序：** Keycloak、Apicurio 的 init 容器循环 `psql` 直到自己的角色能登录；Nacos、Schema、Keycloak client 的 Job 先等对方就绪。等待用的 `curl` 要加超时（`-m 5`）：Service 还没有就绪端点时连接会一直挂起，不会立即失败。
- **Vault dev 模式重启丢数据：** Compose 中由 `dev.sh up core` 每次重新初始化；k3d 中 Vault Pod 里有一个 `init` 容器每 10 秒检查 KV 挂载和 AppRole，缺了就执行 `scripts/vault-init.sh`（脚本在没有 `.env.local` 时从环境变量读取同名的值）。实测：结束 Vault 进程后容器重启，约 10 秒内重新初始化完成。
- **Vault dev 模式会把根令牌打印到标准输出，镜像入口还把它放在 `vault server` 的命令行参数里**（`ps` 可见）。Compose 中 Alloy 只采集 `logs/*.json`，不会采到；P9-T07 让 Alloy 采集 Pod 标准输出时，必须排除 Vault 的日志（或丢弃含 `Root Token` 的行），`scripts/check-log-secrets.sh` 也要覆盖。
- **Alpine 工具镜像：** 初始化脚本需要 bash、curl、jq，Job 用 `alpine:3.25.0` 启动时 `apk add`（需要外网）；32 MiB 内存上限下 `apk` 被 OOMKilled，改为 128 MiB。
- **Keycloak 日志：** k3d 中不写文件，`KC_LOG_CONSOLE_OUTPUT=json` + `KC_LOG_CONSOLE_JSON_FORMAT=ecs` 输出到标准输出（P9-T07 由 Alloy 从 Pod 采集）。
- **Nacos `common.yaml`：** k3d 中服务连的是集群内地址，所以 `nacos-init` 发布 `deploy/helm/infra/files/nacos-common.yaml`（Redis `redis.ct-infra`、Kafka `kafka-kafka-bootstrap.ct-infra:9092`、Apicurio `http://apicurio.ct-infra:8080/apis/registry/v3`、OTLP `http://otel-collector.ct-obs:4318/v1/traces`），其他 Data ID 原样使用 `deploy/nacos/dev`。`order.yaml` 的 `spring.grpc.client.channel.risk.target: static://localhost:9095` 和 `gateway.yaml` 的 CORS 来源仍是 Compose 的值，留给 P9-T04（服务的环境变量覆盖）和 P9-T06（入口地址）。
- **镜像导入判断：** Docker Desktop 的 containerd 镜像存储里 `docker image inspect` 的 `Id` 是索引摘要，节点上 `crictl` 给的是配置摘要，二者不同；`install-infra.sh` 比较层的 diff ID 列表来判断节点上是否已经是同一次构建。

## P9-T04：库 Chart 与应用 Chart（2026-12-10）

- **Keycloak 地址：** realm 的 `KC_HOSTNAME` 仍是 `http://localhost:8180`（P9-T06 才改成 HTTPS 入口），令牌的 `iss` 是这个地址，Pod 里却连不上它。库 Chart 给服务加 `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWKSETURI`（集群内的 `/certs`）和 `CRYPTOTRADING_INTERNALCLIENT_TOKENURI`（集群内的 `/token`）：issuer-uri 和 jwk-set-uri 同时存在时，Spring Boot 从后者取密钥、仍按前者检查 `iss`（servlet 和 WebFlux 的 gateway 都一样）。实测 `alice` 经 `web` client 登录后访问各服务正常，`svc-*` 的内部调用正常。Pod 里脚本登录时，Keycloak 登录页表单的 `action` 是 `localhost:8180`，要换成集群内地址。
- **alpaca-mock：** `application-mock.yml` 写的是 `localhost:8099` / `8098`，库 Chart 的 `alpaca-mock` 地址组用环境变量（`ALPACA_TRADINGURL` 等）指向本命名空间的 Service `alpaca-mock`；这个主机名本来就在 `alpaca.mock-hosts` 默认值里，live 保护照常生效。`ALPACA_TARGET=paper` 时这些变量会盖掉 starter 的默认地址，所以地址组只用于 mock，要连模拟盘时去掉这一组。
- **order → risk：** Nacos `order.yaml` 的 `static://localhost:9095` 由环境变量 `SPRING_GRPC_CLIENT_CHANNEL_RISK_TARGET=static://risk:9095` 覆盖（环境变量优先于 `spring.config.import` 导入的配置）。
- **Jib 镜像默认以 root 运行**（Eclipse Temurin 基础镜像没有设置用户）。Pod 固定 `runAsUser: 1000`（镜像里的 `ubuntu` 用户），根文件系统只读：Spring Boot 的临时目录用 `/tmp` emptyDir；**Nacos 客户端把配置快照（Nacos 不可用时的兜底）写在 `~/nacos`、自己的日志写在 `~/logs/nacos`**，home 不可写时每次拉配置都报 `save snapshot error`（ERROR 级），所以 `/home/ubuntu` 也挂 emptyDir。
- **preStop：** JRE 镜像没有 shell，用 Kubernetes 1.30 起 GA 的原生 `lifecycle.preStop.sleep`。删除 Pod 到进程退出约 21 秒（等待 10 秒 + Spring Boot 优雅停机约 11 秒：Kafka 消费者、Leader 锁、Nacos 注销）。
- **标准输出里的非 JSON 行：** Spring Boot 的日志系统初始化之前，Nacos 客户端用自己的 logback 打几行纯文本，JDK 25 还打印 `sun.misc.Unsafe` 的弃用警告（Nacos 客户端打包的 Guava）。之后全部是 ECS JSON。P9-T07 的 Alloy 要能容忍这些行（按 JSON 解析失败时原样保留）。
- **链路导出：** k3d 的 `common.yaml` 已指向 `otel-collector.ct-obs`，P9-T07 之前它不存在，服务每批 span 记一条 `Failed to export spans` WARN，不影响业务。
- **本地镜像标签：** 同一个 `:dev` 标签重新导入后，已运行的 Pod 不会换镜像。`install-apps.sh` 用镜像层 diff ID 的哈希打 `dev-<哈希>` 标签导入：重新构建且内容变了才滚动，没变就什么都不做（Jib 的 `creationTime` 每次不同，但层相同）。
- **按集群能力输出 CRD 资源：** `ServiceMonitor`、`ScaledObject` 只有在集群有对应 API 时才渲染（`.Capabilities.APIVersions.Has`），所以 Prometheus Operator（P9-T07）、KEDA（P9-T09）装好之前 Chart 也能安装；Argo CD 渲染时传入集群的 API 版本，行为一致。离线校验时用 `helm template --api-versions ...` 打开（`deploy/helm/check-charts.sh`）。
- **kubeconform 0.8.0：** 默认 schema 已有 Kubernetes 1.37.3；datreeio/CRDs-catalog 有 `ServiceMonitor`（monitoring.coreos.com/v1）、`ScaledObject`（keda.sh/v1alpha1）、CNPG `Cluster` 和 Strimzi 1.x 的 `kafka.strimzi.io/v1`。

## P9-T05：Argo CD 3.6.6 与 App of Apps（2026-12-10）

- **资源跟踪：** Argo CD 3.x 默认用注解 `argocd.argoproj.io/tracking-id` 跟踪资源（2.x 默认用标签 `app.kubernetes.io/instance`，会覆盖 Helm 的同名标签）。库 Chart 的 Deployment 选择器含 `app.kubernetes.io/instance: <Release>`，选择器不可变，所以 `deploy/argocd/values.yaml` 显式写明 `application.resourceTrackingMethod: annotation`，子 Application 的 `releaseName` 与 `install-apps.sh` 的 Release 名相同，接管时选择器不变。
- **App of Apps 的 wave：** Argo CD 1.8 起不再评估 `Application` 资源的健康状态，父 Application 的 sync wave 不会等子 Application 健康；按官方文档在 `argocd-cm` 加 `resource.customizations.health.argoproj.io_Application`。
- **`targetRevision` 要加引号：** 提交 SHA 可能全是数字，或形如 `12e45…`（YAML 当成科学计数法），渲染成数字后 Application 无效。kubeconform 用 datreeio 的 `argoproj.io/application_v1alpha1` schema 发现了这个问题。
- **Helm 发布记录：** `install-infra.sh` / `install-apps.sh` 装的是 Helm 发布，Argo CD 只用 `helm template` 渲染、不建发布记录。接管时删除 `owner=helm` 的发布 Secret（资源不动），避免之后有人用 `helm upgrade` 改出第二个来源。
- **Secret 与 Argo CD：** 密钥值的哈希不能写进 Git（公开仓库），所以 Argo CD 渲染时 `secretsChecksum` 为空：接管时 `infra` 的初始化 Job 名、Vault 和应用 Pod 的注解各变一次（Job 重跑一次、Pod 滚动一次，都是幂等的）。之后密钥变化由 `bootstrap-argocd.sh` 按 Secret 上的哈希注解发现，删除 Job（Argo CD 重建）并重启 Pod。
- **OCI Helm Chart 作为来源：** Argo CD 3.1 起可以直接写 `repoURL: oci://quay.io/strimzi-helm/strimzi-kafka-operator`（不用另建启用 OCI 的 Helm 仓库凭据），但必须同时写 `path: .`，否则 Application 报 `InvalidSpecError: spec.source.repoURL and either spec.source.path or spec.source.chart are required`。Argo CD 识别出这是 Helm Chart，照常按 `helm` 段渲染（实测 10 个 CRD、Operator 的 Deployment 和 RBAC）。
- **卡住的同步不会换新提交：** App of Apps 的同步操作在等某个 wave 健康时一直是 `Running`，期间 GitOps 仓库的新提交不会被采用（操作锁定在开始时的 revision）。修正 Strimzi 后要终止这次操作（`argocd app terminate-op root`；没有 CLI 时 `kubectl -n argocd patch application root --type merge -p '{"status":{"operationState":{"phase":"Terminating"}}}'`），下一次自动同步才用新提交。
- **接管时的一次性重启：** 接管让几处同时变化：PostgreSQL 镜像从本地导入的 `crypto-trading/postgres:<VERSION>` 换成 GHCR 的 `<VERSION>-<SHA>`（CloudNativePG 重启 PostgreSQL），Vault Pod 的注解变了（重启，dev 模式数据丢失后由 `init` 容器重新初始化），应用换成 GHCR 镜像。服务启动时连不上数据库或 Vault 就退出（`fail-fast`），各自重启约 5 次后在 3 分钟内全部就绪，之后稳定。`infra` 的 wave 先于应用，但 Argo CD 判断 `infra` 健康时 CloudNativePG 还没开始换镜像，所以 wave 挡不住这一次。日常（只换应用镜像）不会出现。
- **生效时间：** 手动改动（`kubectl scale`）2 秒内被还原（`selfHeal` 由资源变化事件触发）；GitOps 仓库的提交在 `timeout.reconciliation: 60s`（+ 最多 15 秒抖动）内被发现，实测推送后约 26 秒生效。

## P9-T06：Envoy Gateway 1.10.1、cert-manager v1.21.3（2026-12-10）

- **Gateway API CRD 只能有一个来源：** k3s 1.37 自带 Gateway API CRD（HelmChart `gateway-api-crd`，v1.7.0 standard），Envoy Gateway 的 `gateway-helm` 默认还会装它打包的 v1.6.1。两边都装会互相覆盖，所以 `gateway-helm` 设 `crds.enabled: false`，Envoy Gateway 自己的 CRD（`gateway.envoyproxy.io`）用单独的 `gateway-crds-helm`（`crds.gatewayAPI.enabled: false`、`crds.envoyGateway.enabled: true`）。Envoy Gateway 1.10.1 在 v1.7.0 的 CRD 上运行正常（Gateway `Programmed`，路由 `Accepted` / `ResolvedRefs`）。
- **Envoy 去掉 Host 的端口：** 后端看到的是 `Host: localhost`（不是 `localhost:8443`）、`X-Forwarded-Proto: https`。两处受影响：
  - Keycloak 打开 `KC_HOSTNAME_BACKCHANNEL_DYNAMIC` 时，把浏览器请求当成后端请求（主机和端口与 `KC_HOSTNAME` 不同），发现文档里的令牌端点变成 `https://localhost/realms/...`（没有端口和 `/auth`），浏览器换令牌失败。关掉后发现文档总是公开地址；集群内的服务和 Job 都用固定的集群内地址，不读发现文档。
  - gateway（`forward-headers-strategy: none`）把页面自己的来源当成外来来源：WebSocket 握手 403，带 Origin 的 POST 被 CORS 拒绝。k3d 中用环境变量 `SPRING_CLOUD_GATEWAY_SERVER_WEBFLUX_WEBSOCKET_ALLOWEDORIGINS_0` / `GATEWAY_CORS_ALLOWEDORIGINS_0` 设为 `https://localhost:8443`（环境变量的列表整体替换 Nacos 的列表）。
- **Keycloak 在路径下：** `KC_HOSTNAME` 可以带路径（`https://localhost:8443/auth`），Keycloak 自己仍在 `/`（`http-relative-path` 不变），由路由的 `URLRewrite ReplacePrefixMatch: /` 去掉前缀。登录页、发现文档、令牌 `iss` 都用公开路径，集群内照常 `http://keycloak.ct-infra:8180/realms/...`。
- **client `web` 的登出回调是单独的列表：** realm 文件里 `post.logout.redirect.uris` 不是 `+`，而是明确的列表，新地址要同时加到 `redirectUris`、`webOrigins` 和这个属性，否则登出时 `Invalid redirect uri`（事件 `LOGOUT_ERROR`）。
- **Argo CD 在 `/argocd`：** `server.rootpath` 和 `server.basehref` 都设为 `/argocd`；`configs.cm.url` 写完整地址。curl 看到的 `index.html` 仍是 `<base href="/">`，但浏览器里 `document.baseURI` 是 `/argocd/`、资源全部加载成功。改 `argocd-cmd-params-cm` 后要重启 argocd-server（Chart 不会自动滚动）。
- **一次重启全部服务会互相拖垮：** 手动给 8 个服务同时加环境变量时，节点 CPU 一度到 3.4 核（Docker 6 核），连没改动的 alpaca-mock 也因为存活探针超时被重启，各服务重启 1–4 次后恢复。Argo CD 同步新提交时所有服务同时换镜像，也会这样（P9-T05 接管时的重启可能也有这个原因）。P9-T09（零停机）时再看存活探针的超时和同步的节奏。
- **E2E 审计场景的等待：** `admin.spec.ts` 在审计页重复点"搜索"等记录出现，但条件不变时再点搜索不会重新请求（TanStack Query 用缓存），只有第一次搜索时记录已经到了才能通过。k3d 中 audit-service 刚重启、消费稍慢时第一次失败，重跑通过。
- **GitOps 的顺序判断与改写历史（P9-T05 的脚本）：** `update-revision.sh` 原来只在"当前 revision 是新提交的祖先"时更新。用户 amend 并强制推送了已部署的提交后，旧 revision 不在历史里，脚本误以为它更新而跳过，CI 显示 "Nothing to update"。改为只在"新提交是当前 revision 的祖先"（即新提交更旧）时保留，其余情况都更新；乱序完成的旧 CI 仍然不会覆盖新提交。
- **整体换镜像时的容量：** 接入入口后节点内存 requests 合计约 10.1 GiB（99%）。Argo CD 同步新提交时 10 个应用同时滚动（`maxSurge: 1`、`maxUnavailable: 0`），新 Pod 要等旧 Pod 释放 requests 才能调度（一度 Pending）；同时 Java 服务启动让 6 核 CPU 打满，存活探针超时，旧 Pod、CloudNativePG Operator（webhook 无端点时 `infra` 显示 `Unknown`）、Envoy Gateway 控制器都重启了几次，Gateway 一度没有地址。约 15 分钟后全部恢复，没有人工干预。P9-T07 加入可观测性前要先腾出 requests（如服务的 requests 从 384 MiB 降到实测工作集附近），P9-T09 处理同步节奏和探针。

## P9-T07：k3d 可观测性（2026-12-11）

版本（`helm search repo`，2026-12-11 最新）：kube-prometheus-stack 96.2.0、Loki 22.0.1、Tempo 3.2.2（这两个和 Grafana 的 Chart 已从 `grafana.github.io/helm-charts` 迁到 `grafana-community.github.io/helm-charts`，旧仓库停在 Loki 7.7.0 / Tempo 1.24.4）、Alloy 1.16.1、opentelemetry-collector 0.184.3、prometheus-postgres-exporter 8.4.0、prometheus-redis-exporter 6.39.0、prometheus-kafka-exporter 4.2.0。镜像固定为 Compose 的版本（Prometheus v3.16.0、Grafana 13.3.1、Loki 3.7.11、Tempo 3.1.1、Alloy v1.22.0、Collector contrib 0.166.0、三个 exporter 同 Compose），全部有 arm64。

- **Argo CD repo-server OOMKilled：** 新的 7 个 Application 同时渲染（kube-prometheus-stack 的 Chart 很大）时 repo-server 超过 512 Mi 被杀，所有 Application 一度 `ComparisonError ... connection refused`。改为 `reposerver.parallelism.limit: 2`、上限 1 Gi（空闲约 40–60 MiB）。
- **服务端 diff 超时：** API Server 忙的时候，Argo CD 对 kube-prometheus-stack 的大 CRD 做服务端 dry-run diff 超时（`serverSideDiff error ... Timeout`），Application 停在 `Unknown`、新值没有下发。负载下来后 `argocd.argoproj.io/refresh=hard` 注解触发重算即可。
- **Grafana 子路径：** `serve_from_sub_path` 后 `/metrics` 也在 `/grafana/metrics` 下，ServiceMonitor 抓 `/metrics` 会被重定向到 `root_url`（`https://localhost:8443/...`，Pod 里连不上），要设 `grafana.serviceMonitor.path`。
- **Grafana 内存：** 实测 anon 约 300 MiB，SQLite 数据库和大盘文件还占页缓存；512 Mi 上限下打开大盘一度超过 Envoy 的 15 秒超时（500 / `upstream request timeout`，日志里有 `database is locked`），上限改为 768 Mi 后每个大盘 1–4 秒。
- **Collector 的已有 ConfigMap：** Chart 自己就有 `checksum/config` 注解（`configMap.existingName` 时也加），再加同名注解会让 Deployment 的 YAML 键重复（kubeconform 报错）；本项目的校验和用 `checksum/relay`。Tempo 关闭时导出器换成 contrib 的 `nop`，服务照常导出、Collector 丢弃。
- **Nacos 客户端把访问令牌写进日志：** Nacos 不可用时（例如重启），`com.alibaba.nacos.common.remote.client` 的 ERROR 日志打印整个请求，里面有 `accessToken=<JWT>`（`svc-dev` 的 Nacos 令牌）。Compose 的日志文件里一样会有，只是之前没遇到；k3d 采集标准输出后它进了 Loki（`scripts/check-log-secrets.sh` 扫描导出的 Loki 日志时发现）。两份 Alloy 配置都在送进 Loki 之前用 `stage.replace` 把值换成 `***`（实测一条同样格式的测试日志进 Loki 后是 `accessToken=***`），`LogSecretPatternsTest` 检查两份配置的表达式。修改之前已进 Loki 的几行（13:11 Nacos 重启时）随 48 小时保留期删除，令牌本身 5 小时过期。
- **Vault 不采集：** Alloy 只保留 `ct-app` 的 Pod 和 `ct-infra` 的 Keycloak，Loki 中 `ct-infra` 只有 `service_name="keycloak"`。导出 Loki 中 2 小时内全部日志（12 个服务、约 1.4 万行）用 `check-log-secrets.sh` 扫描，除上面的 Nacos 令牌外没有发现。
- **Redis AOF 尾部损坏：** 节点非正常重启后 Redis 起不来（`Bad file format reading the append only file ... at offset 34984028`，尾部 3,396 字节是写了一半的命令），market-data、risk 因此不就绪。先把 `appendonlydir` 备份到同一个卷的 `aof-backup-p9t07/`，再用一个临时 Pod 执行 `redis-check-aof --fix`（截掉不完整的尾部）后恢复。
- **过载后 Envoy 不就绪：** 节点 CPU 打满约 10 分钟后，Envoy 代理连上控制器却一直不就绪（Gateway `Programmed=False AddressNotAssigned`，入口 TLS 握手失败），删除代理 Pod 后几秒恢复。P9-T06 中的同一现象是自行恢复的。
- **Pod 内诊断：** 见 `docs/operations/diagnostics.md` 2.2 / 3.4。要点：临时容器的内存算在 Pod 的限制里（实测 order 被 OOMKilled）；`kubectl patch pod --subresource resize` 原地改限制不重启（k3s 1.37）；Arthas 的 JVM 把 `/proc/1/root/tmp/...` 解析成 `/tmp/...`，所以 Arthas 要放在两个容器的同一路径。

## P9-T08：Spring Cloud Kubernetes 5.0.5（2026-12-12）

版本：Spring Cloud 2025.1.5 BOM 中的 Spring Cloud Kubernetes 5.0.5（fabric8 客户端 7.4.1，HTTP 客户端 Vert.x），不单独写版本。用到的模块：`spring-cloud-starter-kubernetes-fabric8-config`（`libs/common-k8s-native`）、`-fabric8-loadbalancer`（调用方）、`-fabric8-leader`（market-data）；common-leader 只 `compileOnly` `spring-cloud-kubernetes-commons`（`StartLeadingEvent` / `StopLeadingEvent`）。对比结果见 `docs/experiments/k8s-native.md`。

- **只在 profile 下生效：** 所有自动配置都带 `@ConditionalOnCloudPlatform(KUBERNETES)`，Pod 里默认就满足（`KUBERNETES_SERVICE_HOST`）。`K8sNativeDefaults` 在没有 profile 时设 `spring.main.cloud-platform=none`；这也会关掉 Spring Boot 在 Kubernetes 上自动打开的探针和 `X-Forwarded-*`，它们分别由 common-observability、common-web 显式打开，所以默认部署不受影响。
- **Nacos 导入放进 profile 文档：** Spring Cloud Alibaba 的 `NacosConfigDataMissingEnvironmentPostProcessor` 在 Nacos 配置打开却没有 `nacos:` 导入时让启动失败，所以 Nacos 的导入写在 `on-profile: "!k8s-native"` 的文档里，`K8sNativeDefaults`（顺序 = 配置导入 + 1，早于它）在 profile 下关闭 Nacos 配置。
- **ConfigMap 的格式：** 只有一个 `*.yaml` 键的 ConfigMap 不论键名都按 YAML 展开，所以直接用 Nacos 的 Data ID 作键名、文件原样放入。
- **配置导入的客户端过早关闭：** `kubernetes:` 导入创建的客户端注册为单例 `configKubernetesClient`，在 `ContextClosedEvent` 时关闭，早于 bean 销毁；Leader 选举在 `@PreDestroy` 中释放 Lease 失败（没有日志），计划内切换要等 Lease 过期。`K8sNativeClientAutoConfiguration` 另建 `@Primary` 客户端解决。
- **fail-fast 与重载：** `fail-fast: true` 且有 spring-retry 时，ConfigMap 定位器被包装成 `ConfigDataRetryableConfigMapPropertySourceLocator`，Watch 的 bean（`@ConditionalOnBean(Fabric8ConfigMapPropertySourceLocator.class)`）不创建，改 ConfigMap 不生效。服务的 k8s-native 文档设 `retry.enabled: false`。这类属性要写在 `application.yml`：配置导入的解析器在 `K8sNativeDefaults` 之前读取它们。
- **刷新方式：** `reload.strategy: refresh` 直接调 `ContextRefresher.refresh()`，不发 `RefreshEvent`（没有 `Refresh keys changed` 日志），但照样发 `EnvironmentChangeEvent`。
- **Lease 的权限：** fabric8 续约用 PATCH，Role 要有 Lease 的 `get`、`create`、`update`、`patch`；少了 `patch` 时每次续约 403，Leader 每个租期失去一次。选举等 Pod 就绪（`waitForPodReady`）后才开始；`releaseOnCancel` 是打开的。
- **LoadBalancer `SERVICE` 模式：** 按名称读同命名空间的 Service，端口取名为 `http` 的那个（库 Chart 的第一个端口就叫 `http`），地址是 Service 的 DNS 名，所以只需要 Service 的 `get` / `list`，不用读 EndpointSlice。
- **Envoy Gateway 的 CRD Chart 不能用 `helm install`：** 没有 Argo CD 时手动装入口，`gateway-crds-helm` 1.10.1 的 Release Secret 超过 1 MiB（`Too long: may not be more than 1048576 bytes`），改为 `helm template ... | kubectl apply --server-side`（Argo CD 本来就是服务端应用）。
- **切回默认时 Pod 建不出来：** 关掉实验后 Helm 删除了 ServiceAccount，但新的 ReplicaSet 仍引用它（`ReplicaFailure FailedCreate`，旧 Pod 继续运行，`rollout status` 超时）：应用删除 `serviceAccountName` 时，API Server 会从已废弃的 `serviceAccount` 字段把它补回来。库 Chart 在默认模式下显式写 `serviceAccountName: default`。
- **本地前端镜像：** 对着 k3d 跑 E2E 时 web 镜像要 `--build-arg VITE_MODE=k8s`，默认构建的镜像指向 Compose 的地址，登录跳转不到 Keycloak。

## P9-T09：KEDA 2.21.1、Gatling 3.16.1（2026-12-12）

版本：KEDA 2.21.1（官方 Chart `kedacore/keda`，GitOps 仓库 `apps/values.yaml` 的 `operators`，wave -1）；Gatling 3.16.1（Gradle 插件 `io.gatling.gradle` 3.16.1，在 `gradle/libs.versions.toml`，由 build-logic 的约定插件 `crypto-trading.gatling` 应用）。metrics-server 用 k3s 自带的（`v1beta1.metrics.k8s.io` 可用）。压测记录见 `docs/verification/perf/README.md`。

- **KEDA 的同步顺序：** Argo CD 的 App of Apps 按 wave 等子 Application 健康；KEDA 的 ServiceMonitor 要等 kube-prometheus-stack 的 CRD（wave -1 的 observability），放在 wave -2 会在新集群上卡死。KEDA 放 wave -1，Application 加 `SkipDryRunOnMissingResource=true`（`skipDryRunOnMissingResource`）。
- **KEDA 触发器：** prometheus 触发器的 `metricName` 已废弃，名称写在触发器的 `name`；kafka 触发器 `allowIdleConsumers: "false"` 时副本数不超过分区数。cpu 触发器的 `Utilization` 是相对 requests 的百分比：requests 100m 时阈值 70% 就是 70m，空闲的 market-data 就有 114m，永远缩不到 1；改为 `AverageValue: 700m`（用户决定）。
- **JVM 内存：** `MaxRAMPercentage=75` 时堆上限是限额的 75%，Spring 服务堆外实测 160–241 MiB（Metaspace、代码缓存），640 MiB 限额下堆一涨满容器就被 OOMKilled（压测时 market-data）。改为 50% + 768 MiB（用户决定）；gateway（所有请求和 WebSocket 都经过它，Netty 直接内存在堆外）单独 1 GiB，第 6 轮前再调到 1280 MiB，market-data（WebSocket 推送）1 GiB。
- **本地镜像没有换：** `install-apps.sh` 的本地标签 `dev-<哈希>` 原来只按镜像层（`.RootFS.Layers`）计算；Jib 的 `jvmFlags` 写在镜像配置（Entrypoint）里，只改它时层不变、标签不变，Helm 认为没有变化，节点上一直是旧镜像（压测前 5 轮都是 75%）。改为按镜像层 + `{{json .Config}}` 计算。
- **PostgreSQL 连接：** Hikari 默认 `minimumIdle = maximumPoolSize`，每个副本空闲也占 10 个连接，扩容到 3 副本时连接到 171 个，PostgreSQL 在 512 MiB 限额下 OOMKilled（4 次）。k3d 里由库 Chart 的 `database` 平台组设 `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=5`、`MINIMUM_IDLE=1`，PostgreSQL 限额 1 GiB（用户决定）。崩溃期间订单、账本仍一致（见压测记录）。
- **缩容时请求打到已停止的副本：** Spring Cloud Alibaba 的 `NacosGracefulShutdownDelegate`（默认打开）在 `ContextClosedEvent` 时注销实例、再等 `graceful-shutdown-wait-time`（10 秒）才让 Tomcat 停止接收；而 Spring Cloud LoadBalancer 默认缓存实例列表 35 秒，gateway 和内部调用方在副本停止后还会连它 20 多秒（`Connection refused`、Envoy 504）。Nacos `common.yaml` 设 `spring.cloud.loadbalancer.cache.ttl: 5s`（Nacos 客户端自己有推送更新的本地列表，不会每次请求都查 Nacos）；之后一次 3→1 的缩容中 gateway 没有一条 `Connection refused`。
- **Envoy 的熔断默认值：** Envoy 对每个后端默认最多 1024 个连接、1024 个并行请求；每个浏览器 WebSocket 一直占着一个，约 1000 个页面在线时其余 API 请求排队到 15 秒超时（`upstream_cx_overflow` 2 万多次），流量停了 5 分钟，gateway 因此被缩容，又断开了它上面的 WebSocket。入口 Chart 加 `BackendTrafficPolicy` `app`（Envoy Gateway CRD），`maxConnections` / `maxParallelRequests` 16384。
- **Gateway 监听器不写 hostname：** 写了 Envoy 就要求 SNI 等于它；netty 和 JDK 对不含点的主机名（`localhost`）不发 SNI，Gatling 的 TLS 握手被直接断开（`openssl s_client -noservername` 可复现）。路由仍按 HTTPRoute 的 `hostnames` 匹配。
- **压测的令牌：** Keycloak 内置 client `admin-cli` 的密码模式签发的是管理 API 令牌（`aud` 为 admin、没有 `sub` 和 realm 角色），所有接口 403；压测改为用 client `web` 的授权码 + PKCE（脚本提交登录表单），之后用刷新令牌续期，realm 不用改。
- **Gatling：** 没有 logback 配置时以 DEBUG 输出每个请求（含 Bearer 令牌），`perf/src/gatling/resources/logback-test.xml` 设为 WARN。插件把 Gatling 放在自己的配置里；约定插件不套用 `platform`（Spring 的 BOM 会改掉 Gatling 的 Netty / Jackson 版本）。
- **alpaca-mock：** `GET /v2/orders` 最多返回 500 条、不能翻页；对账检查时按 `client_order_id` 逐个查询。

## P9-T10：Argo Rollouts 1.11.0（2026-12-12）

版本：Argo Rollouts 1.11.0（官方 Chart `argo/argo-rollouts` 2.44.0，2026-12-12 最新；命名空间 `argocd`，GitOps 仓库 `apps/values.yaml` 的 `operators`，wave -2）。控制器 1 个副本（Chart 默认 2 个，做 Leader 选举的高可用），不装 dashboard。本机 k3d 手动安装：`helm upgrade --install argo-rollouts argo-rollouts --repo https://argoproj.github.io/argo-helm --version 2.44.0 -n argocd`，值同 GitOps 那一节。

- **只能按副本数分流：** order 的调用方（gateway、account、strategy）经 Nacos（或 k8s-native 的 Service）在实例间负载均衡，请求不经过 Envoy，Argo Rollouts 的流量路由（Gateway API 插件等）用不上；`setWeight: 50` 就是一半副本跑新版本。本地 1 个副本时是 1 个金丝雀 + 1 个旧版（`maxSurge: 1`）。实测金丝雀分到约一半请求（4 分钟内 1,478 对 1,568）。
- **KEDA 与 Rollout：** ScaledObject 的 `scaleTargetRef` 写 `apiVersion: argoproj.io/v1alpha1`、`kind: Rollout`（Rollout 有 scale 子资源），HPA 显示 `Rollout/order`；金丝雀期间扩缩容照常，比例按副本数换算。
- **从 Deployment 换成 Rollout：** Helm 升级时新建 Rollout、删除 Deployment，旧 Pod 在 Rollout 的 Pod 就绪前就开始终止，order 有约 20 秒没有就绪实例（只在第一次切换时发生；要零中断可以先用 Rollout 的 `workloadRef` 接管 Deployment，这里没有做）。第一次创建 Rollout 没有稳定版本，不走金丝雀步骤。
- **分析查询：** `{{args.canary-hash}}` 由 `podTemplateHashValue: Latest` 传入，按 Pod 名 `order-<hash>-.*` 匹配新版本（ServiceMonitor 不带 `rollouts-pod-template-hash` 标签）。没有请求时 `rate` 为空或 0/0，查询写成 `(5xx 或 0) / (总数 > 0 或 1)`；排除 `/actuator` 的探针请求。Helm 模板（含 `define` 里的注释）里不能出现 `{{args...}}`，查询只放在 values 里。
- **第一次测量没有数据：** 分析在 `setWeight` 完成后立即测第一次，新 Pod 的 `rate[1m]` 还不到一个抓取间隔，得 0；异常版本在第二次测量（1 分钟后）才失败。因此异常版本最多会让约一半请求失败 1–2 分钟（实测 13:11–13:13，1,300 个请求中 360 个 500），这是金丝雀本身的代价。
- **回滚后：** Rollout 停在 `Degraded`（`RolloutAborted`），旧版本恢复全部副本，金丝雀副本集缩到 0；Pod 先跑 `preStop` 10 秒、Nacos 注销后等待，所以中止后约 1 分钟内仍有少量 500。之后发布新版本即可从 `Degraded` 继续。
- **`install-apps.sh` 的等待：** 原来只等 `deployment/<应用>`；改为发现 Rollout 时轮询 `status.phase`：`Healthy` 成功，`Degraded` 立即失败并输出原因。刚执行 `helm upgrade` 时 phase 还是上一个版本的，要等 `status.observedGeneration` 等于 `metadata.generation` 再看。

## P9-T11：NetworkPolicy（k3s 内置）与 cert-manager + Spring Boot SSL Bundles mTLS（2026-12-13）

- **k3s 的 NetworkPolicy：** k3s 内置的控制器（kube-router）直接生效，不用另装 CNI 插件；默认拒绝后 kubelet 的探针仍能到达 Pod（来自本节点），不用为探针加规则。连接被拒时客户端看到的是连接失败（curl 7），不是超时。
- **Secret 卷的权限：** Pod 以 uid / gid 1000 运行，cert-manager 的 Secret 用 `defaultMode: 0440` 挂载时文件属 root，Spring Boot 报 `Error reading certificate or key from file`；Pod 加 `fsGroup: 1000` 后文件属组 1000 可读。不要用 subPath（subPath 挂载的文件不会随 Secret 更新）。
- **证书格式：** cert-manager 默认按 PKCS#1 / SEC1 写私钥，`privateKey.encoding: PKCS8` 统一成 Spring Boot 一定能读的 PKCS#8。`ca.crt` 由 CA Issuer 写进每个服务的 Secret，信任库直接用它。
- **热重载：** `spring.ssl.bundle.pem.<名>.reload-on-update=true` 在 Kubernetes Secret 卷上有效（kubelet 用 `..data` 符号链接原子替换，Spring Boot 的文件监视能看到）；从 Secret 更新到 Pod 中文件更新约 50 秒（kubelet 同步周期），之后 Tomcat 重新配置连接器，`SslBundles.addBundleUpdateHandler` 收到新证书包。
- **Tomcat 的 `client-auth: want`：** 启动和重载时 Tomcat 警告 "The JSSE TLS 1.3 implementation does not support post handshake authentication (PHA) and is therefore incompatible with optional certificate authentication"。它指的是握手之后再要证书（重新协商）；`want` 在第一次握手就请求客户端证书，实测带证书时请求属性 `jakarta.servlet.request.X509Certificate` 有值、不带时为空，别的 CA 签发的证书握手失败。可以忽略。
- **不校验主机名：** JDK 的主机名校验在 `X509ExtendedTrustManager` 带 `Socket` / `SSLEngine` 参数的方法里（`SSLParameters.endpointIdentificationAlgorithm=HTTPS`）；自己的 trust manager 在这两个重载里转调两参数版本，JDK HttpClient、Reactor Netty（gateway）、grpc-netty 都不再比较主机名，仍校验证书链。必须是 `X509ExtendedTrustManager`，否则 JDK 会把它包一层并照样校验主机名。gateway、order、risk 的 classpath 上没有 netty-tcnative，Netty 用 JDK 的 SSLEngine。
- **gateway 的证书包：** Spring Cloud Gateway 5.0.5 的 `spring.cloud.gateway.server.webflux.httpclient.ssl.ssl-bundle` 用证书包的 `KeyManagerFactory` / `TrustManagerFactory` 建 Netty 的 `SslContext`，只建一次；证书包里放能自动换证书的 manager，续期后不用重建客户端。
- **Spring Boot 4.1 gRPC：** 服务端 `spring.grpc.server.ssl.{enabled,bundle,client-auth}`（`client-auth` 取 `io.grpc.TlsServerCredentials.ClientAuth`：`none` / `optional` / `require`），客户端 `spring.grpc.client.channel.<名>.ssl.{enabled,bundle}`；`static://risk:9095` 的 authority 是 `risk`，在证书的 DNS 名里，即使校验主机名也能通过。
- **Nacos 与 https：** `spring.cloud.nacos.discovery.secure=true` 在注册的元数据里写 `secure=true`，`NacosServiceInstance.isSecure()` 据此返回 true；Spring Cloud LoadBalancer 把 `http://<服务>` 换成 `https://<Pod IP>:<端口>`，gateway 的 `lb://` 换成 https（WebSocket 是 wss）。
- **ServiceMonitor：** `scheme: https` + `tlsConfig.ca.secret`（同命名空间的 `<服务>-tls` 的 `ca.crt`）+ `serverName: <服务>`，Prometheus 按内部 CA 校验、不带客户端证书。

## P9-T12：Chaos Mesh 2.8.9 on k3s（2026-12-13）

版本：Chaos Mesh 2.8.9（官方 Chart `chaos-mesh/chaos-mesh` 2.8.9，https://charts.chaos-mesh.org，2026-12-13 最新；镜像含 arm64）。命名空间 `chaos-mesh`，不装 dashboard 和 DNS 服务；由 `deploy/k3d/install-chaos.sh` 按需安装，不在 GitOps 中。主机是 Linux aarch64、内核 7.0.0-1021-aws 上的 k3d（k3s 1.37）。

- **容器运行时：** k3s 自带 containerd，`chaosDaemon.runtime: containerd`、`socketPath: /run/k3s/containerd/containerd.sock`。
- **iptables 后端：** chaos-daemon 镜像（Debian bookworm，iptables 1.8.9）的 `iptables` 经 alternatives 指向 legacy；内核没有 `ip_tables` 模块（只有 nf_tables）时，每个 NetworkChaos 都失败（`can't initialize iptables table 'filter'`），恢复同样失败，finalizer `chaos-mesh/records` 让实验删不掉（PodChaos 不受影响）。Chart 没有这个设置：`install-chaos.sh` 给 DaemonSet 加 `postStart`（`update-alternatives --set iptables /usr/sbin/iptables-nft`，ip6tables 同样），之后 Helm 升级这个 Release 时保留（Chart 不写这个字段）。Docker Desktop（Mac）的内核有 legacy 模块，切换后同样可用。卡住的实验在换成 nft 后由控制器重试恢复，finalizer 自动去掉（约 2 分钟）。
- **NetworkChaos 与 Service：** `target` 选择器按目标 Pod 的 IP 过滤，而经 Service 访问时，源 Pod 网络命名空间里的目的地址是 ClusterIP（kube-proxy 在节点上做 DNAT），延迟"注入成功"但不生效；对经 Service 访问的目标用 `externalTargets: [<ClusterIP>]`。`tc` 的 `sch_netem` 由内核按需加载，不用事先 `modprobe`。
- **pod-kill 与 Leader：** `gracePeriod: 0` 的 pod-kill 是 SIGKILL，JDBC 锁不释放，另一个副本在锁过期（10 秒）后当选：market-data、order 实测 13 秒。被杀实例来不及从 Nacos 注销，网关在 Nacos 判定它失联前仍会发少量请求给它（实测 1 分钟内 21 个 500）；正常停机（滚动升级）没有这个问题。
- **pod-failure 与 Strimzi：** pod-failure 把容器镜像换成 pause 镜像，到期后换回；Strimzi 不会把这当作需要处理的故障，Pod 名字和 PVC 不变，broker 到期后约 20 秒就绪。

