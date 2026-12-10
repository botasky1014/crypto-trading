# P5 交易主链路

**目标：** 实现下单前风控、订单状态机、下单 Saga、成交回报处理、成交入账、UNKNOWN 恢复和撤单，并在前端完成下单。

**前置条件：** P4 完成。

**阶段结束时能看到：**
- 浏览器交易页下市价单或限价单，几秒内看到订单状态变化、成交明细和余额变化；
- 当前委托可撤单；订单历史页可筛选查询；
- mock 注入超时、重复、乱序回报后，订单状态与余额仍然正确；
- Grafana"交易"大盘 v0 显示下单数、成交笔数、成交额、拒单原因。

**需要的 Compose profile：** `core`、`mq`、`obs`、`mock`

---

## P5-T01 risk 服务（gRPC）

**目标：** 下单前风控校验服务。

**实现要点：**
- `libs/risk-proto`：按 design.md 5.5 定义 `RiskService.Check`；`com.google.protobuf` 插件生成代码。
- `services/risk`：Spring gRPC 服务端（9095），HTTP 8084 仅用于 Actuator。
- 规则 R01–R05 按 design.md 5.5 实现，阈值来自 Nacos `risk.yaml`（R04 ±10%、R05 每分钟 30 次）。R04 读 Redis `md:last:{symbol}`；R01 / R02 读资产元数据（Caffeine + Redis）；R05 用 Redis 滑动窗口计数。
- R06、R07 依赖持仓读模型，本阶段**实现为关闭状态**（配置开关），P7-T02 打开。
- `source = RESET` 只执行 R01–R03。
- 截止时间（deadline）从调用方传播。

**验证：**
```bash
./gradlew :services:risk:test
grpcurl -plaintext -d '{"user_id":"1","symbol":"BTC/USD","side":"BUY","type":"LIMIT","qty":"0.00001","limit_price":"1","tif":"GTC","source":"MANUAL"}' localhost:9095 crypto.risk.RiskService/Check
```
预期：数量低于最小下单量 → R02 拒绝；价格偏离超过 10% → R04 拒绝。

**Checklist：**
- [x] 每条规则有通过与拒绝两个测试
- [x] 规则参数修改后无需重启即生效
- [x] R06 / R07 开关默认关闭

**完成说明（2026-12-07）：**
- 用户决定：
  1. 交易对规则由 market-data 写一份完整的 Redis Hash `md:assets`（同步后写入、每 5 分钟重写），risk 读它（Caffeine 缓存，`md:assets:invalidate` 时清除），不新增 Keycloak client。
  2. 没有最新成交价时用订单簿（买单取卖一、卖单取买一）作参考价；连订单簿也没有时，限价单跳过 R04，市价单被 R04 以 `NO_REFERENCE_PRICE` 拒绝。
  3. R08 不在本任务实现，随 P5-T03 的下单 Saga 确定挂单价格来源后实现（见 P5-T03 的补充）。
- 构建：新增约定插件 `crypto-trading.grpc-proto`（`com.google.protobuf` 0.10.1；protoc 4.36.2、`protoc-gen-grpc-java` 1.84.1，与 Spring Boot 4.1.3 管理的运行时版本一致，生成代码不经过 Error Prone / NullAway）。`libs/risk-proto` 的 Java 包是 `com.cryptotrading.api.risk`（与 `libs/ledger-api` 的约定一致，也避免落在 risk 服务的 ArchUnit 范围里）。
- 服务：`services/risk`（`spring-boot-starter-grpc-server`，gRPC 9095，HTTP 8084 只有 Actuator）。`controller/RiskGrpcController` → `service/RiskCheckService`；规则说明见 design.md 5.5 的"实现（P5-T01）"。非法请求返回 `INVALID_ARGUMENT`，Redis 出错返回 `UNAVAILABLE`，deadline 在每条规则前检查。R06 / R07 的数据接口 `PortfolioService` 暂时是空实现，P7-T02 替换。
- 计划中的 grpcurl 例子 `"user_id":1` 会被 grpcurl 拒绝（proto 里是 string，与 design.md 一致），已改成 `"1"`。
- 测试：单元测试 39 个（每条规则的通过 / 拒绝、RESET 只查 R01–R03、deadline、请求解析、滑动窗口、ArchUnit）；集成测试 `RiskGrpcIntegrationTest` 10 个（Testcontainers Redis + 真实 gRPC 端口：计划中的两个例子、订单簿参考价、第 31 单被 R05 拒绝、失效广播、`EnvironmentChangeEvent` 后参数生效、`INVALID_ARGUMENT`、`UNAVAILABLE`）。market-data 的 `AssetsIntegrationTest` 加了 `md:assets` 的测试。
- 联调（alpaca-mock 行情）：market-data 写入 36 个交易对；grpcurl 调用：计划例子 → R02（数量低于最小下单量 0.000022899）；限价比最新价低 20% → R04；正常限价单通过；DOGE 没有成交价，按金额市价买入用订单簿参考价通过；未知交易对 → R01；22.5 万 USD → R03；同一用户第 31 次 → R05；`qty: "x"` → `InvalidArgument`。在 Nacos 把 `max-price-deviation` 改成 0.25 后，同一笔 20% 偏离的订单约 1 秒内变为通过，改回后再次被 R04 拒绝，没有重启。Prometheus 目标 `host.docker.internal:8084` 为 up，gRPC 健康检查 `SERVING`。

---

## P5-T02 order 服务骨架与状态机

**目标：** 建立 order 服务和订单状态机。

**实现要点：**
- `services/order`，标准目录结构，服务特有目录 `statemachine/`。端口 8083。
- Flyway：`orders`（含 `client_order_id` 唯一、`source`、`type`、`side`、`tif`、`qty`、`notional`、`limit_price`、`status`、`filled_qty`、`avg_fill_price`、`version`）、`order_fill`、`order_idempotency`、`INT_LOCK`、`leader_epoch`、`outbox`、`audit_outbox`、`consumed_event`、`shedlock`。
- 状态机按 design.md 5.3.1：状态枚举带 `rank`；转换表集中定义；`transition(from, event)` 返回新状态或拒绝。只允许市价、限价；有效期只允许 GTC、IOC。
- 状态更新语句：`WHERE id=? AND version=? AND rank(status) < ?`。

**验证：** 参数化测试覆盖转换表中每一个合法转换和全部非法转换。

**Checklist：**
- [x] 转换表与 design.md 图一致
- [x] 非法转换全部被拒绝
- [x] 只能向前推进（测试）

**完成说明（2026-12-07）：**
- 用户决定：design.md 图中的 `UNKNOWN → SUBMITTING`（后退）和 `PARTIALLY_FILLED → PARTIALLY_FILLED`（同 rank）不满足"rank 递增"，作为两个带专门保护的例外：前者要求当前状态正好是 `UNKNOWN`，后者状态不变、要求累计成交量变大。design.md 5.3.1 已补充。
- `services/order`（8083）：`statemachine/`（`OrderStatus` 带 rank、`OrderEvent`、`Transition`、`TransitionGuard`、`OrderStateMachine.TRANSITIONS` 集中定义 19 条转换，`transition(from, event)` 返回转换或抛 `IllegalTransitionException`）；`OrderMapper.transition` 是带保护的更新语句；`OrderStatusService.apply` 是唯一改状态的入口。本任务只有骨架，没有接口；依赖 common-web / common-mybatis / common-observability、Nacos、Flyway，Vault、Kafka、Leader、risk、ledger 在后续任务加入。
- Flyway `V1__orders.sql`：`orders`（另加 `user_id`、`symbol`、`alpaca_order_id`、`reject_reason` 和生成列 `status_rank`；CHECK 限制类型、有效期、状态，`qty` / `notional` 正好一个，限价单必须有正的限价，市价单不能有）、`order_fill`（`execution_id` 唯一）、`order_idempotency`（主键 `(user_id, idempotency_key)`，记录首次的 `order_id`），以及 `INT_LOCK`、`leader_epoch`、`outbox`、`audit_outbox`、`consumed_event`、`shedlock`（从片段和 ledger 复制）。schema 名 `order` 是保留字，JDBC 驱动和 Flyway 会自己加引号，配置里直接写 `order`。
- 测试：单元测试 178 个，其中参数化测试覆盖 19 条合法转换和全部 125 个非法的（状态, 事件）组合，另外检查转换表与图中的边逐条一致（测试里独立写了一份图的边）、`FORWARD` 转换都是 rank 增大、两个例外只出现在指定的边上、终态没有出边。`OrderMapperTest`（Testcontainers PostgreSQL）12 个：生成列的 rank 与枚举一致；过期、重复、版本冲突的更新都不生效；`RESUBMIT` 只对仍是 `UNKNOWN` 的订单生效；部分成交只在累计量变大时生效；`filled_qty` 不会减少；非法的类型、有效期、状态、数量组合被 CHECK 拒绝（测试发现"限价单限价为空"一开始没有被拒绝：CHECK 结果是 NULL 时视为通过，已加 `IS NOT NULL`）。
- 联调：在开发库启动 order，Flyway 在 schema `order` 建好 9 张表（属主 `order`），health 为 UP，Prometheus 目标 8083 为 up。

---

## P5-T03 下单接口与 Saga 前半段

**目标：** 下单请求经过幂等、风控、冻结后进入待提交状态。

**实现要点：**
- `POST /api/orders`（需 `Idempotency-Key`）：
  1. 幂等检查（`order_idempotency`），重复请求返回首次结果；
  2. 交易限制检查接口 `UserTradingGuard`（本阶段默认放行，P6 实现"重置中拒单"）；
  3. 生成 `client_order_id = "ct-" + orderId`，落库 `NEW`；
  4. gRPC 调用 risk；拒绝 → `REJECTED_LOCAL`；
  5. 按 design.md 5.4.3 计算冻结金额（市价按数量买入时取订单簿卖一价），调用 ledger 冻结（`svc-order` 客户端凭证）；失败 → `REJECTED_LOCAL`；
  6. 同一事务：状态 `FUNDS_FROZEN` + Outbox（`SUBMIT`）；返回 202 和订单 ID。
- 标注 `// AUDIT: ORDER_CREATE`。
- gateway 路由 `/api/orders/**` → order。

**验证：** `http/order.http` 下限价单返回 202；数据库订单为 `FUNDS_FROZEN`；ledger 中该用户 USD 冻结金额正确；同一 `Idempotency-Key` 再发返回同一订单。

**Checklist：**
- [x] 幂等（含并发重复请求）
- [x] 风控拒绝与余额不足都进入 `REJECTED_LOCAL` 且无冻结残留
- [x] 冻结金额按规则计算（单元测试覆盖四种订单）

**完成说明（2026-12-07）：**
- 用户决定（2026-12-07）：SUBMIT 用 order 自己的表 `submit_outbox`（不用通用 Outbox，P5-T04 的提交任务轮询）；冻结参数放 Nacos `order.yaml`（`order.freeze.max-fee-rate` 0.0025、`slippage-buffer` 0.01）；R08 由 order 在调用 risk 之前用自己的库检查（所有用户同一交易对 `status_rank` 1–6 的限价单）；POST 一律 202 返回订单当前状态，拒绝时 `REJECTED_LOCAL` + `rejectReason`。design.md 5.3.2、5.4.3、5.5、5.10、6.1 已同步。
- 迁移 `V2__submit_outbox.sql`：`orders.id` 改为 `GENERATED BY DEFAULT`（先取序列号 `OrderMapper.nextId()`，`client_order_id` 在插入时就确定），`submit_outbox`（`PENDING` / `SENT`、`attempts`、`next_attempt_at`、`last_error`），未完结限价单索引。
- 代码：`controller/OrderController`（`Idempotency-Key` 必须是 UUID）、`service/impl/OrderServiceImpl`（流程）、`OrderRecords`（三个短事务：落库 `NEW` + 幂等行、`FUNDS_FROZEN` + 队列、本地拒绝）、`FreezeCalculator`、`MarketPrices`、`client/RiskClient`（gRPC，deadline）、`client/LedgerClient`（`InternalHttpClients`，4xx 取 ledger 的 `code`）、`AllowAllTradingGuard`。`// AUDIT: ORDER_CREATE` 在置 `FUNDS_FROZEN` 处。订单只在 risk 通过、ledger 冻结成功后才算"创建"。
- gateway：Nacos `gateway.yaml` 加 `order` 路由（`/api/orders/**`，限流）、文档路由和 Swagger UI 条目；`http/order.http`。
- 测试：单元 `FreezeCalculatorTest`（6，四种订单与取整）、`OrderServiceImplTest`（17）、`OrderControllerTest`（7）；集成 `OrderPlacementIntegrationTest`（11：PostgreSQL + Redis 容器、假的 risk gRPC 服务、ledger 冻结桩；限价买 / 卖的冻结金额与队列、重复 Key、16 个并发同 Key 只有一笔订单一次冻结一次风控、风控拒绝无冻结、余额不足、R08、市价按数量用卖一价、无参考价、非法组合 400）。
- 联调（alpaca-mock，gateway → order → risk / ledger）：新注册用户开户 1,000 USD；限价买 0.001 @ 45,000 → 202 `FUNDS_FROZEN`，ledger 冻结 45.1125 USD（= 0.001 × 45,000 × 1.0025），`submit_outbox` 一条 `PENDING`；同一 Key 再发返回同一订单；市价按数量买 0.0005 冻结 22.7549 USD（卖一 44,946.908 × 1.01 × 1.0025）；没有 BTC 的卖单 `INSUFFICIENT_BALANCE`、无冻结；限价 60,000 被 risk R04 拒绝；卖单限价 45,000 ≤ 自己的买单 45,000 被 R08 拒绝且没有调用 risk；市价卖按金额 400 `INVALID_ORDER`；缺少 Key 400。OpenAPI 文档经 gateway `/api-docs/order` 可用（响应 202）。
- 发现并修复：首次响应和重复 Key 的响应金额精度不同（`0.001` 与 `0.001000000000000000`），响应统一为 18 位小数，超过 18 位小数的输入直接拒绝（否则数据库会静默舍入）。

**留给后续任务：** 冻结结果未知且释放也失败的订单会停在 `NEW`（只记错误日志），P5-T07 的恢复任务要扫描超时的 `NEW` 订单：释放冻结后置 `REJECTED_LOCAL`（`LEDGER_UNAVAILABLE`）。（已完成，见 P5-T07。）

**P5-T01 留下的事项：** 风控 R08（限价单不得与平台内同一交易对的反向挂单价格交叉，design.md 5.5）还没有实现。本任务要先确定挂单价格的数据来源（例如 order 维护的各交易对未完结限价单的最高买价 / 最低卖价），再决定由 risk 还是 order 检查，并补上通过与拒绝的测试。（已完成：由 order 检查，见上。）

---

## P5-T04 提交 Alpaca 与订单事件

**目标：** Outbox 投递把订单提交到 Alpaca，并发出订单事件。

**实现要点：**
- `SUBMIT` 类 Outbox 消息由专门的投递器处理（不发 Kafka，而是调用 Alpaca）：先扣用户桶再扣全局桶（`ORDER` 优先级），不足则延迟投递；状态置 `SUBMITTING` 后调用下单接口。
- 结果：成功 → `ACCEPTED`；4xx → `REJECTED`；超时 / 网络错误 → `UNKNOWN`（不重试，交给 P5-T07）。
- `events-schema` 增加订单事件（`OrderAccepted`、`OrderRejected`、`OrderFilled`（含本次成交量、价格、累计量）、`OrderCanceled`、`OrderExpired`），经 Outbox 发到 `order.events`（key = userId）。
- 指标：`trade_orders_total`、`trade_order_rejected_total`、`order_submit_latency_seconds`。

**验证：** 连 mock：订单变为 `ACCEPTED`；Kafka UI 中看到 `OrderAccepted`；mock 设为 100% 拒单时订单变为 `REJECTED`。

**Checklist：**
- [x] 令牌不足时延迟而不丢失
- [x] 三种结果状态正确
- [x] 事件经 Outbox 发送

**完成说明（2026-12-07）：**
- 用户决定（2026-12-07）：`order.events` 只有一个 Avro 记录 `OrderEvent`（`libs/events-schema/src/main/avro/order/OrderEvent.avsc`），用 `eventType` 区分五种事件，沿用"一个 Topic 一个 Schema"；alpaca-mock 增加故障 `reject_rate`。design.md 5.3.2、6.2、9.3 已同步。
- 提交（design.md 5.3.2）：`job/SubmitDispatchJob`（每个实例，`order.submit.poll-interval` 默认 200 ms）→ `SubmitServiceImpl`（流程）→ `SubmitRecords`（每个状态变化与事件、消息状态同一事务）。`submit_outbox` 用 `FOR UPDATE SKIP LOCKED` 认领并顺延 60 秒租约（`SubmitOutboxMapper.claimDue`），所以多实例可以同时投递，不需要 Leader 或 ShedLock。令牌不足时按 `retryAfter` 推迟、不丢弃；认领到仍是 `SUBMITTING` 的订单（上次处理时实例死掉）置 `UNKNOWN`，不会再发一次 POST。Alpaca 拒单 `reject_reason = ALPACA_<状态码>`。超时、5xx、重试后仍 429、熔断打开都置 `UNKNOWN`（429 和熔断其实没有发出，也一样交给 P5-T07 查询，404 后用同一 ID 重提）。`order.submit.enabled`（默认 true）只给只测下单的测试关闭提交。
- order 接入 Alpaca starter（profile `mock` / `paper`，默认 mock，Vault `secret/crypto-trading/alpaca`）、common-kafka（Outbox 投递）、`@EnableScheduling`；Nacos `order.yaml` 增加 `order.submit.*`；`scripts/schema-register.sh` 增加 `order.events`。
- 指标：`trade_orders_total`（订单创建时）、`trade_order_rejected_total{reason}`（本地拒绝和 Alpaca 拒单）、`order_submit_latency_seconds{type}`（被受理的下单调用耗时，直方图）。
- alpaca-mock：`reject_rate`（`POST /v2/orders` 按比例返回 403、不创建订单）；有 `delay_ms` 时先读完请求体再等待，所以客户端在等待中超时后 mock 仍然收下订单（P5-T07 场景 1 需要；原来客户端等 `100 Continue` 时请求体永远不会到达，订单丢失）。
- 测试：单元 `SubmitServiceImplTest`（12 个：受理、无令牌推迟与最短等待、重置订单只扣全局桶、拒单、超时 / 429 / 熔断都变 UNKNOWN 且只 POST 一次、重新认领到 SUBMITTING、非冻结订单不提交、调用期间被改成 UNKNOWN 后仍受理、市价按数量 / 金额、一条失败不影响同批）；集成 `OrderSubmitIntegrationTest`（6 个，alpaca-mock 作为独立进程：受理并发出 `OrderAccepted`、`reject_rate` 拒单并发出 `OrderRejected`、超时后 `UNKNOWN` 且 mock 中只有一笔、用户桶 2 个令牌时第三笔等待后提交且其他用户不受影响、`SUBMITTING` 被认领变 `UNKNOWN`、非冻结订单只结束消息）；`OrderMapperTest` 增加认领 / 租约 / 推迟；mock 的端到端测试增加 `reject_rate`；`events-schema` 的 `SchemaFilesTest` 覆盖 `OrderEvent.avsc`。
- 联调（alpaca-mock，Kafka + Apicurio，gateway → order）：order 启动后，P5-T03 留在 `FUNDS_FROZEN` 的两笔订单和新下的限价买都变为 `ACCEPTED`，mock 中各有一笔（`client_order_id` 一致）；Kafka UI 中 `order.events` 有 3 条 `OrderAccepted`（key 为用户 ID，同一分区）。mock 设 `reject_rate: 1.0` 后下单：订单 `REJECTED`、`reject_reason = ALPACA_403`，Kafka 中出现 `OrderRejected`。三个指标都能在 `/actuator/prometheus` 中看到。
- 注意：被 Alpaca 拒绝的订单的冻结要等 P5-T05 的 ledger 消费 `OrderRejected` 才释放（联调中订单 7 的 USD 冻结还在）。

---

## P5-T05 成交入账与解冻（关键场景 4）

**目标：** ledger 根据订单事件完成入账和解冻。

**实现要点：**
- ledger 消费 `order.events`（幂等）：
  - `OrderFilled`：按 design.md 5.4.4 结算（买：冻结报价货币减少、基础货币增加；卖：相反）；按估算费率记 `FEE`（从收到的资产中扣除，计入 PLATFORM 的 FEE 账户）；
  - 终态（`FILLED` / `CANCELED` / `EXPIRED` / `REJECTED`）：剩余冻结全部解冻。
- 余额变化经 `ledger.events` 推送到浏览器。
- 场景 4 集成测试：冻结成功后 mock 拒单 → 冻结全部释放，余额恢复。

**Checklist：**
- [x] 部分成交、全部成交、撤单后解冻都正确
- [x] 手续费从收到的资产中扣除
- [x] 场景 4 通过

**完成说明（2026-12-08）：**
- ledger `listener/OrderEventsListener`（`@KafkaListener(topics = order.events)`，消费组 `ledger`）把 `OrderEvent` 转成 `model/dto/OrderUpdate`，只把 `OrderFilled` 和终态（`FILLED` / `CANCELED` / `EXPIRED` / `REJECTED`）交给 `OrderSettlementService`；`OrderAccepted` 不进数据库。
- `service/impl/OrderSettlementServiceImpl.apply`（`@Transactional`）：`ConsumedEvents.markConsumed("ledger-order-events", eventId)` 去重 → `OrderFilled` 时按交易对拆出基础 / 报价货币调用 `settleTrade`，再按估算费率 `chargeFee`（买：成交量 × 费率，记基础货币；卖：`roundDown(成交量 × 成交价, 18)` × 费率，记报价货币；截断到 18 位，为 0 不记）→ 终态时 `unfreeze` 剩余部分。没有冻结单的订单只记警告（先查冻结单再解冻：被代理的 `unfreeze` 抛业务异常会把外层事务标成只能回滚）。失败按 common-kafka 规则重试后进 `order.events.DLT`。
- 估算费率 `ledger.fee.estimated-rate`（`LedgerProperties.Fee`，Nacos `ledger.yaml` 0.0025，已发布），0 表示不收。手续费每日调整（`CFEE` → `FEE_ADJUST`）由 P8-T09 实现，见 design.md 5.4.5。
- 余额变化沿用 `PostingService` 的 `BalanceChanged`（Outbox → `ledger.events` → market-data `user:balances`），没有新增推送代码。
- 测试：`OrderSettlementServiceImplTest`（8 个：部分买入的基础货币手续费、卖出全部成交的报价货币手续费与解冻顺序、手续费小于最小单位不记、费率 0、三种无成交终态、无冻结单、重复事件、缺少成交量）、`OrderEventsListenerTest`（3 个）；集成测试 `listener/OrderEventsIntegrationTest`（5 个：部分 + 全部买入后释放 1.25 USD 缓冲、部分成交后撤单释放 301.25、卖出手续费记 USD、重复成交只入账一次、`OrderAccepted` 不改任何数据，每个都检查不变式 1、3 和 `BalanceChanged`）、`scenario/OrderRejectedScenarioTest`（场景 4，2 个：冻结 501.25 后 `OrderRejected` → 可用恢复 1000、冻结 0、冻结单 `CLOSED`、最后一条 `BalanceChanged` 是 `UNFREEZE`，重投不再记账；没有冻结单的拒单不改数据）。`LedgerTestInfrastructure` 关闭 Kafka 监听器自动启动、清表加 `consumed_event`，`assertConsistent` 移到这里共用。
- 联调（alpaca-mock）：P5-T04 时 mock `reject_rate` 拒掉的订单 7 一直冻结着 44.11 USD。启动 ledger 后消费组 `ledger` 从头读 `order.events`（4 条：3 条 `OrderAccepted` 跳过、1 条 `OrderRejected`），订单 7 的冻结单变为 `CLOSED`（`released` 44.11），写了一对 `UNFREEZE` 分录（`system:ledger`），用户 USD 可用 843.91 → 888.02、冻结 156.09 → 111.98（剩下的是 3 笔 `ACCEPTED` 订单），`consumed_event` 1 行，`ledger.events` Outbox 全部 `SENT`，消费组无积压。这就是场景 4 的完整链路（order 提交 → mock 拒单 → `OrderRejected` → ledger 解冻）。成交要等 P5-T06 的成交回报，联调里还没有 `OrderFilled`，成交入账由集成测试覆盖。

---

## P5-T06 成交回报处理（关键场景 2）

**目标：** order 的 Leader 持有唯一的成交回报连接，按回报推进订单状态。

**实现要点：**
- 使用 `common-leader`（角色 `order-trade-updates`）：成为 Leader 时启动 `TradeUpdatesStream`。
- 回报按 `client_order_id`（前缀 `ct-`）找到本地订单；非本平台前缀记录告警日志后丢弃。
- 事件映射到状态转换；`filled_qty` 取回报中的累计成交量与当前值的较大者；每次成交写 `order_fill`（按 Alpaca 成交 ID 去重），并发出 `OrderFilled`。
- 场景 2 集成测试：mock 注入"重复回报"和"乱序回报（fill 先于 partial_fill）"，最终状态、累计成交量、`order_fill` 条数、ledger 余额都正确。

**Checklist：**
- [x] 重复回报无副作用
- [x] 乱序回报最终正确
- [x] 只有 Leader 持有连接

**完成说明（2026-12-08）：**
- **用户决定（乱序与解冻）：** 问题是：`fill` 先于 `partial_fill` 到达时，order 会先置 `FILLED` 并发出终态的 `OrderFilled`；按 P5-T05 的做法，ledger 收到终态就立刻解冻剩余、关闭冻结单，之后迟到的成交入账时冻结单已关闭，报 `FREEZE_NOT_USABLE` 进 DLT。现在改为：ledger 收到终态时先比较已入账成交量与事件的 `filledQty`，相等才解冻，否则等迟到的成交入账后再解冻（design.md 5.4.4）。
  - ledger 新增 `LedgerEntryMapper.settledQty` 和迁移 `V3__order_entries.sql`（部分索引）；`OrderUpdate` 增加 `filledQty`。
- **order 端实现**（细节见 design.md 5.3.5）：
  - 依赖 `common-leader`，`application.yml` 设 `crypto-trading.leader.role: order-trade-updates`。
  - `listener/TradeUpdatesListener`：Leader 启停流，单个工作线程按到达顺序处理。
  - `service/TradeUpdateService` + `impl/TradeUpdateServiceImpl`：找订单、映射事件、计数。
  - `impl/TradeUpdateRecords`：锁订单行、推进状态、写 `order_fill`、发事件，同一事务。
  - `model/entity/OrderFill` + `mapper/OrderFillMapper.insertIfAbsent`；`OrderMapper.selectForUpdate` / `raiseFilledQty`；`OrderStatusService.raiseFilledQty`。
  - 写 Outbox 事件的代码提取为 `impl/OrderEventPublisher`，`SubmitRecords` 也改用它。
  - 指标 `order_trade_updates_total{event,outcome}`。
- **单元测试**：
  - `TradeUpdateServiceImplTest`：事件映射、不处理的类型、非本平台前缀、无法解析的订单、异常计为 `failed`。
  - `TradeUpdatesListenerTest`：只在 Granted 之后启动流、Revoked 时停止；在工作线程上按到达顺序处理。
  - ledger `OrderSettlementServiceImplTest` 新增 3 个：终态领先于入账时等待、迟到成交入账后解冻、撤单先到时等待。
- **集成测试**：
  - 测试里的 alpaca-mock 现在打开流端口、关闭回放，`reorder-max-hold` 改为 30 秒；要连成交回报流的测试调用 `AlpacaMockProcess.registerTradeUpdates`。
  - `TradeUpdatesIntegrationTest` 9 个。其中场景 2 打开 mock 的 `duplicate_rate` + `reorder_rate`：
    - 操作：限价买 0.01，到达时成交 0.004（这条回报被扣住），挂单被价格穿越后成交 0.006。
    - order 收到的回报依次是 `new`、`pending_new`、`new`、`fill`、`partial_fill`、`fill`。
    - 结果：`FILLED`、累计 0.01、均价 50,000；`order_fill` 2 行（先 0.006 后 0.004）；事件为 `OrderAccepted` 和两条 `status = FILLED`、`filledQty = 0.01` 的 `OrderFilled`；重复的 `new`、`fill` 计为 `stale`。
  - 其余 8 个直接调用 `TradeUpdateService`，覆盖：
    - 下单响应之前到达的成交，先受理再成交；
    - 重复成交只记一次；
    - 较早的部分成交不会降低累计量；
    - 撤单先于部分成交；
    - 撤单请求之后的部分成交只提高累计量；
    - 迟到的 `new` 不改任何数据；
    - 流上的拒单；
    - 非本平台、未知订单、`pending_new` 不改数据。
  - ledger `OrderEventsIntegrationTest` 新增 2 个：同样的乱序事件序列（`fill` 0.006 在前、`partial_fill` 0.004 在后），最终余额与顺序到达时完全一致；撤单先到、成交后到时，成交入账后才解冻。
  - order 集成测试 39 个、ledger 集成测试 54 个全部通过。
- **联调**（alpaca-mock，运行 risk、market-data、ledger 和两个 order 实例 8083 / 8093）：
  - **只有 Leader 持有连接：** 先启动的 8083 成为 `order-trade-updates` 的 Leader 并连上成交回报流，8093 只参加选举（`leader_active` 分别是 1 和 0）。
  - **乱序与重复：** 打开 mock 的重复 + 乱序故障，用户 `p5t03-erin` 下限价买 0.01 BTC @ 45,000。订单到达时吃掉多档（来自回放的流动性），剩余挂单被价格穿越后全部成交。
    - order：`FILLED`，累计 0.01，均价 44,990.41，`order_fill` 4 行。
    - 指标：`fill` applied 1 / stale 1，`partial_fill` applied 3 / stale 1，`new` applied 1 / stale 1，`pending_new` ignored 1。
    - ledger 日志 `Order 8 is FILLED with 0.01 filled but 0.006 booked; releasing after the missing fills`，证明 `fill` 确实先到。最后一笔成交入账后才解冻：冻结单 `CLOSED`，`consumed` 449.904 = 0.01 × 均价，`released` 1.2209。
    - 余额：用户 USD 可用 888.0186 → 438.1145，BTC 0.009975（扣 0.25% 手续费），PLATFORM FEE 0.000025 BTC。
    - `order.events.DLT` 为空，消费组没有积压。
  - **Leader 切换：** 停掉 Leader（8083）后，8093 约 140 ms 内成为 Leader（epoch 2）并连上流；经 8093 下的单正常成交、入账、解冻。
- **留给后续任务（P5-T07）：** 回报处理失败，或 Leader 切换期间漏掉的回报（包括某条成交彻底丢失、导致 ledger 一直不解冻），由未完结订单轮询补齐。轮询发现累计成交量大于已记录成交之和时，需要补记成交（`order_fill` 和 `OrderFilled`），否则 ledger 永远等不到这部分。（已完成：按差额补记一笔，见 P5-T07。）

---

## P5-T07 UNKNOWN 恢复与未完结订单轮询（关键场景 1）

**目标：** 处理"不知道 Alpaca 有没有收到"的订单，以及漏掉的回报。

**实现要点：**
- UNKNOWN 恢复任务（ShedLock，每 10 秒，`SYSTEM_QUERY` 优先级）：扫描 `UNKNOWN` 超过 5 秒的订单，按 `client_order_id` 查询：查到 → 按状态推进；404 → 回到 `SUBMITTING` 用同一 ID 重新提交；超时 → 下次再查。标注 `// AUDIT: ORDER_RECOVER`。
- 未完结订单轮询（ShedLock，每 30 秒）：最近 1 分钟内未收到回报的 `ACCEPTED` / `PARTIALLY_FILLED` / `CANCEL_REQUESTED` 订单，查询最新状态并推进。
- 指标 `order_unknown_current`。
- **P5-T03 留下的事项：** ledger 冻结结果未知、释放也失败的订单停在 `NEW`。恢复任务同时扫描超过一定时间的 `NEW` 订单：调用 ledger 释放（404 视为没有冻结），成功后置 `REJECTED_LOCAL`（`LEDGER_UNAVAILABLE`）。
- 场景 1 集成测试：mock 注入下单接口延迟超过超时时间（但 mock 实际收下订单）→ 订单进入 `UNKNOWN` → 恢复任务查到并推进；断言 mock 中该 `client_order_id` 只有一笔订单。

**Checklist：**
- [x] UNKNOWN 不会直接重发
- [x] 404 时用同一 ID 重提
- [x] 场景 1 通过，Alpaca 侧只有一笔

**完成说明（2026-12-08）：**
- 用户决定（2026-12-08）：轮询或恢复发现 Alpaca 的累计成交量大于 `order_fill` 已记录之和时，**按差额补记一笔成交**（数量 = 差额，价格使各笔成交合计等于 Alpaca 的累计量 × 均价，`execution_id = recovered-<订单ID>-<累计量>`），并发 `OrderFilled`；之后迟到的这部分回报因为会超出累计量而不再记录。design.md 5.3.4、5.3.5、9.3 已同步。
- 实现：`job/OrderRecoveryJob`（ShedLock `order-unknown-recovery` 每 10 秒，含停在 `NEW` 的订单；`order-open-orders-poll` 每 30 秒；`order_unknown_current` 每个实例每 15 秒刷新）→ `RecoveryServiceImpl`（每次查询申请 `SYSTEM_QUERY` 令牌，没有就结束本轮）→ `TradeUpdateRecords.applySnapshot`（按 Alpaca 订单快照推进，补记差额成交）/ `SubmitService.resubmit`（404 后全局 `ORDER` 令牌 → `RESUBMIT`（`EXACT_STATUS`）→ 同一 `client_order_id` POST；422 重复 ID 回到 `UNKNOWN`）/ `LedgerClient.release` + `OrderRecords.rejectLocally`（`LEDGER_UNAVAILABLE`）。`// AUDIT: ORDER_RECOVER` 标在 `RESUBMIT`、恢复时的推进和停滞 `NEW` 的拒绝上。参数 `order.recovery.*`（Nacos `order.yaml`，已发布）。order 接入 ShedLock（`SchedulingConfig` 的 `LockProvider` / `LockingTaskExecutor`，表 `shedlock` 在 V1 已建）。`OrderMapper.selectUnchangedSince`（按 ID 分页）、`countByStatus`；`OrderFillMapper.sumQty` / `sumValue`。指标 `order_recovery_total{job, result}`。
- 修复（P5-T03 遗留）：ledger 没有注册实例时，负载均衡抛出的 `IllegalStateException` 不是 `RestClientException`，会穿过 `LedgerClient`，下单接口返回 500、订单停在 `NEW`。现在 `LedgerClient` 捕获所有运行时异常：冻结返回 UNKNOWN，释放返回失败（随后由停滞 `NEW` 处理）。
- 测试：单元 `RecoveryServiceImplTest`（8 个：查到推进、404 重提、查询失败不重提、无令牌结束本轮、分页轮询、无令牌下次从该订单继续、停滞 `NEW` 释放后才拒绝、指标）、`TradeUpdateRecordsTest`（8 个：差额补记与价格、过时快照不补、已齐不补、`UNKNOWN` 部分成交后撤单的推进和事件顺序、`UNKNOWN` 查到 `new`、`UNKNOWN` 被拒留给人工、被补记覆盖的回报不再记录、累计量内的乱序回报照常记录）、`SubmitServiceImplTest` 加 4 个重提用例、`LedgerClientTest`（3 个）；集成 `OrderRecoveryIntegrationTest`（4 个，alpaca-mock 独立进程，不连成交回报流：场景 1 `delay_ms` 2 秒 > 超时 1 秒 → `UNKNOWN` → 查到 → `ACCEPTED`，mock 中 `ct-<id>` 只有一笔、POST 次数 1；`UNKNOWN` 且 mock 中没有 → 同一 ID 重提，次数 2；订单簿穿越造成部分成交和全部成交 → 轮询补记 `recovered-<id>-0.0004` 和 `recovered-<id>-0.001`（0.0006）两笔并发两条 `OrderFilled`；停滞 `NEW` 释放后 `REJECTED_LOCAL`），`OrderMapperTest` 加分页查询。其他集成测试设 `order.recovery.enabled=false`。
- 联调（alpaca-mock，risk、market-data、ledger、account、gateway、order 都在运行，用户 alice）：
  - 场景 1：mock `delay_ms` 7000（下单超时 5 秒）→ 订单 10 `UNKNOWN`，约 2 秒后被成交回报流的 `new` 推进到 `ACCEPTED`（回报路径）。再加 `drop_rate` 1 重做：订单 11 `UNKNOWN`、`order_unknown_current` = 1；延迟期间查询超时、熔断打开，记 `query_failed`，不重提；去掉延迟后下一轮查到 → `ACCEPTED`，mock 中 `ct-11` 只有一笔，`submit_outbox.attempts` = 1，指标回到 0。
  - 漏掉的成交：保持 `drop_rate` 1，用 `/admin/orderbooks` 让订单 10、11 在 mock 中全部成交（订单 10 先部分成交 0.0004）→ 轮询各补记一笔 `recovered-<id>-0.001`（0.001 @ 43000），状态 `FILLED`；ledger 入账并释放冻结（各释放 0.1075 USD 手续费缓冲），alice 的 BTC 0.001995、USD 914、冻结 0。
  - 404 重提：mock `rate429` 1 → 订单 12 `UNKNOWN`（POST 没有创建订单），429 冻结了全局桶，恢复任务记 `no_token`；去掉故障后查询返回 404 → 用 `ct-12` 重提（`attempts` = 2），mock 中只有一笔，随后由回报流成交，ledger 释放冻结。
  - 停滞 `NEW`：停掉 ledger 后下单，修复前返回 500（订单 13、14 停在 `NEW`），修复后返回 202 `NEW`（订单 15）；ledger 不在时释放失败、订单不变；ledger 启动后三笔都被释放并置 `REJECTED_LOCAL`（`LEDGER_UNAVAILABLE`），订单 15 等满 1 分钟才处理。
  - 环境注意：Docker 重启后 alpaca-mock 是全新的，P5-T04 留下的 3 笔 `ACCEPTED` 订单（2、3、6）在 mock 中已不存在，轮询每 30 秒记一次错误日志（`not_found`）。它们的冻结还在，P6 的账户重置或手工处理后才会消失。

---

## P5-T08 撤单与查询接口

**实现要点：**
- `DELETE /api/orders/{id}`：只能撤自己的、未完结的订单；状态置 `CANCEL_REQUESTED`，调用 Alpaca 撤单；最终状态以回报为准。标注 `// AUDIT: ORDER_CANCEL`。
- `GET /api/orders?status&symbol&page`、`GET /api/orders/{id}`（含成交明细）。

**验证：** 下一笔远离市价的限价单 → 撤单 → 状态变为 `CANCELED`，冻结释放；撤别人的订单返回 404。

**Checklist：**
- [x] 撤单与成交竞争时以回报为准（测试）
- [x] 用户隔离

**完成说明（2026-12-08）：**
- 用户决定（2026-12-08）：
  - 撤单调用没送到 Alpaca（超时、5xx、429、熔断）时，订单留在 `CANCEL_REQUESTED`，由未完结订单轮询在 Alpaca 仍显示未完结时补发撤单（全局 `ORDER` 令牌）；用户令牌不足时直接 429，不改状态。
  - `NEW` / `FUNDS_FROZEN` / `SUBMITTING` / `UNKNOWN` 和终态返回 409 `ORDER_NOT_CANCELABLE`，状态机不变；`CANCEL_REQUESTED` 再撤返回 202 和当前订单。
  - design.md 5.3.6、9.3 已同步。
- 实现：`OrderController` 增加 `DELETE /api/orders/{id}`（202）、`GET /api/orders`（`status` 可重复、`symbol`、`page`、`size`）、`GET /api/orders/{id}`（`OrderDetailResponse{order, fills}`，`OrderFillResponse` 带 `recovered`）。`CancelServiceImpl`（`// AUDIT: ORDER_CANCEL` 标在 `REQUEST_CANCEL` 上；并发修改时重新读取，最多 3 次）、`OrderQueryServiceImpl`（所有查询带 `user_id`，按 ID 倒序）。`RecoveryServiceImpl.pollOpenOrders` 对 `CANCEL_REQUESTED` 且 Alpaca 仍未完结的订单调 `CancelService.resend`。错误码 `ORDER_NOT_CANCELABLE`（409）；无令牌用公共的 `TOO_MANY_REQUESTS`。指标 `order_cancel_total{result}`。没有新增配置和表。
- 测试：单元 `CancelServiceImplTest`（16 个：先置 `CANCEL_REQUESTED` 再调 Alpaca、别人的订单 404、7 种不可撤状态 409、重复撤单不再调用、无令牌不改状态、调用失败留给轮询、Alpaca 422 留给回报、并发部分成交后重新读取再撤、期间已成交 409、补发用全局令牌）、`OrderControllerTest` 增加 7 个（撤单 202、404 / 409 的 Problem Details、列表参数、默认参数、非法参数 400、详情含成交、未登录 401）、`RecoveryServiceImplTest` 增加补发用例；集成 `OrderCancelIntegrationTest`（7 个，alpaca-mock 独立进程、Leader 连成交回报流、轮询间隔缩短）：挂单撤单 → `CANCELED` 并发 `OrderCanceled`、用户隔离（别人撤单 / 查询 404、列表为空、订单不变）、`UNKNOWN` 不可撤、**成交先到 Alpaca 且回报丢失时撤单被 422 拒绝，轮询补记后 `FILLED`、没有 `OrderCanceled`**、**撤单请求后到达的成交回报把 `CANCEL_REQUESTED` 推进到 `FILLED`**、`rate429` 时撤单没发出，故障解除后轮询补发 → `CANCELED`、列表按状态 / 交易对筛选与分页。
- 联调（alpaca-mock，6 个服务，alice 和 admin）：alice 下 0.001 BTC @ 42000 限价买（市价约 44,900）→ `ACCEPTED`，冻结 42.105 USD；admin 撤这笔订单、查询这笔订单都返回 404 `ORDER_NOT_FOUND`，admin 的列表为空；alice 撤单返回 202 `CANCEL_REQUESTED`，约 1 秒后 `CANCELED`（mock 中 `canceled`），ledger 冻结单 `CLOSED`、释放 42.105，USD 回到 871.1 / 冻结 0；再撤返回 409 `ORDER_NOT_CANCELABLE`；`GET /api/orders?status=CANCELED&symbol=BTC/USD` 返回这一笔；`GET /api/orders/10`（P5-T07 补记的订单）的成交带 `recovered: true`。

---

## P5-T09 前端：下单面板、当前委托、订单历史

**目标：** 浏览器中完成下单、撤单、查看订单。

**实现要点：**
- 交易页下单面板：买 / 卖；市价 / 限价；限价按数量，市价买入可选按数量或按金额；有效期 GTC / IOC；按资产精度校验和舍入；显示可用余额、预估金额与预估手续费；提交时生成 `Idempotency-Key`。
- 当前委托列表（可撤单）；订阅 `user:orders` 实时更新并弹出提示（成交、拒单）。拒单原因按后端返回的英文原因码（风控 `rule`、Alpaca 拒单等）在语言包中取中英文文案（design.md 12.4）。
- `/orders` 订单历史页：筛选、分页、详情抽屉（成交明细）。
- E2E：登录 → 下市价单 → 看到成交与余额变化（连 mock）。

**验证：** 浏览器中完成下单、成交、撤单全流程；中英文与涨跌颜色正确。

**Checklist：**
- [x] 前端校验与后端规则一致
- [x] 重复点击提交不会产生两笔订单
- [x] E2E 通过

**完成说明（2026-12-08）：**
- 用户决定（2026-12-08）：
  - `user:orders` 由 market-data 转发 `order.events`（`push/OrderPushListener`，消费组 `market-data-order-push`，写法同余额推送），消息字段见 design.md 7.3。
  - 预估手续费用前端常量 0.25%（Alpaca 吃单费率），只用于显示。
  - design.md 7.3、12.1 已同步。
- 后端：market-data `OrderPushListener` + `PushFrames.order`（`Channels.USER_ORDERS`）。没有新配置；order 的 OpenAPI 已在 P5-T08 完成，`pnpm -C web gen:api` 重新生成了 `types.ts`（新增 `order` 命名空间）。
- 前端：
  - `modules/trade/components/OrderPanel.vue` + `utils/orderForm.ts`（校验、估算、按精度截断，规则与 risk R02 / R03 和 5.4.3 冻结金额一致）。
  - `modules/orders`：`api/orders.ts`（列表、详情、下单、撤单的 TanStack Query hooks，所有订单查询共用前缀 `['orders']`）、`api/orderUpdates.ts`（`useOrderUpdates`：`user:orders` → 重新查询 + 提示）、`utils/rejectReason.ts`、`components/`（`OrderTable`、`OrderStatusBadge`、`OpenOrders`、`OrderDetailDrawer`）、`views/OrdersView.vue`。
  - 公共：`request()` 增加 `headers` 选项；`user:orders` 加入列表型频道；`shared/stores/toasts.ts` + `shared/components/ToastViewport.vue`（挂在 `App.vue`）。
  - 语言包新增 `trade.orderForm.*`、`orders.*`（状态、方向、类型、列名、提示、拒单原因 R01–R08 与 order / ledger / Alpaca 的原因码）、`common.notifications`。
- 测试：
  - market-data `OrderPushListenerTest`（3 个）。
  - 前端：`orderForm.spec.ts`（10 个，含精度、最小量、最小金额、10 USD 兜底、上限、冻结金额与余额、无参考价、截断）、`OrderPanel.spec.ts`（6 个：限价买默认价与预估、**请求进行中多次提交只发一笔**、网络错误后重试用同一个 Key 而下一笔换 Key、发送前校验与截断、按金额市价买、`REJECTED_LOCAL` 中文原因）、`OpenOrders.spec.ts`（3 个）、`OrdersView.spec.ts`（4 个：分页、筛选回到第 1 页、详情抽屉、`user:orders` 推送重新查询并弹出中文提示）；`TradeView.spec.ts` 改为检查下单面板和当前委托（切换周期的用例等第一次 K 线请求发出后再切换，页面请求变多后原来的时序不稳）。前端共 25 个文件、137 个测试通过。
  - E2E：`web/e2e/trading.spec.ts`（注册新用户 → 市价买 0.001 BTC → 收到成交提示、可用 USD 减少、资产页 BTC 到账且冻结为 0 → 限价买低于市价 5% → 挂单后撤单 → 订单历史两笔、详情有成交），注册辅助函数移到 `e2e/support.ts`，`global-setup.ts` 增加 order、ledger 检查。`pnpm -C web e2e` 2 个用例通过。
- 浏览器验证（alpaca-mock，6 个服务，新注册用户）：中文界面下限价买 0.001 @ 42,838.81（市价约 45,093）→ 提示"订单 19 已提交"、当前委托出现、可用 USD 1,000 → 957.05；撤单后当前委托为空、可用回到 1,000；市价买 0.001 → 提示"订单 20 全部成交：买入 BTC/USD，0.00100000 BTC，价格 45,253.79"。切换到英文和绿涨红跌后：订单历史两笔（Filled / Canceled），买入为绿色，详情抽屉显示成交；交易页卖出按钮为红色，可用 0.0009975 BTC（扣了 0.25% 手续费）。控制台无错误。默认红涨绿跌时买入按钮为红色。

---

## P5-T10 并发、隔离、故障切换与契约测试（关键场景 3、5、12）

**实现要点：**
- 场景 5：同一用户 50 个并发下单，余额不为负、冻结不超额、每笔订单状态最终一致。
- 场景 12：用户 A 快速下单耗尽配额，用户 B 下单不受影响。
- 场景 3（order 部分）：两个 order 实例，杀掉持有成交回报连接的 Leader，另一个接管；切换期间成交的订单最终状态正确（依靠轮询兜底）。
- 契约测试：在 `test-conventions` 中加入 `contractTest` 套件；Spring Cloud Contract 定义 order → ledger（冻结 / 解冻）和 account → ledger（开户）的 REST 契约，以及 `order.events` 的消息契约。

**Checklist：**
- [x] 场景 3、5、12 通过
- [x] 契约测试在双方构建中都运行

**完成说明（2026-12-08）：**

- **用户决定（2026-12-08），design.md 13 已同步：**
  - 场景 5 按服务拆开测：ledger 测 50 个并发冻结，order 测 50 个并发下单，ledger 桩保持真实余额。
  - 场景 12 同时覆盖 risk R05 和 order 的 Alpaca 用户桶。
  - `order.events` 的消息契约用 Avro 事件的 JSON 视图，不经过 Kafka。
- **构建：**
  - Spring Cloud Contract 5.0.3。它不在 Spring Cloud 2025.1.5 的 BOM 里，所以 platform 单独导入 `spring-cloud-contract-dependencies`，插件放在 build-logic。
  - 新约定插件 `crypto-trading.contract-test`：
    - 应用 SCC 插件（JUnit 5、MockMvc）；生成的测试放在 `com.cryptotrading.<模块>.contract`，基类是 `<消费方>Base`。
    - 对外提供 `contractStubs` 配置（stubs jar）。
    - 消费方在 `consumedStubs` 中声明生产方的 stubs；它只加到 `contractTest` 任务的 classpath，不能用 `contractTestRuntimeOnly`，否则 order 和 ledger 互相引用 stubs 时任务依赖成环。
  - `test-conventions` 把 `contractTest` 套件配置得和其他套件一样，`check` 会运行它。
  - `libs/events-schema` 增加 test fixtures：`EventJson`（Avro ↔ JSON 视图），配 3 个单元测试。
- **契约（26 个测试）：**
  - ledger 作为 REST 生产方：`contracts/order` 5 个、`contracts/account` 2 个。基类 `LedgerContractBase` 用 `@WebMvcTest` 测内部控制器，带真实的安全规则和 Problem Details，令牌 scope 是 `internal.ledger`。
  - order 作为消息生产方：`contracts/ledger` 5 个（部分成交、全部成交、撤单、拒单、受理）。基类 `LedgerBase` 用固定时钟调真实的 `OrderEventPublisher`，把 Outbox 收到的记录转成 JSON。
  - ledger 作为消息消费方：`OrderEventsContractTest` 6 个，其中一个检查 stubs 里的每条消息都被覆盖。
  - order 作为 REST 消费方：真实的 `LedgerClient` + 本地令牌端点，6 个；其中一个检查契约外的请求拿不到 stub 的答复。
  - account 作为 REST 消费方：2 个。
  - 抽查：把 order 契约里的 `fillPrice` 改错，生产方测试失败。
- **场景测试：**
  - 场景 5：ledger `ConcurrentFreezeScenarioTest` 3 个：
    - 50 × 30 USD 对 1,000 USD：恰好 33 个 201、17 个 409。
    - 冻结和解冻同时进行时，另一个线程一直读余额，可用 + 冻结恒为 1,000，且都不为负。
    - 同一订单的 50 个并发重复请求只冻结一次。
  - 场景 5：order `OrderPlacementIntegrationTest` 新增 1 个（`LedgerFreezeStub.BALANCES` 按余额扣减或 409）。50 笔、每笔 40.1 USD：24 笔 `FUNDS_FROZEN` 并入队，26 笔 `REJECTED_LOCAL INSUFFICIENT_BALANCE` 没有冻结，余下 37.6。
  - 场景 12：risk `RiskGrpcIntegrationTest` 新增 1 个（A 并发 60 笔只放行 30 笔，B 的 10 笔全部通过）。order `OrderSubmitIntegrationTest` 新增 1 个：用户桶容量 2，A 先排 6 笔，B 再排 2 笔；B 的 2 笔都被受理，A 有 4 笔留在队列（`no Alpaca token (USER)`，`attempts` 为 0）。
  - 场景 3：`failover/OrderLeaderFailoverIntegrationTest`：
    - 两个 order 进程和 alpaca-mock 进程（带流端口）；服务 classpath 由 Gradle 以 `failover.service-classpath` 传入。
    - 3 笔挂单被受理后 kill -9 Leader，并立刻让订单簿穿越价格。
    - 另一个实例约 9.7 秒接管（epoch 1 → 2）。轮询（2 秒，静默 5 秒）补记 3 笔成交（`recovered-*`）后订单都是 `FILLED`，每笔一条 `OrderFilled`。
    - 切换后新下的 2 笔由新 Leader 的回报流在 4 秒内记为 `FILLED`。
- **共用 PostgreSQL 的连接数：** ledger 的集成测试共用 `LedgerTestInfrastructure` 的一个 PostgreSQL。每个测试类各有一个缓存的 Spring 上下文，每个最多占 10 个连接；新增场景测试后超过默认上限 100（`too many clients already`，jqwik 属性测试启动失败），所以容器改为 `max_connections=300`。
- **验证：**
  - `./gradlew build` 通过（含三个服务的 `contractTest`）。
  - 集成测试全部通过：ledger 57、order 54、risk 11、account 13。
  - 第二次运行 order 故障切换测试，接管 9.8 秒。

---

## P5-T11 Grafana"交易"大盘 v0

**实现要点：** 面板：下单数 / 成交笔数 / 成交额（按交易对、类型、来源）、订单状态分布、拒单原因 Top、下单延迟、UNKNOWN 订单数、Alpaca 调用耗时、令牌桶拒绝次数。

**Checklist：**
- [x] 大盘以文件形式提交，下单后数据可见

**完成说明（2026-12-08）：**
- 用户决定（2026-12-08）：
  - `trade_fills_total` / `trade_volume_usd_total` 的标签改为 symbol、side、type、source（与 `trade_orders_total` 一致），面板可以按这四个维度切换。
  - 状态分布用数据库按状态计数的 Gauge `order_status_current{status}`，与 `order_unknown_current` 一起每 15 秒刷新，面板取 `max`。
  - design.md 9.3、5.3.5 已同步。
- 指标：
  - `OrderMetrics.fill` 在 `TradeUpdateRecords` 记录新成交（包括恢复补记的差额成交）时计数；有事务时注册 `afterCommit`，回滚不计。成交额 = 数量 × 成交价，只统计 `/USD` 交易对。
  - `OrderMapper.countGroupByStatus` + `RecoveryService.refreshGauges`（原 `refreshUnknownGauge`）刷新各状态和 UNKNOWN 的 Gauge。
  - common-observability 为 `alpaca.http.requests` 打开百分位直方图，Alpaca P99 才能用 `histogram_quantile` 计算。
- 修复：`order_submit_latency_seconds` 原来只在提交方自己把订单置为 `ACCEPTED` 时记录，而联调中 Leader 的成交回报几乎总是先写入，所以一直没有数据。现在 POST 成功就记录（`SubmitServiceImpl`）。
- 大盘：`deploy/grafana/dashboards/trading.json`（uid `trading`，标题 Trading，每 30 秒刷新，默认 6 小时），变量 `group`（symbol / side / type / source）。共 4 行：
  - Overview：区间内下单数、成交笔数、成交额、拒单数，以及当前 UNKNOWN 订单数（≥1 变红）；
  - Orders and fills by $group：下单数、成交笔数、成交额（USD），均为堆叠柱状图；
  - Order states：状态分布、拒单原因 Top 10、UNKNOWN 订单数曲线；
  - Latency and Alpaca：下单延迟 P50 / P99、按服务和接口的 Alpaca P99、令牌桶拒绝次数（按 bucket / priority）。
- 测试：
  - 新增 `OrderMetricsTest`（4 个）：事务外立即计数、提交后计数、回滚不计、非 USD 交易对不计成交额。
  - `RecoveryServiceImplTest` 改为检查各状态的 Gauge；`SubmitServiceImplTest` 增加"Leader 先受理时也记录延迟"；`OrderMapperTest` 检查 `countGroupByStatus`。
- 联调（alpaca-mock，6 个服务，alice）：
  - 下 BTC / ETH 市价单、限价单和撤单，以及被拒的订单；Grafana 通过 provisioning 导入了大盘（API 查到 18 个面板）。
  - 每个面板的查询都在 Prometheus 上执行过：按交易对的成交笔数和成交额（BTC 约 28.25 / ETH 约 11.52 USD，30 分钟）、状态分布 12 个状态、拒单原因（R03）、下单延迟 P50 约 6 ms / P99 约 22 ms、Alpaca P99（按接口）、UNKNOWN 为 0。
  - 令牌桶拒绝没有发生，所以面板为空。
  - 某个拒单原因在服务启动后第一次出现时，计数器从 1 开始，`increase` 看不到这一次，第二次起才显示（Prometheus 的已知行为）。

---

## P5-T12 真实模拟盘联调

**目标：** 用真实 Alpaca 模拟盘跑通交易。

**实现要点：** 停止 mock；**下单前告知用户将执行的操作**；在浏览器中下小额市价单和限价单、撤单；手动触发对账，确认对账恒等式成立。

**Checklist：**
- [x] 下单、成交、撤单结果与 Alpaca 网页一致
- [x] 对账无差异（或差异已解释）

**完成说明（2026-12-08）：**
- 用户决定（2026-12-08）：
  - 切换前清空 order、ledger、account 的业务表（保留 Flyway 历史、ShedLock、Leader 选举表和订单 ID 序列，`client_order_id` 不会与之前在 Alpaca 用过的重复）。`account.user_preference` 引用 `user_profile`，一起清空。
  - 下单清单（下单前已告知并确认）：市价买 20 USD BTC → 限价买 0.0003 BTC（约低 5%）后撤单 → 市价卖出全部 BTC → 管理员手动对账。浏览器里登录的是 admin，用户决定用 admin 代替 alice。
  - 卖出数量按 Alpaca 的持仓 0.000409759，不按账本的 0.00040976（见下面的手续费取整）。
  - 与 Alpaca 网页的核对：由我对比模拟盘 REST（`alpaca-probe --target=paper`），用户在 Alpaca 网页上复核。
- 过程：停止 alpaca-mock，ledger / market-data / order 用 `ALPACA_TARGET=paper` 启动。
  - ledger 从模拟盘初始化 PLATFORM（USD 99,999.72）；
  - market-data 当选 Leader，连 `wss://stream.data.alpaca.markets`；
  - order 的成交回报 Leader 连 `wss://paper-api.alpaca.markets/stream`。
  - 下单、撤单都在交易页上完成。
- 结果：3 笔订单的状态、成交量、均价与 Alpaca 完全一致，明细见 `docs/verification/alpaca-findings.md`"P5-T12"。
  - `ct-37` 市价买：两笔成交，累计 0.000410787，均价 47,734.016091527。
  - `ct-38` 限价单：撤单后为 `canceled`，冻结全部释放。
  - `ct-39` 市价卖：0.000409759 @ 47,608.6。
  - 结束时 Alpaca 没有持仓和挂单，现金 99,999.57；账本 USD 合计 99,999.5708。
- 对账（管理页"立即对账"，run 5）：
  - USD 在容差 0.01 内。
  - BTC 有一条差异 −1.0325e-9（容差 1e-9），保持 `OPEN`，没有确认。
  - 原因：Alpaca 按每笔成交把 0.25% 的手续费向上取整到 1e-9（0.000000533 + 0.000000495 = 0.000001028），而 ledger 的估算不取整（0.0000010269675）。design.md 5.4.5 第 2 步的每日手续费调整会修正这类差额，但计划里还没有对应任务。
  - **修复（用户决定，2026-12-08）：** ledger 的估算改为每笔成交向上取整到资产的最小单位（`ledger.fee.unit`：默认 0.000000001，USD 0.01），并且不超过这笔成交的数量。新增 `Decimals.roundUp`。用 P5-T12 的两笔成交做的单元测试得到 0.000001028，与 Alpaca 一致。修复之前已入账的 1.0325e-9 差额仍然存在，等第 2 步处理或手动确认。
- 发现的问题（没有在本任务修改）：
  - 用户如果卖出账本显示的全部数量，会比 Alpaca 的持仓多 1e-9（已修复，见上）。
  - 管理页的对账差异只显示 8 位小数，1e-9 的差额显示成 `0.00000000`。
  - 打开订单详情对话框后，后台页面的对话框遮罩不会消失（关闭动画不运行），挡住了撤单按钮；页面在前台时不受影响。
- 结束后：ledger / market-data / order 已切回 alpaca-mock，没有再清空数据。之后对账会出现 mock 与 PLATFORM 之间的差异，这是预期的。

---

## P5 阶段验收

- [x] 浏览器下市价 / 限价单、撤单、查看历史
- [x] 场景 1、2、3（order 部分）、4、5、12 自动化测试通过
- [x] 契约测试通过
- [x] 真实模拟盘联调通过，对账恒等式成立
- [x] Grafana 交易大盘有数据

**阶段验收说明（2026-12-08，alpaca-mock；模拟盘部分见 P5-T12）：**
- **测试**：`./gradlew build integrationTest --continue` 通过：JVM 单元测试 888 个、集成测试 227 个、契约测试 26 个（按各模块 `build/test-results` 统计），没有失败和跳过。输入没有变化的任务复用了之前通过的结果；order（P5-T11 修改后）和 ledger（手续费取整修改后）的集成测试是本次会话重新跑的。
- **关键场景**（集成测试）：
  - 场景 1：`OrderRecoveryIntegrationTest`；
  - 场景 2：order `TradeUpdatesIntegrationTest`、ledger `OrderEventsIntegrationTest`；
  - 场景 3（order 部分）：`OrderLeaderFailoverIntegrationTest`；
  - 场景 4：`OrderRejectedScenarioTest`；
  - 场景 5：`OrderPlacementIntegrationTest`、`ConcurrentFreezeScenarioTest`；
  - 场景 12：`OrderSubmitIntegrationTest`、risk `RiskGrpcIntegrationTest`。
- **契约测试**：ledger 内部接口（生产方 `contract.OrderTest`、`contract.AccountTest`，消费方 order / account 的 `LedgerClientContractTest`），`order.events`（生产方 order `contract.LedgerTest`，消费方 ledger `OrderEventsContractTest`）。
- **浏览器**：E2E（`pnpm -C web e2e`）2 个场景通过，其中交易场景覆盖市价买入、成交、余额变化和限价单撤单。订单历史页（列表、"已撤单"筛选）在浏览器里手动检查过。P5-T12 中市价单、限价单和撤单也都是在交易页上完成的。
- **真实模拟盘**：见 P5-T12。3 笔订单与 Alpaca 一致；对账只有 BTC −1.0325e-9 一条差异，原因是 Alpaca 按每笔成交向上取整手续费，已解释并修复（之后的成交按同样规则估算）。这条差异保持 `OPEN`，等 design.md 5.4.5 第 2 步的每日手续费调整处理。
- **Grafana**：交易大盘（`trading.json`）最近 6 小时各面板都有数据：
  - 下单数、成交笔数、成交额（按交易对）、状态分布、拒单原因、UNKNOWN 0；
  - 下单延迟 P50 约 0.11 s / P99 约 0.80 s（含模拟盘）；
  - Alpaca P99（market-data / order / ledger）。
  - 令牌桶拒绝没有发生，所以面板为空。
- **开发库**：ledger 不变式 1–3 的违反行数都是 0；订单 3 笔 `FILLED`、2 笔 `CANCELED`，没有停在中间状态的订单；ledger、order 的 Outbox 全部 `SENT`。P5-T12 之后切回了 mock，但没有再清空数据，所以和 alpaca-mock 的定时对账会出现差异，这是预期的。
- **已知问题（之后处理）**：
  - 管理页的对账差异只显示 8 位小数；
  - 后台页面关闭订单详情对话框后遮罩不消失（见 P5-T12）；
  - 每日手续费调整（design.md 5.4.5 第 2 步）在计划里还没有对应任务。（2026-12-10：已补为 P8-T09，已实现。）
