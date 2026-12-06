# P2 Alpaca 接入

**目标：** 完成与 Alpaca 的全部底层对接（REST、两类 WebSocket、限流、容错、live 保护），做出可替代 Alpaca 的 alpaca-mock，并在真实模拟盘上验证 design.md 的关键假设。

**前置条件：** P1 完成；用户已有 Alpaca 模拟账户和 API Key，并写入 `.env.local`（`ALPACA_KEY_ID`、`ALPACA_SECRET_KEY`）。

**阶段结束时能看到：**
- 命令行工具 `alpaca-probe` 对真实模拟盘查询账户、下一笔小额限价单再撤单，并实时打印成交回报；
- 同样的命令切到 alpaca-mock 也能完成，且可以注入 429、断线、乱序回报等故障；
- `docs/verification/alpaca-findings.md` 记录了全部关键假设的验证结论。

**需要的 Compose profile：** `core`（Vault、Redis），`mock`（本阶段新增）

---

## P2-T01 Vault 存放平台 Alpaca Key

**目标：** 平台唯一的 Alpaca Key 只存在于 Vault，代码和配置文件中都没有。

**实现要点：**
- `scripts/vault-init.sh`：从 `.env.local` 读取 Key，写入 Vault KV `secret/crypto-trading/alpaca`（字段 `key-id`、`secret-key`）；创建三个策略 `order`、`market-data`、`ledger`（只读该路径），以及供它们使用的 AppRole（dev 模式下为每个服务生成 role-id / secret-id 写入 `.env.local`）。
- `scripts/dev.sh up core` 后自动执行 `vault-init.sh`（Vault dev 模式重启会丢数据）。

**产出：** `scripts/vault-init.sh`、`dev.sh` 更新

**验证：**
```bash
scripts/dev.sh up core
vault kv get -field=key-id secret/crypto-trading/alpaca   # 能读到
# 使用 account 服务的身份（无策略）读取同一路径   # 被拒绝
```
本机没有装 `vault` CLI，用容器里的：`docker exec -e VAULT_TOKEN=<VAULT_DEV_ROOT_TOKEN> crypto-trading-vault-1 vault kv get -field=key-id secret/crypto-trading/alpaca`。

**Checklist：**
- [x] Key 只在 `.env.local` 与 Vault 中
- [x] 三个策略只读、其他身份无权访问
- [x] 重启 Vault 后重新执行可恢复

**说明（2026-12-01 完成时）：**
- `scripts/vault-init.sh` 只用 Vault HTTP API（curl + jq），本机不需要 `vault` CLI；幂等，可以单独执行。root token 通过 header 文件、密钥通过 stdin / 环境变量传给 curl / jq，不出现在进程参数里。依次做：
  - 确认 `secret/` 是 KV v2（dev 模式自带，没有就挂载）；
  - `.env.local` 中 `ALPACA_KEY_ID`、`ALPACA_SECRET_KEY` 都有值时写入 `secret/crypto-trading/alpaca`（字段 `key-id`、`secret-key`），内容没变就不写新版本；为空时只打印警告、不失败，所以没有 Alpaca Key 也能正常 `up core`；
  - 策略 `order`、`market-data`、`ledger`：只有 `path "secret/data/crypto-trading/alpaca" { capabilities = ["read"] }`；
  - 启用 AppRole，每个服务一个同名角色：`order`、`market-data`、`ledger` 绑定同名策略；`account` 不绑定策略（只有 `default`），用来验证"其他身份无权访问"。token TTL 1 小时、最长 24 小时，secret-id 不过期、不限次数。
- **role-id / secret-id 不由 Vault 生成，而是固定取自 `.env.local`**（`VAULT_ROLE_ID_<SVC>` / `VAULT_SECRET_ID_<SVC>`，`<SVC>` 为 `ORDER`、`MARKET`、`LEDGER`、`ACCOUNT`，与 `DB_PASSWORD_*` 的后缀一致），用 AppRole 的自定义 role-id 和 `custom-secret-id` 写入。这样它们和其他密钥一样由 `dev.sh` 生成随机值，Vault 重启后再执行脚本得到的是同一套凭据，服务配置不用改。其他服务需要 Vault 时，在脚本的 `APPROLES` 和 `.env.example` 里各加一项。
- `dev.sh`：`up core` 在 Nacos 初始化之后执行 `vault-init.sh`（失败只打印警告，与 Nacos 初始化一致）；`ALPACA_KEY_ID`、`ALPACA_SECRET_KEY` 列在 `USER_PROVIDED_KEYS` 中，不生成随机值，只在 `.env.local` 中补一个空行并提示用户自己填写。`.env.example` 新增上述 10 个键。
- 验证（`.env.local` 里还没有 Alpaca Key，Key 相关的步骤用占位值做，测完已删除）：
  - `scripts/dev.sh up core`：生成 8 个 AppRole 凭据，提示需要填写 Alpaca Key，创建 4 个 AppRole。
  - 用 root token 在 `secret/crypto-trading/alpaca` 写入占位值后，容器内 `vault kv get -field=key-id` 能读到。
  - 用各 AppRole 登录后读同一路径：`order`、`market-data`、`ledger` 返回 200，写入 403，读 `secret/data/crypto-trading/other` 403；`account`（策略只有 `default`）读取 403（`permission denied`）。错误的 secret-id 登录返回 400。
  - `docker restart` Vault 后登录返回 403（数据已丢失）；再执行脚本（用 scratchpad 中的副本和占位 Key）后，4 个角色用原来的凭据登录都返回 200，secret 从 `.env.local` 写入；第二次执行没有任何输出（幂等），secret 仍是版本 1。
  - `./gradlew build` 通过；`shellcheck scripts/vault-init.sh` 无警告。
- **待用户完成：** 在 `.env.local` 填入 `ALPACA_KEY_ID`、`ALPACA_SECRET_KEY`（P2 前置条件），再执行 `scripts/vault-init.sh`（或 `scripts/dev.sh up core`）。

---

## P2-T02 `alpaca-spring-boot-starter`：配置、live 保护、交易对编码

**目标：** 建立 Alpaca 接入库的基础部分。

**实现要点：**
- `libs/alpaca-spring-boot-starter`，自动配置类按 Boot 4 方式注册。
- `AlpacaProperties`：交易 REST 地址、行情 REST 地址、行情 WebSocket 地址（`v1beta3/crypto/us`）、成交回报 WebSocket 地址、超时、令牌桶参数（P2-T04 使用）。默认值全部指向模拟盘 / 行情域名。
- **live 保护：** 启动时校验所有交易相关地址必须是模拟盘域名；否则启动失败并给出明确错误。
- 凭据通过 Spring Cloud Vault 从 `secret/crypto-trading/alpaca` 注入；测试中可用属性覆盖。
- `Symbol` 值对象：`BTC/USD` ↔ 路径格式 `BTC-USD` ↔ URL 编码；拆分基础货币与报价货币。
- 指标：`alpaca_http_requests_seconds`（P2-T03 使用）。

**验证：**
```bash
./gradlew :libs:alpaca-spring-boot-starter:test
```
测试覆盖：配置为 live 地址时上下文启动失败；`Symbol` 三种格式互转。

**Checklist：**
- [x] live 地址会导致启动失败
- [x] 凭据不出现在日志中（测试断言）
- [x] `Symbol` 测试覆盖 5 个默认交易对

**说明（2026-12-01 完成时）：**
- 模块 `libs/alpaca-spring-boot-starter`，根包 `com.cryptotrading.alpaca`：`config/`（`AlpacaProperties`、`AlpacaAutoConfiguration`、`AlpacaLiveGuard`、`AlpacaLiveEndpointException`、`AlpacaLiveGuardFailureAnalyzer`、`AlpacaVaultCredentials`）、`model/Symbol`、`AlpacaMetrics`（指标名常量）。自动配置登记在 `META-INF/spring/...AutoConfiguration.imports`，`EnvironmentPostProcessor` 和 `FailureAnalyzer` 登记在 `spring.factories`。依赖：`api` 引入 `spring-boot-starter` 和 `spring-cloud-starter-vault-config`（5.0.4，由 Spring Cloud BOM 管理，没有新增版本）；`spring-boot-configuration-processor` 生成属性元数据。
- `AlpacaProperties`（`alpaca.*`，可变类，令牌桶参数以后要从 Nacos 刷新）：`key-id`、`secret-key`、`trading-url`（默认 `https://paper-api.alpaca.markets`）、`data-url`（`https://data.alpaca.markets`）、`market-data-stream-url`（`wss://stream.data.alpaca.markets/v1beta3/crypto/us`）、`trade-updates-stream-url`（`wss://paper-api.alpaca.markets/stream`）、`mock-hosts`、`timeouts.connect / query / order`（2s / 3s / 5s，取自 P2-T05）、`rate-limit.*`（全局 180 / 用户 20 次每分钟、系统查询 30%、后台 50%、429 后冻结 10s，取自 design.md 5.6；P2-T04 把属性名改为 `global-capacity` / `user-capacity` / `refill-period`）。`toString()` 把两个凭据替换为 `******`。
- **live 保护的具体规则（执行时自定）：** 交易类地址（交易 REST、成交回报 WS）的主机只能是 `paper-api.alpaca.markets`；行情类（行情 REST、行情 WS）只能是 `data.alpaca.markets` / `stream.data.alpaca.markets`；Alpaca 主机必须用 `https` / `wss`；URL 里不能带用户信息。`alpaca.markets` 以外的主机必须在 `alpaca.mock-hosts` 中（默认 `localhost`、`127.0.0.1`、`::1`、`alpaca-mock`，供 alpaca-mock 使用），而 `alpaca.markets` 下的主机写进 `mock-hosts` 也无效。所以不论怎么配置，`api.alpaca.markets` 都会让启动失败。另外 `key-id` / `secret-key` 为空也让启动失败。所有问题一次列出，信息里不含凭据。P2-T03 起客户端创建时再调用一次 `AlpacaLiveGuard.check`。
- **凭据注入方式与计划的差异：** 原打算用 `vault://secret/crypto-trading/alpaca?prefix=alpaca.` 直接映射到 `alpaca.*`，但 Spring Cloud Vault 5.0.4 的 `?prefix=` 有问题（查询串留在了 Vault 路径里，详见 `docs/verification/compatibility.md` P2-T02）。改为：服务导入 `vault://secret/crypto-trading/alpaca`（字段成为顶层属性 `key-id` / `secret-key`），starter 的 `AlpacaVaultCredentials` 以最低优先级提供 `alpaca.key-id=${key-id:}`、`alpaca.secret-key=${secret-key:}`；测试直接设 `alpaca.*` 即可覆盖。Vault 中的字段名保持 P2-T01 的 `key-id` / `secret-key` 不变。
- 引入 starter 后，classpath 上就有 Spring Cloud Vault，不连 Vault 的程序或测试要设 `spring.cloud.vault.enabled=false`。
- `Symbol`（record，`base` / `quote`）：`parse("BTC/USD")`、`fromPath("BTC-USD")`、`fromUrlEncoded("BTC%2FUSD")`，`value()` / `toString()`、`toPath()`、`toUrlEncoded()`。资产代码只允许大写字母和数字，解析严格（不去空格、不转大小写）。
- 验证：
  - `./gradlew :libs:alpaca-spring-boot-starter:test`：44 个测试通过。其中 `AlpacaAutoConfigurationTest` 21 个：默认地址；12 种不合规地址（live 交易 REST / 成交回报 WS、大小写和末尾点号变体、broker-api、交易与行情域名互换、仿冒域名、未知主机、`http` / `ws` 明文、URL 带用户信息）启动失败；live 主机写进 `mock-hosts` 仍然失败；4 种 mock 主机可以启动；缺少凭据失败；`FailureAnalyzer` 的说明；DEBUG 日志和 `toString()` 中没有密钥。`SymbolTest` 20 个（5 个默认交易对的三种格式互转，以及非法输入）。`AlpacaVaultCredentialsTest` 3 个、ArchUnit 1 个。
  - 额外加了 `./gradlew :libs:alpaca-spring-boot-starter:integrationTest`（Testcontainers Vault，按 `vault-init.sh` 的方式建 KV v2、`order` 策略和 AppRole），4 个测试通过：`order` 身份登录后 `alpaca.key-id` / `secret-key` 取到 Vault 中的值，DEBUG 日志中没有密钥；无策略的 `account` 身份 403、启动失败；错误的 secret-id 启动失败；关闭 Vault 时直接设属性可以启动。
  - `./gradlew build` 通过。

---

## P2-T03 REST 客户端

**目标：** 用 Spring HTTP Interface 封装本项目用到的全部 Alpaca REST 接口。

**实现要点：**
- 基于 `RestClient`（JDK HttpClient），拦截器注入认证头。
- 接口范围：
  - 交易：账户、资产列表与单个资产（精度、最小下单量）、下单（market / limit；qty 或 notional；`gtc` / `ioc`；`client_order_id`）、按 ID 查询、按 `client_order_id` 查询、撤单、未完结订单列表、持仓、Activities（手续费流水）。
  - 行情：历史 K 线、最新订单簿、最新报价。
- 请求和响应用 record；金额、数量一律 `BigDecimal`（JSON 中可能是字符串）。
- 错误映射：4xx → `AlpacaRejectedException`（含 Alpaca 错误码与消息），404 单独区分，429 → `AlpacaRateLimitedException`，5xx / 超时 → `AlpacaUnavailableException`。
- 每次调用记录 `alpaca_http_requests_seconds`（标签：endpoint、status）。
- 测试：WireMock，响应样例取自 Alpaca 官方文档，存放在 `src/test/resources/alpaca-samples/`，注明来源链接。

**验证：**
```bash
./gradlew :libs:alpaca-spring-boot-starter:test
```
预期：每个接口至少一个成功用例和一个错误用例。

**停止条件：** 官方文档的字段与 design.md 的假设不一致（例如加密货币下单参数不同），记录差异并报告。

**Checklist：**
- [x] 全部接口实现并有测试
- [x] 金额字段全部为 `BigDecimal`
- [x] 错误映射完整
- [x] 样例文件注明来源

**说明（2026-12-01 完成时）：**
- **对照官方文档（2026-12-01 读取）与 design.md：没有触发停止条件。** 加密货币订单类型（market / limit / stop_limit）、有效期（只有 `gtc`、`ioc`）、`qty` / `notional` 二选一、`client_order_id`（≤ 128 字符）都与 design.md 2.1 一致。文档本身有几处说法不一致或没写的地方，留到 P2-T09 在真实模拟盘上确认：
  - 按 `notional` 下加密货币单：加密货币页面说 `qty`、`notional` 都可以；但通用的下单参数说明写的是 `notional` 只能用于 market + `day`，而加密货币没有 `day`。
  - `GET /v2/assets/{symbol}` 的交易对写法：页面说要把斜杠编码（`BTC%2FUSDT`），同一页又说加密货币要用旧写法 `BTCUSD`。客户端发送 `BTC%2FUSD`。另外 `GET /v2/orders` 的 `symbols` 参数和持仓里的 `symbol` 用的是不带斜杠的写法（`BTCUSD`）。
  - REST 限流数值（A3）和 429 行为：交易 API 文档里没有写；行情 API 文档写了 429 和 `X-RateLimit-Limit / -Remaining / -Reset` 头。
  - 错误响应体：只有一个例子 `{"code": 42210000, "message": "..."}`，没有通用格式。
  - 手续费：加密货币手续费的活动类型是 **`CFEE`**（以收到的资产计，日终入账），`FEE` 是美元计价的费用。已把 P2-T08 / P2-T09 中的 `activities --type FEE` 改为 `CFEE`。design.md 只说"通过 Activities API 查询"，不受影响。
  - 数值格式：交易 API 的金额、数量都是 JSON 字符串；行情 API 是 JSON 数字（不是字符串）。两种都直接读成 `BigDecimal`，不经过 `double`。
- 新增内容（`libs/alpaca-spring-boot-starter`）：
  - `client/AlpacaTradingApi`（`/v2`）：`getAccount`、`listAssets` / `listCryptoAssets`、`getAsset`（字符串或 `Symbol`）、`placeOrder`、`getOrder`、`getOrderByClientOrderId`（`/v2/orders:by_client_order_id`）、`cancelOrder`（204；不可撤时 422）、`listOpenOrders`（`status=open&limit=500&direction=desc`）、`listPositions`、`listActivities`（`/v2/account/activities/{type}`，按 `after` / `until` / `page_token` 翻页，每页 100 条）。
  - `client/AlpacaMarketDataApi`（`/v1beta3/crypto/us`）：`getBars`（`timeframe`、`start`、`end`、`limit`、`page_token`，`sort=asc`）、`getLatestOrderbooks`、`getLatestQuotes`。`symbols` 用逗号分隔，有接受 `Collection<Symbol>` 的重载。
  - `model/trading`（`Account`、`Asset`、`Order`、`PlaceOrderRequest`、`Position`、`Activity`，以及枚举 `OrderSide`、`OrderType`、`TimeInForce`、`OrderStatus`）和 `model/marketdata`（`Bar`、`BarsPage`、`Orderbook`、`PriceLevel`、`LatestOrderbooks`、`Quote`、`LatestQuotes`）。字段只保留本项目会用到的，其余忽略。未知的枚举值读成 `UNRECOGNIZED`，不会报错。`PlaceOrderRequest` 只允许 market / limit、`gtc` / `ioc`，`qty` / `notional` 二选一，`clientOrderId` 必填且不超过 128 字符。
  - `error/`：`AlpacaRejectedException`（4xx，带 HTTP 状态和 Alpaca 的 `code` / `message`）、`AlpacaNotFoundException`（404，是前者的子类）、`AlpacaRateLimitedException`（429）、`AlpacaUnavailableException`（5xx、连接失败、超时），共同的父类是 `AlpacaException`（无法解析的响应直接抛它）。
  - `client/AlpacaClientFactory`：RestClient 加 JDK `HttpClient`（固定用 HTTP/1.1，对 alpaca-mock 的明文 HTTP 也适用）；拦截器加认证头；Alpaca 专用的 `JsonMapper`（`AlpacaJson`：snake_case、`BigDecimal` 写成普通字符串、请求里不发 null 字段）；状态码处理器做错误映射；最外层套一个代理，把 `ResourceAccessException` 之类的 `RestClientException` 转成上面的异常。工厂创建客户端前会再调用一次 `AlpacaLiveGuard.check`。自动配置注册两个客户端 bean（`@ConditionalOnMissingBean`）。
  - 超时：连接超时取 `alpaca.timeouts.connect`；读超时交易 API 取 `order`（5s），行情 API 取 `query`（3s）。交易查询更短的 3s 限制在 P2-T05 用 Resilience4j 加。
  - 指标：通过 RestClient 的 Observation 记录 `alpaca.http.requests`（Prometheus 中为 `alpaca_http_requests_seconds`），标签 `endpoint`（如 `GET /v2/orders/{orderId}`，去掉了主机和查询串，所以 Alpaca 和 alpaca-mock 是同一个序列）和 `status`（没有响应时为 `CLIENT_ERROR`）。另外还有 Micrometer 默认的 `error` 标签和 `.active` 长任务计时器。
- 测试数据：`src/test/resources/alpaca-samples/` 下 13 个 JSON 文件，来源和说明见同目录的 `README.md`。子代理读取文档时，原文只能引用很短一段，所以这些文件是按文档列出的字段、类型和示例值重新拼出来的，不是逐字复制；文档里没有示例值的地方在 README 中标为 illustrative。
- **顺带修复 `libs/architecture-rules`：** 分层规则的包名写的是 `..service..`、`..client..` 等，会匹配到第三方包。HTTP Interface 的注解在 `org.springframework.web.service.annotation`，于是所有 `client/` 都会被判为"依赖 service 层"。改成只匹配本项目的包（`com.cryptotrading..service..` 等）；用测试样例里的第三方注解 `org.example.web.service.annotation.ThirdPartyExchange` 做回归测试。规则的意图没有变。
- 验证：
  - `./gradlew :libs:alpaca-spring-boot-starter:test`：85 个测试通过。
    - `AlpacaTradingApiTest` 28 个：每个接口至少一个成功用例和一个错误用例。错误用例覆盖 401、403、404（资产、订单 ID、`client_order_id`）、422（下单、撤单、非 JSON 错误体）、429、500、503。另外还测了：认证头、请求体中 `BigDecimal` 写成普通字符串且不发 null 字段、`notional` 下单、未知状态和未知字段、读超时、连接被重置、无法解析的响应、各接口的指标标签、打开 TRACE 日志时输出中没有密钥、live 地址不能创建客户端。
    - `AlpacaMarketDataApiTest` 7 个：K 线（包括查询参数，以及 JSON 数字精确转成 `BigDecimal`）、订单簿、报价，错误用例 400、403、429 和超时。
    - 其余：`PlaceOrderRequestTest` 5 个、`AlpacaAutoConfigurationTest` 21 个（新增两个客户端 bean 的断言）、Symbol 20 个、Vault 映射 3 个、ArchUnit 1 个。
  - `./gradlew :libs:alpaca-spring-boot-starter:integrationTest`：4 个通过。
  - `./gradlew :libs:architecture-rules:test`：15 个通过。
  - `./gradlew build` 通过。

---

## P2-T04 两级令牌桶

**目标：** 实现 design.md 5.6 的全局 + 每用户令牌桶，所有实例共享。

**实现要点：**
- Redis + Lua 原子扣减，桶键 `alpaca:rl:global`、`alpaca:rl:user:{userId}`；容量与速率来自配置（默认全局每分钟 180、用户每分钟 20）。
- 调用方声明优先级：`ORDER`（下单 / 撤单）、`SYSTEM_QUERY`（剩余 < 30% 时拒绝）、`BACKGROUND`（对账、回填，剩余 < 50% 时拒绝）。
- 用户订单先扣用户桶再扣全局桶；任一失败则整体不扣（Lua 内保证）。
- 收到 429 时：清空全局桶并冻结 10 秒。
- 指标 `alpaca_ratelimit_rejected_total{bucket,priority}`。

**验证：**
```bash
./gradlew :libs:alpaca-spring-boot-starter:integrationTest --tests '*RateLimiter*'
```
测试（Testcontainers Redis）：
- 并发 200 次扣减，成功数等于容量；
- 用户 A 耗尽自己的桶后，用户 B 不受影响（对应关键场景 12 的底层）；
- 低优先级请求在阈值以下被拒绝，下单仍可通过；
- 模拟 429 后 10 秒内全部拒绝。

**Checklist：**
- [x] Lua 脚本原子性有并发测试
- [x] 三种优先级行为正确
- [x] 429 冻结行为正确
- [x] 指标可在 `/actuator/prometheus` 中看到

**说明（2026-12-02 完成时）：**
- 包 `com.cryptotrading.alpaca.ratelimit`：
  - 接口 `AlpacaRateLimiter`：`tryAcquireUserOrder(userId)` 用于用户订单的下单和撤单，同时扣用户桶和全局桶；`tryAcquire(priority)` 用于没有用户的调用，只扣全局桶，其中 `ORDER` 用于系统订单（例如重置时的卖单，design.md 5.6）；`onRateLimited()` 用于 429。
  - 实现 `RedisAlpacaRateLimiter`。
  - 结果 `RateLimitDecision(allowed, rejectedBy, retryAfter)`：被拒绝时什么都没有扣，`retryAfter` 是预计要等的时间，供 Outbox 延迟投递使用。
  - 枚举 `RateLimitPriority`（`ORDER` / `SYSTEM_QUERY` / `BACKGROUND`）和 `RateLimitBucket`（`GLOBAL` / `USER`）。
  - 自动配置 `AlpacaRateLimiterAutoConfiguration`：只在有 `StringRedisTemplate`（即配置了 Redis）时创建。starter 新增 `api` 依赖 `spring-boot-starter-data-redis`、`micrometer-core`。
- Lua 脚本：
  - `acquire.lua`：一个脚本内先检查用户桶，再检查全局桶，两者都够才一起扣，所以"任一不足则都不扣"是原子的。时间取 Redis 的 `TIME`，各实例共用一个时钟。桶是 Hash，字段为 `tokens`（允许小数）、`ts`、`frozen_until`。令牌按"容量 / 周期"连续补充。`PEXPIRE` 设为 2 个周期，空闲的桶过期后等同于满桶。
  - `freeze.lua`：429 时把全局桶清零，冻结 `freeze-after-rate-limited`（默认 10s），并把 `ts` 设为冻结结束时刻。
- 键：`alpaca:rl:global`、`alpaca:rl:user:<userId>`。`userId` 就是 JWT `sub`，不加花括号（gateway 的 `gw:rl:{sub}` 带花括号，是因为复用了 Spring 自带的脚本）。
- **执行时自定的几点（如需调整请告知）：**
  1. **属性改名：** `global-per-minute` / `user-per-minute` 改为 `global-capacity` / `user-capacity` 加 `refill-period`（默认 180、20、1 分钟，含义不变）。这样测试可以把周期设成 1 小时，"并发 200 次、成功数等于容量"能精确断言。这些参数之后放在 Nacos `order.yaml` 的 `alpaca.rate-limit.*` 下（design.md 5.6），每次调用都重新读取，刷新后立即生效。
  2. **"剩余低于 X%"的判定：** 全局桶当前令牌数 ≥ 容量 × X%（并且 ≥ 1）才放行。所以正好剩 30% 时系统查询还能通过一次，之后低于 30% 就拒绝。
  3. **429 之后：** 冻结期间不补充，冻结结束后从 0 开始按正常速率补充（不会在冻结结束时一下子放出一批积攒的令牌）。冻结期间被拒时，`retryAfter` = 冻结剩余时间 + 补到所需令牌数的时间：订单约 10.3s，系统查询约 28s，后台约 40s。
  4. **429 自动处理：** 客户端的错误处理器收到 429 就调用 `onRateLimited()`（自动配置把限流器传给两个客户端）；限流器本身出错（例如 Redis 不可用）只记 WARN，调用方照样收到 `AlpacaRateLimitedException`。**行情 API 的 429 也会冻结全局桶。** 行情是否有独立的限额要到 P2-T09（A3）才知道，在那之前先按保守做法处理。
  5. **扣令牌由调用方显式进行**（计划写的是"调用方声明优先级"）。客户端不会自动扣，因为优先级和用户 ID 只有调用方知道。P5 的 Outbox、未完结订单轮询、对账在调用 Alpaca 前各自调用 `tryAcquire…`。
- 指标：`alpaca.ratelimit.rejected`（Prometheus 中为 `alpaca_ratelimit_rejected_total`），标签 `bucket`（`global` / `user`）和 `priority`（`order` / `system_query` / `background`）。
- 验证：
  - `./gradlew :libs:alpaca-spring-boot-starter:integrationTest --tests '*RateLimiter*'`（Testcontainers `redis:8.8.4-alpine`，与 Compose 相同），11 个测试通过，连续跑 3 次结果相同：
    - 并发 200 次 `ORDER`（容量 180）：成功正好 180 次，拒绝计数 20；
    - 同一用户并发 200 次：成功正好 20 次，全局桶也只扣了 20；
    - 用户 A 耗尽后 A 被用户桶拒绝（`retryAfter` 约 3 分钟），用户 B 和系统查询不受影响（关键场景 12 的底层）；
    - 全局桶不足时用户订单被拒，且用户桶的键根本没有被写入；用户桶不足时全局桶也没有被扣；
    - 优先级：剩 50% 时后台还能通过一次，之后被拒，系统查询照常；剩 30% 时系统查询还能通过一次，之后被拒；下单可以用完最后一个令牌；
    - 429 后四类调用全部被全局桶拒绝，`retryAfter` 分别约为 10s、10s、28s、40s，键的 TTL 大于 10s；冻结 1s 后从 0 开始补充；
    - 桶会补充、会过期；运行时修改配置立即生效；
    - `RateLimiterPrometheusTest`：Boot 应用加 Actuator、Prometheus 和 Redis，触发一次用户桶拒绝后，`/actuator/prometheus` 中有 `alpaca_ratelimit_rejected_total{bucket="user",priority="order"} 1.0`。
  - `./gradlew :libs:alpaca-spring-boot-starter:test`：新增客户端收到 429 时通知限流器的测试（交易和行情各一个），以及限流器出错不影响抛出 429 的测试。
  - `./gradlew build` 通过。

---

## P2-T05 容错：重试、熔断、超时、隔离

**目标：** 对 Alpaca 调用加上 Resilience4j 保护。

**实现要点：**
- 重试：指数退避（初始 200ms、倍数 2、最多 3 次、带抖动）。**只对查询类请求和带 `client_order_id` 的下单请求重试**；撤单按幂等处理也可重试。
- 熔断：失败率 50%（最少 20 次调用）打开，30 秒后半开。
- 超时：查询 3 秒、下单 5 秒。
- 隔离：行情类与交易类调用使用不同的 Bulkhead。
- 熔断打开时抛出 `AlpacaUnavailableException`，调用方（P5 的 Outbox）负责延迟重试。

**验证：** WireMock 注入 5xx、延迟、429，测试重试次数、熔断打开与恢复、超时生效。

**Checklist：**
- [x] 不带 `client_order_id` 的下单不会被重试（测试断言）
- [x] 熔断状态通过 Actuator 可见
- [x] 行情调用失败不影响交易调用

**说明（2026-12-02 完成时）：**
- **下单的重试条件以 design.md 为准（计划没有写哪些失败可以重试）：** 5.3.4 规定"提交超时或连接异常 → UNKNOWN，**不直接重试**"，5.6 规定"收到 429：指数退避重试（仅限查询和带 `client_order_id` 的下单）"。因此：
  - **查询**（含行情）和**撤单**（幂等）：遇到 429、5xx、I/O 错误、超时时重试；
  - **下单**：只在 **429** 时重试（Alpaca 明确没有处理这个请求），并且必须带 `client_order_id`。5xx、超时、连接错误时结果未知，**不重试**，直接抛 `AlpacaUnavailableException`，由 P5 置为 UNKNOWN 后按 `client_order_id` 查询；
  - 4xx（含 404、422）都不重试；熔断器打开时也不重试。
  - 为了能测"不带 `client_order_id` 不重试"，`PlaceOrderRequest.clientOrderId` 改为可空（Alpaca 允许不填，会自动生成），但三个工厂方法仍然要求必填。
- 实现：`AlpacaResilienceInterceptor` 套在两个客户端的最外层，顺序是 Bulkhead → Retry → CircuitBreaker → HTTP 调用。直接用 Resilience4j 2.3.0 的核心模块（circuitbreaker、retry、bulkhead、micrometer），版本由 Spring Cloud BOM 管理；没有用 Spring Cloud CircuitBreaker 或 resilience4j-spring-boot 的自动配置。
  - **重试**：最多 3 次（含第一次），间隔从 200ms 开始、倍数 2，抖动 ±50%（`IntervalFunction.ofExponentialRandomBackoff`）。每次重试记 WARN。实例为 `alpaca-trading`（查询和撤单）、`alpaca-trading-order`（下单）、`alpaca-market-data`。
  - **熔断**：交易、行情各一个（`alpaca-trading` / `alpaca-market-data`）。按调用次数的滑动窗口，窗口 20 次、至少 20 次后才判断，失败率 50% 打开，打开 30 秒后进入半开，半开时放行 5 次试探调用。只把不可用（5xx、I/O 错误、超时）算作失败，4xx 和 429 说明 Alpaca 正常，算成功。打开时抛 `AlpacaCircuitOpenException`（`AlpacaUnavailableException` 的子类），请求不会发出去，也不重试。状态变化记 WARN。
  - **超时**：交易 API 改为两个 HTTP 客户端，查询的读超时是 `timeouts.query`（3s），下单和撤单是 `timeouts.order`（5s）；行情 API 用 `query`。没有用 Resilience4j 的 TimeLimiter，因为它对同步调用要额外占一个线程池，而 HTTP 自身的超时就够了。
  - **隔离**：交易、行情各一个信号量 Bulkhead，默认并发上限分别为 20、10，最多等 500ms；满了抛 `AlpacaUnavailableException`（不重试）。这两个数值计划和设计都没有给，是我按全局限额每分钟 180 次估的，可以通过 `alpaca.resilience.bulkhead.*` 调整。
  - 配置在 `alpaca.resilience.retry.*` / `circuit-breaker.*` / `bulkhead.*`，**只在创建客户端时读取一次，改了要重启**。超时仍然在 `alpaca.timeouts.*`。
- 可观测性：创建客户端时如果有 `MeterRegistry`，就把 Resilience4j 的指标绑定上去。`/actuator/prometheus` 中会出现 `resilience4j_circuitbreaker_state{name,state}`、`resilience4j_bulkhead_available_concurrent_calls`、`resilience4j_retry_calls` 等。没有另外做健康检查：熔断打开时不应该让服务变成 DOWN（否则会被重启）。
- 注意：重试发出的请求不会再扣令牌桶（令牌在调用前由调用方扣一次），最坏情况一次调用会多发 2 次请求。
- 顺带：Resilience4j 的类带有 JSR-305 注解，编译时会警告 `unknown enum constant When.MAYBE`，所以以 `compileOnly` 引入 `com.google.code.findbugs:jsr305:3.0.2`（版本写在 `libs.versions.toml`，注明了来源；不会被打包）。
- 验证：
  - `./gradlew :libs:alpaca-spring-boot-starter:test`：`AlpacaResilienceTest` 18 个测试（用 WireMock 注入 5xx、429、404、延迟），连续跑 2 次都通过：
    - 查询依次收到 503、502、200 时共发 3 次请求并成功；一直 500 时正好 3 次后失败；退避总时长在 300ms 到 2s 之间；429 之后重试成功；404 不重试；撤单 503 之后重试成功；行情查询会重试；
    - 带 `client_order_id` 的下单收到 429、429、200 时共 3 次请求并成功；**不带 `client_order_id` 的下单收到 429 只发 1 次**；下单收到 503 或超时都只发 1 次（结果未知）；422 只发 1 次；
    - 超时：查询 300ms 超时而下单、撤单 1.5s 内正常返回；行情使用查询超时；
    - 熔断：4 次 503 后打开，第 5 次直接抛 `AlpacaCircuitOpenException`，没有发出请求；500ms 后半开，试探成功后关闭；状态通过 `resilience4j.circuitbreaker.state` 指标确认；10 次 404 加 10 次 429 不会让熔断打开；
    - 隔离：行情熔断打开时交易调用正常，交易的熔断仍是关闭；行情 Bulkhead 被一个慢调用占满时，第二个行情调用立即失败，交易调用正常。
  - 其余单元测试的基类把重试关掉（1 次），专门测错误映射，共 106 个测试全部通过。默认配置值（3 次、200ms、×2、50%、20、30s）由 `AlpacaAutoConfigurationTest` 断言。
  - `./gradlew :libs:alpaca-spring-boot-starter:integrationTest`：`ActuatorPrometheusTest`（由 P2-T04 的 `RateLimiterPrometheusTest` 改名而来）启动 Boot 应用，`/actuator/prometheus` 中有 `resilience4j_circuitbreaker_state{name="alpaca-trading",state="closed"} 1.0` 和 `alpaca-market-data` 的同一项，以及 Bulkhead、重试的指标。共 16 个集成测试通过。
  - `./gradlew build` 通过。

---

## P2-T06 WebSocket 客户端

**目标：** 实现可靠的行情流和成交回报流客户端。

**实现要点：**
- 公共基类：连接 → 认证 → 订阅；30 秒无消息视为假死并重连；指数退避 1s、2s、4s…上限 60s，±20% 抖动；重连后自动重新认证和订阅；订阅列表变更时只发送差量。
- `MarketDataStream`：订阅成交、报价、订单簿、分钟 K 线；消息解码为 record，回调交给使用者。
- `TradeUpdatesStream`：订阅成交回报；把事件类型映射为枚举（以官方文档为准，未知类型记录告警日志并保留原始内容）。
- 两个流都提供连接状态（`CONNECTING` / `CONNECTED` / `DISCONNECTED`）和 `HealthIndicator`。
- 指标：`md_ws_reconnect_total{reason}`、消息速率。
- 原始消息录制开关（`alpaca.recording.enabled`）：把收到的原始行情消息连同接收时间写入 JSONL 文件（gzip），供 alpaca-mock 回放。

**验证：**
```bash
./gradlew :libs:alpaca-spring-boot-starter:test --tests '*Stream*'
```
测试使用本地 WebSocket 测试服务器：正常订阅收消息；服务端断开后按退避重连并重新订阅；30 秒无消息触发重连（测试中缩短为 1 秒）；订阅差量正确。

**Checklist：**
- [x] 重连与重新订阅有测试
- [x] 假死检测有测试
- [x] 未知事件类型不会导致崩溃
- [x] 录制文件格式有说明（`docs/alpaca-mock/replay-format.md`）

**说明（2026-12-02 完成时）：**
- **协议依据**：Alpaca 文档 "Real-time Crypto Data"、"WebSocket Stream"、"Websocket Streaming"（2026-12-02 读取），与 design.md 没有冲突。
  - 行情流：服务端先发 `connected`；客户端发 `{"action":"auth","key","secret"}`，收到 `authenticated` 后订阅；消息都是 JSON 数组；`subscribe` / `unsubscribe` 的回复里总是带完整的订阅列表；错误消息为 `{"T":"error","code","msg"}`，错误码有 400 到 410 和 500。
  - 成交回报流：客户端发 `auth`，收到 `authorization / authorized` 后发 `listen`，服务端回 `listening`。**模拟盘用二进制帧**（内容仍是 JSON）。事件类型共 17 种，按文档全部列入 `TradeUpdateEvent`。
  - 文档没有写的：心跳；同一 Key / 账户开第二条连接时，已有的那条会怎样（只写了第二条会收到 406）。后者是 A1 / A2，留到 P2-T09 验证。
- **心跳（执行时补充，请确认）：** 两个流的服务端都没有文档化的心跳，而成交回报流在没有订单时本来就会长时间没有消息，严格按"30 秒无消息就重连"会被误判为假死。所以客户端每 `ping-interval`（默认 10s）发一次 WebSocket ping，收到的 pong 也算有流量，"30 秒没有任何帧（消息或 pong）视为假死"不变。测试确认了：没有 ping 时服务端静默会触发重连；有 ping 时，安静的流保持连接。
- 包 `com.cryptotrading.alpaca.stream`：
  - `AlpacaStream`（基类）：用 JDK `java.net.http.WebSocket`。`start()` / `stop()`；连接 → 认证 → 订阅（由子类实现）；断开、出错、超时都会重连。退避从 `initial-backoff` 1s 开始翻倍，上限 `max-backoff` 60s，±`backoff-jitter-percent` 20%，重新连上后计数清零。同一时间只保留一条连接，旧连接的回调会被忽略；发送按顺序排队（JDK WebSocket 同一时间只允许一个未完成的发送）；文本帧和二进制帧都按 UTF-8 解码。定时任务都包了异常保护，一次出错不会停掉后续执行。
  - `MarketDataStream`：订阅 `trades`、`quotes`、`orderbooks`、`bars`（分钟）四个频道。`setSymbols(...)` 随时可以调用：连接中只发差量（先 `unsubscribe` 删掉的，再 `subscribe` 新增的）；重连后重新订阅全部。数据解码为 `model.stream` 下的 `TradeTick`、`QuoteTick`、`OrderbookUpdate`（含 `reset`）、`MinuteBar`，交给 `MarketDataListener`；重连成功时回调 `onConnected()`，提示订单簿需要按下一条 `r = true` 的消息重建（design.md 5.2.3）。认证阶段的错误（401、402、403、404、406）和 500 会触发重连；订阅类错误（400、405、409、410）只记日志。未知的消息类型忽略。
  - `TradeUpdatesStream`：解码为 `TradeUpdate`（event、eventName、order、timestamp、executionId、price、qty、positionQty、raw）。**未知事件**映射为 `UNRECOGNIZED`，记 WARN（带原文）后照常交给监听器；订单解析失败时 `order` 为 null，原文保留在 `raw` 中。
  - 两个流都提供状态（`CONNECTING` / `CONNECTED` / `DISCONNECTED`）、`connectedSince`、`consecutiveFailures`、`lastError`。监听器在流自己的线程上被调用，抛出的异常会被捕获并记日志，不影响后续消息。
  - 自动配置注册 `MarketDataStream`、`TradeUpdatesStream` 两个 bean，**创建后不启动**，由 Leader 调用 `start()`（design.md 5.2.2、5.3.5），上下文关闭时会自动 `stop()`。
  - 健康检查（服务有 Actuator 时）：`alpacaMarketDataStream`、`alpacaTradeUpdatesStream`。未启动（不是 Leader）或已连接时为 UP；已启动但没连上时为 DOWN。详情里有 running、state、connectedSince、consecutiveFailures、lastError。`spring-boot-health` 是 `compileOnly`，没有 Actuator 的服务不受影响。
- 指标：`md_ws_reconnect_total{stream, reason}`（reason：`closed` / `error` / `idle` / `connect_failed` / `auth_failed` / `server_error`），消息速率用 `md_ws_messages_total{stream, type}` 的 rate。比计划多了一个 `stream` 标签（`market-data` / `trade-updates`），用来区分两个流。
- 录制：`alpaca.recording.enabled` / `alpaca.recording.directory`（默认 `recordings/`，已加入 `.gitignore`），也可以调用 `startRecording(Path)`（给 P2-T08 的 `record` 命令用）。格式是 gzip 压缩的 JSON Lines，`{"receivedAt", "message"}`，消息原文不做改动，每行都做一次 sync flush；详见 `docs/alpaca-mock/replay-format.md`（其中也写了给 P2-T07 的回放约定）。
- 新增属性：`alpaca.streams.idle-timeout`（30s）、`ping-interval`（10s）、`initial-backoff`（1s）、`max-backoff`（60s）、`backoff-jitter-percent`（20），以及 `alpaca.recording.*`。
- 测试用的 WebSocket 服务端是 Jetty 12.1.15 的 `jetty-websocket-jetty-server`（`testImplementation`，版本来自 Boot BOM），按文档模拟两种协议（`FakeAlpacaStreamServer`）。注意：Jetty 通过 MethodHandle 调用端点，端点类必须是 public。
- 验证：
  - `./gradlew :libs:alpaca-spring-boot-starter:test --tests '*Stream*'`：22 个测试通过，连续 3 次结果相同。
    - 行情 12 个：认证消息带正确的 Key；订阅四个频道；服务端确认后 `confirmedSubscriptions` 一致；一个数组里的成交、报价、订单簿、K 线都精确解码成 `BigDecimal`，未知类型被忽略；
    - 服务端正常关闭和直接断开后各重连一次，延迟在 150ms 到 1s 之间（初始 200ms）；重连后重新认证并订阅全部交易对；重连计数为 2；连上后失败计数清零；
    - 服务端停掉后失败次数不断增加（`connect_failed`）；服务端静默 1s 后以 `idle` 原因重连，恢复后又能连上；有 200ms 的 ping 时安静的连接保持 3s 不断；
    - `setSymbols` 只发差量（`unsubscribe BTC/USD`、`subscribe SOL/USD`），重复设置同样的集合不发消息；连接后才设置的交易对也会订阅；
    - Key 错误时以 `auth_failed`（402）不断重试；监听器抛异常不影响后续消息；录制文件可以按 gzip 读出 4 行，原文一致；live 地址拒绝启动；`stop()` 后不再重连；日志中没有密钥。
    - 成交回报 8 个：用二进制帧完成认证和 `listen`；`new` 和 `fill`（订单、价格、数量、持仓、时间）解码正确；17 种文档列出的事件都能映射，`trade_bust` 映射为 `UNRECOGNIZED`；未知事件记 WARN、保留原文，后面的事件照常送达；订单无法解析时仍然送达；服务端关闭后重新认证并 `listen`；未授权时不断重试；有 ping 时安静的连接保持不断；服务端的 error 消息会记日志。
    - `StreamHealthTest` 2 个：两个流和它们的健康检查 bean 都已注册，创建后未启动，状态 UP；已启动但连不上时 DOWN 且带 `lastError`，连上后 UP 且带 `connectedSince`。
  - `BackoffTest`：默认配置下第 1 到第 9 次分别是 1、2、4…32、60、60s，±20%。
  - starter 全部 129 个单元测试和 16 个集成测试通过；`./gradlew build` 通过。

---

## P2-T07 alpaca-mock

**目标：** 做出一个可以替代 Alpaca 的模拟服务，供开发、集成测试和 CI 使用。

**实现要点：**
- `tools/alpaca-mock`，Spring Boot 应用，REST 8099、WebSocket 8098，Compose profile `mock`，堆 128MB。
- design.md 5.8 的能力：
  - REST：账户、持仓、资产、下单、撤单、查询、Activities；
  - 行情 WebSocket：从录制文件回放（原速 / 倍速），协议与 Alpaca 一致；
  - 成交回报 WebSocket：订单经撮合后推送 new / partial_fill / fill / canceled 等事件；
  - 撮合：用回放出的订单簿判断限价单能否成交，市价单吃对手盘，支持部分成交；模拟账户有初始现金和持仓，按成交更新；
  - 故障注入管理接口 `/admin/faults`：返回 429 的比例、固定延迟、断开 WebSocket、成交回报丢弃 / 重复 / 乱序；
  - 管理接口 `/admin/reset`：恢复初始状态（测试之间隔离）。
- **实现前先评估：** design.md 写的是 REST 部分用 WireMock 实现。由于 REST 的下单、查询需要和撮合引擎共享订单状态，先评估 WireMock（含扩展）能否做到。**如果不能，停止并请用户在两种方案中选择：** ① WireMock 加自定义扩展；② REST 也在 alpaca-mock 中直接用 Spring MVC 编写（WireMock 只用于 starter 的单元测试）。
- 内置一个小的默认回放文件（几分钟、5 个交易对），由 P2-T09 录制。

**验证：**
```bash
scripts/dev.sh up core mock
curl -s localhost:8099/v2/account | jq .cash
# 用 P2-T08 的 alpaca-probe 连接 mock：下限价单、看到 new，价格穿越后看到 fill
curl -X POST localhost:8099/admin/faults -d '{"rate429":1.0}'   # 之后请求全部 429
```

**Checklist：**
- [x] 评估结论已记录；如需选择已由用户决定
- [x] 下单、撤单、部分成交、全部成交可复现
- [x] 故障注入每一项都可用
- [x] `/admin/reset` 可在测试间重置状态
- [x] 镜像为 arm64

**说明（2026-12-06 完成时）：**
- **评估结论**：只用 WireMock 自带功能做不到。有状态场景只能在几个固定的状态名之间切换，存不下订单 ID、成交数量和均价、现金、持仓；社区的 `wiremock-state-extension`（0.11.0）能存请求里的字段，但撮合在 HTTP 请求之外更新订单（回放的订单簿变化），它做不到。WireMock 加 Java 自定义扩展能做，但每个接口都要自己写，WireMock 只剩路由的作用。**用户选择 ② Spring MVC 直接实现**，WireMock 只用于 starter 的单元测试。design.md 5.8 的 REST 一行已同步修改。
- 模块 `tools/alpaca-mock`（根包 `com.cryptotrading.alpacamock`，分层与服务相同，有 `ArchitectureTest`）。REST 在 8099，WebSocket 在 8098（Tomcat 第二个连接器，两个端口都提供全部接口），全部状态在内存里，一把锁保证订单、成交、账户一起变化。使用说明（接口、撮合规则、故障字段、配置）见 `docs/alpaca-mock/README.md`；回放约定补进了 `docs/alpaca-mock/replay-format.md`。
- **撮合**：新订单是吃单方，从对手盘最优价逐档成交（成交价是档位价，可以跨档部分成交）；剩下的限价单挂着，订单簿更新穿过限价时按限价成交（挂单方）。市价单 `gtc` 剩下的部分有新的对手盘时继续成交，`ioc` 立即撤销剩余；支持按金额下市价单。成交会从 mock 的订单簿副本里扣掉流动性，直到行情更新该档位。`POST /v2/orders` 的响应是刚受理时的状态（`pending_new`），之后通过成交回报推送 `new`、`partial_fill`、`fill`、`canceled`。
- **执行中自己决定的细节（2026-12-06 用户确认保留）**：
  - 下单校验比文档写得严：数量不足最小下单量、不是最小变动单位的整数倍、价格不是 `price_increment` 的整数倍、`client_order_id` 重复，都返回 422；余额或持仓不够返回 403。真实模拟盘是否同样严格，P2-T09 再对照。
  - 手续费默认挂单 0.15%、吃单 0.25%（Alpaca 公布的第 1 档），买入从币里扣、卖出从 USD 里扣，每次成交立即生成一条 `CFEE` 活动（Alpaca 是每天汇总）。可以通过 `mock.fees` 修改，P2-T09 Q5 有结论后再调整默认值。
  - 初始账户：现金 100,000 USD，持仓 0.5 BTC、5 ETH（`mock.account` 可改）。5 个交易对的交易规则（最小下单量等）中，BTC、ETH 取自 P2-T03 的样例，其余是示意值，P2-T09 用 `assets` 的结果替换。
  - 行情流同一个 Key 只允许一条已认证的连接，第二条收到 Alpaca 文档中的 `406 connection limit exceeded`；成交回报流暂不限制，等 A2 的结论。
  - 默认不检查 API Key，计划里的 `curl localhost:8099/v2/account` 不用带请求头；设置 `mock.auth.key-id` 后才检查（测试里设置了，覆盖了 401）。
  - `/admin` 的请求体一律按 JSON 解析，计划里不带 `-H` 的 `curl -d` 也能用。
  - 回放时把 `t` 整体平移整数分钟，让数据看起来是当前的，K 线仍对齐整分钟。
  - `/admin/reset` 清空账户、订单、活动、行情数据和故障，回放从头开始，已有的 WebSocket 连接保留。
- 管理接口：`POST /admin/reset`；`GET/POST/DELETE /admin/faults`（`rate429`、`delay_ms`、`drop_rate`、`duplicate_rate`、`reorder_rate`，POST 替换全部设置）；`POST /admin/faults/disconnect`（`market-data` / `trade-updates` / `all`）；`POST /admin/orderbooks`（设置整本订单簿，测试用来制造价格穿越）；`GET /admin/replay`。
- 行情 REST 也一并实现了（`latest/orderbooks`、`latest/quotes`、`bars` 的 `1Min`），数据来自回放，P2-T08 的 `quote` / `book` 命令和 P3 会用到。
- **镜像**：Jib（design.md 的镜像方案），新约定插件 `crypto-trading.container-image`（基础镜像 `eclipse-temurin:25.0.5.1_2-jre-noble`，平台 `linux/arm64`，镜像名 `crypto-trading/<模块>:dev`）。Compose 服务 `alpaca-mock`（profile `mock`，`pull_policy: never`，容器上限 256 MiB，堆 `-Xmx128m`），`scripts/dev.sh up mock` 先执行 `jibDockerBuild`。Jib 的三个兼容问题（类加载器、配置缓存、daemon 找不到 docker）见 `docs/verification/compatibility.md` P2-T07。内存实测 anon 159 MiB（`docs/verification/memory.md`）。
- **顺带修复 starter（P2-T06 的问题）**：订单簿增量消息不带 `r` 时，`OrderbookUpdate` 在 Jackson 3 下解码失败，这条消息被丢弃。mock 的回放测试发现了这个问题。已改为缺少 `r` 时按 false 处理，starter 测试补了一条这样的消息。
- **默认回放文件**：`src/main/resources/replay/replay-default.jsonl.gz` 由 P2-T09 录制。在那之前 mock 启动时记一条警告，订单簿只能用 `/admin/orderbooks` 设置。
- 验证：
  - `scripts/dev.sh up core mock`：构建镜像（`linux/arm64`），6 个容器都 healthy；`curl -s localhost:8099/v2/account | jq .cash` 输出 `"100000"`；`curl -X POST localhost:8099/admin/faults -d '{"rate429":1.0}'` 之后 `/v2/account` 连续返回 429（`{"code":42910000,…}`），`delay_ms=500` 时一次请求 0.515s。
  - 计划中"用 P2-T08 的 alpaca-probe 下单"这一步，因为 probe 还没有，改用 curl 和一个 JDK WebSocket 小程序连 8098 端口完成：限价买 0.2 BTC 时卖一只有 0.05，先 `partially_filled`，卖价跌破限价后 `filled`（均价 97010，两条 CFEE）；挂单撤销后再撤返回 422；行情流 `connected` → `authenticated` → 订阅确认 → 整本快照和报价；成交回报流以二进制帧收到 `new` 和 `fill`；`/admin/faults/disconnect` 关闭两条连接（1001）；`/admin/reset` 后现金恢复 100000、订单清空。P2-T08 完成后再用 probe 补做一次。
  - `./gradlew :tools:alpaca-mock:test`：33 个测试全部通过。
    - `ExchangeServiceImplTest` 17 个：初始账户；挂单在价格穿越后按限价成交（部分 + 全部）；吃单逐档成交、剩余挂单之后成交；已成交的流动性不会重复使用；市价 `ioc` 撤销剩余；市价 `gtc` 继续成交；金额单；卖出需要持仓；买入需要购买力（403 和文案）；撤单释放占用、重复撤单 422、不存在 404；12 种非法订单返回 422；交易对写法；reset；活动分页；订单簿快照和增量；K 线分页；`setOrderbook` 生成的消息。
    - `AlpacaMockEndToEndTest` 14 个（用 starter 真实的 REST 客户端和两个流）：账户、资产（`BTC%2FUSD`）、持仓；下单 → `new` → 价格穿越 → `fill`，订单、现金、CFEE 正确；部分成交后撤单；行情流先收到整本快照，再收到更新和报价，行情 REST 一致；`rate429` 让客户端抛 `AlpacaRateLimitedException`，清除后恢复；`delay_ms`；断开两个流后两个都自动重连，只断成交回报流时行情流不受影响；丢弃、重复、乱序（第二条先到）、扣住的一条超时后照常发出；reset；不带 Key 返回 401；同一个 Key 的第二条行情连接收到 406。
    - `ReplayEndToEndTest` 1 个：生成一个 4 行的录制文件（含控制消息）回放，控制消息不转发；订阅者收到快照、报价、K 线、成交、增量；K 线时间平移到当前且对齐整分钟；挂单被回放的订单簿穿过后成交；行情 REST 的 K 线和订单簿（扣掉了成交的 0.1）正确。
    - `ArchitectureTest` 1 个。

---

## P2-T08 命令行工具 alpaca-probe

**目标：** 提供一个直接操作 Alpaca（或 mock）的命令行工具，用于验证和排查。

**实现要点：**
- `tools/alpaca-probe`，Spring Shell 应用，依赖 starter；`--target=paper|mock` 选择目标。
- 命令：`account`、`assets <symbol...>`、`quote <symbol>`、`book <symbol>`、`stream-market <symbols> <秒数>`、`stream-trades <秒数>`、`order-limit <symbol> <side> <qty> <price> <tif>`、`order-market <symbol> <side> --qty|--notional`、`order-get <clientOrderId>`、`order-cancel <id>`、`orders-open`、`positions`、`activities --type CFEE`（加密货币手续费的活动类型是 `CFEE`，`FEE` 是美元计价的费用，P2-T03 查文档确认）、`record <symbols> <分钟> <文件>`。
- 下单前打印订单摘要并要求输入 `yes` 确认。

**验证：** 对 mock 执行每个命令一次，输出合理。

**Checklist：**
- [x] 全部命令可用
- [x] 下单需要确认
- [x] `--target=paper` 时同样受 live 保护

**说明（2026-12-06 完成时）：**
- 模块 `tools/alpaca-probe`（根包 `com.cryptotrading.alpacaprobe`，有 `ArchitectureTest`）：命令在 `controller/ProbeCommands`，经 `service/ProbeService` 调用 starter 的 `AlpacaTradingApi`、`AlpacaMarketDataApi`、`MarketDataStream`、`TradeUpdatesStream`。用法见 `docs/alpaca-mock/alpaca-probe.md`。
- **Spring Shell 4.0.4**（最新版，基于 Boot 4.0.10 构建）在 Boot 4.1.3 上可用。4.x 的注解是 `org.springframework.shell.core.command.annotation.@Command / @Option / @Argument / @Arguments`，和 3.x 不同。兼容性记录见 `docs/verification/compatibility.md` P2-T08。
- **运行方式**：`scripts/alpaca-probe.sh` 先用 Gradle 构建 jar（任务 `launchInfo` 写出工具链 JDK 和 jar 的路径），再直接 `java -jar`。这样交互模式有真正的终端，一条命令模式的退出码就是命令自己的，也没有 Gradle 的输出。不带命令时进入交互式 shell；带命令时只执行这一条，失败时退出码为 1。开头的 `--名称=值` 参数是 Spring 属性。为此替换了 Spring Shell 的 `springShellApplicationRunner`（`ProbeShellRunner`）：Spring Shell 自带的运行器要么只做交互，要么只做非交互，而且会把 `--target=…` 也当成命令。
- **执行中自己决定的细节（2026-12-06 用户确认，只调整了 Key 的来源）**：
  - `--target` 默认是 `mock`，避免忘写参数时连到真实模拟盘。实现上 target 就是 Spring profile（`application-mock.yml` / `application-paper.yml`），只接受这两个值。
  - **（按用户要求调整）** `--target=paper` 的 Key 和服务一样从 Vault 读取：`scripts/vault-init.sh` 新增只读策略和 AppRole `probe`，ID 是 `.env.local` 的 `VAULT_ROLE_ID_PROBE` / `VAULT_SECRET_ID_PROBE`（`.env.example` 已加空值键，`dev.sh up core` 生成并注册）。`application-paper.yml` 导入 `vault://secret/crypto-trading/alpaca`，开启 `fail-fast`：Vault 连不上或 AppRole 不对时启动直接失败，并显示 Vault 的错误。脚本只导出这两个 ID，不再读取 `ALPACA_KEY_ID` / `ALPACA_SECRET_KEY`。`target` 命令显示 Key ID 的前 4 位，可以在不访问 Alpaca 的情况下确认 Key 已读到。
  - probe 不连 Redis，所以不经过 `AlpacaRateLimiter`（手动请求很少）；starter 的重试、熔断照常生效。
  - 下单确认只认 `yes`，不提供跳过确认的选项。`client_order_id` 自动生成为 `probe-<UUID>`。
  - 提示符显示目标：`probe:mock>`，paper 时是红色的 `probe:PAPER>`；paper 的下单摘要里也有 `<-- REAL PAPER ACCOUNT`。
  - 流式命令和录制最长 2 小时；`record` 不覆盖已有文件，`assets` 不带参数时列出全部交易对，`book` 有 `--depth`。
  - 多了一个 `target` 命令，显示当前连接的目标。
- `--target=paper` 同样受 live 保护：probe 用的就是 starter 的自动配置，`AlpacaLiveGuard` 在启动时检查地址和 Key。测试里把 `alpaca.trading-url` 改成 `https://api.alpaca.markets`，启动时被拒绝。
- **执行中的一次误操作**：在 mock 上验证错误输出时，有一条命令同时传了 `--target=mock` 和 `--target=paper`，可能向真实模拟盘发出了一次只读的 `GET /v2/account`。这条命令以失败结束，没有下单。之后对 paper 的检查都放在测试里，只启动上下文、不执行命令，不访问网络。
- 验证：
  - **对 mock 逐个执行全部命令**（`scripts/dev.sh up core mock` 的 mock，订单簿用 `/admin/orderbooks` 设置），输出都合理：
    - `target`、`account`（现金 100000）、`assets BTC/USD ETH/USD`、`quote`、`book --depth 3`；
    - `order-limit` 回答 `no` 时输出 `Not sent.`；回答 `yes` 时，0.2 BTC 中有 0.05 先成交（`partially_filled`）；
    - `order-market --notional 500` 成交 0.0051；`orders-open`、`order-get`、`order-cancel`、`positions`、`activities --type CFEE`（两条）、`activities --type FILL`；
    - 同时开着的 `stream-trades 25` 收到 `new 2, partial_fill 1, fill 1, canceled 1`；
    - `stream-market ETH/USD,BTC/USD 15` 收到 5 条订单簿快照、3 条报价；`record ETH/USD 1 …` 生成 470 字节、7 行的回放文件，格式正确；
    - 错误输入、查询不存在的订单、未知命令都输出错误信息，退出码为 1。
  - 交互模式在伪终端（`script`）中验证：提示符、命令、下单确认（回答 `no` 时不发送）、`exit`。
  - `./gradlew :tools:alpaca-probe:test`：12 个测试，全部通过（调整前的 15 个连续 3 次通过；paper 的 3 个移到了 integrationTest）。
    - `ProbeAgainstMockTest` 7 个：在同一个 JVM 里启动一个真实的 alpaca-mock，覆盖只读命令；下单不确认就不发送，确认后部分成交、查询、撤单、按金额下单、活动；非法输入在发送前就被拒绝；两个流同时打印成交和行情；录制文件可以读回，已存在时拒绝覆盖；一条命令模式的输出和退出码（0 / 1 / 未知命令）；一条命令模式从标准输入读取 `yes`。
    - `TargetTest` 2 个：默认 mock；其他目标被拒绝。
    - `./gradlew :tools:alpaca-probe:integrationTest`：`PaperTargetTest` 5 个（Testcontainers Vault，按 `vault-init.sh` 的方式建策略和 AppRole）：paper 从 Vault 读到 Key、使用模拟盘地址，`target` 显示 `PKPR****`，日志里没有密钥；paper 加 live 地址被 live 保护拒绝；没有读权限的 AppRole（403）、错误的 secret-id、Vault 连不上，启动都会失败。
    - 本机：`scripts/dev.sh up core` 生成并注册 AppRole `probe`；`scripts/alpaca-probe.sh --target=paper target` 从本地 Vault 读到 Key（只显示前 4 位，这个命令不发 Alpaca 请求）；用错误的 secret-id 时启动失败（`invalid role or secret ID`）。
    - `ProbeShellRunnerTest` 2 个、`ArchitectureTest` 1 个。

---

## P2-T09 真实模拟盘验证与回放录制

**目标：** 在真实模拟盘上验证 design.md 的关键假设，并录制回放数据。

**实现要点：** 使用 alpaca-probe `--target=paper`。**执行任何下单操作前，先把将要执行的操作清单发给用户确认。** 每项结果写入 `docs/verification/alpaca-findings.md`（现象、证据、结论、对设计的影响）：

| 编号 | 验证内容 | 方法 |
| --- | --- | --- |
| A1 / Q2 | 同一 Key 能否同时开两条行情 WebSocket | 同时运行两个 `stream-market`，观察第二条是否被拒或第一条被断开 |
| A2 / Q2 | 同一账户能否同时开两条成交回报 WebSocket | 同上，用 `stream-trades` |
| A3 / Q3 | REST 限流数值与计算方式 | 查看响应头中的限流信息；必要时小规模连续请求观察 429 |
| A5 / Q4 | 账户初始权益；能否调整 | `account` 查看现金与权益；在 Alpaca 网页控制台确认模拟账户能否重置、可选金额 |
| Q6 | 免费行情额度 | 同时订阅 5 个交易对的成交、报价、订单簿、K 线 10 分钟，观察是否被限制 |
| Q8 | 成交回报事件类型 | 对照官方文档列出全部类型；下单、部分成交、撤单时记录实际收到的事件 |
| Q11 | 同一账户的买卖单能否互相成交 | 先市价买入少量 BTC；再挂一个高于市价的卖单和一个同价的买单，观察是否被拒、是否成交 |
| Q5 | 模拟盘是否收取手续费 | 成交后次日查 `activities --type CFEE`（必要时也查 `FEE`） |
| — | 5 个默认交易对是否都可交易，各自的最小下单量与精度 | `assets` |

完成后录制回放：`record BTC/USD,ETH/USD,SOL/USD,LTC/USD,DOGE/USD 10 replay-default.jsonl.gz`，放入 alpaca-mock 资源目录；文件超过 10MB 时停止并询问存放方式。

**停止条件：** 任何一项结果与 design.md 的假设不一致（例如允许多条连接、自成交被拒、某个交易对不可交易），整理影响和可选方案交给用户决策。

**Checklist：**
- [x] 下单操作已事先获得用户确认
- [x] 表中每一项都有结论和证据（剩两点补充：Q5 的 `CFEE` 活动次日查看入账时间；A5 能否重置由用户在控制台确认）
- [x] 与设计不一致的项已报告并有用户决定
- [x] 回放文件已录制并可被 mock 使用
- [x] 验证中下的单已全部撤销或平仓，账户恢复原状（或记录残留持仓）

**说明（2026-12-06 完成时）：**
- 结果全部记在 `docs/verification/alpaca-findings.md`。一致：A1、A3（200 次/分钟）、A5（10 万美元）、Q6、5 个交易对、Q8。**不一致**：A2（允许多条成交回报连接，两条收到相同事件）、Q11（自成交被拒：`potential wash trade detected`）。新发现：买单最低 10 USD、手续费在成交时扣 0.25%、事件先 `pending_new` 再 `new`、按金额下单实际花费约 notional / 1.02、`FILL` 活动的交易对带斜杠、交易 API 和行情 API 各自计 200 次、订单簿增量不带 `r`。
- 下单按用户确认的清单执行；第 3 步因 10 USD 下限被拒，经用户确认把数量从 0.0002 改为 0.00022 后重试。结束时没有持仓和挂单，现金 99,999.94（少 0.06 USD）。
- alpaca-probe 新增只读命令 `rate-limit`（打印交易 API、行情 API 各一次请求的限流响应头），用于 A3。
- alpaca-mock 按实测调整：默认交易规则改为模拟盘的值；受理时先发 `pending_new`；买单成本低于 10 USD 返回 403；限价单与本账户反向挂单交叉时返回 wash trade 的 403；`FILL` 活动的交易对带斜杠；放入默认回放文件（1.8 MB）。mock 测试 35 个通过。
- **用户决定**：A2 按 design.md Q2 保留 Leader；Q11 选方案 ①（风控 R08：下单前检查平台内限价交叉，Alpaca 的 403 作兜底），已写入 design.md 5.5 和待定问题表，P5 实现。补测确认市价单不受自成交防护影响（第二轮下单经用户确认；中途本机网络中断约 2 分钟，恢复后先核对了订单和成交，没有多余的订单）。两轮结束时账户无持仓、无挂单，现金 99,999.72 USD。
- design.md 待定问题表 Q2–Q6、Q8、Q11 补上了实测结论。

---

## P2 阶段验收

- [x] starter 全部单元测试与集成测试通过
- [x] alpaca-probe 对真实模拟盘和 mock 都能完成"查账户 → 下单 → 收到回报 → 撤单"
- [x] mock 故障注入可用
- [x] `alpaca-findings.md` 完成，不一致项已由用户决定
- [x] Key 只存在于 `.env.local` 与 Vault

**阶段验收说明（2026-12-06）：**
- **测试**：starter 单元测试 129 个、集成测试 16 个（`--rerun`，不用缓存）全部通过。CI 的命令 `./gradlew build integrationTest jacocoTestReport` 通过，其中 alpaca-mock 35 个、alpaca-probe 单元 12 个、集成 5 个。
- **真实模拟盘**：沿用 P2-T09 的记录（用户确认的清单，`docs/verification/alpaca-findings.md`）。`account` 查到 10 万美元；限价卖单 0.0002 BTC @ 47,413 收到 `pending_new` / `new`，撤单后收到 `canceled`；两条 `stream-trades` 实时打印了全部事件；市价单的成交也收到 `fill`。阶段验收没有再在模拟盘下单。
- **alpaca-mock**（`scripts/dev.sh up mock` 重建镜像，带默认回放）：
  - 同样的命令走一遍：`account`（100000）→ `quote` → `order-limit BTC/USD buy 0.001 <买一 × 0.95>` → `stream-trades` 收到 `pending_new`、`new` → `order-cancel` → 收到 `canceled`；
  - 故障注入：`reorder_rate` 下撤单事件被扣住，最长等待后照常送达；`/admin/faults/disconnect` 让成交回报流收到 1001 后自动重连；`rate429` 让 `account` 重试后以 429 报错退出（退出码 1）；清除故障后恢复正常。
  - 各项故障另有 mock 的自动化测试（P2-T07）。
- **Key**：用 `.env.local` 里的值做检查，只统计出现次数、不打印。仓库文件（包括未跟踪的）、全部 git 历史、录制和回放文件、各模块构建输出里，Key ID 和 Secret 都是 0 次。Vault 的 `secret/crypto-trading/alpaca` 有 `key-id`、`secret-key` 两个字段。`.env.local`、`recordings/` 在 `.gitignore` 中。probe 的 `target` 只显示 Key ID 的前 4 位。
- **留到阶段之后的两件小事**（不影响验收）：2026-12-07 查一次 `activities --type CFEE`，看手续费活动什么时候入账（Q5 的结论已经有了）；模拟账户能否重置，由用户在 Alpaca 控制台确认（A5 的权益数值已经验证）。
