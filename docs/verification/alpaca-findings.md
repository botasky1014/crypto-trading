# Alpaca 模拟盘实测（P2-T09）

用 `alpaca-probe --target=paper` 在真实模拟盘上验证 design.md 的假设（A1–A3、A5）和待定问题（Q2–Q6、Q8、Q11）。每项写明现象、证据、结论和对设计的影响。验证期间没有其他环境连接模拟盘（只运行了 Compose `core` 和 `mock`）。

- 账户：模拟盘 `PA3W0ZBZ7`（2026-12-06 创建）
- 日期：2026-12-06（Q5 的手续费要到次日查看）

## 汇总

| 编号 | 内容 | 结论 | 与设计 |
| --- | --- | --- | --- |
| A1 / Q2 | 同一 Key 的第二条行情连接 | 第二条收到 `406 connection limit exceeded`，第一条不受影响 | 一致 |
| A2 / Q2 | 同一账户的第二条成交回报连接 | **允许**：两条都授权成功，第一条没有被断开；两条收到完全相同的事件 | **不一致**；按 design.md Q2 保留 Leader（用户确认） |
| A3 / Q3 | REST 限流 | 每分钟 200 次；交易 API 和行情 API 各自计数 | 数值一致；"各自计数"是新信息 |
| A5 / Q4 | 初始权益 | 现金 100,000 USD，权益 100,000 | 一致；能否调整待用户在网页控制台确认 |
| Q6 | 免费行情额度 | 5 个交易对 × 4 个频道连续 10 分钟没有任何错误或限制；P3-T12 中 market-data 连续运行 30 分钟同样没有 | 一致（默认 5 个交易对可行） |
| — | 5 个默认交易对 | 全部 `active`、可交易；数量和价格的最小变动单位都是 1e-9；最小下单量约等于 1 美元 | 一致 |
| Q8 | 成交回报事件 | 实际收到 `pending_new` → `new` → `fill`，以及 `canceled`；完整列表以文档的 17 种为准 | 一致（多了 `pending_new` 一步） |
| Q11 | 本账户买卖单能否互相成交 | **不能**：限价单与本账户反向挂单价格交叉时被拒（403 `potential wash trade detected. use complex orders`）；市价单不受影响 | 触发停止条件；用户决定方案 ①（风控 R08） |
| Q5 | 手续费 | **收取**：吃单 0.25%，成交时立即从收到的资产里扣（买入扣币，卖出扣 USD）；`CFEE` 活动当天还没有，次日再查 | 设计已"先估后调" |
| — | 最小下单金额 | 买单成本低于 10 USD 被拒（403 `cost basis must be >= minimal amount of order 10`）；9.48 USD 的卖单被接受 | 新信息，P5 校验要用 |

## A1 / Q2：行情 WebSocket 连接数

- **方法**：`stream-market BTC/USD 50` 运行 15 秒后，用同一个 Key 再运行 `stream-market ETH/USD 20`。
- **现象**：
  - 第二条：服务端发 `connected` 后，认证时返回 `[{"T":"error","code":406,"msg":"connection limit exceeded"}]`。starter 按退避重连（0.9s、2s、4.7s、6.4s…），每次都是 406，直到命令结束。
  - 第一条：48 秒内一直正常，没有断开或重连，共收到 1 条订单簿快照、877 条订单簿增量、410 条报价、1 条成交、1 根 K 线。
- **结论**：同一个 Key 只能有一条行情连接，**后来的被拒绝，已有的不受影响**。和 A1 一致。
- **影响**：无。market-data 的 Leader 持有唯一连接（design.md 5.2.2）。starter 对 406 一直重连是合理的：Leader 切换时旧连接可能还没断开。alpaca-mock 的行为与此相同。

## A2 / Q2：成交回报 WebSocket 连接数

- **方法**：`stream-trades 45` 运行 15 秒后，再运行 `stream-trades 20`。
- **现象**：两条都收到 `authorization: authorized` 和 `listening: [trade_updates]`。第一条在第二条连接、断开期间都没有断开，也没有错误。
- **结论**：**同一账户可以同时有多条成交回报连接**，和 A2 "只保持一条" 不一致。两条是否都收到相同的事件，在下单验证时再看（见 Q8）。
- **影响**：design.md Q2 已经规定"若允许多连接，Leader 机制仍保留"，所以不需要改结构：order 仍只由 Leader 持有连接，避免重复处理和重复的 Alpaca 请求。alpaca-mock 的成交回报流本来就没有限制连接数（`mock.streams.trade-updates-connections-per-key = 0`），不用修改。

## A3 / Q3：REST 限流

- **方法**：`alpaca-probe rate-limit`（本任务新增的只读命令），分别向交易 API（`GET /v2/account`）和行情 API（`GET /v1beta3/crypto/us/latest/quotes`）各发一次请求，查看响应头。
- **现象**：两个响应都有 `x-ratelimit-limit: 200`、`x-ratelimit-remaining: 199`、`x-ratelimit-reset: <Unix 秒>`。先请求交易 API，再请求行情 API，后者的 remaining 仍是 199。
- **结论**：限流按 Key 计算，每分钟 200 次。**交易 API 和行情 API 似乎各自计数**（各有 200 次），不是共用一个额度。没有做连续请求触发 429 的测试，响应头已经足够说明数值。
- **影响**：starter 的全局桶为 180 次/分钟（留 10% 余量），和 A3 一致。现在行情 REST 也从同一个全局桶扣令牌，所以实际是偏保守的。可以按 API 拆成两个桶，但目前行情 REST 只在补历史 K 线时使用，请求很少，**建议暂不调整**，P3 有需要时再考虑。

## A5 / Q4：账户初始权益

- **方法**：`alpaca-probe account`。
- **现象**：`cash 100000`、`equity 100000`、`last_equity 100000`、`buying_power 200000`（股票保证金 2 倍）、`non_marginable_buying_power 100000`（加密货币不能用保证金），状态 `ACTIVE`，`crypto_status ACTIVE`，没有持仓和挂单。
- **结论**：初始权益 10 万美元，和 A5 一致。加密货币的购买力看 `non_marginable_buying_power`，不是 `buying_power`。
- **影响**：按每人 1,000 USD 约可容纳 100 个用户，和设计一致。ledger 的资金池对账以 `cash` / `non_marginable_buying_power` 为准（P4 实现时注意）。**能否重置、可选金额**要在 Alpaca 网页控制台确认，见下方"待确认"。

## 5 个默认交易对

- **方法**：`alpaca-probe assets BTC/USD ETH/USD SOL/USD LTC/USD DOGE/USD`。

| 交易对 | status | tradable | min_order_size | min_trade_increment | price_increment | asset id |
| --- | --- | --- | --- | --- | --- | --- |
| BTC/USD | active | true | 0.000022899 | 0.000000001 | 0.000000001 | 276e2673-764b-4ab6-a611-caf665ca6340 |
| ETH/USD | active | true | 0.000731853 | 0.000000001 | 0.000000001 | a1733398-6acc-4e92-af24-0d0667f78713 |
| SOL/USD | active | true | 0.016923337 | 0.000000001 | 0.000000001 | 9226ef75-ba41-4a4b-a1b4-96e1a1b818f0 |
| LTC/USD | active | true | 0.030835646 | 0.000000001 | 0.000000001 | 19c466e7-e8f7-43e0-a8c5-f17ec9f5de8d |
| DOGE/USD | active | true | 22.940515243 | 0.000000001 | 0.000000001 | 03e005f7-4bfc-4616-b1b0-225dd64074fa |

- **结论**：5 个交易对都可交易。数量和价格的最小变动单位都是 1e-9；最小下单量是非整数，按当时价格折算都约等于 1 美元（BTC：0.000022899 × 约 44,930 ≈ 1.03 USD），说明 Alpaca 会随价格调整。
- **影响**：
  - 下单前的最小量校验不能写死，要按 `assets` 的结果（定时刷新或缓存）判断；或者按"约 1 美元"的金额判断。P5 下单校验实现时处理。
  - 数量、价格按 9 位小数截断（`Decimals.roundDown`）。
  - alpaca-mock 的默认交易规则已改为这些值（`MockProperties`，P2-T07 时是示意值）。

## 下单验证（2026-12-06 11:03–11:06 UTC，经用户确认的清单）

全程后台开着两条 `stream-trades`（A2）。BTC/USD 当时约 45,100–45,260 USD。

| 步骤 | 命令 | 结果 |
| --- | --- | --- |
| 1 | `order-market BTC/USD buy --notional 20` | 成交 0.000434048 BTC @ 45,175.54（价值 19.61 USD）；持仓 0.000432962 |
| 2 | `order-limit BTC/USD sell 0.0002 47413 gtc` | 挂单（`new`） |
| 3 | `order-limit BTC/USD buy 0.0002 47413 gtc` | 被拒：403 `cost basis must be >= minimal amount of order 10`（9.48 USD） |
| 3' | `order-limit BTC/USD buy 0.00022 47413 gtc`（用户确认改为 0.00022） | 被拒：403 `potential wash trade detected. use complex orders` |
| 4 | `order-cancel` 第 2 步的卖单 | `canceled` |
| 5 | `order-market BTC/USD sell --qty 0.000432962` | 成交 @ 45,263.9；持仓清零 |

结束时：没有持仓，没有挂单，现金 99,999.94 USD（比初始少 0.06 USD：点差和两次 0.25% 手续费）。`FILL` 活动两条；`CFEE`、`FEE` 当天为空。

### Q8：成交回报事件

- 证据（两条连接收到的 9 条事件完全相同，`diff` 无差异）：
  - 市价买：`pending_new` → `new` → `fill`（带 `price`、`qty`、`position_qty`，同一毫秒内）
  - 限价卖：`pending_new` → `new`；撤单后 `canceled`
  - 市价卖：`pending_new` → `new` → `fill`，`position_qty` 0
  - 被拒的订单（第 3 步）没有任何事件：REST 直接 403，订单不存在。
- 结论：和文档一致。**`pending_new` 是单独的一条事件**，在 `new` 之前。完整的事件类型以官方文档的 17 种为准（starter 的 `TradeUpdateEvent` 已全部列入）；部分成交没能用这么小的数量触发，以 alpaca-mock 和文档为准。
- 影响：order 服务处理 `pending_new` 时只记录、不改变状态（订单在 Alpaca 受理即可视为已提交）；Alpaca 拒绝下单时只有 REST 的 4xx，不会有 `rejected` 事件。alpaca-mock 已补上 `pending_new`。

### Q11：本账户的买卖单能否互相成交

- 现象：本账户在 47,413 挂着 0.0002 BTC 的卖单时，同价的买单（0.00022 BTC）被 Alpaca 拒绝：`HTTP 403, code 40310000, potential wash trade detected. use complex orders`。卖单不受影响，仍然挂着。
- 结论：**Alpaca 有自成交防护**：新订单如果会和本账户的反向挂单成交，直接被拒。平台所有用户共用一个账户，所以**一个用户的挂单会挡住另一个用户的交叉订单**。
- 影响：触发 P2-T09 的停止条件（design.md Q11："如被拒，风控增加'同一交易对不允许平台内买卖价交叉'规则（届时另行决策）"），见"待决定"。
- 补测（见下文）：本账户有卖出挂单时，**市价买单不会被拒**。

### Q5：手续费

- 现象：第 1 步按金额 20 USD 买入，成交 0.000434048 BTC，持仓却是 0.000432962，差 0.000001086 BTC = 成交量的 0.25%。卖出后现金少 0.06 USD，与两次 0.25% 手续费加点差相符。`activities --type CFEE` 当天为空。
- 结论：**模拟盘收取加密货币手续费**，吃单 0.25%（第 1 档），在成交时就从收到的资产里扣除；`CFEE` 活动按文档在日终汇总入账（次日查看确认）。
- 影响：ledger 按成交回报里的 `position_qty` / 实际到账数量记账，不能假设"买入数量 = 成交数量"。alpaca-mock 的默认手续费（挂单 0.15%、吃单 0.25%，成交时扣）与此一致。

### 其他发现

- **最小下单金额**：买单成本（数量 × 限价）低于 10 USD 被拒（403 `cost basis must be >= minimal amount of order 10`）；9.48 USD 的卖单被接受。`assets` 的 `min_order_size`（约 1 USD）不是实际门槛。影响：P5 的下单校验对买单按 10 USD 判断；alpaca-mock 已加上同样的规则。
- **按金额下单**：`notional 20` 实际只花了 19.61 USD（= 20 / 1.02），Alpaca 似乎预留了约 2% 的价格余量。影响：按金额下单时，用户实际花费会比填写的金额少约 2%，ledger 按实际成交结算即可。alpaca-mock 没有模拟这一点。
- **活动里的交易对写法**：`FILL` 活动是 `BTC/USD`（带斜杠），文档里的 `CFEE` 示例是 `ETHUSD`（不带）；持仓是 `BTCUSD`。alpaca-mock 的 `FILL` 已改为带斜杠。

## Q6：免费行情额度（同时是回放录制）

- **方法**：`record BTC/USD,ETH/USD,SOL/USD,LTC/USD,DOGE/USD 10 recordings/replay-default.jsonl.gz`（10:59:17–11:09:16 UTC），一条连接同时订阅 5 个交易对的成交、报价、订单簿、分钟 K 线。
- **现象**：订阅确认包含全部 5 × 4 项；10 分钟内没有 `error` 消息、没有断开。共 51,987 行：订单簿 50,172 条（快照 5、增量 50,167）、报价 22,285、成交 28、K 线 50（每个交易对每分钟 1 根）。按交易对：BTC 的订单簿 44,779、报价 20,448，远多于其他（DOGE 订单簿 913、报价 304，10 分钟内没有成交）。
- **结论**：免费额度支持 5 个交易对的全部 4 个频道，没有观察到限制。和 Q6 的默认值一致。
- **影响**：market-data 的消息量以 BTC 的订单簿为主，约 75 条/秒（峰值更高），P3 处理订单簿增量时要按这个量级考虑（合并、限频推送）。

## Q6 补充：market-data 连真实行情 30 分钟（P3-T12，2026-12-07）

- **方法**：停掉 alpaca-mock，market-data（单实例，`ALPACA_TARGET=paper`，Key 来自 Vault）连模拟盘行情流，订阅 5 个默认交易对的成交、报价、订单簿、分钟 K 线。从 03:13:30 到 03:43:37 UTC，每 30 秒读一次 Prometheus 指标。同一时间没有其他环境连接模拟盘。
- **现象**：
  - 30 分钟内没有 `error` 消息、断开或重连（`md_ws_reconnect_total` 一直为 0），一直是 Leader，服务日志中没有 ERROR。
  - 行情流收到订单簿 50,528 条（28.1 条/秒）、报价 21,915 条（12.2 条/秒）、成交 75 笔、分钟 K 线 150 根（5 个交易对 × 30 分钟，一根不少）。
  - 按交易对（发出的消息）：BTC 报价 9.8 条/秒，订单簿推送 1.7 次/秒（已按 200ms 合并）；ETH 报价 1.1 条/秒；SOL、LTC、DOGE 各 0.4～0.6 条/秒；成交 BTC 55 笔、ETH 12、SOL 8，LTC 和 DOGE 为 0。
  - REST：启动时回填 24 小时分钟 K 线，5 个交易对各一次请求（每次 1,439 根）；订单簿校验每 5 分钟一次。03:26:40 有一次 `latest/orderbooks` 连接失败（`ConnectException`），客户端 0.1 秒后自动重试成功，没有出现 429。
  - 进程 RSS 215 MB，堆 115 MB。
- **结论**：免费额度支持 5 个交易对的全部 4 个频道持续运行 30 分钟，没有观察到限制，和 Q6 的默认值一致。这次 BTC 订单簿消息量约是 P2-T09 录制时（约 75 条/秒）的三分之一，消息量随市场活跃程度变化。
- **价格一致性**：页面的 BTC 订单簿前 3 档和 `alpaca-probe --target=paper book BTC/USD`（REST，相隔 1 秒）逐档一致，价格和数量都相同；最新价与 Redis `md:last` 一致。

## 订单簿增量没有 `r` 字段（P2-T07 遗留问题）

- 录制文件里 5 条快照带 `"r": true`，**50,167 条增量全部不带 `r`**。
- P2-T07 时已按"缺少 `r` 即为增量"修复了 starter 的 `OrderbookUpdate`，这次确认修复是必要的；之前文档里"可能不带 `r`"的说法改为确定。

## 回放文件

- `tools/alpaca-mock/src/main/resources/replay/replay-default.jsonl.gz`，1.8 MB（低于 10 MB 的停止线），即上面的 10 分钟录制。原件在 `recordings/`（不提交）。
- `scripts/dev.sh up mock` 后 mock 从这个文件回放：`/admin/replay` 显示在运行；`alpaca-probe book BTC/USD` 有 100 多档；`stream-market BTC/USD,DOGE/USD 5` 收到快照、增量和报价，时间平移到当前。

## 待确认 / 待决定

1. ~~Q11~~、~~A2~~：已由用户决定（见下文"决定"）。
2. **A5 / Q4**：模拟账户能否重置、可选的初始金额，需要用户在 Alpaca 网页控制台（Paper 账户设置）里确认。
3. **Q5**：次日（2026-12-07）用 `activities --type CFEE` 查看手续费活动是否入账（只读）。

## Q11 补测：有卖出挂单时的市价买单（2026-12-06 11:17–11:21 UTC，经用户确认）

| 步骤 | 命令 | 结果 |
| --- | --- | --- |
| 1 | `order-market BTC/USD buy --notional 20` | 成交 0.000434954 @ 45,092.138 |
| — | （本机网络中断约 2 分钟，暂停；恢复后先确认没有多余的订单和成交） | |
| 2 | `order-limit BTC/USD sell 0.0002 47366 gtc`（卖一 × 1.05） | 挂单（`new`） |
| 3 | `order-market BTC/USD buy --notional 10` | **成交** 0.000217619 @ 45,057.9，没有被拒；第 2 步的卖单仍挂着 |
| 4 | 撤销第 2 步的卖单；`order-market BTC/USD sell --qty 0.00065094` | `canceled`；持仓清零 |

- 结论：Alpaca 按**价格**判断交叉。市价买单按当时的卖价成交，低于本账户挂的卖价，所以不算自成交。平台里需要拦截的只有"限价与本账户反向挂单交叉"的情况。
- 结束时没有持仓和挂单，现金 99,999.72 USD（两轮验证合计少 0.28 USD：点差和手续费）。
- 另外：按金额 10 USD 的买单被接受（实际花了 9.81 USD = 10 / 1.02），说明 10 USD 下限按填写的金额判断。

## 决定（用户，2026-12-06）

- **A2**：允许多条成交回报连接，按 design.md Q2 **保留 Leader 独占连接**，不改结构。
- **Q11**：选方案 ①，**下单前在平台内检查价格交叉**：风控新增 R08，同一交易对上，新买单限价 ≥ 平台内最低卖挂单价、或新卖单限价 ≤ 最高买挂单价时拒绝，返回明确的错误码；市价单不检查。Alpaca 仍返回 wash trade 的 403 时，订单置为 REJECTED 兜底。已写入 design.md 5.5（R08）和待定问题表 Q11，P5 实现；挂单价格的数据来源在 P5 确定。
- alpaca-mock 已实现同样的自成交防护（限价单与本账户反向挂单交叉时返回同样的 403），集成测试可以覆盖这个兜底路径。

## P5-T12：整条交易链路连真实模拟盘（2026-12-08 12:52–12:56 UTC，经用户确认的清单）

ledger、market-data、order 用 `ALPACA_TARGET=paper` 启动，alpaca-mock 停止。开始前 order / ledger / account 的业务表已清空（用户决定），PLATFORM 从模拟盘初始化为 USD 99,999.72，没有持仓和挂单。浏览器里用 admin 下单（用户决定，代替 alice）。

| 步骤 | 平台订单 | 本地结果 | Alpaca（`order-get`） |
| --- | --- | --- | --- |
| 1 | 市价买 BTC/USD，金额 20 USD，GTC | `ct-37` `FILLED`，两笔成交 0.000213037 @ 47,728.87 + 0.00019775 @ 47,739.56，累计 0.000410787，均价 47,734.016091527 | `filled`，0.000410787 @ 47,734.016091527 |
| 2 | 限价买 0.0003 BTC @ 45,340，GTC | `ct-38` `ACCEPTED`，冻结 13.636005 USD；页面撤单 → `CANCELED`，冻结全部释放 | `new` → `canceled` |
| 3 | 市价卖 0.000409759 BTC，GTC | `ct-39` `FILLED`，0.000409759 @ 47,608.6 | `filled`，0.000409759 @ 47,608.6 |

结束时 Alpaca 没有持仓和挂单，现金 99,999.57。

- **手续费按每笔成交向上取整到 1e-9：** 第 1 步成交 0.000410787 BTC，持仓 0.000409759，即手续费 0.000001028。两笔成交各按 0.25% 计算后向上取整到 1e-9，分别是 0.000000533（0.000213037）和 0.000000495（0.00019775），合计正好 0.000001028；对总量取整只有 0.000001027。所以 **Alpaca 按每笔成交向上取整到最小单位**。当时 ledger 的估算不取整，记 0.0000010269675，用户的 BTC 比 Alpaca 多 1.0325e-9。之后 ledger 改为同样的取整（用户决定，2026-12-08，见 design.md 5.4.5）。
  - 影响 1：用户如果卖出账本显示的全部 BTC（0.00040976），会比 Alpaca 的持仓多 1e-9。本次按 Alpaca 的持仓卖出（用户决定），账本里给 admin 留下了 1.0325e-9 BTC。
  - 影响 2：对账出现 BTC 差异 −1.0325e-9，超过容差 1e-9。
  - 设计中的每日手续费调整（design.md 5.4.5 第 2 步：拉取 `CFEE`、记 `FEE_ADJUST`）会修正这类差额，但目前计划里还没有对应任务。（2026-12-10：已由 P8-T09 实现，按日、资产比较，差额记 PLATFORM。）
  - USD：Alpaca 的现金只有两位小数（买入后 99,980.11，卖出后 99,999.57），成交金额和卖单手续费都按分记账，具体怎么取整无法从这两个数确定。
- **按金额买入：** 20 USD 实际花费 19.6085 USD（≈ 20 / 1.02），和 P2-T09 的发现一致。平台冻结 20.05，按实际成交结算后释放了 0.4415。
- **成交回报：** 第 1 步的市价单拆成两笔成交，`order_fill` 按 `execution_id` 记了两笔，和 Alpaca 的累计量、均价一致。
