# crypto-trading

学习用的加密货币交易微服务项目：Spring Boot / Spring Cloud 后端 + Vue 前端，接入 Alpaca **加密货币现货模拟盘**（禁止连接 live 环境）。

## 文档

| 文档 | 内容 |
| --- | --- |
| [docs/design.md](docs/design.md) | 系统设计（唯一依据） |
| [docs/plan.md](docs/plan.md) | 实施总览：执行规则、端口约定、关键场景、进度（当前：P5 交易主链路已完成，下一步 P6 审计、配置管理与重置） |
| [docs/plans/](docs/plans/) | 各阶段（P0–P10）的任务、验证步骤和停止条件 |
| [docs/setup/macos.md](docs/setup/macos.md) | macOS 本机环境准备 |
| [docs/verification/](docs/verification/) | 验证记录（版本兼容性、内存实测等） |
| [CLAUDE.md](CLAUDE.md) | 给 AI 编码助手的工作规则 |

## 快速开始

1. 按 [docs/setup/macos.md](docs/setup/macos.md) 准备本机环境。
2. 运行环境自检，所有必需项应为 OK：

   ```bash
   scripts/doctor.sh
   ```

3. 构建，并启动本地中间件（PostgreSQL、Redis、Nacos、Vault、Keycloak）：

   ```bash
   ./gradlew build
   scripts/dev.sh up core
   ```

   首次运行会在 `.env.local` 中生成本地密码。Nacos 控制台：http://localhost:8849（用户 `nacos`，密码见 `.env.local` 的 `NACOS_ADMIN_PASSWORD`）。

   Keycloak：http://localhost:8180（管理员 `kc-admin`，密码见 `.env.local` 的 `KEYCLOAK_ADMIN_PASSWORD`），realm `crypto-trading` 自动导入，开发账号见 [deploy/keycloak/README.md](deploy/keycloak/README.md)。`up core` 同时会创建 Nacos 命名空间 `dev`，发布 `deploy/nacos/` 中的初始配置（已存在的不覆盖），并创建服务用的 Nacos 账号 `svc-dev`、`config-admin`（密码同样在 `.env.local`），最后执行 `scripts/vault-init.sh` 初始化 Vault（见下面的"密钥"一节）。

4. 启动 account 服务（用户档案与偏好，端口 8081），`bootRun` 会读取 `.env.local` 中的密钥，IntelliJ 里也可以用运行配置 `account`（`.run/account.run.xml`）：

   ```bash
   ./gradlew :services:account:bootRun
   ```

   在 IntelliJ 中打开 `http/account.http`，选择环境 `dev`，执行 `GET /api/me`：会弹出 Keycloak 登录页，用开发账号 `alice` 登录后返回档案。

5. 启动 gateway（端口 8080，所有浏览器请求的入口，account 需要同时运行）：

   ```bash
   ./gradlew :services:gateway:bootRun
   ```

   `http/gateway.http` 经网关调用接口；Swagger UI：http://localhost:8080/swagger-ui.html（点 Authorize 用 Keycloak 登录）。

6. 启动前端（http://localhost:5173，需要 gateway 和 account 同时运行）：

   ```bash
   pnpm -C web install
   pnpm -C web dev
   ```

   点"登录"跳到 Keycloak，可以自助注册，也可以用开发账号 `alice`。前端检查：`pnpm -C web test`、`pnpm -C web lint`、`pnpm -C web build`（`./gradlew build` 也会全部执行）。后端接口变化后，在服务运行时用 `pnpm -C web gen:api` 重新生成 `web/src/shared/api/types.ts`。

   交易页（`/trade/BTC-USD`）可以下市价 / 限价单、在当前委托里撤单，`/orders` 查看订单历史和成交明细；需要 order、risk、ledger、market-data 也在运行。

   E2E 测试（`smoke.spec.ts` 需要 gateway、account、market-data；`trading.spec.ts` 还需要 order、risk、ledger，连 alpaca-mock）：首次先 `pnpm -C web exec playwright install chromium`，之后 `pnpm -C web e2e`。失败时截图、录像在 `web/test-results/`，报告用 `pnpm -C web e2e:report` 打开。

7. 查看指标：

   ```bash
   scripts/dev.sh up core obs
   ```

   Prometheus：http://localhost:9090/targets；Grafana：http://localhost:3000，点 "Sign in with Keycloak"，用 Keycloak 中有 `admin` 角色的账号登录（开发账号 `admin`），首页就是 `Service Instances` 大盘；没有 `admin` 角色的用户会被拒绝。Grafana 内置管理员 `grafana-admin`（密码是 `.env.local` 的 `GRAFANA_ADMIN_PASSWORD`）只在应急时用，用法见 [P1 计划](docs/plans/P1-auth-gateway-frontend.md) 中 P1-T08 的说明。

8. 其他命令见 [docs/plan.md](docs/plan.md) 第 5 节。

## 目录

| 目录 | 用途 |
| --- | --- |
| `docs/` | 设计、计划、环境准备、验证记录 |
| `scripts/` | 开发脚本（`doctor.sh`、`dev.sh`、`vault-init.sh`、`kafka-topics.sh`、`schema-register.sh` 等） |
| `build-logic/`、`platform/` | Gradle 约定插件、版本平台 |
| `libs/` | 公共库：`common-core`、`common-web`、`common-mybatis`、`common-observability`、`common-kafka`（Kafka / Avro / Outbox）、`common-leader`（Leader 选举）、`architecture-rules`、`alpaca-spring-boot-starter`；服务间契约 `events-schema`（Avro 事件）、`risk-proto`（gRPC）、`ledger-api`（内部 HTTP 接口） |
| `services/` | 微服务：`gateway`（入口，8080）、`account`（用户档案与开户，8081）、`market-data`（行情、K 线、浏览器推送，8082）、`order`（下单、撤单、订单查询、提交 Alpaca、成交回报、UNKNOWN 恢复与未完结订单轮询，8083）、`risk`（风控，gRPC 9095）、`ledger`（账本、冻结与成交入账、对账，8085） |
| `tools/` | `alpaca-mock`（Alpaca 模拟服务，测试和本地开发默认连它，REST 8099 / WebSocket 8098）、`alpaca-probe`（Alpaca 命令行） |
| `web/` | Vue 前端（Vite、pnpm） |
| `deploy/compose/` | 本地 Docker Compose 中间件 |
| `deploy/keycloak/` | Keycloak realm 配置（启动时自动导入） |
| `deploy/nacos/` | Nacos 初始配置（`<命名空间>/<Data ID>`） |
| `deploy/grafana/` | Grafana 数据源与大盘（启动时自动导入） |
| `http/` | IntelliJ HTTP Client 请求文件（`*.http`） |
| `.run/` | 共享的 IntelliJ 运行配置 |

## 密钥

密钥只放在 `.env.local`（已被 git 忽略）或 Vault，不要提交到仓库。

平台的 Alpaca 模拟盘 Key 需要自己填进 `.env.local` 的 `ALPACA_KEY_ID`、`ALPACA_SECRET_KEY`（`dev.sh` 不会为它们生成值）。`scripts/vault-init.sh` 把它写入 Vault `secret/crypto-trading/alpaca`，并为服务创建只读策略和 AppRole（role-id / secret-id 也在 `.env.local`）。Vault 是 dev 模式，重启会丢数据，`scripts/dev.sh up core` 每次都会重新执行这个脚本，填好 Key 后也可以单独执行。
