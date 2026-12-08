# CLAUDE.md

学习用的加密货币交易微服务项目（Spring Boot / Spring Cloud + Vue），接入 Alpaca **加密货币现货模拟盘**。

## 文档

- `docs/design.md`：设计的唯一依据。
- `docs/plan.md`：实施总览，含执行规则、端口表（§4）、关键场景对应表（§7）、进度。
- `docs/plans/P<n>-*.md`：各阶段任务，每个任务都有 checklist、验证步骤和停止条件。
- `docs/setup/`：本机环境准备；`docs/verification/`：验证记录（兼容性、内存实测、Alpaca 模拟盘实测）。
- `docs/alpaca-mock/`：alpaca-mock 接口与故障注入、回放格式、alpaca-probe 用法。
- `deploy/keycloak/README.md`：realm、开发账号、服务 client。

## 工作规则

- **以 design.md 为准**。计划和设计冲突时，停下来向用户报告。
- **不猜测**。会影响功能或结构、但文档里没有规定的问题，先问用户。纯实现细节（命名、私有方法拆分）可以自己定。
- 碰到任务的**停止条件**必须停下，整理现象、可选方案和推荐方案，交给用户决定。
- **一次只做一个任务**，按编号顺序做，做完整个 checklist 再开始下一个。
- 每个任务结束时：
  - `./gradlew build` 通过（含单元测试、ArchUnit、Spotless；ArchUnit 在 P0-T05 接入，Spotless 在 P0-T08 接入）；改到前端时还要通过 `pnpm -C web build` 和 `pnpm -C web test`；
  - 任务"验证"一节的命令全部执行过，结果写进回复或提交说明；
  - 在回复中给出建议的提交信息（Conventional Commits，例如 `feat(order): place order saga (P5-T03)`），每个任务对应一个提交。
- **所有 git 提交操作都由用户手动完成**。绝对不要执行 `git add`、`git commit`、`git push`，也不要执行其他会改动暂存区或提交历史的命令。
- **不提交密钥**。密钥只放在 `.env.local`（已加入 gitignore）或 Vault。新增密钥时在 `.env.example` 里加一个空值的键，`scripts/dev.sh up` 会为缺少的键生成随机值。
- 测试和 CI 一律连 **alpaca-mock**。只有任务里明确写了"连真实模拟盘"才连 Alpaca，同一时间只能有一个环境连着真实 Alpaca。系统禁止连接 live 环境。
- P6 之前遇到重要数据修改，用 `// AUDIT: <动作编码>` 注释标出，P6-T04 时统一换成 `@Audited`（common-audit 已在 P6-T02 完成）。

## 环境限制

- 本机是 Apple 芯片 Mac，16GB 内存。只启动当前任务需要的 Compose profile，所有镜像都要支持 `linux/arm64`。
- 内存实测记在 `docs/verification/memory.md`，以 cgroup `memory.stat` 的 `anon` 为准（`docker stats` 含页缓存，偏高），两种读数都记录；Java 服务在宿主机运行时看 RSS。和 design.md 10.1 对比。
- JDK 25（Temurin，由 Gradle Toolchain 管理；Gradle Daemon 也固定为 Temurin 25，见 `gradle/gradle-daemon-jvm.properties`）；Gradle 9.x，Groovy DSL；Node LTS + pnpm。
- 版本只在 `gradle/libs.versions.toml` 里定义，每个版本都要注明来源；子项目依赖不写版本，统一由 `platform` 管理。模块通过 `build-logic` 的约定插件构建：服务用 `crypto-trading.spring-service`，库用 `crypto-trading.java-conventions`（需要测试时再加 `crypto-trading.test-conventions`），gRPC 契约库用 `crypto-trading.grpc-proto`（`.proto` 放 `src/main/proto`，Java 包 `com.cryptotrading.api.<服务>`），要出镜像的再加 `crypto-trading.container-image`（Jib，`jibDockerBuild` → `crypto-trading/<模块>:dev`），有契约测试的再加 `crypto-trading.contract-test`（见下文"契约测试"）。第三方 Gradle 插件加到 build-logic 的依赖里、由约定插件应用，不要在模块里用版本目录 alias 单独加载（会和 Spotless 的类加载器冲突）。

## 常用命令

| 用途 | 命令 |
| --- | --- |
| 启动 / 停止中间件 | `scripts/dev.sh up core [mq] [obs] [mock]` / `scripts/dev.sh down`（`scripts/dev.sh reset` 删除全部数据卷，会先确认） |
| 查看容器状态 / 内存 | `scripts/dev.sh ps` / `scripts/dev.sh stats` |
| 环境自检 | `scripts/doctor.sh` |
| 初始化 Vault | `scripts/vault-init.sh`（`up core` 会自动执行） |
| 创建 / 检查 Kafka Topic | `scripts/kafka-topics.sh [--check]`（需要 `up core mq`，可重复执行） |
| 注册 / 检查 Avro Schema | `scripts/schema-register.sh [--dry-run]`（需要 `up core mq`，可重复执行；服务不自动注册） |
| 构建与全部检查 | `./gradlew build` |
| 自动格式化 | `./gradlew spotlessApply` |
| 覆盖率报告 | `./gradlew test integrationTest jacocoTestReport`（`build/reports/jacoco/`） |
| 集成测试 | `./gradlew integrationTest` |
| 启动服务 | `./gradlew :services:<name>:bootRun`（连 Alpaca 的 market-data、order、ledger 默认连 alpaca-mock，`ALPACA_TARGET=paper` 才连模拟盘；各服务需要的 profile 写在 `.run/<服务>.run.xml` 的注释里） |
| 前端开发 | `pnpm -C web dev` |
| 生成前端 API 类型 | `pnpm -C web gen:api`（需要 gateway 和服务在运行） |
| Alpaca 命令行（P2-T08） | `scripts/alpaca-probe.sh [--target=mock\|paper] [命令]`（不带命令进入交互模式，需要终端；见 `docs/alpaca-mock/alpaca-probe.md`） |
| 归档过期审计分区 | `scripts/audit-archive.sh [--dry-run]`（手动，需要 `core`，输入 `archive` 确认；见下文 audit-service） |
| E2E 冒烟测试 | `pnpm -C web e2e`（需要 `core mq mock` 与 account、ledger、gateway、market-data、order、risk 在运行；失败时截图、录像在 `web/test-results/`） |

新增服务时，在 `deploy/compose/prometheus/targets/*.json` 里加一条抓取目标（`host.docker.internal:<端口>`），并依赖 `libs:common-observability`（Actuator、Prometheus 指标、公共标签、ECS JSON 日志，零配置）。Grafana 大盘只改 `deploy/grafana/dashboards/*.json`，标题和面板名用英文。

- `bootRun` 会把根目录 `.env.local` 读成环境变量（`crypto-trading.spring-service` 插件），服务配置里用 `${KEY}` 引用密钥；IntelliJ 运行配置（`.run/*.run.xml`）用 Gradle 类型执行 `bootRun`。
- Nacos 初始配置放在 `deploy/nacos/<命名空间>/<Data ID>`（分组 `DEFAULT_GROUP`），`scripts/dev.sh up core` 只发布 Nacos 中还不存在的配置，不覆盖已有修改。服务用 `spring.config.import: nacos:<服务名>.yaml`（命名空间 `dev`）。
- Vault（`core`，dev 模式，http://localhost:8200，重启丢数据）：`scripts/vault-init.sh` 幂等地写入平台 Alpaca Key（`secret/crypto-trading/alpaca`，字段 `key-id` / `secret-key`，来自 `.env.local` 的 `ALPACA_KEY_ID` / `ALPACA_SECRET_KEY`，这两个键由用户填写，`dev.sh` 不生成）、服务 client 密钥（`secret/crypto-trading/keycloak/<client>`，见下文"内部接口"）、只读策略，以及 AppRole `order` / `market-data` / `ledger` / `account` / `probe`（alpaca-probe）；gateway、risk 不连 Vault。AppRole 的 role-id / secret-id 固定取自 `.env.local`（`VAULT_ROLE_ID_<SVC>` / `VAULT_SECRET_ID_<SVC>`，后缀同 `DB_PASSWORD_*`），重启后凭据不变；新服务要用 Vault 时在脚本的 `APPROLES` 和 `.env.example` 里各加一项。本机没有 `vault` CLI，用 `docker exec -e VAULT_TOKEN=... crypto-trading-vault-1 vault ...` 或 HTTP API。
- Alpaca：只通过 `libs/alpaca-spring-boot-starter` 访问（`alpaca.*`，默认地址都是模拟盘 / 行情域名）。live 保护（`AlpacaLiveGuard`）在启动时拒绝非模拟盘地址；`alpaca.markets` 以外的主机只能是 `alpaca.mock-hosts` 中的 mock。需要 Key 的服务导入 `vault://secret/crypto-trading/alpaca`（**不要**加 `?prefix=`，5.0.4 有问题），用 AppRole 登录，写法见 `docs/verification/compatibility.md` P2-T02。依赖 starter 后不连 Vault 的测试要设 `spring.cloud.vault.enabled=false`，直接设 `alpaca.key-id` / `alpaca.secret-key`。交易对用 `Symbol`（`BTC/USD` ↔ 路径 `BTC-USD` ↔ `BTC%2FUSD`）。REST 调用只用 starter 提供的 `AlpacaTradingApi` / `AlpacaMarketDataApi` bean；失败统一抛 `AlpacaException` 的子类：`AlpacaRejectedException`（4xx，其中 404 是 `AlpacaNotFoundException`）、`AlpacaRateLimitedException`（429）、`AlpacaUnavailableException`（5xx、超时，此时写操作结果未知，要按 `client_order_id` 查询）。加密货币手续费的活动类型是 `CFEE`。模拟盘实测（`docs/verification/alpaca-findings.md`）：买单成本低于 10 USD 被拒；手续费在成交时从收到的资产里扣（吃单 0.25%），记账以 `position_qty` / 实际到账为准；成交回报先 `pending_new` 再 `new`；限价单与本账户反向挂单价格交叉会被 Alpaca 当作自成交拒绝（403 `potential wash trade detected`，平台用户共用一个账户，由风控 R08 预先拦截）；最小下单量随价格变化，要按 `assets` 查询，不能写死。调用 Alpaca REST 前先向 `AlpacaRateLimiter` 申请令牌：用户订单用 `tryAcquireUserOrder(sub)`，其他调用用 `tryAcquire(ORDER / SYSTEM_QUERY / BACKGROUND)`；被拒时什么都没有扣，按 `retryAfter` 延后重试，不要丢弃。429 由客户端自动上报（清空全局桶并冻结 10 秒）。客户端自带 Resilience4j：查询和撤单会自动重试；**下单只在 429 时重试**，5xx 或超时直接抛 `AlpacaUnavailableException`，调用方要置为 UNKNOWN，按 `client_order_id` 查询（design.md 5.3.4），不要自己再发一次。熔断打开时抛 `AlpacaCircuitOpenException`。WebSocket 用 starter 的 `MarketDataStream` / `TradeUpdatesStream` bean：创建后不启动，只有 Leader 调用 `start()` / `stop()`（同一 Key 只能有一条连接）；监听器在流的线程上运行，要尽快返回；`MarketDataListener.onConnected()` 表示重连成功，订单簿要按下一条 `reset` 消息重建。录制格式见 `docs/alpaca-mock/replay-format.md`。starter 的测试用 WireMock，样例在 `src/test/resources/alpaca-samples/`（来源见那里的 README）。
- Kafka / Apicurio（`mq`，必须和 `core` 一起启动：`scripts/dev.sh up core mq`）：Kafka 宿主机地址 `localhost:9092`，容器内 `kafka:19092`；Apicurio 控制台和 API 都在 http://localhost:8088（API `/apis/registry/v3`，Confluent 兼容接口 `/apis/ccompat/v7`，容器内 `http://apicurio:8080`）；Kafka UI http://localhost:8089。Kafka 关闭了自动建 Topic：新 Topic 先加进 design.md 6.2，再加到 `scripts/kafka-topics.sh` 的 `TOPICS`（分区 6，每个 Topic 自动带 `.DLT`，保留 14 天）。脚本只补建 Topic、修正保留时间，分区数不一致只报警告。
- 事件与 Kafka（P3-T02）：
  - Schema 在 `libs/events-schema/src/main/avro`（生成类的包 `com.cryptotrading.events`），公共字段 `eventId`（UUID）、`eventType`、`occurredAt`（生产者创建事件的时间，微秒）、`producer`，金额 `decimal(38,18)`。`.avsc` 必须和生成类的 Schema 逐字一致：普通字符串写成 `{"type":"string","avro.java.string":"String"}`，字段键顺序 `name`、`type`、`doc`、`default`（`SchemaFilesTest` 检查；不一致时序列化器报 `Could not resolve artifact reference by content`）。新 Topic 的 Schema 加到 `scripts/schema-register.sh` 的 `TOPIC_SCHEMAS`。Schema 只能做 BACKWARD 兼容的修改（新字段要有默认值），CI 对比 main 检查。
  - 审计事件（P6-T01）：`AuditEvent`（`audit/AuditEvent.avsc`，Topic `Topics.AUDIT_EVENTS`，key = `resourceType:resourceId`），字段即 design.md 5.9.2，`service` 与 `producer` 同值，`before` / `after` 是脱敏后的 JSON 字符串；可空字段见 design.md 6.2。
  - 生成的 Avro 类不受 NullAway 检查（`UnannotatedSubPackages=com.cryptotrading.events`），可空字段可以直接设 null。
  - 读回的金额 scale 固定为 18，比较用 `Decimals.eq` / `compareTo`。Avro 1.12 只实例化被信任的类：common-kafka 启动时调用 `EventClasses.trust()`，不启动 Spring 的测试要自己调。
  - 服务依赖 `libs:common-kafka` 即可（零配置）：键 String、值 Avro（Apicurio）、`acks=all` + 幂等生产者、消费组默认 `spring.application.name`、`auto-offset-reset=earliest`；监听器失败重试 3 次（`crypto-trading.kafka.retry.*`）后进 `<topic>.DLT`，反序列化失败直接进 DLT。地址来自 Nacos `common.yaml`（`spring.kafka.bootstrap-servers`、`apicurio.registry.url`）。消息头用 `EventHeaders`（`x-leader-epoch`、`x-backfill`、`traceparent`），不要手写。
  - 幂等消费：在 `service.impl` 的 `@Transactional` 方法开头调 `ConsumedEvents.markConsumed(consumer, eventId)`，返回 false 就跳过；表结构复制 `libs/common-mybatis/src/main/resources/db/fragments/consumed_event.sql` 到自己的 Flyway 脚本。
  - 发事件（P4-T01 起）：业务数据变化要发的事件一律走 Outbox，不要在事务里直接 `KafkaTemplate.send`。在 `service.impl` 的 `@Transactional` 方法里、**条件更新之后**调 `EventOutbox.publish(topic, key, event[, headers])`（事务外调用抛异常）；表结构复制 `libs/common-mybatis/src/main/resources/db/fragments/outbox.sql`，有这张表投递线程就自动启动（`crypto-trading.outbox.*`）。同一 Topic + key 按写入顺序送达，至少一次（消费端照常用 `ConsumedEvents` 去重）；trace 上下文自动带上。卡住的消息看 `outbox_stuck_current` 和表里的 `last_error`。Leader 发出的行情等高频流式消息不走 Outbox。
  - 集成测试用 Testcontainers 的 `apache/kafka:4.4.0` 和 `apicurio/apicurio-registry:3.3.6`（内存存储），写法见 `libs/common-kafka` 的 `KafkaConventionsIntegrationTest`；测试前像脚本一样注册 `.avsc`。Apicurio 3 违反兼容性规则返回 400（不是 409）。
- market-data（8082，P3-T03 起）：导入 `nacos:common.yaml`、`nacos:market-data.yaml`、`vault://secret/crypto-trading/alpaca`（AppRole `market-data`）。连哪个 Alpaca 由 profile 决定：`spring.profiles.active: ${ALPACA_TARGET:mock}`，`application-mock.yml` 指向 alpaca-mock，`paper` 用 starter 默认地址；以后需要 Alpaca 的服务照此写，默认永远是 mock。行情流（P3-T05）只在 Leader 上运行：`stream/MarketStreamManager` 随 Leader 事件启停 `MarketDataStream`，`subscriptions` 变化时发差量；`MarketDataPublisher` 发 `md.trades` / `md.quotes` / `md.bars.1m`（key = 交易对，带 `x-leader-epoch`），最新成交价每 250 ms 写一次 Redis `md:last:{symbol}`。Topic 名用 `com.cryptotrading.events.Topics`。订单簿（P3-T06）：`orderbook/OrderBooks` 维护 Leader 的本地订单簿（重连后等新快照），`OrderBookPublisher` 每 200 ms 把有变化的前 20 档写 Redis `md:book:{symbol}:bids/asks`（ZSet，member = `价格:数量`）并发 `md.orderbook`；`job/OrderBookCheckJob` 只在 Leader 上每 5 分钟与 REST 比较、超阈值用 REST 快照重建。只该在 Leader 上跑的定时任务用 `@LeaderOnly`（可与 `@Scheduled` 组合），需要互斥再加 ShedLock。消费 Leader 发出的消息（行情、成交回报等）的监听器加 `filter = LeaderEpochFilter.FOR_LISTENER`（按分区丢弃旧 Leader 的消息，每个监听器一个实例）；**不要**把任何 `RecordFilterStrategy` 注册成 bean（Spring Boot 会把它套到所有监听器上）。`@KafkaListener` 写了 `id` 就要同时写 `groupId`（否则消费组等于 id）。K 线（P3-T07）：`bar_1m`、`bar_agg`（超表，upsert）和连续聚合 `bar_1d`，时序表不带审计列；Kafka Streams 聚合在 `aggregation/`，输出前去掉 Leader 的消息头；新 Leader 当选时先读 `md:bars:last-ts:*` 再启动行情流，然后用 REST 回填。TimescaleDB 函数要写 `public.` 前缀，连续聚合的迁移脚本配 `.sql.conf`（`executeInTransaction=false`）。连续聚合的 watermark 只前进：测试过去日期的日 K 线要先 `refresh_continuous_aggregate` 这段时间，实时聚合只能用当天的数据测。浏览器推送（P3-T08，`push/`）：WebFlux WebSocket 通过 Servlet 适配器（`TomcatHttpHandlerAdapter`，映射 `/ws/*`）与 Spring MVC 共用 8082 端口，只依赖 `spring-webflux`（不要加 `spring-boot-starter-webflux`）；握手用 `StandardWebSocketUpgradeStrategy`（Spring Framework 7 没有 `TomcatRequestUpgradeStrategy`）。票据 `POST /api/ws-ticket` → Redis `push:ticket:{ticket}`（30 秒，`GETDEL` 一次性）。每个实例一个随机消费组 `market-data-push-<uuid>`、从末尾读，用自己的容器工厂（失败只记日志，不进 DLT）。`PushSession.offer` 绝不阻塞：行情按频道只留最新值，每 250ms（订单簿 500ms）取一次；要给用户发私有消息，就向 Redis `push:user:{userId}` 发布完整消息 `{"ch":"user:...","data":{...}}`。协议细节见 design.md 7.3。资产精度用 `AssetService.find(symbol)`（Caffeine → Redis `md:asset:{symbol}` → `asset_meta`），变更后通过 `md:assets:invalidate` 广播失效，不要直接读表。默认交易对在 Nacos `market-data.subscriptions`。 多实例（P3-T11）：第二个实例用 `.run/market-data-2.run.xml`（`bootRun --args='--server.port=8092'`，已在 Prometheus 目标里）；故障切换集成测试 `failover/LeaderFailoverIntegrationTest` 把实例和 alpaca-mock 作为独立进程启动（`ChildProcess`，可以 kill -9），服务的运行时 classpath 和 mock 的 jar 由 Gradle 以系统属性 `failover.service-classpath` / `failover.alpaca-mock-jar` 传入（mock 的 `bootJarElements` 配置）；不要用测试套件的 classpath 启动服务（会扫描到其他测试的 `@TestConfiguration`）。行情大盘 `deploy/grafana/dashboards/market-data.json`。
- risk（gRPC 9095，HTTP 8084 只有 Actuator，P5-T01）：契约 `libs/risk-proto`（`crypto.risk.RiskService/Check`，Java 包 `com.cryptotrading.api.risk`），导入 `nacos:common.yaml`、`nacos:risk.yaml`，不连 Vault、数据库。规则参数绑定到可变的 `RiskProperties`（`risk.*`），Nacos 修改后下一次检查生效。交易对规则读 market-data 写的 Redis Hash `md:assets`（market-data 同步后整体写入、每 5 分钟重写；risk 用 Caffeine 缓存，收到 `md:assets:invalidate` 清除），参考价依次取 `md:last:{symbol}`、订单簿最优价（买取卖一、卖取买一）；R05 计数 `risk:cnt:{userId}:{分钟}`。非法请求返回 `INVALID_ARGUMENT`，Redis 出错返回 `UNAVAILABLE`。R06 / R07 默认关闭，数据接口 `PortfolioService` 在 P7-T02 前是空实现；R08（自成交）不在 risk 里，由 order 在调用 risk 前查库检查（P5-T03）。服务开了 gRPC 反射，可以直接 `grpcurl -plaintext -d '{...}' localhost:9095 crypto.risk.RiskService/Check`（`user_id` 是字符串）。测试用 `@SpringBootTest(properties = "spring.grpc.server.port=0")` + `@LocalGrpcServerPort`（`spring-boot-starter-grpc-server-test`）连真实端口；gRPC 指标名是 `grpc_server_seconds`。
- order（8083，P5-T02 起）：导入 `nacos:common.yaml`、`nacos:order.yaml`，schema `order`（保留字，配置里照常写 `order`，驱动和 Flyway 会加引号）。订单状态只能经过 `OrderStatusService.apply(order, event, StatusChange)` 修改（不要 `updateById` 改状态）：它按 `statemachine/OrderStateMachine` 的转换表找到转换，执行 `OrderMapper.transition` 的带保护更新，返回 false 表示订单已被别人修改或已经更靠后（重新读取后再决定）。保护方式：一般是 rank 递增 + 版本号；`UNKNOWN → SUBMITTING` 要求状态正好是 `UNKNOWN`；`PARTIALLY_FILLED → PARTIALLY_FILLED` 要求累计成交量变大；`filled_qty` 只增不减。`orders.status_rank` 是生成列，改 rank 时要同时改 `OrderStatus` 和迁移脚本（`OrderMapperTest` 会检查）。`client_order_id = "ct-" + id`（`Order.clientOrderId`）。下单（P5-T03）：`POST /api/orders`（`Idempotency-Key` UUID）一律 202 返回订单当前状态，拒绝是 `REJECTED_LOCAL` + `rejectReason`；订单 ID 先取序列（`OrderMapper.nextId()`）再插入；流程在 `OrderServiceImpl`，事务在 `OrderRecords`；R08 由 order 自己查库（调用 risk 之前）；risk 用 gRPC 客户端（`GrpcChannelFactory.createChannel("risk")`，地址 Nacos `spring.grpc.client.channel.risk.target`）；冻结走 `LedgerClient`（Keycloak `svc-order`，Vault `secret/crypto-trading/keycloak/svc-order`），参数在 `order.freeze.*`；冻结成功后写 `submit_outbox`。提交（P5-T04）：每个实例的 `job/SubmitDispatchJob` 用 `SKIP LOCKED` + 租约认领 `submit_outbox`，先申请令牌（不足就推迟），置 `SUBMITTING` 后 POST；结果只有 `ACCEPTED` / `REJECTED`（`ALPACA_<状态码>`）/ `UNKNOWN` 三种，`UNKNOWN` 绝不在这里重发。订单事件是一个 Avro 记录 `OrderEvent`（`order.events`，key = userId，`eventType` 区分），状态变化与事件同一事务（`SubmitRecords`），`REJECTED_LOCAL` 和 `UNKNOWN` 不发事件。order 的集成测试把 alpaca-mock 作为独立进程启动（`AlpacaMockProcess`，jar 由 Gradle 以系统属性 `alpaca-mock.jar` 传入）；只测下单的测试设 `order.submit.enabled=false`。成交回报（P5-T06）：Leader 角色 `order-trade-updates`，`listener/TradeUpdatesListener` 随 Leader 启停 `TradeUpdatesStream`，回报交给单个工作线程处理。`TradeUpdateRecords` 先锁订单行（`OrderMapper.selectForUpdate`）再推进状态；`order_fill` 按 `execution_id` 去重，只有新成交才发 `OrderFilled`；转换表里没有对应转换的成交，只用 `OrderStatusService.raiseFilledQty` 提高累计量；发事件用 `OrderEventPublisher`。集成测试的 alpaca-mock 打开了流端口、关闭了回放，要连成交回报流的测试用 `AlpacaMockProcess.registerTradeUpdates`。集成测试用假的 risk gRPC 服务（grpc-java `ServerBuilder`，随机端口）和 ledger 冻结桩（`LedgerFreezeStub`，放进 `BALANCES` 的用户按真实余额冻结）。Leader 故障切换测试 `failover/OrderLeaderFailoverIntegrationTest`（P5-T10）和 market-data 的写法相同（`ChildProcess`，classpath 来自 `failover.service-classpath`）。恢复（P5-T07）：`job/OrderRecoveryJob`（ShedLock）→ `RecoveryServiceImpl`：`UNKNOWN` 按 `client_order_id` 查询，查到交给 `TradeUpdateRecords.applySnapshot`，404 才 `SubmitService.resubmit`（同一 ID）；未完结订单轮询同样走 `applySnapshot`；停在 `NEW` 的订单释放冻结后 `REJECTED_LOCAL`。Alpaca 累计成交量大于 `order_fill` 之和时补记一笔差额成交（`execution_id = recovered-<id>-<累计量>`），之后超出累计量的回报不再记录。参数 `order.recovery.*`；不测恢复的集成测试设 `order.recovery.enabled=false`。`LedgerClient` 从不抛异常。交易大盘 `deploy/grafana/dashboards/trading.json`（P5-T11）：成交指标在 `OrderMetrics.fill`（提交后计数，标签 symbol / side / type / source，成交额只算 `/USD` 交易对），状态分布 `order_status_current{status}` 与 `order_unknown_current` 一起由 `RecoveryService.refreshGauges` 每 15 秒从数据库刷新。撤单与查询（P5-T08）：`CancelServiceImpl` 只撤 `ACCEPTED` / `PARTIALLY_FILLED`（其他 409 `ORDER_NOT_CANCELABLE`，`CANCEL_REQUESTED` 幂等返回），先置 `CANCEL_REQUESTED` 再调 Alpaca，调用失败由轮询 `CancelService.resend` 补发；`OrderQueryServiceImpl` 所有查询带 `user_id`，别人的订单 404。
- 审计（P6-T02，`libs/common-audit`，服务加依赖即可）：在 `service.impl` 的 `@Transactional` 方法上加 `@Audited(action, resourceType, resourceId = "#orderId")`（SpEL，参数按名称，返回值 `#result`，调用前为 null，要写 `#result?.id`；另有 `onBehalfOf`、`reason`）。方法必须在事务中运行（否则调用前抛异常）；成功记录与业务同一事务写入 `audit_outbox`（表结构 `db/fragments/audit_outbox.sql`，复制进 Flyway），失败 / 拒绝另起事务记 `FAILURE` / `DENIED`。前后快照由每种资源类型一个 `AuditSnapshotProvider` bean 提供（返回对象，不要返回 JSON 字符串）；敏感字段按名称自动去掉，其他的标 `@AuditMasked`。系统任务用 `AuditContext.runAsSystem("system:<任务>", ...)`，代用户操作用 `AuditContext.runOnBehalfOf(userId, ...)` 或注解的 `onBehalfOf`；服务 client 令牌自动记为 `system:<client>`。安全层的 403 自动记为 `ACCESS_DENIED`。`audit_outbox` 由 common-kafka 的 `OutboxFactory` 单独投递到 `audit.events`（key `resourceType:resourceId`）；Outbox 指标带 `table` 标签。集成测试解码记录用 `AuditEvent.getDecoder().decode(payload)`，写法见 common-audit 的 `AuditScenarioIntegrationTest`。
- audit-service（8087，P6-T03）：
  - 导入 `nacos:common.yaml`、`nacos:audit-service.yaml`，消费 `audit.events`（消费组 `audit-service`），链号 = Kafka 分区号。
  - 数据库有两个账号：
    - 运行账号 `audit_app`（`DB_PASSWORD_AUDIT_APP`，由 `scripts/dev.sh` 的 `DB_ROLES` 创建）；
    - Flyway 用 schema 属主 `audit`（`spring.flyway.user`），迁移脚本用占位符 `${appUser}` 给运行账号授权。
    - 新表要在迁移里给 `audit_app` 授最小权限。
  - 只追加：`audit_log`（按月分区 `audit_log_YYYY_MM`）和 `audit_chain_seq` 的触发器拒绝 `UPDATE` / `DELETE` / `TRUNCATE`。
    - 新分区只能经 `SECURITY DEFINER` 函数 `ensure_audit_log_partition` 创建（它同时给分区加 TRUNCATE 触发器）。
    - 测试里清表用超级用户加 `session_replication_role = replica`，写法见集成测试的 `AuditDatabase.truncate`。
  - 哈希的规范化格式在 `AuditHashes`，不能改（`AuditHashesTest` 固定了它）。
  - 校验：`ChainCheckJob` 和 `POST /api/admin/audit-chain/check` 都写 `audit_chain_check`；`audit_chain_broken{partition}` 每个实例每 30 秒从库里刷新。
  - 查询 `GET /api/admin/audit-logs` 本身记 `AUDIT_QUERY`；`GET /api/me/activity` 返回 `actorId` 或 `onBehalfOf` 为本人的记录。
  - gateway 的 audit 路由排在 account 前面，因为 account 的 `/api/me/**` 会先匹配。
  - 归档：`scripts/audit-archive.sh`（手动，所有链最近一次校验通过才执行），`pg_dump` 到 `backups/audit/`（已忽略），写 `audit_chain_anchor` 后删除分区。
  - 集成测试：
    - PostgreSQL 的账号和 Compose 一致（`audit-roles.sql`）；
    - 两实例再平衡测试用 `SpringApplicationBuilder` 在同一 JVM 里启动两个实例；
    - 归档测试通过 `docker exec` 执行脚本本身（需要 bash 和 docker）。
- Leader 选举（P3-T04，market-data / order）：依赖 `libs:common-leader`，把 `libs/common-leader/src/main/resources/db/fragments/leader.sql`（`INT_LOCK` + `leader_epoch`）复制进自己的 Flyway 脚本，有 DataSource 就自动参加选举（角色默认 `spring.application.name`，`crypto-trading.leader.*`）。随 Leader 开始 / 停止的工作监听 `LeaderGrantedEvent` / `LeaderRevokedEvent`（在选举线程上同步调用，要尽快返回；Granted 监听器抛异常会放弃 Leader）；只在 Leader 上跑的 void 方法（如定时任务）加 `@LeaderOnly`；发出的消息带 `LeaderState.epoch()`（`EventHeaders.setLeaderEpoch`）。测试里的 `@SpringBootApplication` 不要放在库的包下面（组件扫描会提前处理自动配置的嵌套配置）。
- ledger（8085，P4-T02 起）：导入 `nacos:common.yaml`、`nacos:ledger.yaml`、`vault://secret/crypto-trading/alpaca`（AppRole `ledger`），profile 规则同 market-data（默认 mock）。账户标识 `user_id` 就是 Keycloak `sub`（`VARCHAR(64)`），PLATFORM 是 `'0'`（`model/Accounts.PLATFORM_USER_ID`）；订单 ID 是 `BIGINT`。冻结表叫 `balance_freeze`（`FREEZE` 是 PostgreSQL 保留字），`ledger_entry` 只追加（触发器拒绝 UPDATE / DELETE，测试清表用 `TRUNCATE`）。分录类型含 `BALANCE_INIT`（PLATFORM 期初余额，对方 `EXTERNAL`）。PLATFORM 只在没有任何余额行时由 `job/PlatformInitJob` 从 Alpaca（`cash` + 持仓 `qty`）初始化一次。所有余额变化只能经过 `PostingService.post`（P4-T03）：每种资产的分录之和为 0，条件更新（加差额、不比较版本号），按 `(user_id, asset)` 顺序加锁，每个变化的余额写一条 `BalanceChanged`（Outbox，`ledger.events`，key = userId）。业务操作在 `LedgerService`（allocate、reclaim、dust、freeze、unfreeze、settleTrade、chargeFee、adjustFee、reconcileAdjust）。自己锁余额行时用 `AccountBalanceMapper.selectForUpdate`（`COLLATE "C"`，与过账的加锁顺序一致），否则会死锁。成交的对方是同一用户的 `EXTERNAL`；手续费进 PLATFORM 的 `FEE`。成交与解冻（P5-T05）：`listener/OrderEventsListener`（消费组 `ledger`）只处理 `OrderFilled` 和终态，`OrderSettlementServiceImpl` 在一个事务里去重（消费者名 `ledger-order-events`）、`settleTrade` + 估算手续费（`ledger.fee.estimated-rate`，从收到的资产扣；和 Alpaca 一样每笔成交向上取整到 `ledger.fee.unit`，不超过成交量，P5-T12）、终态时 `unfreeze`。解冻前先检查已入账成交量（`LedgerEntryMapper.settledQty`）是否达到事件的 `filledQty`，回报乱序时要等迟到的成交入账后才解冻（P5-T06）。集成测试共用 `LedgerTestInfrastructure`（一套 PostgreSQL + Redis，事件从 `outbox` 表解码检查，Kafka 监听器不启动，测试直接调监听器方法，`OrderEvents` 构造订单事件，`assertConsistent` 检查不变式），清表用它的 `truncate`；属性测试用 jqwik（`LedgerInvariantsPropertyTest`）。
- 定时任务：放在 `job/`，用 ShedLock（7.11.0，表 `shedlock` 由服务的 Flyway 建，`JdbcTemplateLockProvider` + `usingDbTime()`），通过 `LockingTaskExecutor.executeWithLock` 加锁执行，写法见 market-data 的 `AssetSyncJob`。调用 Alpaca 的后台任务申请 `BACKGROUND` 令牌。测试里释放锁用 `UPDATE shedlock SET lock_until = locked_at`，不要删行（提供者会以为行还在，之后永远拿不到锁）。要模拟别的实例持有锁，用 `LockProvider.lock(...)`，不要手写 `lock_until = now() + ...`（ShedLock 的数据库时间基准和 `now()` 不同）。
- alpaca-mock（`tools/alpaca-mock`，`scripts/dev.sh up mock` 会先用 Jib 构建镜像）：REST 8099、两个流 8098，路径与 Alpaca 相同，说明见 `docs/alpaca-mock/README.md`。集成测试之间调 `POST /admin/reset`；用 `POST /admin/orderbooks` 设置订单簿来制造成交（新订单吃对手盘、挂单在价格穿越时按限价成交）；故障注入用 `/admin/faults`（`rate429`、`delay_ms`、`drop_rate`、`duplicate_rate`、`reorder_rate`、`reject_rate`（下单 403），比例取 1 时结果确定；`delay_ms` 时 mock 先收下请求，客户端超时后订单照样创建）和 `/admin/faults/disconnect`。默认不检查 API Key。
- alpaca-probe（`tools/alpaca-probe`，Spring Shell 4）：默认 `--target=mock`；`--target=paper` 连真实模拟盘，只有任务明确要求时才用；Key 从 Vault 读取（AppRole `probe`，需要 `core`），`probe` 和服务一样在 `vault-init.sh` 的 `APPROLES` 里。下单前必须输入 `yes`，没有跳过选项。新命令写在 `controller/ProbeCommands`，经 `service/ProbeService` 调用 starter。
- Nacos 账号：服务一律用 `svc-dev`（配置只读、注册读写，密码 `NACOS_SERVICE_PASSWORD`）；只有 account 写配置时用 `config-admin`；管理员 `nacos` 不给服务用。账号由 `scripts/dev.sh up core` 创建。
- Grafana（`obs`，http://localhost:3000）只能用 Keycloak 中有 `admin` 角色的账号单点登录（Editor），其他用户被拒绝。内置管理员 `grafana-admin` 只作应急：`GRAFANA_LOGIN_FORM_DISABLED=false scripts/dev.sh up obs` 临时打开登录表单，或用 Basic 认证调 API。
- Keycloak（`core`，http://localhost:8180）：realm 文件 `deploy/keycloak/realm-crypto-trading.json` 只在 realm 不存在时导入，文件里的密钥一律写成 `${ENV}` 占位符（值在 `.env.local`，经 Compose 传给容器）；控制台改了 realm 后用 `scripts/keycloak-export.sh` 导出回仓库（导出的是完整 realm；realm 文件一旦含 `clientScopes`，导入时就不再创建默认 scope，所以不要手写增加 client scope）。令牌 issuer 固定为 `http://localhost:8180/realms/crypto-trading`。
- Jackson 3 中，JSON 缺少的字段映射到基本类型（`boolean`、`long`、`double`）会报错（`FAIL_ON_NULL_FOR_PRIMITIVES` 默认开启）：外部 JSON 里可能缺省的字段用包装类型并标 `@Nullable`。
- 动态刷新的配置用可变的 `@ConfigurationProperties` 类（不用 record）。不连 Nacos 的切片测试要关闭 `spring.cloud.nacos.config.enabled` / `discovery.enabled`，并设置 `spring.config.on-not-found=ignore`（放在测试资源 `no-nacos.properties`，用 `@TestPropertySource(locations = "classpath:no-nacos.properties")` 引用）。
- API 文档（金额 `BigDecimal` 由 common-web 描述为 `string`/`decimal`，与 JSON 一致）：服务只引入 `springdoc-openapi-starter-webmvc-api`（`/v3/api-docs`，显式设置 `springdoc.api-docs.enabled: true`，`paths-to-match: /api/**`），在 `config/` 声明 Keycloak 授权码安全方案；Swagger UI 由 gateway 聚合。
- 内部接口的契约（P4-T05）：被调用服务的 HTTP Interface 和请求 / 响应 record 放在 `libs/<服务>-api`（包 `com.cryptotrading.api.<服务>`，如 `libs/ledger-api` 的 `LedgerInternalApi`），被调用方的控制器直接返回这些 record，调用方用 `InternalHttpClients.create(LedgerInternalApi.class, LedgerInternalApi.SERVICE)`；服务之间不复制 DTO。
- account 开户（P4-T05）：`user_profile.funding_status`（`PENDING` / `FUNDED` / `INSUFFICIENT_PLATFORM_FUNDS`），`GET /api/me` 先在事务里建档案，`PENDING` 时再在事务外调 ledger provision；ledger 失败只留 `PENDING`，下次访问重试。account 从 Vault `secret/crypto-trading/keycloak/svc-account` 读服务 client 密钥（AppRole `account`）；测试里没有 Vault，`crypto-trading.internal-client.*` 指向一个模拟 ledger（见 account 的 `LedgerStub`）。余额变化由 market-data `push/BalancePushListener`（消费组 `market-data-balance-push`）推到 `user:balances`；订单变化由 `push/OrderPushListener`（消费组 `market-data-order-push`，读 `order.events`）推到 `user:orders`（P5-T09）。 管理员补发（P4-T06）：ledger `POST /api/admin/users/{id}/funds`（`amount`、`reason` 必填；未开户 404 `ACCOUNT_NOT_FOUND`，PLATFORM 不足 409），account 的 `listener/LedgerEventsListener`（消费组 `account`）收到用户 USD 的 `ALLOCATE` 后把 `INSUFFICIENT_PLATFORM_FUNDS` 改成 `FUNDED`。 查询（P4-T07）：`GET /api/balances`、`GET /api/ledger/entries`（只含本人 `AVAILABLE` / `FROZEN` 分录）、`GET /api/admin/platform`。 对账（P4-T08）：`ReconcileService`（每小时 `job/ReconcileJob`，手动 `POST /api/admin/reconcile/run`），每种资产最多一条 `OPEN` 的 `reconcile_diff`，每次运行记 `reconcile_run`；确认 `POST /api/admin/reconcile-diffs/{id}/confirm` 记 `RECONCILE` 分录；容差 `ledger.reconcile.tolerance`；每日不变式巡检 `job/InvariantCheckJob`。资金指标（`platform_funds_available` / `platform_funds_allocated{asset}`、`platform_openings_left`、`ledger_reconcile_diff_current`）由 `job/PlatformGaugesJob` 每 30 秒从数据库刷新，每个实例都上报，面板和告警取 `max`；平台资金大盘 `deploy/grafana/dashboards/platform-funds.json`（P4-T10）。
- 内部接口（P4-T04）：`/internal/**` 由 common-web 要求 scope `internal.<spring.application.name>`，用户令牌一律 403；gateway 对 `/internal/**` 直接 404（`InternalPathWebFilter`）。服务 client（Keycloak `svc-account` / `svc-order` / `svc-strategy`，授予关系见 design.md 7.2）的密钥在 `.env.local` 的 `KEYCLOAK_CLIENT_SECRET_SVC_*`，`vault-init.sh` 写入 Vault `secret/crypto-trading/keycloak/<client>`（字段 `crypto-trading.internal-client.client-secret`，服务导入这条路径即可），`scripts/keycloak-service-clients.sh`（`dev.sh up core` 自动执行）同步到运行中的 Keycloak。调用方加 `spring-boot-starter-security-oauth2-client` 和 `spring-cloud-starter-loadbalancer`，注入 common-web 的 `InternalHttpClients`，`create(XxxInternalApi.class, "<服务名>")` 得到带令牌的 HTTP Interface 客户端（令牌自动获取、缓存、过期前刷新）；测试或无服务发现时用 `crypto-trading.internal-client.urls.<服务名>` 指定地址。新增服务 client：Keycloak 脚本、`vault-init.sh` 的 `CLIENT_SECRET_READERS`、`.env.example`、Compose keycloak 环境变量各加一项，然后 `keycloak-export.sh`。
- 契约测试（P5-T10，Spring Cloud Contract 5.0.3，`./gradlew build` 会运行 `contractTest`）：
  - 生产方：契约放在 `src/contractTest/resources/contracts/<消费方>/`（Groovy DSL），基类是 `com.cryptotrading.<模块>.contract.<消费方>Base`（如 `contracts/order` → `OrderBase`）。
  - 消费方：在 `consumedStubs` 中声明 `project(path: ':services:<生产方>', configuration: 'contractStubs')`，**不要**用 `contractTestRuntimeOnly`（插件的 `copyContracts` 会读这个 classpath，互为生产方和消费方时任务依赖成环）。测试里用 `StubRunnerExtension`：`downloadStub("com.cryptotrading", "<生产方>")`、`StubsMode.CLASSPATH`，只取给自己的契约时再加 `withStubPerConsumer(true).withConsumerName("<消费方>")`。
  - 现有契约：ledger 的内部接口（消费方 order、account）；`order.events`（order → ledger）。
  - 消息契约写的是 Avro 事件的 JSON 视图（`libs/events-schema` test fixtures 的 `EventJson`），不经过 Kafka。
  - 契约改动后，生产方和消费方的 `contractTest` 都要通过。
- `http/*.http` 调用需要登录的接口时用 `Authorization: Bearer {{$auth.token("keycloak")}}`（`http/http-client.env.json` 环境 `dev`，client `web` + PKCE）。

## 代码约定

- 目录结构：`build-logic/`（约定插件）、`platform/`（BOM）、`libs/`、`services/<name>/`、`tools/`（`alpaca-mock`、`alpaca-probe`）、`web/`、`deploy/`、`scripts/`、`http/`（IntelliJ HTTP Client）、`.run/`（IntelliJ 运行配置）。
- 根包 `com.cryptotrading.<服务名>`。所有服务用同一套目录：`controller/`、`service/`（只放接口）+ `service/impl/`、`model/{entity,dto,enums,event}`、`mapper/`、`converter/`、`client/`、`listener/`、`job/`、`config/`。用不到的目录不建。
- 以下规则由 ArchUnit 强制检查：
  - 调用方向只能是 `controller → service → mapper/client`，不能反向，controller 也不能跳过 service 直接调 mapper 或 client；
  - `@Transactional` 和 `@Audited` 只能写在 `service.impl` 中；
  - `model` 不依赖 service、controller、mapper；
  - 金额、数量、价格**禁止用 `double`/`float`**，全程用 `BigDecimal`；
  - 服务之间不共享 entity，只通过 `libs` 里的契约（Avro、Protobuf、DTO）交互。
  - 规则在 `libs/architecture-rules`，分层包名只匹配 `com.cryptotrading..`（第三方包例如 Spring 的 `org.springframework.web.service` 不算一层）。每个服务都要在测试根包放一个 `class ArchitectureTest extends AbstractArchitectureTest {}`。
- 空值：NullAway 检查 `com.cryptotrading` 的生产代码，没标注的类型都是非空；可能为空的参数、返回值、字段用 `org.jspecify.annotations.Nullable` 标注。改完代码先 `./gradlew spotlessApply` 再 `build`。不要靠 `@SuppressWarnings` 绕过 NullAway 或 Error Prone，确有必要时注明原因。
- 用到 MapStruct 的模块自己加 `implementation 'org.mapstruct:mapstruct'`，并在该模块加 `-Amapstruct.unmappedTargetPolicy=ERROR`（注解处理器已由约定插件配置）。
- 金额舍入用 `common-core` 的 `Decimals.roundDown`（按最小单位向零截断），比较用 `Decimals.eq/gt/...`，不要用 `BigDecimal.equals`。
- 业务错误：各服务定义 `enum XxxErrorCode implements ErrorCode`，抛出 `BusinessException`，由 `common-web` 统一转成 Problem Details。
- 安全：依赖 `common-web` 就自动成为 Resource Server（Keycloak JWT，默认规则见 design.md 8.2），用户 ID 一律取 `CurrentUser.get().id()`（JWT `sub`）。用别的方式认证的路径（如 market-data 的 `/ws`）列在 `crypto-trading.security.anonymous-paths`，不要另写 `SecurityFilterChain`。控制器测试用 `@WebMvcTest` + spring-security-test 的 `jwt()`（依赖 `spring-boot-starter-security-oauth2-resource-server-test`），切片里同样有安全规则和 Problem Details。
- 数据访问：依赖 `common-mybatis`，实体继承 `BaseEntity`（审计字段自动填充 + `@Version`）；只用 wrapper 的更新不会自动填充。Mapper 测试用 `@MybatisPlusTest` + `@AutoConfigureTestDatabase(replace = NONE)` + Testcontainers PostgreSQL，放在 `integrationTest`（写法见 `docs/verification/compatibility.md`）。
  - 数据源连自己的 schema：用户和 schema 同名，密码 `DB_PASSWORD_<服务>`，Hikari 写 `schema: <服务>`，Flyway `schemas` / `default-schema` 指向它且 `create-schemas: false`（集成测试里设为 `true`）。参照 `services/account`。
  - `UUID` 字段直接映射 PostgreSQL `uuid`（common-mybatis 注册了 `UuidTypeHandler`）。
  - `UPDATE ... RETURNING` 写成 `@Select` 时加 `@Options(flushCache = TRUE, useCache = false)`，否则会命中会话缓存、不执行更新。
  - 并发安全的"不存在就创建"用 `INSERT ... ON CONFLICT DO NOTHING`（实体作唯一参数的 `@Insert` 方法也会自动填充），不要用"INSERT + 捕获主键冲突"（PostgreSQL 中会让事务作废）。要能写回 `NULL` 的字段加 `@TableField(updateStrategy = FieldStrategy.ALWAYS)`。
  - `integrationTest` 套件看不到服务的 `implementation` 依赖，测试代码直接用到的库（common-web、webmvc 等）要在 `integrationTestImplementation` 里再列一次。
- 前端（`web/`）：
  - `./gradlew build` 包含前端（`web/build.gradle`：frozen 安装、测试、ESLint、Prettier 检查、构建），用 PATH 上的 `node` / `pnpm`，Gradle 不下载。CI 用 setup-node 加 corepack。
  - 接口类型从网关聚合的 OpenAPI 文档生成：后端接口变化后运行 `pnpm -C web gen:api`，提交 `web/src/shared/api/types.ts`（不要手改），前端只从生成的类型派生（如 `account.components['schemas']['MeResponse']`）。
  - OpenAPI 的空值规则（common-web `NullabilityModelConverter`）：DTO 属性默认必有且非空，`@Nullable` 的属性允许 `null`。所以 DTO 上的 `@Nullable` 要写准确，它直接决定前端类型。
  - TypeScript 固定在 6.0.x（typescript-eslint 还不支持 TS 7）。依赖的安装脚本默认被 pnpm 拒绝，需要的话在 `web/pnpm-workspace.yaml` 的 `allowBuilds` 里逐个放行。
  - shadcn-vue 组件用 CLI 生成到 `src/shared/components/ui`（`pnpm dlx shadcn-vue@<版本> add <组件>`），之后检查 `import { cn }` 的路径应为 `@/shared/utils/cn`，并删掉 CLI 可能多装的包。
  - 颜色、圆角只用 `styles/tokens.css` 中的令牌（Tailwind 类 `bg-primary`、`text-up` / `text-down` 等），不写死颜色。数字、金额、日期用 `shared/utils/format.ts`（`Intl`）格式化。
  - 接口统一走 `shared/api/http.ts` 的 `request()`（带令牌、401 续期重试、`ApiError`）；错误用 `ErrorAlert` / `useErrorMessage` 显示。服务端数据用 TanStack Query，全局状态放 `shared/stores/`。
  - 实时行情只通过 `shared/composables/useMarketStream.ts` 的 `useMarketChannel<T>('ticker:BTC/USD')` 获取（全局一个连接、按频道引用计数、每帧合并），不要自己 `new WebSocket`；频道和数据格式见 design.md 7.3。行情数据要求登录，组件只在已登录时使用。
  - 图表：K 线用 Lightweight Charts（保留 `attributionLogo` 和组件注释里的署名，许可要求），其他图表用 ECharts 按需引入（`echarts/core` + 用到的 charts / components / `CanvasRenderer`）。颜色用 `shared/utils/cssColor.ts` 从令牌读取（图表库不认识 oklch），主题和涨跌颜色变化时重新应用。jsdom 没有 canvas，组件测试里 `vi.mock` 图表库。K 线的合并规则在 `modules/trade/utils/candles.ts`。
  - 列表型推送频道（`trades:`）每条消息是一批，`useMarketChannel` 拿到的是上一帧以来到达的全部条目，组件自己累积。
  - 需要登录的页面测试用 `render(Page, { path, signedIn: true })`（先登录再导航，否则被路由守卫拦下）。
  - 金额、价格是字符串：计算用 decimal.js，显示用 `shared/utils/decimal.ts`（`formatDecimal` 截断到固定小数位、`formatPercentChange`、`direction`），不要 `Number()` 后再算（画图除外）。
  - 需要登录的路由加 `meta: { requiresAuth: true }`；管理员页面放在 `modules/admin`，路由加 `meta: { requiresAuth: true, requiresAdmin: true }`（非 admin 看到"页面不存在"），界面上判断角色用 auth store 的 `isAdmin`（来自访问令牌 `realm_access.roles`）。测试里 `signIn(username, roles)` 生成带角色的假令牌。
  - 订单（P5-T09）：接口和类型在 `modules/orders/api/orders.ts`（所有订单查询的 key 以 `ORDERS_QUERY_KEY` 开头，变化后整体失效），`user:orders`（列表型，每条一个订单变化）用 `useOrderUpdates()` 取用（重新查询 + 提示），每个显示订单的页面调用一次。拒单原因用 `useRejectReason()`（`orders.rejectReasons.<码>`），新增原因码时两个语言包都要加。下单面板的校验在 `modules/trade/utils/orderForm.ts`，服务端规则（risk R02 / R03、冻结金额）变化时同步修改。提示用 `shared/stores/toasts.ts` 的 `useToastStore().show(...)`。`request()` 的额外请求头用 `headers` 选项（如 `Idempotency-Key`）。
  - 用户私有频道（`user:balances` 等）同样用 `useMarketChannel` 取用，不会发送订阅；`user:balances` 是列表型频道（每条一个资产）。余额用 `modules/portfolio/api/portfolio.ts` 的 `useBalances()`，资产显示精度用 `shared/composables/useAssetDigits`。
  - shadcn-vue 的 `Input` / `Textarea` 的 v-model 在下一个 tick 才更新父组件，测试里改值后先 `flushPromises` 再提交。
  - 测试用 Vitest + MSW（`src/test/server.ts`），挂载组件用 `src/test/render.ts`；测试里的中文断言读 `zh-CN.json` 的值。
  - E2E 用 Playwright（`web/e2e/`），每个阶段往里加场景；文案从语言包读取，Keycloak 页面用字段 id 定位。
- **多语言与代码语言**（design.md 12.4）：
  - 前端所有页面必须支持中英文切换，文案全部走 vue-i18n，不硬编码（ESLint `@intlify/vue-i18n/no-raw-text` 检查模板）。新文案同时加进 `web/src/locales/en-US.json` 和 `zh-CN.json`，key 一致性有测试。
  - 代码里只能用英文，不能出现任何中文：注释、日志、异常信息、配置、脚本、SQL、测试名和测试数据都算代码。唯一例外是 `web/src/locales/zh-CN.*` 语言包；Markdown 文档不算代码，继续用中文。
  - 后端不做国际化，只返回英文错误码（Problem Details 的 `code`、风控 `rule` 等），由前端翻译。
  - P0-T08 起 `./gradlew build` 会用 `scripts/check-no-chinese.sh` 检查。
- CI：`.github/workflows/ci.yml`，执行 `./gradlew build integrationTest jacocoTestReport`，并把 main 的 Avro Schema 注册到临时 Apicurio 后用 `scripts/schema-register.sh --dry-run` 检查兼容性。Action 固定到 commit SHA 并在注释写版本；改工作流后本地跑 `actionlint`。
- 服务间通信：order 调 risk 用 gRPC；同步调用用 REST（HTTP Interface + LoadBalancer）；事件走 Kafka（Avro）。内部接口的路径前缀是 `/internal`，gateway 不路由这些接口。
- gateway（WebFlux）：路由、限流参数、CORS 来源、WebSocket 允许的页面来源（`spring.cloud.gateway.server.webflux.websocket.allowed-origins`，与 CORS 一致，否则浏览器握手 403）、Swagger UI 文档列表都在 Nacos `gateway.yaml`。新增服务时加一条 API 路由（`lb://<服务>`，带 `RequestRateLimiter`）、一条文档路由（`/api-docs/<服务>` → `SetPath=/v3/api-docs`）、一个 `springdoc.swagger-ui.urls` 条目。限流是每个用户一个桶（`gw:rl:{sub}`，`UserRateLimiter`），不要换回自带的 `RedisRateLimiter`（它是每条路由一个桶）。中间件地址在 Nacos `common.yaml`，密码只在 `.env.local`。
- 分页接口用 common-web 的 `PageResponse<T>`（`{items, page, size, total}`），参数 `page`（从 1 开始）/ `size`（默认 `PageResponse.DEFAULT_SIZE`，上限 `MAX_SIZE`），在控制器参数上用 `@Min` / `@Max` 校验；MyBatis-Plus 用 `selectPage(Page.of(page, size), wrapper)`（common-mybatis 已注册分页插件）。
- 服务默认 `server.forward-headers-strategy=native`（common-web `WebDefaults`），信任内网来源的 `X-Forwarded-*`；gateway 自己设为 `none`。
