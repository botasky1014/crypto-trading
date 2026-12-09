# P7 读模型与策略

**目标：** 提供持仓、盈亏与净值曲线；打开依赖持仓的风控规则；实现三种内置策略及其分片、快照与自动下单。

**前置条件：** P6 完成。

**阶段结束时能看到：**
- 资产页显示净值曲线、资产分布环形图、各持仓的成本与浮动盈亏；
- 策略页可创建均线交叉、网格、定投策略，启动后自动下单，信号记录可查；
- 运行两个 strategy 实例，杀掉其中一个，策略由另一个接管且不重复下单。

**需要的 Compose profile：** `core`、`mq`、`obs`、`mock`

---

## P7-T01 持仓与盈亏读模型

**目标：** 在 ledger 中按 CQRS 方式维护持仓、盈亏和净值。

**实现要点：**
- `projection/` 目录；Flyway：`position`（用户、资产、数量、平均成本）、`pnl_daily`（用户、日期、已实现盈亏）、`equity_snapshot`（用户、时间、总资产 USD）。
- 消费 `ledger.events`（独立消费组，幂等），只依赖事件内容，不调用账本写模型的 service（ArchUnit 规则）。
- 成本：买入按移动加权平均更新；卖出按平均成本计算已实现盈亏；手续费计入成本 / 盈亏。
- 估值使用 Redis `md:last:{symbol}`；每小时记录净值快照（ShedLock）。
- Redis 缓存 `pf:summary:{userId}`（10 秒）：总资产、各币占比、当日已实现盈亏。
- 接口：`GET /api/portfolio`、`GET /api/portfolio/equity?range=1d|7d|30d`。

**验证：** 单元测试覆盖多次买卖后的平均成本与已实现盈亏；连 mock 下几笔单后接口数据与手工计算一致。

**Checklist：**
- [x] 成本与盈亏计算有测试
- [x] 读模型不调用写模型（ArchUnit）
- [x] 重放事件可重建读模型（提供重建命令）

**完成情况（2026-12-09）：**
- 用户决定（2026-12-09）：
  - 重建来源：从只追加的 `ledger_entry` 还原出与 `BalanceChanged` 相同内容的变更，交给与消费者相同的处理逻辑。原因是 Kafka 只保留 `ledger.events` 7 天，Outbox 已发送的行 3 天后删除。
  - 成交价：同一 `txId` 的两条腿配对。先到的一条放进 `position_pending_leg`，另一条到达后成本 = USD 腿 / 资产腿。事件 Schema 不变。
  - 重置保留历史：持仓清零，零头（`DUST`）按成本离开、记为已实现亏损；已实现盈亏和净值曲线保留，当天亏损仍计入 R06。
  - 日期按 UTC 划分。
- Flyway `V4__portfolio.sql`（读模型表，不带审计列，PLATFORM 不写入）：
  - `position`：数量 = 可用 + 冻结、成本、平均成本、`balance_version`；
  - `pnl_daily`：用户 + UTC 日期的已实现盈亏，含手续费；
  - `equity_snapshot`：每小时的总资产 USD，重建时保留（需要当时的价格）；
  - `position_pending_leg`：等待配对的成交腿。
- 代码在 `ledger/projection/`，目录分层与服务相同（`controller`、`service` / `service.impl`、`mapper`、`client`、`listener`、`job`、`model`）。
  - `listener/LedgerEventsProjectionListener`：消费组 `ledger-portfolio`，跳过 PLATFORM。
  - 幂等靠余额版本：`balanceVersion` 不大于已应用版本的事件直接跳过。
  - 读模型算出的数量与事件里的余额不一致时（例如漏掉了已过期的事件），以事件为准、保留成本，并记警告。
- 成本规则在 `model/CostRules` + `model/Holding`（纯计算，`CostRulesTest` 覆盖）：
  - 买入：移动加权平均。卖出：收到的 USD 减去按平均成本计的部分，计入已实现盈亏；卖出最后一单位时带走全部剩余成本。
  - 以资产扣的手续费：数量减少、成本不变，平均成本上升；以 USD 扣的手续费直接记为已实现亏损。`FEE_ADJUST` 退回时相反。
  - `DUST`：按成本离开，记为亏损。`FREEZE` / `UNFREEZE`：不变。
  - 其他变动（`ALLOCATE`、`RECLAIM`、`RECONCILE` 等）是资金进出，不产生盈亏：资产流入成本为 0，流出按平均成本。
  - 两条腿都不是 USD 的成交（目前没有这样的交易对）：成本从付出的资产转到收到的资产。
- 估值：Redis `md:last:<资产>/USD` 的 `price`；USD 按 1；没有价格的资产按成本计。
- 缓存 `pf:summary:{userId}`（Hash，10 秒，`client/PortfolioSummaryCache`）：
  - 字段 `equity`、`realizedPnlToday`、`day`、`asOf`，以及每种持有资产的 `value:<资产>`、`share:<资产>`（0–1）；
  - 计算组合时写入（MULTI / EXEC），该用户有事件应用后在提交时删除。
  - P7-T02 的 risk 读取它，缓存缺失时向 ledger 查询的接口在 P7-T02 加。
- 接口：
  - `GET /api/portfolio`：持仓（数量、平均成本、成本、现价、市值、占比、浮动盈亏金额与比例）、总资产、今日 / 累计已实现盈亏、浮动盈亏合计；
  - `GET /api/portfolio/equity?range=1d|7d|30d`（默认 7d，其他值 400 `VALIDATION_FAILED`）：区间内的小时快照，加上当前净值 `current`（不入库）；
  - 重建命令 `POST /api/admin/portfolio/rebuild`（`admin`）：返回事件数、持仓数、耗时。gateway 的 ledger 路由加了 `/api/admin/portfolio/**`，Nacos 已更新；`http/ledger.http` 有示例。
  - 重建在一个事务里先 `TRUNCATE`（持有排他锁到提交），消费者的 `SELECT ... FOR UPDATE` 会等它结束，之后按版本跳过或应用。
- `job/EquitySnapshotJob`：每小时整点（`ledger.portfolio.snapshot-cron`，UTC，ShedLock `portfolio-equity-snapshot`）记录快照，时间戳取整点，同一小时重复执行不写入；同时删除等待超过 1 小时的成交腿。
- ArchUnit（ledger `ArchitectureTest`）：`projection` 只依赖自己和库，不依赖 ledger 写模型的任何类；写模型也不依赖 `projection`。
- 验证：
  - `CostRulesTest`（11 个）：多次买卖后的平均成本与已实现盈亏、资产 / USD 手续费及退回、零头、冻结与资金进出、两条腿顺序、最后一单位、以事件余额为准。
  - `PortfolioProjectionIntegrationTest`（5 个）：真实过账两买一卖，经 Outbox 事件进入读模型，与手工计算一致；重复事件不改变结果；重建结果与事件结果逐行相同；接口按 `md:last` 估值并写入 10 秒缓存，新事件后缓存被删；快照每小时一次。
  - `./gradlew build`、ledger 集成测试（67 个）、`pnpm -C web build` / `test` 通过；`pnpm -C web gen:api` 已更新类型。
  - 本机环境（mock）：
    - 新消费组从最早位置读了 `ledger.events`，其中有开发库 12-08 重建之前的旧事件（版本更高），5 条持仓因此跳过了新库的变化。管理员执行重建后，96 个用户余额与持仓的数量和版本全部一致。开发库被清空而 Kafka 没清时，执行一次重建即可。
    - 以 admin 市价买 3 笔、卖 0.003 BTC：持仓数量、成本、平均成本、本次已实现盈亏（−0.512478…）、浮动盈亏、总资产与按 `ledger_entry` 手工计算一致（只差 18 位小数的舍入）。
    - 再次重建后与 Kafka 消费得到的 `position`、`pnl_daily` 完全相同；`pf:summary` 字段正确、TTL 10 秒。

---

## P7-T02 打开风控 R06 / R07

**实现要点：** risk 读取 `pf:summary:{userId}`：R06 当日已实现亏损超过初始资金 50% 拒绝；R07 买入后单币占总资产超过 80% 拒绝（阈值来自 Nacos）。缓存缺失时调用 ledger 查询。

**验证：** 构造亏损与持仓集中的数据，下单被对应规则拒绝。

**Checklist：**
- [x] 两条规则各有通过与拒绝测试
- [x] 配置开关打开

**完成情况（2026-12-09）：**
- 用户决定（2026-12-09）：
  - R06 只限制买单（design.md 5.5 留待本任务确认），触发后仍可卖出减仓；R07 本来就只查买单。
  - 初始资金 = 上次重置以来划拨给用户的 USD（开户、管理员补发、重置后重新开户），由 ledger 读模型维护。
  - 缓存缺失时，risk 用新的服务 client `svc-risk` 调 ledger 内部接口。
- ledger（读模型）：
  - Flyway `V5__portfolio_initial_funds.sql`：`portfolio_account`（初始资金），由 USD 的 `ALLOCATE` 累加、`RECLAIM` 归零（`CostRules.initialFunds`），重建时一起清空重放。
  - `pf:summary:{userId}` 增加字段 `initialFunds`。
  - 内部接口 `GET /internal/portfolio/{userId}/summary`（`projection/controller/InternalPortfolioController`），返回 `libs/ledger-api` 的 `PortfolioSummaryResponse`（初始资金、总资产、当日已实现盈亏及其日期、各资产市值），同时回填缓存。没有持仓的用户返回 0，不是 404。
  - 契约 `contracts/risk/`（`RiskBase`）：有持仓和没有持仓两种情况。
- risk：
  - `PortfolioServiceImpl` 替换了空实现：先读 `pf:summary:{userId}`；缓存缺失或字段不全（例如本任务之前写入、没有 `initialFunds`）时经 `client/LedgerPortfolioClient` 调 ledger。Redis 出错或 ledger 不可用都返回 gRPC `UNAVAILABLE`，不放行。
  - 当日亏损只取 `day` 等于今天（UTC）的值。
  - R06 改为只检查买单。卖单和 `RESET` 订单不需要持仓数据，所以 ledger 不可用时卖单照常通过。
  - risk 新增依赖 common-web、ledger-api、OAuth2 client、LoadBalancer、Vault。
  - Spring Security 进入 classpath 后，Spring gRPC 会默认要求令牌，所有 `Check` 都返回 `UNAUTHENTICATED`。所以在 `application.yml` 排除了 `GrpcServerSecurityAutoConfiguration` 和 `GrpcServerOAuth2ResourceServerAutoConfiguration`，gRPC 接口与之前一样不认证（平台内网）。原有的 11 个 gRPC 集成测试覆盖了这一点。
- `svc-risk` 的接入：
  - Keycloak client（`scripts/keycloak-service-clients.sh`，scope `internal.ledger`；realm 文件已导出，密钥是占位符）；
  - Vault（`vault-init.sh` 的 `CLIENT_SECRET_READERS` 和 AppRole `risk`）；
  - `.env.example` 新增 `KEYCLOAK_CLIENT_SECRET_SVC_RISK`、`VAULT_ROLE_ID_RISK`、`VAULT_SECRET_ID_RISK`；
  - Compose 的 keycloak 环境变量；`deploy/keycloak/README.md`。
- 配置：`deploy/nacos/dev/risk.yaml` 两个开关改为 `true`。本机 Nacos 中的配置经 account 的管理接口（`PUT /api/admin/configs/risk.yaml`，有审计）修改，保留了其中 E2E 写入的注释行；risk 记录了 `RISK_RULE_APPLIED`。
- 验证：
  - 单元测试：`RiskCheckServiceImplTest` 中 R06 的卖单不受限，以及原有 R06 / R07 的通过与拒绝用例；`PortfolioServiceImplTest`（4 个）覆盖缓存解析、亏损的正负与日期、字段不全；`CostRulesTest` 覆盖初始资金规则。
  - 集成测试：
    - ledger `PortfolioProjectionIntegrationTest`：汇总的初始资金为 10,000，重建后不变；
    - risk `PortfolioRulesIntegrationTest`（7 个，真实 gRPC + Redis + 模拟 ledger）：R06 拒绝买单、放行卖单；只计当天亏损；R07 80% 通过、85% 拒绝；缓存缺失时调 ledger；不完整的缓存不用；缓存和 ledger 都没有时 `UNAVAILABLE`（卖单照常通过）；`RESET` 订单不检查。
  - 契约测试：ledger 生产方 18 个、risk 消费方 2 个通过。
  - `./gradlew build`、ledger（68 个）与 risk（18 个）集成测试通过。
  - 本机环境（mock，admin 账户）：
    - `scripts/dev.sh up core` 生成了新密钥并创建 `svc-risk`。重启 ledger（V5）和 risk 后，执行了一次重建：16 个用户的初始资金都是 1000。
    - 打开开关后：
      - 700 USD 的 BTC 市价买单被 R07 拒绝。risk 给出的占比是 82.47%，手工计算 (124.29 + 700) ÷ 999.39 也是这个值；这次缓存已过期，ledger 的指标记录了一次 `/internal/portfolio/{userId}/summary` 200。
      - 20 USD 的买单通过。
    - 把 R06 比例临时改成 0.001（上限 1 USD，admin 当天已实现亏损 1.27 USD）：买单被 R06 拒绝，卖单通过；改回 0.5 后买单通过。

---

## P7-T03 前端：资产页完整版

**实现要点：** 净值曲线（Lightweight Charts 面积图，1 天 / 7 天 / 30 天切换）；资产分布环形图（ECharts）；持仓列表（数量、平均成本、现价、浮动盈亏金额与比例，颜色按涨跌偏好）；实时刷新。

**Checklist：**
- [x] 数据与接口一致
- [x] 亮暗主题、中英文正确

**完成情况（2026-12-09）：**
- `/portfolio`（`modules/portfolio`）从上到下：
  - 四个汇总：总资产、浮动盈亏、今日已实现盈亏、累计已实现盈亏；
  - 净值曲线（`components/EquityChart.vue`，Lightweight Charts 面积图，保留署名）：1 天 / 7 天 / 30 天切换（`RangeTabs`，默认 7 天，切换时保留旧曲线直到新数据到达）；
  - 资产分布环形图（`AllocationChart.vue`，ECharts `PieChart`）和图例：按市值从大到小，超过 6 项时最小的合并为"其他"；
  - 持仓表（`HoldingsTable.vue`）：数量、平均成本、现价、市值、浮动盈亏金额与比例，按涨跌颜色偏好着色；USD 没有成本和盈亏，显示 `-`；
  - 原有的余额表（可用 / 冻结）保留在最下面。
- 实时刷新：
  - 数量、成本、已实现盈亏来自 `GET /api/portfolio`。收到 `user:balances` 推送后等 1 秒再重新查询（`PORTFOLIO_REFRESH_DELAY_MS`），因为 ledger 读模型和推送消费的是同一批 `ledger.events`，要给它一点时间更新。持仓和净值曲线的查询 key 都以 `['ledger', 'portfolio']` 开头，一起刷新。
  - 价格用 `useLivePrices` 订阅持有资产的 `ticker:<资产>/USD`（随持仓列表增减订阅）。`utils/valuation.ts` 的 `revalue` 按 ledger 的同一套规则重新估值：市值 = 数量 × 价格，没有价格时取成本；盈亏比例保留 2 位、占比保留 4 位，都用 HALF_EVEN。
  - 净值曲线的最后一个点是当前净值，随实时估值移动（`utils/equity.ts` 的 `curvePoints`）。
- 新增颜色令牌 `--chart-1` … `--chart-6`（亮暗两套，避开涨跌的红绿色相），供分类图表使用。
- 测试：
  - `valuation.spec.ts`（5 个）、`equity.spec.ts`（2 个）；
  - `PortfolioView.spec.ts` 新增 5 个：汇总、持仓与分布和接口一致；7 天曲线和范围切换；ticker 推送后重新估值，曲线末端随之移动；余额推送后延迟重新查询；中文的空持仓。
  - `pnpm -C web test`（170 个）、`lint`、`build` 与 `./gradlew build` 通过。
- 本机验证（admin，mock）：
  - 页面上的汇总、持仓各列、分布百分比与 `GET /api/portfolio` 一致，按 2 位小数截断。
  - ticker 推送后 BTC 现价 45,283.70 → 45,172.80，总资产随之从 999.72 变为 999.35。
  - 切换到 30 天发出 `range=30d` 请求。
  - 下一笔 20 USD 的 BTC 买单后，持仓数量在不刷新页面的情况下变为 0.00378223，和接口一致。
  - 暗色中文、亮色英文 + 绿涨红跌都检查过，浏览器控制台没有错误。
  - 当前只有一条每小时快照，曲线只有两个点；没有快照时曲线下方显示提示。

---

## P7-T04 strategy 服务骨架与策略管理

**目标：** 策略定义与实例的增删改查。

**实现要点：**
- `services/strategy`，端口 8086，标准目录结构，服务特有目录 `strategy/`（策略实现）、`scheduler/`（分片与调度）。
- Flyway：`strategy_def`（预置三种类型及其参数 JSON Schema）、`strategy_instance`（用户、交易对、类型、参数、状态 RUNNING / PAUSED、下次执行时间等）、`signal`、`outbox`、`audit_outbox`、`consumed_event`。
- 接口：`GET /api/strategies/types`、`GET/POST/PUT/DELETE /api/strategies`、`POST /api/strategies/{id}/start|pause`、`GET /api/strategies/{id}/signals`。参数按 JSON Schema 校验；每用户最多 5 个运行中实例（Nacos `strategy.yaml`）。
- 审计：`STRATEGY_CREATE`、`STRATEGY_UPDATE`、`STRATEGY_START`、`STRATEGY_PAUSE`、`STRATEGY_DELETE`。
- gateway 路由 `/api/strategies/**` → strategy。

**验证：** `http/strategy.http` 完成增删改查；第 6 个启动请求被拒绝；审计中有对应记录。

**Checklist：**
- [x] 参数校验覆盖三种类型
- [x] 5 个上限生效
- [x] 审计完整

**完成情况（2026-12-09）：**
- 用户决定（2026-12-09）：
  - 运行中的实例不能修改或删除，要先暂停（409 `STRATEGY_RUNNING`）。
  - 删除是软删除：状态 `DELETED`，接口不再返回，行和信号保留。
  - 新建的实例是 `PAUSED`，运行上限只在启动时检查。
  - 参数范围按提议：
    - 交易对是实例字段，只接受 `md:assets` 中 `ACTIVE` 的交易对；
    - 均线：周期 1m / 5m / 15m / 1h / 1d，快线 2–50、慢线 3–200 且快线 < 慢线；
    - 网格：下限 < 上限，2–50 格，每格数量不低于 `minOrderSize`；
    - 定投：间隔 1h / 1d / 1w；
    - 金额不低于交易对最小下单额（没有时 10 USD）、不超过 200,000 USD；
    - 不限制非运行实例的总数。
- `services/strategy`（8086）：
  - 导入 `nacos:common.yaml`、`nacos:strategy.yaml`（新增，`strategy.max-running-per-user: 5`、`strategy.dca.intervals`），用 PostgreSQL schema `strategy`、Redis（`md:assets`）、Kafka（审计记录）；暂时不连 Vault（服务 client `svc-strategy` 在 P7-T09 用到）。
  - 目录：`strategy/` 放参数检查（`ParamsSchemas` 用 networknt json-schema-validator 3.0.9（基于 Jackson 3）按 schema 校验，`StrategyParams` 检查 schema 表达不了的规则）；`scheduler/` 在 P7-T05 加入。
- Flyway `V1__strategy.sql`：
  - `strategy_def` 预置 `MA_CROSS`、`GRID`、`DCA` 三种类型及其参数 JSON Schema（draft 2020-12，金额是字符串，不允许多余字段）；
  - `strategy_instance`（用户、类型、交易对、参数 JSON、状态 `RUNNING` / `PAUSED` / `DELETED`、`next_run_at`、启动 / 暂停 / 删除时间）；
  - `signal`（确定性 ID、实例、动作、方向、订单类型、数量 / 金额 / 限价、原因、触发时间、订单 ID 与状态）；
  - `outbox`、`audit_outbox`、`consumed_event` 复制自公共片段。
- 接口：
  - `GET /api/strategies/types`：定投 schema 只列 `strategy.yaml` 允许的间隔；
  - `GET` / `POST /api/strategies`、`GET` / `PUT` / `DELETE /api/strategies/{id}`、`POST /api/strategies/{id}/start|pause`、`GET /api/strategies/{id}/signals`（分页）；
  - 列表和详情带 `signalCount`（P7-T10 用）。
  - 参数错误返回 400 `INVALID_STRATEGY_PARAMS`，`errors` 中每项是 `field` + `rule`；其他错误码 `SYMBOL_NOT_TRADABLE`、`STRATEGY_NOT_FOUND`、`STRATEGY_RUNNING`、`STRATEGY_LIMIT_REACHED`（带 `limit`）、`PAIR_RULES_UNAVAILABLE`。
- 运行上限：启动时先锁住该用户全部实例行（按 id 顺序）再计数，并发启动也不会超过上限。
- 审计：
  - 资源类型 `STRATEGY`（实例 ID），审计的修改都在 `service/impl/StrategyRecords`（每个动作一个事务）。
  - 调用前先在 `StrategyServiceImpl` 确认实例属于本人。否则失败记录的 before 快照会是别人的实例，而发起人能在"我的操作记录"里看到它；所以别人的实例直接 404、不记审计。
  - 运行中修改 / 删除、超过上限记 `FAILURE`；参数校验失败不记。
  - 前端两个语言包加了五个动作名。
- 配套：
  - gateway 路由 `/api/strategies/**` 与文档路由、Swagger UI 条目（`deploy/nacos/dev/gateway.yaml`，本机 Nacos 已发布）；
  - Prometheus 抓取目标 8086；
  - `.run/strategy.run.xml`；
  - `http/strategy.http`（`http-client.env.json` 加 `strategyUrl`）；
  - `pnpm -C web gen:api` 重新生成了类型（加入 `strategy` 命名空间）。
- 验证：
  - 单元测试 `StrategyParamsTest`（三种类型的代码规则）、`PairRulesClientTest`。
  - 集成测试 `StrategyIntegrationTest`（10 个，PostgreSQL + Redis 容器，真实 HTTP）覆盖：
    - 三种类型的 schema 与代码规则（缺字段、枚举、范围、类型、多余字段、小数格式，以及各条代码规则）；
    - 不可交易的交易对；
    - 新建 → 修改 → 启动（重复启动）→ 运行中修改 / 删除被拒 → 暂停 → 删除的完整生命周期，以及审计记录的顺序、结果、错误码和前后快照；
    - 别人的实例 404 且不留记录；
    - 第 6 个启动被拒，暂停一个后可以启动；
    - 8 个并发启动只有 5 个成功；
    - 信号分页与计数。
  - `./gradlew build` 通过。
  - 本机（经 gateway，admin）：
    - 三种类型各建一个实例；错误参数返回逐项的 `errors`；修改成功。
    - 再建 3 个定投，前 5 个启动成功，第 6 个 409 `STRATEGY_LIMIT_REACHED`（`limit` 5）；运行中修改 / 删除 409。
    - 全部暂停并删除后列表为空。
    - audit-service 中的 `STRATEGY_*` 记录与操作一致：创建 6、修改 1 + 失败 1、启动 5 + 超限失败 1、暂停 6（其中一个原本已暂停）、删除 6 + 失败 1。

---

## P7-T05 分片调度与状态快照

**目标：** 策略实例分布在多个 strategy 服务实例上运行，可故障转移。

**实现要点：**
- 每个服务实例在 Redis 注册租约 `strategy:instances:{id}`（TTL 15 秒，每 5 秒续约）；每 5 秒读取存活实例列表，用 Rendezvous Hashing（HRW）计算自己负责的策略实例集合，差量启动 / 停止。
- 每个运行中的策略实例一个虚拟线程；事件（K 线、成交、定时）投递到该实例的队列。
- 每处理一个事件后把状态写入 Redis `strategy:state:{id}`；接管时加载快照，再通过 market-data 的历史 K 线接口补读快照之后的 K 线（strategy 不直接访问 market schema），然后切换到实时流。
- 消费 `md.bars.1m`、`md.bars.agg`、`order.events`（独立消费组，每个服务实例都收到全部消息，只分发给自己负责的策略实例）。

**验证：** 单元测试 HRW 分配的稳定性（增加一个实例时迁移比例接近 1/N）；集成测试两个服务实例的分配无重叠、无遗漏。

**Checklist：**
- [x] 分配无重叠、无遗漏
- [x] 快照与补读后状态正确

**完成情况（2026-12-09）：**
- 用户决定（2026-12-09）：历史 K 线走 market-data 新增的内部接口 `GET /internal/market/{symbol}/bars`（参数和返回与公开接口相同），契约在新库 `libs/market-data-api`；Keycloak 新增 scope `internal.market-data` 授给 `svc-strategy`；strategy 现在就用 Vault AppRole `strategy` 读 `svc-strategy` 的密钥（P7-T09 也要用）。
- market-data：
  - `InternalMarketController` 与公开接口共用 `BarService.history`；`BarResponse` 移到 `libs/market-data-api`（OpenAPI 结构名不变，前端类型不受影响）。
  - 成为契约测试的生产方（`contracts/strategy/`：按开始时间补读、未知交易对 404）。
- 配套：
  - `scripts/keycloak-service-clients.sh` 加 `internal.market-data`，已在本机 Keycloak 执行并用 `keycloak-export.sh` 导出 realm（只多了这个 scope 和 `svc-strategy` 的默认 scope）；
  - `scripts/vault-init.sh` 的 `APPROLES` 加 `strategy`，`.env.example` 加 `VAULT_ROLE_ID_STRATEGY` / `VAULT_SECRET_ID_STRATEGY`；
  - `deploy/keycloak/README.md`。
- strategy（实现细节见 design.md 5.7.2 的 P7-T05 说明）：
  - `scheduler/`：`Hrw`（Rendezvous Hashing）、`ShardScheduler`（每 5 秒续约、重算、差量启停）、`StrategyRunner`（每个实例一个虚拟线程和队列，快照、补读、定时）、`Runners`、`RuntimeMetrics`；
  - `client/`：`MemberLeases`（租约）、`RuntimeStateStore`（快照，Lua 按 `owner` 防止旧持有者覆盖）、`MarketDataBarsClient`（历史 K 线，分页）；
  - `strategy/StrategyLogic` / `StrategyLogicFactory` / `StrategyLogics`：策略逻辑的接口，P7-T06 到 P7-T08 每种类型提供一个工厂 bean，在那之前三种类型都空转；
  - `listener/StrategyEventsListener`：每个服务实例一个随机消费组，从末尾读 `md.bars.1m`、`md.bars.agg`、`order.events`，分给本实例的运行器；
  - 参数 `strategy.runtime.*`（`StrategyProperties.RuntimeSettings`，默认值写在代码里，不放 Nacos）；不跑策略的测试设 `strategy.runtime.enabled=false`。
- 本机实测中发现并修复了一个问题：`@PreDestroy` 执行时 Redis 连接工厂已经停止，删不掉自己的租约，其他实例要等 15 秒租约过期才接管。改为在 `ContextClosedEvent` 上停止运行器并删除租约，集成测试加了"正常停止后租约立即消失"的断言。
- 验证：
  - 单元测试：
    - `HrwTest`：分配与成员顺序无关；4 个成员时各约 25%；从 1 到 6 个成员，每加一个，迁移比例都接近 1/N（误差 2% 以内），且迁移的都去了新成员；成员离开时只有它的实例迁移；3 个成员各自算出的集合无重叠、无遗漏。
    - `StrategyRunnerTest`：接管时从快照恢复，从最后一根起补读，同一时间的 K 线替换，补读期间到达的旧实时 K 线被丢弃、新的按顺序处理；无快照时读预热；历史接口失败时继续用实时 K 线；订单事件只收本用户本交易对；到期定时先执行；快照被别人认领后停止。
    - `MarketDataBarsClientTest`：长缺口按窗口分页。
  - 集成测试 `ShardingIntegrationTest`（PostgreSQL + Redis 容器，同一 JVM 中启动多个应用，market-data 和令牌端点用本地 HTTP 服务模拟）：
    - 两个实例分配 10 个运行中的策略实例，无重叠、无遗漏，快照的 `owner` 与运行者一致；
    - 一个正常停止后租约立即删除，另一个接管全部；接管的实例从快照最后一根起补读，得到更新后的那根和新的一根，之后的实时 K 线只处理一次，没有重复、没有遗漏；
    - 第三个实例加入后重新分配，仍无重叠、无遗漏；
    - 暂停、删除的实例停止运行。
    - 连续 3 次运行都通过，每次约 11 秒。
  - 契约测试：market-data（生产方）2 个、strategy（消费方）2 个。
  - `./gradlew build` 通过。
  - 本机：
    - strategy 用 AppRole `strategy` 启动；
    - `svc-strategy` 令牌调 market-data 内部 K 线接口 200，`svc-order` 令牌 403，无令牌 401，经 gateway 404；
    - 两个 strategy 实例（8086、8096）互相看到对方（`strategy_members` 为 2），停止 8096 后它的租约立即消失，8086 的成员数变为 1。
    - 因为浏览器面板已关闭、没有用户令牌，本机没有建策略实例看分配；分配和接管由集成测试覆盖。

---

## P7-T06 均线交叉策略

**实现要点：** 参数：交易对、K 线周期、快线 / 慢线周期、每次金额。快线上穿慢线 → 市价买入（按金额）；下穿 → 市价卖出全部持有该币（以策略自身记录的持仓为准）。只在 K 线收盘时判断。

**验证：** 用固定 K 线序列的单元测试断言信号时点；连 mock 回放运行，看到信号与订单。

**Checklist：**
- [x] 无未来数据（只用已收盘 K 线）
- [x] 重复 K 线不产生重复信号

**完成说明（2026-12-09）：**
- 用户决定：
  - T06 只产生信号（写 `signal` 表），下单执行器、`strategy.signals` 和"看到订单"的验证留给 P7-T09；
  - 策略按订单事件上的幂等键识别自己的成交：order 在订单上保存 Idempotency-Key（`V3__order_idempotency_key.sql`，回填旧订单），`OrderEvent` 新增可空字段 `idempotencyKey`（BACKWARD 兼容，已注册 v2）；
  - 卖出全部时策略记录的持仓含了被扣掉的手续费，由 P7-T09 的执行器按 ledger 可用余额截断（届时给 `svc-strategy` 加 `internal.ledger`）。
- 实现见 design.md 5.7.2"均线交叉（P7-T06）"：
  - `strategy/MaCrossLogic`、`MaCrossLogicFactory`、`MaCrossParams`、`MaCrossState`、`SignalIds`、`StrategyContext`；
  - `service/SignalService` + `SignalServiceImpl`（`SignalMapper.insertIfAbsent`）；
  - `StrategyLogic.resumeFrom`（参数改了周期时重新预热）；
  - 运行器把 `StrategyContext` 交给逻辑工厂；`OrderUpdate` 带上 `idempotencyKey`。
- 验证：
  - 单元测试 `MaCrossLogicTest`（8 个，固定 K 线序列，快线 2 / 慢线 3）：
    - 交叉的那根收盘前不产生信号，下一根到达时产生，触发时间 = 该根收盘时间，原因里的均线值正确；
    - 没有持仓时下穿不产生信号；
    - 未收盘 K 线的多次更新只取最后一次；重复、更早的 K 线和从快照重启后重放都不再产生信号；
    - 卖出数量 = 自己信号订单的累计成交（部分成交、重复事件、别的实例和手动订单都不影响），卖出成交后持仓归零；持仓和未完结订单在重启后保留；
    - 预热历史和暂停期间的交叉不执行，过旧的交叉不执行，定时回调能收盘最后一根，改周期参数后重新预热。
  - 集成测试：`StrategyIntegrationTest.aSignalIsRecordedOncePerId`（同一 ID 只存一条）；order 的 `OrderPlacementIntegrationTest` 检查订单上保存了幂等键，`OrderSubmitIntegrationTest` 检查 `OrderAccepted` 事件带上幂等键；`ShardingIntegrationTest` 用测试逻辑替换 MA_CROSS 的工厂（允许 bean 覆盖）后照常通过。
  - `./gradlew build` 通过。
  - 本机连 mock 回放：
    - 直接在库里建了一个运行中的 MA_CROSS 实例（BTC/USD，1m，快线 2、慢线 3，每次 20 USD；没有浏览器登录，未经接口创建）；
    - 约 8 分钟内产生 2 个买入信号（触发时间 10:48、10:52），与 market-data `bar_1m` 中的收盘价手算一致（如 10:48：SMA(2)=45005.0225、SMA(3)=44973.2883，上一根 44965.27 < 45044.50），10:50 的下穿因没有持仓没有信号；
    - 停止 strategy 再启动，从快照补读后信号仍是 2 条；
    - 验证后把实例改为暂停。订单部分在 P7-T09 验证。

---

## P7-T07 定投策略

**实现要点：** 参数：交易对、间隔（1 小时 / 1 天 / 1 周）、每次金额（不低于交易对最小下单金额）。到点市价按金额买入；错过执行时间（例如实例迁移期间）只补执行一次。

**验证：** 单元测试（可控时钟）覆盖正常执行、错过多次只补一次；连 mock 设为 1 小时间隔，用可调时钟或测试配置验证。

**Checklist：**
- [x] 补执行只一次
- [x] 金额下限校验

**完成说明（2026-12-09）：**
- 用户决定：
  - 从启动时刻起按间隔执行，启动时立即买第一次（不按 UTC 整点 / 零点对齐）；
  - 暂停期间错过的不补，再启动时按新的启动时刻重新开始；只有运行中错过的（迁移、中断）补一次；
  - 金额下限在启动时重新校验（400 `INVALID_STRATEGY_PARAMS`），每次买入前也按当前最小下单额检查，低于下限跳过并记警告。
- 实现见 design.md 5.7.2"定投（P7-T07）"：
  - `strategy/DcaLogic`、`DcaLogicFactory`、`DcaParams`、`DcaState`；
  - `StrategyContext.pairRules`（运行器经 `PairRulesClient` 读 `md:assets`）；
  - `RunningInstance.startedAt`；
  - `StrategyServiceImpl.start` 先重新校验参数。
- 验证：
  - 单元测试 `DcaLogicTest`（8 个，调用时直接传入时间）：启动时买第一次、之后每个间隔一次，提前触发不买；中断 5 个时点只补一次（最近的时点），之后按原计划；从快照接管继续原计划、只补一次，旧持有者同时决定得到同一个信号 ID；暂停后再启动按新时刻开始、不补暂停期间；`1w` 是 7 天；当前最小下单额高于金额时跳过（无最小额时按 10 USD），不可交易时跳过；读不到交易对规则时 1 分钟后重试同一次买入、重试状态在重启后保留，重试跨过下一个时点也只买一次。
  - 集成测试 `StrategyIntegrationTest.startRejectsAnAmountBelowARaisedMinimum`：建实例后把 `md:assets` 的最小下单额提高到 20 USD，启动返回 400（`amount` / `minNotional`），实例仍是暂停。
  - `./gradlew build` 通过。
  - 本机连 mock（直接在库里建运行中的 1h 定投实例，BTC/USD，15 USD）：
    - 启动后立即产生一个买入信号，触发时间 = `started_at`（11:14:03），快照的 `nextRunAt` 是 12:14:03；
    - 停止 strategy，把 `started_at` 和快照一起往前移 3.5 小时（相当于 07:44 买过之后服务中断，08:44、09:44、10:44 三次没执行），再启动：只产生一个买入信号（10:44:03，原因 `once for 3 due buys missed`），`nextRunAt` 变为 11:44:03；
    - 验证后把实例改为暂停。下单在 P7-T09 验证。

---

## P7-T08 网格策略

**实现要点：** 参数：交易对、价格上下限、格数、每格数量。启动时在区间内等距挂买卖限价单（GTC）；某格成交后挂反向单；暂停时撤销全部挂单；价格超出区间时不再补单。挂单状态以 `order.events` 为准。

**验证：** 单元测试覆盖启动挂单、成交补反向单、暂停撤单；连 mock 运行，看到成交后自动挂反向单。

**用户决定（2026-12-09）：**
- 先做 P7-T09（信号 Outbox、下单执行器、pause-all），网格建在它之上，用真实订单验证成交后挂反向单和暂停撤单。
- 启动时只在当前价（`md:last`）以下的格位挂限价买单；第 i 格买单成交后在第 i+1 格挂卖单，第 i 格卖单成交后在第 i−1 格挂买单。只需要 USD，卖出的都是网格自己买到的币。格位 = 下限 + i × (上限 − 下限) / 格数，i = 0..格数。
- 挂单被拒（R08 与其他用户挂单交叉、余额不足、Alpaca 403）或过期时，该格位稍后重挂（延迟 `strategy.grid.retry-after`，默认 5 分钟，每次是新的信号），每次被拒记一条警告。
- "价格超出区间时不再补单"：最新价在 [下限, 上限] 之外时不挂新单（反向单和重挂都等待），已有挂单保留；价格回到区间内后再挂等待中的单。
- 暂停撤单（第二次确认，2026-12-09）：order 新增内部接口 `POST /internal/users/{userId}/orders/{orderId}/cancel`（`libs/order-api`，以 `system:strategy` 代用户记审计，扣用户令牌桶，总是返回订单当前状态）；strategy 的定时任务（ShedLock）对 `PAUSED` / `DELETED` 实例的每笔未终态订单调用它，重复到全部终态（还没被 Alpaca 接受的订单下一轮再撤）。
- 再次启动（同上）：参数没改时沿用格子状态——持币的格子重新挂卖单，持 USD 的格子只在当前价以下重新挂买单；暂停期间改过参数就重新布网格，之前买到的币留在用户余额里（记日志）。

**Checklist：**
- [x] 订单与网格格位一一对应
- [x] 暂停后无残留挂单
- [x] 每用户配额消耗可控（启动时挂单数受令牌桶约束，分批提交）

**完成说明（2026-12-09）：**
- 实现见 design.md 5.7.2"网格（P7-T08）"：
  - strategy：`strategy/GridLogic` / `GridLogicFactory` / `GridParams` / `GridState`；`StrategyContext` 新增 `lastPrice`（`md:last`，经 `PairRulesClient`）和 `orderStatuses`（`signal` 表）；`SignalDraft.key`（网格信号 ID 由启动时刻 + 格子 + 方向 + 上一个信号 ID 决定，旧信号 ID 不变）；参数 `strategy.grid.*`（`retry-after` 5 分钟、`batch-size` 10、`batch-interval` 1 分钟、`cancel-interval` 15 秒）。
  - 暂停撤单：order 新内部接口 `POST /internal/users/{userId}/orders/{orderId}/cancel`（`CancelService.cancelIfOpen`，契约 `strategy_cancel`）；strategy `job/InactiveOrdersCancelJob`（ShedLock，迁移 `V2__strategy_grid.sql` 建 `shedlock` 和未终态订单的部分索引）→ `SignalExecutionService.cancelOrdersOfInactiveInstances`；执行器不为非 `RUNNING` 实例的信号下单（`SKIPPED`）。
  - 实现中补充的决定：价格在区间外时不布网格（等价格回到区间内），否则从区间下方启动的网格永远不会挂单。
- 验证：
  - 单元测试 `GridLogicTest`（10 个）：格位取整；启动只在当前价以下挂买单、每批 2 笔、近价优先；买单成交在上一格挂卖单、卖单成交回原格买；被拒 5 分钟后作为新信号重挂；错过的成交从 `signal` 表补读；区间外不布网格、不挂新单，回到区间后再挂；接管后同一决定得到同一信号 ID；暂停后再启动沿用格子（撤掉的卖单立即重挂、当前价以下的买单重挂）；改参数后重新布网格。
  - strategy 集成测试：暂停实例的信号不下单（`SKIPPED`）；暂停实例的挂单被逐笔撤销直到终态（`CANCEL_REQUESTED` → `CANCELED` 后不再调用），运行中实例的订单不动；原有执行器测试改为运行中实例。
  - order 集成测试 `aStrategyCancelOfOneOrderAnswersItsStatus`：已接受的订单 `CANCEL_REQUESTED` → `CANCELED`，再撤返回 `CANCELED`（不报错），`UNKNOWN` 订单原样返回、不记审计，别人的订单 404；`ORDER_CANCEL` 执行者 `system:strategy`、代该用户。
  - 契约测试：order → strategy `strategy_cancel`，生产方和消费方都通过。
  - 本机连 mock（实例 9，BTC/USD 44700–45300、6 格、每格 0.0005）：最新价 45161.7 时布网格，在 44700–45100 挂 5 笔买单；45100 买单成交后 3 秒挂出 45200 卖单，卖单成交后在 45100 重新买入。暂停后撤单任务把 5 笔挂单全部撤成 `CANCELED`，mock 上没有未完结订单，`ORDER_CANCEL` 执行者 `system:strategy`、代该用户。参数不变再启动：恢复日志"4 buys and 0 sells to place"，当前价以下的 4 笔买单重新挂出；再次暂停后同样全部撤销。实例现为暂停。
  - `./gradlew build` 通过。

---

## P7-T09 信号与下单执行器、重置联动

**实现要点：**
- 信号 ID 确定性生成（`实例ID + 触发时间 + 动作`），写入 `signal` 表并经 Outbox 发到 `strategy.signals`。
- 下单执行器消费 `strategy.signals`，调用 order `POST /internal/orders`（`svc-strategy` 客户端凭证，`source = STRATEGY`，`onBehalfOf` 为策略所属用户，`Idempotency-Key` = 信号 ID）。
- strategy 提供 `POST /internal/users/{userId}/pause-all`（审计 `STRATEGY_PAUSE`，执行者 `system:account-reset`）；去掉 P6-T07 中"strategy 未部署时跳过"的逻辑。
- 指标 `strategy_signals_total`。

**验证：** 重复投递同一信号只产生一笔订单；重置账户时该用户策略全部暂停。

**Checklist：**
- [x] 信号幂等
- [x] 重置联动生效
- [x] 审计中策略下单的 `onBehalfOf` 正确

**完成说明（2026-12-09，用户决定在 P7-T08 之前完成）：**
- 沿用 P7-T06 的决定：卖出全部时按 ledger 可用余额截断（`svc-strategy` 新增 `internal.ledger`，Keycloak 脚本已执行、realm 已导出）。
- 实现见 design.md 5.7.2"信号与下单执行器（P7-T09）"：
  - `libs/events-schema` 新增 `StrategySignal`（`strategy/StrategySignal.avsc`，`Topics.STRATEGY_SIGNALS`，已注册 v1）；`SignalServiceImpl` 在同一事务写信号行和 Outbox，计 `strategy_signals_total`；
  - 执行器 `listener/SignalExecutorListener`（消费组 `strategy-executor` / `strategy-signal-status`）、`service/impl/SignalExecutionServiceImpl`、`client/OrderPlacementClient`、`client/LedgerBalancesClient`、`SignalMapper.recordOrder`；
  - order：`SystemOrderRequest.source` 接受 `STRATEGY`，审计执行者 `system:strategy`；
  - 新库 `libs/strategy-api`（`StrategyInternalApi.pauseAll` → `PauseAllResponse`），strategy `controller/InternalStrategyController`，`StrategyService.pauseAll`；account 改用它，删掉自己的 `StrategyInternalApi` 和"未部署就跳过"，步骤结果记 `strategies paused: N`。
- 验证：
  - order 集成测试：同一信号 ID 两次调用只有一笔订单、一次冻结，订单 `source = STRATEGY`、`idempotency_key` 是信号 ID，`ORDER_CREATE` 的执行者 `system:strategy`、`onBehalfOf` 为用户；重置期间策略订单被拒（`ACCOUNT_RESETTING`）。
  - strategy 集成测试（`StrategyIntegrationTest`，order / ledger / 令牌端点用本地 HTTP 服务模拟）：
    - 新信号写一条 `strategy.signals` Outbox 消息，重复信号不写；
    - 同一信号执行两次，两次请求的幂等键相同、只得到一笔订单，订单 ID 和状态写回信号；`order.events` 把状态更新为 `FILLED` 后，迟到的下单响应和别的订单的事件都不覆盖；
    - 卖 0.0025 BTC 而可用 0.0024937 时按 0.002493 下单；可用低于最小下单量时不下单、记 `SKIPPED`；order 返回 400 时记 `INVALID`、不重试；
    - `pause-all` 暂停该用户两个运行中的实例（别人的不动），再调一次返回 0，`STRATEGY_PAUSE` 的执行者 `system:account-reset`、代该用户；用户令牌 403。
  - account：`AccountResetIntegrationTest` 检查重置调用了 `pause-all`、步骤结果 `strategies paused: 1`；`ResetCrashScenarioTest`（每一步之后 `kill -9`）通过。
  - 契约测试：order → strategy（`strategy_order`）、ledger → strategy（`balances`）、strategy → account（`pause_all`），生产方和消费方都通过。
  - `./gradlew build` 通过。
  - 本机端到端（连 mock，用户同意后停掉旧的 order，用新代码启动 order、strategy）：
    - 重新启动 1h 定投实例（15 USD）：信号经 Outbox → `strategy.signals` → 执行器下单，订单 74（`source = STRATEGY`、`idempotency_key` = 信号 ID）在 mock 成交（0.000331606 BTC @ 45234.34），信号的 `order_status` 经 `order.events` 变为 `FILLED`；审计 `ORDER_CREATE` 执行者 `system:strategy`、代该用户。
    - 把同一条信号消息复制一行重新投递：执行器再次调用 order，得到同一笔订单 74，该幂等键的订单仍只有 1 笔。
    - `svc-account` 令牌调 `pause-all`：第一次 `{"paused":1}`，第二次 `{"paused":0}`，审计 `STRATEGY_PAUSE` 执行者 `system:account-reset`、代该用户；`svc-order` 令牌 403。
    - 中途发现：本机 IP 变过（192.168.188.174 → .153），早先启动的 ledger 在 Nacos 里还是旧地址，risk 调 ledger 持仓汇总超时，第一笔策略订单因此 `REJECTED_LOCAL`（`RISK_UNAVAILABLE`），信号也如实记了这个状态。重启 ledger、risk 后正常。与本任务代码无关。

---

## P7-T10 前端：策略页

**实现要点：** `/strategies`：实例列表（类型、交易对、状态、累计信号数）；创建表单按类型的 JSON Schema 动态生成；启动、暂停、删除；信号记录与对应订单链接。

**Checklist：**
- [x] 三种策略都可从界面创建并运行
- [x] 达到上限时界面提示
- [x] E2E：创建定投策略并看到首笔订单

**完成说明（2026-12-09）：**
- 代码在 `web/src/modules/strategies/`：
  - `api/strategies.ts`：查询与操作（key 以 `STRATEGIES_QUERY_KEY` 开头，操作后整体失效）；
  - `utils/paramsForm.ts`：把类型的 JSON Schema 变成字段（`enum` → 下拉、`integer` → 整数带上下限、其余 → 小数带 `pattern`），客户端按 schema 校验，服务端 `INVALID_STRATEGY_PARAMS` 的 `errors` 按字段显示（每个字段取第一条）；
  - `utils/paramText.ts`：参数名、选项、规则的文案，单位取交易对的基础 / 计价资产；
  - 组件：`StrategyTable`、`CreateStrategyDialog`、`SignalsCard`（分页，订单号打开 `OrderDetailDrawer`）、`StrategyStatusBadge`。
- `ApiError` 新增 `properties`：Problem Details 里除标准字段和 `code` / `traceId` 以外的字段（如 `errors`、`limit`）。
- 页面行为：
  - 启动时 409 `STRATEGY_LIMIT_REACHED` 提示上限（`limit` 取自响应）。
  - 只有暂停的实例能删除（二次确认）；暂停网格时提示会撤销其挂单。
  - 后端的 `reason` 是英文自由文本，按多语言规则不显示；信号状态先查 `orders.status.*`，再查 `strategies.signals.status.*`（`SKIPPED` / `INVALID`）。
- 刷新：
  - `user:orders` 推送时重新读列表。
  - 有运行中的实例时每 5 秒重新读列表：执行器跳过的信号、本地拒单不发订单事件，信号数照样会变。
  - 信号列表里有未终态订单时每 3 秒重新读：信号的订单状态由 strategy 消费 `order.events` 写入，可能晚于推送。
- 语言包加了 `strategies.*` 和六个错误码；E2E 前置检查加了 strategy。
- 验证：
  - 单元测试：`paramsForm.spec.ts`（字段、校验、提交值、服务端错误）、`StrategiesView.spec.ts`（列表、按 schema 创建、服务端字段错误、上限提示、信号与订单链接、删除确认）、`http.spec.ts`（`properties`）。`pnpm -C web test`（180 个）、`lint`、`build` 通过。
  - E2E `strategies.spec.ts`（连 mock）：
    - 新用户创建 1d 定投并启动，首笔买单在 mock 成交，信号显示"已成交"，点订单号看到成交明细；暂停、删除后列表为空。
    - 均线交叉和网格（42000–48000、3 格）都从表单创建并启动；网格在 42000 / 44000 挂买单，暂停后挂单被撤销。
  - 全部 5 个 E2E 场景通过；`./gradlew build` 通过。
  - 中途发现：网格范围起初设为 20000–100000，买单超出风控 R04 价格带（±10%），全部 `REJECTED_LOCAL`，不发订单事件，列表的信号数一直不更新。因此加了运行中定时重读，测试改用价格带内的范围。
  - 本机重启了 account、audit-service：IP 变过，它们在 Nacos 里还是旧地址，经 gateway 返回 500。重启 account 已经用户同意。
  - 浏览器目视检查未做：开发账号登录失败，代为注册测试用户的操作被拦下。

---

## P7-T11 策略迁移测试与大盘

**实现要点：**
- 集成测试：两个 strategy 实例运行 10 个策略实例，杀掉其中一个，另一个在 30 秒内接管全部；期间信号不重复下单、不遗漏（定投补一次）。
- Grafana"交易"大盘增加：策略信号数（按类型、动作）、按来源统计的订单。

**Checklist：**
- [x] 迁移测试通过
- [x] 大盘更新已提交

**完成说明（2026-12-09）：**
- 迁移测试 `services/strategy/src/integrationTest/.../failover/StrategyFailoverIntegrationTest`：
  - 环境：PostgreSQL + Redis 容器，两个 strategy 实例作为独立进程运行（`ChildProcess` 复制自 order；进程的 classpath 由 Gradle 以系统属性 `failover.service-classpath` 传入）。
  - 场景：插入 10 个运行中的 1h 定投实例，`started_at` 设为 1 小时前再加 35 秒。启动时立刻买第一笔，第二笔在 35 秒后到期。
  - 在第二笔到期前 8 秒，`kill -9` 运行实例较多的那个进程（租约留在 Redis，等 TTL 过期）。
  - 检查：
    - 另一个进程在 30 秒内运行全部 10 个（`strategy_runners_active`），所有快照的 `owner` 都是它；
    - 接管晚于第二笔的到期时间，即这笔买入确实在宕机期间到期；
    - 被迁移实例的第二笔由新持有者补做（信号 `created_at` 晚于到期时间）；
    - 再等 5 秒后，每个实例恰好 2 条信号、2 个不同的到期时点，Outbox 中 `strategy.signals` 消息 20 条，信号 ID 与表中一一对应。
  - 不连 Kafka（信号留在 Outbox，执行器关闭）。"一条信号只下一笔单"由执行器以信号 ID 作幂等键保证，已在 P7-T09 的 `StrategyIntegrationTest` 中测试，这里只验证迁移不会产生重复或遗漏的信号。
  - 两次运行：被杀进程上的实例分别是 6 个和 9 个，接管耗时 14.9 秒和 15.3 秒（第二笔都在杀掉后 8 秒到期）。
- 交易大盘 `deploy/grafana/dashboards/trading.json` 新增 Strategies 一行：
  - `Strategy signals by type and action`：`strategy_signals_total`，按 `strategy_type`、`action`；
  - `Orders by source`：`trade_orders_total`，按 `source`（MANUAL / STRATEGY / RESET）；
  - `Running strategy instances`：每个服务实例的 `strategy_runners_active`，加上 `strategy_members`。
- 验证：
  - `./gradlew :services:strategy:integrationTest`（21 个，含新测试和 `ShardingIntegrationTest`）通过；`./gradlew build` 通过。
  - 本机 Prometheus 中两条新查询都有今天的数据：信号 DCA / GRID / MA_CROSS 的 BUY，订单按来源 MANUAL / STRATEGY / RESET。
  - 本机 Grafana 已重新加载交易大盘（22 个面板，API 中能看到新加的 4 个）。

---

## P7 阶段验收

- [x] 资产页净值曲线、分布、持仓盈亏正确
- [x] 风控 R06 / R07 生效
- [x] 三种策略可创建、运行、暂停，自动下单
- [x] 策略实例迁移不重复下单
- [x] 重置时策略自动暂停

**阶段验收说明（2026-12-10，alpaca-mock）：**
- **测试**：
  - `./gradlew build integrationTest --continue`：JVM 单元测试 997 个、集成测试 314 个、契约测试 52 个（按各模块 `build/test-results` 统计），没有跳过。
  - 其中 2 个集成测试在全量并行运行时失败，单独运行通过。原因都已查明并修复（见下文"验收中修复"），修复后单独重跑通过。
  - 前端 180 个测试通过。
- **资产页**：
  - 自动化测试：ledger `PortfolioProjectionIntegrationTest`、属性测试 `LedgerInvariantsPropertyTest`、`CostRulesTest`；前端 `PortfolioView` 等组件测试。
  - 浏览器检查：P7-T03 时页面上的汇总、持仓、分布与 `GET /api/portfolio` 一致。
  - 开发库核对（只读 SQL）：
    - 162 条用户余额与读模型 `position` 的数量逐条相同，没有落后的 `balance_version`；
    - 平均成本都等于 成本 ÷ 数量；
    - 27 个用户的 `initial_funds` 都等于上次重置以来分配的 USD 之和；
    - `equity_snapshot` 在 ledger 运行期间每小时都写入了，每小时 16 个用户。
- **R06 / R07**：
  - 本机 Nacos `risk.yaml` 中两条规则都已打开（R06 50%、R07 80%）。
  - 自动化测试：risk `PortfolioRulesIntegrationTest`（7 个）。
  - 本次用 grpcurl 直接调 risk，对 trading E2E 的用户（约 45 USD 的 BTC + 955 USD）：100 USD 买单通过，900 USD 买单被 R07 拒绝（BTC 会占 94.52%）。
  - R06 的本机实测沿用 P7-T02 的记录（临时把比例调到 0.001，买单被拒、卖单通过）；开发库里已有 R06、R07 各一笔真实的本地拒单。
- **三种策略**：
  - E2E `strategies.spec.ts` 两个场景通过：定投首笔订单成交；均线交叉、网格从表单创建并启动，网格挂单，暂停后挂单被撤销。
  - 策略逻辑和执行器的测试：`MaCrossLogicTest`、`DcaLogicTest`、`GridLogicTest`、`StrategyIntegrationTest`（18 个）。
- **迁移不重复下单**：`StrategyFailoverIntegrationTest`（`kill -9` 后约 15 秒接管，每个到期买入只有一条信号、一条消息）、`ShardingIntegrationTest`；下单以信号 ID 作幂等键（P7-T09）。
- **重置时策略自动暂停**：
  - 自动化测试：account `AccountResetIntegrationTest`（调用 `pause-all`）、`ResetCrashScenarioTest`；契约测试 strategy → account。
  - 这次在 E2E `reset.spec.ts` 里加了一步：重置前建一个定投并启动（首笔买单成交），重置后策略页显示已暂停。开发库中该实例（21）的 `STRATEGY_PAUSE` 执行者是 `system:account-reset`。
- **浏览器与大盘**：
  - E2E 全部 6 个场景通过。
  - 交易大盘的新查询在 E2E 后都有数据：定投 / 网格信号、`STRATEGY` 来源订单、1 个服务实例上运行的策略实例数。
- **验收中修复**：
  - `scripts/audit-archive.sh`：在 `set -o pipefail` 下，`pg_restore --list | grep -q` 会在 grep 提前退出时因 SIGPIPE 判为失败，把正常的转储当作"不含数据"而中止（不会误删，但会拒绝归档）。改为先读出整个列表再查找。`ArchiveScriptIntegrationTest` 在全量运行时因此失败过一次。
  - account `AccountResetIntegrationTest`：上一个测试的重置 Saga 仍在重试时，下一个测试开头的 `TRUNCATE` 与它死锁。现在清表遇到死锁会重试（最多 3 次）。只改了测试。
- **开发环境**：两个 E2E 一次性用户留下了 4 个运行中的策略实例（13、14、16、17）。它们来自 P7-T10 调试网格场景时失败的两次 E2E 运行，失败后没有执行清理。
- **已知问题（之后处理）**：
  - P5 验收记下的三项已知问题仍未复查；
  - E2E 中途失败时不会清理它建的策略，残留的实例会继续运行。
