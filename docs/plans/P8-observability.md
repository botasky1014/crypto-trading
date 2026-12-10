# P8 可观测性完整

**目标：** 补齐链路追踪、集中日志、全部业务指标、9 个 Grafana 大盘和告警，做到"从告警追到链路，再追到日志"。

**前置条件：** P7 完成。

**阶段结束时能看到：**
- 下一笔单后，在 Grafana 中打开一条 Trace，看到"信号 → 风控 → 冻结 → 下单 → 回报 → 入账"的完整调用链，并能跳到对应日志；
- design.md 9.1 的 9 个大盘全部存在并有数据（"服务器 / 集群"与"弹性伸缩"大盘在 P9 才有完整数据）；
- 人为制造故障（例如停止 order）后，对应告警触发。

**需要的 Compose profile：** `core`、`mq`、`obs`、`mock`

---

## P8-T01 补齐可观测性组件

**实现要点：**
- Compose `obs` 增加 Loki、Tempo、Alloy、OTel Collector（均单实例、本地存储、短保留期，内存按 design.md 10.1）。
- Grafana 数据源关联：Prometheus Exemplar → Tempo；Tempo → Loki（按 traceId 查日志）；Loki → Tempo（日志中的 traceId 可点击）。
- 更新 `docs/verification/memory.md`；如总内存接近上限，记录哪些组件可按需关闭。

**实现记录（2026-12-10）：**
- 配置文件：`deploy/compose/otel-collector/config.yml`、`tempo/tempo.yml`、`loki/loki.yml`、`alloy/config.alloy`；Grafana 数据源 `deploy/grafana/provisioning/datasources/{prometheus,tempo,loki}.yml`。版本与兼容性要点见 `docs/verification/compatibility.md` P8-T01。
- Collector（contrib 0.166.0）：OTLP 4317 / 4318 发布到宿主机，只有 traces 管道（`memory_limiter` → `batch` → Tempo），尾部采样在 P8-T02 加（已加，见 P8-T02）。
- Tempo 3.1.1 单进程（`-target=all`），保留 24 小时，没开 metrics generator；Loki 3.7.11 保留 48 小时；Alloy 1.22.0 采集仓库根目录 `logs/*.json`（已加入 `.gitignore`，`dev.sh up obs` 会先创建），文件名即 `service_name` 标签，`trace_id` 作为结构化元数据。Keycloak 日志在 P8-T03 加（写到同一目录的 `keycloak.json`）。
- 关联：Prometheus `exemplarTraceIdDestinations`（标签 `trace_id` → Tempo，Prometheus 加 `--enable-feature=exemplar-storage`）；Tempo `tracesToLogsV2`（`service.name` → `service_name`，按 traceId 过滤；P8-T03 改为跨服务查询）；Loki 派生字段（结构化元数据 `trace_id` → Tempo）。
- Loki、Collector 镜像没有 shell，健康检查用一次性容器 `obs-healthcheck-tools` 放进数据卷的静态 busybox；Tempo 用自带的 `-health`；Alloy 用 bash `/dev/tcp`。
- Prometheus 新增抓取任务 `observability`（四个组件的自身指标，Compose 网络内地址）。

**验证结果（2026-12-10）：**
- `scripts/dev.sh up obs`：`otel-collector`、`tempo`、`loki`、`alloy` 均为 `healthy`；Prometheus 的 `observability` 任务 4 个目标都是 `up`。
- 服务还没有链路和日志文件，用合成数据验证：经 OTLP/HTTP 向 Collector 发一条 `service.name=obs-check` 的 Trace，并向 `logs/obs-check.json` 写一行带相同 `trace.id` 的 ECS 日志。Tempo `GET /api/v2/traces/<id>` 查到该 span；Loki `{service_name="obs-check"} | trace_id="<id>"` 查到该行，结构化元数据带 `trace_id`。
- Grafana：三个数据源的健康检查都是 OK。Explore 中 Loki 日志行展开后有 `TraceID` 字段和 "View trace" 链接，点开在右侧打开 Tempo 中的该 Trace（Loki → Tempo）；在 Trace 上点 "Logs for this trace" 打开 Loki，查询为 `{service_name="obs-check"}` 加该 traceId 过滤，查到同一行（Tempo → Loki）。
- Prometheus → Tempo 的 Exemplar 链接只验证了配置（数据源 `exemplarTraceIdDestinations` 已生效、Prometheus 已开 Exemplar 存储）：服务在 P8-T02 才产生 Exemplar，到时按该任务的验证步骤从面板点 Exemplar 打开 Trace。
- 内存：可观测性 6 个组件 anon 合计 726 MiB（估算 1.3 GB），记录在 `docs/verification/memory.md` P8-T01，含可按需关闭的组件清单。

**Checklist：**
- [x] 四个组件 healthy
- [x] 数据源之间可互相跳转（Loki ↔ Tempo 已在 Explore 中点击验证；Exemplar → Tempo 在 P8-T02 点击验证）
- [x] 内存记录已更新

---

## P8-T02 链路追踪

**实现要点：**
- `common-observability`：Micrometer Tracing + OpenTelemetry，OTLP 发到 Collector；HTTP、gRPC、Kafka（生产与消费的 Observation）、JDBC 都产生 span；Outbox 投递时还原原始 trace 上下文。
- Collector 尾部采样：错误与慢请求（> 1 秒）全部保留，其余 10%（本地开发可临时调为 100%）。
- 指标开启 Exemplar。

**验证：** 在浏览器下单 → Grafana"交易"大盘的下单延迟面板点 Exemplar → 打开 Trace，看到跨 gateway、order、risk、ledger、Kafka、Alpaca（mock）的 span。

**实现记录（2026-12-10）：**
- 依赖（`libs/common-observability`）：Boot 4.1 的 `spring-boot-micrometer-tracing-opentelemetry` + `micrometer-tracing-bridge-otel` + `opentelemetry-exporter-otlp`（发送器换成 JDK HttpClient，排除 OkHttp）；JDBC 用 datasource-micrometer 2.3.1（`datasource-micrometer-spring-boot`，BOM 进 `platform`）。没用 `spring-boot-starter-opentelemetry`：它还带 `micrometer-registry-otlp`，会把指标也经 OTLP 推送（指标仍由 Prometheus 抓取）。
- 导出地址只在 Nacos `common.yaml`（`management.opentelemetry.tracing.export.otlp.endpoint: http://localhost:4318/v1/traces`）；测试和不连 Nacos 的工具没有这个地址，不导出。服务端全部导出（`management.tracing.sampling.probability=1.0`，`ObservabilityDefaults`），采样只在 Collector 做。
- Collector `tail_sampling`：`errors`（任一 span 状态 ERROR）、`slow`（> 1000 ms）、`random`（`OTEL_SAMPLING_PERCENTAGE`，默认 10，`OTEL_SAMPLING_PERCENTAGE=100 scripts/dev.sh up obs` 全部保留）；`decision_wait` 10 秒，决定缓存 20,000 条（一个 Trace 之后到达的 span 按缓存的决定处理）。
- 传播：HTTP（服务端、`RestClient`，含 `InternalHttpClients`，现在把 `ObservationRegistry` 交给 RestClient）、gRPC（Spring gRPC 默认的客户端 / 服务端 Observation）、Kafka（common-kafka 已开的模板和监听器 Observation；Outbox 投递按存下的 `traceparent` 还原）。Alpaca 的调用是 order 里的 `http post` 客户端 span（`http.url=…/v2/orders`），alpaca-mock 本身不产生 span。
- 跨线程、跨时间续接（新的 `TraceContinuation`，common-observability 自动配置）：
  - order：`orders.trace_parent`（`V4__order_trace_parent.sql`）在 `OrderRecords.insertNew` 记下下单请求的 traceparent；提交（`order submit` / `order resubmit`）、成交回报（`order trade update`，`OrderMapper.selectTraceParent`）、恢复（`order recover unknown`、`order release stuck`）都在这个 Trace 里开子 span。所以 `order_submit_latency` 的 Exemplar 指向的是该订单的下单 Trace。未完结订单轮询（`pollOpenOrders`）不续接。
  - strategy：`StrategyRunner` 入队时记下当前 traceparent，在 runner 线程上以 `strategy event` 续接，策略产生的信号（Outbox）因此和触发它的 K 线、订单事件在同一个 Trace。
- 降噪（被丢掉的 Observation 既没有 span 也没有对应的指标，这些指标没有大盘或告警用到）：
  - 不跟踪高频行情 Topic `md.quotes`、`md.trades`、`md.orderbook`（common-kafka 的 `ObservationPredicate`，生产和消费都不记）：报价约 50 条/秒，每条都会成为独立的 Trace。K 线（`md.bars.*`）照常跟踪，策略信号从它开始。
  - 关闭 `tasks.scheduled` 和 `spring.security` Observation（order 的提交任务每 200 ms 一次）。
  - JDBC、Lettuce / Redis 的 Observation 只在已有 span 内记录（`TracingAutoConfiguration.childOnlyObservations`）；datasource-micrometer 自己设置父 Observation，被丢弃的父 Observation（no-op）不算。
  - 不记录 Actuator 请求（Prometheus 抓取、健康检查）。
- Grafana"交易"大盘"Order submit latency"面板的 P99 查询打开 `exemplar`。

**验证结果（2026-12-10）：**
- 采样（Collector 默认 10%，合成 OTLP Trace）：300 个 5 ms 正常 Trace 保留 38 个（约 12.7%），20 个错误 Trace、20 个 1.5 秒的慢 Trace 全部保留；`otelcol_processor_tail_sampling_count_traces_sampled` 按策略计数与之一致。之后以 `OTEL_SAMPLING_PERCENTAGE=100` 重启 Collector 做端到端验证。
- 启动 `core mq obs mock` 与 8 个服务（bootRun）：Tempo 中出现 account、audit-service、gateway、ledger、market-data、order、risk、strategy 的 span。稳定运行时没有孤立的 JDBC / Redis / 定时任务 Trace，只有 K 线（`md.bars.1m send`）和 strategy 接管实例时补读 K 线的 HTTP 调用作为根。启动阶段（Flyway 等）仍有一批一次性的 JDBC 根 span。
- 一条订单的完整 Trace（`803f2516…`，431 个 span，7 个服务）：`md.bars.1m send` → strategy `md.bars.1m process` → `strategy event` → Outbox `strategy.signals send` → `strategy.signals process` → order `POST /internal/orders` → `crypto.risk.RiskService/Check`（order 客户端 + risk 服务端；risk 内再调 ledger `/internal/portfolio/{userId}/summary`）→ ledger `POST /internal/freezes`（→ `ledger.events` / `audit.events`）→ `order submit` → Alpaca mock `POST /v2/orders` → 两次 `order trade update` → `order.events` → ledger 结算（`ledger.events`、`audit.events`）→ market-data、account、strategy 的消费。
- gateway：经 gateway 的请求（`/api-docs/order`）Trace 为 gateway `http get` → `HTTP GET`（路由）→ order `http get /v3/api-docs`。
- 浏览器下单（alice，BTC/USD 市价买 0.0005，全部成交）：按订单的 `trace_parent` 在 Tempo 查到该 Trace（`6c8bea81…`，183 个 span，8 个服务），根是 gateway `http post` → `HTTP POST` → order `POST /api/orders` → `crypto.risk.RiskService/Check`（risk 内调 ledger 持仓摘要）→ ledger `POST /internal/freezes` → `order submit` → Alpaca mock `POST /v2/orders` → 两次 `order trade update` → `order.events` → ledger 结算（`ledger.events`、`audit.events`）→ market-data、account、strategy、audit-service 的消费。
- Exemplar：Prometheus `query_exemplars` 中 `order_submit_latency_seconds_bucket` 的 Exemplar 带上述 trace_id；在 Grafana"交易"大盘"Order submit latency"面板上点 Exemplar 点 → "View trace"，在 Explore 中打开 Tempo 的该 Trace。
- 注意：默认 10% 采样下，大部分正常请求的 Exemplar 指向的 Trace 被采样丢掉（Tempo 查不到）；错误和慢请求一定在。要稳定点开 Exemplar，本地临时用 100%。

**Checklist：**
- [x] 经过 Kafka 与 Outbox 后链路不断
- [x] gRPC span 存在
- [x] 采样策略生效

---

## P8-T03 集中日志

**实现要点：**
- 本地开发时服务在 IDE 中运行，标准输出无法被 Alloy 采集，因此：服务在 `dev` profile 下额外把 ECS JSON 日志写到 `./logs/<服务名>.json`，Alloy 采集该目录；k3d 阶段改为采集 Pod 标准输出（P9 配置）。
- 日志字段：`trace.id`、`span.id`、`service.name`、`user.id`、`order.id`（有则带）。
- Keycloak 开启用户事件与管理事件日志（jboss-logging 监听器），Alloy 采集 Keycloak 容器日志进 Loki。
- 敏感信息检查：日志中不出现令牌、密钥（加一个测试扫描日志样本）。

**验证：** Grafana Explore 中按 traceId 查到该请求在各服务的日志；查到 Keycloak 的登录事件。

**实现记录（2026-12-10）：**
- 日志文件：`crypto-trading.spring-service` 插件的 `bootRun` 在没有 `SPRING_PROFILES_INCLUDE` 时设为 `dev`，并以环境变量 `CRYPTO_TRADING_LOG_DIR` 传入仓库根目录 `logs/` 的绝对路径（`bootRun` 的工作目录是模块目录）。`ObservabilityDefaults` 在 `dev` profile 下加 `logging.file.name=${CRYPTO_TRADING_LOG_DIR:logs}/${spring.application.name}.json`、`logging.structured.format.file=ecs`，按 20 MB 滚动、保留 3 个、合计不超过 100 MB；压缩的旧文件不匹配 Alloy 的 `*.json`。测试和子进程测试（`ChildProcess`）没有 `dev` profile，不写文件。
- `trace.id` / `span.id`：Micrometer 默认往 MDC 放 `traceId` / `spanId`。`TracingAutoConfiguration` 注册自己的 `Slf4JEventListener("trace.id", "span.id")`（替换 Boot 的同名 bean），ECS 输出嵌套为 `"trace":{"id":...}`，Alloy 的 `trace_id` 提取（P8-T01）不用改。`service.name` 由 Boot 的 ECS 格式自带。
- `user.id`：common-web 的 `UserLogFieldFilter`（安全过滤链中 Bearer 认证之后）把用户令牌的 `sub` 放进 MDC，请求结束移除；服务 client 令牌（`SCOPE_internal.*`）不放。gateway（WebFlux）不经过它。ledger 处理订单事件、冻结，risk 检查订单时用事件或请求里的用户 ID 设置（`LogFields.userId`）。
- `order.id`：`LogFields.orderId(id)`（try-with-resources）/ `LogFields.withOrderId(id, work)`。order 的下单、提交、重新提交、成交回报、恢复（`UNKNOWN` 查询、停在 `NEW`、未完结订单轮询）、撤单，ledger 的冻结和订单结算已加。catch 块里的日志要在设置范围内，所以轮询把单个订单的处理拆成 `pollOne` 整个放进 `withOrderId`。
- 为了能按 traceId 看到一笔订单的经过，补了几行 INFO 日志（每笔订单各一行）：risk 检查通过、ledger 冻结 / 结算 / 释放冻结、order 下单结果 / Alpaca 接受 / 每条成交回报。
- Keycloak：Compose 中 `KC_LOG=console,file`、`KC_LOG_FILE=/opt/keycloak/log/keycloak.json`、`KC_LOG_FILE_OUTPUT=json`、`KC_LOG_FILE_JSON_FORMAT=ecs`，日志目录绑定挂载仓库 `logs/`（`dev.sh up core` / `up obs` 先创建），和服务日志走同一条 Alloy 管道（`service_name="keycloak"`）。没有经 Docker socket 采集容器标准输出（那等于把宿主机 Docker 的控制权交给 Alloy）。realm 文件里已经开了用户事件、管理事件（含详情）和 `jboss-logging` 监听器，运行中的 realm 确认一致；`KC_SPI_EVENTS_LISTENER__JBOSS_LOGGING__SUCCESS_LEVEL=info` 让成功事件（登录、换取令牌）以 INFO 记录（默认 DEBUG，不输出）。
- Tempo → Loki：`tracesToLogsV2` 原来按 span 的 `service.name` 只查该服务的日志流，Trace 上的按钮因此只查根 span 的服务（gateway，没有每个请求的日志），什么都查不到。改为自定义查询 `{service_name=~".+"} | trace_id="${__trace.traceId}"`（`deploy/grafana/provisioning/datasources/tempo.yml`，按钮名变为 "Related logs"），span 上的链接也查整个 Trace 在所有服务的日志。数据源 provisioning 不热加载，改后要重启 Grafana。
- 敏感信息：`scripts/log-secret-patterns.txt`（JWT、`Bearer` / `Basic` 认证头、Vault 令牌、`password=` / `client_secret` 这类键值对；正则同时适用于 `grep -E` 和 Java）。`scripts/check-log-secrets.sh [文件或目录]`（默认 `logs/`）按这些模式扫描，并查找 `.env.local` 中密钥类键（`*PASSWORD*`、`*SECRET*`、`*TOKEN*`、`*_KEY*`、`*KEY_ID*`，长度 ≥ 8）的原值，只输出文件、行号和模式或键名；发现返回 1。common-observability 的 `LogSecretPatternsTest` 读同一个模式文件（Gradle 以系统属性传入路径），检查模式能识别各类凭据样本、不误报打码值和普通日志，并在 Spring MVC、Tomcat 打开 DEBUG 时发一个带 Bearer 令牌（请求头和 `access_token` 参数）的请求，断言输出中没有凭据。

**验证结果（2026-12-10）：**
- `scripts/dev.sh up core mq obs mock` 后启动 8 个服务（`bootRun`），`logs/` 下有 8 个服务的 `<服务名>.json` 和 `keycloak.json`；Loki 的 `service_name` 有 9 个值。
- 以 admin 在浏览器下单（订单 237，BTC/USD 市价买入，alpaca-mock 成交）。Loki `{service_name=~".+"} | trace_id="487dc6c0…"` 按时间顺序查到 8 行：risk 检查通过（`user.id`）→ ledger 冻结（`order.id`、`user.id`）→ order 下单结果 → Alpaca 接受 → 成交回报 `new` / `fill` → ledger 结算 → 释放冻结。
- Grafana Explore：Loki 日志行展开后的 Tempo 链接打开该 Trace（gateway 为根，8 个服务、165 个 span）；在 Trace 上点 "Related logs" 打开 Loki，查询为上面的跨服务查询，查到同样 8 行。
- Keycloak：用户在 Grafana 登录后，`{service_name="keycloak"} | json | log_logger="org.keycloak.events" | message=~"type=\"LOGIN\".*"` 查到 `clientId="grafana"` 的 `LOGIN` 事件（INFO）；管理事件（`operationType=…`）也在。按事件类型筛选要过滤解析后的 `message`，`|=` 作用在原始 JSON 行上，引号是转义过的。事件日志里没有令牌：`token_id`、`refresh_token_id` 是令牌的 `jti`，管理事件不含 representation。
- `scripts/check-log-secrets.sh` 扫描上述 9 个文件 2,811 行：没有发现凭据。`LogSecretPatternsTest` 通过。
- `./gradlew build` 通过。

**Checklist：**
- [x] 日志与 Trace 互相跳转（Loki → Tempo、Tempo → Loki 在 Explore 中点击验证）
- [x] Keycloak 事件可查
- [x] 敏感信息扫描测试通过

---

## P8-T04 业务指标补齐

**实现要点：**
- 在 `common-observability` 中集中定义 design.md 9.3 的全部指标名与标签（`TradeMetrics`、`LedgerMetrics`、`MarketMetrics`、`AuditMetrics` 等门面），各服务改为通过门面上报。
- 测试：启动各服务后抓取 `/actuator/prometheus`，断言 9.3 表中每个指标都存在、标签集合正确、没有 userId / orderId 等高基数标签。

**实现记录（2026-12-10）：**
- 9.3 的指标在 P2–P7 都已经有了，但定义分散在各服务（`Counter.builder` / `meters.counter`），而且只在第一次发生时才出现：服务刚启动时 `order_cancel_total`、`order_recovery_total`、`alpaca_ratelimit_rejected_total`、`outbox_send_failed_total`、`md_ws_reconnect_total`、`md_orderbook_check_failed_total` 都不存在，没有浏览器连接时 `md_e2e_latency_seconds` 也不存在。
- 门面（`libs/common-observability`，包 `...observability.metrics`）：`TradeMetrics`、`LedgerMetrics`、`MarketMetrics`、`AuditMetrics`、`AccountMetrics`、`StrategyMetrics`，各自定义指标名常量、标签和说明，方法参数只有低基数的值（交易对、方向、结果码等），拿不到用户或订单 ID。各服务改为通过门面上报：
  - order 的 `OrderMetrics` 保留为适配层（`Order` 转标签、成交在事务提交后计数），内部用 `TradeMetrics`；`RecoveryServiceImpl` 的任务名取门面常量。
  - ledger：`config/MetricsConfig` 提供一个 `LedgerMetrics` bean，`PlatformGaugesJob`、`InvariantCheckServiceImpl`、`ReconcileServiceImpl` 共用（Gauge 只能注册一次）。
  - market-data：`MarketDataPublisher`、`BarBackfill`、`OrderBookPublisher`、`OrderBooks`、`OrderBookCheckJob`、`PushHub`、`PushMetrics` 改用 `MarketMetrics`（无状态，各自创建）；另有两个 9.3 之外的运维计数器 `md_publish_failed_total`、`md_orderbook_updates_ignored_total` 也放进门面。
  - audit-service：原来的 `service/impl/AuditMetrics` 删除，`config/MetricsConfig` 提供门面 bean（6 个分区）。account：`FundingServiceImpl` 用 `AccountMetrics`。strategy：`scheduler/RuntimeMetrics` 删除，`StrategyMetrics` bean（信号 + runner 指标）。
  - Prometheus 中的指标名都没变，大盘和测试不用改。
- 库里的指标（common-kafka 的 Outbox、common-leader、Alpaca starter）留在各自的库里（**用户决定，2026-12-10**）：它们本来就各在一处定义，而且 starter 也给 alpaca-probe 用，依赖 common-observability 会把 Actuator 带进命令行工具。名字和标签同样列入 `MetricCatalog`，由实测检查。
- 启动时注册为 0 的序列：撤单结果、恢复任务的固定结果、对账 / 巡检 / 开户结果（之前已有）、令牌桶拒绝（`GLOBAL` × 三种优先级 + `USER` × `ORDER`）、行情流重连原因（`connect_failed` / `closed` / `error` / `idle`，每个流）、Outbox 某 Topic 的失败计数（随送达计数一起注册）、按交易对的订单簿校验失败 / 回填 / 端到端延迟（`ticker`、`book`，market-data 建订单簿时注册，即 Leader 上）。
- `grpc_server_seconds` 原来是 summary（没有分桶，无法跨实例算 P99），9.3 要求 Histogram：`ObservabilityDefaults` 加 `management.metrics.distribution.percentiles-histogram.grpc.server=true`。
- 测试：
  - `MetricCatalog`：9.3 表的代码形式（Prometheus 名、类型、标签、上报的服务；HTTP、gRPC、Alpaca 调用这三个框架指标会带额外标签，只要求包含表中的标签），以及禁止的标签名、像 ID 的标签值（含 UUID 或 32 位十六进制，或 6 位以上的纯数字）。
  - `MetricCatalogTest`（`./gradlew build`）：用 Prometheus 注册表创建全部门面、各触发一次，抓取文本后逐项对照类型和标签，检查全部指标没有高基数标签、固定值序列在第一次事件前就存在、成交额只算 `/USD`。
  - `metricsCheck`（新的测试套件，`./gradlew :libs:common-observability:metricsCheck`，不在 `build` 里）：读 `deploy/compose/prometheus/targets/*.json` 得到各服务端口，抓取正在运行的实例，检查 9.3 每个指标都由它的某个服务导出、类型和标签正确，并检查所有服务的所有指标没有高基数标签。Prometheus 文本解析和对照规则在 test fixtures（`PrometheusText`、`MetricRules`），两个测试共用。
  - 实测时发现 Kafka 客户端和 Spring Kafka 监听器的指标带每个进程的随机 ID（`client_id`、`spring_id`、Streams 的 `process_id` / `thread_id`、监听器的 `messaging_kafka_consumer_group`；market-data 推送、strategy 每个实例一个随机消费组），值只在进程重启时变化，不是按用户或订单。这两类（`kafka_*`、`spring_kafka_*`）只检查标签名，不检查值。

**验证结果（2026-12-10）：**
- `./gradlew build` 通过（含 `MetricCatalogTest`）。
- 8 个服务重启后（market-data-2 没启动），`./gradlew :libs:common-observability:metricsCheck` 通过：9.3 的 40 个指标全部存在、类型和标签正确，所有服务的所有指标没有高基数标签。之前缺的 7 项现在启动即有：`order_cancel_total` 7 条序列、`order_recovery_total` 15 条、`alpaca_ratelimit_rejected_total` 12 条（market-data、order、ledger 各 4 条）、`outbox_send_failed_total` 5 条、`md_ws_reconnect_total` 24 条、`md_orderbook_check_failed_total` 5 条、`md_e2e_latency_seconds` 10 条；`grpc_server_seconds` 的类型是 histogram。
- 改了 bean 装配的模块的集成测试（`./gradlew :services:audit-service:integrationTest :services:account:integrationTest :services:strategy:integrationTest :services:ledger:integrationTest :libs:common-kafka:integrationTest`）：141 个测试全部通过。

**Checklist：**
- [x] 9.3 表中指标全部存在（`metricsCheck`）
- [x] 无高基数标签（测试：`MetricCatalogTest`、`metricsCheck`）

---

## P8-T05 中间件指标

**实现要点：** Compose 增加子 profile `obs-extra`：Kafka、PostgreSQL、Redis 的 exporter；Nacos 与 Keycloak 自带的指标端点加入 Prometheus 目标文件。内存紧张时可不启动 `obs-extra`。

**实现记录（2026-12-10）：**
- Compose 新 profile `obs-extra`（`scripts/dev.sh` 的 `ALL_PROFILES` 加了它）：
  - `postgres-exporter`（`quay.io/prometheuscommunity/postgres-exporter:v0.21.1`）：开了 `stat_statements`（慢查询，按耗时取前 100 条）和 `long_running_transactions`。登录角色 `metrics_exporter`（密码 `DB_PASSWORD_PG_EXPORTER`，`.env.example` 已加）由 `dev.sh` 的 `DB_ROLES` 创建，新模式 `monitor`：只读事务 + `pg_monitor` + 所在 schema（`public`）的 USAGE，不能读业务表。PostgreSQL 的 `shared_preload_libraries` 加了 `pg_stat_statements`（`up core` 时重建容器），扩展由 `dev.sh` 在 `crypto` 库中创建（`CREATE EXTENSION IF NOT EXISTS`）。
  - `redis-exporter`（`oliver006/redis_exporter:v1.99.0-alpine`）：内存、命中 / 未命中（命中率）、连接数、键数。
  - `kafka-exporter`（`danielqsj/kafka-exporter:v1.12.0`，`--kafka.version=3.9.0`）：各 Topic 分区的 offset（吞吐）、消费组积压。Kafka 本身没有 Prometheus 端点，不另加 JMX exporter（多一个 JVM）。
  - 三个镜像都支持 `linux/arm64`，各限 64 MiB，不发布端口（只有 Prometheus 读）。
- `dev.sh up ... obs-extra` 要求 `core`、`mq`、`obs` 在同一命令中给出或已经在运行，否则报错退出；单独 `up obs-extra` 时也会补建 `metrics_exporter` 角色（`core` 在它出现之前启动的情况）。
- Prometheus 新抓取任务 `middleware`（`deploy/compose/prometheus/prometheus.yml`，Compose 网络内的静态目标）：`nacos:8848/nacos/actuator/prometheus`、`keycloak:9000/metrics`（`KC_METRICS_ENABLED` 已在 P1 打开）和三个 exporter，`application` 标签分别是 `nacos`、`keycloak`、`postgres`、`redis`、`kafka`，P8-T06 的中间件大盘按它过滤。没启动 `obs-extra` 时三个 exporter 目标显示为 down。没有放进 `targets/*.json`：那里的目标走 `services` 任务（`/actuator/prometheus`，`honor_labels`），`metricsCheck` 也会读它们。
- 实现中碰到：PostgreSQL 保留 `pg_` 开头的角色名（所以叫 `metrics_exporter`）；`crypto` 库的 `public` schema 只对 `market` 开放 USAGE，exporter 调不到 `pg_stat_statements(boolean)`（报"函数不存在"），所以 `monitor` 模式要授 schema 的 USAGE。

**验证结果（2026-12-10）：**
- `scripts/dev.sh up core mq obs obs-extra` 成功，三个 exporter 健康；再单独执行 `scripts/dev.sh up obs-extra` 也成功（`core` 已在运行）。
- Prometheus `/api/v1/targets?scrapePool=middleware`：5 个目标全部 `up`。
- 抽查查询（8 个服务在运行）：`kafka_brokers` = 1，`sum(rate(kafka_topic_partition_current_offset[5m]))` ≈ 7.4 条/秒，`kafka_consumergroup_lag` 62 条序列；`pg_up` = 1，`sum(pg_stat_activity_count)` = 84，`pg_stat_statements_seconds_total` 等 5 个慢查询指标各 100 条序列；`redis_up` = 1，`redis_memory_used_bytes` ≈ 1.8 MB，`redis_keyspace_hits_total` 有速率；`nacos_monitor` 28 条序列，Nacos、Keycloak 的 `jvm_memory_used_bytes`，Keycloak 的 `http_server_requests_seconds_count`。
- 序列数：postgres 约 7,400（主要是每张表 / 超表分块的 `pg_stat_user_tables_*`，加慢查询）、kafka 4,144、keycloak 1,078、redis 965、nacos 332；Prometheus head series 共约 3.3 万。
- 内存见 `docs/verification/memory.md` P8-T05：三个 exporter 的 anon 10–15 MiB，Prometheus anon 139 MiB（上限 384 MiB）。
- `./gradlew build` 通过。

**Checklist：**
- [x] 中间件指标在 Prometheus 中可见

---

## P8-T06 全部大盘

**实现要点：** 按 design.md 9.1 完成 9 个大盘（总览、交易、平台资金、行情、服务实例、弹性伸缩、服务器 / 集群、中间件、审计），全部以 JSON 文件提交；所有大盘用 `application` 变量过滤服务，不写死服务名。审计大盘加入 Keycloak 注册与登录失败趋势（Loki 查询）。"弹性伸缩"和"服务器 / 集群"大盘的面板先建好，数据在 P9 出现。

**验证：** 逐个打开大盘截图存档到 `docs/verification/dashboards/`。

**实现记录（2026-12-10）：**
- 新增 4 个大盘：`overview.json`（Overview）、`middleware.json`（Middleware）、`autoscaling.json`（Autoscaling）、`nodes-cluster.json`（Nodes & Cluster）；已有 5 个补齐 design.md 9.1 的面板。所有大盘顶部有 "Dashboards" 下拉链接（按标签 `crypto-trading`）。
- **服务过滤**：每个大盘都有变量 `application`（取值来自该大盘的指标，不列服务名）：
  - Overview、Service Instances：`label_values(application_ready_time_seconds{job!="middleware"}, application)`（只有 Spring Boot 服务有这个指标；Nacos 也是 Spring Boot，所以排除 `middleware` 任务）。
  - Trading、Platform Funds、Market Data：原来写死 `application="order"` 等 50 处，改为 `application=~"$application"`，变量取自该大盘的业务指标（如 `trade_orders_total`、`strategy_signals_total`）。
  - Middleware：变量是组件（`nacos`、`keycloak`、`postgres`、`redis`、`kafka`），取自各组件特有的指标。
  - Autoscaling、Nodes & Cluster：取自 kube-state-metrics 的 `deployment`（P9 的 Helm Chart 让 Deployment 名等于服务名，P9 时确认）。
  - Audit：SQL 变量 `service` 改名为 `application`（值仍来自 `audit_log.service`）。
  - `scripts/check-dashboards.sh`（`./gradlew build` 的 `checkDashboards`）检查：每个大盘有 `application` 变量、查询里的 `application` 标签只和变量比较（不能写字面值）、uid 不重复。
- **Prometheus 目标文件**：`targets/services.json` 每条目标加了标签 `application`。服务自己导出的指标本来就有这个标签，但 Prometheus 生成的 `up` 只带目标标签，没有它 Overview 的 "Instances up" 查不到（P8-T07 的 `up{application="observability-probe"}` 同理）。
- **Overview**：今日下单数 / 成交笔数 / 成交额（面板时间固定为 `now/d`，即浏览器时区的今天）、注册用户数、在线用户数、WebSocket 连接数；各服务实例数、QPS、5xx 错误率、P50 / P99、gRPC 请求；当前告警（alert list，规则在 P8-T08）。
- **补的指标**（design.md 9.3 已加行）：9.1 的三个面板没有数据来源——
  - `account_users_registered`（account `job/UserGaugesJob` 每分钟 `count(user_profile)`，`AccountMetrics` 改为一个 bean：`config/MetricsConfig`）；
  - `push_ws_users_current`（market-data 本实例连接的不同用户数，各实例求和即在线用户数）；
  - `md_push_offered_total` / `md_push_sent_total{kind}`（`PushHub` 交给连接时计数、`PushMetrics.sent` 发出时计数），Market Data 的"推送合并比例" = 1 − 发出 / 交给。
- **Service Instances** 加：虚拟线程（`micrometer-java21`，common-observability 的 runtimeOnly 依赖，Spring Boot 自动注册 `VirtualThreadMetrics`：存活的虚拟线程按 mounted / queued、pinned 时间）、连接池使用率与等待数（HikariCP）、时间范围内的重启次数（`changes(process_start_time_seconds)`）、Spring 执行器线程。
- **Platform Funds** 加：手续费调整、账户重置（取自 `audit_events_total` 的 `FEE_ADJUST`、`ACCOUNT_RESET`；重置每次有开始、结束两条审计记录）。手续费"估算与实际差额"没有单独指标：差额通过对账差异体现，面板说明里写明。
- **Audit** 加：Keycloak 注册数、按错误分的登录失败数（Loki：`{service_name="keycloak"} | json | log_logger="org.keycloak.events"`，再按 `message` 中的 `type="REGISTER"` / `type="LOGIN_ERROR"` 过滤，错误用 `regexp` 取出）。
- **Middleware**：Kafka 各 Topic 写入速率、消费组积压（去掉每个进程一个的随机消费组 `<名字>-<uuid>`：它们从末尾读，进程重启后留下，Kafka 保留 7 天）、DLT 中的消息数；PostgreSQL 连接（按状态、占 `max_connections` 的比例）、事务速率、慢查询（按 queryid 的平均耗时 Top 15、按角色的查询耗时——每个服务一个数据库角色）、缓存命中率、长事务 / 死锁、库大小；Redis 内存、命中率、命令速率、客户端与键数；Nacos 配置数 / 服务数 / 实例数 / 订阅数 / 长连接、推送；Keycloak 密码校验速率；Nacos、Keycloak 的 JVM 堆与 HTTP 请求。
- **Autoscaling / Nodes & Cluster**：按 kube-state-metrics、KEDA、node-exporter、cAdvisor 的标准指标建好面板（副本数、HPA 上下限、当前 / 期望副本、驱动扩缩的指标值与阈值、KEDA scaler；节点 CPU / 内存 / 磁盘 / 网络、Pod 状态、未调度 Pod、重启、Pod CPU / 内存），Compose 下没有数据，P9 接入后验证。
- **实现中发现并处理的安全问题**：为慢查询表打开 postgres_exporter 的 `--collector.stat_statements.include_query` 后，`pg_stat_statements` 中未规范化的工具语句——`scripts/dev.sh` 执行的 `ALTER ROLE ... PASSWORD '...'`——以标签值进入了 Prometheus（`audit_app`、`grafana_audit`、`metrics_exporter` 三个本地开发密码，没有在任何大盘上显示）。处理：去掉 `include_query`（慢查询表只显示 queryid，查文本用 `SELECT query FROM pg_stat_statements WHERE queryid = ...`）；PostgreSQL 加 `pg_stat_statements.track_utility=off`（工具语句不再记录，`pg_monitor` 也就读不到）；执行 `pg_stat_statements_reset()`；用临时打开 admin API 的 Prometheus 删除这些序列的样本（`delete_series` + `clean_tombstones`）。再执行 `scripts/dev.sh up core` 后确认 `pg_stat_statements` 中没有含 `PASSWORD` 的语句、exporter 不再输出查询文本。标签值在 head 索引和 WAL 中还会留到压缩，所以按用户决定（2026-12-10）轮换了这三个密码：从 `.env.local` 删掉 `DB_PASSWORD_AUDIT_APP`、`DB_PASSWORD_GRAFANA_AUDIT`、`DB_PASSWORD_PG_EXPORTER`，`scripts/dev.sh up core obs obs-extra` 生成新值、重设角色密码并重建 Grafana 和 exporter，再重启 audit-service。经 Compose 网络连接验证：新密码能登录，旧密码 `password authentication failed`（容器内 `localhost` 连接在镜像的 `pg_hba.conf` 中是 `trust`，不能用来验证密码）；audit-service 就绪、`pg_up` = 1、Audit 大盘有数据。
- 轮换时发现 `dev.sh` 的问题：`obs-extra` 的前置检查（`docker compose ps`）在补齐 `.env.local` 之前执行，缺键时 Compose 拒绝运行，检查误报"mq 没有运行"。已改为先 `ensure_env` 再检查。

**验证结果（2026-12-10）：**
- 8 个服务在运行，逐个打开 9 个大盘截图，存在 `docs/verification/dashboards/`（Service Instances 两张）。Overview、Trading、Platform Funds、Market Data、Service Instances、Middleware、Audit 有数据；Autoscaling、Nodes & Cluster 在 Compose 下没有数据（P9）。
- Overview：今日下单 179 / 成交 93 / 成交额 $1.49K，注册用户 32，8 个服务的实例数都是 1。Middleware：5 个组件都 up，Kafka、PostgreSQL、Redis、Nacos、Keycloak 各面板有数据。Service Instances（strategy）：虚拟线程、连接池、重启次数 1（09:26 重启过）。
- Keycloak 查询用成功登录验证过：同一管道按 `type="LOGIN"` 统计 24 小时内 6 次。
- `scripts/check-dashboards.sh`：9 个文件通过；对 HEAD 中旧的 `trading.json` 运行会报出缺少变量和写死的 `application="order"`。
- `./gradlew :libs:common-observability:metricsCheck` 通过（含新的三个指标）。
- 改了装配的服务的集成测试：account 全部 28 个、market-data 推送相关 6 个（`--tests '*Push*'`）通过。
- `./gradlew build` 通过。

**Checklist：**
- [x] 9 个大盘齐全
- [x] 没有写死服务名（`checkDashboards`）
- [x] 截图已存档

---

## P8-T07 新服务自动接入（关键场景 11）

**实现要点：** 在 `tools/observability-probe` 建一个只依赖 `common-observability` 的空服务；把它加入 Prometheus 目标文件并启动；脚本 `scripts/check-observability.sh` 验证：Prometheus 中 `up{application="observability-probe"} == 1`，"服务实例"大盘的服务变量中出现它，Tempo 中有它的 span，Loki 中有它的日志。

**实现记录（2026-12-10）：**
- `tools/observability-probe`（端口 8090，docs/plan.md §4）：依赖只有 `libs:common-observability` 和 `spring-boot-starter-webmvc`（Actuator 需要 HTTP），一个 `GET /ping?delayMs=` 端点，产生一个服务端 span 和一行日志；没有任何可观测性代码或配置，只有一处例外：服务的 OTLP 地址来自 Nacos `common.yaml`，probe 不连 Nacos，所以在自己的 `application.yml` 写同一个地址（`OTEL_TRACES_ENDPOINT` 可覆盖）。有 `ArchitectureTest` 和一个 `@WebMvcTest`。
- `targets/services.json` 加一条 `host.docker.internal:8090`（标签 `application: observability-probe`，P8-T06 起每条目标都带这个标签，`up` 才有服务名）。
- `scripts/check-observability.sh [application] [port]`（默认 observability-probe 8090）：先确认服务就绪，发 2 个慢请求（1.2 秒，Collector 的尾部采样对 > 1 秒的 Trace 全部保留，保证 Tempo 中一定有）和 3 个快请求，然后每项最多等 `TIMEOUT`（默认 120 秒）：
  1. Prometheus `up{application="..."} == 1`；
  2. Grafana：读 `service-instances.json` 中变量 `application` 的查询（`label_values(<选择器>, application)`），经 Grafana 的 Prometheus 数据源代理求值（Basic 认证 `grafana-admin`，密码取 `.env.local` 的 `GRAFANA_ADMIN_PASSWORD`），结果包含该服务；
  3. Tempo TraceQL `{resource.service.name="..."}` 有 Trace；
  4. Loki `{service_name="..."}` 有日志（`bootRun` 的 `dev` profile 写 `logs/<服务名>.json`，Alloy 采集）。
  任何一项失败退出码为 1。`PROMETHEUS_URL` / `GRAFANA_URL` / `TEMPO_URL` / `LOKI_URL` 可覆盖地址（P9 端口转发用）。
- P9 对应（`docs/plans/P9-cloud-native.md`）：P9-T04 库 Chart 的 ServiceMonitor 取代目标文件，并用 relabeling 给目标加 `application`（= `app.kubernetes.io/name` = 服务名），probe 也用库 Chart 部署；P9-T07 在 k3d 中用同一脚本复验场景 11（加了 checklist 项），并列出两处 Compose 假设（Loki 的 `service_name` 来源、大盘变量排除的 `middleware` 任务名）。

**验证结果（2026-12-10）：**
- probe 没启动时脚本报错退出（exit 1，提示启动命令）。
- `./gradlew :tools:observability-probe:bootRun` 后 `scripts/check-observability.sh`：4 项全部 PASS，用时 33 秒，exit 0；再跑一次同样通过。
- 反向验证：`TIMEOUT=10 scripts/check-observability.sh no-such-service 8090`（服务名不存在，请求照样发给 probe）4 项全部 FAIL，exit 1。
- probe 运行时 `./gradlew :libs:common-observability:metricsCheck` 通过（抓到 9 个服务，probe 的指标没有高基数标签）。
- `./gradlew build` 通过（含 probe 的测试、ArchUnit）。

**Checklist：**
- [x] 场景 11 脚本通过
- [x] k3d 阶段的自动发现方式已在 P9 计划中对应

---

## P8-T08 告警

**实现要点：**
- **开始前询问用户告警通知发到哪里**（design.md 未规定，例如只在 Grafana 中查看、邮件、Slack 或其他）；按用户的选择配置联系点。
- 按 design.md 9.4 用文件定义全部告警规则（Grafana Alerting provisioning）。
- 逐条演练：停止 market-data（行情中断）、mock 注入下单超时（订单卡住）、篡改审计记录（审计链断裂）、把 PLATFORM 余额调低（资金池不足）等，确认告警触发与恢复。

**实现记录（2026-12-10）：**
- 通知渠道（用户决定）：只在 Grafana 中查看（Alerting → Alert rules、Overview 大盘的 "Current alerts" 面板），不配置联系点。
- 规则文件 `deploy/grafana/provisioning/alerting/alerts.yml`（Grafana 文件 provisioning，界面里只读；改了要重启 Grafana），文件夹 `Crypto Trading`，4 个组（market-data、trading、funds、platform），每 1 分钟求值。每条规则：A = PromQL 即时查询，B = A 的最后值，C = B 上的阈值（条件）；标签 `severity`（critical / warning），注释 `summary` / `description`（带当前值和标签），`__dashboardUid__` + `__panelId__` 指向对应大盘面板（Grafana 要求两者同时有）。没有数据时一律为正常（OK），只有"行情中断"在没有数据时也触发（查询带 `or vector(0)`）。
- 9.4 的 12 条告警对应 13 条规则（下单 SLO 拆成快、慢两条燃烧率）：

| 规则 | 查询 / 条件 | 持续 |
| --- | --- | --- |
| Market data outage | `sum(increase(md_messages_total[2m])) or vector(0)` < 1 | 0 |
| Market data latency | `md_e2e_latency_seconds` P99（5 分钟速率）> 2 秒 | 5m |
| Orders stuck in UNKNOWN | `max(order_unknown_current)` > 0 | 5m |
| Order SLO fast burn | `POST /api/orders`（order）5xx 比例 / 0.005，1 小时和 5 分钟都 > 14.4 | 2m |
| Order SLO slow burn | 同上，6 小时和 30 分钟都 > 6 | 15m |
| Reconciliation difference | `max(ledger_reconcile_diff_current)` > 0 | 0 |
| Ledger invariant broken | `max by (invariant) (ledger_invariant_violations)` > 0 | 0 |
| Platform funds low | `max(platform_openings_left)` < 10（等价于 USD 可用 < 10 × 开户金额，规则不重复写开户金额） | 1m |
| Account opening without funds | `increase(account_provision_total{result="insufficient_platform_funds"}[5m])` > 0 | 0 |
| Outbox stuck | `max by (application, table) (outbox_stuck_current)` > 0 | 0 |
| Kafka consumer lag | `sum by (consumergroup) (kafka_consumergroup_lag)`（去掉以随机 UUID 结尾的组）> 10000 | 5m |
| Audit chain broken | `max by (partition) (audit_chain_broken)` > 0 | 0 |
| Scaled to maximum | HPA 当前副本数 ≥ 最大副本数（kube-state-metrics） | 10m |

- 两处偏离 design.md 9.4 的地方由用户决定：
  - 行情中断不只看成交：alpaca-mock 的录制在 10 分钟里有一段 159 秒没有成交（真实行情的冷门时段也会这样），只看 `md.trades` 每 10 分钟误报一次；改为 Leader 发出的任何行情消息（成交、报价、订单簿、K 线）2 分钟内为 0。design.md 9.4 已改。
  - 行情延迟：alpaca-mock 回放时把时间戳平移整数分钟，消息的 `t` 比当前时间早 0 到 59 秒，所以对着 mock 的 P99 一直在 28 到 30 秒，告警会一直触发。改了 mock：新属性 `mock.replay.align-start`（默认 true），每一轮开始前最多等 1 分钟，等到平移后的时间等于当前时间再发（`ReplayServiceImpl.Shift`，单元测试 `ReplayShiftTest`）；`ReplayEndToEndTest` 和 market-data 的 `LeaderFailoverIntegrationTest` 设为 false（立即开始，不改变它们的时长）。修改后 P99 0.77 秒、P50 0.17（ticker）/ 0.32 秒（订单簿，含推送合并的 250 / 500 ms）。
- 规则设计上的取舍：
  - 消费积压去掉以随机 UUID 结尾的组（market-data 推送、strategy 运行时每个实例一个、从末尾读），停掉的实例留下的组会一直有积压；不按"有成员"过滤，因为停掉的消费服务也没有成员，而这正是要报的情况。
  - 资金池不足持续 1 分钟：ledger 启动后到 `PlatformGaugesJob` 第一次刷新（30 秒）之间 `platform_openings_left` 是 0，演练时 ledger 重启触发过一次误报。
- "Outbox stuck"要有面板可指：服务实例大盘加了一行 "Outbox"（stuck 和 pending / 最老消息年龄两个面板）。

**演练结果（2026-12-10，UTC，时间是 Grafana 规则状态变化，告警状态监视脚本每 10 秒取一次）：**

| 告警 | 怎么触发 | 触发 | 怎么恢复 | 恢复 |
| --- | --- | --- | --- | --- |
| Market data outage | 01:16:16 停掉 market-data | 01:18:45 | 01:22 重启 market-data | 01:23:36 |
| Kafka consumer lag | 01:16:34 新建消费组 `alert-drill`，把 `md.quotes` 的偏移设为末尾 − 3000（积压 15361） | 01:22:16（pending 01:17:24） | 01:24:27 删除该组 | 01:26:19 之前 |
| Ledger invariant broken | 01:22:24 把一个用户的 USD `available` 加 0.001（不经过分录），巡检的 cron 临时改为每分钟（环境变量 `LEDGER_INVARIANTCHECK_CRON`） | 01:23:06，实例 `invariant="3"` | 01:24:27 减回 0.001 | 01:26:19 之前 |
| Audit chain broken | 01:22:24 以超级用户 + `session_replication_role = replica` 把分区 0 第 8 条记录的 `result` 改为 `FAILURE`，链校验 cron 临时改为每分钟（`AUDIT_CHAINCHECK_CRON`） | 01:24:17，实例 `partition="0"`；日志 "partition 0 is BROKEN at seq 8: content does not match its hash" | 01:24:27 改回 | 01:25:15 校验通过，01:26:19 之前恢复 |
| Outbox stuck | 01:27:54 往 ledger 的 `outbox` 插入一条无法编码的消息（类型不存在，`attempts = 9`） | 01:29:19（第 10 次失败，`ledger: 1 stuck message(s) in outbox`） | 01:29:22 删除这一行 | 01:30:18 |
| Platform funds low（误报） | 无意中触发：ledger 重启后 30 秒内 gauge 为 0 | 01:17:14 | 01:18:14 gauge 刷新 | 之后规则改为持续 1 分钟 |
| Reconciliation difference | 已有的 3 笔差异（2026-12-08 起一直未处理：BTC 0.486、ETH 5、USD 626；alpaca-mock 的账户在内存里，每次重启都回到同一个初始状态，所以差额不变）。03:47 管理页"立即对账"刷新为当前值（USD 657.57、BTC 0.4858、ETH 5） | 03:47:38 | 管理员确认 3 笔差异（用户同意），再对账一次结果为一致 | 03:49:16 之前 |
| Order SLO fast burn | 03:50:48 给 `"order".orders` 加一个 BEFORE INSERT 触发器直接报错，`POST /api/orders` 返回 500：8 次失败、2 次成功 | 03:53:59（pending 03:51:57） | 03:51:32 删除触发器和函数（没有留下订单） | 03:56:54 |
| Order SLO slow burn | 同上 | 04:06:55（pending 03:51:57，持续 15 分钟） | 同上，30 分钟窗口移出失败请求 | 04:22:02 |
| Market data latency | 03:49:26 起 8 分钟，market-data 每 4 秒 `SIGSTOP` 3 秒（交易页开着）；之前 P99 0.71 秒 | 03:55:30，P99 约 3.7 秒 | 03:57:29 结束冻结 | 04:02:37（5 分钟速率窗口） |
| Orders stuck in UNKNOWN | mock 故障 `delay_ms: 8000`（超过下单 5 秒、查询 3 秒超时）+ `drop_rate: 1`，然后在交易页下一笔市价买单（订单 488，03:50:23 变 UNKNOWN）。只有 `delay_ms` 时订单 485 照样经成交回报流变成 FILLED，不会卡住 | 03:56:00（共 5 笔 UNKNOWN，其余 4 笔是运行中策略的订单） | 03:56:09 清除故障 | 03:57:04，5 笔都由恢复任务补成 FILLED |
| Platform funds low | 04:03 在"业务配置"页把 `ledger.provision.amount` 改为 100000（`platform_openings_left` 变 0） | 04:05:14 | 04:14 改回 1000（可开户 68） | 04:15:28 之前 |
| Account opening without funds | 开户金额 100000 期间用户注册新账号 packy，开户结果 `insufficient_platform_funds`，状态 `INSUFFICIENT_PLATFORM_FUNDS` | 04:11:54 | 管理员给 packy 补发 1000 USD（变为 `FUNDED`） | 04:15:28 之前 |
| Scaled to maximum | 本地没有 kube-state-metrics，规则始终无数据（正常）；演练放到 P9-T09（已加进其 checklist） | | | |

- 清理：删除了 P3 时 `@KafkaListener` 的 `id` 被当作消费组留下的两个旧组 `bar-store-1m`、`bar-store-agg`（用户同意；没有成员，积压 1.7 万 / 5 万，会一直触发消费积压告警）。
- 新发现的对账差异：04:00 的整点对账报 USD 0.0155（超过 0.01 容差），来自手续费估算与 Alpaca 的差异（design.md 5.4.5 第 2 步的每日调整还没做）。按用户决定先不确认，作为提醒；每日手续费调整补为 P8-T09。
- 03:41 本机重启，Docker 里的容器全部退出（255），服务和 web 开发服务器都停了。`scripts/dev.sh up core mq obs obs-extra mock` 时 kafka-exporter 比 Kafka 先启动、连接失败退出，`dev.sh` 因此在初始化步骤之前停下；再执行一次就好（幂等）。mock 再次回到初始账户。

**Checklist：**
- [x] 通知渠道已由用户决定
- [x] 每条告警都演练过并记录结果（"Scaled to maximum" 只能在 P9-T09 演练，已加进那里的 checklist）

---

## P8-T09 每日手续费调整

**背景：** design.md 5.4.5 规定手续费"先估后调"，第 1 步（成交时按估算费率记 `FEE`）在 P5-T05 实现，第 2 步（每日按 Alpaca 的实际手续费修正）一直没有任务，`LedgerService.adjustFee` 只有测试调用。估算和 Alpaca 不一致的部分（例如卖单的 USD 手续费取整方式，P5-T12 未观察到）会累积成对账差异：P8-T08 演练时整点对账报了一笔 0.0155 USD 的差异（超过 0.01 的容差）。用户决定在这里补上（2026-12-10）。

**实现要点：**
- ledger `job/FeeAdjustJob`：每日一次（Spring cron `ledger.fee-adjust.cron`，UTC，写进 Nacos `ledger.yaml`），ShedLock，调用 Alpaca 前申请 `BACKGROUND` 令牌，经 `AlpacaTradingApi` 分页拉取前一个 UTC 日的 `CFEE` 活动（mock 也提供）。
- 匹配（design.md 5.4.5 第 2 步）：`CFEE` 活动带的是 Alpaca 订单 ID，要对应到平台订单和用户。先确认 ledger 现有的数据够不够（`OrderEvent` 有 `alpacaOrderId`，ledger 目前是否保存还要看）；需要新增表或字段、或者要调用 order 的内部接口时，先停下来问用户。能匹配的：按订单、资产比较实际手续费之和与 ledger 已记的 `FEE` 之和，差额经 `adjustFee` 记该用户的 `FEE_ADJUST`（多收为退还）；匹配不到的差额记 PLATFORM。
- 幂等：每条活动只处理一次（按活动 ID 去重，表结构写进 ledger 的 Flyway）；同一天重跑不重复记账；任务失败只记日志和对账可见的状态，下次运行补上。
- 审计：`FEE_ADJUST`（资源类型 `BALANCE`，design.md 5.9.1 已列出），放在 `service.impl` 的单独 bean 上（切面只对代理调用生效）。
- 指标：如需新的指标（例如调整结果计数），先改 design.md 9.3，再加到 `LedgerMetrics` 和 `MetricCatalog`。
- 文档：design.md 5.4.5 的实现说明、CLAUDE.md 的 ledger 一节。

**验证：**
- 单元测试：匹配和差额计算（多笔成交、部分匹配、无法匹配、实际少于估算、实际为 0）。
- 集成测试（`LedgerTestInfrastructure` + alpaca-mock 或 WireMock 的活动样例）：调整后用户余额与 Alpaca 手续费一致，重跑不重复，`assertConsistent` 成立。
- 对着 alpaca-mock：下几笔买单、卖单后执行任务，再手动对账（`POST /api/admin/reconcile/run`），不再因手续费出现差异；P8-T08 留下的那笔 0.0155 USD 差异按此处理或说明原因。

**停止条件：** Alpaca（或 mock）的 `CFEE` 活动无法可靠地对应到订单；需要改 order 的事件或接口；实测发现手续费规则与 design.md 5.4.5 不符。

**实现记录（2026-12-10）：**
- 停止条件触发过一次：Alpaca 文档的 `CFEE` 示例和 alpaca-mock 都没有订单 ID，无法按订单匹配。用户选方案 A：**按 UTC 日 + 资产比较，差额全部记 PLATFORM**（design.md 5.4.5 "无法匹配的差额记入 PLATFORM"），用户余额不动。备选的按比例分摊给用户（B）、用 `FILL` 活动自算手续费（C）未采用。
- 代码：`job/FeeAdjustJob`（`system:ledger-fee-adjust`）→ `service/impl/FeeAdjustServiceImpl`（ShedLock `fee-adjust`）；`client/AlpacaAccountClient.cryptoFees`（`BACKGROUND` 令牌、分页，查询范围前后各多一天，再按活动的 `date` 过滤）；纯计算 `model/FeeAdjustments`；`LedgerEntryMapper.platformFees`。没有新表：幂等靠"ledger 当天净手续费 = `FEE` + 已记的 `FEE_DAY:<日期>` 调整"，重跑只记剩余差额。审计复用 `LedgerServiceImpl.adjustFee` 上已有的 `@Audited`（`FEE_ADJUST`，资源 `BALANCE:0`）。没有新增指标。
- 参数 `ledger.fee-adjust.*`：`cron`（默认 `0 30 0 * * *`，启动时读取）、`lag-days`（默认 1；`application-mock.yml` 为 0）、`lookback-days`（3）、`start-date`。Nacos 初始文件 `deploy/nacos/dev/ledger.yaml` 已加（只影响新环境；已有环境用代码默认值）。
- 测试：`FeeAdjustmentsTest`（7 个）、`AlpacaCryptoFeesTest`（4 个：买 / 卖的资产、带斜杠与不带斜杠、日期过滤、分页）、`FeeAdjustIntegrationTest`（5 个：多收退回 PLATFORM 一次且审计、迟到活动只补剩余、Alpaca 未入账时等待、`start-date`、回看窗口）。
- 对着 alpaca-mock 实测（04:36–04:40 UTC）发现一个设计错误：第一版的 `start` 是时刻（03:48:06，上次确认对账差异的时间），只过滤了 ledger 一侧；`CFEE` 只有日期，mock 在 03:41:38（重启）到 03:48:06 之间的手续费（BTC 0.000001660195、USD 0.0746303）也被计入，于是 04:38:00 那次运行给 PLATFORM 多扣了这两笔（记了 BTC −0.0000016489、USD −0.0201689 的 `FEE_ADJUST`；正确值应是 USD 约 +0.0545、BTC 约 +0.0000000113，即 ledger 的 USD 手续费按分向上取整多收的部分）。对账 #88 因此报 USD 0.0746、BTC 0.00000166 的差异，正好等于这两笔。修正：改为 `start-date`（整天），两边都只比较整天。错误的两笔分录无法撤销（`ledger_entry` 只追加），由管理员确认对账差异抵消：04:43 确认 #7（BTC 0.00000166）和 #6（USD 0.0746，其中也含 03:48 以来 USD 手续费按分取整多收、不再调整的部分），用户同意；04:44 的对账 #90 结果为一致。
- 2026-12-10 这一天无法再实测：mock 重启时丢了当天 00:00–03:41 的活动，所以开发环境要 `start-date: 2026-12-11`（04:43 经"业务配置"页写进 Nacos `ledger.yaml`，用户同意）。"对账不再因手续费出现差异"原计划用 12-11 的数据实测，用户决定不做。

**Checklist：**
- [x] 每日任务上线，重跑幂等
- [x] 能匹配的差额记 `FEE_ADJUST`，不能匹配的记 PLATFORM（`CFEE` 没有订单 ID，全部记 PLATFORM，用户决定）
- [x] 对账不再因手续费出现差异（集成测试覆盖；用户决定不再用 2026-12-11 的数据实测，2026-12-10）

---

## P8-T10 诊断工具文档

**实现要点：** `docs/operations/diagnostics.md`：Arthas 的常用命令（`watch`、`trace`、`thread`）与在本地 / k3d Pod 中的使用方法；JFR 录制与分析虚拟线程 pinning 的方法；以"订单卡在 SUBMITTING"为例演示一次排查。

**实现记录（2026-12-10）：**
- `docs/operations/diagnostics.md`；`scripts/arthas.sh`（用户决定由脚本下载 Arthas 4.3.6：Maven Central，校验 SHA-1，解压到 `~/.arthas`，用目标进程自己的 java 运行）。
- 实测：Arthas 在 JDK 25 上连 order 正常（`version`、`thread`、`trace`、`watch`、`stack`、`stop`）。发现服务的 `@Scheduled` 任务跑在虚拟线程上，Arthas `thread` 看不到，文档改用 `jcmd Thread.dump_to_file` 和插桩类命令。
- JFR：order、strategy 各录 60 秒，market-data、strategy 各录 10 分钟（阈值 1 ms），都没有 pinning；指标显示 market-data 4 次、strategy 3 次、ledger 1 次，均在启动阶段。分析方法用最小例子（`<clinit>` 中阻塞）演示，同时确认 JDK 25 中 `synchronized` 里阻塞不再 pinning。
- "订单卡在 SUBMITTING"：alpaca-mock `delay_ms: 4000` + 交易页市价单（订单 580），依次用数据库、Loki、Tempo、Arthas、`jcmd` 定位到 `POST /v2/orders`，结果写进文档。
- k3d Pod 中的用法（服务镜像是 JRE，用 `kubectl debug` 临时 JDK 容器）还不能实测，加进 P9-T07 的 checklist。

**Checklist：**
- [x] 文档中的示例实际执行过（k3d 部分在 P9-T07）

---

## P8-T11 每日 E2E 工作流

**实现要点：** `.github/workflows/e2e.yml`：每日定时 + 手动触发；在 GitHub 运行器上用 Compose 启动全部中间件、mock 与服务，运行 Playwright 全部用例；失败时上传截图、录像和服务日志。

**实现记录（2026-12-10）：**
- 用户决定：服务不进 Compose（镜像在 P9-T01 才有），中间件和 alpaca-mock 用 `scripts/dev.sh up core mq mock`，8 个服务用新脚本 `scripts/e2e-stack.sh` 以 bootJar 进程运行（环境同 `bootRun`：`.env.local`、profile `dev`、`-Xmx256m`、SerialGC；按 ledger → account → market-data → risk → order → audit-service → strategy → gateway 逐个等就绪）。仓库公开，标准运行器 4 CPU / 16 GB。design.md 10.2 的模式 B 已加注。
- `.github/workflows/e2e.yml`：每天 18:00 UTC + 手动触发；`.env.local` 只写假的 Alpaca Key，其余由 `dev.sh` 生成随机值；失败时上传 `web/test-results/`、Playwright 报告、`logs/`（服务 JSON 日志、控制台、容器日志），上传前跑 `scripts/check-log-secrets.sh`。Action 的 SHA 与 ci.yml 相同。
- alpaca-mock 镜像原来固定为 arm64，GitHub 运行器是 amd64：`crypto-trading.container-image` 改为按本机架构构建（`jibDockerBuild` 只进本地 Docker）；推送多架构镜像仍在 P9-T01。
- 本机演练：停掉 bootRun 的 8 个服务后 `scripts/e2e-stack.sh up` 67 秒全部就绪，`pnpm -C web e2e` 6 个用例全部通过（57.5 秒），`check-log-secrets.sh logs` 无发现。用户推送后在 GitHub Actions 手动触发一次，通过（2026-12-10，用户确认）。

**Checklist：**
- [x] 工作流文件通过 `actionlint`
- [x] 用户推送后手动触发一次并通过（由用户确认）

---

## P8 阶段验收

- [x] 一次下单能从指标追到 Trace 再追到日志
- [x] 9 个大盘齐全
- [x] 场景 11 通过
- [x] 告警全部演练过（"Scaled to maximum" 依赖 kube-state-metrics，在 P9-T09 演练）
- [x] 每日手续费调整上线（P8-T09）
- [x] 每日 E2E 工作流已提交（用户推送后手动触发一次并通过）

**验收记录（2026-12-10，UTC）：** 环境 `OTEL_SAMPLING_PERCENTAGE=100 scripts/dev.sh up core mq obs obs-extra mock` + `scripts/e2e-stack.sh up`。
- 指标 → Trace → 日志：`trading.spec.ts` 下了一笔市价单（订单 665）。Prometheus `order_submit_latency_seconds_bucket` 的 Exemplar 带 `trace_id=c751e467c9fedef670559aef6c65553f`；Tempo 中这个 Trace 有 8 个服务、183 个 span（gateway `HTTP POST` 427 ms，risk `Check` 203 ms）；Loki 中 `| trace_id="..."` 查到 ledger 的"665 冻结 / 结算 / 解冻"、risk 的风控通过等日志。
- 大盘：Grafana 中 9 个 uid 都已加载。按"全部服务"求值，有数据的面板：overview 11/12、trading 13/17、market-data 17/17、service-instances 24/24、middleware 20/22、platform-funds 14/16、audit 的 Loki 面板有数据（SQL 面板没有统计）。空面板的原因：5xx、DLT、消费积压、手续费调整和重置在这段时间里没有发生；trading 的 Orders / Fills / Volume 是 10 分钟窗口内的新序列（见下）；autoscaling、nodes-cluster 在 P9 才有数据。
- 场景 11：`scripts/check-observability.sh` 4 项全部 PASS（Prometheus、Grafana 变量、Tempo、Loki）。
- 告警：13 条规则中 12 条已在 P8-T08 演练（见上文的表），健康状态都是 ok；验收时只有 "Reconciliation difference" 在触发，原因是 alpaca-mock 随环境重启后回到了初始账户（已知，CLAUDE.md）。
- 验收中修复：kafka-exporter 在 Kafka 还不接受连接时启动，直接退出（exit 255）。Compose 改为 `depends_on: kafka (service_healthy)` + `restart: on-failure`。
- 验收中修复（用户同意）：订单、成交计数器按 symbol / side / type / source 在第一次发生时才创建，序列出现时值已经是 1，Prometheus 的 `increase()` 看不到第一次增加，服务每次重启后每个标签组合少算一笔（交易大盘 Orders / Fills / Volume）。order 新增 `OrderSeriesRegistration`：就绪时用 `OrderMapper.selectMetricLabels()` 查出库中出现过的组合，经 `TradeMetrics.register` 注册为 0。没有按 `md:assets` 的 36 个交易对全部注册（三个计数器约 1300 条序列）；只有全新组合的第一笔仍会少算，一个组合只发生一次。实测：重启 order 后 8 个组合以 0 出现，下单后 `increase(trade_orders_total[3m])` 市价、限价各约 1（修复前是 0）。
- 验收中修复：`scripts/e2e-stack.sh up` 会重新构建 boot jar，直接覆盖正在运行的服务的 jar，这些进程之后加载新类失败（account 的 `NoClassDefFoundError`，没加载过的接口一直不返回，health 却正常），Playwright 的启动检查因此挂住。现在每个服务从 `build/e2e-stack/<服务>.jar` 的副本启动；实测运行中 `--rerun` 重建 account 的 jar 后接口照常响应。
