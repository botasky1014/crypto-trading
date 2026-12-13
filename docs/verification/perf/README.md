# 压测与自动扩缩容（P9-T09，关键场景 10、12）

2026-12-12，一台 Linux aarch64 主机（16 CPU、30 GiB）上的 k3d，不是本机 Mac；入口 https://localhost:8443，Alpaca 为集群里的 alpaca-mock。

存档：

| 文件 | 内容 |
| --- | --- |
| `scalingsimulation-20261212102840975/index.html` | 最后一轮（第 6 轮）下单 / 查询 / 策略压测的 Gatling 报告 |
| `websocketsimulation-20261212102843520/index.html` | 第 6 轮同时跑的 WebSocket 压测（2000 个连接）的 Gatling 报告 |
| `autoscaling-run6.png` | Grafana Autoscaling 大盘，第 6 轮前后（10:25–10:55 UTC） |

报告里删掉了二进制的 `simulation.log`。

## 怎么跑

前提：k3d 里中间件、应用、可观测性和 KEDA 都已部署（`install-infra.sh`、`install-apps.sh`，或 Argo CD）；`.env.local` 有 `PERF_USER_PASSWORD`（`dev.sh up` 会生成）和 `KEYCLOAK_ADMIN_PASSWORD`。

```bash
./gradlew :perf:gatlingRun --simulation com.cryptotrading.perf.ScalingSimulation
```

```bash
./gradlew :perf:gatlingRun --simulation com.cryptotrading.perf.WebSocketSimulation
```

报告在 `perf/build/reports/gatling/`。两个模拟可以同时跑（两个终端）。

- 用户：开始时经 Keycloak 管理 API（`kc-admin`）创建 `perf-001`…`perf-NNN` 和 `perf-greedy`（已存在就重设密码），登录走 client `web` 的授权码 + PKCE（脚本提交登录表单），之后用刷新令牌续期。`admin-cli` 的密码模式不行：签发的是管理 API 令牌，没有 `sub` 和 realm 角色，所有接口 403。
- 开户：每个新用户第一次 `GET /api/me` 时从 PLATFORM 分走 1000 USD（alpaca-mock 初始 10 万）；交易员数量不要超过 PLATFORM 剩余的可开户数（`GET /api/admin/platform`）。
- 交易员（`ScalingSimulation`）：每人启动 `PERF_STRATEGIES_PER_TRADER` 个 MA_CROSS（结束时暂停并删除），每 `PERF_PACE_MS` 查询一轮（`/api/me`、余额、持仓、订单、策略、行情快照），每 `PERF_ORDER_EVERY` 轮下一笔市价单，卖、买交替（只买的话几分钟内 BTC 就占资产 80%，之后风控 R07 拒绝所有买单）。`perf-greedy` 每秒下 `PERF_GREEDY_ORDERS_PER_SECOND` 笔，超过 R05（每分钟 30 笔）。
- 断言：交易员的"place order"成功率 ≥ 99%（202 且不是 `REJECTED_LOCAL`），全部请求失败率 ≤ 1%。

| 环境变量 | 默认 | 说明 |
| --- | --- | --- |
| `PERF_BASE_URL` | `https://localhost:8443` | 入口（自签名证书，不校验） |
| `PERF_TRADERS` | 60 | 交易员数 |
| `PERF_RAMP_SECONDS` / `PERF_DURATION_SECONDS` | 60 / 600 | 交易员的加压时间 / 持续时间 |
| `PERF_PACE_MS` | 600 | 每个交易员一轮查询的间隔 |
| `PERF_ORDER_EVERY` | 15 | 每多少轮下一笔单 |
| `PERF_ORDER_NOTIONAL` / `PERF_SELL_QTY` | 11 / 0.00025 | 买单金额（USD）/ 卖单数量（BTC，要大于最小下单量） |
| `PERF_STRATEGIES_PER_TRADER` | 5 | 每人运行的策略数（上限 5） |
| `PERF_GREEDY_ORDERS_PER_SECOND` | 2 | perf-greedy 的下单速率 |
| `PERF_WS_CONNECTIONS` / `PERF_WS_RAMP_SECONDS` / `PERF_WS_HOLD_SECONDS` | 4500 / 120 / 480 | WebSocket 连接数（轮流用交易员的令牌）/ 加压时间 / 保持时间 |


推送探针（P9-T12）：`./gradlew :perf:pushProbe` 不是 Gatling 模拟，而是模拟前端的 WebSocket 客户端（票据 → `wss://…/ws` → 订阅，断开后按前端的退避重连），统计每个客户端最长多久没收到消息，有超过上限的间隔时退出码为 1；用于滚动升级、混沌实验时检查行情推送中断，见 [../chaos/README.md](../chaos/README.md)。

| 环境变量 | 默认 | 说明 |
| --- | --- | --- |
| `PERF_PROBE_CLIENTS` | 20 | 客户端数（轮流用交易员 `perf-001`… 登录） |
| `PERF_PROBE_SECONDS` | 900 | 运行时间 |
| `PERF_PROBE_CHANNEL` | `book:BTC/USD` | 订阅的频道（alpaca-mock 的回放成交很少，`ticker:` 一分钟只有一两条） |
| `PERF_PROBE_MAX_GAP_SECONDS` | 5 | 允许的最长间隔 |

本地的扩缩容阈值是设计值的 0.1 倍（`values-local.yaml` 的 `autoscalingThresholdFactor`）：经网关的每用户限流（20 次 / 秒）下，一台机器只能产生每个服务一两百 QPS。

扩缩容过程看 Grafana 的 Autoscaling 大盘；对账检查（场景 10）在压测前后各做一次：`POST /api/admin/reconcile/run` 后看 `reconcile_diff`，并在数据库里检查分录之和为 0、余额等于分录之和、每个订单的成交量等于账本的结算量，再按 `client_order_id` 逐个向 alpaca-mock 查询订单（它的订单列表最多 500 条、不能翻页）。

## 结果

最终一轮（第 6 轮）在下面"发现与修复"中的问题都解决后跑，下单压测和 2000 个 WebSocket 同时进行。前 5 轮的 Pod 实际用的都是旧镜像（JVM `MaxRAMPercentage=75`）：`install-apps.sh` 的本地镜像标签只按镜像层计算，只改 Jib `jvmFlags`（镜像配置）时标签不变，节点上一直是旧镜像；修复后（标签含镜像配置）重新部署，第 6 轮才是 50% 堆的真实配置。

**第 6 轮（10:28–10:41 UTC，60 个交易员、300 个运行中的策略、`PERF_PACE_MS=400`、`PERF_ORDER_EVERY=40`、`PERF_SELL_QTY=0.0005`，持续 720 秒；同时 `PERF_WS_CONNECTIONS=2000`）：**

- 下单 / 查询：610,581 个请求，781 请求 / 秒，**失败 0**；p95 77 ms、p99 205 ms、最大 5.0 秒。
- 交易员 3,286 笔订单全部 202 且被接受（100%）：买 1,727、卖 1,559，最后全部 `FILLED`。
- WebSocket：80,000 个请求，**失败 0**（票据 2000、连接 2000、订阅 2000、ping 72,000、关闭 2000）。
- 扩容：10:29:45 开始，45 秒内 gateway、ledger、market-data、order、strategy 到最大值 3，account 到 2；risk、audit-service 保持 1。
- 缩容：负载在 10:41 停止，提交积压在 10:47 清空；10:44:45（market-data）起每个服务每分钟最多减 1，10:51:30 全部回到最小值（order 最后，等积压的订单提交完 CPU 才降下来）；没有抖动。时间线由 Prometheus `kube_horizontalpodautoscaler_status_current_replicas` 得出。
- 没有 Pod 重启。内存峰值见 `memory.md` P9-T09（gateway 907 / 1280 MiB，market-data 766 / 1024 MiB）。

### 场景 12：一个用户耗尽配额

第 6 轮里 perf-greedy 下了 1,426 笔：1,394 笔被 R05（每分钟 30 笔）拒绝，32 笔被 R07 拒绝（它的 BTC 已超过 80%），被接受的 0 笔（之前几轮已用完余额）。同一时间交易员没有一笔被拒绝，下单成功率 100%。网关的每用户限流（`gw:rl:{sub}`）同样按用户计算。**通过。**

### 场景 10：扩缩容期间订单不丢失

第 6 轮缩容完成后：

- alpaca-mock 启动以来系统发出的 3,286 笔订单在 mock 中全部存在、成交量全部一致（`FILLED → filled` 3,286）；没有停在中间状态的订单。
- 账本：每种资产的分录之和为 0；余额与分录不一致的 0 个；订单成交量与账本结算量不一致的 0 个。
- 对账差额：第 6 轮前重新部署时 alpaca-mock 也换了镜像、重启，内存里的账户回到初始值，与 ledger 的差额（BTC −0.79、USD +36,175）是重启造成的，这一轮不能用来比较。第 5 轮（mock 没有重启）的比较：BTC 差额基本不变（−0.002654166 → −0.002653405），USD 从 122.285 到 128.343，变化 6.058 正好等于这一轮 1,448 笔 USD 手续费中 ledger 估算（80.440，`ledger.fee.estimated-rate`）与 mock 实际 `CFEE`（74.383）的差，属于 design.md 5.4.5 每日手续费调整要修正的估算误差，不是丢单；那一轮 8,381 笔订单同样在 mock 中全部存在、成交量一致。

**通过。**

### 告警"Scaled to maximum"演练（第 2 轮）

压测前用 `helm upgrade --reuse-values --set services.gateway.autoscaling.maxReplicas=2` 把 gateway 的上限调到 2。08:44 gateway 扩到 2 后规则进入 Pending，持续 10 分钟后 08:54:20 变为 Alerting（同时 market-data、strategy 也在最大值上触发，account、ledger、order Pending）；08:55:02 把上限恢复为 3。**通过。** 规则在 `deploy/grafana/provisioning/alerting/alerts.yml`（`kube_horizontalpodautoscaler_status_current_replicas >= ...spec_max_replicas`，10 分钟）。

## 发现与修复

前几轮发现的问题，修复后才跑出上面的结果（细节见 `docs/verification/compatibility.md` P9-T09、`memory.md` P9-T09）：

| 轮次 | 现象 | 原因 | 处理 |
| --- | --- | --- | --- |
| 1 | PostgreSQL 被 OOMKilled 4 次，market-data 被 OOMKilled，压测中止 | 扩容后 171 个数据库连接（每副本 Hikari 10 个空闲）、512 MiB 限额；JVM 堆 75% + 堆外 | 用户决定：k3d 中 Hikari 每副本最多 5、空闲 1，PostgreSQL 1 GiB；JVM `MaxRAMPercentage=50` + 768 MiB。崩溃期间只有 3 笔订单 `LEDGER_UNAVAILABLE` 拒单，账本仍一致 |
| 1 | 空闲的服务也缩不到 1 | CPU 触发器按 requests（100m）的 70% = 70m 计算 | 用户决定：每个 Pod 700m 的绝对值 |
| 1–2 | 缩容后 504 / 503，ledger 2→1→2 抖动 | Nacos 优雅停机等 10 秒，而 LoadBalancer 缓存实例 35 秒，调用方连到已停止的副本 | Nacos `common.yaml` `spring.cloud.loadbalancer.cache.ttl: 5s`；之后缩容没有 `Connection refused` |
| 2 | gateway 被 OOMKilled，它上面的 WebSocket 全断（22.8% 失败） | 堆 399 MiB + Netty 直接内存超过 768 MiB | gateway 单独 1 GiB（第 6 轮前再调到 1280 MiB） |
| 3 | 流量停了 5 分钟、504，gateway 因此被缩容，WebSocket 12.8% 失败 | Envoy 对每个后端默认最多 1024 个连接 / 并行请求，约 1000 个 WebSocket 占满后 API 请求排队到超时 | 入口 Chart 的 `BackendTrafficPolicy` 把上限调到 16384 |
| 4 | 交易员 60% 的单被 R07 拒绝 | 压测只买不卖，BTC 占资产超过 80% | 压测脚本卖、买交替（风控按设计工作） |
| 5 | gateway RSS 968 / 1024 MiB，market-data 716 / 768 MiB；Pod 的 JVM 参数仍是 `MaxRAMPercentage=75` | `install-apps.sh` 的本地镜像标签只按镜像层计算，Jib `jvmFlags` 的变化没有部署出去 | 标签按镜像层 + 镜像配置计算；用户决定 gateway 1280 MiB、market-data 1 GiB |

第 5 轮（下单单独跑）：635,302 个请求、813 请求 / 秒、失败 0；第 4 轮 WebSocket 2000 个连接、失败 0。第 2 轮（修复 LoadBalancer 缓存前）：370,529 个请求、385 请求 / 秒、失败 0.68%（都是缩容时连到已停止副本的 504 / 503 / 500），交易员下单成功率 99.40%。第 3 轮：276,389 个请求，失败 0.83%，交易员下单 99.73%。

## 观察

- **提交排队：** 交易员加策略的下单需求超过 Alpaca 的速率上限时，订单在 `FUNDS_FROZEN` 排队，由令牌桶按约每秒 3 笔提交（每分钟 200 次的 Alpaca 限额）；第 6 轮压测结束后约 6 分钟清空（10:41 → 10:47），没有丢弃。扩容 order 不能提高这个上限（全局令牌桶），这是平台共用一个 Alpaca 账户的限制（design.md 5.6）。
- **内存余量：** 第 6 轮 gateway RSS 峰值 907 MiB（限额 1280 MiB，堆 432 / 618 MiB），market-data 766 MiB（1 GiB，2000 个 WebSocket），其他服务最高 624 MiB（768 MiB）；WebSocket 再多时先看 gateway 和 market-data（`memory.md` P9-T09）。
- market-data 由 WebSocket 连接数驱动：2000 个连接时扩到最大 3（本地阈值每副本 200），第 5 轮没有 WebSocket，保持 1。
- risk 和 audit-service 一直是 1：risk 的 gRPC 速率（约 3 次 / 秒）和审计事件积压都远低于阈值。
