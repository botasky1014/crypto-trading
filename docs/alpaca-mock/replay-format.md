# 行情录制文件格式（回放格式）

alpaca-mock（P2-T07）按这个格式回放行情。文件由 `alpaca-spring-boot-starter` 的 `MarketDataRecorder` 写出（P2-T06），有两种方式产生：

- 服务配置 `alpaca.recording.enabled=true`：`MarketDataStream` 每次 `start()` 在 `alpaca.recording.directory`（默认 `recordings/`，已加入 `.gitignore`）下新建一个文件 `market-data-<UTC 时间 yyyyMMdd-HHmmss>.jsonl.gz`，`stop()` 时关闭；
- 调用 `MarketDataStream.startRecording(Path)` / `stopRecording()`，P2-T08 的 `alpaca-probe record` 命令用这种方式。

## 文件格式

- **gzip 压缩的 JSON Lines**（UTF-8）：一行对应 WebSocket 上收到的一条消息，按接收顺序排列。
- 每写一行就做一次 gzip sync flush。进程异常退出时，文件也能读到最后完整的一行（只是缺少 gzip 结尾，`zcat` 会提示 "unexpected end of file"，但内容完整）。
- 每行是一个 JSON 对象：

```json
{"receivedAt":"2026-12-02T09:30:00.123456Z","message":[{"T":"q","S":"BTC/USD","bp":97002.1,"bs":0.8132,"ap":97010.5,"as":0.42,"t":"2026-12-02T09:30:00.120001Z"}]}
```

| 字段 | 说明 |
| --- | --- |
| `receivedAt` | 客户端收到这条消息的时间，RFC 3339，UTC，`Instant.toString()` 的格式，精度到微秒或纳秒 |
| `message` | 消息原文（与 Alpaca 发来的 JSON 完全相同，没有重新序列化）。行情流的消息总是 JSON 数组，一个数组里可能有多条数据 |

## 消息内容

录的是 Alpaca 加密货币行情流（`wss://stream.data.alpaca.markets/v1beta3/crypto/us`）上的**所有**消息，包括控制消息。字段含义以 Alpaca 文档 "Real-time Crypto Data" 为准（2026-12-02 读取）：

| `T` | 含义 | 主要字段 |
| --- | --- | --- |
| `success` | 连接成功（`msg = "connected"`）、认证成功（`msg = "authenticated"`） | `msg` |
| `subscription` | 当前完整的订阅列表 | `trades`、`quotes`、`orderbooks`、`bars`（还有 `updatedBars`、`dailyBars`） |
| `error` | 错误 | `code`、`msg` |
| `t` | 成交 | `S` 交易对、`p` 价格、`s` 数量、`t` 时间、`i` 成交 ID、`tks` 主动方（`B` / `S`） |
| `q` | 最优报价 | `S`、`bp` / `bs` 买一价 / 量、`ap` / `as` 卖一价 / 量、`t` |
| `o` | 订单簿 | `S`、`t`、`b` 买盘、`a` 卖盘（`{p, s}` 数组）、`r`：`true` 表示整本快照（订阅后的第一条）；增量消息不带 `r`（P2-T09 录制中 50,167 条增量都没有），`s = 0` 表示删除该价位 |
| `b` | 分钟 K 线 | `S`、`t`（这一分钟的开始）、`o` / `h` / `l` / `c`、`v`、`n` 成交笔数、`vw` 成交量加权均价 |

价格和数量是 JSON 数字（不是字符串）。读取时要直接转成 `BigDecimal`，不要经过 `double`。

## 回放约定（alpaca-mock，P2-T07 实现）

- 只回放数据消息（`T` 为 `t`、`q`、`o`、`b`）。控制消息（`success`、`subscription`、`error`）由 mock 按协议自己生成，因为回放时的订阅不一定和录制时相同。
- 时间间隔取相邻两行的 `receivedAt` 之差，除以 `mock.replay.speed`（1 = 原速）。
- `mock.replay.shift-timestamps`（默认 true）：每一轮回放开始时，把消息里的 `t` 整体平移**整数分钟**，让数据看起来是当前的，同时 K 线仍然对齐到整分钟（不打开 `align-start` 时回放出来的时间比当前时间早 0 到 1 分钟）。设为 false 时原样发送。
- `mock.replay.align-start`（默认 true，P8-T08）：配合 `shift-timestamps`，每一轮开始前最多等 1 分钟，等到平移后的时间正好等于当前时间再发第一条，这样回放消息的 `t` 就是发送时刻，`md_e2e_latency_seconds` 反映真实的处理延迟（不打开时延迟里多出 0 到 59 秒，"行情延迟"告警会一直触发）。设为 false 时立即开始（测试用）。其他字段不改动，价格和数量按原文的数字精度发送。
- 只把客户端订阅了的交易对和频道发给它。订阅订单簿时先发该交易对当前的整本快照（`r = true`），再接着发增量。
- 数据先进入 mock 的行情状态（订单簿、报价、K 线）并撮合挂单，再发给订阅者。
- `mock.replay.loop`（默认 true）：读完后从第一行重新开始；文件末尾不完整（缺少 gzip 结尾）时，读到最后完整的一行为止。
