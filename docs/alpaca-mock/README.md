# alpaca-mock

alpaca-mock 在开发、集成测试和 CI 中代替 Alpaca 加密货币模拟盘（design.md 5.8，P2-T07）。代码在 `tools/alpaca-mock`，是一个 Spring Boot 应用，所有状态都在内存里。

- REST（交易 API、行情 API、管理接口 `/admin`）：**8099**
- 两个 WebSocket 流：**8098**（两个端口其实都提供全部接口，8098 是约定的 WebSocket 端口）
- 启动：`scripts/dev.sh up mock`（先用 Jib 构建 `crypto-trading/alpaca-mock:dev`，`linux/arm64`），也可以 `./gradlew :tools:alpaca-mock:bootRun`

服务连 mock 时这样配置 starter（`localhost` 和 `alpaca-mock` 都在 `alpaca.mock-hosts` 里，live 保护会放行）：

```yaml
alpaca:
  trading-url: http://localhost:8099
  data-url: http://localhost:8099
  market-data-stream-url: ws://localhost:8098/v1beta3/crypto/us
  trade-updates-stream-url: ws://localhost:8098/stream
```

## 实现方式

REST 部分没有用 WireMock（P2-T07 评估，用户选定 Spring MVC）：WireMock 的有状态场景只能在几个固定状态之间切换，存不下订单、成交和账户数据；用自定义扩展虽然能做，但每个接口还是要自己写 Java，而且要和 Spring 管理的撮合引擎手工连接。现在 REST、撮合、两个 WebSocket 在同一个应用里，共享同一份内存状态。WireMock 只用于 starter 的单元测试。

## 交易 API（`/v2`）

| 接口 | 说明 |
| --- | --- |
| `GET /v2/account` | 现金、购买力（现金减去未成交买单占用）、权益（持仓按订单簿中间价估值，没有行情时按成本价） |
| `GET /v2/assets`、`GET /v2/assets/{symbol 或 id}` | 5 个默认交易对；交易对可以写成 `BTC%2FUSD`、`BTCUSD`、`BTC-USD`（Tomcat 配置为透传编码后的斜杠） |
| `POST /v2/orders` | 市价单 / 限价单，`gtc` / `ioc`，按数量或金额（金额只限市价单），见下方"下单校验" |
| `GET /v2/orders`（`status` = open / closed / all，`limit`，`direction`，`symbols`） | |
| `GET /v2/orders/{id}`、`GET /v2/orders:by_client_order_id?client_order_id=` | |
| `DELETE /v2/orders/{id}` | 204；已成交或已撤销返回 422，不存在返回 404 |
| `GET /v2/positions` | 交易对写成 `BTCUSD`（和 Alpaca 一样不带斜杠） |
| `GET /v2/account/activities[/{type}]` | `FILL`（交易对带斜杠，如 `BTC/USD`）和 `CFEE`（不带斜杠），按时间倒序，`page_size`、`page_token`、`after`、`until` |

- 数字都是 JSON 字符串（`"qty": "0.02"`），和 Alpaca 交易 API 一致；错误体是 `{"code": ..., "message": "..."}`：400（`40010000`）、401（`40110000`）、403 余额不足（`40310000`）、404（`40410000`）、422 校验失败（`42210000`）、429（`42910000`）。
- `POST /v2/orders` 的响应是**刚受理时**的订单（`pending_new`，未成交），撮合在同一个请求里立即进行，所以紧接着查询可能已经是 `filled`。这和 Alpaca 的顺序一致：响应在前，成交回报在后。
- **API Key**：默认（Compose）不检查，`curl` 直接就能用。设置 `mock.auth.key-id` / `mock.auth.secret-key` 后，REST 需要 `APCA-API-KEY-ID` / `APCA-API-SECRET-KEY` 请求头，流的认证也要用这个 Key（测试里这样用）。

### 下单校验

- `symbol`、`side`、`type`、`time_in_force` 必填且合法；`qty` 和 `notional` 只能填一个；限价单必须有 `limit_price`；市价单不能有 `limit_price`；`stop_price` 不支持。
- `qty` ≥ `min_order_size` 且是 `min_trade_increment` 的整数倍；`limit_price` 是 `price_increment` 的整数倍（Alpaca 文档的 "sub-penny increment" 错误）。真实模拟盘是否同样严格，P2-T09 用 `alpaca-probe` 验证后再调整。
- **自成交防护**：限价单与本账户同一交易对的反向挂单价格交叉（买价 ≥ 自己的卖挂单价，或卖价 ≤ 自己的买挂单价）时返回 403 `potential wash trade detected. use complex orders`；市价单不检查（P2-T09 实测）。
- 买单的成本（数量 × 限价，或按金额，或按卖盘估算）低于 10 USD 时返回 403 `cost basis must be >= minimal amount of order 10`（P2-T09 实测；卖单没有这个限制）。
- `client_order_id` 不填时自动生成；最长 128 个字符；**重复时返回 422 `client_order_id must be unique`**（`/admin/reset` 后可以再用）。
- 余额：买单占用现金（限价单按 `qty × limit_price`，市价单按当前卖盘估算的金额，金额单按 `notional`），卖单占用持仓数量；不够时返回 403 `insufficient balance for USD (requested: …, available: …)`。没有行情时，按数量下的市价买单和按金额下的卖单无法估算，返回 422。

## 撮合

- 订单簿来自回放（或 `/admin/orderbooks`）。**新订单是吃单方**，从对手盘最优价开始逐档成交，成交价是各档价格，可以跨多档部分成交；剩下的限价单挂着，之后**订单簿更新穿过限价时按限价成交（挂单方）**。
- 市价单 `gtc`：吃不完的部分留着，有新的对手盘时继续成交（仍按档位价格）；`ioc`：吃不完的部分立即撤销。金额单花到剩余金额不够买一个最小单位时结束。
- 成交从 mock 自己的订单簿副本里扣掉流动性，直到行情更新该档位为止。所以同一档的流动性不会被重复成交。
- 手续费（`mock.fees`，默认挂单 15、吃单 25 个基点，取自 Alpaca 公布的第 1 档费率；P2-T09 实测模拟盘同样在成交时扣 0.25% 吃单费）：买入时从买到的币里扣（`CFEE` 活动，`qty` 为负），卖出时从 USD 里扣（`net_amount` 为负）。Alpaca 在每天结束时汇总入账，mock 每次成交立即生成一条。
- 交易规则（`mock.assets`）是 P2-T09 从模拟盘读到的值：数量、价格的最小变动单位 1e-9，最小下单量约 1 USD（快照）。
- 初始账户（`mock.account`）：现金 100,000 USD，持仓 0.5 BTC（成本 95,000）、5 ETH（成本 3,500）。

## 行情 API（`/v1beta3/crypto/us`）

`GET latest/orderbooks`、`GET latest/quotes`、`GET bars`（只有 `1Min`，来自回放的 K 线，每个交易对最多保留 20,000 根，`page_token` 分页）。数字是 JSON 数字，和 Alpaca 行情 API 一致。

## WebSocket

- **行情流** `ws://localhost:8098/v1beta3/crypto/us`：协议同 Alpaca（连接后发 `connected`，`auth`，`subscribe` / `unsubscribe` 四个频道，支持 `*`）。订阅订单簿时先发该交易对的整本快照（`r: true`），之后是回放里的增量（原样转发）。同一个 Key 只允许一条已认证的连接，第二条收到 `406 connection limit exceeded` 并被关闭（Alpaca 文档中的错误码；`mock.streams.market-data-connections-per-key`）。
- **成交回报流** `ws://localhost:8098/stream`：`auth`（也支持旧的 `authenticate`）→ `listen` → `trade_updates`，和模拟盘一样用**二进制帧**。事件有 `pending_new`、`new`、`partial_fill`、`fill`、`canceled`（和模拟盘一样，受理时先发 `pending_new` 再发 `new`），成交事件带 `price`、`qty`、`position_qty`、`execution_id`。同一账户的连接数暂不限制，等 P2-T09（A2）的结论。

## 管理接口（`/admin`，不需要 Key，请求体总是按 JSON 解析）

| 接口 | 作用 |
| --- | --- |
| `POST /admin/reset` | 恢复初始状态：账户、订单、活动、行情数据、故障设置全部清空，回放从头开始。已有的 WebSocket 连接保留。测试之间调用。 |
| `GET /admin/faults` / `POST /admin/faults` / `DELETE /admin/faults` | 查看 / 设置 / 清除故障。POST 替换全部设置，没写的字段为关闭。 |
| `POST /admin/faults/disconnect` | 立即关闭 WebSocket 连接（关闭码 1001），`{"stream": "market-data" \| "trade-updates" \| "all"}`，默认 all；返回关闭的连接数 |
| `POST /admin/orderbooks` | 设置一个交易对的整本订单簿：`{"symbol": "BTC/USD", "bids": [{"p": 97000, "s": 1}], "asks": [...]}`。作为快照推送给订阅者（附带报价），并撮合挂着的订单。测试用它制造"价格穿越"。 |
| `GET /admin/replay` | 回放状态：文件、倍速、是否在运行、已回放行数、循环次数、最后的错误 |

故障字段（比例取 0 到 1；1 表示每次都发生，测试用它得到确定的结果）：

| 字段 | 作用 |
| --- | --- |
| `rate429` | REST 请求（`/v2`、`/v1beta3`）按比例返回 429 |
| `delay_ms` | 每个 REST 请求先等待这么多毫秒（先读完请求体再等待：客户端在等待中超时，下单请求照样执行，用来制造"超时但已受理"，P5-T04） |
| `drop_rate` | 成交回报按比例丢弃（订单状态照常变化，只是不推送） |
| `duplicate_rate` | 成交回报按比例重复发送一次 |
| `reorder_rate` | 成交回报按比例扣住，等下一条发出后再发（下一条迟迟不来时，最多扣 `mock.streams.reorder-max-hold`，默认 1 秒） |
| `reject_rate` | 新订单（`POST /v2/orders`）按比例直接拒绝：403、`code` 40310000，不创建订单（P5-T04，模拟 Alpaca 拒单） |

```bash
curl -X POST localhost:8099/admin/faults -d '{"rate429":1.0}'   # 之后 REST 请求全部 429
curl -X DELETE localhost:8099/admin/faults
curl -X POST localhost:8099/admin/faults/disconnect -d '{"stream":"trade-updates"}'
```

## 回放

- 文件格式见 [replay-format.md](replay-format.md)。默认文件 `classpath:replay/replay-default.jsonl.gz`（`tools/alpaca-mock/src/main/resources/replay/`，1.8 MB）是 P2-T09 从模拟盘录制的 10 分钟：5 个交易对的成交、报价、订单簿、分钟 K 线（2026-12-06 10:59–11:09 UTC），默认循环回放。
- 换文件或倍速：`MOCK_REPLAY_FILE=file:/recordings/<文件>.jsonl.gz MOCK_REPLAY_SPEED=10 scripts/dev.sh up mock`（Compose 把仓库的 `recordings/` 只读挂载到 `/recordings`）。
- 属性：`mock.replay.enabled`、`file`、`speed`（1 = 原速）、`loop`（默认 true，读完从头再来）、`shift-timestamps`（默认 true）、`align-start`（默认 true，每轮开始前最多等 1 分钟，让平移后的时间等于当前时间，见 `replay-format.md`）。

## 不支持的部分

stop / stop_limit / trailing 订单、改单（replace）、`DELETE /v2/orders`（全部撤单）、日线等其他 K 线周期、历史成交和报价接口、账户配置接口。服务用到时再补。
