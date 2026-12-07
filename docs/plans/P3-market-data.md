# P3 行情链路

**目标：** 接入实时行情，经 Kafka 分发、落库、聚合，并推送到浏览器；行情连接具备 Leader 选举与故障切换能力。

**前置条件：** P2 完成。

**阶段结束时能看到：**
- 浏览器行情列表页实时跳动 5 个交易对的价格、24 小时涨跌和走势小图；
- 交易页显示可切换周期的 K 线、实时订单簿和最新成交；
- 同时运行两个 market-data 实例，杀掉 Leader 后 30 秒内另一个接管，K 线没有缺口；
- Kafka UI 中看到各行情 Topic 的消息；Grafana"行情"大盘 v0 有数据。

**需要的 Compose profile：** `core`、`mq`（本阶段新增）、`obs`、`mock`

---

## P3-T01 Compose `mq`：Kafka、Apicurio、Kafka UI

**目标：** 本地消息基础设施可用。

**实现要点：**
- Kafka 4.x 单节点 KRaft（堆 512MB），Apicurio Registry 3.x（存储使用 PostgreSQL `apicurio` schema，堆 256MB），Kafka UI（kafbat，连 Apicurio 解码 Avro）。镜像固定版本、arm64。
- `scripts/kafka-topics.sh`：按 design.md 6.2 创建全部 Topic（分区 6、保留时间按表），以及对应的 `.DLT`；可重复执行。

**验证：**
```bash
scripts/dev.sh up core mq
scripts/kafka-topics.sh
```
浏览器打开 Kafka UI（http://localhost:8089）看到全部 Topic 及分区、保留配置；打开 Apicurio（http://localhost:8088）UI。

**停止条件：** 找不到 arm64 镜像。

**Checklist：**
- [x] 镜像固定版本且为 arm64
- [x] Topic 配置与 design.md 6.2 一致
- [x] 内存占用更新到 `docs/verification/memory.md`

**完成记录（2026-12-06）：** 镜像 `apache/kafka:4.4.0`、`apicurio/apicurio-registry:3.3.6` + `apicurio/apicurio-registry-ui:3.3.6`（3.x 控制台是单独镜像，8088 上同时代理 API `/apis/`）、`kafbat/kafka-ui:v1.5.1`。Kafka 关闭了自动建 Topic。Kafka UI 解码 Avro 的配置已就绪，要到 P3-T02 有 Avro 消息后才能实际验证。细节见 `docs/verification/compatibility.md` P3-T01，内存见 `docs/verification/memory.md` P3-T01。

---

## P3-T02 事件契约：Avro、Apicurio、Kafka 公共库

**目标：** 建立全项目共用的事件定义和 Kafka 配置。

**实现要点：**
- `libs/events-schema`：Avro Gradle 插件生成 Java 类；本阶段定义行情事件 `MarketTrade`、`MarketQuote`、`OrderBookSnapshot`、`Bar`；公共字段 `eventId`、`eventType`、`occurredAt`、`producer`；金额字段使用 `decimal` 逻辑类型（precision 38，scale 18）。
- `libs/common-kafka`：
  - 生产者 / 消费者默认配置（Apicurio `AvroKafkaSerializer` / `AvroKafkaDeserializer`、按 Topic 命名策略、`acks=all`、幂等生产者）；
  - 消息头工具：trace 上下文、`x-leader-epoch`、`x-backfill`；
  - 失败重试 + 死信主题的默认配置；
  - 消费幂等支持：`consumed_event` 表的 MyBatis 实现放在 `libs/common-mybatis`，`common-kafka` 提供"在业务事务内登记事件 ID"的工具方法。
- `scripts/schema-register.sh`：把 `.avsc` 注册到 Apicurio，并为每个 Topic 设置 `BACKWARD` 兼容规则；CI 中加入兼容性检查步骤（对比 main 分支）。

**验证：**
```bash
./gradlew :libs:events-schema:build :libs:common-kafka:integrationTest
scripts/schema-register.sh
```
集成测试（Testcontainers Kafka + Apicurio）：生产一条 `MarketTrade`，消费后字段与金额精度一致；故意提交一个不兼容的 Schema 修改，注册被拒绝。

**Checklist：**
- [x] 金额精度端到端保持不变
- [x] 不兼容 Schema 被拒绝
- [x] 消费幂等工具有测试
- [x] 死信主题配置生效（处理失败的消息进入 `.DLT`）

**完成记录（2026-12-06）：**
- 事件字段参照 Alpaca 行情消息（starter 的 `TradeTick`、`QuoteTick`、`OrderbookUpdate`、`MinuteBar`）：`MarketTrade`（symbol、time、price、size、tradeId、takerSide）、`MarketQuote`（bid/ask 价格与数量）、`OrderBookSnapshot`（bids / asks 价位列表）、`Bar`（timeframe、startTime、OHLC、volume、可空的 vwap 和 tradeCount）。`occurredAt` 是生产者创建事件的时间，Alpaca 的行情时间放在 `time` / `startTime`；时间精度为微秒。**用户确认后已写入 design.md 6.2。**
- 服务不自动注册 Schema，只由 `scripts/schema-register.sh` 注册并设置 `BACKWARD`；死信主题沿用源 Topic 的 Schema。CI 新增 `schema-compatibility` 任务：把 main 的 Schema 注册到临时 Apicurio，再用 `--dry-run` 检查当前提交。
- `consumed_event` 的建表 SQL 在 `libs/common-mybatis` 的 `db/fragments/consumed_event.sql`，使用方服务复制到自己的 Flyway 脚本。
- P3-T01 中没能验证的"Kafka UI 解码 Avro"已验证（Compose 加了 `KAFKA_CLUSTERS_0_DEFAULTVALUESERDE`）。
- 细节和踩到的坑见 `docs/verification/compatibility.md` P3-T02。

---

## P3-T03 market-data 服务骨架与资产元数据

**目标：** 建立 market-data 服务，提供可交易资产与精度规则。

**实现要点：**
- `services/market-data`，标准目录结构，另有服务特有目录 `stream/`、`orderbook/`、`push/`（本任务只建 controller / service / model / mapper）。端口 8082。
- Flyway：`asset_meta`（交易对、状态、最小下单量、数量步长、价格步长、最小下单金额、更新时间）。
- 同步任务：启动时与每日一次（ShedLock）从 Alpaca 拉取资产，写库并刷新缓存；缓存为 Caffeine（本地）+ Redis，变更时通过 Redis Pub/Sub 广播失效。
- 接口 `GET /api/assets`：返回默认订阅交易对的元数据。
- gateway 增加路由 `/api/assets/**`、`/api/market/**` → market-data。
- Prometheus 目标加入 market-data。

**验证：**
```bash
./gradlew :services:market-data:bootRun        # 连 mock
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/assets | jq
```
预期：返回 5 个交易对及精度规则（值与 P2-T09 记录一致）。

**Checklist：**
- [x] 两级缓存与失效广播有测试
- [x] 同步任务只在一个实例执行（ShedLock）
- [x] 路由经网关可访问

**完成记录（2026-12-06）：**
- 连哪个 Alpaca 由 profile 决定：`ALPACA_TARGET` 默认 `mock`（`application-mock.yml` 指向 alpaca-mock），`ALPACA_TARGET=paper` 才用 starter 默认的模拟盘地址（P3-T12）。和 alpaca-probe 的 `--target` 一致。Key 始终从 Vault 读（AppRole `market-data`）。
- `asset_meta` 只保存 USD 交易对（用户账户只有 USD）；Alpaca 不再列出、或不可交易的交易对置为 `INACTIVE`。最小下单金额 Alpaca 的资产接口里没有，取 Nacos `market-data.assets.min-order-notional`（10 USD，P2-T09 实测）。
- 两级缓存：Caffeine（10 分钟）→ Redis `md:asset:{symbol}`（JSON，1 小时）→ 数据库；变更提交后删除 Redis 键并在 `md:assets:invalidate` 广播，各实例清除本地缓存；Redis 不可用时直接读数据库。两个新 Redis 键已写入 design.md 6.3。
- 同步任务 `job/AssetSyncJob`：启动后在后台同步一次（失败按 2、4、8… 秒重试 5 次），之后每天 00:05 UTC；每次都要拿 ShedLock 锁 `asset-sync`，拿不到就跳过，运行后其他实例 1 分钟内也跳过。调用 Alpaca 前申请 `BACKGROUND` 令牌。
- 验证：连 alpaca-mock 启动后同步 5 个交易对，经网关 `GET /api/assets`（alice 的令牌）返回 200 和 5 个交易对，精度与 P2-T09 一致（如 BTC/USD 最小下单量 0.000022899、步长 1e-9、最小金额 10），带网关的 `X-RateLimit-*` 头；Redis 中出现 5 个 `md:asset:*`（TTL 3600 秒）。
- 其他产出：`.run/market-data.run.xml`、`http/market-data.http`、Nacos `market-data.yaml`（`subscriptions` 默认 5 个交易对）、gateway 路由 `/api/assets/**`、`/api/market/**` 和文档路由、Prometheus 目标 8082。

---

## P3-T04 公共库：Leader 选举与 Fencing

**目标：** 提供 market-data 和 order 共用的 Leader 选举能力。

**实现要点：**
- `libs/common-leader`：基于 Spring Integration `LockRegistryLeaderInitiator` + `JdbcLockRegistry`；锁表 `INT_LOCK` 与 `leader_epoch` 表由使用方服务的 Flyway 创建（库中提供 SQL 片段）。
- 当选时：从 `leader_epoch` 取递增 epoch；发布 `LeaderGrantedEvent(role, epoch)`；失去时发布 `LeaderRevokedEvent`。
- 提供 `LeaderOnly` 注解或开关，供"只在 Leader 上运行"的组件使用。
- 优雅停机时主动释放锁。
- 指标 `leader_change_total{role}`、当前是否为 Leader 的 Gauge。

**验证：** 集成测试启动两个应用上下文共享同一 PostgreSQL：只有一个成为 Leader；关闭它后另一个在锁超时内当选，epoch 加 1；优雅停机时立即交接。

**Checklist：**
- [x] 同一时刻只有一个 Leader（测试断言）
- [x] epoch 单调递增
- [x] 优雅停机立即交接

**完成记录（2026-12-06）：**
- `libs/common-leader`：Spring Integration 7.1.3 的 `LockRegistryLeaderInitiator` + `JdbcLockRegistry`（只依赖 `spring-integration-jdbc`，不用 `spring-boot-starter-integration`）。服务依赖它、有 DataSource 就自动参加选举；角色默认 `spring.application.name`，可用 `crypto-trading.leader.role` 改；锁 TTL 10 秒、Leader 每 1 秒续期、其他实例每 0.5 秒尝试（`crypto-trading.leader.*`）。
- 当选时先在 `leader_epoch` 中把该角色的 epoch 加 1（`UPDATE ... RETURNING`），再发布 `LeaderGrantedEvent(role, epoch)`；失去时发布一次 `LeaderRevokedEvent(role, epoch)`。`LeaderState` 提供 `isLeader()` / `epoch()`。`@LeaderOnly` 用在 void 方法或类上（Spring AOP 代理，不需要 AspectJ），不是 Leader 时直接返回。
- **优雅停机的顺序**：Spring Integration 自己停止时是先释放锁、再通知候选者，新 Leader 可能在旧 Leader 停止工作前就开始。`LeaderElection`（`SmartLifecycle`，最先停止）改为：先发布 `LeaderRevokedEvent`（监听器停止工作）→ 停止选举线程 → 删除本实例的锁记录。
- 建表 SQL 在 `libs/common-leader` 的 `db/fragments/leader.sql`（`INT_LOCK` 照抄 Spring Integration 的 PostgreSQL 脚本，加上 `leader_epoch`），使用方服务复制到自己的 Flyway 脚本。
- 指标：`leader_change_total{role}`（本实例当选次数）、`leader_active{role}`、`leader_epoch{role}`，已补进 design.md 9.3。
- 集成测试（两个应用上下文 + 一个独立 JVM，共用 Testcontainers PostgreSQL，连续 3 次通过）：任一时刻最多一个 Leader、锁表最多一条有效记录；Leader 优雅停机后另一个实例 **107 ms** 接管（锁 TTL 20 秒），epoch +1，旧 Leader 的 Revoked 事件早于新 Leader 的 Granted 事件；`kill -9` 独立 JVM 中的 Leader 后 **4.0 秒**接管（锁 TTL 4 秒），epoch +1；连续 4 次让出 Leader，各实例收到的 epoch 严格递增。

---

## P3-T05 行情接入与发布

**目标：** Leader 连接行情 WebSocket，把行情发到 Kafka 和 Redis。

**实现要点：**
- `stream/`：成为 Leader 时启动 `MarketDataStream`，失去 Leader 时关闭。
- 订阅列表来自 Nacos `market-data.yaml` 的 `subscriptions`（默认 5 个交易对），变更时发送差量订阅。
- 成交、报价、分钟 K 线分别发到 `md.trades`、`md.quotes`、`md.bars.1m`（key = symbol），消息头带 `x-leader-epoch`。
- 最新价写 Redis `md:last:{symbol}`（Hash：价格、时间；24 小时涨跌在 P3-T07 补齐）。
- 下游统一工具：丢弃 epoch 小于已见最大值的消息。

**验证：** 连 mock：Kafka UI 中三个 Topic 持续有消息；`redis-cli HGETALL md:last:BTC/USD` 持续变化；在 Nacos 删掉一个交易对，该交易对消息停止且连接未断开。

**Checklist：**
- [x] 只有 Leader 发送
- [x] 订阅差量更新不断线
- [x] epoch 过滤工具有测试

**完成记录（2026-12-06）：**
- `stream/MarketStreamManager`：收到 `LeaderGrantedEvent` 时按 `market-data.subscriptions` 设置交易对并启动 starter 的 `MarketDataStream`，`LeaderRevokedEvent` 时关闭；Nacos 改了 `subscriptions`（`EnvironmentChangeEvent`）就调用 `setSymbols`，由 starter 只发差量。订阅列表直接从 `Environment` 绑定，不读 `MarketDataProperties`（它的重新绑定可能晚于这个监听器）。
- `stream/MarketDataPublisher`（流的监听器）：成交、报价、分钟 K 线转成 `MarketTrade` / `MarketQuote` / `Bar` 发到 `md.trades` / `md.quotes` / `md.bars.1m`，key = 交易对，消息头 `x-leader-epoch`；发送前检查本实例仍是 Leader。发送是异步的，失败只计数（`md_publish_failed_total{topic}`）和记日志，不重试；market-data 的生产者 `max.block.ms` 设为 2 秒，Kafka 不可用时不会长时间卡住流的线程。消息计数 `md_messages_total{type,symbol}`。
- `stream/LastPriceWriter`：流线程只在内存里记下每个交易对最新的成交，每 250 ms 把有变化的写入 Redis `md:last:{symbol}`（Hash：`price`、`time`）。
- 下游统一工具 `LeaderEpochFilter`（common-kafka）：丢弃 epoch 小于已见最大值的消息；没有消息头的消息保留。**P3-T07 修正**：最初按 Topic 记录、注册为单例 bean，结果被 Spring Boot 套到了所有监听器上并互相影响；现在按分区记录、每个监听器一个实例，用法改为 `@KafkaListener(filter = LeaderEpochFilter.FOR_LISTENER)`，见 P3-T07 完成记录。
- 其他：Topic 名常量 `com.cryptotrading.events.Topics`（events-schema）；Flyway `V2__leader_election.sql`（`INT_LOCK`、`leader_epoch`）；NullAway 把生成的 Avro 类（`com.cryptotrading.events`）当作未标注代码，可空字段才能设为 null。
- 验证（连 alpaca-mock，两个实例 8082 / 8092）：
  - 8082 当选（epoch 1），连接并订阅 5 个交易对的 4 个频道；Kafka UI 中三个 Topic 持续有消息（报价约 20 条/秒，回放里成交较少），按 Schema 解码，key 是交易对，消息头 `x-leader-epoch: 1`；`md:last:*` 的时间持续更新。
  - 8092 没有当选：`leader_active=0`，不建连接、不发消息，资产同步被 ShedLock 跳过。
  - 在 Nacos 删掉 DOGE/USD：日志只有 `unsubscribe: [DOGE/USD]`，服务端确认 4 个交易对；之后 20 秒内其他交易对 +571 条、DOGE +0；恢复后只发 `subscribe: [DOGE/USD]`，DOGE 继续增长；整个过程只建立过一次连接。
  - 优雅停止 8082：Nacos 客户端先注销实例并等 10 秒（Nacos 自己的优雅停机），之后 8082 结束任期、关闭行情连接、释放锁，0.5 秒后 8092 当选（epoch 2）并连上 mock（mock 每个 Key 只允许一条连接，没有被拒），之后的消息带 `x-leader-epoch: 2`。这 10 秒里 8082 仍是 Leader，行情没有中断。

---

## P3-T06 订单簿重建

**目标：** 在 Leader 上维护每个交易对的本地订单簿。

**实现要点：**
- `orderbook/`：每个交易对 bids 降序、asks 升序两棵 `TreeMap<BigDecimal, BigDecimal>`；快照整体替换，增量逐价位更新，数量为 0 删除。
- 每 200ms 把前 20 档写入 Redis（`md:book:{symbol}:bids/asks`）并发布 `md.orderbook`（合并发布）。
- 重连后全量重建。
- 校验任务（ShedLock，每 5 分钟）：REST 拉取最新订单簿与本地前 10 档比较，超过阈值计数 `md_orderbook_check_failed_total` 并强制重建。

**验证：** 单元测试覆盖快照、增量、删除价位；连 mock 后 Redis 中订单簿持续更新；mock 注入"断开 WebSocket"后订单簿被重建。

**Checklist：**
- [x] 增量处理正确（单元测试）
- [x] 合并发布频率符合 200ms
- [x] 校验任务能发现并修复偏差（测试中人为篡改本地订单簿）

**完成记录（2026-12-06）：**
- `orderbook/LocalOrderBook`：bids 降序、asks 升序两棵 `TreeMap`；快照整体替换，增量逐价位设置，数量为 0 删除（`100.0` 和 `100.00` 是同一价位）；第一次快照之前、或失效之后的增量丢弃（`md_orderbook_updates_ignored_total`）。所有方法 `synchronized`（流线程写、发布线程和校验任务读）。
- `orderbook/OrderBooks`（行情流监听器）：`r = true` 的消息重建，其余是增量；`onConnected()`（重连成功）让所有订单簿失效，等新订阅后的快照（design.md 5.2.3 的"全量重建"）。重建计数 `md_orderbook_rebuild_total{symbol,reason}`（`snapshot` / `check`）。订阅变化时只保留仍订阅的交易对；失去 Leader 时清空。
- `orderbook/OrderBookPublisher`：每 200 ms（`market-data.orderbook.publish-interval`）把有变化的订单簿的前 20 档写入 Redis `md:book:{symbol}:bids/asks`（ZSet，score = 价格，member = `价格:数量`，MULTI 中删除后整体写入）并发布 `OrderBookSnapshot` 到 `md.orderbook`（带 epoch）。
- `job/OrderBookCheckJob`：每 5 分钟，**只在 Leader 上运行**（`@LeaderOnly`，只有 Leader 有本地订单簿；只用 ShedLock 的话可能由非 Leader 拿到锁，什么都查不了）并加 ShedLock 锁 `orderbook-check`。一次 REST 调用（`latest/orderbooks`，`BACKGROUND` 令牌）取回所有交易对，比较前 10 档：REST 价位在本地缺失的比例超过 0.5，或本地买一 ≥ 卖一，就计数 `md_orderbook_check_failed_total{symbol}` 并用 REST 快照替换本地订单簿。判定规则补进了 design.md 5.2.4。
- `@LeaderOnly` 与 `@Scheduled` 一起用已验证（common-leader 新增测试：调度器经代理调用，非 Leader 时不执行）。
- 验证（连 alpaca-mock）：Redis 中 5 个交易对的 `md:book:*` 各 20 档并持续变化；`md.orderbook` 每个交易对最多 5 条/秒（BTC 3.3 条/秒，其他交易对更新少）；`POST /admin/faults/disconnect` 断开后 1.1 秒重连，5 个订单簿全部失效并按新快照重建（重建计数各 +1），Redis 继续更新；校验任务（本次运行设为 30 秒）对 mock 每次 "5 books, 0 rebuilt"。集成测试覆盖：Redis 内容与顺序、100 次增量（约 1 秒）只发约 5 条消息且最后一条是最新状态、非 Leader 不发布、人为篡改的订单簿被校验发现并修复、非 Leader 不调用 REST。

---

## P3-T07 K 线落库、聚合与历史接口

**目标：** 分钟 K 线落库，聚合出多周期 K 线，提供历史查询和缺口回填。

**实现要点：**
- Flyway：`bar_1m` 为 TimescaleDB 超表；`bar_agg`（5m / 15m / 1h / 1d）。
- 消费 `md.bars.1m` 写入 `bar_1m`（幂等：主键 symbol + 时间）。
- Kafka Streams：按 symbol 窗口聚合出 5m / 15m / 1h，发到 `md.bars.agg` 并落库；1d 由 TimescaleDB 连续聚合生成。
- `md:last:{symbol}` 补充 24 小时涨跌（取 24 小时前的收盘价）。
- 接口 `GET /api/market/{symbol}/bars?tf=1m|5m|15m|1h|1d&from&to`（`symbol` 为 `BTC-USD` 格式），`GET /api/market/{symbol}/snapshot`。
- **缺口回填：** 当选 Leader 时读取 `md:bars:last-ts:{symbol}`，用 REST 补拉缺失分钟 K 线并发送（`x-backfill=true`）。

**验证：** `curl` 历史接口返回连续 K 线；手动停止 market-data 2 分钟后再启动，查询这段时间的 1m K 线没有缺口。

**Checklist：**
- [x] 超表与连续聚合创建成功
- [x] 聚合结果与 1m 数据一致（测试）
- [x] 回填后无缺口
- [x] 历史接口经网关可访问

**完成记录（2026-12-07）：**
- **用户决定（2026-12-07）：** design.md 6.1 写的 `bar_agg（连续聚合）` 与 5.2.1 / 本计划（Kafka Streams 聚合后落库）冲突，拆成两个对象：`bar_agg` 为普通超表，存 Kafka Streams 的 5m / 15m / 1h；另建连续聚合 `bar_1d`（由 `bar_1m` 生成 1d）。K 线表不带审计列，作为例外写进 design.md 6.1。
- Flyway：`V3__bars.sql`（`bar_1m`、`bar_agg` 两个超表）、`V4__bar_1d.sql`（连续聚合 + 每 10 分钟刷新最近 3 天的策略，实时聚合打开）；连续聚合不能在事务里创建，用 `V4__bar_1d.sql.conf`（`executeInTransaction=false`）。TimescaleDB 的函数在 `public`，SQL 里写全名（`public.time_bucket` 等）。
- 落库 `listener/BarListener`（消费组 `market-data-bar-store`）：`md.bars.1m` → `bar_1m`，`md.bars.agg` → `bar_agg`，都是 upsert（主键 symbol + 开始时间），重复和回填都安全。
- 聚合 `aggregation/BarAggregationTopology`（Kafka Streams，application id `market-data-bars`，所有实例分担分区）：按 K 线开始时间作为事件时间开窗（对齐 UTC，和 `time_bucket` 一致），每个窗口按分钟保存（同一分钟再来一次是替换，不会重复计数），宽限 6 小时（回填进得来；P3-T12 改为回填上限 + 1 小时，见那里的记录）；窗口每变化一次就发一次（当前 5m K 线每分钟更新）；窗口存储放内存（不用 RocksDB 的本地内存）、靠 changelog 恢复；状态用自定义二进制格式（不经注册中心）。
- `GET /api/market/{symbol}/bars?tf&from&to&limit`（1m 读 `bar_1m`，5m / 15m / 1h 读 `bar_agg`，1d 读 `bar_1d`；默认最近 500 根，最多 1500）、`GET /api/market/{symbol}/snapshot`（Redis 的最新价、24 小时涨跌和订单簿）。错误码 `INVALID_SYMBOL`、`INVALID_TIMEFRAME`、`INVALID_TIME_RANGE`、`SYMBOL_NOT_FOUND`。
- 24 小时涨跌：`md:last:{symbol}` 增加 `open24h`、`change24h`、`changePercent24h`；参考价是 24 小时前那一分钟的收盘价，历史不足时取最早一根的开盘价，每个交易对每分钟查一次库。
- 缺口回填 `stream/BarBackfill`：当选时**先**读 `md:bars:last-ts:{symbol}`（在行情流启动之前，否则新 K 线会把它推到当前时间），再启动行情流，后台用 REST 补拉 `last-ts + 1 分钟` 到上一完整分钟，最多 24 小时，带 `x-backfill=true` 发出。`last-ts` 用 Lua 脚本只前进不后退（回填和实时 K 线同时在写）。
- **验证中发现并修复的问题（四处，都与 epoch 过滤有关）：**
  1. `LeaderEpochFilter` 按 Topic 记录最大 epoch：消费者追赶时，一个分区已读到 epoch 4、另一个分区还有 epoch 1 的旧消息，后者被当成"旧 Leader 的消息"丢掉。改为按分区记录。
  2. 一个过滤器实例被多个消费者共用：同一分区上进度不同的消费者互相抬高最大值。改为每个监听器一个实例；Kafka Streams 里每个任务一个。根源是第 3 点。
  3. Spring Boot 4 会把上下文中唯一的 `RecordFilterStrategy` bean 设到默认的监听器容器工厂上，于是**所有**监听器（包括没写 `filter` 的）都在过滤、共用一个实例。现在不再把过滤器注册成 bean，改为工厂 bean `leaderEpochFilters`，监听器写 `@KafkaListener(filter = LeaderEpochFilter.FOR_LISTENER)`（SpEL，每个监听器新建一个）；测试断言默认工厂上没有过滤器。
  4. （同一次排查）Kafka Streams 默认把输入消息的消息头复制到输出，聚合 K 线带上了触发它的分钟 K 线的 `x-leader-epoch`；重新处理旧数据时发出的聚合结果就被当成过期消息。拓扑在输出前去掉 `x-leader-epoch` / `x-backfill`，`md.bars.agg` 的监听器也不做 epoch 过滤（聚合结果不是 Leader 发的）。
- 验证（连 alpaca-mock）：
  - Flyway 在开发库上建好两个超表和 `bar_1d`；Kafka Streams 进入 RUNNING；`bar_1m` 收齐 5 个交易对的分钟 K 线（包括 Kafka 里此前积压的），`bar_agg` 和 `bar_1d` 有数据；`md:last` 带 24 小时涨跌，`md:bars:last-ts:*` 随 K 线前进。
  - **停 2.5 分钟再启动**（15:17:29 停止、15:20 启动，停止前最后一根是 15:15）：新 Leader（epoch 5）回填 15:16–15:19；15:00–15:21 范围内每个交易对数据库 22 根，与 mock REST 的 22 根完全一致，没有缺口。
  - 修复后重置 Kafka Streams 应用和落库消费组、全部重算：已结束的 85 个窗口（5m 60 个、15m 20 个、1h 5 个）与用 SQL 从 `bar_1m` 按 `time_bucket` 算出的结果**逐个相同**（开、高、低、收、量、笔数）。14:39–15:33 范围内与 mock 相比只缺 14:52 一根：那是 P3-T06 重启时留下的（当时还没有回填），之后的停机都已回填。
  - 经网关（alice 的令牌）：5 个周期的 `/api/market/BTC-USD/bars` 都返回 200；1m 在 15:00–15:22 返回 15:00 到 15:21 共 22 根、无缺口；`/snapshot` 返回最新价、24 小时涨跌（+0.5831%）和买卖各 20 档；未知交易对 404 `SYMBOL_NOT_FOUND`，`tf=2m` 400 `INVALID_TIMEFRAME`；带网关的限流头。
  - 集成测试：超表、连续聚合和刷新策略存在；同一分钟写两次只有一行；3 天分钟数据经接口取 1 小时无缺口；1d 在实时聚合和物化后都与分钟数据一致；5m 读写；快照接口；错误码。单元测试：拓扑（两个交易对两小时随机分钟数据，打乱顺序、20 个重复分钟、1 个旧 epoch 分钟）的结果与独立计算一致；输出不带 Leader 消息头；回填的范围、上限、失去 Leader 时停止；历史接口参数和错误；24 小时涨跌。

---

## P3-T08 浏览器推送

**目标：** market-data 所有实例向浏览器推送行情。

**实现要点：**
- `push/`（WebFlux WebSocket，与 Servlet 部分分开端口或使用同一 Reactor Netty 端口，按 Boot 4 支持方式实现；如两种栈不能共存于同一服务，**停止并报告**）。
- `POST /api/ws-ticket`：生成 30 秒有效的一次性票据（Redis），绑定用户 ID。
- WebSocket 连接：`/ws?ticket=...`，经 gateway 转发；协议按 design.md 7.3（`subscribe` / `unsubscribe` / `ping`；频道 `ticker:`、`book:`、`bars:<symbol>:<tf>`、`user:*`）。
- 每个实例以独立消费组消费 `md.*`，按 symbol 保存最新值；合并推送：ticker 和 bars 每连接每交易对每 250ms 最多一次，订单簿每 500ms 一次；慢客户端只保留最新值。
- 用户私有频道的投递通道（Redis Pub/Sub `push:user:{userId}`）先搭好，P4 / P5 发送真实数据。
- 指标：`push_ws_connections_current`、`md_e2e_latency_seconds`（Alpaca 时间戳 → 推送发出）。

**验证：** 用 `websocat` 连接（先取票据）并订阅 `ticker:BTC/USD`，看到每秒约 4 条；同一票据第二次使用被拒绝；30 秒后票据失效。

**停止条件：** Boot 4 下 Servlet 与 WebFlux WebSocket 无法在同一服务内按设计共存。

**Checklist：**
- [x] 票据一次性且 30 秒过期
- [x] 合并推送频率正确
- [x] 慢客户端不拖慢其他连接（测试）
- [x] 经 gateway 可连接

**完成记录（2026-12-07）：**
- **停止条件未触发：** WebFlux WebSocket 经 Servlet 适配器（`TomcatHttpHandlerAdapter`，映射 `/ws/*`）和 Spring MVC 共用 8082 端口；只加 `spring-webflux` 依赖，握手用 `StandardWebSocketUpgradeStrategy`（Spring Framework 7 没有 `TomcatRequestUpgradeStrategy`）。细节见 `docs/verification/compatibility.md` P3-T08。
- 票据：`POST /api/ws-ticket` → `{"ticket","expiresIn":30}`，Redis `push:ticket:{ticket}`（值为用户 ID，30 秒），握手时 `GETDEL`。`/ws` 在 market-data（common-web 新增 `crypto-trading.security.anonymous-paths`）和 gateway 都是匿名路径；gateway 新增路由 `market-data-ws`（`Path=/ws`，不限流），`/api/ws-ticket` 并入 market-data 的 API 路由，gateway.yaml 已发布到 Nacos。
- `push/`：`MarketPushConsumer`（每个实例一个随机消费组 `market-data-push-<uuid>`，从末尾读，Leader 的消息按 epoch 过滤，失败只记日志、不进 DLT；不会推送比已推送的更早的 K 线）、`PushHub`（频道 → 连接，保存每个频道的最新值，新订阅立即收到）、`PushSession`（`offer` 不阻塞：ticker / bars 按频道只留最新、每 250ms 一次，订单簿每 500ms 一次；私有消息和回复按顺序排队，超过 256 条以 1013 关闭）、`UserChannelRelay`（持有用户连接时订阅 Redis `push:user:{userId}` 并原样转发 `user:*` 消息）、`TickerReferences`（每 10 秒读 `md:last:*` 的 `open24h`，ticker 的 `chg24h` 按每笔成交计算）。停机时以 1001 关闭所有连接。
- 协议补充写进 design.md 7.3：`chg24h` 是百分比（4 位小数，与快照接口一致，示例改为 `"1.2300"`）、K 线消息格式、`1d` 不推送、错误消息 `INVALID_CHANNEL` / `TOO_MANY_CHANNELS` / `INVALID_MESSAGE`、关闭码 1001 / 1013、经 gateway 时无效票据表现为打开后 1002 关闭。
- 指标：`push_ws_connections_current`、`md_e2e_latency_seconds`（channel = `ticker` / `book`；订阅时补发的缓存值不计入）。
- 测试：单元测试 `PushSessionTest`、`PushHubTest`（虚拟时间：每秒 20 笔成交 → 每秒 4 条 ticker、2 条订单簿；一个连接完全不读，另一个照常收齐，慢连接恢复后只收到最新值）、`ChannelsTest`、`PushFramesTest`、`PushMetricsTest`、`MarketPushConsumerTest`、`WsTicketControllerTest`，common-web `ExtraAnonymousPathsTest`；集成测试 `push/PushIntegrationTest`（真实 WebSocket + Redis：票据一次性、2 秒 TTL 下过期、每秒 20 笔 → 3～4.5 条/秒、ping / 错误、用户频道只发给本人的所有连接、断开后注销）。`./gradlew build integrationTest` 通过。
- 手工验证（alpaca-mock + gateway，alice 的令牌）：`POST /api/ws-ticket` 经 gateway 返回 200（无令牌 401），Redis TTL 30；用票据经 gateway 连上，10 秒内收到 ticker、订单簿（1.9 条/秒，20 档）、`bars:BTC/USD:1m` / `5m`、pong；同一票据再用：直连 market-data 握手 401，经 gateway 打开后 1002 关闭；票据 31 秒后：直连 401。Redis `PUBLISH push:user:<用户>` 的消息实时到达该用户的连接。
- 未能在 mock 上看到"每秒约 4 条"：mock 录制数据里 BTC/USD 约 10 秒一笔成交（加速回放会写入时间超前的假 K 线，没有做），合并上限由上面的单元测试和集成测试验证。对着 mock 测到的 `md_e2e_latency_seconds` 约 6 秒，是 mock 按整分钟平移时间戳的余数。本机没有 websocat（`brew install websocat` 需要用户自己执行），验证用 Node 自带的 WebSocket 客户端。

---

## P3-T09 前端：行情列表页

**目标：** 首页显示实时行情列表。

**实现要点：**
- `shared/composables/useMarketStream`：全局唯一连接；按频道引用计数订阅 / 退订；断线自动重连并重新订阅（重新取票据）；推送数据写入非响应式缓冲区，`requestAnimationFrame` 每帧合并一次再写入 `shallowRef`。
- `modules/market`：行情列表（交易对、最新价、24 小时涨跌、24 小时走势小图）；涨跌颜色按用户偏好；价格按资产精度格式化（decimal.js + `Intl.NumberFormat`）。
- 测试：MSW 模拟 WebSocket 消息，验证合并渲染和颜色切换。

**验证：** 浏览器首页看到 5 个交易对实时跳动；切换涨跌颜色立即生效；断开网络 10 秒再恢复，数据继续更新。

**Checklist：**
- [x] 引用计数订阅正确（离开页面后退订）
- [x] 断线重连可用
- [x] 数字等宽、不抖动

**完成记录（2026-12-07）：**
- **用户决定（2026-12-07）：** 首页 `/` 保持公开；行情接口和 WebSocket 票据都要求登录（design.md 8.2 不变），所以未登录时只显示欢迎横幅和"登录后查看实时行情"的提示，不建立连接；登录后显示行情列表（原来登录后的"你的设置"按钮去掉）。
- `shared/composables/useMarketStream.ts`：`MarketStream`（全局一个实例，登录时启用、退出时关闭）+ `useMarketChannel<T>(channel)`。频道引用计数：第一个使用者发 `subscribe`，最后一个释放时发 `unsubscribe`；没有频道 10 秒后关闭连接。消息先进普通 Map 缓冲，每帧（`requestAnimationFrame`）把每个频道的最新值写进它的 `shallowRef`。断线后按 1s、2s、4s…（上限 30s，±20% 抖动）重连，每次重新取票据并重新订阅全部频道；每 15 秒 ping，40 秒没有任何消息就主动断开重连（网络断了连接可能不报关闭）；浏览器 `online` 事件立即重连。协议类型 `TickerData` / `BookData` / `BarData` 也在这个文件里。
- `modules/market`：`MarketTable`（`GET /api/assets` 的顺序）、`MarketRow`（先显示快照 `/snapshot` 的价格和涨跌，之后用推送的 ticker；点击进入 `/trade/BTC-USD`）、`SparkLine`（`/bars?tf=15m` 最近 24 小时 96 根收盘价 + 实时价，每分钟刷新；颜色按 24 小时涨跌方向）、`StreamStatusBadge`（实时 / 连接中 / 重新连接中）。没有成交的交易对（mock 里的 DOGE/USD）显示"—"。
- `shared/utils/decimal.ts`（decimal.js 10.6.0）：价格按交易对固定小数位显示（≥1 两位，≥0.01 四位，否则八位，不超过 `priceIncrement` 的位数），向零截断；`Intl.NumberFormat` 直接格式化十进制字符串（不经过浮点）。涨跌百分比 `+1.23%`，颜色用 `text-up` / `text-down`（随 `data-price-color` 切换）。数字列 `tabular-nums`。
- **契约修正（common-web）：** springdoc 把 `BigDecimal` 写成 `number`，而 JSON 实际是字符串（design.md 7.1），生成的前端类型因此不对。新增 `DecimalAsStringModelConverter`，金额在 OpenAPI 中是 `{"type":"string","format":"decimal"}`；重新生成了 `web/src/shared/api/types.ts`。
- **gateway：** Spring Cloud Gateway 5 默认只允许同源页面打开 WebSocket（其他 Origin 403，防跨站 WebSocket 劫持）。gateway.yaml 增加 `spring.cloud.gateway.server.webflux.websocket.allowed-origins: [http://localhost:5173]`（与 CORS 一致，启动时读取），已发布到 Nacos；`http://evil.example` 仍是 403。
- 测试：`decimal.spec.ts`（6）、`useMarketStream.spec.ts`（7，MSW `ws.link`：只在登录且有频道时连接、引用计数、一帧合并 10 条消息只触发一次更新、忽略未订阅频道、换票据重连并重新订阅、取票据失败时继续重试、退出时关闭）、`MarketView.spec.ts`（6：未登录不请求、快照 → 推送更新、无成交显示"—"、涨跌颜色与偏好切换、离开页面退订、中文）；E2E 冒烟测试增加"首页列出 5 个交易对、WebSocket 状态为 open"（E2E 现在也需要 market-data、`mq`、`mock`）。前端测试 68 个、`pnpm -C web build`、`./gradlew build` 通过。
- 手工验证（浏览器面板，alice，alpaca-mock）：首页 5 个交易对，状态"实时"，BTC/USD 价格随推送变化，桌面宽度显示走势小图；切换 `data-price-color` 后同一涨幅单元格从 `oklch(0.68 0.19 25)`（红）变为 `oklch(0.7 0.16 155)`（绿）；价格列 `font-variant-numeric: tabular-nums`。断线：停掉 gateway 10 秒，期间取票据失败（连接被拒），恢复后用新票据重连，状态回到"实时"、价格继续更新。离开首页 10 秒后 market-data 的 `push_ws_connections_current` 从 1 变为 0。

---

## P3-T10 前端：交易页（行情部分）

**目标：** 交易页的行情区域可用，下单面板留到 P5。

**实现要点：**
- `modules/trade`：路由 `/trade/:symbol`。
- K 线：TradingView Lightweight Charts（保留其要求的署名）；周期切换（1m / 5m / 15m / 1h / 1d）；先加载历史，再拼接实时 K 线。
- 订单簿：买卖各 20 档表格 + ECharts 深度图。
- 最新成交列表。
- 下单面板区域显示"即将推出"。

**验证：** 浏览器打开 `/trade/BTC-USD`，K 线实时更新、切换周期正常；订单簿和成交实时刷新。

**Checklist：**
- [x] 历史与实时 K 线无缝衔接
- [x] 深度图与订单簿一致
- [x] 中英文、亮暗主题正常

**完成记录（2026-12-07）：**
- **用户决定（2026-12-07）：** "最新成交"原来没有数据来源（`ticker` 每 250ms 只留最新一笔、没有数量和方向，成交不落库）。新增推送频道 `trades:<symbol>`：每 250ms 把这段时间内的全部成交作为一个列表发出（每批最多 50 笔），各实例在内存里保留每个交易对最近 50 笔，订阅时先发这些；不加表、不加 REST。已写进 design.md 7.3。
- 后端（market-data `push/`）：`Frame.Kind.TRADES`；`PushSession` 按频道累积成交（超过 50 笔丢掉更早的），每个 tick 拼成一条 `{"ch":"trades:...","data":[...]}`；`PushHub` 保存最近 50 笔供新订阅者；`MarketPushConsumer` 每笔成交同时发 ticker 和 trade。前端 `MarketStream` 把列表频道同一帧内的多批合并（其他频道仍是"只留最新值"）。
- `modules/trade`（`/trade/:symbol`，`/trade` 跳到 `/trade/BTC-USD`，周期在 `?tf=`）：
  - K 线：Lightweight Charts 5.3.0（`CandlestickSeries` + 成交量 `HistogramSeries`），保留 TradingView 署名 logo，组件注释里带署名声明（Apache 2.0 的要求）。数据由 `utils/candles.ts` 的 `CandleModel` 合并：先 `/bars?tf&limit=500` 的历史，再用推送的 K 线替换同一开始时间的 K 线（当前周期的 K 线每次变化都会再推），用 ticker 价格移动当前 K 线或开下一根（K 线到达后用准确值替换，已画出的较早 K 线用 `update(candle, true)`）。`1d` 不推送，用 `bars:<symbol>:1m` 合并进当天的日 K 线（按 UTC 日，迟到的分钟不改收盘价；当天成交量只在新的一天从推送累计，已有的日 K 线保留历史接口的成交量）。时间轴和十字线用本地时间（日线显示 UTC 日期），与页面其他时间一致。
  - 订单簿：买卖各 20 档（卖盘在上、最优价靠近价差行），累计量和深度底纹用 decimal.js 计算；先显示快照接口的订单簿，收到推送后替换。深度图用 ECharts 6.1.0（按需引入 `LineChart` / `Grid` / `Tooltip` / `CanvasRenderer`），数据来自同一份累计量（`utils/depth.ts` 的 `depth` / `depthSeries`）。
  - 最新成交：`trades:<symbol>`，最新在前，最多 50 行，按主动方向着色。
  - 下单区域显示"即将推出"（P5）。
  - 图表颜色从设计令牌读取（`shared/utils/cssColor.ts` 用 canvas 把 oklch 换成 rgba），主题或涨跌颜色变化时重新应用。
- 测试：后端 `PushSessionTest`（+2：一批成交按顺序合并、慢客户端只保留最后 50 笔）、`PushHubTest`（+1：新订阅者收到最近 50 笔）、`PushFramesTest`（+1）、`ChannelsTest`、`MarketPushConsumerTest`（+1）；前端 `candles.spec.ts`（7：历史前忽略、替换最后一根、追加与插入、tick 移动与开新 K 线、已完成分钟的 K 线替换 tick 生成的 K 线、日线由分钟合并、日线 tick 按 UTC 日）、`depth.spec.ts`（3）、`chartTime.spec.ts`（3）、`TradeView.spec.ts`（8，图表库用假实现记录调用：快照、订阅的频道、历史后接推送不留缺口、切换周期换历史和频道、订单簿与深度图数字一致、最新成交顺序与颜色、未知交易对、中文）、`useMarketStream.spec.ts`（+1：列表频道一帧内合并）；测试工具 `render()` 增加 `signedIn`。E2E 增加交易页步骤（K 线画布、订单簿两侧、深度图、署名链接、切换 5m）。前端测试 90 个，`./gradlew build`、market-data 集成测试通过。
- 手工验证（浏览器面板，alice，alpaca-mock）：`/trade/BTC-USD` 显示 K 线（时间轴为本地时间）、20 档订单簿、深度图、最新成交和"即将推出"的下单区域；观察 80 秒，最新 K 线随推送推进（最新价标签 45219.87 → 45235.79），右侧没有缺口；切换 5 分钟后 URL 变为 `?tf=5m` 并重新加载历史；模拟系统亮色主题后图表网格、文字和涨跌色随之切换。热更新（HMR）后图表可能显示旧状态，刷新即可，生产构建不受影响。

---

## P3-T11 Leader 故障切换与行情大盘（关键场景 3 的行情部分）

**目标：** 验证多实例下的 Leader 切换，并在 Grafana 中能看到。

**实现要点：**
- IntelliJ 运行配置 `.run/market-data-2.run.xml`（端口 8092）；Prometheus 目标加入第二个实例。
- 集成测试：两个实例 + mock，杀掉 Leader（非优雅），断言 30 秒内另一个当选、`md.bars.1m` 在切换期间的数据经回填后连续。
- Grafana"行情"大盘 v0：各交易对消息速率、端到端延迟、Leader 所在实例与切换次数、WebSocket 重连次数、订单簿校验失败、推送连接数。

**验证：** 手动运行两个实例，在终端 `kill -9` Leader 进程；浏览器行情不中断（短暂停顿可接受）；Grafana 中看到 Leader 切换。

**Checklist：**
- [x] 集成测试通过
- [x] 手动演练通过
- [x] 大盘以文件形式提交

**完成记录（2026-12-07）：**
- 集成测试 `failover/LeaderFailoverIntegrationTest`：两个 market-data 实例和 alpaca-mock 都是独立的 JVM 进程（`ChildProcess`），中间件用 Testcontainers（TimescaleDB、Redis、Kafka 4.4.0、Apicurio 3.3.6，测试前像脚本一样建 Topic、注册 Schema）。实例用服务自己的运行时 classpath 启动（Gradle 以系统属性 `failover.service-classpath` 传入；不用测试套件的 classpath，否则组件扫描会捡到其他集成测试的 `@TestConfiguration`）；mock 用它的可执行 jar（alpaca-mock 新增 `bootJarElements` 配置，系统属性 `failover.alpaca-mock-jar`）。没有用 Docker 镜像：mock 镜像目前只有 arm64（P9-T01 才加 amd64），CI 跑不了。
  - 过程：A 当选后启动 B；测试直接读 `md.bars.1m`，按 A 的第一根实时 K 线算出"K 线在分钟结束后多久到达"，在下一根到达前 3 秒 `destroyForcibly`（kill -9）A，于是这根 K 线一定没被旧 Leader 收到。断言：30 秒内 B 当选且 epoch 更大；这根 K 线由 B 回填（`x-backfill`，B 的 epoch）；从 A 的第一根到 B 的第一根实时 K 线之间，`md.bars.1m` 包含 mock 的全部分钟 K 线（BTC/USD、ETH/USD）。
  - 实测：接管 9.8 秒（锁 TTL 10 秒），epoch 1 → 2，漏掉的 02:29 分钟 K 线被回填，两个交易对 02:28～02:30 无缺口。单个测试约 3 分钟（K 线按真实时间每分钟一根）。
- `.run/market-data-2.run.xml`：`bootRun --args='--server.port=8092'`；Kafka Streams 的状态目录本来就按端口区分。`deploy/compose/prometheus/targets/services.json` 加 8092；plan.md 端口表注明第二个实例。
- 大盘 `deploy/grafana/dashboards/market-data.json`（Market Data，uid `market-data`）：Leader 所在实例、epoch、范围内切换次数、实例数、浏览器连接数；按实例的 Leader 时间线（state timeline）；回填 K 线数；各交易对 / 各类型消息速率（`md_messages_total`）；端到端延迟 P50 / P99；Alpaca 行情流消息速率与重连次数；各实例浏览器连接数；订单簿校验失败与重建次数；交易对变量；每次 Leader 切换在所有面板上画标注线。design.md 9.1 中的"推送合并比例"没有对应指标，v0 不做；design.md 9.3 补了大盘用到的 `md_messages_total`、`md_backfill_bars_total`、`md_orderbook_check_failed_total` / `md_orderbook_rebuild_total`，`md_ws_reconnect_total` 的标签补上 `stream`。
- 手工演练（`core mq obs mock`，8082 与 8092 两个实例，浏览器面板登录 admin 打开 `/trade/BTC-USD` 和 Grafana）：
  - 第一次 `kill -9` Leader 8082：8092 在 10 秒后当选（epoch 15 → 16），行情流重新连接。下一根分钟 K 线还没发出，由新连接收到，所以回填 0 根。
  - 第二次 `kill -9` 8092：它同时是 Leader 和浏览器推送连接所在的实例。页面在 1.4 秒后重连到 8082（在页面里包装 `WebSocket` 记录消息时间）；8082 在 9 秒后当选（epoch 17），订单簿推送停了约 8 秒（无 Leader 的时间），然后恢复为每秒 2 次。这段回放成交很少，最新价没有变化。
  - Grafana：Leader 时间线显示 8082 → 8092 → 8082，标注线和"Leader changes = 2"与之一致，其他面板都有数据。端到端延迟停在直方图上限 30 秒，原因是 mock 按整分钟平移回放时间戳（这次的余数约 46 秒，分钟 K 线也晚约 46 秒到达，见 compatibility.md P3-T08），连真实行情时才有意义。
  - 浏览器面板被隐藏时页面不会刷新（`requestAnimationFrame` 暂停），这时看不出数据是否在更新，所以演练用页面里记录的消息时间作为依据。
- 顺带修复 `BarsIntegrationTest` 日线测试的偶发失败（2026-12-07，用户同意）：TimescaleDB 的刷新策略（窗口为前 3 天到前 1 小时，每 10 分钟）在测试期间运行过一次以后，watermark 移到当天，过去的日期只从物化结果读取：没刷新过的天返回不了，刷新过的天是旧值。手动刷新不会把 watermark 移回去。现在测试开头故意先跑一次策略任务（`run_job`），过去三天在显式刷新这个时间范围后再比较；实时聚合改用当天的 K 线检查（策略永远不会物化当天）。连续运行 3 次都通过。

---

## P3-T12 切换到真实行情

**目标：** 用真实 Alpaca 模拟盘行情运行完整链路。

**实现要点：** 停止 `mock` profile，market-data 使用 Vault 中的真实 Key；按 design.md 10.6 的约定，同一时间只有一个环境连真实 Alpaca。

**验证：** 浏览器中行情与 Alpaca 网页显示的价格一致；运行 30 分钟无异常断线（或断线后自动恢复）；记录 Q6 额度相关的观察到 `alpaca-findings.md`。

**Checklist：**
- [x] 真实行情显示正确
- [x] 30 分钟稳定性观察已记录

**完成记录（2026-12-07）：**
- **切换步骤**：
  - 先优雅停止 market-data，再停掉 alpaca-mock 容器（`docker stop crypto-trading-alpaca-mock-1`）。确认没有其他进程连接模拟盘，EC2 环境还不存在。
  - 然后用 `ALPACA_TARGET=paper ./gradlew :services:market-data:bootRun` 启动。Key 来自 Vault（AppRole `market-data`）。
  - 启动后 profile 为 `paper`，当选 Leader（epoch 18），行情流订阅 5 个交易对。
- **用户决定（2026-12-07）：mock 的行情数据清掉，再回填 24 小时真实数据。**
  - 删除 `market.bar_1m`（1,120 行）和 `bar_agg`（360 行），刷新 `bar_1d`。
  - 删除 Redis 的 `md:last:*` 和 `md:book:*`，把 `md:bars:last-ts:*` 设为 24 小时前。`asset_meta` 保留。
  - 新 Leader 回填了每个交易对 1,439 根真实分钟 K 线（每个交易对一次 REST 请求）。
  - 观察结束时每个交易对 1,471 根、没有缺口。
- **发现：回填超过宽限期（6 小时）时，共用分区的交易对聚合不全。**
  - ETH/USD 和 DOGE/USD 都在 `md.bars.1m` 的分区 5。
  - 回填按交易对依次进行：ETH 先发到当前，这个分区的流时间就到了现在。DOGE 早于 6 小时的分钟随后被 Kafka Streams 当作过期窗口丢弃（日志约 12,800 条 `Skipping record for expired window/segment`）。
  - 结果：DOGE 的 5m/15m/1h 只从 6 小时前开始；`bar_1m` 和日线不受影响。
  - 其他交易对拿到了完整的 24 小时，只是因为回填在第一根实时 K 线到达之前就结束了。实时 K 线一旦先到，任何交易对超过 6 小时的回填都会被丢弃。
  - 回填不超过 6 小时（设计中的正常情况）时没有影响。
  - **已修复（2026-12-07，用户同意）：**
    - 宽限不再单独配置（删除 `market-data.bars.aggregation-grace`），改为 `BarAggregationTopology.graceFor(backfill-max)`，即回填上限加最大窗口 1 小时，默认 25 小时。回填能发出的每一分钟都会被聚合，与交易对的回填顺序、实时 K 线是否先到无关。
    - 内存代价很小：每个交易对每个周期的窗口保留约 25 小时的分钟数据，5 个交易对、3 个周期合计约 2.2 万条。
    - 新增测试 `BarAggregationTopologyTest`：
      - 先来一根"现在"的实时 K 线，再回填 24 小时前起 90 分钟的另一个交易对，断言它的 1h、5m K 线都在。用原来的 6 小时宽限时这个测试失败。
      - 另有一个测试断言 `graceFor(24h) = 25h`。
    - 修复 DOGE：
      - 把 `md:bars:last-ts:DOGE/USD` 改回 2026-12-06T03:11:00Z，并临时用 `--market-data.bars.backfill-max=26h` 启动一次。
      - DOGE 重新回填 1,486 根，日志中没有任何过期警告（修复前约 12,800 条）。
      - 现在 5 个交易对的 5m/15m/1h 都从 2026-12-06 03:00 开始。
      - DOGE 的 24 个完整小时 K 线与用 SQL 从 `bar_1m` 独立计算的开高低收量全部一致。
- **价格一致性**：
  - 浏览器 `/trade/BTC-USD` 的订单簿前 3 档和 `alpaca-probe --target=paper book BTC/USD`（REST）在 1 秒内逐档一致，价格和数量都相同。
  - 最新价 46,902.54 和 24 小时涨跌 +6.58% 与 Redis `md:last` 一致（24 小时前开盘 44,003.45）。
  - K 线显示回填的真实历史，没有缺口。
  - 没有登录 Alpaca 网页控制台对比：需要用户本人的账号，REST 是同一个数据源。
- **30 分钟稳定性**（03:13:30–03:43:37 UTC，每 30 秒采样）：
  - 没有断线或重连，日志中没有 ERROR，一直是 Leader。
  - K 线 150 根，一根不少。
  - 一次订单簿校验请求连接失败，0.1 秒后自动重试成功。
  - 详细数据写入 `alpaca-findings.md` 的 "Q6 补充"。

---

## P3 阶段验收

- [x] 浏览器行情列表与交易页行情区实时更新
- [x] K 线历史与实时衔接、无缺口
- [x] Leader 故障切换自动恢复（自动化测试 + 手动演练）
- [x] Kafka UI 与 Grafana 行情大盘有数据
- [x] `./gradlew build integrationTest` 通过（starter 测试的偶发超时已修复，见下）

**阶段验收说明（2026-12-07，真实模拟盘行情，market-data 单实例）：**
- **浏览器**（admin 登录，页面可见）：
  - 交易页 `/trade/BTC-USD`：10 秒内订单簿变化 4 次；最新成交列表是真实成交，最新一笔与页头价格一致（47,111.21）。
  - 行情列表：20 秒内 BTC 从 47,111.21 变为 47,120.90，ETH 的 24 小时涨跌也更新了。
  - LTC、DOGE 显示"—"：最新价只来自成交，重启以来模拟盘上这两个交易对一笔成交都没有（P3-T12 的 30 分钟观察中也是 0 笔）。这是现有设计的行为，不是故障。
- **K 线**：P3-T10 验证了历史与实时的衔接；P3-T12 回填后 5 个交易对的分钟 K 线连续 24.5 小时没有缺口，修复后 5m/15m/1h 也都完整。
- **故障切换**：见 P3-T11（集成测试两次通过，接管约 10 秒；手动演练两次，浏览器 1.4 秒重连）。
- **Kafka UI**（`localhost:8089`，经它的 API 检查）：
  - `md.*` 五个 Topic 都有数据（`md.quotes` 约 50 万条、`md.orderbook` 4.1 万、`md.bars.agg` 2.7 万、`md.bars.1m` 1 万、`md.trades` 713），所有 `.DLT` 为空。
  - 消费组 `market-data-bars`、`market-data-bar-store`、推送组都是 STABLE，积压 5～48 条。
  - 消息按 Apicurio 的 Schema 解码为 Avro（`md.trades-value`，id 6）。最新一条是真实成交 BTC/USD 47,201.821，带 `x-leader-epoch: 20`。
- **Grafana 行情大盘**：P3-T11 截图确认面板有数据。这次在 Prometheus 中执行与面板相同的查询：
  - 消息速率 BTC 6.9 条/秒，其余 0.5～1.3 条/秒。
  - Leader 为 mini:8082，浏览器连接 2 个。
  - 真实行情的端到端延迟：ticker P50 0.32 秒、P99 0.43 秒；订单簿 P50 0.47 秒、P99 0.89 秒，低于 design.md 9.4 的 2 秒告警线。
  - 浏览器面板这次打不开 Grafana 页面（导航被拒绝），所以没有截图。
- **构建与测试**：
  - `./gradlew build integrationTest`（使用缓存）通过：集成测试 8 个模块 77 个，0 失败。
  - 用 `--rerun-tasks` 不用缓存重跑：集成测试 77 个和前端 90 个全部通过，单元测试 483 个中有 2 个失败，都在 `libs/alpaca-spring-boot-starter`。`AlpacaMarketDataApiTest` 的两个测试：一个 `HttpTimeoutException`，一个读取响应体失败。
  - 单独重跑这个模块 3 次：前两次通过，第三次换成 `TradeUpdatesStreamTest`（awaitility 等待 5 秒超时）失败。
  - 这是 P2 代码中依赖时间的测试不稳定，与 P3 的改动无关，但会让 CI 偶发失败。
- **修复 starter 测试的偶发失败（2026-12-07，用户同意）：**
  - **原因一（REST）：** `AlpacaApiTestSupport` 把所有测试的请求超时都设成 500 ms（原本只是为了让"慢响应算不可用"的测试跑得快）。机器繁忙时，冷启动的 JVM 和 WireMock 处理第一个请求就可能超过 500 ms，正常响应也会超时（`HttpTimeoutException: Request cancelled`）；如果超时发生在读响应体时，就是 "Error while extracting response"。
    - 修复：默认超时改为 5 秒。只有两个超时测试（`readTimeoutIsUnavailable`、`slowMarketDataIsUnavailable`，响应延迟 2 秒）用 `SHORT_TIMEOUT`（300 ms）自建客户端。
    - `AlpacaResilienceTest.queriesAndOrdersHaveDifferentTimeouts` 中要求成功的下单，订单超时从 1.5 秒改为 5 秒（响应延迟 700 ms）。
  - **原因二（WebSocket）：**
    - 第一次全量重跑时 swap 用了 6.7 GB：Compose、market-data、Vite、浏览器，加上 Gradle 并行的测试 JVM 和 Testcontainers，线程可能被卡住几秒，于是 5 秒的 `await` 偶尔超时。
    - 只用 CPU 压满全部 12 核时，连续 10 轮都无法复现，所以 CPU 负载本身不是原因。
    - 修复：
      - 流测试的等待上限统一为 `StreamTestSupport.AWAIT`（30 秒），`StreamHealthTest` 和 `AlpacaResilienceTest` 也改为 30 秒。条件满足时等待立即结束，所以正常运行不变慢。
      - `MarketDataStreamTest.reconnectsWithBackoffAndSubscribesAgain` 原来用"重连延迟不超过 1 秒"间接检查失败计数被重置。现在改为直接断言 `consecutiveFailures()` 为 0，上限放宽到 5 秒，下限 150 ms 不变（仍然检查退避）。
  - **验证：**
    - starter 单独重跑 5 次全部通过。
    - 在和失败时相同的环境里（Compose、market-data 在运行，swap 7.9 GB）用 `./gradlew build integrationTest --rerun-tasks` 全量重跑：单元测试 483 个、集成测试 77 个、前端 90 个，全部通过，用时 4 分 54 秒。

