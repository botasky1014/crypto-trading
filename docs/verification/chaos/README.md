# 混沌实验与零停机（P9-T12，关键场景 3 复验）

2026-12-13，一台 Linux aarch64 主机（16 CPU、30 GiB，内核 7.0.0-1021-aws）上的 k3d，不是本机 Mac；入口 https://localhost:8443，Alpaca 为集群里的 alpaca-mock，NetworkPolicy 和 mTLS 打开（P9-T11）。时间都是 UTC。

## 怎么跑

前提：k3d 里中间件、应用、可观测性都已部署，没有 Argo CD（它的自动同步会还原滚动升级的注解和临时的副本数）；`.env.local` 有 `PERF_USER_PASSWORD` 和 `KEYCLOAK_ADMIN_PASSWORD`（压测和推送探针登录用）。

```bash
deploy/k3d/install-chaos.sh
```

安装 Chaos Mesh 2.8.9（命名空间 `chaos-mesh`，没有界面，值在 `deploy/chaos/values.yaml`）；不在 GitOps 里，实验做完后 `deploy/k3d/install-chaos.sh --delete` 删除（含 CRD）。

杀 Leader 之前把 market-data 和 order 的最小副本临时调到 2（design.md 10.4，只在本机的 Helm Release 上改，之后 `install-apps.sh` 会恢复）：

```bash
helm --kube-context k3d-crypto-trading -n ct-app upgrade market-data deploy/helm/apps/market-data --reuse-values --set services.market-data.autoscaling.minReplicas=2
```

```bash
helm --kube-context k3d-crypto-trading -n ct-app upgrade order deploy/helm/apps/order --reuse-values --set services.order.autoscaling.minReplicas=2
```

每个实验都在持续负载下做：一个终端跑压测，另一个终端跑推送探针，第三个终端执行实验（命令见下表），最后按实验输出的 `START` 时间检查一致性。

```bash
PERF_TRADERS=10 PERF_STRATEGIES_PER_TRADER=1 PERF_ORDER_EVERY=10 PERF_GREEDY_ORDERS_PER_SECOND=0 PERF_RAMP_SECONDS=30 PERF_DURATION_SECONDS=3600 ./gradlew :perf:gatlingRun --simulation com.cryptotrading.perf.ScalingSimulation
```

```bash
PERF_PROBE_CLIENTS=10 PERF_PROBE_SECONDS=2400 ./gradlew :perf:pushProbe
```

```bash
deploy/chaos/check-consistency.sh --from <START> --to <结束后约 3 分钟>
```

| 命令 | 实验 |
| --- | --- |
| `deploy/chaos/run.sh leader-kill market-data` / `leader-kill order` | 查 `leader_epoch` 找到持有 Leader 的 Pod，`PodChaos` `pod-kill`（`gracePeriod: 0`，等同崩溃），等新 epoch 出现并输出接管时间 |
| `deploy/chaos/run.sh kafka-failure` | `PodChaos` `pod-failure`：唯一的 Kafka broker（`kafka-dual-0`，控制器兼 broker）60 秒不可用 |
| `deploy/chaos/run.sh order-alpaca-delay` | `NetworkChaos` `delay`：order 到 alpaca-mock 的流量延迟 6 秒，持续 2 分钟（大于下单超时 5 秒） |
| `deploy/chaos/rolling-upgrade.sh` | 按顺序滚动升级 8 个服务（Pod 模板加注解 `crypto-trading/rolled-at`，镜像不变），每个等到完成；order 是金丝雀 Rollout，含 5 分钟分析 |

推送探针（`perf/src/gatling/java/com/cryptotrading/perf/PushProbe.java`）模拟前端：每个客户端用交易员的令牌取票据、连 `wss://…/ws`、订阅 `book:BTC/USD`（alpaca-mock 回放中成交很少，`ticker:` 一分钟只有一两条，订单簿约每 0.5 秒一条），每 15 秒 ping；断开后按前端的退避重连（1 秒起翻倍、±20%）。输出每个客户端的消息数、断开次数、最长间隔和超过上限（`PERF_PROBE_MAX_GAP_SECONDS`，默认 5 秒）的间隔，有超过上限的间隔时退出码为 1。基线（无故障，5 个客户端 1 分钟）：每个 113 条，最长间隔 1.5 秒。

一致性检查（`deploy/chaos/check-consistency.sh`）对时间窗口内创建的订单：

1. 没有停在非终态的订单（默认最多等 300 秒）；
2. 除 `REJECTED_LOCAL` 外每个订单按 `client_order_id` 在 alpaca-mock 中存在（alpaca-mock 和 Alpaca 一样拒绝重复的 `client_order_id`，所以存在就是恰好一笔），成交量和终态一致；
3. 账本：每种资产分录之和为 0，余额等于分录之和，每个订单的成交量等于账本的结算量，终态订单没有仍是 `ACTIVE` 的冻结，Outbox 没有超过 1 分钟未发出的消息；
4. 窗口内 alpaca-mock 产生的每根 1 分钟 K 线都在 `market.bar_1m` 中（行情 K 线不断档）。

## 结果

负载：10 个交易员，每人 1 个运行中的 MA_CROSS，约 100 请求 / 秒、每秒约 1.7 笔市价单；market-data、order 各 2 个副本。

### 实验 1：杀掉 market-data 的 Leader（01:21:35）

- `market-data-5847546cbb-lp5w5`（epoch 50）被杀，`…-lvgqz` 在 01:21:48.8 当选（epoch 51），**13 秒**接管（要求 ≤ 30 秒；锁 TTL 10 秒）。
- K 线：窗口 01:19–01:24:35 内 alpaca-mock 的 30 根 1 分钟 K 线全部在库中（新 Leader 当选后用 REST 回填），**不断档**。
- 订单：413 笔全部 `FILLED`，与 alpaca-mock、账本一致；检查全部通过。
- 推送：订单簿推送停了 7–11 秒（各客户端最后一条在 01:21:38，新 Leader 发出第一条后恢复）：数据源本身在接管期间没有输出，间隔约等于接管时间。连在被杀 Pod 上的 5 个客户端在 01:21:38 断开、约 1 秒后重连成功（其中 1 个第一次重连又被网关发到正在停止的 Pod，01:21:41 再断开一次，随即重连）；整个混沌阶段只有这 6 次断开。

### 实验 2：杀掉 order 的 Leader（01:27:26）

- 成交回报 Leader `order-8694f48c86-zkqjh`（epoch 24）被杀，`…-vql2h` 在 01:27:39.1 当选（epoch 25），**约 13 秒**接管，重新打开成交回报流。
- 订单：窗口 01:25–01:30:26 内 537 笔 `FILLED`、2 笔 `REJECTED_LOCAL`，与 alpaca-mock、账本一致；检查全部通过。
  - 那 2 笔（20277、20278）是被杀的 Pod 在 01:27:28 刚写入（`NEW`）、还没冻结就停止的订单；另一个实例的恢复任务在 01:28:36 发现它们停在 `NEW` 超过 1 分钟，释放冻结（没有）后置为 `REJECTED_LOCAL`（`LEDGER_UNAVAILABLE`），符合 design.md 5.3 的恢复规则，没有丢单，也没有发到 Alpaca。
- 网关：01:28 这一分钟有 21 个 `GET /api/orders` 返回 500（Gatling 的 KO）。被 `kill -9` 的实例来不及从 Nacos 注销，在 Nacos 判定它失联（心跳超时）之前，网关仍会把少量请求发给它。正常停机（滚动升级）时先注销再停止，不会出现这种情况，见下文。

### 实验 3：Kafka 不可用 60 秒（01:33:36–01:34:56）

- broker 01:33:36 停止，60 秒后恢复，01:34:56 就绪。应用 Pod 没有重启。
- Outbox：积压峰值 order `outbox` 262 条、`audit_outbox` 132 条，ledger `outbox` 131 条、`audit_outbox` 125 条；最老的未发消息约 129 秒；发送失败约 660 次（order）、630 次（ledger），全部重试成功，`outbox_stuck_current` 始终为 0。
- 订单：成交回报来自 Alpaca 的流、不经过 Kafka，下单和成交照常；账本结算等 `order.events` 恢复后补上。窗口 01:31–01:37 内 600 笔全部 `FILLED`，与 alpaca-mock、账本一致；35 根 K 线不缺；检查全部通过。
- 推送：订单簿推送经过 Kafka（`md.orderbook`），停了约 86 秒（01:33:36 到 broker 恢复后消费者重新连上）。这是 Kafka 整体不可用时的预期表现，推送连接本身没有断开。

### 实验 4：order → alpaca-mock 延迟 6 秒，2 分钟（01:56:17–01:58:19）

- 下单请求超时（5 秒），order 置为 `UNKNOWN` 且不自己重发：`order_unknown_current` 01:57 起上升，01:59:00 峰值 213；延迟期间恢复任务的查询也超时（`query_failed`，查询超时 3 秒）。
- 延迟解除后恢复任务按 `client_order_id` 查到每一笔（alpaca-mock 在客户端超时后照样创建了订单），交给 `applySnapshot`：02:04:30 `UNKNOWN` 归零（约每分钟 40 笔）。`resubmitted` 和 `not_found` 都是 0：没有一笔被重新提交。
- 订单：窗口 01:56:17–01:59 内 275 笔全部 `FILLED`，每笔在 alpaca-mock 恰好一笔、成交量一致，账本一致；检查全部通过（关键场景 1 在集群中复验）。
- 推送不受影响（order 不在行情推送路径上）。

### 混沌阶段的负载（01:19:50–02:20）

365,089 个请求，失败 22 个（0.006%）：21 个是实验 2 的网关 500，1 个是实验 2 的 `REJECTED_LOCAL`；交易员下单成功率 99.98%（5,978 笔中 1 笔失败），断言通过。

## 零停机：负载下滚动升级全部服务

`deploy/chaos/rolling-upgrade.sh`（02:22:42–02:31:17）在负载（02:20:40–03:01，同样 10 个交易员）和推送探针（10 个客户端，02:21:15–02:56:15）运行时，依次替换全部服务的 Pod（镜像不变，Pod 模板注解变化，与发布新版本走同样的流程）：

| 服务 | 副本 | 用时 | 说明 |
| --- | --- | --- | --- |
| gateway | 3 | 48 秒 | |
| account | 2 | 41 秒 | |
| market-data | 2 | 42 秒 | 旧 Leader 停机时释放锁，新 Pod 在 02:24:53 当选（epoch 52） |
| order | 2 | 4 分 42 秒 | 金丝雀 Rollout：一半副本 → 5 次分析通过 → 全部；成交回报 Leader 两次交接，最后 02:29:54 在新版本上（epoch 27） |
| risk | 1 | 17 秒 | `maxSurge: 1`、`maxUnavailable: 0` |
| ledger | 2 | 42 秒 | |
| strategy | 1 | 22 秒 | 新 Pod 在 02:30:55 接管全部 10 个运行中的策略（快照 + 补读） |
| audit-service | 1 | 21 秒 | |

- **请求：** 243,441 个请求，**失败 0**（p99 22 ms，最长 2.8 秒）；交易员下单 100% 被接受。正常停机时 Pod 先从 Nacos 注销、等待后才停止接收请求（P9-T09 的 `preStop` 和负载均衡缓存 5 秒），网关和内部调用方没有打到已停止的实例。
- **推送：** 10 个客户端共断开 23 次（gateway 的 Pod 被替换时 02:23:50–02:24:21，market-data 的 02:24:53、02:25:13；另有 1 次在 02:21:15 探针刚启动时），每次约 1 秒后重连并重新订阅；**最长间隔 4.5 秒，没有超过 5 秒的间隔**，探针退出码 0。
- **订单：** 升级期间（02:22:42–02:31:17）866 笔、整个负载期间（02:20–03:01）4,094 笔，全部 `FILLED`，按 `client_order_id` 与 alpaca-mock 一致，成交量与账本结算量一致，冻结全部关闭，Outbox 没有积压；**没有订单丢失**。
- **K 线：** 02:20–03:01 alpaca-mock 的 205 根 1 分钟 K 线全部在库中。
- **对账恒等式：** 检查结束时（负载已停）alpaca-mock − 账本的差额为 BTC −0.510412153060、USD 23524.067856787296。实验前 01:00 的对账运行（run 16）是 BTC −0.510414572、USD 23514.299129268611（alpaca-mock 在 00:36 重启过，账户在内存里，差额是重启留下的固定偏移）。两者之差 BTC 0.000002418940、USD 9.768727518685，与这段时间账本估算的手续费减去 alpaca-mock 实际收取的手续费（CFEE 活动）**逐位相等**：账本 0.003063049 BTC / 151.435385428 USD，alpaca-mock 0.003060630060 BTC / 141.666657910 USD（账本每笔向上取整到最小单位，mock 不取整）。这部分由每日手续费调整（`FeeAdjustJob`）记入 PLATFORM；除此之外实验和升级没有造成任何差额。03:00 的定时对账在负载下正常完成（只有上述两项偏移）。
- Pod 没有重启。

## 发现与修复

- **NetworkChaos 在没有 iptables-legacy 的内核上不能用**：chaos-daemon 镜像（Debian）的 `iptables` 默认指向 legacy 后端，本机内核（Ubuntu 7.0）没有 `ip_tables` 模块，只有 nf_tables；每个 NetworkChaos 都报 `can't initialize iptables table 'filter'`，而恢复也同样失败，实验的 finalizer 删不掉。`install-chaos.sh` 给 DaemonSet 加了 `postStart`，启动时 `update-alternatives` 换成 `iptables-nft`；`run.sh` 在注入没有成功时立即删除实验并报错，不再空等 2 分钟。
- **`target` 选 alpaca-mock 的 Pod 不起作用**：NetworkChaos 的 `target` 按 Pod IP 匹配，而 order 经 Service 访问 alpaca-mock，在 order 的网络命名空间里目的地址还是 ClusterIP（kube-proxy 在节点上才转换），延迟注入成功却一笔都没延迟。改成 `externalTargets` 写 Service 的 ClusterIP（`run.sh` 填入）。
- **对账在 Alpaca 令牌不足时失败：** 02:00 的定时对账报 `No Alpaca rate limit token after 5 requests (priority BACKGROUND)`：实验 4 之后恢复任务正在查询 200 多笔 `UNKNOWN` 订单，加上负载的下单，后台优先级拿不到令牌。这是令牌桶的设计（后台让给下单和系统查询），下一次（03:00）正常完成；没有修改。
