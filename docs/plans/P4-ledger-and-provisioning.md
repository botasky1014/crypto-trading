# P4 账本与开户

**目标：** 实现复式记账账本、PLATFORM 资金池、新用户开户划拨和平台总额对账。

**前置条件：** P3 完成。

**阶段结束时能看到：**
- 新用户首次登录后，资产页显示 1,000 USD；
- 管理员页面看到 PLATFORM 资金池余额、已分配总额、可再开户人数和最近一次对账结果；
- 资金池不足时新用户余额为 0 并出现提示，管理员补发后余额实时更新；
- Grafana"平台资金"大盘 v0 有数据。

**需要的 Compose profile：** `core`、`mq`、`obs`、`mock`

---

## P4-T01 Outbox 公共组件

**目标：** 提供"业务数据与待发消息同一事务写入、再异步投递"的通用组件。

**实现要点：**
- 放在 `libs/common-mybatis`（表与写入）和 `libs/common-kafka`（投递）：
  - `outbox` 表 SQL 片段（id、topic、key、payload、headers、状态、重试次数、下次尝试时间、创建时间）；
  - `OutboxWriter`：在当前事务中写入一条待发消息；
  - 投递线程：`SELECT ... FOR UPDATE SKIP LOCKED` 批量取出，发送到 Kafka，成功标记完成；失败按指数退避重试；超过上限告警；多实例可同时运行。
- 投递时保留 trace 上下文到消息头。
- 已发送记录按天清理（保留 3 天）。

**验证：** 集成测试：业务事务回滚时消息不发送；投递中断后重启能继续；两个实例并发投递不重复（每条消息只发送一次，消费端去重兜底）。

**Checklist：**
- [x] 回滚不发送
- [x] 并发投递不重复
- [x] 失败重试与告警指标可见

**完成记录（2026-12-07）：**
- common-mybatis：表片段 `db/fragments/outbox.sql`（按计划的字段，另加 `payload_type`、`last_error`、`sent_at`）、`OutboxWriter`（只能在事务里写）、`OutboxStore`。
- common-kafka：服务调用 `EventOutbox.publish(topic, key, event[, headers])`，事件以 Avro single-object 编码存储；`OutboxDispatcher` 在服务有 `outbox` 表时自动启动（每个实例一个线程，`crypto-trading.outbox.*` 可调）。每批一个数据库事务：锁定 → 发送 → 标记 `SENT` 或记下次尝试时间（指数退避 1 秒起、上限 5 分钟，一直重试）；崩溃时事务回滚，消息由下一次轮询重发（至少一次，消费端按 `eventId` 去重）。
- **同一 key 按写入顺序投递**（BalanceChanged、审计事件都需要）：每批先用 `FOR UPDATE SKIP LOCKED` 锁各 key 的第一条待发消息，再锁这些 key 后面的消息；前面还有未发消息（在别的实例手里或在等重试）的消息不会被取走。所以不同 key 分散到各实例并行，同一 key 只由一个实例按顺序发送；一条失败后，同 key 后面的消息等它重试。
- 写入时把当前 trace 上下文（`traceparent`）存进消息头，投递时以它为父 span 发送（`outbox send`）；没有 Micrometer Tracing 时（P8 之前）不做任何事。
- 已发送的记录每小时清理一次，保留 3 天。
- 指标：`outbox_sent_total{topic}`、`outbox_send_failed_total{topic}`、`outbox_pending_current`、`outbox_stuck_current`（失败次数 ≥ `alert-attempts`，默认 10，同时记 ERROR 日志）、`outbox_oldest_pending_seconds`。告警规则文件在 P8 加（design.md 9.4"Outbox 卡住"）。
- 验证：`./gradlew :libs:common-mybatis:integrationTest :libs:common-kafka:integrationTest` 全部通过。`OutboxStoreTest`（11 个）：事务外写入被拒、回滚不留记录、`SKIP LOCKED` 下两个实例分到不同 key、同 key 后续消息等待、失败退避与阻塞、统计、清理。`OutboxIntegrationTest`（6 个，PostgreSQL + Kafka 4.4.0（关闭自动建 Topic）+ Apicurio）：回滚的事件不发送；Topic 不存在时重试、`outbox_send_failed_total` 增加、`outbox_stuck_current` 变为 1，建 Topic 后送达并归零；模拟崩溃的实例持锁时消息不发出、事务结束后按顺序送达；第二个 Spring 应用作为第二个实例并发投递 20 个 key × 30 条，600 条恰好各收到一次、每个 key 顺序正确、两个实例都发送了消息；trace 上下文从业务事务传到消息头和 `outbox send` span。连续运行 3 次稳定。细节见 `docs/verification/compatibility.md` P4-T01。

---

## P4-T02 ledger 服务骨架与 PLATFORM 初始化

**目标：** 建立 ledger 服务和账本表，以 Alpaca 账户实际资产初始化资金池。

**实现要点：**
- `services/ledger`，标准目录结构，另有服务特有目录 `projection/`（P7 使用）。端口 8085。
- Flyway：`account_balance`、`balance_freeze`（design.md 的 `freeze`，FREEZE 是 PostgreSQL 保留字）、`ledger_entry`、`reconcile_diff`、`outbox`、`audit_outbox`（P6 使用，表先建好）、`consumed_event`、`shedlock`；字段按 design.md 5.4.1，金额 `NUMERIC(38,18)`，`CHECK (available >= 0 AND frozen >= 0)`。
- **PLATFORM 初始化：** 启动时如果 `user_id = '0'` 没有任何余额行，则从 Alpaca 拉取账户现金与全部持仓，记 `BALANCE_INIT` 分录（对方账户为 `EXTERNAL`）。只执行一次（ShedLock + 幂等检查）。在代码中标注 `// AUDIT: BALANCE_INIT`。
- 接入 starter（读 Vault 中的 Key）、Nacos、observability。

**验证：** 连 mock 启动：`account_balance` 中出现 `user_id = '0'` 的 USD 及各币余额，与 mock 账户一致；重启不重复初始化。

**Checklist：**
- [x] 表结构与 design.md 一致
- [x] 初始化只执行一次
- [x] 余额与 Alpaca（mock）一致

**完成记录（2026-12-07）：**
- 用户决定（已写入 design.md 5.4.1）：`user_id` 为 Keycloak `sub`（`VARCHAR(64)`），PLATFORM 为 `'0'`（risk proto 的 `user_id` 相应改为 string）；`order_id` 为 `BIGINT`；分录类型新增 `BALANCE_INIT`；冻结单状态 `ACTIVE` / `CLOSED`，对账差异状态 `OPEN` / `CONFIRMED`；`audit_outbox` 结构与 `outbox` 相同；PLATFORM 的 USD 取账户 `cash`。
- 冻结表名为 `balance_freeze`：`FREEZE` 是 PostgreSQL 保留字，`CREATE TABLE freeze` 直接报语法错误。`ledger_entry` 有触发器拒绝 `UPDATE` / `DELETE`（只追加）。
- `services/ledger`（8085）：Nacos `ledger.yaml`、Vault AppRole `ledger`、Prometheus 目标、`.run/ledger.run.xml`。有 `outbox` 表，P4-T01 的投递线程随服务启动。
- PLATFORM 初始化：`job/PlatformInitJob` 在启动后由后台线程执行（失败退避重试 `ledger.platform-init.startup-attempts` 次），每次拿 ShedLock 锁 `platform-init`；`PlatformServiceImpl` 先读 Alpaca（`BACKGROUND` 令牌，事务外），再在一个事务里再次检查并写入余额行和一笔 `BALANCE_INIT` 分录（每资产 PLATFORM.AVAILABLE +qty、EXTERNAL −qty，`ref_type = ALPACA_ACCOUNT`）。持仓 `BTCUSD` 映射为资产 `BTC`。
- common-mybatis 新增 `UuidTypeHandler`（MyBatis 没有 UUID 的类型处理器），由 `CommonMybatisAutoConfiguration` 为所有服务注册。
- 验证：`./gradlew build` 通过；`./gradlew :services:ledger:integrationTest` 6 个通过（初始化一次且分录平衡、不变式 1 / 3 成立、重跑不再调用 Alpaca；4 个实例同时启动只初始化一次；Alpaca 失败不写任何数据、下次成功；空账户也视为已初始化；分录只追加；CHECK / 唯一约束）。连 alpaca-mock 实际启动（`scripts/dev.sh up core mq mock` + `bootRun`）：mock 重置后为 100000 USD、0.5 BTC、5 ETH，`account_balance` 中 `user_id = '0'` 的三行与之一致，6 条分录按资产求和为 0；重启后日志为 `PLATFORM already initialized`，余额行、分录数不变（3 / 6 / 1 笔）。Prometheus 抓到 8085（`up` = 1），服务已注册到 Nacos。

---

## P4-T03 记账核心与不变式

**目标：** 实现全部记账操作，保证四条不变式。

**实现要点：**
- `PostingService`：一次过账 = 一个 `tx_id` + 若干分录（借贷和为 0，否则拒绝）+ 对应余额的条件更新（`UPDATE ... SET available = available - ? WHERE user_id=? AND asset=? AND available >= ? AND version = ?`，影响行数为 0 则失败回滚），全部在一个本地事务中。
- 操作（service 方法，各自写分录类型）：`allocate`（PLATFORM → 用户）、`reclaim`、`dust`、`freeze`、`unfreeze`、`settleTrade`（买 / 卖）、`chargeFee`、`adjustFee`、`reconcileAdjust`。本阶段对外只用到 `allocate`、`freeze`、`unfreeze`，其余在 P5 / P6 接入，但现在实现并测试。
- 每次余额变化写 Outbox 事件 `BalanceChanged`（Avro，Topic `ledger.events`，key = userId）。
- 重要修改处标注 `// AUDIT: <编码>`。
- 测试：
  - jqwik 属性测试：随机生成一串划拨 / 冻结 / 解冻 / 成交 / 手续费操作，断言不变式 1–3 始终成立；
  - 并发测试：同一用户 50 个线程同时冻结，余额不为负、冻结总额不超过可用余额。

**验证：**
```bash
./gradlew :services:ledger:test :services:ledger:integrationTest
```

**Checklist：**
- [x] 不平衡的过账被拒绝
- [x] 属性测试覆盖全部操作类型
- [x] 并发测试通过
- [x] 每次余额变化都产生 `BalanceChanged`

**完成记录（2026-12-07）：**
- 用户决定（已写入 design.md 5.4.4、5.4.5、6.2）：`BalanceChanged` 每个变化的余额一条；成交用同一用户的 `EXTERNAL` 分录配平，超出冻结的成交额从可用余额扣；条件更新不比较版本号（与上面"实现要点"里的 `version = ?` 不同：那样 50 个并发冻结大多会因版本冲突失败，而不是因为余额不足）；同一订单的相同冻结请求幂等，参数不同返回 `FREEZE_CONFLICT`。
- `service/PostingService`（过账核心）+ `service/LedgerService`（9 个操作）。余额行按需创建（`INSERT ... ON CONFLICT DO NOTHING`），按 `(user_id, asset)` 顺序 `UPDATE ... RETURNING` 条件更新，再写分录，最后为每个变化的余额写 Outbox 事件。P4-T02 的 PLATFORM 初始化也改为经过 `PostingService`（同样产生事件）。
- 事件：`libs/events-schema` 的 `ledger/BalanceChanged.avsc`，`Topics.LEDGER_EVENTS`，已加入 `scripts/schema-register.sh`，并在 Compose 的 Apicurio 中注册（`ledger.events-value` 版本 1，BACKWARD）。
- `// AUDIT:` 标注：`FUNDS_ALLOCATE`、`FUNDS_RECLAIM`、`FUNDS_DUST`、`FUNDS_FREEZE`、`FUNDS_RELEASE`、`FEE_ADJUST`、`BALANCE_ADJUST`（成交和手续费是高频变更，按 design.md 5.9.1 不审计）。
- jqwik 1.10.2 加入版本目录（JUnit 6 平台上可用，见 `docs/verification/compatibility.md` P4-T03）。
- 测试中发现并修复：重置归还（`reclaim`）先锁用户行、过账再锁 PLATFORM 行，与划拨的加锁顺序相反，40 个交叉转账的并发测试里出现死锁；现在一次按过账的顺序锁住 PLATFORM 和用户的行。
- 验证：`./gradlew :services:ledger:test :services:ledger:integrationTest` 全部通过（单元 3 个，集成 17 个）。
  - `LedgerInvariantsPropertyTest`（jqwik，真实 PostgreSQL）：150 组随机序列、每组 10–60 个操作，共 2776 个操作，覆盖全部 9 种操作，每种至少成功 19 次（统计检查要求 ≥ 10）；每组结束后不变式 1–3 成立，冻结余额等于各冻结单剩余之和，冻结单状态与金额一致，每个余额行的事件数等于它的版本号且最后一条事件与余额相同。约 8 秒。
  - `LedgerServiceIntegrationTest`（10 个）：不平衡 / 超过 18 位小数 / 跨资产配平的过账被拒且不写入；余额不足按 `INSUFFICIENT_BALANCE` / `INSUFFICIENT_PLATFORM_FUNDS` 拒绝并回滚；冻结幂等与冲突；买入分两笔成交、手续费、解冻（再次解冻无操作）；成交超出冻结从可用余额扣；卖出；手续费调整、零头、归还、对账调整；50 个线程同时冻结同一用户 30 USD（余额 1000）恰好成功 33 个，余额不为负；40 个线程交叉划拨 / 零头 / 归还不死锁、USD 总额不变。
  - `./gradlew build` 通过。

---

## P4-T04 服务间认证与内部接口

**目标：** 服务之间通过 Keycloak 客户端凭证调用 `/internal/**` 接口。

**实现要点：**
- Keycloak realm 增加 confidential client `svc-account`、`svc-order`（P5 用）、`svc-strategy`（P7 用），client_credentials；client scope `internal.ledger`、`internal.order`、`internal.strategy`，按 design.md 8.1 授予。client secret 写入 `.env.local` 并由 Vault 提供给服务。
- `libs/common-web`：`/internal/**` 要求对应 scope；提供带 client_credentials 令牌的 HTTP Interface 客户端构建工具（自动获取与缓存令牌）。
- ledger 内部接口：
  - `POST /internal/accounts/{userId}/provision`（幂等：已开户直接返回当前余额）；
  - `POST /internal/freezes`、`DELETE /internal/freezes/{orderId}`（P5 使用）。
- gateway 不路由 `/internal/**`（测试断言）。

**验证：** 用 `svc-account` 的令牌调用 provision 成功；用用户令牌调用返回 403；经 gateway 访问 `/internal/...` 返回 404。

**Checklist：**
- [x] scope 校验生效
- [x] 令牌自动获取与缓存
- [x] gateway 不暴露内部接口
- [x] realm 文件已更新，客户端密钥不在仓库中

**完成记录（2026-12-07）：**
- Keycloak：client scope `internal.ledger` / `internal.order` / `internal.strategy`；confidential client `svc-account`（三个 scope）、`svc-order`（`internal.ledger`）、`svc-strategy`（`internal.order`），只开 client_credentials，默认 scope 只有 `basic` 和授予的 internal scope（令牌里没有 realm 角色）。`scripts/keycloak-service-clients.sh` 在运行中的 Keycloak 里幂等地创建 / 更新它们（realm 文件只在 realm 不存在时导入），`scripts/dev.sh up core` 自动执行；之后用 `scripts/keycloak-export.sh` 导出回 `deploy/keycloak/realm-crypto-trading.json`（加了 client scope 后只能整体导出，文件变长）。用一个临时 Keycloak 导入该文件验证过：三个 client 都能拿到令牌、scope 正确、错误密钥被拒。
- 密钥：`.env.local` 的 `KEYCLOAK_CLIENT_SECRET_SVC_ACCOUNT` / `_ORDER` / `_STRATEGY`（`dev.sh` 生成，Compose 传给 Keycloak 替换占位符）；`scripts/vault-init.sh` 写入 Vault `secret/crypto-trading/keycloak/<client>`（字段 `crypto-trading.internal-client.client-secret`），策略 `account` / `order` / `strategy` 各自只能读自己的。account 在 P4-T05 导入这条 Vault 路径。
- common-web：`/internal/**` 要求 `SCOPE_internal.<spring.application.name>`（`crypto-trading.security.internal-scope` 可改；没有服务名时全部拒绝）。`InternalHttpClients.create(Api.class, "ledger")`：HTTP Interface 客户端，client_credentials 令牌由 Spring Security OAuth2 Client 获取并缓存（全服务共用一个令牌，过期前 60 秒或对方返回 401 / 403 后重新获取），经 LoadBalancer 按服务名访问（`crypto-trading.internal-client.urls.<服务>` 可指定固定地址）；需要调用内部接口的服务加 `spring-boot-starter-security-oauth2-client` 和 `spring-cloud-starter-loadbalancer`。
- ledger：`POST /internal/accounts/{userId}/provision`（`ProvisionService`：先建 `ledger.provision.assets` 的余额行，按过账顺序锁 PLATFORM 和用户的行，已有 `ref_type = PROVISION` 的划拨则直接返回；PLATFORM USD 不足返回 `INSUFFICIENT_PLATFORM_FUNDS`、不划拨；金额 `ledger.provision.amount`，默认 1000，Nacos 可动态改）、`POST /internal/freezes`、`DELETE /internal/freezes/{orderId}`。新错误码 `INVALID_ACCOUNT`（PLATFORM 不能开户、不能冻结）。
- gateway：`InternalPathWebFilter` 在安全检查和路由之前对 `/internal`、`/internal/**`（含多余斜杠）返回 404 Problem Details。
- 验证：
  - 自动化：common-web `InternalHttpClientsTest` 7 个（令牌只取一次并复用、多个客户端共用、快过期重新获取、401 后丢弃旧令牌、走负载均衡、没有地址时报错、自动配置）、`SecurityRulesTest` 16 个；ledger `InternalApiIntegrationTest` 7 个（只有 `internal.ledger` 能进、开户幂等、10 个并发开户只划拨一次、资金不足后补足再开户、PLATFORM 不能开户、冻结 201 / 200 / 409 / 204 / 404、参数校验）；gateway `GatewayIntegrationTest` 12 个（新增：即使配置了 `/internal/**` 路由，带令牌、不带令牌、POST 都是 404，后端收不到请求）。`./gradlew build` 通过。
  - 实际环境（`up core mq mock`，ledger 与 gateway `bootRun`，真实 Keycloak 令牌）：`svc-account` 的令牌调用 provision 返回 200 `FUNDED`、用户 USD 1000、PLATFORM 减少 1000，再调返回 `newlyFunded: false`；alice、admin 的用户令牌和 `svc-strategy`（只有 `internal.order`）的令牌都是 403，无令牌 401；经 gateway（8080）访问 `/internal/...`，即使带 `svc-account` 令牌也是 404。

---

## P4-T05 开户流程

**目标：** 用户首次访问 `/api/me` 时自动获得 1,000 USD。

**实现要点：**
- account 的 `GET /api/me`：首次创建档案后调用 ledger provision（金额来自 Nacos `ledger.yaml`，默认 1,000 USD）。档案创建与开户调用分离：开户失败不影响档案，下次访问 `/api/me` 重试，直到成功或确认资金不足。
- `PLATFORM` 的 USD 不足时：用户余额为 0，`/api/me` 返回 `fundingStatus = INSUFFICIENT_PLATFORM_FUNDS`，计数指标增加。
- account 中标注 `// AUDIT: ACCOUNT_PROVISION`。
- market-data 推送模块消费 `ledger.events`，向 `user:balances` 频道推送。

**验证：** 浏览器注册新用户 → 登录 → `/api/me` 显示已开户；数据库中 PLATFORM USD 减少 1,000、用户 USD 增加 1,000、两条分录和为 0。

**Checklist：**
- [x] 开户幂等（并发与重试都只划拨一次）
- [x] 资金不足时的状态与提示正确（前端按 `fundingStatus` 显示中英文提示）
- [x] 余额变化实时推送

**完成记录（2026-12-07）：**
- 用户决定：新建 `libs/ledger-api`（`LedgerInternalApi` + `ProvisionResponse`、`BalanceResponse`、`FundingStatus`、`FreezeRequest`、`FreezeResponse`，ledger 的控制器直接返回这些 record）；account 在 `user_profile.funding_status` 记录开户状态，`PENDING` 时每次 `/api/me` 重试，`FUNDED` / `INSUFFICIENT_PLATFORM_FUNDS` 后不再调用。已写入 design.md 5.1.1、11、11.2。
- account：Flyway V2 加 `funding_status`（已有档案为 `PENDING`，下次访问时开户）；`ProfileServiceImpl.getOrCreate` 先在事务中建档案，再在事务外调用 `FundingService`；`client/LedgerClient` 经 common-web `InternalHttpClients` 调 ledger；Vault 导入 `secret/crypto-trading/keycloak/svc-account`（AppRole `account`）；`// AUDIT: ACCOUNT_PROVISION` 在 `FundingServiceImpl`；指标 `account_provision_total{result}`；`GET /api/me` 返回 `fundingStatus`。
- market-data：`push/BalancePushListener` 消费 `ledger.events`（消费组 `market-data-balance-push`），发布 `{"ch":"user:balances","data":{"asset","available","frozen","ts"}}` 到 Redis `push:user:{userId}`（design.md 7.3 的格式加了 `frozen`、`ts`）。
- 前端：`shared/components/FundingNotice.vue`（登录后在页面顶部，`INSUFFICIENT_PLATFORM_FUNDS` 时显示），`funding.*` 中英文文案；`pnpm -C web gen:api` 重新生成了类型。
- 验证：
  - 自动化：account `FirstVisitIntegrationTest` 7 个（新增：首次访问用服务令牌开户一次、16 个并发首次访问只划拨一次、资金不足只问一次且计数、ledger 失败时档案仍在且下次重试成功；ledger 与 Keycloak 令牌端点用 JDK HTTP 服务器模拟）、单元测试 20 个；market-data `BalancePushListenerTest` 3 个；前端 95 个（`FundingNotice` 中英文与不显示的情况）；E2E 冒烟测试新增"注册后 `/api/me` 为 `FUNDED`、没有资金不足提示"并通过；`./gradlew build` 通过。
  - 浏览器（`up core mq mock`，ledger、account、market-data、gateway `bootRun`，`pnpm -C web dev`）：注册新用户 `p4t05-bob` → 自动登录 → `/api/me` 返回 `FUNDED`；数据库中 PLATFORM USD 从 99000 变为 98000、用户 USD 1000，这笔 `ALLOCATE` 的两条分录和为 0，事件已投递（outbox `SENT`），`account_provision_total{result="funded"}` 为 1。用该用户的令牌经 gateway 打开 WebSocket，以 `svc-order` 冻结 100 USD 再释放，依次收到 `user:balances` `available 900 / frozen 100` 和 `1000 / 0`。临时把该用户状态改成 `INSUFFICIENT_PLATFORM_FUNDS`，页面顶部显示中文和英文提示，验证后已改回。

---

## P4-T06 资金池不足与管理员补发（关键场景 6 的开户部分）

**目标：** 覆盖资金池不足的完整处理。

**实现要点：**
- `POST /api/admin/users/{id}/funds`（admin，`amount`、`reason` 必填）：从 PLATFORM 划拨；资金不足返回 409。标注 `// AUDIT: FUNDS_ALLOCATE`。
- 集成测试：把 PLATFORM USD 调到 1,500 → 第一个用户开户成功、第二个用户余额为 0 且状态为资金不足 → 管理员补发失败（409）→ 通过 mock 增加账户现金并执行对账调整后补发成功。

**Checklist：**
- [x] 场景 6 的开户部分自动化测试通过
- [x] `reason` 缺失返回 400

**完成说明（2026-12-07）：**
- ledger：`AdminFundsController` → `AdminFundsService`（`// AUDIT: FUNDS_ALLOCATE`），`ALLOCATE` 分录 `ref_type = ADMIN`、`ref_id` = 管理员 sub。新错误码 `ACCOUNT_NOT_FOUND`（404，用户在 ledger 中没有余额行，用户决定）；PLATFORM 自己的 ID 返回 400 `INVALID_ACCOUNT`。`reason` 在 P6 前只写日志。
- 开户状态（用户决定）：account 依赖 `common-kafka`，导入 `nacos:common.yaml`，`listener/LedgerEventsListener` 消费 `ledger.events`（消费组 `account`），只把用户收到 USD 的 `ALLOCATE` 交给 `FundingService.onUsdAllocated`（`ConsumedEvents` 去重，消费者名 `account-funding`），`INSUFFICIENT_PLATFORM_FUNDS` → `FUNDED`；`PENDING` 不变。Flyway `V3__consumed_event.sql`。
- 场景测试 `services/ledger/src/integrationTest/.../scenario/PlatformShortOfFundsScenarioTest`：Alpaca 客户端（Mockito）现金 1,500 → `PlatformInitJob` 初始化 → 第一个用户 `FUNDED`、第二个 `INSUFFICIENT_PLATFORM_FUNDS` 且余额 0 → 补发 409 → Alpaca 现金改为 2,500，按对账恒等式算出差额写 `reconcile_diff` 并 `reconcileAdjust` → 补发成功，USD 总额与 Alpaca 一致。另测权限（user / 服务令牌 403）、原因和金额校验（400）、未开户用户（404）。P4-T08 的对账任务会替代测试里手写的对账步骤。
- account：`LedgerEventsListenerTest`（过滤规则），`FirstVisitIntegrationTest` 新增补发后变 `FUNDED`（重复事件跳过、不再调用 ledger）和 `PENDING` 用户不受影响。
- gateway（用户决定提前到本任务，为了联调）：Nacos `gateway.yaml` 加路由 `ledger`（`/api/admin/users/**` → `lb://ledger`，带 `RequestRateLimiter`）、文档路由 `/api-docs/ledger` 和 Swagger UI 条目；P4-T07 只需给 `ledger` 路由补上其他路径。前端收到余额推送后刷新开户状态留给 P4-T09。
- 联调（ledger 以 `--ledger.provision.amount=1000000` 启动，制造资金不足）：注册 `p4t06-carol` → `INSUFFICIENT_PLATFORM_FUNDS`、页面显示提示；admin 经 gateway 补发 1,000,000 → 409，缺 `reason` → 400，补发 1,000 → 200；分录 PLATFORM −1000 / carol +1000（`ref_type = ADMIN`），Outbox 全部 SENT，account 消费事件后 carol 变为 `FUNDED`。

---

## P4-T07 查询接口

**目标：** 用户查看余额与流水，管理员查看资金池。

**实现要点：**
- `GET /api/balances`：各资产可用 / 冻结。
- `GET /api/ledger/entries?asset&page`：本人流水，分页。
- `GET /api/admin/platform`：PLATFORM 各资产余额、已分配给用户的总额、按当前开户金额可再开户人数、最近一次对账时间与结果。
- gateway 路由 `/api/balances/**`、`/api/ledger/**`、`/api/portfolio/**`（P7）、`/api/admin/platform/**`、`/api/admin/users/**`（P4-T06 已加）、`/api/admin/reconcile-diffs/**` → ledger（加到已有的 `ledger` 路由；文档路由已在 P4-T06 加好）。

**验证：** `http/ledger.http` 中各请求返回正确；用户只能看到自己的流水。

**Checklist：**
- [x] 用户隔离有测试
- [x] 管理员接口需要 admin 角色

**完成说明（2026-12-07）：**
- 用户决定：分页 `page`（从 1 开始）/ `size`（默认 20，最大 100），响应 `PageResponse<T>`（`libs/common-web` 的 `paging` 包，以后订单列表等共用）；流水不显示 `EXTERNAL` 分录；"已分配"取用户当前持有（`available + frozen`）；对账时间与结果先返回 `null`，P4-T08 补上。
- ledger：`BalanceController`（`/api/balances`、`/api/ledger/entries`）→ `BalanceQueryService`；`AdminPlatformController`（`/api/admin/platform`）→ `PlatformQueryService`，汇总用 `AccountBalanceMapper.assetTotals`（一条 `GROUP BY` + `FILTER`），未结差异数用新的 `ReconcileDiffMapper.countOpen`。余额复用 `libs/ledger-api` 的 `BalanceResponse`。
- gateway（Nacos `gateway.yaml`）：`ledger` 路由补齐 `/api/balances/**`、`/api/ledger/**`、`/api/portfolio/**`、`/api/admin/platform/**`、`/api/admin/reconcile-diffs/**`（P4-T08 的 `/api/admin/reconcile/run` 到时再加）。新增 `http/ledger.http`，`http-client.env.json` 加 `ledgerUrl`。`pnpm -C web gen:api` 重新生成，`types.ts` 多了 `ledger` 命名空间。
- 测试：`QueryApiIntegrationTest`（5 个：余额和流水只看本人、`userId` 参数被忽略、`EXTERNAL` 不显示、倒序分页和资产筛选、分页参数 400、未登录 401、平台视图数值和 403）；common-web `PageResponseTest`。
- 联调（经 gateway）：admin 的 `/api/admin/platform` 中 PLATFORM USD 96,000 + 用户 4,000 = alpaca-mock 初始现金 100,000，`openingsLeft` 96；`size=101` → 400；admin（P4-T06 联调时开户遇到资金不足）补发 1,000 后提示消失。`p4t06-carol` 只看到自己的 1 条流水（库里共 20 条、6 个账户），访问 `/api/admin/platform` 和补发都是 403。

---

## P4-T08 平台总额对账（关键场景 6 的对账部分）

**目标：** 每小时检查对账恒等式，差异不自动修正。

**实现要点：**
- 定时任务（ShedLock，每小时，`BACKGROUND` 优先级令牌）：拉取 Alpaca 现金与持仓，对每种资产比较 `Σ(所有账户 available + frozen)` 与 Alpaca 余额；超出容差（Nacos 配置）写 `reconcile_diff`。
- `POST /api/admin/reconcile/run`：管理员手动触发。
- `POST /api/admin/reconcile-diffs/{id}/confirm`（admin，`reason` 必填）：按差异调整 PLATFORM 余额，记 `RECONCILE` 分录。标注 `// AUDIT: BALANCE_ADJUST`。
- 指标：`ledger_reconcile_diff_current`、`platform_funds_available{asset}`。
- 每日不变式巡检任务：检查不变式 1–3，失败计数并记录错误日志。

**验证：** 集成测试：正常情况无差异；通过 mock 改变账户现金后产生差异；确认后再次对账无差异。

**Checklist：**
- [x] 无差异时不写记录
- [x] 差异确认后恒等式恢复
- [x] 巡检任务可发现人为写坏的数据（测试）

**完成说明（2026-12-07）：**
- 用户决定：每种资产最多一条 `OPEN` 差异（后续运行更新，回到容差内置 `RESOLVED`）；增加 `GET /api/admin/reconcile-diffs`（分页，可按状态筛选）；容差按资产，默认 USD 0.01、其他 0.000000001。
- Flyway `V2__reconcile_runs.sql`：`reconcile_diff` 加 `last_seen_at`、`resolved_at`、状态 `RESOLVED`、每资产一条 `OPEN` 的部分唯一索引；新表 `reconcile_run`（每次运行一行；"无差异时不写记录"指 `reconcile_diff`）。
- ledger：`ReconcileService`（锁、Alpaca、比较、确认 `// AUDIT: BALANCE_ADJUST`）、`job/ReconcileJob`（每小时，`ledger.reconcile.cron`）、`InvariantCheckService` + `job/InvariantCheckJob`（每天，`LedgerInvariantMapper` 三组 SQL）、`job/PlatformGaugesJob`（每个实例 30 秒刷新 `platform_funds_available{asset}` 和 `ledger_reconcile_diff_current`）、`AdminReconcileController`；平台视图的 `lastRunAt` / `lastResult` 取自 `reconcile_run`。新错误码 `RECONCILE_RUNNING`、`RECONCILE_DIFF_NOT_FOUND`、`RECONCILE_DIFF_NOT_OPEN`。Nacos `ledger.yaml` 加 `reconcile`、`invariant-check`；gateway `ledger` 路由加 `/api/admin/reconcile/**`；`http/ledger.http` 加三条请求；`types.ts` 重新生成。
- 测试：`ReconcileIntegrationTest`（9 个：无差异只记运行、同一条差异被更新直到消失、两边资产并集与容差、确认后入账且再次对账为 OK、重复确认 409 / 未知 404 / 缺原因 400、负差额超过 PLATFORM 409、Alpaca 失败记 FAILED、锁被占用 409、列表与权限、指标）；`InvariantCheckIntegrationTest`（4 个：正常、不平的过账、余额与分录不符、去掉约束后的负余额）；`PlatformShortOfFundsScenarioTest` 改为走真实的对账和确认接口（场景 6 完整）。ledger 集成测试共 45 个通过。
- 联调：ledger 以 `LEDGER_RECONCILE_CRON='0 * * * * *'` 运行，对 alpaca-mock 两次定时对账都是 `OK`、无差异行；`/actuator/prometheus` 中 `platform_funds_available{asset="USD"}` 95000、BTC 0.5、ETH 5，`ledger_reconcile_runs_total{result="ok"}` 2；开发库上不变式 1、3 的查询结果为 0。alpaca-mock 没有修改现金的管理接口，所以"改变现金产生差异"只在集成测试（Mockito）里验证。

---

## P4-T09 前端：资产页 v0 与管理员资金池页

**目标：** 用户看到余额，管理员看到资金池。

**实现要点：**
- `modules/portfolio`：余额列表（资产、可用、冻结），订阅 `user:balances` 实时刷新；资金不足时显示提示。净值曲线等在 P7 加入。
- `modules/admin`：`/admin/platform`（资金池、已分配、可开户人数、对账差异列表、"确认差异"和"补发资金"操作，均需填写原因）；导航中只对 admin 显示"管理"入口。

**验证：** 浏览器中新用户看到 1,000 USD；管理员页面数据与数据库一致；补发后用户页面实时更新。

**Checklist：**
- [x] 非 admin 看不到也打不开管理页
- [x] 原因必填的前端校验
- [x] E2E：新用户登录后看到 1,000 USD

**完成说明（2026-12-07）：**
- `modules/portfolio`：`api/portfolio.ts` 的 `useBalances()`（`GET /api/balances` + `useMarketChannel('user:balances')`，推送直接写入查询缓存）、`BalanceTable`（USD 在前；精度由 `shared/composables/useAssetDigits` 决定：USD 2 位，加密资产取 `/api/assets` 中 `<资产>/USD` 的 `qtyIncrement`，最多 8 位）、`PortfolioView`（加载、错误、空状态）。
- `useMarketStream`：`user:*` 频道不发送订阅 / 退订（服务端自动推送，客户端订阅会被拒绝）；`user:balances` 和 `trades:` 一样是列表型频道，一帧内多个资产的变化都保留；导出 `BalanceData`。
- 开户提示：`shared/composables/useFundingRefresh`（App.vue 使用）在 `INSUFFICIENT_PLATFORM_FUNDS` 时监听 `user:balances`，收到 USD 可用余额大于 0 后重新获取 `/api/me`（account 异步消费事件，每 2 秒重试，最多 5 次），提示随之消失（P4-T06 留下的事项）。
- `modules/admin`：`/admin/platform`（`/admin` 重定向到此）。`api/admin.ts`（平台视图、差异列表、补发、确认、立即对账；修改后刷新平台视图和差异列表）；组件 `PlatformSummary`（开户金额、可开户人数、对账状态和"立即对账"）、`PlatformAssetsTable`、`ReconcileDiffs`（未处理 / 全部、分页）、`ConfirmDiffDialog`、`AllocateFundsForm`。原因、用户 ID、金额（正数、最多 2 位小数）先在前端校验，不通过不发请求；后端错误码 `ACCOUNT_NOT_FOUND`、`INSUFFICIENT_PLATFORM_FUNDS`、`RECONCILE_*` 等加了中英文文案。
- 权限：`shared/auth/jwt.ts` 从访问令牌读 `realm_access.roles`（`web` client 的 ID 令牌不带角色），auth store 增加 `roles` / `isAdmin`；路由 `meta.requiresAdmin`，非 admin 在原地址看到"页面不存在"；顶栏只对 admin 显示"管理"。
- shadcn-vue 2.9 新增 `dialog`、`input`、`table`、`textarea`（删掉 CLI 多装的 `cn` 包并修正导入；对话框里的 "Close" 改成 `common.close`，因为 ESLint 检查 `ui/` 中的文案）。
- 测试：`PortfolioView.spec`（3 个）、`PlatformView.spec`（6 个：数据、筛选、确认需要原因、补发校验、补发成功、错误文案）、`useFundingRefresh.spec`（3 个）、`jwt.spec`、`useMarketStream.spec` 加 `user:balances`、路由守卫和顶栏加 admin 场景；前端共 114 个测试通过。E2E 冒烟测试加一步：新用户在资产页看到 1,000.00 USD，导航中没有"管理"，打开 `/admin/platform` 显示"页面不存在"。
- 联调：`p4t06-carol` 资产页显示 1,000.00 USD，打开 `/admin/platform` 是"页面不存在"；admin 的平台页数值与数据库一致（USD 资金池 95,000、用户持有 5,000、5 个用户、可开户 95、最近一次对账 `OK`、无未处理差异）；空原因提交被拦下、没有请求；给 admin 自己补发 250 USD 后，另一个标签页的资产页通过推送变为 1,250.00（只有首次加载的一次 `/api/balances` 请求），平台页变为 94,750 / 5,250 / 可开户 94。alpaca-mock 不能改现金，"确认差异"只在组件测试中验证。

---

## P4-T10 Grafana"平台资金"大盘 v0

**实现要点：** 面板：PLATFORM 各资产余额、已分配总额、可再开户人数、开户成功 / 资金不足次数、对账差异数、不变式巡检结果。

**验证：** 执行几次开户与补发，大盘数据随之变化。

**Checklist：**
- [x] 大盘以文件形式提交

**完成说明（2026-12-07）：**
- 大盘 `deploy/grafana/dashboards/platform-funds.json`（Platform Funds，uid `platform-funds`，默认最近 6 小时、30 秒刷新）。Pool：PLATFORM 可用 USD、用户持有 USD、可开户人数（少于 10 红色，与告警阈值一致）、未处理对账差异、不变式违反行数；各资产资金表（资金池可用 / 用户持有）；USD 资金池与用户持有的走势。Account openings：时间范围内开户结果（`funded` / `insufficient_platform_funds` / `error`）、每 5 分钟开户结果柱状图、可开户人数走势。Reconciliation and invariants：每小时对账结果、未处理差异走势、范围内巡检结果、各不变式违反行数。ledger 每个实例上报同样的数据库汇总值，面板一律取 `max`。
- "已分配总额"和"可开户人数"原来没有指标：ledger 的 `job/PlatformGaugesJob` 加了 `platform_funds_allocated{asset}` 和 `platform_openings_left`（与平台视图同源，30 秒刷新），design.md 9.3 补上；`ReconcileIntegrationTest` 的指标测试覆盖新指标。手续费差额（P5）和重置次数（P6）等有了指标再加。
- 验证：Grafana 自动导入；用 Prometheus API 逐个执行面板查询，都有数据且与数据库一致（资金池 93,750、用户持有 6,250、可开户 93）。跑两次 E2E（各注册一个新用户）并在管理员页给 `p4t06-carol` 补发 500 USD 后，大盘变为 91,250 / 8,750 / 91，开户柱状图出现 `funded`。account 重启后计数器从 0 开始，`increase` 能正确处理重置（20 分钟内 1 + 2 = 3 次开户）。金额面板用 `suffix: USD` 显示完整数值（`currencyUSD` 会缩写成 "$91.25K"）。

---

## P4 阶段验收

- [x] 新用户自动获得 1,000 USD，分录平衡
- [x] 资金池不足与补发流程可用
- [x] 对账恒等式成立，差异可人工确认
- [x] 账本不变式属性测试与并发测试通过
- [x] 资产页、管理员资金池页、Grafana 平台资金大盘可用
- [x] 所有重要修改处都有 `// AUDIT:` 标注

**阶段验收说明（2026-12-07，alpaca-mock）：**
- **测试**：`./gradlew build integrationTest` 通过（集成测试 149 个，无失败、无跳过）。P4 相关模块另外强制重跑：common-mybatis 12 + 21、common-kafka 集成 11、ledger 3 + 45、account 22 + 13，全部通过。其中 `LedgerInvariantsPropertyTest`（jqwik，任意操作序列后不变式成立）、`LedgerServiceIntegrationTest` 的 `concurrentProvisionsOfOneUserAllocateOnce`、`fiftyConcurrentFreezesOfOneUserNeverOverspend`、`PlatformShortOfFundsScenarioTest`（场景 6）、`ReconcileIntegrationTest`、`InvariantCheckIntegrationTest`、`FirstVisitIntegrationTest`。前端 114 个测试和 E2E 冒烟测试（新用户在资产页看到 1,000.00 USD）在 P4-T09 / T10 通过。
- **开发库**：不变式 1（每个 `tx_id` + 资产分录和为 0）、2（无负余额）、3（余额等于分录和）违反行数都是 0；6 笔开户 `ALLOCATE`（`PROVISION`）都是 1,000 USD，另有 4 笔管理员补发（`ADMIN`）；所有 `FUNDED` 用户在 ledger 都有余额；Outbox 22 条全部 `SENT`。
- **对账恒等式**：PLATFORM + 所有用户的 `available + frozen` = USD 100,000、BTC 0.5、ETH 5，与 alpaca-mock 当前现金和持仓完全一致；最近的定时对账都是 `OK`，`reconcile_diff` 没有记录。差异的人工确认由 `ReconcileIntegrationTest` 和场景测试覆盖（alpaca-mock 不能改现金，无法在开发环境制造差异）。
- **页面与大盘**：资产页、管理员资金池页（非 admin 看到"页面不存在"、原因必填、补发后用户页面实时更新）见 P4-T09；平台资金大盘随开户和补发变化见 P4-T10。
- **审计标注**：design.md 5.9.1 中 P4 涉及的动作编码都已用 `// AUDIT:` 标注：`ACCOUNT_PROVISION`、`PROFILE_UPDATE`（account），`FUNDS_ALLOCATE`（开户划拨与管理员补发）、`FUNDS_RECLAIM`、`FUNDS_DUST`、`FUNDS_FREEZE`、`FUNDS_RELEASE`、`BALANCE_INIT`、`BALANCE_ADJUST`（对账调账）、`FEE_ADJUST`（ledger）。成交入账、手续费扣收按 5.9.1 不逐条审计。
- **说明**：开发库有 5 个 `PENDING` 用户（`alice` 和 4 个 e2e 用户），是 P4-T05 接入开户前注册、之后没有再登录的用户；按设计下次访问时自动领取开户资金，不是缺陷。
