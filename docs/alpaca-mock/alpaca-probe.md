# alpaca-probe

alpaca-probe 是一个命令行工具（Spring Shell），通过 `alpaca-spring-boot-starter` 的客户端直接操作 Alpaca 模拟盘或 alpaca-mock，用于验证和排查问题（P2-T08）。代码在 `tools/alpaca-probe`。

## 运行

```bash
scripts/alpaca-probe.sh --target=mock                 # 交互式 shell，help 列出全部命令
scripts/alpaca-probe.sh --target=mock account         # 只执行一条命令就退出，失败时退出码为 1
echo yes | scripts/alpaca-probe.sh --target=mock order-limit BTC/USD buy 0.001 50000 gtc
```

- 脚本先用 Gradle 构建 jar（没有改动时很快），再用项目工具链的 JDK 25 直接运行，所以交互模式能拿到真正的终端。
- **交互模式需要终端**：标准输入不是终端时（管道、CI），JLine 会一直等待。这种场景请用"一条命令"的方式。
- `--target`：
  - `mock`（**默认**）：`localhost:8099` / `8098`，也就是 `scripts/dev.sh up mock` 启动的 alpaca-mock。mock 不检查 Key。
  - `paper`：Alpaca 模拟盘（starter 的默认地址）。Key 和服务一样从 Vault 读取（`secret/crypto-trading/alpaca`），用只读的 AppRole `probe` 登录，ID 是 `.env.local` 的 `VAULT_ROLE_ID_PROBE` / `VAULT_SECRET_ID_PROBE`（`scripts/dev.sh up core` 生成并注册，脚本只导出这两个键）。所以需要先启动 `core`。Vault 连不上或 AppRole 不对时，启动直接失败，并显示 Vault 的错误（`fail-fast`）。提示符显示为红色的 `probe:PAPER>`。
  - 其他值启动即失败。live 环境不是可选目标：starter 的 live 保护（`AlpacaLiveGuard`）照常生效，即使用 `--alpaca.trading-url=…` 把地址改成 live 也会在启动时被拒绝。
- **同一时间只能有一个环境连接真实模拟盘**（design.md）。用 `--target=paper` 之前，先停掉连着模拟盘的 market-data 和 order。行情流和成交回报流各自只能有一条连接。
- 命令前面以 `--名称=值` 开头的参数都是 Spring 属性，可以临时覆盖配置，例如 `--alpaca.trading-url=http://localhost:18099`。
- 不经过 `AlpacaRateLimiter`：probe 不连 Redis，手动发的请求很少。starter 自带的重试和熔断照常生效。

## 命令

| 命令 | 作用 |
| --- | --- |
| `target` | 显示当前目标、地址和 Key ID 的前 4 位（不发请求，可以用来确认 Key 已从 Vault 读到） |
| `account` | 账户：现金、权益、购买力、状态 |
| `rate-limit` | 交易 API、行情 API 各发一次只读请求，打印限流响应头（`x-ratelimit-limit` / `remaining` / `reset`） |
| `assets [交易对…]` | 交易规则：最小下单量、最小变动单位、价格最小变动单位、是否可交易。不写交易对时列出全部加密货币交易对 |
| `quote <交易对>` | 最新买一 / 卖一 |
| `book <交易对> [--depth N]` | 最新订单簿，每边显示 N 档（默认 5） |
| `stream-market <交易对,…> <秒数>` | 订阅成交、报价、订单簿、分钟 K 线，打印收到的每条消息，结束时汇总各类消息的数量 |
| `stream-trades <秒数>` | 打印成交回报（`new` / `partial_fill` / `fill` / `canceled` …），结束时汇总 |
| `order-limit <交易对> <buy\|sell> <数量> <价格> [gtc\|ioc]` | 限价单，**确认后**才发送 |
| `order-market <交易对> <buy\|sell> --qty <数量> \| --notional <金额> [--tif gtc\|ioc]` | 市价单，按数量或金额下单，**确认后**才发送 |
| `order-get <client_order_id>` | 按 client_order_id 查询订单 |
| `order-cancel <订单 ID>` | 撤单（订单 ID 是 UUID，见 `orders-open`）；撤销事件在 `stream-trades` 里看 |
| `orders-open` | 未完成的订单，最新的在前 |
| `positions` | 持仓 |
| `activities --type <类型> [--after <时间>]` | 账户活动：`CFEE`（加密货币手续费）、`FILL`、`FEE` 等，最新的在前 |
| `record <交易对,…> <分钟> <文件>` | 把行情流录制成回放文件（gzip JSON Lines，格式见 [replay-format.md](replay-format.md)）；文件已存在时拒绝执行 |

- 交易对写成 `BTC/USD`（大小写都可以，也接受 `BTC-USD`）。
- 流式命令和录制最长 2 小时，防止输错时长后一直占着模拟盘的连接。
- 数量和价格按原样打印（`BigDecimal`），不做四舍五入。

## 下单确认

下单前先打印目标、订单内容和自动生成的 `client_order_id`（`probe-<UUID>`），只有输入 `yes` 才发送，其他任何输入都不发送：

```
Target   paper (trading https://paper-api.alpaca.markets, data https://data.alpaca.markets)  <-- REAL PAPER ACCOUNT
Order    limit buy 0.001 BTC/USD @ 50000 gtc
client_order_id probe-6f0c…
Type 'yes' to send the order (anything else cancels):
```

交互模式通过 shell 读取回答；"一条命令"模式从标准输入读取，所以 `echo yes | …` 也可以。没有可以跳过确认的选项。

## 录制默认回放文件（P2-T09）

```bash
scripts/alpaca-probe.sh --target=paper record BTC/USD,ETH/USD,SOL/USD,LTC/USD,DOGE/USD 10 replay-default.jsonl.gz
```

录好后放到 `tools/alpaca-mock/src/main/resources/replay/`。文件超过 10MB 时先停下来，询问存放方式。
