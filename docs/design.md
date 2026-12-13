# crypto-trading 系统设计文档

本文档描述 crypto-trading 的系统设计：业务模型、服务划分、核心流程、数据与接口、安全、可观测性、部署、工程结构、前端、测试与实施路线。各组件的版本与使用场景见《crypto-trading 技术栈清单》，全部已定决策汇总在附录 A。

---

## 1. 背景与目标

crypto-trading 是一个**学习用**的微服务项目：基于 Spring Boot / Spring Cloud 搭建完整的服务体系，接入 Alpaca 的**加密货币现货模拟盘**，实现行情、下单、账本、风控、策略、审计、可观测性和云原生部署的完整闭环。

### 1.1 目标

1. 多用户：用户在平台自助注册，自动获得虚拟资金，无需注册 Alpaca。
2. 实时行情：订阅 Alpaca 加密货币行情，在浏览器中实时展示 K 线、订单簿和成交。
3. 交易：支持手动下单和策略自动下单；每笔订单真实提交到 Alpaca 模拟盘成交。
4. 账本：本地维护每个用户的多币种复式账本，平台总额定期与 Alpaca 对账。
5. 工程：覆盖服务治理、数据与缓存、分布式协同、自动扩缩容、统一可视化、审计、安全、文档、测试和 DevOps 全链路。

### 1.2 非目标

- 不做实盘交易，系统层面禁止连接 live 环境。
- 不做合约、杠杆、做空；只做现货，订单只有市价和限价。
- 不做用户之间的内部撮合，所有订单都到 Alpaca 成交。
- 不追求策略收益，策略只用于驱动系统负载。
- 不做供应链安全（依赖 / 镜像扫描、SBOM、镜像签名）。
- 不使用云托管服务（如 EKS、RDS、MSK）。主环境是本地 k3d；必要时在一台 EC2 上以与本地完全相同的 k3d 方式运行（第 10.6 节）。
- 第一版不做回测服务和通知服务。

---

## 2. 外部约束与关键假设

### 2.1 Alpaca 加密货币现货规则（来自官方文档）

| 规则 | 内容 | 对设计的影响 |
| --- | --- | --- |
| 订单类型 | market、limit、stop_limit | 本项目只用 market、limit |
| 有效期 | `gtc`、`ioc` | 下单接口只接受这两个值 |
| 下单方式 | 按 `qty`（数量）或 `notional`（金额），每个币种精度不同，如 BTC/USD 最小 0.0001 | 全程 `BigDecimal`；精度规则从资产元数据读取并缓存 |
| 保证金 / 做空 | 不支持 | 账本只有"可用 / 冻结"两种余额状态 |
| 单笔上限 | 每笔订单金额不超过 20 万美元 | 风控硬规则（用户资金远小于此值，实际不会触发） |
| 手续费 | 按 30 天交易量分档（第一档挂单 15bp / 吃单 25bp），以**收到的资产**扣除，日终入账，可通过 Activities API 查询；文档未说明模拟盘是否收费 | 用户手续费先估后调（5.4.5） |
| 交易时间 | 7×24 小时 | 无停机窗口，必须支持零停机发布 |
| 交易对格式 | `BTC/USD`（带斜杠） | URL 路径中改写为 `BTC-USD` |
| 行情 | WebSocket `v1beta3/crypto/us` 提供成交、报价、订单簿、分钟 K 线、日 K 线；免费档有额度限制 | 单连接 + 内部扇出；默认订阅 5 个交易对 |

### 2.2 关键假设（待验证，见第 15 节）

- A1：同一 API Key 的行情 WebSocket 同时只允许一条连接 → 行情连接由 market-data 的 Leader 持有。
- A2：同一账户的成交回报流同时只保持一条连接 → 由 order 的 Leader 持有。
- A3：REST 限流按 API Key 计算，约 200 次 / 分钟，所有用户共享。
- A4：Spring Cloud Alibaba 2025.1.0.0 在 Boot 4.1 + Spring Cloud 2025.1.x 最新版上可正常工作。
- A5：Alpaca 模拟账户初始权益约 10 万美元，按每人 1,000 USD 约可容纳 100 个用户。

---

## 3. 总体架构

### 3.1 账户模型

```mermaid
flowchart TB
    subgraph Alpaca[Alpaca 模拟盘]
        AA[平台账户<br/>一个 API Key<br/>真实持有全部现金与币]
    end
    subgraph Ledger[本地账本 ledger]
        P[PLATFORM 账户<br/>未分配资金池]
        U1[用户 A 虚拟子账户]
        U2[用户 B 虚拟子账户]
        U3[...]
    end
    P -- 注册时划拨 1,000 USD --> U1 & U2 & U3
    U1 & U2 & U3 -- 重置时归还 --> P
    Ledger -. 每小时对账：PLATFORM + 全部用户 = Alpaca 账户 .-> AA
```

- 本地账本中有一个特殊账户 `PLATFORM`（userId = `'0'`），代表 Alpaca 账户中尚未分配给任何用户的资金。
- 给用户发放资金 = 从 `PLATFORM` 转账给用户（一笔复式分录）。`PLATFORM` 余额不足时拒绝发放，**所有用户虚拟资金总额因此天然不超过 Alpaca 账户权益**。
- 每笔用户订单在 Alpaca 上对应一笔真实订单，成交按 `client_order_id` 归属到该用户。
- **对账恒等式：** 对每种资产，`PLATFORM 余额 + 所有用户（可用 + 冻结）= Alpaca 账户该资产余额`。

### 3.2 架构图

```mermaid
flowchart LR
    Browser[浏览器<br/>Vue 3 SPA]
    subgraph Edge[入口]
        Envoy[Envoy Gateway<br/>K8s 阶段]
        Web[web<br/>Nginx 静态资源]
        GW[gateway<br/>Spring Cloud Gateway]
    end
    subgraph Biz[业务服务]
        ACC[account]
        MD[market-data<br/>含浏览器推送]
        ORD[order]
        RISK[risk]
        LED[ledger<br/>含持仓与盈亏]
        STR[strategy]
        AUD[audit-service]
    end
    subgraph Infra[中间件]
        NACOS[(Nacos)]
        KC[(Keycloak)]
        VAULT[(Vault)]
        PG[(PostgreSQL)]
        REDIS[(Redis)]
        KAFKA[(Kafka)]
        APIC[(Apicurio)]
    end
    ALP[Alpaca<br/>平台模拟账户]
    MOCK[alpaca-mock]

    Browser --> Envoy --> Web
    Envoy --> GW
    Browser -. OIDC .-> KC
    GW --> ACC & ORD & LED & STR & MD & AUD
    GW -- WebSocket --> MD
    ACC -- 开户划拨 / 重置 --> LED
    ORD -- gRPC --> RISK
    ORD -- REST --> LED
    ORD -- REST / 回报 WS --> ALP
    MD -- 行情 WS / REST --> ALP
    LED -- 对账 --> ALP
    MD --> KAFKA
    ORD --> KAFKA
    LED --> KAFKA
    STR --> KAFKA
    KAFKA --> STR & MD & LED & AUD
    ALP -. 测试/CI 替换为 .-> MOCK
```

所有业务服务都向 Kafka 的 `audit.events` 写审计事件（图中省略连线），并统一接入可观测性平台（第 9 节）。平台的 Alpaca Key 存放在 Vault，只有 order、market-data、ledger 能读取。

### 3.3 服务清单

| 服务 | 职责 | 自有存储 | 对外接口 | 主要依赖 |
| --- | --- | --- | --- | --- |
| gateway | 路由、JWT 校验后透传令牌、按用户限流、WebSocket 转发、聚合 API 文档 | Redis（限流） | HTTPS | Nacos、Keycloak |
| account | 用户资料与偏好；首次登录开户（调用 ledger 划拨资金）；自助重置编排；管理员修改业务配置 | PG `account` | REST | ledger、order、Nacos |
| market-data | **行情接入**：Leader 持有 Alpaca 行情 WebSocket、订单簿重建、K 线落库与聚合、历史回填、资产元数据缓存；**浏览器推送**：所有实例管理浏览器 WebSocket 连接，合并推送行情与用户通知 | PG `market`（TimescaleDB）、Redis | REST、WebSocket | Kafka、Alpaca |
| order | 订单受理、Saga 编排、提交 Alpaca；Leader 持有成交回报连接；订单查询 | PG `order` | REST | risk、ledger、Alpaca、Kafka |
| risk | 下单前风控校验 | Redis（计数器） | gRPC | Nacos（规则参数）、ledger（持仓读模型） |
| ledger | **账本**：PLATFORM 与用户的多币种余额、划拨、冻结 / 解冻、复式分录、平台总额对账；**读模型**：持仓、成本、盈亏、净值曲线 | PG `ledger`、Redis | REST、Kafka 事件 | Alpaca（对账）、Kafka |
| strategy | 策略定义与实例管理；消费行情、产出交易信号并自动下单 | PG `strategy`、Redis（状态快照） | REST | Kafka、order |
| audit-service | 汇总审计事件，只追加存储，按分区哈希链防篡改，提供审计查询 | PG `audit` | REST | Kafka |
| alpaca-mock | 测试和 CI 用的模拟 Alpaca：REST、两类 WebSocket、简易撮合、行情回放、故障注入 | 内存 | 与 Alpaca 同构 | — |
| web | 前端静态资源 | — | HTTPS | gateway、Keycloak |

### 3.4 服务间通信原则

| 场景 | 方式 | 原因 |
| --- | --- | --- |
| 下单前风控 | gRPC（order → risk） | 热路径，低延迟，强类型契约 |
| 冻结 / 解冻、开户划拨、重置 | 同步 REST，HTTP Interface + LoadBalancer | 需要立即得到结果 |
| 行情分发、订单事件、账本事件、审计事件 | Kafka（Avro） | 一对多、解耦、可重放 |
| 用户实时通知 | Kafka → market-data（推送模块）→ 浏览器 | 与业务服务解耦 |
| 查询类 | REST | 简单 |

---

## 4. 技术基线（摘要）

完整清单见技术栈文档，这里只列骨架。

- **语言与构建：** JDK 25（Temurin）；Gradle 9.x（≥9.1），Groovy DSL，`build-logic` 约定插件 + `platform` 版本平台。
- **框架：** Spring Boot 4.1.x、Spring Cloud 2025.1.x、Spring Cloud Alibaba 2025.1.0.0。
- **治理：** Nacos 3.x（注册 + 配置）、Spring Cloud Gateway、LoadBalancer、HTTP Interface、Spring gRPC、Resilience4j。
- **数据：** PostgreSQL 18 + TimescaleDB、MyBatis + MyBatis-Plus、Flyway、Redis 8、Redisson、ShedLock。
- **消息：** Kafka 4.x（KRaft）、Kafka Streams、Avro + Apicurio Registry 3.x。
- **协同：** Spring Integration Leader 选举（JDBC 锁）、Outbox + Saga（自研）。
- **安全：** Keycloak 26.x、Spring Security 7 Resource Server、Vault。
- **可观测性：** Micrometer + OpenTelemetry → OTel Collector → Prometheus / Tempo / Loki，Grafana 统一可视化，Arthas。
- **交付：** Jib、Docker Compose、k3d、Helm、Argo CD、Argo Rollouts、Envoy Gateway。
- **弹性伸缩：** Kubernetes HPA + metrics-server + KEDA。
- **审计：** 自研 `common-audit` 库 + audit-service。
- **前端：** Vue 3.5、Vite 8、Pinia、TanStack Query、Tailwind CSS 4 + shadcn-vue、Lightweight Charts、ECharts、vue-i18n。

---

## 5. 核心设计

### 5.1 用户开户与重置

#### 5.1.1 开户

1. 用户在 Keycloak 登录页自助注册（默认角色 `user`）。
2. 前端登录后首先调用 `GET /api/me`。account 发现该用户（JWT `sub`）尚无档案时，**幂等地**创建档案，并调用 ledger `POST /internal/accounts/{userId}/provision`。
3. ledger 在一个事务中：创建用户各资产余额行，从 `PLATFORM` 划拨 1,000 USD（金额配置在 Nacos `ledger.yaml`）。
4. `PLATFORM` 的 USD 不足时：用户档案照常创建、余额为 0，返回英文状态码 `fundingStatus = INSUFFICIENT_PLATFORM_FUNDS`（前端按状态码显示"平台资金不足，请联系管理员"或对应英文，见 12.4），并触发告警。管理员可在后台补发（`POST /api/admin/users/{id}/funds`）。
5. 全过程记审计：`ACCOUNT_PROVISION`（成功或失败）。
6. **实现（P4-T05，用户决定 2026-12-07）：** `user_profile.funding_status` 记录开户结果：`PENDING`（还没调用或调用 ledger 失败）、`FUNDED`、`INSUFFICIENT_PLATFORM_FUNDS`。档案先在自己的事务里创建并提交，再在事务外调用 ledger（`libs/ledger-api` 的 `LedgerInternalApi`，`svc-account` 的令牌）；ledger 不可用时档案照常返回、状态保持 `PENDING`，下次 `GET /api/me` 再试；得到 `FUNDED` 或 `INSUFFICIENT_PLATFORM_FUNDS` 后不再调用（资金不足由管理员补发解决，见第 7 步）。`GET /api/me` 返回 `fundingStatus`，前端在资金不足时显示中英文提示。ledger 对同一用户只划拨一次，并发和重试都安全。指标 `account_provision_total{result}`（`funded` / `insufficient_platform_funds` / `error`）。
7. **管理员补发（P4-T06，用户决定 2026-12-07）：** `POST /api/admin/users/{id}/funds`（`admin` 角色，`amount` 正数、`reason` 必填，否则 400 `VALIDATION_FAILED`）由 ledger 从 PLATFORM 划拨 USD（`ALLOCATE`，`ref_type = ADMIN`、`ref_id` = 管理员 sub）；PLATFORM 不足返回 409 `INSUFFICIENT_PLATFORM_FUNDS`；ledger 里没有该用户余额（从未开户，例如输错 ID）返回 404 `ACCOUNT_NOT_FOUND`，不会凭空建账户。原因在 P6 前只写日志，之后进审计。account 消费 `ledger.events`（消费组 `account`，`ConsumedEvents` 去重）：用户收到 USD 的 `ALLOCATE`（`availableDelta > 0`）且状态为 `INSUFFICIENT_PLATFORM_FUNDS` 时改为 `FUNDED`；`PENDING` 的用户不变（下次访问照常领取开户资金）。

#### 5.1.2 自助重置

用户每 24 小时可重置一次，恢复为 1,000 USD 初始状态：

```mermaid
sequenceDiagram
    autonumber
    participant U as 用户
    participant A as account
    participant O as order
    participant L as ledger
    participant X as Alpaca

    U->>A: POST /api/me/reset
    A->>A: 检查 24 小时限制；状态置 RESETTING（期间拒绝该用户下单）
    A->>O: 撤销该用户全部未完结订单
    O->>X: 逐笔撤单，等待终态
    A->>L: 查询该用户非 USD 持仓
    loop 每种非 USD 资产
        A->>O: 以系统身份提交市价卖单（来源 = RESET）
        O->>X: 下单并等待成交
    end
    A->>L: POST /internal/accounts/{userId}/reset
    L->>L: 不足最小下单量的零头转给 PLATFORM；用户全部 USD 归还 PLATFORM；重新划拨 1,000 USD
    A->>A: 状态恢复 ACTIVE
    A-->>U: 重置完成（异步，通过推送通知）
```

- 重置是一个由 account 编排的 Saga，状态持久化在 `account_reset` 表，任一步失败可从断点继续（定时任务扫描卡住超过 5 分钟的重置）。
- 卖出产生的成交与普通订单走同一条入账链路；零头转移和资金归还在 ledger 中都是复式分录。
- 审计：`ACCOUNT_RESET`（含重置前各资产余额快照）。
- 实现细节（P6-T07）：
  - 接口：`POST /api/me/reset` 一律 202 返回重置记录（已有进行中的重置时返回它）；24 小时内再次请求 429 `RESET_TOO_SOON`，Problem Details 带 `nextAvailableAt`；未开户（`funding_status = PENDING`）409 `ACCOUNT_NOT_OPENED`；读不到余额 503 `LEDGER_UNAVAILABLE`。`GET /api/me/reset` 返回最近一次重置和下次可重置时间。
  - 24 小时限制：开始时 `SET NX` Redis `account:reset-lock:{userId}`（TTL = `account.reset.interval`，Nacos `account.yaml`），从开始时间算起。
  - 步骤（`account_reset.step`，每步一个短事务，结果记入 `step_results`）：`SET_STATUS`（Redis `account:status:{userId}` + 档案 `RESETTING`）→ `CANCEL_ORDERS`（order `POST /internal/users/{userId}/cancel-all`，重复到 `openOrders = 0`）→ `SELL_ASSETS` → `LEDGER_RESET`（ledger `POST /internal/accounts/{userId}/reset`，有冻结时 409 `RESET_NOT_READY`，稍后重试）→ `PAUSE_STRATEGIES`（strategy `POST /internal/users/{userId}/pause-all`，记录暂停的实例数；P7-T09 起 strategy 不可达时与其他步骤一样稍后重试，不再跳过）→ `FINISH`（先删 Redis 状态键并向 `push:user:{userId}` 发 `user:notice` `RESET_DONE`，再标记完成、档案恢复 `ACTIVE` 并写入 ledger 返回的 `funding_status`）。
  - 卖出：每一轮先等该用户没有冻结余额（上一轮的成交已入账），再对可用量按交易对的 `qtyIncrement` 向下取整后不小于 `minOrderSize` 的每种非 USD 资产下市价 IOC 卖单（order `POST /internal/orders`，`source = RESET`，幂等键由重置 ID、轮次、资产派生，重复调用返回同一订单）。最多 3 轮（`account.reset.sell-rounds`），之后剩下的（零头或一直卖不出去的）在 ledger 重置时作为 `DUST` 转给 PLATFORM（2026-12-09 决定）。
  - PLATFORM 的 USD 不足 1,000 时，重置照常完成，用户余额为 0 USD、`funding_status = INSUFFICIENT_PLATFORM_FUNDS`，由管理员补发（2026-12-09 决定）。
  - 恢复：一个实例最多连续运行 `max-run-time`（10 分钟），每次循环更新 `heartbeat_at`；`job/ResetRecoveryJob`（ShedLock，每分钟）接管 `heartbeat_at` 超过 5 分钟的 `RUNNING` 重置（按心跳做条件更新，只有一个实例接管成功）；步骤更新带版本号，被别的实例接管的旧执行者停止。
  - 审计：开始和结束各一条 `ACCOUNT_RESET`（资源 ID = userId，2026-12-09 决定）。开始的记录操作人是用户，`before` 是当前余额，`after` 是 `RUNNING` 的重置记录和这份余额；结束的记录操作人 `system:account-reset`、代表该用户，`before` 是重置前余额，`after` 是新的余额。重置期间的卖单和撤单在 order 中也以 `system:account-reset` 代用户记审计；ledger 记 `FUNDS_DUST`、`FUNDS_RECLAIM`、`FUNDS_ALLOCATE`。

### 5.2 行情链路

#### 5.2.1 数据流

```mermaid
flowchart LR
    A[Alpaca 行情 WS] --> L[market-data Leader]
    L --> OB[订单簿重建]
    L --> K1[(Kafka md.trades / md.quotes / md.bars.1m)]
    OB --> K2[(Kafka md.orderbook)]
    OB --> R1[(Redis md:book:*)]
    L --> R2[(Redis md:last:*)]
    K1 --> KS[Kafka Streams<br/>1m → 5m/15m/1h]
    KS --> K3[(Kafka md.bars.agg)]
    K1 & K3 --> DB[(TimescaleDB)]
    K1 & K2 & K3 --> P[market-data 全部实例<br/>推送模块]
    P --> B[浏览器]
    K1 --> S[strategy]
```

#### 5.2.2 Leader 选举与故障切换

- 所有 market-data 实例都启动，通过 `LockRegistryLeaderInitiator` + `JdbcLockRegistry` 竞争 Leader。只有 Leader 建立 Alpaca 行情连接；所有实例都提供查询接口和浏览器推送。
- **Fencing Token：** 每次当选时从数据库序列取一个递增的 `epoch`，写入所有发出的 Kafka 消息头 `x-leader-epoch`。下游发现 epoch 回退的消息直接丢弃，防止旧 Leader 失去锁后仍短暂写入。"回退"按**分区**判断（Kafka 只保证分区内有序），且每个消费者各自记录（不同消费组、Kafka Streams 在同一分区上的读取位置不同）；只对 Leader 发出的消息做这个判断，Kafka Streams 的聚合结果不带这个消息头。
- **缺口回填：** 新 Leader 当选后，读取 Redis `md:bars:last-ts:{symbol}`，用 REST 拉取缺失的分钟 K 线补发到 `md.bars.1m`，消息头标记 `x-backfill=true`。
- K8s 阶段增加对照实现：Spring Cloud Kubernetes Leader 选举（Lease 对象）。（P9-T08 已实现：Spring profile `k8s-native`，默认关闭；对比结果见 `docs/experiments/k8s-native.md`。）

#### 5.2.3 WebSocket 客户端

- 连接 → `auth` → `subscribe`（交易对列表来自 Nacos `market-data.yaml`，默认 BTC/USD、ETH/USD、SOL/USD、LTC/USD、DOGE/USD，以 Alpaca 实际可交易列表为准）。
- 心跳：30 秒无消息视为假死，主动重连。
- 重连：指数退避 1s、2s、4s…，上限 60s，±20% 抖动；成功后重新认证、重新订阅，并全量重建订单簿。
- 订阅列表变更时只发送差量 `subscribe` / `unsubscribe`，不断线。

#### 5.2.4 订单簿重建

- 每个交易对两棵 `TreeMap<BigDecimal, BigDecimal>`（bids 降序、asks 升序）。
- 收到快照：整体替换。收到增量：逐价位更新，数量为 0 时删除该价位。
- 每 200ms 把前 20 档写入 Redis 并发布到 `md.orderbook`（合并发布）。
- **校验任务（ShedLock，每 5 分钟）：** 用 REST 拉取最新订单簿，与本地前 10 档比较，差异超阈值则计数并强制重建。只有 Leader 有本地订单簿，所以任务只在 Leader 上运行（`@LeaderOnly`），同时加 ShedLock 锁。差异按价位算：REST 前 10 档的价格在本地前 10 档中缺失的比例（不比数量，两份数据有时间差），任一边超过 `check-max-mismatch`（默认 0.5）或本地买一 ≥ 卖一时，用 REST 快照替换本地订单簿（之后的增量按价位覆盖，自然衔接）。

#### 5.2.5 浏览器推送（market-data 推送模块）

- 每个实例都以独立消费组消费行情 Topic，按 `symbol` 维护最新值。
- **合并推送：** 每个连接每个交易对每 250ms 最多推一次（只推最新值），订单簿每 500ms 一次。
- 用户私有通知（订单、余额变化）：消费 `order.events`、`ledger.events`，通过 Redis Pub/Sub `push:user:{userId}` 投递到持有该用户连接的实例。
- 推送模块与行情接入模块在代码上分属不同目录（`stream/` 与 `push/`），便于将来再拆成独立服务。
- **余额推送（P4-T05）：** 所有实例共用一个消费组 `market-data-balance-push` 读 `ledger.events`（从末尾开始，失败只记日志），把每个用户的 `BalanceChanged` 以 `user:balances` 消息发布到 Redis `push:user:{userId}`，由持有该用户连接的实例转发；PLATFORM（`'0'`）的余额不推送。Topic 按 userId 分区，同一用户的消息有序。
- **实现（P3-T08）：** 浏览器 WebSocket 用 WebFlux 的 WebSocket API，通过 Servlet 适配器（`TomcatHttpHandlerAdapter`，映射 `/ws/*`）和 Spring MVC 跑在同一个 Tomcat 端口上（Spring Boot 一个应用只启动一种 Web 栈），握手用 Tomcat 的标准 JSR-356 容器。每个实例的消费组是 `market-data-push-<随机>`，从 Topic 末尾开始读（推送只要最新值），失败的记录只记日志、不进 DLT（DLT 由落库的消费组负责）。每个连接每 250ms 取一次待发数据，且只在能写出时才取：慢客户端每个频道只留最新一条，不占用 Kafka 线程，也不影响其他连接。

### 5.3 订单生命周期

#### 5.3.1 本地订单状态机

```mermaid
stateDiagram-v2
    [*] --> NEW
    NEW --> REJECTED_LOCAL: 风控拒绝 / 冻结失败 / 账户重置中
    NEW --> FUNDS_FROZEN: 风控通过并冻结成功
    FUNDS_FROZEN --> SUBMITTING: Outbox 投递
    SUBMITTING --> ACCEPTED: Alpaca 返回 / new 回报
    SUBMITTING --> REJECTED: Alpaca 拒单
    SUBMITTING --> UNKNOWN: 超时 / 网络错误
    UNKNOWN --> ACCEPTED: 按 client_order_id 查到
    UNKNOWN --> SUBMITTING: 确认不存在，重试提交
    ACCEPTED --> PARTIALLY_FILLED
    ACCEPTED --> FILLED
    PARTIALLY_FILLED --> PARTIALLY_FILLED
    PARTIALLY_FILLED --> FILLED
    ACCEPTED --> CANCEL_REQUESTED: 用户撤单
    PARTIALLY_FILLED --> CANCEL_REQUESTED
    CANCEL_REQUESTED --> CANCELED
    CANCEL_REQUESTED --> FILLED: 撤单前已全部成交
    ACCEPTED --> CANCELED: ioc 未成交部分 / 外部撤单
    ACCEPTED --> EXPIRED
    PARTIALLY_FILLED --> CANCELED
    REJECTED_LOCAL --> [*]
    REJECTED --> [*]
    FILLED --> [*]
    CANCELED --> [*]
    EXPIRED --> [*]
```

- 订单类型只有 `MARKET`、`LIMIT`；有效期只有 `GTC`、`IOC`。
- 状态用枚举 + 转换表建模（`statemachine/` 目录），参数化测试覆盖全部合法 / 非法转换。
- **状态只能向前推进：** 每个状态有序号 `rank`，更新语句带 `WHERE version=? AND rank(当前) < rank(目标)`，旧的、重复的回报自然被忽略。
- `filled_qty` 以 Alpaca 回报中的**累计**成交量为准（取最大值），天然抗重复。
- **图中两处不满足"rank 递增"（用户决定，2026-12-07，P5-T02）：** 转换表给每条转换标一个保护方式。普通转换（`FORWARD`）用 `WHERE id=? AND version=? AND status_rank < rank(目标)`；`UNKNOWN → SUBMITTING`（`EXACT_STATUS`）只由 UNKNOWN 补偿任务在 Alpaca 返回 404 后使用，条件是 `status = 'UNKNOWN' AND version=?`，期间若回报已把订单推进到 `ACCEPTED` 就不生效；`PARTIALLY_FILLED → PARTIALLY_FILLED`（`FILL_PROGRESS`）状态不变、只推进成交，条件是 `status = 'PARTIALLY_FILLED' AND version=? AND filled_qty < 新的累计量`，重复或乱序的部分成交回报被忽略。
- **实现（P5-T02）：** rank 依次为 `NEW` 0、`FUNDS_FROZEN` 1、`SUBMITTING` 2、`UNKNOWN` 3、`ACCEPTED` 4、`PARTIALLY_FILLED` 5、`CANCEL_REQUESTED` 6，五个终态都是 7（终态之间不能互相转换，也没有出边）。`orders.status_rank` 是按 `status` 计算的生成列，与 Java 枚举的 rank 由测试保持一致。事件：`REJECT_LOCALLY`、`FREEZE_FUNDS`、`SUBMIT`、`ACCEPT`（提交返回、`new` 回报、UNKNOWN 后查到）、`REJECT`、`SUBMIT_UNCERTAIN`、`RESUBMIT`、`PARTIAL_FILL`、`FILL`、`REQUEST_CANCEL`、`CANCEL`、`EXPIRE`。所有状态变化都经过 `OrderStatusService.apply`（同一条语句里一起写入 `filled_qty`（取较大值）、`avg_fill_price`、`alpaca_order_id`、`reject_reason`），返回 false 表示订单已被别人修改或已经更靠后。图中没有 `CANCEL_REQUESTED → PARTIALLY_FILLED`：撤单请求之后到达的部分成交只记成交（P5-T05 处理），状态不变。
- 订单来源 `source`：`MANUAL` / `STRATEGY` / `RESET`。

#### 5.3.2 下单时序（Saga）

```mermaid
sequenceDiagram
    autonumber
    participant U as 浏览器 / strategy
    participant GW as gateway
    participant O as order
    participant R as risk
    participant L as ledger
    participant A as Alpaca
    participant K as Kafka

    U->>GW: POST /api/orders (Idempotency-Key)
    GW->>O: 转发（带 JWT）
    O->>O: 幂等检查；检查用户未在重置中；生成 client_order_id；落库 NEW
    O->>R: gRPC Check(order)
    R-->>O: PASS / REJECT(规则)
    O->>L: POST /internal/freezes (orderId, userId, asset, amount)
    L-->>O: 冻结成功 / 余额不足
    O->>O: 同一事务：状态 FUNDS_FROZEN + 写 submit_outbox + 写 audit_outbox
    O-->>U: 202 Accepted (订单)
    O->>A: Outbox 投递（经全局 + 用户令牌桶）：POST /v2/orders (client_order_id)
    A-->>O: 200 订单 / 4xx 拒单 / 超时
    O->>K: order.events (ACCEPTED / REJECTED / UNKNOWN)
    A-)O: 成交回报（order Leader 持有的唯一连接）
    O->>O: 按 client_order_id 找到本地订单，状态推进（只向前）
    O->>K: order.events (FILLED ...)
    K-)L: 消费：按成交入账、终态解冻剩余
    K-)U: market-data 推送订单更新
```

- **实现（P5-T03）：**
  - 请求体 `symbol`、`side`、`type`、`tif`，`qty` 与 `notional` 二选一（`notional` 只用于市价买），限价单必须有 `limitPrice`、市价单不能有；数值为正、最多 18 位小数。不合法返回 400 `INVALID_ORDER`，不落库。
  - 顺序：幂等检查 → 生成订单 ID（序列）并在同一事务里落库 `NEW` 和 `order_idempotency`（`ON CONFLICT DO NOTHING`，并发的同一个 Key 只有一个请求继续，其他请求返回胜出者的订单）→ `UserTradingGuard`（P6-T06：Redis `account:status:{userId}` 存在时拒单 `ACCOUNT_RESETTING`，`source = RESET` 的订单不检查；读不到 Redis 时拒单 `TRADING_BLOCKED`，与 risk 不可用时一样不放行）→ R08（order 自己检查，见 5.5）→ risk（gRPC，deadline 默认 2 秒，Nacos `order.risk.deadline`）→ 计算冻结金额（5.4.3）→ ledger 冻结 → 同一事务置 `FUNDS_FROZEN` 并写 `submit_outbox`（P5-T04 的提交任务读取）。
  - **POST 一律返回 202 和订单当前状态**（`orderId`、`clientOrderId`、`status`、`rejectReason` 等，金额按存储精度 18 位小数）：进入提交队列的是 `FUNDS_FROZEN`；被拒绝的是 `REJECTED_LOCAL`，`rejectReason` 为风控规则编码（如 `R04`）、ledger 的错误码（如 `INSUFFICIENT_BALANCE`）或 order 自己的原因（`R08`、`ACCOUNT_RESETTING`、`TRADING_BLOCKED`、`RISK_UNAVAILABLE`、`NO_REFERENCE_PRICE`、`LEDGER_UNAVAILABLE`）。重复的 Key 返回首次请求的订单的当前状态。
  - risk 不可用（超时、连接失败）时拒单（`RISK_UNAVAILABLE`），不放行。
  - ledger 冻结结果未知（超时、5xx）时先调用释放（幂等，404 视为没有冻结）：释放成功则 `REJECTED_LOCAL`（`LEDGER_UNAVAILABLE`）；释放也失败则订单留在 `NEW`，由 P5-T07 的恢复任务释放并拒绝。冻结成功但本地置 `FUNDS_FROZEN` 失败时同样释放冻结。
- **提交（P5-T04）：** `submit_outbox` 由每个实例的提交任务轮询（默认每 200 ms，`order.submit.*`）：`FOR UPDATE SKIP LOCKED` 认领到期消息并顺延 60 秒作为租约（同一时间只有一个实例处理一条消息，实例死掉后租约到期再被认领）。处理一条消息：
  1. 订单不是 `FUNDS_FROZEN`：若是 `SUBMITTING`（上次处理到一半实例死掉），置 `UNKNOWN`、不再发 POST；其他状态直接结束消息。
  2. 申请令牌：用户订单 `tryAcquireUserOrder(userId)`（先用户桶后全局桶），重置订单 `tryAcquire(ORDER)`；没有令牌时按 `retryAfter`（至少 100 ms）推迟这条消息，订单状态不变，`last_error` 记录被哪个桶拒绝。
  3. 置 `SUBMITTING`（尝试次数加 1），用订单的 `client_order_id` 调用 `POST /v2/orders`。
  4. 返回订单 → `ACCEPTED`（记 `alpaca_order_id`）+ `OrderAccepted`；4xx → `REJECTED`（`reject_reason = ALPACA_<HTTP 状态码>`，Alpaca 的说明写进消息的 `last_error`）+ `OrderRejected`；超时、5xx、重试后仍 429、熔断打开 → `UNKNOWN`，不发事件、不再提交，交给 5.3.4 的补偿任务。状态变化、事件（Outbox）和消息结束在同一个事务里。
  - 调用期间订单被别处改成 `UNKNOWN` 后才收到 Alpaca 的受理，按 `UNKNOWN → ACCEPTED` 继续推进。

#### 5.3.3 幂等

| 层 | 机制 |
| --- | --- |
| 客户端 → order | 请求头 `Idempotency-Key`（UUID），表 `order_idempotency(user_id, key)` 唯一索引，重复请求返回首次结果 |
| strategy → order | 信号 ID 作为 `Idempotency-Key` |
| order → Alpaca | 本地生成 `client_order_id = "ct-" + orderId`，落库后才提交；重试始终使用同一个 ID |
| Kafka 消费 | 消费端表 `consumed_event(consumer, event_id)` 唯一索引，在业务事务内插入 |

#### 5.3.4 UNKNOWN 处理

1. 提交超时或连接异常 → 状态置 `UNKNOWN`，**不直接重试**。
2. 补偿任务（ShedLock，每 10 秒）扫描 `UNKNOWN` 超过 5 秒的订单，按 `client_order_id` 查询 Alpaca：查到则按返回状态推进；明确不存在（404）则回到 `SUBMITTING` 用同一 ID 重新提交；仍超时则下次再查。
3. `UNKNOWN` 超过 5 分钟触发告警。状态变更记审计 `ORDER_RECOVER`。

- **实现（P5-T07）：** `job/OrderRecoveryJob` 用 ShedLock（`order-unknown-recovery`，每 10 秒；`order-open-orders-poll`，每 30 秒）调 `RecoveryService`，参数在 Nacos `order.recovery.*`（`unknown-after` 5 秒、`poll-quiet` 1 分钟、`stuck-new-after` 1 分钟、`batch-size` 50）。每次查询 Alpaca 前申请 `SYSTEM_QUERY` 令牌，拿不到就结束本轮，剩下的下一轮再查。
  - 查到：交给 `TradeUpdateRecords.applySnapshot`，与成交回报同一套规则（锁行、按转换表推进、`raiseFilledQty`、补记成交，见 5.3.5）。Alpaca 状态为 `rejected` 时，`UNKNOWN` 没有 `REJECT` 转换，只记错误日志，留给告警和人工处理。
  - 404：`SubmitService.resubmit` 先申请全局 `ORDER` 令牌（用户令牌在第一次提交时已经扣过），再按 `EXACT_STATUS` 把 `UNKNOWN` 置为 `SUBMITTING`（期间被回报推进了就不生效），然后用同一个 `client_order_id` POST，结果处理与第一次提交相同。如果返回 422 且说明里含 `client_order_id`（订单在 404 之后才到达 Alpaca），就回到 `UNKNOWN`，下一轮查询。
  - 其他错误（超时、5xx、429、熔断打开）：什么都不改，下一轮再查。
  - 指标 `order_unknown_current`（P5-T11 起还有按状态的 `order_status_current{status}`）：每个实例每 15 秒从数据库读一次（`order.recovery.gauge-interval`）；`order_recovery_total{job, result}` 记录每次处理的结果。
  - 停在 `NEW` 的订单（P5-T03：冻结结果未知、释放也失败）随 UNKNOWN 任务一起处理：超过 `stuck-new-after` 就调 ledger 释放（404 视为没有冻结），成功后置 `REJECTED_LOCAL`（`LEDGER_UNAVAILABLE`），失败就下一轮再试。`LedgerClient` 遇到任何异常都不抛出（包括负载均衡找不到 ledger 实例、取不到服务令牌）：冻结返回 UNKNOWN，释放返回失败。

#### 5.3.5 成交回报连接

- 平台只有一个 Alpaca 账户，因此只有一条成交回报连接，由 order 服务的 **Leader** 持有（与 market-data 相同的 JDBC 锁 Leader 选举机制，锁名不同）。
- Leader 收到回报后，按 `client_order_id`（前缀 `ct-`）找到本地订单；非本平台前缀的回报记录告警日志后丢弃。
- Leader 切换期间可能漏掉的回报，由**未完结订单轮询任务**兜底：每 30 秒查询所有 `ACCEPTED` / `PARTIALLY_FILLED` / `CANCEL_REQUESTED` 订单在 Alpaca 的最新状态（受全局令牌桶约束，只取"最近 1 分钟内未收到回报"的订单）。
- 非 Leader 实例照常处理 REST 下单、撤单和查询，所以 order 可以横向扩容。
- **实现（P5-T06）：** order 依赖 `common-leader`，Leader 角色 `order-trade-updates`（`crypto-trading.leader.role`）。`listener/TradeUpdatesListener` 在 `LeaderGrantedEvent` 时调 `TradeUpdatesStream.start()`，在 `LeaderRevokedEvent` 时调 `stop()`。回报从流的线程交给一个工作线程，按到达顺序处理，每条一个事务；处理失败只记错误日志，由 P5-T07 的轮询兜底。
  - `TradeUpdateServiceImpl` 按 `client_order_id`（`ct-<id>`）找订单。其他前缀（包括 `ct-` 后面不是数字的）记告警后丢弃。
  - 事件映射：`new` → `ACCEPT`；`partial_fill` → `PARTIAL_FILL`；`fill` → `FILL`；`canceled` → `CANCEL`；`expired` → `EXPIRE`；`rejected` → `REJECT`（`reject_reason = ALPACA_REJECTED`）。`pending_new`、`accepted`、`pending_cancel` 等不处理。
  - `TradeUpdateRecords` 在一个事务里先用 `SELECT ... FOR UPDATE` 锁住订单行，再按下面三条处理：
    - 订单还在 `SUBMITTING` / `UNKNOWN`（下单响应还没处理，或 `new` 丢了）时，成交和撤单回报先按 `ACCEPT` 推进，并发 `OrderAccepted`。
    - 成交：转换表里有对应转换就推进（`filled_qty` 取较大值）。没有对应转换时（如 `CANCEL_REQUESTED` 下的部分成交、`FILLED` 之后迟到的部分成交），只把 `filled_qty` 提高到回报的累计量（`OrderStatusService.raiseFilledQty`，不会变小）。`order_fill` 按 `execution_id` 写入（`ON CONFLICT DO NOTHING`），只有新插入的成交才发 `OrderFilled`：带本次成交量和成交价，状态和累计量取更新后的订单。
    - 撤单 / 过期：转换成功才发事件，同时写入回报里的累计成交量（可能比已收到的成交多）。
  - 同一订单的回报乱序时（`fill` 先于 `partial_fill`），order 先置 `FILLED`，发出 `status = FILLED`、`filledQty` 为全部数量的 `OrderFilled`；迟到的部分成交再发一条，状态同样是终态。ledger 怎么处理见 5.4.4。
  - 指标 `order_trade_updates_total{event, outcome}`（`applied` / `stale` / `ignored` / `foreign` / `unknown_order` / `failed`）。
- **未完结订单轮询（P5-T07）：** 按 ID 分页读取 `updated_at` 早于 `poll-quiet` 的 `ACCEPTED` / `PARTIALLY_FILLED` / `CANCEL_REQUESTED` 订单（上一页最后的 ID 记在实例内存中，读到不满一页就从头开始，所以订单再多也都能轮到），按 `client_order_id` 查询，交给 `applySnapshot`：`new` 等状态按 `ACCEPT` 处理；`partially_filled` / `filled` 按转换表推进（没有对应转换时只提高累计量）；`canceled` / `expired` 先记成交，再走 `CANCEL` / `EXPIRE`。Alpaca 查不到（404）的未完结订单只记错误日志。
- **补记漏掉的成交（用户决定，2026-12-08，P5-T07）：** 如果 Alpaca 的累计成交量大于 `order_fill` 已记录的数量之和，就补记**一笔**差额成交：数量是两者之差，价格是 (累计量 × 均价 − Σ已记录数量 × 价格) ÷ 差额（保留 18 位），这样各笔成交加起来正好等于 Alpaca 的累计量和均价；`execution_id = recovered-<订单ID>-<累计量>`；写 `order_fill` 并发 `OrderFilled`，ledger 照常入账，补齐后释放冻结（5.4.4）。快照的累计量比本地记录的还小（快照过时）时不补记。之后再收到这部分成交的回报，就会超出累计量：回报处理时，如果已记录数量 + 本次数量 > 订单的累计成交量，这条成交既不写入也不发事件（已经由补记覆盖了；重复回报同样被挡住）。

#### 5.3.6 撤单

- `DELETE /api/orders/{id}` → 状态置 `CANCEL_REQUESTED` → 调用 Alpaca 撤单接口；最终状态以回报为准（可能是 `CANCELED`，也可能已 `FILLED`）。
- **实现（P5-T08）：** `CancelServiceImpl`。
  - 只能撤自己的订单，别人的订单一律 404 `ORDER_NOT_FOUND`（与不存在相同）。
  - 只有 `ACCEPTED` / `PARTIALLY_FILLED` 有 `REQUEST_CANCEL` 转换。**还没到 Alpaca 或在途的订单（`NEW` / `FUNDS_FROZEN` / `SUBMITTING` / `UNKNOWN`）和终态返回 409 `ORDER_NOT_CANCELABLE`（用户决定，2026-12-08）**：它们几秒内就会变成 `ACCEPTED` 或终态，状态机不变。已经是 `CANCEL_REQUESTED` 时直接返回订单（202，不再调用 Alpaca）。
  - 先申请用户令牌（重置订单用全局 `ORDER` 令牌），拿不到返回 429 `TOO_MANY_REQUESTS`，什么都不改；然后带保护地置 `CANCEL_REQUESTED`（被并发的成交改了版本就重新读取，最多 3 次）；最后调用 Alpaca 撤单，一律 202 返回订单。`CANCEL_REQUESTED` 不发事件（只发 Alpaca 报告的变化）。
  - Alpaca 拒绝撤单（如 422，已经成交）：订单停在 `CANCEL_REQUESTED`，由回报或轮询推进到 `FILLED`（`CANCEL_REQUESTED → FILLED`）。
  - **撤单没送到 Alpaca（超时、5xx、429、熔断）时由未完结订单轮询补发（用户决定，2026-12-08）：** 订单停在 `CANCEL_REQUESTED`；轮询（5.3.5）发现本地是 `CANCEL_REQUESTED`、Alpaca 仍是未完结状态（`pending_new` / `new` / `accepted` / `accepted_for_bidding` / `partially_filled` / `held`）时，用全局 `ORDER` 令牌再发一次撤单。
  - 指标 `order_cancel_total{result}`。
- **查询（P5-T08）：** `GET /api/orders?status&symbol&page&size`（`status` 可重复，如当前委托传多个未完结状态；`symbol` 形如 `BTC/USD`，不区分大小写；按订单 ID 倒序，`PageResponse`），`GET /api/orders/{id}` 返回 `{order, fills}`，成交按时间正序，`recovered = true` 表示由 Alpaca 累计成交量补记的成交（5.3.5）。所有查询都带 `user_id = sub`，别人的订单 404。

### 5.4 账本（ledger）

#### 5.4.1 数据模型

```sql
-- 余额：每个账户（含 PLATFORM，user_id = '0'）每资产一行
account_balance(
  user_id    VARCHAR(64),        -- Keycloak sub；PLATFORM 为 '0'
  asset      VARCHAR(16),        -- USD / BTC / ETH / SOL / LTC / DOGE
  available  NUMERIC(38,18),
  frozen     NUMERIC(38,18),
  version    BIGINT,
  created_at, created_by, updated_at, updated_by,
  PRIMARY KEY (user_id, asset),
  CHECK (available >= 0 AND frozen >= 0)
);

-- 冻结单：每个订单一条（表名 balance_freeze：FREEZE 是 PostgreSQL 保留字）
balance_freeze(id, user_id, order_id BIGINT UNIQUE, asset, amount, consumed, released,
  status,         -- ACTIVE（仍有冻结）/ CLOSED（consumed + released = amount）
  ...);

-- 分录：只追加，永不修改（触发器拒绝 UPDATE / DELETE）
ledger_entry(
  id, tx_id UUID, user_id, asset,
  account_type,   -- AVAILABLE / FROZEN / EXTERNAL / FEE
  amount NUMERIC(38,18),          -- 借正贷负
  entry_type,     -- BALANCE_INIT / ALLOCATE / RECLAIM / FREEZE / UNFREEZE / TRADE / FEE / FEE_ADJUST / DUST / RECONCILE
  ref_type, ref_id, created_at, created_by
);

reconcile_diff(id, asset, local_total, remote_total, diff, detected_at,
  status,         -- OPEN / CONFIRMED（管理员确认并调账）
  reason, confirmed_at, ...);
```

- **账户标识（用户决定，2026-12-07，P4-T02）：** `user_id` 是 Keycloak `sub`（与 account 的 `user_profile.user_id` 相同，`VARCHAR(64)`），PLATFORM 固定为 `'0'`（不会与 UUID 冲突）。订单 ID 为 order 服务的 `BIGINT` 自增主键（`client_order_id = "ct-" + orderId`）。
- `BALANCE_INIT`：系统首次启动时 PLATFORM 的期初余额，分录为 PLATFORM.AVAILABLE +X、EXTERNAL −X（P4-T02 增加）。冻结单与对账差异的状态取值同样由用户在 P4-T02 确定。
- `audit_outbox` 的结构与 `outbox` 相同（P6 的 common-audit 复用 P4-T01 的投递），key 为 `resourceType:resourceId`。

- **不变式 1：** 同一 `tx_id` 的所有分录之和为 0。
- **不变式 2：** `available`、`frozen` 永不为负（CHECK 约束 + 条件更新）。
- **不变式 3：** 每个账户每资产，`available + frozen` 等于其分录中 AVAILABLE 与 FROZEN 两类之和。
- **不变式 4（对账恒等式）：** 每资产，`Σ 所有账户（含 PLATFORM）的 available + frozen` = Alpaca 账户该资产余额（容差内）。
- 不变式 1–3 用 jqwik 属性测试验证，并由每日巡检任务检查；不变式 4 由对账任务检查。

#### 5.4.2 资金划拨

| 操作 | 分录 |
| --- | --- |
| 开户 / 管理员补发（ALLOCATE） | PLATFORM.USD.AVAILABLE −X，用户.USD.AVAILABLE +X |
| 重置归还（RECLAIM） | 用户各资产.AVAILABLE −全部，PLATFORM 对应资产 +全部 |
| 零头转移（DUST） | 用户某币.AVAILABLE −零头，PLATFORM 该币 +零头 |

`PLATFORM` 的余额同样受 CHECK 约束，不足时划拨失败。

#### 5.4.3 冻结规则

| 订单 | 冻结资产 | 冻结金额 |
| --- | --- | --- |
| 限价买 | 报价货币 | `qty × limit_price × (1 + 最高费率)` |
| 市价买（按 notional，定投使用） | 报价货币 | `notional × (1 + 最高费率)` |
| 市价买（按 qty） | 报价货币 | `qty × 最新卖一价 × (1 + 滑点缓冲) × (1 + 最高费率)` |
| 任意卖单 | 基础货币 | `qty` |

最高费率默认 25bp、滑点缓冲默认 1%，均配置在 Nacos `order.yaml`（`order.freeze.max-fee-rate`、`order.freeze.slippage-buffer`；冻结金额由 order 计算，P5-T03 从 `ledger.yaml` 移过来）。冻结金额按 18 位小数向上取整。市价按数量买入的卖一价取 Redis `md:book:{symbol}:asks` 的最优档，没有订单簿时取 `md:last:{symbol}` 的成交价，两者都没有时拒单（`NO_REFERENCE_PRICE`）。

#### 5.4.4 成交与解冻

- 消费 `order.events` 的成交事件（本次成交量、成交价）：
  - 买单：用户冻结的报价货币减少 `成交量 × 成交价`；基础货币可用增加 `成交量`。
  - 卖单：冻结的基础货币减少 `成交量`；报价货币可用增加 `成交量 × 成交价`。
- 订单终态时剩余冻结全部解冻。
- 每次变更：条件更新余额 + 写分录 + 写 Outbox（`ledger.events`），在一个本地事务中完成。
- **复式分录（用户决定，2026-12-07，P4-T03）：** 成交的每种资产都用同一用户的 `EXTERNAL` 分录配平（与市场的交换）。买：报价货币 FROZEN −成交额、EXTERNAL +成交额；基础货币 AVAILABLE +成交量、EXTERNAL −成交量。卖相反。成交额 = 成交量 × 成交价，截断到 18 位小数。
- **成交超出冻结（用户决定）：** 冻结单剩余不够时（如按数量的市价买，滑点超过缓冲），差额从该用户同一资产的可用余额扣；两者都不够才拒绝（消息进 DLT，人工处理）。冻结单 `consumed` 只记从冻结中扣的部分，`consumed + released = amount` 时关闭。
- **冻结幂等（用户决定）：** 同一订单再次冻结时，用户、资产、金额都相同则返回已有冻结单、不改余额；参数不同返回 `FREEZE_CONFLICT`。
- **条件更新（用户决定）：** 一条语句加上差额并带条件 `available + Δ ≥ 0 AND frozen + Δ ≥ 0`（版本号照常加 1，但不比较），在行锁下串行执行，并发写不会丢失，只有余额真的不足才失败。一笔过账涉及的余额行按 `(user_id, asset)` 字节序（PostgreSQL `COLLATE "C"`）加锁，自己锁行的代码（如重置归还）必须按同一顺序，避免死锁。
- 过账核心（`PostingService`）检查每种资产的分录之和为 0、金额非零且不超过 18 位小数；所有余额变化都经过它。
- **实现（P5-T05）：** ledger 的 `listener/OrderEventsListener`（消费组 `ledger`）只处理 `OrderFilled` 和终态事件（`status` 为 `FILLED` / `CANCELED` / `EXPIRED` / `REJECTED`），`OrderAccepted` 直接跳过、不记消费。`OrderSettlementService.apply` 在一个事务里：`ConsumedEvents.markConsumed("ledger-order-events", eventId)` 去重 → 成交时 `settleTrade` + 估算手续费 `chargeFee` → 终态时 `unfreeze`（剩余为 0 不写分录）。同一事件既是最后一笔成交又是终态（`OrderFilled` + `FILLED`）时三步依次执行。**终态时等成交齐了再解冻（用户决定，2026-12-08，P5-T06）：** 回报可能乱序（`fill` 先于 `partial_fill`，或 `canceled` 先于最后一笔成交），这时终态事件里的累计成交量 `filledQty` 会大于 ledger 已入账的数量。已入账数量 = 该订单 `TRADE` 分录中基础货币 `EXTERNAL` 腿之和的绝对值（`LedgerEntryMapper.settledQty`，部分索引 `ledger_entry_order_idx`）。只有已入账数量达到 `filledQty` 才解冻；不够时只记日志，等迟到的 `OrderFilled` 入账后再解冻（它带的状态已经是终态）。如果某条成交回报彻底丢了，冻结会一直保留，由 P5-T07 的未完结订单轮询补齐。订单没有冻结单（不该出现）时只记警告、不报错。处理失败（如成交超出冻结且可用不足）按 common-kafka 规则重试 3 次后进 `order.events.DLT`。

#### 5.4.5 手续费

Alpaca 的手续费按平台账户整体交易量分档、日终入账，且模拟盘是否收费未确认，采用"**先估后调**"：

1. 成交时按当前费率估算用户手续费，记 `FEE` 分录（从收到的资产中扣除，与 Alpaca 规则一致），费用计入 PLATFORM 的 FEE 账户。分录：用户该资产 AVAILABLE −费用，PLATFORM（`'0'`）FEE +费用。FEE 账户不计入余额（这部分已付给 Alpaca），所以不影响对账恒等式。
2. 每日对账任务拉取 Activities 中的手续费流水，能按订单匹配的，差额记该用户的 `FEE_ADJUST`；无法匹配的差额记入 PLATFORM。分录：用户（或 PLATFORM）AVAILABLE +退还额，PLATFORM FEE −退还额（多收为负）。
3. 若确认模拟盘不收费，把估算费率配置为 0 即可。

- **实现（P5-T05）：** 估算费率 `ledger.fee.estimated-rate`（Nacos `ledger.yaml`，默认 0.0025，即吃单费率，可动态修改）。买单手续费 = 本次成交量 × 费率，记基础货币；卖单 = `roundDown(成交量 × 成交价, 18)` × 费率，记报价货币；为 0 时不记 `FEE`。**每笔成交的手续费向上取整到收取资产的最小单位（`ledger.fee.unit`：默认 0.000000001，USD 0.01），并且不超过这笔成交收到的数量（用户决定，2026-12-08，P5-T12）。** 原来按 18 位小数截断。第 2 步的每日调整（拉取 `CFEE` 活动、记 `FEE_ADJUST`）由 P8-T09 实现（2026-12-10 补进计划）；`LedgerService.adjustFee` 已在 P4-T03 实现。**模拟盘实测（P5-T12）：** Alpaca 按每笔成交计算手续费，并向上取整到资产的最小单位（BTC 1e-9）。原来的估算不取整，每笔成交会少扣不到 1e-9，用户卖出账本上的全部余额时会超过 Alpaca 的持仓；现在估算按同样规则取整。USD 手续费（卖单）是否按分向上取整还没有观察到（Alpaca 的现金按分记账），差额仍由第 2 步修正。
- **实现（P8-T09，方案由用户决定，2026-12-10）：** Alpaca 的 `CFEE` 活动没有订单 ID，只有日期、交易对和金额（买单在 `qty`，记基础资产；卖单在 `net_amount`，记报价货币），所以第 2 步不按订单匹配，**按 UTC 日 + 资产比较，差额全部记 PLATFORM**（`FEE_ADJUST`，用户余额不动，用户承担的始终是估算手续费）。ledger `job/FeeAdjustJob`（`ledger.fee-adjust.cron`，默认每天 00:30 UTC，ShedLock，`BACKGROUND` 令牌）比较最近 `lookback-days`（默认 3）天，最新一天是今天减 `lag-days`（默认 1；alpaca-mock 成交时就写 `CFEE`，mock profile 为 0）。ledger 一侧是 PLATFORM FEE 账户当天的 `FEE` 分录（按入账日）加上之前对这一天的调整（`ref_type = FEE_DAY`，`ref_id` 为日期），所以重跑只记剩下的差额，迟到的活动下次运行补上。某资产某天 ledger 有手续费、Alpaca 为 0 时视为 Alpaca 还没入账，跳过（只记日志）。`ledger.fee-adjust.start-date` 之前的日子不比较：只能取整天（`CFEE` 没有时间），设为 PLATFORM 初始化或 Alpaca 账户丢失活动（alpaca-mock 重启）之后的第一个整天。已知误差：午夜前成交、午夜后才入账的手续费，Alpaca 记在前一天、ledger 记在后一天；后一天如果 Alpaca 没有该资产的手续费就一直等待，会留下一点对账差异，由管理员确认。Alpaca 的 `CFEE` 日期按哪个时区记账尚未在模拟盘实测。

#### 5.4.6 平台总额对账

- 每小时（ShedLock）：拉取 Alpaca 账户现金与全部持仓，对每种资产检查不变式 4。
- 差异超过容差写入 `reconcile_diff` 并告警，**不自动修正**；管理员确认后通过 `POST /api/admin/reconcile-diffs/{id}/confirm` 调整 PLATFORM 余额（`RECONCILE` 分录，必须填写原因，记审计）。
- 系统首次启动时，以 Alpaca 账户当前现金（`cash`，挂单占用的资金仍属于账户）和全部持仓的 `qty` 初始化 PLATFORM 余额（`BALANCE_INIT`，记审计）。只在 PLATFORM 还没有任何余额行时执行（ShedLock 锁 `platform-init` + 事务内再次检查 + 主键约束）；Alpaca 不可用时启动后台重试，不阻塞启动（P4-T02）。
- **实现（P4-T08，用户决定 2026-12-07）：** 先读 Alpaca（`BACKGROUND` 令牌），再在一个事务里比较每种资产（两边资产的并集，缺的一边按 0）。容差在 Nacos `ledger.reconcile.tolerance`（按资产，`default` 兜底；默认 USD 0.01、其他 0.000000001），`|remote − local|` 超过容差才算差异。**每种资产最多一条 `OPEN` 差异**：之后的运行更新它（最新的 local / remote / diff 和 `last_seen_at`，保留首次 `detected_at`）；回到容差内则置为 `RESOLVED`（不记分录）。确认按记录里最新的 `diff` 记 `RECONCILE` 分录（PLATFORM 可用 ± diff，负差额超过 PLATFORM 可用余额返回 409 `INSUFFICIENT_PLATFORM_FUNDS`），状态 `CONFIRMED`，原因存入 `reconcile_diff.reason`（P6 起另记审计）。每次运行（含无差异和失败）记入 `reconcile_run`（`OK` / `DIFF` / `FAILED`），平台视图的 `lastRunAt` / `lastResult` 取最近一次。ShedLock 锁 `platform-reconcile`，手动运行遇到锁被占用返回 409 `RECONCILE_RUNNING`。
- **不变式巡检（P4-T08）：** 每天 03:30 UTC（`ledger.invariant-check.cron`，ShedLock `ledger-invariant-check`）在一个只读事务里统计不变式 1（每个 `tx_id` + 资产的分录和）、2（负余额）、3（`available` / `frozen` 分别与 AVAILABLE / FROZEN 分录之和比较）的违反行数，违反时按不变式记 ERROR 日志（附前 `sample-size` 行），指标见 9.3。

#### 5.4.7 持仓与盈亏读模型

- 在 ledger 内部按 CQRS 方式维护，与账本写模型分属不同目录和不同表（`position`、`pnl_daily`、`equity_snapshot`）。
- 由 ledger 消费自己发出的 `ledger.events` 更新（与写入解耦，允许短暂延迟），估值使用 Redis `md:last:{symbol}`。
- 持仓成本采用移动加权平均；每小时记录一次净值快照，用于净值曲线。
- 风控 R06 / R07 读取该读模型在 Redis 中的缓存 `pf:summary:{userId}`。
- **实现（P7-T01，用户决定 2026-12-09）：** 代码在 ledger `projection/`，消费组 `ledger-portfolio`，按 `balanceVersion` 幂等；ArchUnit 禁止它依赖写模型的类。
  - 成交的两条腿按 `txId` 配对，得到成交价。
  - 手续费：从资产扣的计入成本，从 USD 扣的记为已实现亏损。
  - 重置的零头（`DUST`）按成本记为已实现亏损；盈亏和净值历史不清除。
  - 其他资金进出不产生盈亏。
  - 已实现盈亏按 UTC 日期汇总。
  - 没有价格的资产按成本估值。
  - 重建命令 `POST /api/admin/portfolio/rebuild` 从 `ledger_entry` 还原同样的变更重放（Kafka、Outbox 保留期都不够），净值快照不重建。
  - `pf:summary:{userId}` 的字段：`initialFunds`（P7-T02）、`equity`、`realizedPnlToday`、`day`、`asOf`、`value:<资产>`、`share:<资产>`。

### 5.5 风控（risk）

```protobuf
service RiskService {
  rpc Check(CheckRequest) returns (CheckResponse);
}
message CheckRequest {
  string user_id = 1;             // Keycloak sub
  string symbol = 2;              // BTC/USD
  Side side = 3;                  // BUY / SELL
  OrderType type = 4;             // MARKET / LIMIT
  string qty = 5;                 // 十进制字符串
  string notional = 6;
  string limit_price = 7;
  TimeInForce tif = 8;            // GTC / IOC
  OrderSource source = 9;         // MANUAL / STRATEGY / RESET
}
message CheckResponse {
  bool passed = 1;
  string rule = 2;                // R01–R07；前端按规则编码显示中英文原因
  string message = 3;             // 英文说明，只用于日志和排查
}
```

| 编码 | 规则 | 默认值（Nacos `risk.yaml`） |
| --- | --- | --- |
| R01 | 交易对存在且可交易 | — |
| R02 | 数量 / 价格 / 金额符合精度和最小下单量（最小下单量随价格变化，按 Alpaca `assets` 查询；买单金额 ≥ 10 USD，P2-T09 实测） | — |
| R03 | 单笔金额 ≤ 20 万美元（Alpaca 上限） | — |
| R04 | 限价单价格偏离最新价不超过阈值 | ±10% |
| R05 | 单用户每分钟下单次数上限 | 30 次 |
| R06 | 当日已实现亏损上限（占初始资金比例，买单） | 50% |
| R07 | 单币种持仓占总资产比例上限（买单） | 80% |
| R08 | 限价单不得与平台内同一交易对的反向挂单价格交叉（买单限价 ≥ 最低卖挂单价、卖单限价 ≤ 最高买挂单价时拒绝）。平台共用一个 Alpaca 账户，交叉的订单会被 Alpaca 的自成交防护拒绝（Q11）；市价单不受限制。由 order 在调用 risk 之前用自己的数据库检查（P5-T03） | — |

- `source = RESET` 的订单只执行 R01–R03。
- 余额是否足够**不在 risk 校验**，由 ledger 冻结时原子判断，避免检查与扣减之间的竞态。
- 规则参数变更只能通过管理接口修改（5.10），生效时 risk 记审计 `RISK_RULE_APPLIED`。
- **实现（P5-T01）：**
  - 契约在 `libs/risk-proto`（proto 包 `crypto.risk`，Java 包 `com.cryptotrading.api.risk`）。四个枚举的 0 值是 `*_UNSPECIFIED`，表示没填；`qty` 和 `notional` 必须正好填一个，限价单必须有 `limit_price`，市价单不能有。不合法的请求（缺字段、小数解析失败）返回 gRPC `INVALID_ARGUMENT`，不算规则拒绝。
  - 规则按 R01 → R07 依次检查，第一个失败的规则决定结果；`message` 是英文说明，只用于日志。
  - 交易对规则来自 market-data 写的 Redis `md:assets`（6.3），risk 在本地用 Caffeine 缓存（包括"不存在"），收到 `md:assets:invalidate` 时清除。不认识的交易对或状态不是 `ACTIVE` 由 R01 拒绝。
  - R02：数量、限价是 `qtyIncrement` / `priceIncrement` 的整数倍且为正数；数量（按金额下单时用 金额 ÷ 参考价 估算）不低于 `minOrderSize`；买单金额不低于交易对的 `minOrderNotional`（没有时取 `risk.min-buy-notional`，默认 10 USD），卖单不受金额下限限制。
  - 订单金额：限价单 = 数量 × 限价；市价单 = `notional`，或 数量 × 参考价。参考价依次取：`md:last:{symbol}` 的 `price`；没有成交价时取订单簿最优价（买单取卖一、卖单取买一）；两者都没有时没有参考价。
  - 没有参考价时：限价单跳过 R04（金额按限价算）；市价单金额无法确定，R02 的金额下限和 R03 跳过，R04 拒绝（`message` 以 `NO_REFERENCE_PRICE` 开头）。RESET 订单不执行 R04，所以重置卖单不需要参考价。
  - R03 上限 `risk.max-order-notional`（200,000 USD，不放进 `risk.yaml`）。R04 偏离 = |限价 − 参考价| ÷ 参考价，大于阈值拒绝。
  - R05 用滑动窗口近似：每次检查对当前分钟的 `risk:cnt:{userId}:{分钟}` 执行 INCR（第一次设 2 分钟过期），并读取上一分钟的计数；窗口内次数 = 当前分钟计数 + 上一分钟计数 × 上一分钟仍在窗口里的比例，大于上限拒绝。只有走到 R05 的订单才计数（被 R01–R04 拒绝的不算），被 R05 拒绝的也计数。
  - R06、R07 由 `risk.daily-loss-limit.enabled` / `risk.concentration-limit.enabled` 控制（代码默认关闭，Nacos `risk.yaml` 从 P7-T02 起打开）。R07：（该资产现值 + 本单金额）÷ 总资产 大于阈值拒绝。
  - **R06 / R07 的数据（P7-T02，用户决定 2026-12-09）：**
    - 两条规则都只检查买单。R06 触发后用户仍可卖出减仓。
    - 初始资金 = 上次重置以来划拨给用户的 USD：开户、管理员补发、重置后的重新开户都累加，重置收回 USD（`RECLAIM`）时归零。由 ledger 读模型维护（`portfolio_account`）。
    - R06：当天（UTC）已实现亏损 ≥ 初始资金 × 比例时拒绝；`day` 不是今天的汇总不计亏损。
    - risk 先读 `pf:summary:{userId}`；缓存缺失或字段不全时，用服务 client `svc-risk`（scope `internal.ledger`）调 ledger 的 `GET /internal/portfolio/{userId}/summary`，ledger 同时回填缓存。
    - 缓存和 ledger 都拿不到数据时返回 `UNAVAILABLE`，不放行。
  - 截止时间：调用方的 deadline 随 gRPC 请求传入，每条规则开始前检查，过期或已取消就停止并返回 `DEADLINE_EXCEEDED` / `CANCELLED`。读 Redis 失败时返回 `UNAVAILABLE`，不放行。
  - R08 由 order 实现（P5-T03，2026-12-07 确定），不经过 risk：挂单价格取 order 库中同一交易对、所有用户的未完结限价单（`status_rank` 1–6，即已冻结到撤单中），新限价买单 ≥ 最低卖单价、或新限价卖单 ≤ 最高买单价时 `REJECTED_LOCAL`（`rejectReason = R08`），在调用 risk 之前判断。市价单不检查。
  - `risk.yaml` 的参数绑定到可变的 `@ConfigurationProperties`，Nacos 修改后下一次检查就生效（实测约 1 秒），不需要重启。gRPC 端口 9095（Netty、明文、在平台内网）；注册到 Nacos 的端口是 HTTP 8084（只有 Actuator），gRPC 端口放在元数据 `grpc-port`。服务端开启了 gRPC 反射和健康检查（`grpc.health.v1.Health`）。

### 5.6 Alpaca 调用限流

所有用户共用平台的一个 Key，采用两级令牌桶（Redis + Lua 原子扣减，所有实例共享）：

| 桶 | Key | 默认容量 | 说明 |
| --- | --- | --- | --- |
| 全局桶 | `alpaca:rl:global` | 180 次 / 分钟 | 按 A3 假设留 10% 余量 |
| 用户桶 | `alpaca:rl:user:{userId}` | 20 次 / 分钟 | 只约束用户订单的下单和撤单 |

- 用户订单先扣用户桶、再扣全局桶；任一不足则该订单在 Outbox 中延迟投递（不丢弃），用户桶长期不足时风控 R05 先行拒绝。
- **全局桶优先级预留：** 下单 / 撤单可用全部令牌；系统查询（UNKNOWN 恢复、未完结订单轮询）在剩余低于 30% 时暂停；对账与历史回填在低于 50% 时暂停。
- 重置流程中的系统卖单不扣用户桶，只扣全局桶。
- 收到 429：Resilience4j 指数退避重试（仅限查询和带 `client_order_id` 的下单），同时清空全局桶 10 秒。
- 参数均在 Nacos `order.yaml`。

### 5.7 策略引擎（strategy）

#### 5.7.1 内置策略

| 策略 | 参数 | 行为 | 订单 |
| --- | --- | --- | --- |
| 均线交叉 | 交易对、K 线周期、快线 / 慢线周期、每次金额 | 快线上穿慢线买入，下穿卖出全部 | 市价 |
| 网格 | 交易对、价格上下限、格数、每格数量 | 在区间内等距挂买卖限价单，成交一格挂反向单 | 限价 GTC |
| 定投（DCA） | 交易对、间隔（1 小时 / 1 天 / 1 周）、每次金额（不低于交易对最小下单额） | 到点按金额市价买入 | 市价（按 notional） |

#### 5.7.2 运行机制

- **模型：** 策略定义（类型 + 参数 JSON Schema）→ 策略实例（用户 × 交易对 × 参数 × 状态：运行 / 暂停）。每个用户最多同时运行 5 个实例。
- **执行：** 每个运行中的实例一个虚拟线程。均线交叉和网格由 K 线 / 成交事件驱动；定投由时间驱动（实例内记录下次执行时间，到点触发）。
- **分片：** 实例按 `strategyInstanceId` 用 Rendezvous Hashing（HRW）分配到 strategy 服务实例。每个服务实例在 Redis 注册租约 `strategy:instances:{id}`（TTL 15 秒），每 5 秒重新计算自己负责的集合。扩缩容时只有少量策略实例迁移。
- **状态与故障转移：** 每处理一次事件后把状态写入 Redis `strategy:state:{id}`。接管时加载快照，通过 market-data 的历史 K 线接口补读快照之后的 K 线（strategy 不直接访问 market schema），再切换到实时流；定投若错过执行时间，只补执行一次。
- **信号与下单：** 信号 ID 确定性生成（`实例ID + 触发时间 + 动作`），写入 `strategy.signals` 后由下单执行器自动调用 order（信号 ID 作为幂等键），重复信号不会重复下单。
- 用户账户重置时，其所有策略实例自动暂停（记审计）。
- **实现（P7-T04，用户决定 2026-12-09）：**
  - 策略定义 `strategy_def` 由 Flyway 预置三种类型：`MA_CROSS`（`timeframe` 1m / 5m / 15m / 1h / 1d、`fastPeriod` 2–50、`slowPeriod` 3–200、`amount`）、`GRID`（`lowerPrice`、`upperPrice`、`gridCount` 2–50、`qtyPerGrid`）、`DCA`（`interval` 1h / 1d / 1w、`amount`）。参数是 JSON Schema（draft 2020-12）描述的对象，金额、价格、数量是字符串；不允许多余字段。
  - 交易对不放在参数里，是实例的字段，只接受 market-data `md:assets` 中 `ACTIVE` 的交易对。
  - JSON Schema 表达不了的规则在代码里检查（`strategy/StrategyParams`）：快线周期小于慢线；金额不低于交易对最小下单额（没有时 10 USD）、不超过 200,000 USD（与 R03 一致）；网格 0 < 下限 < 上限、价格是 `priceIncrement` 的整数倍、每格间距不小于一个 `priceIncrement`，每格数量不低于 `minOrderSize`、是 `qtyIncrement` 的整数倍，按下限计的金额不低于最小下单额、按上限计不超过 200,000 USD；定投间隔要在 `strategy.yaml` 的 `strategy.dca.intervals` 中（`GET /api/strategies/types` 返回的 schema 也只列这些间隔）。
  - 错误返回 400 `INVALID_STRATEGY_PARAMS`，`errors` 列出 `field` 和 `rule`（JSON Schema 关键字，或 `greaterThanFast`、`minNotional`、`maxNotional`、`greaterThanLower`、`priceIncrement`、`stepTooSmall`、`minOrderSize`、`qtyIncrement`、`notAllowed`、`positive`），由前端翻译。不可交易的交易对 400 `SYMBOL_NOT_TRADABLE`；读不到 `md:assets` 时 503 `PAIR_RULES_UNAVAILABLE`。
  - 实例新建时是 `PAUSED`，由用户启动；运行上限只在启动时检查（`strategy.max-running-per-user`，默认 5），超过时 409 `STRATEGY_LIMIT_REACHED`（带 `limit`）。启动时锁住该用户的全部实例行，并发启动也不会超过上限。
  - 运行中的实例不能修改或删除（409 `STRATEGY_RUNNING`），要先暂停；类型不能修改。
  - 删除是软删除（`DELETED`），列表和接口都不再返回（404），行和信号记录保留。
  - 别人的实例一律 404 `STRATEGY_NOT_FOUND`。
- **实现（P7-T05，用户决定 2026-12-09：历史 K 线走 market-data 的内部接口）：**
  - 租约：每个服务实例启动时生成一个随机 ID，每 5 秒（`strategy.runtime.rebalance-interval`）续约 `strategy:instances:{id}`（TTL 15 秒）、扫描所有租约，从数据库读全部 `RUNNING` 实例，用 HRW（FNV-1a + SplitMix64，64 位）算出自己负责的集合，差量启停。正常停止时先停掉全部运行器再删除自己的租约（在 `ContextClosedEvent` 上做，这时 Redis 连接还在），其他实例在下一次重算时接管；崩溃时等租约过期。
  - 运行器：每个负责的实例一个虚拟线程和一个有界队列（`strategy.runtime.queue-capacity`，满了丢弃并告警）。到期的定时任务先于排队的事件执行。实例被暂停、删除、迁走，或版本号变化（暂停→修改→启动发生在两次重算之间）时停止；出错的运行器在下一次重算时重启。
  - 策略逻辑是 `StrategyLogic`（每种类型一个 `StrategyLogicFactory` bean，由 P7-T06 到 P7-T08 提供；没有实现的类型空转）：声明要读的 K 线周期和预热根数，接收 K 线、订单事件和定时回调，状态是一个 JSON。同一开始时间的 K 线后到的替换前一根（未收盘的 K 线会更新）。
  - 快照 `strategy:state:{id}`（Hash：`owner`、`lastBarStart`、`state`、`updatedAt`，TTL 7 天，每次写入延长；没有事件时至少每小时写一次）：每处理一个事件写一次。接管时先读快照，再把 `owner` 改成自己；写入用 Lua 脚本，`owner` 不是自己时不写。成员列表暂时不一致时，一个实例可能短暂在两个服务实例上运行，旧的那个在下一次写入时发现 `owner` 已被改掉，就自行停止；重复的信号由确定性信号 ID 去重（P7-T09）。
  - 补读：运行器先登记接收实时事件，再从快照的 `lastBarStart`（含）起经 market-data `GET /internal/market/{symbol}/bars` 读到现在（每页 1500 根，按时间窗口分页），按顺序交给逻辑，然后处理排队的实时 K 线；早于已处理的最后一根的 K 线丢弃。没有快照时读预热根数。读不到（重试 3 次）就只用实时 K 线继续。日 K 线不在 Kafka 上，每天结束后 1 分钟从历史接口读。
  - 事件：消费 `md.bars.1m`、`md.bars.agg`、`order.events`，每个服务实例一个随机消费组（`strategy-runtime-<随机>`），从末尾读，失败只记日志不进 DLT；分钟 K 线按 Leader epoch 过滤。K 线交给同一交易对、同一周期的运行器，订单事件交给同一用户、同一交易对的运行器。
  - 指标：`strategy_members`、`strategy_runners_active`、`strategy_catchup_bars_total`、`strategy_runner_failures_total`、`strategy_runner_fenced_total`。
  - 迁移测试（P7-T11，`failover/StrategyFailoverIntegrationTest`）：两个服务实例作为独立进程运行 10 个定投实例，在下一次买入到期前 8 秒 `kill -9` 运行实例较多的那个；另一个在租约过期后（约 15 秒）接管全部，宕机期间到期的买入由新持有者补一次，每个到期时点只有一条信号和一条 `strategy.signals` 消息。
- **均线交叉（P7-T06，用户决定 2026-12-09：T06 只产生信号，下单留给 P7-T09；策略按订单事件上的幂等键识别自己的成交；卖出数量由执行器按可用余额截断）：**
  - 逻辑在 `strategy/MaCrossLogic`（工厂 `MaCrossLogicFactory`）：快线、慢线是收盘价的简单移动平均。上一根收盘时快线 ≤ 慢线、这一根收盘时快线 > 慢线是上穿，产生市价买入信号（`notional` = 每次金额）；反过来是下穿，策略自己有持仓时产生市价卖出信号（`qty` = 策略自己的持仓），没有持仓不产生信号。
  - **只用已收盘的 K 线：** `md.bars.agg` 会发未收盘 K 线的更新，所以一根 K 线在开始时间更晚的 K 线到达时才算收盘；收不到下一根时，在它结束后 2 分钟由定时回调收盘。未收盘的 K 线只记最新值，不参与判断。
  - **不重复：** 不晚于已收盘的最后一根的 K 线一律忽略（重复、乱序、补读重叠）。信号 ID 是 `实例ID + 触发时间（该 K 线的收盘时间）+ 动作` 的 name-based UUID（`strategy/SignalIds`），写入 `signal` 表用 `INSERT ... ON CONFLICT DO NOTHING`，接管、重启后重放同一根 K 线也只存一条。
  - **不交易旧的交叉：** 实例启动（或暂停后再启动，按行版本号判断）时记下 `armedAt`，收盘早于它的 K 线（预热历史、暂停期间的 K 线）只用来计算均线；收盘距今超过 2 个周期的交叉（长时间中断后补读）也不执行。暂停期间改了周期或快慢线参数时丢弃已有 K 线、重新预热（`StrategyLogic.resumeFrom` 返回 null）；只改金额不影响。
  - **策略自己的持仓：** 信号 ID 就是下单的 Idempotency-Key（P7-T09）。order 把幂等键存在订单上（`orders.idempotency_key`，V3 迁移回填了旧订单）并放进 `OrderEvent.idempotencyKey`，逻辑只认自己信号的订单事件，按累计成交量的增量更新持仓（重复、乱序的事件不重复计算），终态后不再跟踪。手动订单、同一交易对的其他实例不影响。
  - 买入的手续费从买到的币里扣，策略记录的持仓会略多于实际到账，卖出全部时由 P7-T09 的执行器按用户可用余额截断（向下取整到 `qtyIncrement`，低于 `minOrderSize` 跳过）。
  - 逻辑通过 `StrategyContext`（当前时间、`emit` 写信号、`pairRules` 读交易对规则）与运行器交互；状态 JSON 含收盘价（慢线周期 + 1 根）、未收盘 K 线、持仓、未完结的信号订单。
- **信号与下单执行器（P7-T09，用户决定 2026-12-09：在 P7-T08 网格之前完成）：**
  - 信号写入 `signal` 表（`ON CONFLICT DO NOTHING`）和发往 `strategy.signals` 的 Outbox 消息在同一事务里（`SignalServiceImpl`，key = 实例 ID），只有新信号才写消息、计 `strategy_signals_total{strategy_type, action}`。
  - 执行器 `listener/SignalExecutorListener`（消费组 `strategy-executor`，所有实例共用，失败按 common-kafka 规则重试后进 `strategy.signals.DLT`）→ `SignalExecutionServiceImpl`：调 order `POST /internal/orders`（`svc-strategy`，`source = STRATEGY`，`Idempotency-Key` = 信号 ID，市价单 IOC、限价单 GTC），把 `order_id` 和订单状态写回信号行。重复投递得到同一笔订单。
  - 卖出（有 `qty` 的卖单）先按 ledger `GET /internal/accounts/{userId}/balances` 的可用余额截断，向下取整到 `qtyIncrement`；低于 `minOrderSize` 或交易对不可交易时不下单，信号记 `SKIPPED`。order 返回 4xx（请求不合法）时不重试，信号记 `INVALID`；5xx、超时抛异常重试。
  - 订单状态：另一个消费组 `strategy-signal-status` 读 `order.events`，`source = STRATEGY` 且带 `idempotencyKey` 的事件更新对应信号的 `order_status`；终态（含 `REJECTED_LOCAL`、`SKIPPED`、`INVALID`）不再被覆盖。本地拒单没有订单事件，状态来自下单的响应。
  - order 侧：策略订单以 `system:strategy` 代用户记 `ORDER_CREATE`，和用户订单一样受重置拒单检查（`ACCOUNT_RESETTING`）、R08 和用户令牌桶约束。
  - 重置联动：strategy `POST /internal/users/{userId}/pause-all`（`svc-account`，契约 `libs/strategy-api`）逐个暂停该用户运行中的实例，每个记 `STRATEGY_PAUSE`（执行者 `system:account-reset`，代该用户），返回暂停数；重复调用返回 0。运行器在下一次重算时停止。
- **定投（P7-T07，用户决定 2026-12-09：从启动时刻起按间隔执行；暂停期间不补；启动时和每次买入前都按当前规则检查金额下限）：**
  - 逻辑在 `strategy/DcaLogic`（工厂 `DcaLogicFactory`），由时间驱动、不读 K 线。买入时点是 `started_at + k × 间隔`（`1h` / `1d` = 24 小时 / `1w` = 7 天，UTC），启动时立即买第一次；每次市价按 `notional` = 每次金额买入。`RunningInstance` 因此带上 `startedAt`，同一次启动的计划在任何服务实例上都相同。
  - **补执行只一次：** 定时回调迟到（接管、服务中断）跨过多个买入时点时，只为最近的那个时点买一次，原因写 `(once for N due buys missed)`，下一次是它之后的时点。信号的触发时间是买入时点，信号 ID 由此确定，两个持有者短暂同时运行也只存一条。
  - **暂停不补：** 状态 JSON（`anchor`、`nextRunAt`、`retryAt`）的 `anchor` 与实例当前的 `started_at` 不同（暂停后再启动）时，按新的启动时刻重新开始，暂停期间的时点不买。
  - **金额下限：** 启动实例时（P7-T07 起所有类型）重新按当前交易对规则校验参数，不合格返回 400 `INVALID_STRATEGY_PARAMS`，实例保持暂停；每次买入前再按 `md:assets` 的当前最小下单额检查，低于下限或交易对不可交易时跳过这次（记警告），读不到 Redis 时 1 分钟后重试同一次买入（重试跨过下一个时点时同样只买一次）。
- **网格（P7-T08，用户决定 2026-12-09：先做 P7-T09；启动只挂当前价以下的买单；被拒的格稍后重挂；价格出区间不补单；暂停时逐笔撤单；参数不变时再启动沿用格子状态）：**
  - 逻辑在 `strategy/GridLogic`（工厂 `GridLogicFactory`），由订单事件和定时回调驱动、不读 K 线。格位 = 下限 + i × (上限 − 下限) / 格数（i = 0..格数），向下取整到 `priceIncrement`；格子 j 在格位 j 买、格位 j + 1 卖。
  - **布网格：** 最新价（`md:last`，`StrategyContext.lastPrice`）在 [下限, 上限] 内时才布（否则等待）；格位低于最新价的格子挂限价买单（GTC，数量 `qtyPerGrid`），其余格子空闲（只用 USD）。
  - **成交后：** 买单 `FILLED` 后在上一格位挂卖单（数量为成交量，执行器按可用余额截断），卖单 `FILLED` 后在原格位重新挂买单。部分成交后终止的买单只卖出已成交部分。状态来自 `order.events`，错过的（接管、暂停期间）由每次定时回调经 `StrategyContext.orderStatuses` 从 `signal` 表补读。
  - **被拒 / 过期 / 撤销 / 跳过：** 该格在 `strategy.grid.retry-after`（默认 5 分钟）后作为新信号重挂，每次记一条警告。
  - **价格出区间：** 不挂新单（反向单和重挂都等待），已有挂单保留。
  - **配额：** 每个实例每 `strategy.grid.batch-interval`（默认 1 分钟）最多挂 `strategy.grid.batch-size`（默认 10）笔，离最新价近的先挂，使启动时的挂单不超出用户令牌桶（20 次 / 分钟）和 R05。
  - **信号 ID：** 网格的决定没有自己的行情时间，`SignalDraft.key` = 启动时刻 + 格子 + 方向 + 该格上一个信号 ID，接管后重做同一决定得到同一 ID；`triggered_at` 是做出决定的时间。
  - **暂停撤单：** 定时任务 `job/InactiveOrdersCancelJob`（ShedLock，每 `strategy.grid.cancel-interval` 默认 15 秒）对 `PAUSED` / `DELETED` 实例的每笔未终态订单调 order `POST /internal/users/{userId}/orders/{orderId}/cancel`（扣用户令牌桶，以 `system:strategy` 代用户记 `ORDER_CANCEL`；总是返回订单当前状态，未被 Alpaca 接受的订单下一轮再撤），直到全部终态。执行器对非 `RUNNING` 实例的信号不下单（记 `SKIPPED`），所以暂停前刚产生的信号不会留下挂单。适用于所有策略类型。
  - **再次启动：** 参数没改时沿用格子（状态 JSON 的 `anchor` 与 `started_at` 不同）：先补读暂停期间结束的订单，持币的格子立即重挂卖单，持 USD 的格子只在当前价以下重挂买单，还没撤掉的挂单继续作为该格的订单。暂停期间改过参数就重新布网格，之前买到的币留在余额里（记日志）。

### 5.8 alpaca-mock

| 能力 | 实现 |
| --- | --- |
| REST | 自研（Spring MVC）：账户、持仓、资产、下单、撤单、查询、Activities，以及行情 REST（最新订单簿、报价、K 线）；与撮合、成交回报共享同一份内存状态。WireMock 只用于 starter 的单元测试（P2-T07 评估：WireMock 的有状态场景存不下订单和账户数据） |
| 行情 WebSocket | 自研小服务：从录制文件回放（原速 / 倍速），协议与 Alpaca 一致 |
| 成交回报 WebSocket | 自研：订单被模拟撮合后推送 new / partial_fill / fill / canceled |
| 撮合 | 用回放的订单簿判断限价单是否可成交，市价单吃对手盘，支持部分成交 |
| 故障注入 | 管理接口：返回 429、延迟、断开 WebSocket、丢弃 / 重复 / 乱序回报 |
| 录制 | market-data 的一个开关：把真实行情原样写入文件 |

所有集成测试和 CI 都连 alpaca-mock；只有手动联调连真实模拟盘。

### 5.9 审计日志

#### 5.9.1 审计范围

以下操作**必须**记录审计日志，成功、失败、权限不足被拒绝都要记：

| 服务 | 操作 | 动作编码 |
| --- | --- | --- |
| account | 开户（含资金划拨结果） | `ACCOUNT_PROVISION` |
| account | 自助重置（含重置前余额快照） | `ACCOUNT_RESET` |
| account | 修改用户资料、偏好 | `PROFILE_UPDATE` |
| account | 管理员修改 Nacos 业务配置（含修改前后差异） | `CONFIG_UPDATE` |
| order | 下单、撤单（含来源） | `ORDER_CREATE` / `ORDER_CANCEL` |
| order | 补偿任务改变 UNKNOWN 订单状态 | `ORDER_RECOVER` |
| ledger | 划拨、归还、零头转移 | `FUNDS_ALLOCATE` / `FUNDS_RECLAIM` / `FUNDS_DUST` |
| ledger | 冻结 / 解冻（含 Saga 补偿） | `FUNDS_FREEZE` / `FUNDS_RELEASE` |
| ledger | 初始化 PLATFORM 余额、人工确认对账差异、手续费调整 | `BALANCE_INIT` / `BALANCE_ADJUST` / `FEE_ADJUST` |
| strategy | 创建、修改参数、启动、停止、删除、因重置自动暂停 | `STRATEGY_*` |
| risk | 风控规则参数生效 | `RISK_RULE_APPLIED` |
| audit-service | 管理员查询审计日志 | `AUDIT_QUERY` |
| 全部服务（安全层） | 已登录但权限不足、被安全过滤链拒绝的请求（403；401 不记） | `ACCESS_DENIED`（资源类型 `ENDPOINT`，资源 ID 为 `<方法> <路径>`；用户决定 2026-12-08，P6-T02） |
| Keycloak | 注册、登录、登出、登录失败、角色变更 | Keycloak 自带的用户事件与管理事件，经 Alloy 送入 Loki，在 Grafana 审计大盘中与业务审计并列展示 |

成交入账这类高频、由 Alpaca 回报驱动的变更不逐条写审计，它们已有不可修改的 `ledger_entry` 和 `order_fill` 记录。

**实现（P6-T04）：** 资源类型与记录位置如下（用户决定 2026-12-09：审计记在业务入口；本地拒单记为 `ORDER_CREATE` 的 `FAILURE`）。

| 动作编码 | 资源类型（资源 ID） | 记录位置与执行者 |
| --- | --- | --- |
| `ACCOUNT_PROVISION` | `USER_PROFILE`（用户 ID） | 开户结果写入档案时：`FUNDED` 为 `SUCCESS`；`INSUFFICIENT_PLATFORM_FUNDS` 为 `FAILURE`（错误码同名）；调 ledger 失败为 `FAILURE` `LEDGER_UNAVAILABLE`。执行者是用户本人（`GET /api/me` 触发） |
| `PROFILE_UPDATE` | `USER_PROFILE`（用户 ID） | 修改偏好 |
| `ORDER_CREATE` | `ORDER`（订单 ID） | 冻结成功（`NEW → FUNDS_FROZEN`）为 `SUCCESS`；下单流程中的本地拒单（风控、R08、冻结被拒、ledger 不可用等）为 `FAILURE`，错误码是 `rejectReason`，订单本身照常保存。策略、重置单的 `onBehalfOf` 为订单用户 |
| `ORDER_CANCEL` | `ORDER`（订单 ID） | 在行锁下检查并置 `CANCEL_REQUESTED`；不是本人的订单（`ORDER_NOT_FOUND`）、不可撤（`ORDER_NOT_CANCELABLE`）记 `FAILURE`；已经是 `CANCEL_REQUESTED` 的重复撤单照常返回并记 `SUCCESS` |
| `ORDER_RECOVER` | `ORDER`（订单 ID） | 恢复任务（执行者 `system:order-recovery`）：`UNKNOWN` 订单在 Alpaca 查到后按快照推进（原因 `found at Alpaca: <状态>`）；查不到时置 `SUBMITTING` 重新提交（原因 `not found at Alpaca, resubmitted`）；停在 `NEW` 的订单解冻后 `REJECTED_LOCAL`。未完结订单的轮询不记 |
| `FUNDS_ALLOCATE` | `BALANCE`（用户 ID） | 开户划拨（只有真的划拨时记，执行者 `system:svc-account`，`onBehalfOf` 为用户，原因 `account opening`）；管理员补发（原因是管理员填写的理由） |
| `FUNDS_RECLAIM` / `FUNDS_DUST` | `BALANCE`（用户 ID） | ledger 的 reclaim / dust（目前只有测试调用），原因 `refType:refId` |
| `FUNDS_FREEZE` / `FUNDS_RELEASE` | `FREEZE`（订单 ID） | 冻结（`onBehalfOf` 为用户）、解冻；order 调用时执行者 `system:svc-order`，订单终态由 `system:ledger-order-events` 解冻。快照含冻结行和该资产的余额 |
| `BALANCE_INIT` | `BALANCE`（`0`） | PLATFORM 初始化，执行者 `system:ledger-platform-init` |
| `BALANCE_ADJUST` | `RECONCILE_DIFF`（差异 ID） | 管理员确认对账差异，原因是管理员填写的理由；快照含差异和 PLATFORM 该资产的余额 |
| `FEE_ADJUST` | `BALANCE`（用户 ID，归 PLATFORM 时为 `0`） | 每日手续费调整（P8-T09，目前全部归 PLATFORM，资源 ID `0`，原因 `FEE_DAY:<日期>`，操作者 `system:ledger-fee-adjust`） |
| `CONFIG_UPDATE` | `CONFIG`（Data ID） | account 的 `PUT /api/admin/configs/{dataId}`（P6-T05），原因必填；快照是配置全文和 md5。白名单外的 Data ID 记 `DENIED`（`CONFIG_NOT_MANAGED`，无快照）；YAML 错误、md5 不一致、Nacos 不可用记 `FAILURE`（错误码 `INVALID_YAML` / `CONFIG_CHANGED` / `CONFIG_SERVICE_UNAVAILABLE`） |
| `STRATEGY_CREATE` / `STRATEGY_UPDATE` / `STRATEGY_START` / `STRATEGY_PAUSE` / `STRATEGY_DELETE` | `STRATEGY`（实例 ID） | strategy 的实例接口（P7-T04），执行者是用户本人；快照是实例（类型、交易对、参数、状态、下次执行时间）。先确认实例属于本人（别人的实例 404，不记审计），再在单独的事务里加锁修改；运行中修改 / 删除（`STRATEGY_RUNNING`）、超过运行上限（`STRATEGY_LIMIT_REACHED`）记 `FAILURE`；参数校验失败不记。重复启动、重复暂停照常返回并记 `SUCCESS` |
| `RISK_RULE_APPLIED` | `RISK_CONFIG`（`risk.yaml`） | risk 收到 Nacos 刷新、阈值确有变化时（P6-T05），执行者 `system:risk`；每个应用了变更的实例各记一条，`reason` 为 `applied by <pid@主机>: <变化的参数>`，`before` / `after` 是全部阈值（参数名 → 值）。risk 没有数据库，不走 Outbox，由 KafkaTemplate 直接发到 `audit.events`（用户决定 2026-12-09），生产者重试到投递超时仍失败只记错误日志 |

#### 5.9.2 审计记录结构

```text
AuditEvent {
  eventId       UUID
  occurredAt    时间（UTC）
  service       产生服务
  action        动作编码
  resourceType  资源类型
  resourceId    资源 ID
  actorType     USER / ADMIN / SYSTEM
  actorId       Keycloak sub，或系统任务名（如 system:ledger-reconcile）
  onBehalfOf    代谁操作：策略下单、重置卖单时为对应用户
  clientIp      gateway 透传的客户端 IP
  userAgent     浏览器标识
  traceId       链路 ID，可跳转 Tempo
  result        SUCCESS / FAILURE / DENIED
  errorCode     失败时的错误码
  before        修改前快照（JSON，已脱敏）
  after         修改后快照（JSON，已脱敏）
  reason        备注（管理员调账、补发资金时必填）
}
```

脱敏规则：任何密钥、令牌、密文字段一律不记录；金额、数量照常记录。

#### 5.9.3 写入方式：与业务变更同一事务

```mermaid
sequenceDiagram
    participant C as controller
    participant S as service.impl（@Audited）
    participant DB as 服务自有数据库
    participant R as Outbox 投递线程
    participant K as Kafka audit.events
    participant A as audit-service

    C->>S: 调用业务方法
    S->>DB: 读取修改前快照
    S->>DB: 业务变更
    S->>DB: 写 audit_outbox（同一本地事务）
    S-->>C: 返回
    R->>DB: 轮询 audit_outbox
    R->>K: 投递（Avro，key = resourceType:resourceId）
    K->>A: 消费、计算所在分区的哈希链、落库
```

- `libs/common-audit` 提供 `@Audited` 注解与切面，只能用在 `service.impl` 中（ArchUnit 约束）。
- **审计与业务同生同死：** 业务回滚，审计不落库；审计写入失败，业务也回滚。
- 失败和被拒绝的操作在单独的 `REQUIRES_NEW` 事务中记录。
- 系统任务通过 `AuditContext.runAsSystem("system:xxx", ...)` 声明执行者。
- 修改前快照由各服务实现 `AuditSnapshotProvider` 接口提供。
- **实现（P6-T02）：**
  - `@Audited(action, resourceType, resourceId, onBehalfOf, reason)` 的后三项是 SpEL（方法参数按名称引用，`#result` 为返回值，调用前为 null）。被注解的方法必须在事务中运行，否则调用前直接失败；`@Transactional` 的 advisor 排在审计 advice 之外，所以审计记录写在业务事务里。
  - 成功：调用前取 `before`、调用后取 `after`，在业务事务中写 `audit_outbox`；业务异常：业务照常回滚，另起 `REQUIRES_NEW` 事务记录 `FAILURE`（错误码取 `BusinessException` 的码，其他异常为 `INTERNAL_ERROR`）；`AccessDeniedException` 或 403 的业务异常记为 `DENIED`。
  - 安全过滤链的 403 由 common-web 的 `AccessDeniedListener` 通知 common-audit，记为 `ACCESS_DENIED`（见 5.9.1）。
  - 执行者：`AuditContext.runAsSystem` 声明的系统执行者 → 服务 client 令牌（`client_id`、`service-account-*` 或带 `internal.*` scope）记为 `SYSTEM`、`system:<client>`（用户决定 2026-12-08）→ 用户令牌（有 `admin` 角色为 `ADMIN`，否则 `USER`，ID 为 `sub`）→ 无令牌时 `system:<应用名>`。`onBehalfOf` 取注解表达式，其次 `AuditContext.runOnBehalfOf`。
  - 快照用服务的 `JsonMapper` 序列化（金额与接口一致为字符串），去掉 `@AuditMasked` 属性和名称像密钥的属性 / Map 键（password、secret、token、credential、cipher、apiKey、keyId 等），任意层级。
  - `audit_outbox` 由 common-kafka 的 `OutboxFactory` 为它单独建一个投递线程，规则、配置（`crypto-trading.outbox.*`）、指标与 `outbox` 相同（指标带 `table` 标签）。
- **补充（P6-T04）：**
  - 已处理的失败：`@Audited` 新增 `failedWhen`（SpEL，调用成功后求值，为真时记 `FAILURE`）和 `errorCode`（SpEL，空时为 `FAILED`）。这种失败不抛异常，业务事务照常提交，审计记录写在业务事务里（如本地拒单：订单以 `REJECTED_LOCAL` 保存，记录 `ORDER_CREATE` `FAILURE`）。
  - 失败记录的写入时机：被注解的方法自己开启事务时（调用前没有事务），`FAILURE` / `DENIED` 在业务事务回滚、连接归还之后再写（排在事务 advice 外层的 `PendingFailures`）。原因：业务事务还占着连接时再开 `REQUIRES_NEW`，每个线程要两个连接，并发失败多时连接池耗尽、互相等待（ledger 50 个并发冻结被拒时出现过）。在调用方已开启的事务中失败时，仍然立即另起事务记录。
  - 切面只对经过 Spring 代理的调用生效：需要审计的步骤放在单独的 bean 里（如 order 的 `OrderRecords`、ledger 的 `OpeningAllocation`、`PlatformRecords`），同一个类里的自调用不会被审计。

#### 5.9.4 存储、防篡改与扩容

- `audit.events` 有 6 个分区，以 `resourceType:resourceId` 为 key，同一资源的审计事件有序。
- **每个分区一条独立哈希链。** 表 `audit_chain_head(partition, last_seq, last_hash)` 记录每条链的末尾。audit-service 写入时在同一事务中：`SELECT ... FOR UPDATE` 锁住该分区的链头 → 计算 `hash = SHA-256(last_hash + 记录内容)` → 插入 `audit_log(partition, seq, prev_hash, hash, ...)` → 更新链头。`(partition, seq)` 唯一约束保证扩缩容再平衡期间即使两个实例短暂处理同一分区，也不会产生分叉。
- audit-service 可扩容到分区数（6 个副本）；消费端以 `eventId` 去重。
- **只追加：** audit-service 的数据库账号只有 `INSERT`、`SELECT` 权限（链头表另授 `UPDATE`）；`audit_log` 上的触发器拒绝任何 `UPDATE` / `DELETE`。
- 表按月分区，保留 1 年；过期分区由运维迁移脚本归档后删除。
- 每日任务逐分区校验哈希链，断裂立即告警。
- **实现（P6-T03）：**
  - audit-service 端口 8087，消费组 `audit-service`，链号即 Kafka 分区号。
  - 数据库账号（用户决定 2026-12-08）：
    - schema `audit` 的属主 `audit` 只给 Flyway 用（`spring.flyway.user`）；
    - 服务运行时用 `audit_app`（`DB_PASSWORD_AUDIT_APP`，由 `scripts/dev.sh up core` 创建）；
    - `audit_app` 的权限：`audit_log`、`audit_chain_seq` 只有 `INSERT` / `SELECT`；链头另有 `UPDATE`；不能改表结构，也不能关触发器。
  - `(partition, seq)` 唯一（用户决定 2026-12-08）：分区表的唯一约束必须包含分区键 `recorded_at`，所以用一张不分区的小表 `audit_chain_seq(partition, seq)` 作主键保证。`eventId` 去重用 `consumed_event`（消费者 `audit-log`）。
  - 写入顺序（同一事务）：去重 → 确保当月分区存在 → `INSERT ... ON CONFLICT DO NOTHING` 建链头，再 `SELECT ... FOR UPDATE` 锁住它 → 计算哈希 → 写 `audit_chain_seq` → 写 `audit_log` → 更新链头。
  - 哈希：`SHA-256(prev_hash + 规范化内容)`，小写十六进制；第一条记录的 `prev_hash` 是 64 个 `0`。
    - 规范化内容是固定字段顺序的 JSON，含 null，时间用 ISO-8601 UTC。
    - 字段：partition、seq、eventId、occurredAt、recordedAt、service、action、resourceType、resourceId、actorType、actorId、onBehalfOf、clientIp、userAgent、traceId、result、errorCode、before、after、reason。
    - 这个格式不能改，已存的哈希依赖它。
  - 只追加：
    - `audit_log`（含每个月分区）、`audit_chain_seq` 上的触发器拒绝 `UPDATE` / `DELETE` / `TRUNCATE`；对 schema 属主同样生效。
    - 只有超级用户能用 `session_replication_role = replica` 绕过，这正是篡改检测要发现的情况。
  - 月分区 `audit_log_YYYY_MM`（UTC）：
    - 由 `SECURITY DEFINER` 函数 `ensure_audit_log_partition` 以属主身份创建，`audit_app` 不能自己建表。
    - Flyway 建当月和下月；每日任务 `job/PartitionJob`（`audit.partitions.cron`）补建当月和下月。
    - 写入前也会检查当月分区（每实例每月一次）。
  - 校验：
    - 从锚点（`audit_chain_anchor`，没有锚点时从 seq 1 开始）走到开始时读到的链头，逐条检查 seq 连续、`prev_hash` 衔接、哈希与内容一致，最后一条等于链头。
    - 结果写 `audit_chain_check`；断裂时 ERROR 日志写明分区和 seq。
    - 每个实例每 30 秒从库里刷新 `audit_chain_broken`（面板取 `max`）。
    - 每日任务 `job/ChainCheckJob`（`audit.chain-check.cron`，ShedLock）；管理员也可以 `POST /api/admin/audit-chain/check` 立即执行。
  - 归档 `scripts/audit-archive.sh`：
    - 手动执行，必须输入确认；所有链最近一次校验通过才会执行。
    - 处理整月早于最近 12 个完整月的分区：先 `pg_dump` 到 `backups/audit/`，然后在一个事务里：
      - 把每条链最后一条归档记录写成锚点；
      - 删除对应的 `audit_chain_seq` 和 `consumed_event` 行；
      - detach 并 drop 分区。

#### 5.9.5 查询

- `GET /api/admin/audit-logs`：仅 `admin`，支持按操作人、动作、资源、时间筛选；查询本身记 `AUDIT_QUERY`。
- `GET /api/me/activity`：普通用户查看 `actorId` 或 `onBehalfOf` 为本人的记录。
- 前端：管理员页面 `/admin/audit`；用户在设置页查看"我的操作记录"。

### 5.10 配置管理（Nacos）

| 命名空间 | 用途 |
| --- | --- |
| `dev` | Docker Compose 环境 |
| `k8s` | k3d 集群环境（本地与 EC2 各自一套 Nacos，使用相同命名空间） |

| Data ID | 内容 | 动态刷新 |
| --- | --- | --- |
| `common.yaml` | Kafka、Redis、OTel 地址 | 否 |
| `market-data.yaml` | 订阅交易对、订单簿档数、推送频率 | 是 |
| `risk.yaml` | 风控阈值 R04–R07 | 是 |
| `order.yaml` | 冻结参数（最高费率、滑点缓冲）、风控调用超时、重试、全局与用户令牌桶参数 | 是 |
| `ledger.yaml` | 开户金额、估算费率、对账容差与周期 | 是 |
| `account.yaml` | 重置间隔（24 小时） | 是 |
| `strategy.yaml` | 每用户最多运行中策略实例数（5）、定投可选间隔 | 是 |

- **修改入口：** 业务配置只能通过管理接口 `PUT /api/admin/configs/{dataId}` 修改（必须填写原因），由 account 调用 Nacos OpenAPI 写入并记审计 `CONFIG_UPDATE`。Nacos 控制台写权限只保留给运维账号作应急；Nacos 自带配置历史作为第二份记录。
- **Nacos 账号（最小权限）：** 管理员 `nacos` 只给人在控制台应急时使用；所有服务共用一个账号（Compose 环境为 `svc-dev`），只能读配置、注册和发现服务；`config-admin` 只给 account 的配置管理接口使用，只能读写白名单中的 Data ID；`ops` 给人在控制台应急修改配置（可读写命名空间内全部配置）。账号密码在 `.env.local` / Vault。
- **配置管理接口（P6-T05，account，`admin` 角色）：**
  - `GET /api/admin/configs`：白名单中的配置（`risk.yaml`、`order.yaml`、`ledger.yaml`、`account.yaml`、`strategy.yaml`、`market-data.yaml`，写在 account 的 `application.yml` 的 `account.config-admin.managed-data-ids`，不放 Nacos，避免改 `account.yaml` 就扩大白名单），每项含 `exists`、`md5`、`modifiedAt`。
  - `GET /api/admin/configs/{dataId}`：内容和 `md5`（还不存在时都为 `null`）。
  - `PUT /api/admin/configs/{dataId}`：`{content, reason, md5}`，`content`、`reason` 必填；`md5` 是读取时的值（新建时不传）。顺序：白名单（否则 403 `CONFIG_NOT_MANAGED`）→ YAML 校验（SnakeYAML 安全加载，每个文档必须是映射或为空，否则 400 `INVALID_YAML`）→ 当前 md5 必须等于请求的 `md5`，写入时再用 Nacos 的 CAS（请求头 `casMd5`）防并发覆盖（否则 409 `CONFIG_CHANGED`，用户决定 2026-12-09）→ `POST /nacos/v3/admin/cs/config`（Nacos 不可用 503 `CONFIG_SERVICE_UNAVAILABLE`）。
  - gateway 把 `/api/admin/configs/**` 路由到 account。
- 敏感信息（数据库密码、平台 Alpaca Key、Keycloak client secret）不放 Nacos，由 Vault 提供。

---

## 6. 数据设计

### 6.1 数据库

- 一个 PostgreSQL 实例，每个服务一个独立 schema 和独立数据库用户，**禁止跨 schema 访问**。
- 表结构全部由 Flyway 管理，MyBatis-Plus 不自动建表。
- 金额 `NUMERIC(38,18)`；时间 `TIMESTAMPTZ`（UTC）。
- 每个写库服务都有 `outbox`、`audit_outbox`、`consumed_event` 表。
- **Outbox 投递（P4-T01，自研轮询式）：** 表结构在 `libs/common-mybatis` 的 `db/fragments/outbox.sql`，服务复制进自己的 Flyway 脚本；业务代码在本地事务中调用 common-kafka 的 `EventOutbox.publish`，事件以 Avro 编码存入表中，common-kafka 的投递线程在提交后发送到 Kafka。每个实例一个投递线程，多个实例同时运行：每批用 `FOR UPDATE SKIP LOCKED` 锁定各 key 的第一条待发消息和它后面的消息，所以**同一 Topic、同一 key 的消息按写入顺序发送**，不同 key 分散到各实例。投递至少一次（崩溃时整批重发），消费端按 `eventId` 去重。失败按指数退避一直重试（1 秒起，上限 5 分钟），失败次数达到阈值（默认 10）即视为卡住并告警；某条失败时，同 key 后面的消息等它成功后再发。写入时的 trace 上下文存进消息头，投递时作为父级。已发送的记录保留 3 天。
- 所有业务表都有 `created_at`、`created_by`、`updated_at`、`updated_by`，由 MyBatis-Plus 自动填充。
- 例外（用户决定，2026-12-07）：行情时序表 `bar_1m`、`bar_agg`、`bar_1d` 不是业务记录，不带审计列，只有 K 线本身的字段。

| schema | 主要表 |
| --- | --- |
| account | `user_profile`、`user_preference`、`account_reset`、`outbox`、`audit_outbox`、`shedlock` |
| market | `bar_1m`（超表）、`bar_agg`（超表，Kafka Streams 产出的 5m / 15m / 1h）、`bar_1d`（`bar_1m` 的连续聚合）、`asset_meta`、`INT_LOCK`、`leader_epoch`、`shedlock` |
| order | `orders`、`order_fill`、`order_idempotency`、`submit_outbox`、`INT_LOCK`、`leader_epoch`、`outbox`、`audit_outbox`、`consumed_event`、`shedlock` |
| ledger | 写模型：`account_balance`、`balance_freeze`、`ledger_entry`、`reconcile_diff`；读模型：`position`、`pnl_daily`、`equity_snapshot`；`outbox`、`audit_outbox`、`consumed_event`、`shedlock` |
| strategy | `strategy_def`、`strategy_instance`、`signal`、`outbox`、`audit_outbox`、`consumed_event` |
| audit | `audit_log`（按月分区，只追加）、`audit_chain_seq`（`(partition, seq)` 唯一，只追加）、`audit_chain_head`、`audit_chain_anchor`（归档后的校验起点）、`audit_chain_check`、`consumed_event`、`audit_outbox`、`shedlock`（P6-T03） |

### 6.2 Kafka Topic

| Topic | Key | 分区 | 保留 | 生产者 | 消费者 |
| --- | --- | --- | --- | --- | --- |
| `md.trades` | symbol | 6 | 1 天 | market-data | market-data 推送、strategy |
| `md.quotes` | symbol | 6 | 1 天 | market-data | market-data 推送 |
| `md.orderbook` | symbol | 6 | 1 小时 | market-data | market-data 推送 |
| `md.bars.1m` | symbol | 6 | 7 天 | market-data | Kafka Streams、strategy、落库 |
| `md.bars.agg` | symbol | 6 | 7 天 | Kafka Streams | market-data 推送、落库 |
| `order.events` | userId | 6 | 7 天 | order | ledger、market-data 推送、strategy |
| `ledger.events` | userId | 6 | 7 天 | ledger | ledger 读模型、market-data 推送、account（补发后更新开户状态） |
| `strategy.signals` | strategyInstanceId | 6 | 3 天 | strategy | strategy 下单执行器 |
| `audit.events` | resourceType:resourceId | 6 | 30 天 | 全部服务 | audit-service |
| `*.DLT` | 同源 | 同源 | 14 天 | 重试失败 | 人工处理 |

- 分区数统一为 6，与消费 Kafka 的服务的最大副本数（设计值 6）一致。
- 所有事件用 Avro，Schema 在 `libs/events-schema`，Apicurio 中每个 Topic 设为 `BACKWARD` 兼容。
- 公共字段 `eventId`（UUID，消费端据此去重）、`eventType`（事件类型名）、`occurredAt`（**生产者创建事件的时间**，UTC，微秒精度；外部系统给出的业务时间放在事件自己的字段里，例如行情的 `time`）、`producer`（生产方应用名）；trace 上下文、`x-leader-epoch`、`x-backfill` 放消息头。
- 金额字段使用 Avro `decimal` 逻辑类型（precision 38，scale 18）。读回的值 scale 固定为 18，比较按数值，不按 `BigDecimal.equals`。
- 服务不自动注册 Schema，只由 `scripts/schema-register.sh` 注册（制品 `<topic>-value`）；`*.DLT` 沿用源 Topic 的 Schema。

行情事件（P3，字段参照 Alpaca 行情消息；除公共字段外）：

| 事件 | Topic | 字段 |
| --- | --- | --- |
| `MarketTrade` | `md.trades` | `symbol`、`time`（Alpaca 成交时间）、`price`、`size`、`tradeId`、`takerSide`（`BUY` / `SELL`，可空） |
| `MarketQuote` | `md.quotes` | `symbol`、`time`、`bidPrice`、`bidSize`、`askPrice`、`askSize` |
| `OrderBookSnapshot` | `md.orderbook` | `symbol`、`time`、`bids` / `asks`（`PriceLevel{price, size}` 列表，最优价在前） |
| `Bar` | `md.bars.1m`、`md.bars.agg` | `symbol`、`timeframe`（`M1` / `M5` / `M15` / `H1` / `D1`）、`startTime`（K 线开始时间，含）、`open`、`high`、`low`、`close`、`volume`、`vwap`（可空）、`tradeCount`（可空） |

账本事件（P4-T03，用户决定 2026-12-07：每个变化的余额一条事件）：

| 事件 | Topic | 字段 |
| --- | --- | --- |
| `BalanceChanged` | `ledger.events`（key = userId） | `userId`（PLATFORM 为 `"0"`）、`asset`、`available` / `frozen`（过账后的余额）、`availableDelta` / `frozenDelta`（本次变化，可为负）、`balanceVersion`（余额行的版本，每次变化加 1）、`txId`（同一笔过账的事件相同）、`entryType`（分录类型名）、`refType` / `refId`（可空） |

订单事件（P5-T04，用户决定 2026-12-07：一个 Topic 一个 Schema，用 `eventType` 区分）：

| 事件 | Topic | 字段 |
| --- | --- | --- |
| `OrderEvent` | `order.events`（key = userId） | `eventType`：`OrderAccepted` / `OrderRejected` / `OrderFilled`（部分或全部成交）/ `OrderCanceled` / `OrderExpired`；`orderId`、`clientOrderId`、`userId`、`symbol`、`side`、`type`、`tif`、`source`、`status`（事件后的订单状态）、`qty` / `notional` / `limitPrice`（可空）、`alpacaOrderId`（可空）、`filledQty`（事件后的累计成交量）、`avgFillPrice`（可空）、`fillQty` / `fillPrice`（只有 `OrderFilled` 有，本次成交）、`rejectReason`（只有 `OrderRejected` 有）、`idempotencyKey`（下单时的 Idempotency-Key，策略订单就是信号 ID；P7-T06 新增，可空，旧事件为 `null`） |

策略事件（P7-T09）：

| 事件 | Topic | 字段 |
| --- | --- | --- |
| `StrategySignal` | `strategy.signals`（key = 实例 ID） | `signalId`（确定性 UUID，下单的幂等键）、`instanceId`、`strategyType`、`userId`、`symbol`、`action`、`side` / `orderType` / `qty` / `notional` / `limitPrice`（可空）、`reason`、`triggeredAt` |

- 只有 Alpaca 报告或决定的变化发事件：`REJECTED_LOCAL`（冻结已在本地释放或从未发生）和 `UNKNOWN` 不发。事件经 Outbox 写入，与状态变化同一事务。

审计事件（P6-T01，字段即 5.9.2 的审计记录）：

| 事件 | Topic | 字段 |
| --- | --- | --- |
| `AuditEvent` | `audit.events`（key = `resourceType:resourceId`） | `service`（与 `producer` 相同）、`action`、`resourceType`、`resourceId`、`actorType`（`USER` / `ADMIN` / `SYSTEM`）、`actorId`、`result`（`SUCCESS` / `FAILURE` / `DENIED`）必填；`onBehalfOf`、`clientIp`、`userAgent`、`traceId`、`errorCode`、`before` / `after`（脱敏后的 JSON 字符串）、`reason` 可空 |

- 5.9.2 中的 `eventId`、`occurredAt` 就是公共字段；`occurredAt` 是操作发生、生产者创建事件的时间。枚举类字段（`actorType`、`result`）与订单事件一样用字符串，便于以后增加取值。

### 6.3 Redis Key

| Key | 类型 | 用途 | TTL |
| --- | --- | --- | --- |
| `md:last:{symbol}` | Hash | 最新成交价 `price`、时间 `time`；24 小时涨跌：`open24h`（24 小时前那一分钟 K 线的收盘价，历史不足 24 小时时取最早一根的开盘价）、`change24h`、`changePercent24h`（百分比，4 位小数） | 无 |
| `md:book:{symbol}:bids` / `:asks` | ZSet | 订单簿前 N 档（默认 20）：score = 价格（只用于排序），member = `价格:数量`（精确小数）；两边在一个 MULTI 里整体替换 | 无 |
| `md:bars:last-ts:{symbol}` | String | Leader 发出的最后一根分钟 K 线的开始时间（ISO-8601，只前进不后退），新 Leader 据此回填 | 无 |
| `md:asset:{symbol}` | String（JSON） | 资产精度规则的共享缓存（本地 Caffeine 之下一级） | 1 小时 |
| `md:assets` | Hash | 所有交易对的精度规则，field = 交易对，value = `AssetResponse` 的 JSON。market-data 每次资产同步后整体写入（在广播失效之前），并每 5 分钟（`market-data.assets.publish-interval`）由每个实例重写一次，删除已不存在的交易对；供 risk 等其他服务读取（P5-T01） | 无 |
| `md:assets:invalidate` | Pub/Sub | 精度规则变更后广播交易对，各实例清除本地缓存 | — |
| `gw:rl:{userId}` | 令牌桶（`:tokens`、`:timestamp` 两个 String） | 网关按用户限流，所有路由共用一个桶 | 自动 |
| `alpaca:rl:global` | Hash | Alpaca 全局令牌桶 | 自动 |
| `alpaca:rl:user:{userId}` | Hash | Alpaca 用户配额桶 | 自动 |
| `risk:cnt:{userId}:{minute}` | String | 下单频率计数 | 2 分钟 |
| `strategy:instances:{id}` | String | strategy 服务实例的租约（id 为启动时生成的随机 ID，值为进程号），每次重算时续约 | 15 秒 |
| `strategy:state:{instanceId}` | Hash | 策略状态快照：`owner`（持有的服务实例，只有它能写）、`lastBarStart`（已处理的最后一根 K 线的开始时间）、`state`（策略自己的 JSON）、`updatedAt`（P7-T05） | 7 天（每次写入延长） |
| `pf:summary:{userId}` | Hash | 持仓汇总缓存 | 10 秒 |
| `account:reset-lock:{userId}` | String | 重置 24 小时限制 | 24 小时 |
| `account:status:{userId}` | String | 重置进行中标记（`RESETTING`），order 据此拒单 | 重置结束删除 |
| `push:user:{userId}` | Pub/Sub | 用户私有通知：内容是完整的推送消息（`{"ch":"user:...","data":{...}}`），持有该用户连接的实例订阅这个频道并原样转发 | — |
| `push:ticket:{ticket}` | String | WebSocket 一次性票据，值为用户 ID；连接时 `GETDEL` | 30 秒 |

---

## 7. 接口设计

### 7.1 对外 REST（经 gateway，前缀 `/api`）

| 方法 | 路径 | 服务 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/me` | account | 当前用户（首次调用时开户） |
| PUT | `/api/me/preferences` | account | 语言、主题、涨跌颜色 |
| POST | `/api/me/reset` | account | 自助重置（24 小时一次） |
| GET | `/api/me/activity` | audit-service | 我的操作记录 |
| GET | `/api/assets` | market-data | 可交易资产与精度规则 |
| GET | `/api/market/{symbol}/bars?tf=1m&from&to` | market-data | 历史 K 线 |
| GET | `/api/market/{symbol}/snapshot` | market-data | 最新价 + 订单簿快照 |
| POST | `/api/ws-ticket` | market-data | 获取 WebSocket 一次性票据 |
| POST | `/api/orders` | order | 下单（需 `Idempotency-Key`） |
| DELETE | `/api/orders/{id}` | order | 撤单 |
| GET | `/api/orders?status&symbol&page` | order | 订单列表 |
| GET | `/api/orders/{id}` | order | 订单详情（含成交明细） |
| GET | `/api/balances` | ledger | 各资产可用 / 冻结 |
| GET | `/api/ledger/entries?asset&page` | ledger | 资金流水 |
| GET | `/api/portfolio` | ledger | 持仓、成本、浮动盈亏 |
| GET | `/api/portfolio/equity?range=7d` | ledger | 净值曲线（`1d` / `7d` / `30d`） |
| GET/POST/PUT/DELETE | `/api/strategies...` | strategy | 策略实例增删改、启停 |
| GET | `/api/strategies/types` | strategy | 三种策略类型及其参数 JSON Schema（P7-T04） |
| POST | `/api/strategies/{id}/start`、`/pause` | strategy | 启动 / 暂停（超过运行上限 409，P7-T04） |
| GET | `/api/strategies/{id}/signals?page&size` | strategy | 实例的信号记录（新的在前） |
| GET | `/api/admin/audit-logs` | audit-service | 审计查询 |
| POST | `/api/admin/audit-chain/check` | audit-service | 立即校验全部哈希链（P6-T03） |
| PUT | `/api/admin/configs/{dataId}` | account | 修改业务配置（必填原因） |
| POST | `/api/admin/users/{id}/funds` | ledger | 管理员补发资金（必填原因） |
| GET | `/api/admin/platform` | ledger | PLATFORM 资金池余额、已分配总额、对账状态 |
| POST | `/api/admin/portfolio/rebuild` | ledger | 从 `ledger_entry` 重建持仓与盈亏读模型（P7-T01） |
| POST | `/api/admin/reconcile/run` | ledger | 立即执行平台对账（P4-T08） |
| GET | `/api/admin/reconcile-diffs?status&page` | ledger | 对账差异列表（P4-T08，用户决定 2026-12-07） |
| POST | `/api/admin/reconcile-diffs/{id}/confirm` | ledger | 确认对账差异并调账（必填原因） |

约定：交易对在路径中写作 `BTC-USD`；金额、数量用字符串；错误响应为 RFC 9457 Problem Details，其中 `code` 是稳定的英文错误码（大写下划线，例如 `INSUFFICIENT_PLATFORM_FUNDS`），`title` / `detail` 只用英文；后端不做国际化，前端按 `code` 显示中英文文案（12.4）；API 版本化使用 Spring Framework 7 内置版本化（请求头 `API-Version`）。

- **分页（P4-T07，用户决定 2026-12-07）：** 列表接口用 `page`（从 1 开始，默认 1）和 `size`（默认 20，最大 100），越界返回 400 `VALIDATION_FAILED`；响应是 common-web 的 `PageResponse<T>`：`{items, page, size, total}`。
- **ledger 查询（P4-T07，用户决定 2026-12-07）：** `GET /api/balances` 返回本人各资产 `available` / `frozen`（未开户为空数组）。`GET /api/ledger/entries` 只返回本人 `AVAILABLE` / `FROZEN` 分录（不显示 `EXTERNAL` 对方分录），按 ID 倒序，`asset` 可选（不区分大小写），每条带 `txId`、`entryType`、`refType` / `refId`、`createdAt`。`GET /api/admin/platform`（admin）：每种资产 PLATFORM 的可用 / 冻结、`allocated`（除 PLATFORM 外所有账户 `available + frozen` 之和，即用户当前持有）、持有该资产的用户数；`provisionAmount`、`openingsLeft`（PLATFORM 可用 USD ÷ 开户金额，向下取整）；`reconcile`：`openDiffs`（`OPEN` 的差异数），`lastRunAt` / `lastResult` 在 P4-T08 记录对账运行后才有值，此前为 `null`。用户 ID 一律取自令牌。

### 7.2 内部接口（路径前缀 `/internal`，gateway 不路由）

| 调用方 → 被调方 | 方式 | 接口 |
| --- | --- | --- |
| order → risk | gRPC | `RiskService.Check` |
| order → ledger | REST | `POST /internal/freezes`、`DELETE /internal/freezes/{orderId}` |
| account → ledger | REST | `POST /internal/accounts/{userId}/provision`、`GET /internal/accounts/{userId}/balances`、`POST /internal/accounts/{userId}/reset` |
| account → order | REST | `POST /internal/users/{userId}/cancel-all`、`POST /internal/orders`（系统卖单） |
| account → strategy | REST | `POST /internal/users/{userId}/pause-all`（返回 `paused`，契约 `libs/strategy-api`，P7-T09） |
| strategy → order | REST | `POST /internal/orders`（`source = STRATEGY`，信号 ID 为幂等键，P7-T09）；`POST /internal/users/{userId}/orders/{orderId}/cancel`（撤销暂停实例的挂单，返回订单当前状态，P7-T08） |
| strategy → ledger | REST | `GET /internal/accounts/{userId}/balances`（卖出按可用余额截断，P7-T09） |
| strategy → market-data | REST | `GET /internal/market/{symbol}/bars?tf&from&to&limit`（接管后补读历史 K 线，P7-T05） |
| risk → ledger | REST | `GET /internal/portfolio/{userId}/summary`（R06 / R07，`pf:summary` 缓存缺失时，P7-T02） |

内部调用使用 Keycloak client_credentials 令牌 + mTLS，按 scope 授权。

- **实现（P4-T04）：** 每个服务的 `/internal/**` 要求 scope `internal.<服务名>`（common-web 默认规则，`crypto-trading.security.internal-scope` 可改）。授予：`svc-account` → `internal.ledger`、`internal.order`、`internal.strategy`；`svc-order` → `internal.ledger`；`svc-strategy` → `internal.order`（P7-T09 策略下单）、`internal.market-data`（P7-T05，读取历史 K 线）、`internal.ledger`（P7-T09，卖出按可用余额截断）；`svc-risk` → `internal.ledger`（P7-T02，读取持仓汇总）。服务客户端的令牌只带 `basic` 和这些 scope，没有 realm 角色，所以也调不了 `/api/admin/**`；用户令牌没有 internal scope。调用方用 common-web 的 `InternalHttpClients`（HTTP Interface + LoadBalancer，client_credentials 令牌自动获取、全服务共用、过期前 60 秒或收到 401 / 403 后重新获取）。
- gateway 在安全检查和路由之前对 `/internal` 及其下所有路径直接返回 404，即使 Nacos 里误加了路由也不会转发。
- `POST /internal/accounts/{userId}/provision` 总是返回 200：`fundingStatus`（`FUNDED` / `INSUFFICIENT_PLATFORM_FUNDS`）、`newlyFunded`（只有真正划拨的那次为 true）、用户各资产余额。资金不足时只建余额行、不划拨，之后可以再调。`POST /internal/freezes` 新建返回 201、重复返回 200；`DELETE /internal/freezes/{orderId}` 幂等返回 204。
- 重置相关（P6-T07）：ledger `GET /internal/accounts/{userId}/balances` 返回各资产余额；`POST /internal/accounts/{userId}/reset`（`resetId`）按重置 ID 幂等，有冻结余额时 409 `RESET_NOT_READY`，返回 `fundingStatus` 和新余额。order `POST /internal/orders` 接受 `source = RESET` / `STRATEGY`（P7-T09；策略订单以 `system:strategy` 代用户记审计，和用户订单一样经过重置拒单检查和用户令牌桶），一律 202 返回订单当前状态（`finished` 表示已终态），同一 `(userId, idempotencyKey)` 重复调用返回同一订单；`POST /internal/users/{userId}/cancel-all` 对可撤订单置 `CANCEL_REQUESTED` 并发撤单，返回仍未终态的订单数 `openOrders`。两者都以 `system:account-reset` 代用户记审计。

### 7.3 浏览器 WebSocket 协议（market-data）

```jsonc
// 客户端 → 服务端
{"op": "subscribe",   "channels": ["ticker:BTC/USD", "book:BTC/USD", "bars:BTC/USD:1m"]}
{"op": "unsubscribe", "channels": ["book:BTC/USD"]}
{"op": "ping"}

// 服务端 → 客户端
{"ch": "ticker:BTC/USD", "data": {"p": "97123.5", "chg24h": "1.2300", "ts": 1763600000000}}
{"ch": "book:BTC/USD",   "data": {"bids": [["97120","0.5"]], "asks": [["97125","0.3"]], "ts": 1763600000000}}
{"ch": "bars:BTC/USD:5m", "data": {"t": 1763599800000, "o": "97000", "h": "97200", "l": "96950", "c": "97123.5", "v": "12.5"}}
{"ch": "trades:BTC/USD", "data": [{"p": "97123.5", "s": "0.01", "side": "BUY", "ts": 1763600000000}]}
{"ch": "user:orders",    "data": {"orderId": "...", "status": "FILLED"}}       // 登录后自动订阅
{"ch": "user:balances",  "data": {"asset": "USD", "available": "512.3", "frozen": "0", "ts": 1763600000000}}  // 每次余额变化一条（P4-T05）
{"ch": "user:notice",    "data": {"type": "RESET_DONE"}}
{"op": "pong"}
{"op": "error", "code": "INVALID_CHANNEL", "channels": ["ticker:XYZ/USD"]}
```

连接时通过查询参数携带一次性票据（`POST /api/ws-ticket` 获取，30 秒有效），不把 JWT 放在 URL 中。

约定（P3-T08 实现时补充）：

- **票据：** `POST /api/ws-ticket` 返回 `{"ticket": "...", "expiresIn": 30}`；连接 `/ws?ticket=...`（经 gateway，gateway 对 `/ws` 不验 JWT、不限流）。票据未知、过期或已用过时 market-data 的握手返回 HTTP 401；经 gateway 时浏览器看不到 401（Spring Cloud Gateway 先完成与浏览器的握手，再连 market-data），表现为连接打开后立即以 1002 关闭，前端按"重新取票据再连"处理。连接属于票据绑定的用户，自动收到该用户的 `user:*` 频道，客户端不能订阅 / 退订 `user:*`。
- **频道：** `ticker:<symbol>`、`book:<symbol>`、`trades:<symbol>`（P3-T10 用户决定新增）、`bars:<symbol>:<tf>`，symbol 用 Alpaca 格式（`BTC/USD`），只能是 Nacos `market-data.subscriptions` 中的交易对；`tf` 为 `1m` / `5m` / `15m` / `1h`。`1d` 不推送（日 K 线是数据库里的连续聚合），前端用历史接口加载，当天的日 K 线由前端按实时数据更新。每个连接最多 50 个频道。
- **字段：** 金额、价格、数量都是去掉末尾零的十进制字符串；时间是毫秒时间戳。`ticker.chg24h` 是 24 小时涨跌**百分比**（4 位小数，与快照接口的 `changePercent24h` 相同），参考价未知时为 `null`；`ts` 是 Alpaca 成交时间。`book` 是前 20 档，最优价在前，`ts` 是 Alpaca 订单簿时间。`trades` 每 250ms 把这段时间内的全部成交作为一个列表发出（旧的在前，`side` 是主动方 `BUY` / `SELL`，Alpaca 没给时为 `null`），每批最多 50 笔（客户端读得慢时丢掉更早的）；各实例在内存里保留每个交易对最近 50 笔，订阅时先发这些（成交不落库，没有 REST 接口）。`bars.t` 是 K 线开始时间，当前周期的 K 线每次变化都会再推一次（同一 `t` 覆盖），不会推送比已推送的更早的 K 线。
- **订阅：** 订阅后立即收到该频道的最新值（如果有）。不合法的频道返回 `{"op":"error","code":"INVALID_CHANNEL","channels":[...]}`，超出数量返回 `TOO_MANY_CHANNELS`，无法解析的消息返回 `INVALID_MESSAGE`；合法的频道照常生效，成功不单独回复。
- **订单推送（P5-T09，用户决定 2026-12-08）：** market-data 的 `push/OrderPushListener` 与余额推送同样处理：所有实例共用消费组 `market-data-order-push` 读 `order.events`（从末尾开始，失败只记日志），按 userId 发布到 Redis `push:user:{userId}`。每个订单事件一条 `user:orders` 消息：`{"orderId":42,"symbol":"BTC/USD","side":"BUY","type":"LIMIT","eventType":"OrderFilled","status":"PARTIALLY_FILLED","filledQty":"0.001","avgFillPrice":"97000","fillQty":"0.001","fillPrice":"97000","rejectReason":null,"ts":...}`（`orderId` 是数字；`fill*` 只有 `OrderFilled` 有，`rejectReason` 只有 `OrderRejected` 有，其余为 `null`；`ts` 是 order 产生事件的时间）。本地拒绝（`REJECTED_LOCAL`）没有事件，前端从下单的响应中得知。前端把 `user:orders` 当列表型频道（每条一个变化）。
- **关闭码：** 实例停机时以 1001（going away）关闭，客户端应立即重连（重新取票据）；待发送的私有消息积压超过上限时以 1013 关闭，客户端重连后用 REST 重新加载状态。

## 8. 安全设计

### 8.1 Keycloak

| 项 | 配置 |
| --- | --- |
| Realm | `crypto-trading`，开放自助注册，不验证邮箱 |
| Client `web` | public client，授权码 + PKCE |
| Client `svc-*` | 每个需要调用内部接口的服务一个 confidential client，client_credentials |
| Client `grafana` | Grafana 单点登录，只允许 `admin` 角色 |
| Realm 角色 | `user`（注册默认）、`admin` |
| Client scope | `internal.ledger`、`internal.order`、`internal.strategy`，按需授予服务 client（授予关系见 7.2） |
| 服务 client 密钥 | `.env.local` 的 `KEYCLOAK_CLIENT_SECRET_SVC_*`：导入 realm 时替换占位符，同时由 `scripts/vault-init.sh` 写入 Vault `secret/crypto-trading/keycloak/<client>`，服务只从 Vault 读取 |
| 其他 | 访问令牌 5 分钟、刷新令牌 30 分钟；MFA（TOTP / Passkey）可选；登录失败锁定策略 |

realm 配置导出为 `deploy/keycloak/realm-crypto-trading.json`，启动时自动导入。

### 8.2 认证与授权

1. 浏览器通过 oidc-client-ts 完成授权码 + PKCE 登录。
2. gateway 校验 JWT，按用户限流，再把请求连同原 `Authorization` 头原样转发给后端服务。
3. 各服务作为 Resource Server **再次校验** JWT，自定义 `JwtAuthenticationConverter` 映射 Keycloak 角色。
4. 资源级授权：所有查询和操作以 JWT 的 `sub` 作为用户 ID，不接受请求参数中的 userId；`/api/admin/**` 要求 `admin` 角色。
5. 匿名可访问的只有平台端点：`/actuator/health/**`、`/actuator/info`、`/actuator/prometheus`（Prometheus 不带令牌抓取；K8s 中由 NetworkPolicy 限制访问来源）和 `/v3/api-docs/**`；`/internal/**` 在 P4 之前全部拒绝，P4-T04 起只对带 `internal.<服务名>` scope 的服务账号开放。

### 8.3 平台 Alpaca Key 保护

- 平台 Key 存放在 Vault KV（`secret/crypto-trading/alpaca`），通过 Spring Cloud Vault 注入，只有 order、market-data、ledger 的 Vault 策略可读。
- Key 只在内存中使用，日志中不出现。
- **live 保护：** `AlpacaProperties` 启动时校验所有地址必须是 paper / data 域名，否则启动失败。

### 8.4 网络

- K8s NetworkPolicy 默认拒绝，只放行必要的服务间访问；只有 order、market-data、ledger 允许出站访问 Alpaca。
- 服务间 mTLS（SSL Bundles），证书由 cert-manager 签发。
- **实现（P9-T11，用户决定 2026-12-13）：** 只在 Kubernetes 中打开（环境文件 `deploy/helm/values-<env>.yaml` 的顶层开关 `networkPolicy`、`mtls`），Compose 和 `bootRun` 仍是明文 HTTP。
  - 网络隔离只管 `ct-app`：`deploy/helm/app-namespace` 默认拒绝全部进出、放行 DNS；每个应用的 NetworkPolicy 由库 Chart 按应用 Chart 的 `networkPolicy`（`from`、`fromNamespaces`、`internet`）生成。入站：7.2 的调用方和 gateway（用户 API）、Envoy Gateway（gateway、web）、`ct-obs` 的 Prometheus（指标端口）；出站：`ct-app` 内的其他应用（由对方的入站决定）、`ct-infra` 的中间件端口、OTel Collector，`internet: true` 的 order、market-data、ledger 可以访问外网 443（不含私有网段）。`ct-infra`、`ct-obs` 不变。
  - mTLS 覆盖服务之间的全部流量，每个服务一个 HTTPS 端口：`ct-app` 自己的内部 CA（与入口证书的 CA 分开）为每个服务签发 `<服务>-tls`（服务端 + 客户端用途，Service 的 DNS 名）；服务端口 `client-auth: want`，`/internal/**` 在令牌 scope 之外还要求内部 CA 签发的客户端证书（common-web）；risk 的 gRPC `Check` 没有令牌，所以客户端证书是必须的。gateway 只作客户端（Envoy 到 gateway 仍是明文，属于入口）。调用方只认内部 CA、不校验主机名（经 Nacos 拿到的是 Pod IP），授权仍由令牌 scope 决定。探针、Prometheus 走 HTTPS 不带客户端证书。
  - 证书 90 天、到期前 15 天续期，续期时换新私钥；服务不重启：Spring Boot 重新加载 PEM 证书包（`reload-on-update`），Tomcat 自己换证书，客户端和 gRPC 用的 `InternalTls` 在下一次握手时用新证书。

---

## 9. 可观测性与统一可视化

### 9.1 统一可视化平台：Grafana

所有服务和基础设施统一在 **Grafana** 中查看，作为唯一的运维入口。Grafana 通过 Keycloak 单点登录，**仅 `admin` 角色可访问**。

```mermaid
flowchart LR
    subgraph Svc[每个服务]
        MM[Micrometer 指标]
        OT[OTel Trace]
        LG[JSON 日志]
    end
    MM -- /actuator/prometheus --> PROM[Prometheus]
    OT -- OTLP --> COL[OTel Collector] --> TEMPO[Tempo]
    LG -- stdout --> ALLOY[Alloy] --> LOKI[Loki]
    NODE[node-exporter / kube-state-metrics / cAdvisor] --> PROM
    EXP[Kafka / PG / Redis exporter] --> PROM
    PROM & TEMPO & LOKI --> G[Grafana]
    AUDDB[(audit_log)] -- PostgreSQL 数据源（只读账号） --> G
```

**大盘清单（JSON 存放在 `deploy/grafana/dashboards/`，启动时自动导入）：** 大盘 JSON 属于代码，标题、面板名一律用英文（下表"英文标题"列）；告警规则文件同样只用英文。

| 大盘 | 英文标题 | 主要面板 |
| --- | --- | --- |
| 总览 | Overview | 各服务请求量（QPS）、错误率、P50 / P99 延迟；今日下单数、成交笔数、成交额；注册用户数、在线用户数、WebSocket 连接数；当前告警 |
| 交易 | Trading | 下单数 / 成交笔数 / 成交额（按交易对、类型、来源：手动 / 策略 / 重置）；订单状态分布；拒单原因 Top；下单延迟；UNKNOWN 订单数；Alpaca 调用耗时；全局与用户令牌桶命中；策略信号数（按类型、动作）、按来源的订单数、各服务实例运行的策略实例数（P7-T11） |
| 平台资金 | Platform Funds | PLATFORM 资金池余额、已分配总额、可再开户数；开户结果；对账运行与差异；不变式巡检结果；手续费估算与实际差额（P5）；重置次数（P6）（v0 见 P4-T10） |
| 行情 | Market Data | 各交易对消息速率；端到端延迟；Leader 所在实例与切换记录（含回填 K 线数）；行情连接重连；订单簿校验失败；浏览器推送连接数；推送合并比例（P8-T06） |
| 服务实例 | Service Instances | 按服务和 Pod：CPU、内存、JVM 堆 / 非堆、GC、线程数（含虚拟线程）、连接池使用率、启动时间、重启次数 |
| 弹性伸缩 | Autoscaling | 每个服务当前副本数、目标副本数、触发扩容的指标值与阈值 |
| 服务器 / 集群 | Nodes & Cluster | 节点 CPU、内存、磁盘、网络；Pod 状态；未调度 Pod |
| 中间件 | Middleware | Kafka（吞吐、消费积压）、PostgreSQL（连接、慢查询）、Redis（命中率、内存）、Nacos、Keycloak |
| 审计 | Audit | 审计事件数（按动作、结果）；最近的失败 / 拒绝操作；管理员操作列表；各分区哈希链校验状态；Keycloak 注册与登录失败趋势（v0 见 P6-T10：PostgreSQL 只读数据源 `grafana_audit`，只能读 `audit` schema 的元数据，读不到前后快照；Keycloak 部分在 P8） |

从任一面板可以通过 Exemplar 跳转到 Trace，再从 Trace 跳转到日志。

### 9.2 服务接入方式（自动、统一）

每个服务只依赖 `libs/common-observability`，无需额外配置即出现在全部大盘中：

- 统一引入 Actuator、Micrometer Prometheus、OpenTelemetry；统一公共标签 `application`、`instance`、`namespace`；直方图分桶；开启 Exemplar。
- 统一 ECS JSON 日志格式与 MDC 字段。日志采集：k3d 阶段由 Alloy 采集 Pod 标准输出；本地开发时服务在 IDE 中运行，标准输出无法采集，因此 `dev` profile 下额外把日志写到 `./logs/<服务名>.json`，由 Alloy 采集该目录。
- Helm 库 Chart 为每个服务自动生成 `ServiceMonitor`；Compose 阶段各服务端口固定，Prometheus 使用配置文件（`file_sd`）列出各服务地址，新增服务时加一行。
- 业务指标通过 `TradeMetrics` 等门面类上报，指标名和标签集中定义。

### 9.3 关键指标

| 指标 | 类型 | 标签 | 说明 |
| --- | --- | --- | --- |
| `http_server_requests_seconds` | Histogram | application, uri, method, status | 请求量与延迟 |
| `grpc_server_processing_duration_seconds` | Histogram | method, status | gRPC 请求量与延迟（Spring Boot 4.1 的 gRPC 观测实际导出 `grpc_server_seconds`，标签 `rpc_service`、`rpc_method`、`grpc_status_code`，P5-T01） |
| `trade_orders_total` | Counter | symbol, side, type, source | 下单数（订单创建时计数，之后被拒的也算） |
| `trade_fills_total` | Counter | symbol, side, type, source | 成交笔数（每条新成交计一次，含恢复补记的差额成交；事务提交后才计数）。**标签与 `trade_orders_total` 一致（用户决定，2026-12-08，P5-T11）** |
| `trade_volume_usd_total` | Counter | symbol, side, type, source | 成交额（数量 × 成交价）。只统计以 USD 计价的交易对，其他交易对不计（P5-T11） |
| `trade_order_rejected_total` | Counter | reason | 拒单数（本地拒绝的 `rejectReason` 与 Alpaca 拒单 `ALPACA_<状态码>`） |
| `order_submit_latency_seconds` | Histogram | type | SUBMITTING → ACCEPTED（下单调用耗时，只统计被受理的；POST 成功就记录，不管是提交方还是 Leader 的成交回报先写入 `ACCEPTED`，P5-T11） |
| `order_unknown_current` | Gauge | — | 当前 UNKNOWN 订单数（每个实例每 15 秒从数据库读取，取 `max`） |
| `order_status_current` | Gauge | status | 各状态的订单数，与 `order_unknown_current` 同时从数据库读取（每 15 秒，没有订单的状态为 0），取 `max`。**用户决定，2026-12-08（P5-T11）** |
| `order_cancel_total` | Counter | result | 撤单结果：`requested`、`resent`（轮询补发）、`not_cancelable_at_alpaca`、`alpaca_failed`、`no_token`、`resend_no_token`（P5-T08） |
| `order_recovery_total` | Counter | job, result | 恢复任务的处理结果：`job` 为 `unknown` / `poll` / `stuck_new`，`result` 如 `found_applied`、`resubmitted`、`query_failed`、`no_token`、`not_found`、`rejected`（P5-T07） |
| `order_trade_updates_total` | Counter | event, outcome | Leader 收到的成交回报，按 Alpaca 事件类型和处理结果（`applied` / `stale` / `ignored` / `foreign` / `unknown_order` / `failed`）计数（P5-T06） |
| `alpaca_ratelimit_rejected_total` | Counter | bucket, priority | 令牌桶拒绝次数 |
| `alpaca_http_requests_seconds` | Histogram | endpoint, status | Alpaca 调用耗时（common-observability 打开了百分位直方图，P5-T11） |
| `platform_funds_available` | Gauge | asset | PLATFORM 资金池余额 |
| `platform_funds_allocated` | Gauge | asset | 用户持有的总额（除 PLATFORM 外所有账户的 `available + frozen`，P4-T10） |
| `platform_openings_left` | Gauge | — | 资金池可用 USD 按当前开户金额还能开户的人数（P4-T10） |
| `ledger_reconcile_diff_current` | Gauge | — | 未处理的对账差异数 |
| `ledger_reconcile_runs_total` | Counter | result | 对账运行次数：`ok` / `diff` / `failed`（P4-T08） |
| `ledger_invariant_violations` | Gauge | invariant | 最近一次巡检中违反不变式 1 / 2 / 3 的行数（P4-T08） |
| `ledger_invariant_checks_total` | Counter | result | 不变式巡检次数：`ok` / `violated` / `failed`（P4-T08） |
| `account_users_registered` | Gauge | — | 注册用户数（account 的用户档案数，每个实例每分钟从数据库读取，取 `max`；"总览"大盘，P8-T06） |
| `account_provision_total` | Counter | result | 开户结果：`funded`（本次划拨）、`insufficient_platform_funds`（首次确认资金不足）、`error`（ledger 调用失败，下次重试） |
| `outbox_sent_total` / `outbox_send_failed_total` | Counter | topic, table | Outbox 送达条数 / 失败的投递次数（各实例分别计数；`table` 为 `outbox` 或 `audit_outbox`，P6-T02） |
| `outbox_pending_current` / `outbox_stuck_current` | Gauge | table | 待发消息数 / 失败次数达到阈值的待发消息数（读自服务自己的 `outbox` / `audit_outbox` 表，各实例数值相同，取 max） |
| `outbox_oldest_pending_seconds` | Gauge | table | 最早一条待发消息的等待时间 |
| `md_e2e_latency_seconds` | Histogram | symbol, channel | 行情端到端延迟：Alpaca 时间戳 → 推送交给浏览器连接；channel 为 `ticker` / `book`（K 线的时间是开始时间，不计） |
| `md_ws_reconnect_total` | Counter | stream, reason | 行情连接重连次数 |
| `md_messages_total` | Counter | symbol, type | Leader 发出的行情消息数（trade / quote / bar / orderbook），"各交易对消息速率"取自它 |
| `md_backfill_bars_total` | Counter | symbol | 新 Leader 回填的分钟 K 线数 |
| `md_orderbook_check_failed_total` / `md_orderbook_rebuild_total` | Counter | symbol（rebuild 另有 reason） | 订单簿校验失败次数 / 重建次数 |
| `leader_change_total` | Counter | role | 本实例当选 Leader 的次数，各实例求和即 Leader 切换次数（market-data / order） |
| `leader_active` / `leader_epoch` | Gauge | role | 本实例是否为 Leader（1 / 0，配合公共标签 `instance` 看 Leader 在哪个实例）；当前任期的 epoch |
| `push_ws_connections_current` | Gauge | instance | 浏览器 WebSocket 连接数 |
| `push_ws_users_current` | Gauge | instance | 本实例有浏览器连接的不同用户数，各实例求和即在线用户数（同一用户连到两个实例会算两次；P8-T06） |
| `md_push_offered_total` / `md_push_sent_total` | Counter | kind | 交给浏览器连接的行情消息数 / 实际发出的条数（`ticker` / `bars` / `book` / `trades`），推送合并比例 = 1 − 发出 / 交给（P8-T06） |
| `strategy_signals_total` | Counter | strategy_type, action | 信号数 |
| `audit_events_total` | Counter | service, action, result | 审计事件数 |
| `audit_chain_broken` | Gauge | partition | 哈希链校验失败（0 / 1） |

标签中禁止出现 userId、orderId 等高基数值。

### 9.4 告警（Grafana Alerting，规则以文件存放在仓库）

| 告警 | 条件 |
| --- | --- |
| 行情中断 | Leader 发出的行情消息（`md_messages_total`：成交、报价、订单簿、K 线）2 分钟内为 0（只看成交会在冷门时段误报，P8-T08 用户决定） |
| 行情延迟 | 端到端延迟 P99 > 2 秒持续 5 分钟 |
| 订单卡住 | `order_unknown_current > 0` 持续 5 分钟 |
| 对账差异 | `ledger_reconcile_diff_current > 0` |
| 不变式被破坏 | `max(ledger_invariant_violations) > 0` |
| Outbox 卡住 | 任一服务 `outbox_stuck_current > 0` |
| 资金池不足 | `platform_funds_available{asset="USD"} < 10 × 开户金额` |
| 开户资金不足 | `increase(account_provision_total{result="insufficient_platform_funds"}[5m]) > 0`（design 5.1.1 第 4 步） |
| 消费积压 | 任一消费组 lag > 10000 持续 5 分钟 |
| 下单 SLO | 下单接口成功率 99.5%（30 天窗口），燃烧率告警 |
| 审计链断裂 | `audit_chain_broken == 1` |
| 扩容到上限 | 任一服务副本数达到最大值持续 10 分钟 |

### 9.5 链路与日志

- Trace 上下文通过 HTTP 头、gRPC metadata、Kafka 消息头传播，Tempo 中能看到"行情 → 信号 → 风控 → 冻结 → 下单 → 回报 → 入账"的完整链路。
- OTel Collector 尾部采样：错误和慢请求（> 1 秒）全采，其余 10%。
- 日志固定字段：`trace.id`、`span.id`、`service.name`、`user.id`、`order.id`（有则带）。

---

## 10. 部署架构

主环境是本地一台 16GB 内存的机器；资源不够时使用一台 64GB 内存的 EC2 作为备用环境（10.6）。两者都使用 k3d，脚本和 Helm Chart 相同。

### 10.1 内存预算（本地 16GB）

16GB 机器无法同时运行全部组件，按"**分阶段启动 + 低内存配置**"运行。以下为估算值，已按 P0 实测修正（2026-11-24），P3 加入 Kafka UI（2026-12-06），P8-T01 补测完整可观测性（2026-12-10），详见 `docs/verification/memory.md`，后续阶段继续复测：

| 组件 | 配置 | 估算内存 | P0 实测（进程实际占用） |
| --- | --- | --- | --- |
| PostgreSQL（含 TimescaleDB） | `shared_buffers=128MB` | 0.4 GB | 16 MiB（空库，接入服务后会上涨） |
| Redis | `maxmemory 128mb` | 0.15 GB | 14 MiB（空库） |
| Kafka（单节点 KRaft） | 堆 512MB | 0.8 GB | P3 实测 428 MiB（还没有消息） |
| Apicurio Registry | 堆 256MB，存储用 PostgreSQL；控制台为单独的 nginx 容器 | 0.4 GB | P3 实测 289 MiB + 控制台 13 MiB |
| Kafka UI（kafbat） | 堆 192MB；内存不够时先关闭（Q10） | **0.35 GB**（P3 新增） | P3 实测 334 MiB |
| Nacos（单机模式） | 堆 384MB，限制非堆与 malloc arena | **0.75 GB**（原估 0.6 GB） | 712 MiB，运行中缓慢上涨 |
| Keycloak（开发模式） | 堆 384MB | 0.6 GB | — |
| Vault（dev 模式） | — | 0.1 GB | 8 MiB |
| 可观测性（Prometheus、Grafana、Loki、Tempo、Alloy、Collector，均单实例、短保留期） | Prometheus 保留 2 天，Loki 48 小时，Tempo 24 小时 | 1.3 GB | P8-T01 实测 6 个合计 726 MiB：Grafana 254、Tempo 173、Prometheus 89、Loki 89、Alloy 62、Collector 59 MiB（合成数据，服务接入链路后复测） |
| 8 个 Java 服务（每个 1 副本） | 堆 192–256MB，`-XX:+UseSerialGC`，虚拟线程 | 约 3.2 GB | 示例服务 hello RSS 234 MiB |
| alpaca-mock | 堆 128MB | 0.25 GB | — |
| 合计（中间件 + 服务） | | 约 8.3 GB | |
| 操作系统、IDE、浏览器 | | 约 5–6 GB | |

**测量口径：** 容器内存以 cgroup `memory.stat` 的 `anon`（进程自己申请的内存）为准；`docker stats` 还包含可回收的页缓存，会偏高（P0 中 Vault 读数 135 MiB，实际只有 8 MiB）。Java 服务在宿主机运行时看进程 RSS。

### 10.2 本地运行模式

| 模式 | 用途 | 运行内容 |
| --- | --- | --- |
| A：IDE 开发 | P0–P8 日常开发 | Compose 按需启动中间件（profile 见下）；Java 服务在 IDE 中只启动正在开发和直接依赖的 2–4 个 |
| B：Compose 全量 | 联调、E2E | 全部中间件 + 全部服务各 1 副本；关闭 IDE 后运行。**P9-T01 之前服务还没有镜像：中间件和 alpaca-mock 在 Compose 中，服务用 `scripts/e2e-stack.sh` 以 jar 进程运行（用户决定，2026-12-10，P8-T11）** |
| C：k3d | P9 云原生与扩缩容 | **停止 Compose 后**运行；k3d 内放全部组件；可观测性只保留 Prometheus + Grafana + Loki（Tempo 按需开启） |

Compose profile：

| Profile | 组件 |
| --- | --- |
| `core` | PostgreSQL、Redis、Nacos、Keycloak、Vault |
| `mq` | Kafka、Apicurio、Kafka UI |
| `obs` | OTel Collector、Prometheus、Grafana、Tempo、Loki、Alloy |
| `obs-extra` | PostgreSQL、Redis、Kafka 的 exporter（需要 `core`、`mq`、`obs`；内存紧张时可不启动） |
| `mock` | alpaca-mock |

### 10.3 K8s（k3d）

| 命名空间 | 内容 |
| --- | --- |
| `ct-infra` | CloudNativePG（单实例）、Strimzi Kafka（单节点）、Redis、Nacos、Keycloak、Vault、Apicurio |
| `ct-app` | 全部业务服务、web |
| `ct-obs` | Prometheus、Grafana、Loki、Alloy、OTel Collector（Tempo 按需）；kube-state-metrics、node-exporter，以及中间件大盘用的 PostgreSQL、Redis、Kafka exporter（同 Compose `obs-extra`，P9-T07） |
| `argocd` | Argo CD、Argo Rollouts |
| `keda` | KEDA |

- `ct-infra` 的两处版本与 Compose 不同（用户决定，2026-12-10，P9-T03）：PostgreSQL 用自建镜像（CNPG 官方 PostgreSQL 18 镜像 + Timescale 官方完整版 TimescaleDB，`deploy/postgres/Dockerfile`），因为 CNPG 的 `timescaledb-oss` 扩展镜像没有连续聚合；Kafka 用 Strimzi 1.3.1 支持的 4.3.2（Compose 和测试仍是 4.4.0，客户端兼容），Strimzi 支持 4.4 的正式版发布后再升级。
- 每个服务一个 Helm Chart，共用一个库 Chart；Argo CD 采用 App of Apps 从 GitOps 仓库同步。
- 镜像仓库：GitHub Container Registry（GHCR）。GitHub Actions 在 main 分支构建通过后用 Jib 推送镜像（标签为提交 SHA），再更新 GitOps 仓库中的镜像标签；k3d 通过只读令牌拉取。
- k3d 单节点，不需要节点自动扩容。
- 所有服务：readiness / liveness 探针、`preStop` 等待 + 优雅停机；副本数 ≥ 2 时自动加 PodDisruptionBudget。
- order 使用 Argo Rollouts 金丝雀发布（50% → 100%），以 `order_unknown_current` 和 5xx 比例作自动分析指标。
  - 按副本数分流（P9-T10）：调用方经 Nacos（或 k8s-native 的 Service）在全部实例间负载均衡，不经过 Envoy，没有可用的流量路由，50% 就是一半副本运行新版本（本地 1 个金丝雀 + 1 个旧版）。
  - 分析规则（用户决定，2026-12-12，P9-T10）：50% 后每分钟检查一次、共 5 次：新版本 Pod 的 HTTP 5xx 比例 ≤ 1%（不含 Actuator；没有请求算 0），且 `order_unknown_current` = 0。任一次不满足立即中止、回到旧版本；全部通过推进到 100%。
  - KEDA 照常扩缩容（ScaledObject 指向 Rollout），金丝雀比例按副本数同步。
- 入口：Envoy Gateway（Gateway API），cert-manager 签发证书（自签名 CA）。全部走同一个来源 `https://localhost:8443`（用户决定，2026-12-10，P9-T06）：前端 `/`，API、WebSocket、Swagger UI 经 gateway，Keycloak `/auth`（令牌 issuer `https://localhost:8443/auth/realms/crypto-trading`），Argo CD `/argocd`，Grafana `/grafana`（P9-T07）。

### 10.4 自动扩缩容

**所有后台服务**都配置 HPA，在 k3d 中生效（Compose 不支持自动扩缩容）：

- **资源指标：** metrics-server 的 CPU，作为兜底，按每个 Pod 的绝对值（700m，即 1 核限额的 70%）而不是 requests 的百分比（用户决定，2026-12-12，P9-T09：requests 只有 100m，服务空闲就有 10–114m）。内存不作扩容指标（用户决定，2026-12-12，P9-T09）：JVM 堆按 `MaxRAMPercentage` 预留、GC 后也不归还，Spring 服务空闲时内存就在 requests 的 70%–105%，按内存扩容会一直停在最大副本、且缩不回来；内存只用 requests / limits 约束。
- **流量指标：** KEDA 从 Prometheus 读取请求速率、WebSocket 连接数，或直接读取 Kafka 消费积压。
- 任一指标超过阈值即扩容（取各指标计算结果的最大值）。

本地受 16GB 内存限制，副本范围按"本地值"配置（`values-local.yaml`），流量阈值取下表的 0.1 倍（`autoscalingThresholdFactor`，用户决定，2026-12-12，P9-T09：一台机器经网关的每用户限流只能产生每个服务约 30 QPS），目的是**验证扩缩容机制**；需要按"设计值"验证时到备用 EC2 上运行（`values-ec2.yaml`，见 10.6）。

| 服务 | 本地副本 | 设计副本 | 扩容指标（每副本阈值） | 说明 |
| --- | --- | --- | --- | --- |
| gateway | 1–3 | 2–10 | 请求速率 > 300 QPS；CPU > 700m | 无状态 |
| account | 1–2 | 2–6 | 请求速率 > 100 QPS；CPU > 700m | 无状态（重置 Saga 状态在数据库） |
| market-data | 1–3 | 2–6 | 浏览器 WebSocket 连接 > 2000；CPU > 700m | 只有 Leader 接入行情；扩容提升推送与查询能力；Kafka Streams 任务随实例重新分配 |
| order | 1–3 | 2–6 | 请求速率 > 100 QPS；CPU > 700m | 只有 Leader 持有成交回报连接；扩容提升下单与查询能力 |
| risk | 1–3 | 2–8 | gRPC 请求速率 > 500 QPS；CPU > 700m | 无状态 |
| ledger | 1–3 | 2–6 | `order.events` 消费积压 > 1000；请求速率 > 200 QPS | 消费类副本数 ≤ 分区数（6） |
| strategy | 1–3 | 2–6 | 运行中策略实例 > 200；CPU > 700m | 扩缩容触发策略实例按 HRW 迁移，接管方从快照恢复 |
| audit-service | 1–2 | 1–6 | `audit.events` 消费积压 > 500 | 每分区一条哈希链，副本数 ≤ 分区数（6） |

**扩缩容行为：**

- 扩容：稳定窗口 0 秒，每 30 秒最多翻倍。
- 缩容：稳定窗口 5 分钟，每分钟最多减少 1 个副本，避免抖动和频繁触发策略实例迁移。
- 每个服务设置 CPU / 内存 requests 与 limits；JVM `-XX:MaxRAMPercentage=50`，Spring 服务限额 768 MiB（堆 384 MiB，堆外 160–250 MiB），gateway 1280 MiB、market-data 1 GiB（所有请求、WebSocket 经过它们，Netty 直接内存在堆外）（用户决定，2026-12-12，P9-T09：原来的 75% + 640 MiB 在压测中被 OOMKilled）。
- 每个副本有自己的数据库连接池：k3d 中每个副本最多 5 个、空闲 1 个，扩容到最大副本时 PostgreSQL 的连接和内存仍在限额内（P9-T09，原来每个副本 10 个空闲连接让 PostgreSQL OOMKilled）。
- 缩容时调用方不能再用停止中的副本：服务停机时先从 Nacos 注销、等 10 秒再停止接收请求，调用方的实例缓存 5 秒（P9-T09）。
- 新副本 readiness 通过后才接收流量。不使用 JDK 25 AOT 缓存：生成缓存需要连着中间件做一次训练运行，Jib 无法支持，而服务启动只需两三秒，收益不抵成本（用户决定，2026-12-10，P9-T01；实测见 `docs/verification/compatibility.md` P9-T01）。
- Leader 故障切换测试时，临时把 market-data、order 的最小副本设为 2。
- 压测（Gatling，小规模）时在"弹性伸缩"大盘观察扩容与缩容，作为 P9 验收项。
- 实现（P9-T09）：每个服务的 KEDA ScaledObject 由库 Chart 按应用 Chart 的 `autoscaling.triggers` 生成（cpu / prometheus / kafka 三种），HPA 名 `keda-hpa-<服务>`；压测在 `perf/`，记录在 `docs/verification/perf/`。

### 10.5 零停机要点

| 组件 | 滚动升级时的保障 |
| --- | --- |
| market-data | 旧 Leader 优雅停机时主动释放锁 → 新实例当选并回填缺口；浏览器连接断开后前端自动重连 |
| order | 旧 Leader 释放锁 → 新 Leader 建立成交回报连接；未完结订单轮询兜底 |
| strategy | 状态快照 + 重放 |
| 数据库变更 | Flyway 只做向后兼容变更（先加后删，分两次发布） |
| Avro Schema | BACKWARD 兼容，消费者先升级 |

单副本服务滚动升级时使用 `maxSurge: 1, maxUnavailable: 0`，先起新副本再停旧副本。

### 10.6 备用环境：64GB EC2

日常开发、联调和 k3d 实验都以本地 16GB 机器为主（10.1–10.4）。EC2 只在**本地资源不够时**使用，典型场景：

- 需要按"设计副本"验证自动扩缩容（10.4 表中的设计值）；
- 较大规模的 Gatling 压测；
- 需要同时打开全部可观测性组件（含 Tempo）做完整链路排查；
- P0 实测发现本地内存不足以跑某个模式。

| 项 | 做法 |
| --- | --- |
| 实例 | 一台 16 vCPU / 64 GiB 的 EC2（用户决定，2026-12-13，P9-T13；推荐 `m7g.4xlarge`，arm64），手动在 AWS 控制台创建；要求见 `docs/operations/ec2.md` |
| 初始化 | 仓库提供 `deploy/ec2/bootstrap.sh`：安装 Docker、k3d、kubectl、Helm，克隆仓库（另装压测用的 JDK、调整 inotify 上限、生成 EC2 自己的 `.env.local`） |
| K8s | k3d，与本地相同的创建脚本和 Helm Chart；只多一个环境配置 `values-ec2.yaml`（副本数取设计值、可观测性组件全开、保留期更长） |
| 访问 | 不暴露公网：安全组只开放 SSH（限制为使用者的 IP）；前端、Grafana、Keycloak、Nacos、Argo CD 等通过 SSH 端口转发在本地浏览器访问，证书使用自签名 |
| 部署 | 与本地相同：Argo CD 从 GitOps 仓库同步；镜像由 GitHub Actions 用 Jib 构建并推送到 GitHub Container Registry（GHCR），本地和 EC2 上的 k3d 用同一地址拉取 |
| Keycloak 回调 | realm 中 `web` client 的回调地址同时登记本地地址和 SSH 转发地址（同为 `localhost` 端口，无需额外配置） |

**注意：** 平台只有一个 Alpaca 账户，行情和成交回报连接都只能有一条（假设 A1、A2）。**同一时间只能有一个环境连接真实 Alpaca**，另一个环境必须使用 alpaca-mock。环境切换时先停掉原环境的 market-data 和 order。k3d 环境（本地和 EC2）默认连集群里的 alpaca-mock，按环境的开关（GitOps `envs/<env>.yaml` 的 `alpacaTarget: paper`，用户决定，2026-12-13，P9-T14）改连真实模拟盘；目标只在新建的集群上切换（账本和订单属于连过的账户）。切换步骤见 `docs/operations/ec2.md` 第 6 节。

SSH 端口转发（P9-T13 由 `scripts/ec2-tunnel.sh <EC2 地址>` 执行）：

```bash
# 8443：Envoy Gateway（前端、API、Keycloak /auth、Argo CD /argocd、Grafana /grafana；P9-T06）
#       EC2 上 k3d 同样把宿主机 127.0.0.1:8443 映射到入口，转发到本机 8443 后地址与本地完全相同
# 8849：Nacos 控制台（运维；Nacos 3 的控制台与 8848 API 分开），脚本在 EC2 上运行 kubectl port-forward
ssh -tt \
  -L 127.0.0.1:8443:127.0.0.1:8443 \
  -L 127.0.0.1:8849:127.0.0.1:8849 \
  ubuntu@<EC2 地址> \
  "bash -lc 'while true; do kubectl -n ct-infra port-forward --address 127.0.0.1 svc/nacos 8849:8849; sleep 2; done'"
```

---

## 11. 工程结构

```text
crypto-trading/
├── README.md                            # 项目介绍、文档索引、快速开始
├── .editorconfig                        # UTF-8、LF；Java 4 空格，前端 2 空格
├── .run/                                # 共享的 IntelliJ 运行配置（随代码提交）
├── http/                                # IntelliJ HTTP Client 请求文件
├── scripts/                             # doctor.sh、dev.sh
├── settings.gradle
├── build.gradle
├── gradle.properties
├── gradle/
│   ├── libs.versions.toml
│   └── wrapper/
├── build-logic/                         # 包含构建：Groovy 约定插件
│   └── src/main/groovy/
│       ├── crypto-trading.java-conventions.gradle
│       ├── crypto-trading.spring-service.gradle
│       └── crypto-trading.test-conventions.gradle
├── platform/                            # java-platform：Boot / Cloud / SCA / MyBatis-Plus BOM
├── libs/
│   ├── common-core/                     # 错误码、业务异常基类、BigDecimal / Money 工具（纯 Java）
│   ├── common-web/                      # Problem Details 异常处理、Jackson、API 版本化、安全配置
│   ├── architecture-rules/              # ArchUnit 规则（11.2），自动加入各模块的测试依赖
│   ├── common-mybatis/                  # MyBatis-Plus 插件、自动填充、Outbox / 幂等表支持
│   ├── common-kafka/                    # Avro Serde、消费幂等、DLT 配置
│   ├── common-audit/                    # @Audited 注解、切面、audit_outbox 投递
│   ├── common-observability/            # 指标、链路、日志统一配置与业务指标门面
│   ├── common-leader/                   # Leader 选举 + Fencing epoch（market-data、order 共用）
│   ├── events-schema/                   # *.avsc + Avro 代码生成
│   ├── risk-proto/                      # *.proto + gRPC 代码生成
│   ├── ledger-api/                      # ledger 内部接口契约：HTTP Interface + 请求 / 响应 record（P4-T05）
│   └── alpaca-spring-boot-starter/      # Alpaca REST / WS 客户端、两级令牌桶、live 保护
├── services/
│   ├── gateway/
│   ├── account/
│   ├── market-data/
│   ├── order/
│   ├── risk/
│   ├── ledger/
│   ├── strategy/
│   └── audit-service/
├── tools/
│   └── alpaca-mock/
├── web/                                 # Vue 前端（pnpm），由 node-gradle 插件驱动
├── perf/                                # Gatling 压测
├── deploy/
│   ├── compose/                         # docker-compose.yml + profiles
│   ├── keycloak/                        # realm JSON
│   ├── nacos/                           # 初始配置
│   ├── grafana/                         # 大盘 JSON、告警规则、数据源
│   ├── ec2/                             # 备用 EC2 初始化脚本
│   ├── k3d/                             # 集群创建脚本、values-local.yaml、values-ec2.yaml
│   └── helm/                            # Charts（含 KEDA ScaledObject）
└── docs/
    ├── plans/                           # 具体实现计划
    │   ├── P0-environment-and-skeleton.md
    │   ├── P1-auth-gateway-frontend.md
    │   ├── P2-alpaca-integration.md
    │   ├── P3-market-data.md
    │   ├── P4-ledger-and-provisioning.md
    │   ├── P5-trading.md
    │   ├── P6-audit-config-reset.md
    │   ├── P7-portfolio-and-strategy.md
    │   ├── P8-observability.md
    │   ├── P9-cloud-native.md
    │   └── P10-upgrade.md
    ├── setup/                           # 环境准备
    │   └── macos.md                     # macOS 本机环境准备
    ├── verification/                    # 验证记录（兼容性、内存实测、关键假设）
    ├── plan.md                          # 实现计划总览
    └── design.md                        # 系统设计
```

### 11.1 服务内部目录

每个服务按职责分目录，controller、service、model 等各自独立，不混放。根包为 `com.cryptotrading.<服务名>`，以 order 为例：

```text
services/order/
├── build.gradle
└── src/
    ├── main/
    │   ├── java/com/cryptotrading/order/
    │   │   ├── OrderApplication.java
    │   │   ├── controller/                  # REST 控制器，只做参数校验和调用 service
    │   │   │   ├── OrderController.java
    │   │   │   ├── internal/                # /internal 接口
    │   │   │   └── admin/                   # 管理员接口
    │   │   ├── service/                     # 业务接口
    │   │   │   ├── OrderService.java
    │   │   │   ├── OrderSagaService.java
    │   │   │   └── impl/                    # 业务实现
    │   │   ├── model/
    │   │   │   ├── entity/                  # 数据库表映射（MyBatis-Plus，Lombok）
    │   │   │   ├── dto/                     # 请求 / 响应对象（Record）
    │   │   │   ├── enums/                   # 订单状态、类型、方向、来源
    │   │   │   └── event/                   # 领域事件
    │   │   ├── mapper/                      # MyBatis Mapper 接口
    │   │   ├── converter/                   # MapStruct 转换器
    │   │   ├── statemachine/                # 订单状态机与转换表
    │   │   ├── client/                      # 调用其他服务和外部系统
    │   │   │   ├── risk/
    │   │   │   ├── ledger/
    │   │   │   └── alpaca/
    │   │   ├── listener/                    # 消息与推送入口
    │   │   │   ├── kafka/
    │   │   │   └── alpaca/                  # 成交回报 WebSocket 处理（仅 Leader 激活）
    │   │   ├── job/                         # 定时任务
    │   │   ├── audit/                       # AuditSnapshotProvider 实现
    │   │   ├── exception/                   # 业务异常与错误码
    │   │   └── config/
    │   └── resources/
    │       ├── application.yml
    │       ├── mapper/                      # MyBatis XML
    │       └── db/migration/                # Flyway 脚本
    ├── test/
    ├── integrationTest/
    └── contractTest/
```

- 所有服务使用同一套目录名；用不到的目录不建。`service/` 只放接口，实现在 `service/impl/`。
- 服务特有的目录与通用目录平级：order 的 `statemachine/`；market-data 的 `stream/`（行情接入）、`orderbook/`、`aggregation/`（K 线聚合，Kafka Streams）、`push/`（浏览器推送）；ledger 的 `projection/`（持仓与盈亏读模型）；strategy 的 `strategy/`（三种策略实现）、`scheduler/`（分片与定投调度）；account 的 `reset/`（重置 Saga）。

### 11.2 依赖规则（ArchUnit 强制）

| 规则 | 内容 |
| --- | --- |
| 调用方向 | `controller` → `service` → `mapper` / `client`；不允许反向依赖，也不允许 `controller` 直接调用 `mapper` 或 `client` |
| 事务边界 | `@Transactional` 只能出现在 `service.impl` 中 |
| 审计 | `@Audited` 只能出现在 `service.impl` 中 |
| model 纯净 | `model` 不依赖 `service`、`controller`、`mapper` |
| 金额类型 | 不得用 `double` / `float` 表示金额、数量、价格 |
| 服务隔离 | 服务之间不共享 `model.entity`，只通过 `libs` 中的契约（Avro、Protobuf、DTO）交互；内部 REST 接口的契约放在 `libs/<服务>-api`（如 `ledger-api`，用户决定 2026-12-07） |
| 模块隔离 | market-data 的 `push` 不依赖 `stream`；ledger 的 `projection` 只通过 Kafka 事件获取账本数据，不直接调用账本写模型的 service |

---

## 12. 前端设计

### 12.1 页面

| 路由 | 页面 | 实时数据 |
| --- | --- | --- |
| `/` | 行情列表：交易对、最新价、24h 涨跌、24h 走势小图 | ticker |
| `/trade/:symbol` | 交易：K 线（周期切换）、订单簿、最新成交、下单面板（市价 / 限价）、当前委托 | ticker、book、bars、user:orders |
| `/portfolio` | 资产总览：净值曲线、资产分布环形图、持仓列表 | ticker、user:balances |
| `/orders` | 订单历史（筛选、分页） | user:orders |
| `/strategies` | 策略实例列表、创建（均线交叉 / 网格 / 定投）、启停、信号记录（P7-T10：创建表单由类型的 JSON Schema 生成，服务端参数错误按字段显示；信号的订单号打开订单详情） | — |
| `/settings` | 语言、主题、涨跌颜色；重置账户（显示下次可重置时间）；我的操作记录 | user:notice |
| `/admin/audit` | 审计日志查询（admin） | — |
| `/admin/configs` | 业务配置修改（admin，必填原因） | — |
| `/admin/platform` | 资金池、已分配总额、对账差异、补发资金（admin） | — |

- **实现（P4-T09）：** `/portfolio` v0 只有余额表（资产、可用、冻结；USD 在前，USD 显示 2 位小数，加密资产按 `<资产>/USD` 的 `qtyIncrement` 截断、最多 8 位），由 `user:balances` 推送直接更新查询缓存，不重新请求。管理员页面的路由带 `meta.requiresAdmin`：前端从访问令牌的 `realm_access.roles` 判断 `admin`（只决定界面显示，权限仍由服务端检查），非 admin 在原地址看到"页面不存在"，导航中的"管理"入口也只对 admin 显示。`/admin/platform`：开户金额、可开户人数、对账状态（最近一次运行的时间与结果、未处理差异数、"立即对账"）、各资产资金表、对账差异列表（默认只看 `OPEN`，可切换全部，每页 10 条）、"确认差异"对话框和"补发资金"表单（用户 ID 即用户设置页显示的 ID；金额为正、最多 2 位小数；原因必填，前端先校验，空原因不发请求）。资金不足的用户收到 USD 余额推送后，前端重新获取 `/api/me`（account 异步更新状态，每 2 秒重试，最多 5 次），提示随之消失。

- **实现（P5-T09）：** 交易页的下单面板：买 / 卖、限价 / 市价、GTC / IOC，市价买可按数量或按金额（USD）；限价默认填最新价。前端按交易对规则先校验（与 risk R02 / R03 一致：数量、限价是 `qtyIncrement` / `priceIncrement` 的整数倍，数量不低于 `minOrderSize`，买单金额不低于 `minOrderNotional`（没有时 10 USD），单笔不超过 200,000 USD；按数量下单时估算数量 = 金额 ÷ 参考价；可用余额要够 5.4.3 的冻结金额），离开输入框时按精度向下截断；R04 的偏离阈值是服务端配置，交给 risk。参考价：买取卖一、卖取买一，没有时取最新价。显示可用余额、预估金额和预估手续费。**预估手续费用前端常量 0.25%（用户决定，2026-12-08）**，从收到的资产中扣（与 5.4.5 一致），只用于显示；冻结金额估算也用服务端默认参数（最高费率 0.25%、滑点缓冲 1%）。`Idempotency-Key` 每笔订单一个：请求进行中按钮禁用，收到响应后才换新 Key，没收到响应（网络错误）时再点用同一个 Key，修改订单内容也会换 Key。交易页下方是当前委托（所有交易对的未完结订单，最多 50 条，`ACCEPTED` / `PARTIALLY_FILLED` 可撤单）。`/orders` 订单历史：状态分组（全部 / 未完成 / 已成交 / 已撤单（含过期）/ 已拒绝）、交易对筛选、每页 20 条，详情抽屉显示成交明细（补记的成交标"补记"）。两个页面都监听 `user:orders`：收到变化就重新查询订单，成交、拒单、撤单、过期弹出提示。拒单原因按码取文案（`orders.rejectReasons.<码>`，`ALPACA_<状态码>` 显示 HTTP 状态码，不认识的码原样显示）。
- **实现（P7-T03）：** `/portfolio` 完整版：
  - 内容：总资产与浮动 / 今日 / 累计已实现盈亏；净值曲线（Lightweight Charts 面积图，1 天 / 7 天 / 30 天）；资产分布环形图（ECharts，超过 6 项时合并为"其他"）；持仓表（数量、平均成本、现价、市值、浮动盈亏金额与比例）；余额表保留在页面底部。
  - 实时刷新：价格来自持有资产的 `ticker:<资产>/USD`，前端按 5.4.7 的同一规则重新估值，净值曲线的最后一个点随之移动；数量与成本在 `user:balances` 推送 1 秒后重新查询 `GET /api/portfolio`（等读模型消费同一事件）。
  - 分类图表颜色用令牌 `--chart-1` … `--chart-6`。
- **实现（P6-T09）：**
  - `/settings` 增加"重置账户"和"我的操作记录"。
    - 重置先弹出确认对话框，列出重置的效果，确认后才发请求。
    - 显示上次重置时间和下次可重置时间；时间未到、未开户或重置进行中时不能重置。
    - 重置进行中每 2 秒查询状态，按步骤显示进度；收到 `user:notice` `RESET_DONE` 立即刷新。
    - 完成后弹出提示，并刷新档案、余额、订单。
    - 操作记录每页 10 条。
  - 三个管理页面顶部有切换标签。
  - `/admin/audit`：
    - 按操作人、动作、资源、结果、时间范围筛选，每页 20 条；
    - 详情显示修改前后快照的逐行差异：JSON 键排序；配置内容等多行文本按行展开。
  - `/admin/configs`：
    - 编辑 YAML 时实时显示差异（未修改的部分只保留前后 3 行），原因必填；
    - 保存带读取时的 `md5`，冲突（409）时提示加载最新版本；
    - 有未保存的修改时不能切换配置。

前端同样按模块分目录：

```text
web/src/
├── modules/
│   ├── market/            # 每个业务模块结构相同
│   │   ├── views/
│   │   ├── components/
│   │   ├── api/           # TanStack Query hooks
│   │   ├── stores/        # Pinia store（如有）
│   │   └── types/
│   ├── trade/
│   ├── portfolio/
│   ├── orders/
│   ├── strategies/
│   ├── settings/
│   └── admin/
├── shared/
│   ├── components/ui/     # shadcn-vue 组件（components/ 下放公共组件：顶栏、占位、错误提示）
│   ├── composables/       # useMarketStream 等
│   ├── api/               # HTTP 客户端、OpenAPI 生成的类型
│   ├── auth/              # OIDC 客户端（oidc-client-ts）、登录回调页
│   ├── stores/            # 全局 Pinia store：登录状态、偏好
│   └── utils/             # decimal、格式化
├── locales/               # zh-CN、en-US
├── router/
├── styles/                # 设计令牌、主题
└── main.ts
```

### 12.2 视觉规范（参考 Coinbase 风格，不使用其品牌资产）

- 设计令牌以 CSS 变量定义：主色（蓝）、中性灰阶、涨 / 跌色、圆角（卡片 16px、按钮 999px）、间距 4 的倍数。
- 亮 / 暗两套主题。
- 字体 Inter（中文回退系统字体），数字 `font-variant-numeric: tabular-nums`。
- **默认红涨绿跌**，设置中可切换为绿涨红跌；偏好保存在服务端（`/api/me/preferences`）。主题在用户第一次选择之前为空，前端跟随系统主题。
- 中英双语（vue-i18n），默认跟随浏览器语言，详见 12.4。

### 12.3 状态与实时数据

- 服务端数据用 TanStack Query；Pinia 只存用户、主题、订阅等客户端状态。
- 一个全局 WebSocket 连接（`useMarketStream`），按页面订阅 / 退订频道，引用计数管理；断线自动重连并重新订阅。
- 推送数据先写入非响应式缓冲区，`requestAnimationFrame` 每帧合并一次再写入 `shallowRef`。列表型频道（`trades:` 每条是一批，`user:balances` 每条是一个资产）保留这一帧内到达的全部条目。`user:*` 频道由服务端自动推送，前端用 `useMarketChannel` 取用时不发送订阅 / 退订（P4-T09）。页面在后台时浏览器暂停 `requestAnimationFrame`，推送在页面回到前台时一次应用。
- 行情接口和推送都要求登录（8.2）：首页未登录时只显示欢迎横幅和登录提示，不建立 WebSocket（P3-T09 用户决定）。
- 浏览器跨源打开 WebSocket 时，gateway 只接受 `spring.cloud.gateway.server.webflux.websocket.allowed-origins` 中的页面来源（与 CORS 来源一致），防止跨站 WebSocket 劫持。
- 金额计算用 decimal.js，展示用 `Intl.NumberFormat` 并按资产精度截断。
- 类型从 gateway 聚合的 OpenAPI 文档生成（openapi-typescript）。

### 12.4 多语言与代码语言

- **前端所有页面必须支持中英文切换**（`zh-CN`、`en-US`）：菜单、按钮、表单校验、提示、空状态、错误信息、图表标题和图例都走 vue-i18n，不允许硬编码文案。数字、金额、日期按当前语言用 `Intl` 格式化。
- 语言在设置页切换，偏好保存在服务端（`/api/me/preferences`）；未登录时，以及登录后用户还没有选过语言时（服务端偏好为空），跟随浏览器语言。Keycloak 登录 / 注册页也开启中英文（realm 国际化）。
- **代码里只能用英文，不能出现任何中文**：前端、后端、脚本、配置（YAML、JSON、Nacos 初始配置）、SQL / Flyway、Proto / Avro、Grafana 大盘与告警、`.http`、运行配置，包括注释、日志、异常信息、测试名和测试数据。
- **唯一例外**是前端中文语言包 `web/src/locales/zh-CN.*`：只放翻译文本，不写逻辑。Markdown 文档（`docs/`、`README.md`、`CLAUDE.md`）不算代码，继续用中文。
- 后端不做国际化：返回给用户的错误只给英文错误码（Problem Details 的 `code`、风控的 `rule`、订单的拒单原因码），前端按码在语言包中取文案（例如 `errors.INSUFFICIENT_PLATFORM_FUNDS`、`risk.R04`）；找不到对应文案时显示通用错误提示，并带上 `traceId`。
- 由构建检查强制（P0-T08）：除上述例外，仓库中被跟踪的文件出现中文字符时 `./gradlew build` 失败。

---

## 13. 测试策略

| 层级 | 工具 | 范围 | 在 CI 中 |
| --- | --- | --- | --- |
| 单元 | JUnit + AssertJ + Mockito | 状态机、冻结规则、风控规则、精度舍入、三种策略 | 每次提交 |
| 属性 | jqwik | 账本不变式 1–3 | 每次提交 |
| 切片 | `@WebMvcTest`、`@MybatisPlusTest`（Testcontainers PostgreSQL）、`@JsonTest` | 控制器、Mapper、序列化 | 每次提交 |
| 集成 | Testcontainers + alpaca-mock | 下单 Saga、UNKNOWN 恢复、回报乱序、Leader 切换、开户、重置 | 每次提交 |
| 故障 | Toxiproxy | 网络延迟、断连 | 每次提交 |
| 契约 | Spring Cloud Contract | order ↔ ledger、account ↔ ledger REST；`order.events` 消息 | 每次提交 |
| 架构 | ArchUnit | 11.2 全部规则 | 每次提交 |
| 变异 | PIT | ledger、risk | 每日 |
| 前端单元 | Vitest + Vue Test Utils + MSW | 组件、composables | 每次提交 |
| E2E | Playwright + Compose 全量 + alpaca-mock | 注册 → 开户 → 下单 → 成交 → 余额变化 → 重置 | 每日 |
| 压测 | Gatling | 下单吞吐、推送连接数（小规模） | 手动 |
| 混沌 | Chaos Mesh | 杀 Leader、Kafka 不可用 | 手动 |

必须覆盖的关键场景：

1. 下单超时进入 UNKNOWN，查询后正确恢复，且 Alpaca 侧只有一笔订单。
2. 成交回报重复、乱序时状态和成交量正确。
3. market-data、order 的 Leader 被杀后 30 秒内新 Leader 接管；K 线无缺口；订单状态无丢失。
4. 冻结后 Alpaca 拒单，冻结金额全部释放。
5. 同一用户 50 个并发下单，余额不出现负数、不超额冻结。
6. PLATFORM 资金不足时开户不分配资金且告警；任何时刻对账恒等式成立。
7. 重置流程在任一步失败后能从断点继续；重置期间该用户下单被拒绝；零头正确转给 PLATFORM。
8. 业务回滚时审计不落库；审计写入失败时业务回滚；被拒绝的操作有 `DENIED` 记录。
9. 篡改 `audit_log` 任一记录后哈希链校验能发现；`UPDATE` / `DELETE` 被拒绝；audit-service 扩缩容期间链不分叉。
10. 压测期间各服务按 10.4 指标自动扩容，结束后平稳缩容，过程中无订单丢失。
11. 新服务只引入 `common-observability` 即出现在 Grafana 各大盘中。
12. 用户配额耗尽时只影响该用户，其他用户下单不受影响。

**实现（P5-T10）：**
- **场景 5 按服务拆开测（用户决定，2026-12-08）：**
  - ledger：同一用户 50 个并发冻结，经内部接口（`ConcurrentFreezeScenarioTest`），可用余额不为负、冻结不超过原有余额、每个请求都有明确结果（201 或 409 `INSUFFICIENT_BALANCE`）、分录平衡。
  - order：50 个并发 `POST /api/orders`，ledger 桩按真实余额扣减（`OrderPlacementIntegrationTest`），每笔订单要么 `FUNDS_FROZEN` 且进了提交队列，要么 `REJECTED_LOCAL` + `INSUFFICIENT_BALANCE` 且没有冻结，没有停在 `NEW` 的订单。
- **场景 12 覆盖两处配额（用户决定，2026-12-08）：**
  - risk R05：A 并发 60 笔只放行 30 笔，同时 B 的 10 笔全部通过。
  - order 的 Alpaca 用户桶（`alpaca:rl:user:{id}`）：A 的桶空了，A 的订单留在 `submit_outbox` 等令牌（未发送，`attempts` 为 0），排在后面的 B 的订单照常提交。
- **场景 3（order 部分）：** 两个 order 实例和 alpaca-mock 作为独立进程运行。杀掉持有成交回报连接的 Leader（kill -9），同时让挂单成交，这期间的回报没有人收。另一个实例 30 秒内接管，epoch 增加；未完结订单轮询补记这些成交，每笔订单 `FILLED`，只有一笔成交和一条 `OrderFilled`。切换后的成交由新 Leader 的回报流实时记录。
- **契约测试：**
  - 约定插件 `crypto-trading.contract-test`（Spring Cloud Contract 5.0.3）提供 `contractTest` 套件，`./gradlew build` 会运行。
  - 生产方把契约写在 `src/contractTest/resources/contracts/<消费方>/`，插件生成测试和 stubs jar。
  - 消费方用 Stub Runner（CLASSPATH 模式）加载生产方的 stubs，测试真实客户端。
  - REST 契约：ledger → order（冻结、重复冻结、余额不足、解冻、无冻结解冻）、ledger → account（开户已划拨、PLATFORM 不足）。
  - **`order.events` 的消息契约用 Avro 事件的 JSON 视图（用户决定，2026-12-08）：** 字段名同 Schema，金额是去掉末尾 0 的字符串，时间是 ISO-8601，UUID 是字符串，空字段省略；不经过 Kafka。
    - order 方：用真实的 `OrderEventPublisher` 生成事件，按 JSON 检查。
    - ledger 方：把 stub 消息还原成 `OrderEvent`，交给真实的 `OrderEventsListener`，检查要求的结算。
    - Kafka / Apicurio 那一层由 common-kafka 的测试和 Schema 兼容检查覆盖。

---

## 14. 实施路线

按从易到难排列，每个阶段结束时都有可运行、可在浏览器或 Grafana 中查看的结果。详细步骤见各阶段的 plan 文件。

| 阶段 | 内容 | 完成标准 |
| --- | --- | --- |
| P0 环境与工程骨架 | 本机环境、Gradle 多项目、约定插件、版本平台、Compose `core`、最小 Prometheus + Grafana、CI | `./gradlew build` 通过；验证 A4（SCA + Boot 4.1）；Grafana 中看到示例服务的 JVM 指标 |
| P1 登录、网关与前端骨架 | Keycloak（自助注册）、gateway、account（`/api/me`）、Vue 前端骨架与登录、Grafana 单点登录 | 浏览器中注册、登录并看到个人信息；Swagger UI 可调用接口 |
| P2 Alpaca 接入 | Vault、`alpaca-spring-boot-starter`（REST、两类 WS、两级令牌桶、live 保护）、alpaca-mock 初版 | 连真实模拟盘能下单并收到回报；验证 A1–A3、A5、Q6、Q8、Q11 |
| P3 行情链路 | Compose `mq`、Avro + Apicurio、market-data（Leader、订单簿、K 线、推送）、Kafka Streams、前端行情页 | 浏览器实时看到 K 线和订单簿；杀 Leader 自动恢复 |
| P4 账本与开户 | Outbox、ledger（PLATFORM、划拨、冻结、分录、对账）、开户、前端资产页 v0、管理员资金池页 | 新用户登录即获得 1,000 USD；对账恒等式成立 |
| P5 交易主链路 | risk（gRPC）、order（状态机、Saga、UNKNOWN、回报 Leader）、成交入账、前端交易页 | 场景 1–6 通过 |
| P6 审计、配置管理与重置 | `common-audit`、audit-service、补齐各服务审计、配置管理接口、重置 Saga、前端审计与设置页 | 场景 7、8、9 通过 |
| P7 读模型与策略 | ledger 读模型、风控 R06 / R07、strategy（三种策略、分片、快照）、前端资产与策略页 | 资产页数据正确；策略实例迁移无重复下单 |
| P8 可观测性完整 | 链路、日志、全部业务指标、9 个大盘、告警 | 场景 11 通过；能从告警追到 Trace 再追到日志 |
| P9 云原生与自动扩缩容 | Jib + GHCR、k3d、Helm、Argo CD、Envoy Gateway、HPA + KEDA、Argo Rollouts、NetworkPolicy、mTLS、Chaos Mesh、备用 EC2 | 场景 10、12 通过；滚动升级期间行情不中断、订单不丢 |
| P10 升级演练 | 升级到 Boot 4.2 + Spring Cloud 2026.0（GA 且 SCA 兼容后） | 全部测试通过 |

---

## 15. 风险与待验证事项

| 编号 | 事项 | 影响 | 处理方式 |
| --- | --- | --- | --- |
| Q1 | SCA 2025.1.0.0 与 Boot 4.1 的兼容性未验证（A4） | 高 | P0 第一件事验证；不兼容则退回 Boot 4.0.x 并尽快跟进 SCA 新版（届时另行决策）。**已验证（P0-T06）：兼容**，见 `docs/verification/compatibility.md` |
| Q2 | 行情 / 成交回报 WebSocket 的连接数限制（A1、A2） | 中 | P2 实测；若允许多连接，Leader 机制仍保留。**已实测（P2-T09）：** 行情流第二条连接被拒（406），和 A1 一致；成交回报流**允许多条连接**（各条收到相同事件），和 A2 不一致，按本条保留 Leader 独占（用户确认）。见 `docs/verification/alpaca-findings.md` |
| Q3 | REST 限流的准确数值（A3）；所有用户共享后实际可支撑的下单频率 | 中 | P2 实测，参数放 Nacos。**已实测（P2-T09）：** 每个 Key 每分钟 200 次，交易 API 和行情 API 各自计数；全局桶 180 次 / 分钟不变。见 `docs/verification/alpaca-findings.md` |
| Q4 | 模拟账户初始权益和能否调整（A5），决定可开户人数 | 中 | P2 确认；资金池余额在 Grafana 可见并有告警。**已实测（P2-T09）：** 初始现金 100,000 USD（加密货币购买力看 `non_marginable_buying_power`）；能否重置待用户在控制台确认 |
| Q5 | 模拟盘是否收取加密货币手续费 | 低 | 已用"先估后调"规避。**已实测（P2-T09）：** 收取，吃单 0.25%，成交时从收到的资产里扣；另外买单成本低于 10 USD 会被拒。见 `docs/verification/alpaca-findings.md` |
| Q6 | 免费加密货币行情额度的具体限制 | 中 | P2 确认，默认 5 个交易对。**已实测（P2-T09）：** 5 个交易对 × 4 个频道连续 10 分钟没有限制；P3-T12 中 market-data 连续运行 30 分钟同样没有限制、没有断线 |
| Q7 | MyBatis-Plus 在 Boot 4 下的测试切片注解名称 | 低 | P1 确认。**已确认（P1-T02）：** `@MybatisPlusTest`（`mybatis-plus-spring-boot4-starter-test`），配合 Testcontainers PostgreSQL，见 `docs/verification/compatibility.md` |
| Q8 | 成交回报事件类型完整列表与字段 | 中 | P2 以官方文档为准补全映射表。**已完成（P2-T06 / T09）：** 文档列出的 17 种全部映射；实测受理时先 `pending_new` 再 `new` |
| Q9 | Keycloak 无 LTS，需跟随升级 | 低 | realm 配置代码化，升级走 Renovate |
| Q10 | 16GB 内存下各模式的实际占用 | 中 | P0 实测并修正 10.1；不够时先关闭 Tempo 和 Kafka UI，仍不够再转到备用 EC2（10.6）。**P0 已实测（2026-11-24）：** 合计低于估算，Nacos 上调为 0.75 GB；Keycloak、Kafka 和完整可观测性在 P1、P3、P8 复测。**P8-T01 已复测（2026-12-10）：** 可观测性 6 个组件 anon 合计 726 MiB，低于 1.3 GB 估算 |
| Q11 | 共享 Alpaca 账户后，同一币种多个用户的挂单在 Alpaca 侧属于同一账户，Alpaca 是否会因"自成交防护"拒绝本账户买卖单相互成交 | 中 | P2 实测（同时挂同价位买单和卖单）；如被拒，风控增加"同一交易对不允许平台内买卖价交叉"规则（届时另行决策）。**已实测（P2-T09）：被拒**（403 `potential wash trade detected`）：限价单与本账户反向挂单价格交叉时被拒，市价单不受影响。**决定（用户，2026-12-06）：** 风控在下单前检查平台内价格交叉，同一交易对上新买单限价 ≥ 平台内最低卖挂单价（卖单反之）时拒绝并返回明确错误码；Alpaca 仍返回该 403 时订单置为 REJECTED 兜底（P5 实现）。见 `docs/verification/alpaca-findings.md` |

---

## 附录 A：决策汇总与术语

### A.1 产品与业务

| 决策点 | 结论 |
| --- | --- |
| 用户与 Alpaca 账户 | 平台一个 Alpaca 模拟账户 + 用户虚拟子账户；用户无需注册 Alpaca |
| 注册方式 | Keycloak 开放自助注册，不验证邮箱 |
| 初始虚拟资金 | 每个新用户 1,000 USD |
| 资金总额控制 | 所有用户虚拟资金总额不超过 Alpaca 账户权益（由 PLATFORM 资金池保证） |
| 订单与 Alpaca 的关系 | 每笔用户订单 1:1 转发 Alpaca，不做内部撮合 |
| 账户重置 | 用户可自助重置，每 24 小时一次；持仓在 Alpaca 侧市价卖出，零头划给 PLATFORM |
| 订单类型 | 只有市价、限价（前后端一致）；有效期 GTC、IOC |
| 默认订阅交易对 | 5 个：BTC/USD、ETH/USD、SOL/USD、LTC/USD、DOGE/USD（以 Alpaca 实际可交易列表为准） |
| 内置策略 | 均线交叉、网格、定投（间隔 1 小时 / 1 天 / 1 周 + 固定金额） |
| 策略下单 | 信号自动下单；每用户最多同时运行 5 个策略实例 |
| 风控默认阈值 | 限价偏离 ±10%；每分钟下单 30 次；当日亏损上限 50%；单币持仓占比 80% |
| Alpaca 调用限流 | 全局令牌桶 + 每用户配额（默认每分钟 20 次） |
| 业务配置修改 | 只能通过管理接口修改并记审计；Nacos 控制台写权限仅保留给运维应急 |
| 审计日志 | 重要数据修改必须记录（含失败与拒绝）；保留 1 年；用户可查看自己的记录 |

### A.2 技术选型

| 决策点 | 结论 |
| --- | --- |
| 语言与构建 | JDK 25（Eclipse Temurin）；Gradle 9.x，Groovy DSL |
| 版本基线 | Spring Boot 4.1.x + Spring Cloud 2025.1.x 最新 + Spring Cloud Alibaba 2025.1.0.0 |
| 选型原则 | 国外框架用上游原版，不用国内定制发行版；国内原创项目按技术价值参与选型 |
| 注册与配置 | Nacos 3.x |
| 流量控制与容错 | Resilience4j + Gateway Redis 限流（不用 Sentinel） |
| 服务间同步调用 | HTTP Interface + LoadBalancer；热路径用 Spring gRPC |
| 分布式事务 | 自研轮询式 Outbox + Saga（不用 Seata） |
| 定时任务 | ShedLock |
| 数据访问 | MyBatis + MyBatis-Plus；Flyway 管理表结构 |
| 事件序列化 | Avro + Apicurio Registry |
| 认证服务器 | Keycloak |
| 密钥管理 | HashiCorp Vault（存放平台 Alpaca Key 与数据库凭据） |
| 缓存 | Redis 8 |
| 链路后端 | OpenTelemetry + Tempo |
| 统一可视化 | Grafana，仅管理员可访问 |
| 自动扩缩容 | HPA + metrics-server + KEDA，所有后台服务均可扩缩容 |
| 审计实现 | `common-audit`（与业务同事务写入）+ audit-service（多分区，每分区一条哈希链） |
| 服务划分 | gateway、account、market-data（含浏览器推送）、order、risk、ledger（含持仓与盈亏读模型）、strategy、audit-service |
| 代码组织 | 每个服务按 controller / service（impl）/ model 等分目录；ArchUnit 强制依赖规则 |
| 镜像与 Lombok | Jib 构建镜像；使用 Lombok（Record 用于 DTO 与事件） |
| 供应链安全 | 不做 |

### A.3 运行与部署

| 决策点 | 结论 |
| --- | --- |
| 主环境 | 本地 16GB 机器，k3d；按"分阶段启动 + 低内存配置"运行 |
| 备用环境 | 一台 16 vCPU / 64 GiB 的 EC2，手动创建，仓库只提供初始化脚本；同样使用 k3d |
| EC2 访问 | 不暴露公网，安全组只开放 SSH，通过 SSH 隧道访问 |
| 镜像仓库 | GitHub Container Registry |
| CI/CD | GitHub Actions + Argo CD（GitOps） |
| 云托管服务 | 不使用 |

### A.4 前端与体验

| 决策点 | 结论 |
| --- | --- |
| 技术栈 | Vue 3.5 + TypeScript + Vite + Tailwind CSS 4 + shadcn-vue |
| 视觉风格 | 参考 Coinbase 风格，不使用其品牌资产 |
| 涨跌颜色 | 默认红涨绿跌，可在设置中切换 |
| 语言 | 前端中英双语，所有页面可切换；代码只用英文（中文只出现在 `zh-CN` 语言包和 Markdown 文档中）；后端只返回英文错误码，由前端翻译 |

### A.5 术语

| 术语 | 含义 |
| --- | --- |
| Paper / 模拟盘 | Alpaca 的模拟交易环境，使用模拟资金和真实行情 |
| PLATFORM 账户 | 本地账本中代表 Alpaca 账户未分配资金的特殊账户 |
| 虚拟子账户 | 用户在本地账本中的余额，实际资产由平台 Alpaca 账户持有 |
| 成交回报 | Alpaca 推送订单状态与成交的 WebSocket 流（trade_updates） |
| Outbox | 把待发送消息与业务数据写在同一本地事务中，再异步投递 |
| Saga | 由多个本地事务和对应补偿动作组成的长事务 |
| HRW | Rendezvous Hashing，最高随机权重哈希，用于把策略实例分配到服务实例 |
| Leader | 多个实例中唯一负责某项工作（如持有 Alpaca 连接）的实例，通过分布式锁选出 |
| Fencing Token | 单调递增的令牌，用于拒绝旧 Leader 的过期写入 |
| UNKNOWN | 已发出下单请求但无法确定 Alpaca 是否收到的订单状态 |
