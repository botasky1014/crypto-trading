# crypto-trading

学习用的加密货币交易微服务项目：Spring Boot / Spring Cloud 后端 + Vue 前端，接入 Alpaca **加密货币现货模拟盘**（禁止连接 live 环境）。

## 文档

| 文档 | 内容 |
| --- | --- |
| [docs/design.md](docs/design.md) | 系统设计（唯一依据） |
| [docs/plan.md](docs/plan.md) | 实施总览：执行规则、端口约定、常用命令、关键场景、进度（当前：P9 云原生与自动扩缩容进行中，P9-T14 k3d 连真实模拟盘的开关已完成） |
| [docs/plans/](docs/plans/) | 各阶段（P0–P10）的任务、验证步骤和停止条件 |
| [docs/setup/macos.md](docs/setup/macos.md) | macOS 本机环境准备 |
| [docs/alpaca-mock/](docs/alpaca-mock/) | alpaca-mock 接口与故障注入（`README.md`）、回放文件格式（`replay-format.md`）、命令行工具 alpaca-probe（`alpaca-probe.md`） |
| [docs/operations/diagnostics.md](docs/operations/diagnostics.md) | 诊断工具：Arthas、JFR（虚拟线程 pinning）、"订单卡在 SUBMITTING"排查示例 |
| [docs/operations/ec2.md](docs/operations/ec2.md) | 备用 EC2 环境（16 vCPU / 64 GiB）：创建实例的要求、初始化、SSH 隧道、按设计副本压测、单一 Alpaca 连接与环境切换 |
| [docs/verification/](docs/verification/) | 验证记录（版本兼容性、内存实测、Alpaca 模拟盘实测结论） |
| [docs/experiments/](docs/experiments/) | 对照实验：Spring Cloud Kubernetes（ConfigMap、Kubernetes Service、Lease）与默认的 Nacos + JDBC 锁（`k8s-native.md`，P9-T08） |
| [deploy/keycloak/README.md](deploy/keycloak/README.md) | Keycloak realm、开发账号、client 与服务间认证 |
| [CLAUDE.md](CLAUDE.md) | 给 AI 编码助手的工作规则 |

## 服务一览

| 服务 | 端口 | 职责 | 依赖的中间件（`scripts/dev.sh up …`） |
| --- | --- | --- | --- |
| `gateway` | 8080 | 所有浏览器请求的入口：JWT 校验、路由、限流，聚合各服务文档提供 Swagger UI | `core` |
| `account` | 8081 | 用户档案与偏好（`/api/me`），首次登录开户（调用 ledger 内部接口划拨初始资金），业务配置管理接口（`/api/admin/configs`，写 Nacos 并审计），自助重置账户（`/api/me/reset`，Saga：暂停策略 → 撤单 → 卖出 → 账本重置） | `core` `mq` |
| `market-data` | 8082（第二个实例 8092） | 订阅 Alpaca 行情流（只有 Leader 持有连接）、维护订单簿、K 线聚合（Kafka Streams）与回补、行情写入 Redis 供风控使用、浏览器 WebSocket 推送（`/ws`，一次性票据认证，含余额、订单等用户私有频道）；给 strategy 的历史 K 线内部接口 | `core` `mq` `mock` |
| `risk` | 9095（gRPC）/ 8084（Actuator） | 下单前风控规则（参数在 Nacos `risk.yaml`，不重启刷新），读取 market-data 写入 Redis 的交易规则和价格；R06 / R07 读 ledger 的持仓汇总；阈值变化时发审计 `RISK_RULE_APPLIED` | `core` `mq` |
| `order` | 8083 | 下单（Saga：风控 → 冻结 → 提交 Alpaca）、撤单、订单查询；成交回报处理（只有 Leader 持有回报连接）；UNKNOWN 恢复与未完结订单轮询；给 account（重置）和 strategy 的内部下单 / 撤单接口 | `core` `mq` `mock`，并需要 risk、ledger |
| `ledger` | 8085 | 账本：PLATFORM 资金池、开户划拨、冻结 / 解冻、成交入账、分录、与 Alpaca 对账、每日手续费调整；余额与分录查询，资金池管理接口；持仓与盈亏读模型（`/api/portfolio`、净值曲线） | `core` `mq` `mock` |
| `strategy` | 8086 | 策略实例管理（`/api/strategies`，均线交叉 `MA_CROSS`、网格 `GRID`、定投 `DCA`），多实例按 HRW 分片运行，信号经 Outbox 写入后由执行器调用 order 内部接口下单 | `core` `mq`，并需要 market-data、order、ledger |
| `audit-service` | 8087 | 汇总各服务的审计事件（`audit.events`），只追加存储，每个 Kafka 分区一条 SHA-256 哈希链，每日校验；管理员审计查询 `/api/admin/audit-logs`、立即校验 `/api/admin/audit-chain/check`，用户的操作记录 `/api/me/activity` | `core` `mq` |

- Profile：`core` = PostgreSQL、Redis、Nacos、Vault、Keycloak；`mq` = Kafka、Apicurio Registry、Kafka UI（需要 `core`）；`obs` = Prometheus、Grafana、Loki、Tempo、Alloy、OTel Collector；`obs-extra` = PostgreSQL、Redis、Kafka 的 exporter（需要 `core`、`mq`、`obs`，内存紧张时可不启动）；`mock` = alpaca-mock。
- 每个服务的配置来自 Nacos（命名空间 `dev`，`common.yaml` + `<服务名>.yaml`，初始内容在 `deploy/nacos/dev/`），密钥来自 Vault（AppRole，role-id / secret-id 在 `.env.local`）和 `.env.local`；数据库是同一个 PostgreSQL 中各自的 schema 和登录角色。
- 服务之间：order → risk 走 gRPC（`libs/risk-proto`）；同步调用走内部 HTTP 接口 `/internal/**`（Keycloak client_credentials 令牌，契约在 `libs/<被调用方>-api`）：account、order、risk、strategy → ledger（`ledger-api`），account、strategy → order（`order-api`），account → strategy（`strategy-api`），strategy → market-data（`market-data-api`）；事件经 Outbox 写入 Kafka（Avro，`libs/events-schema`）。
- 连接 Alpaca 的服务（market-data、order、ledger）默认连 alpaca-mock（Spring profile `mock`）。只有任务明确要求连真实模拟盘时，才用 `ALPACA_TARGET=paper` 启动，且同一时间只能有一个环境连接真实模拟盘。

## 快速开始

1. 按 [docs/setup/macos.md](docs/setup/macos.md) 准备本机环境。
2. 运行环境自检，所有必需项应为 OK：

   ```bash
   scripts/doctor.sh
   ```

3. 构建，并启动本地中间件：

   ```bash
   ./gradlew build
   scripts/dev.sh up core
   ```

   首次运行会在 `.env.local` 中生成本地密码。Nacos 控制台：http://localhost:8849（用户 `nacos`，密码见 `.env.local` 的 `NACOS_ADMIN_PASSWORD`）。

   Keycloak：http://localhost:8180（管理员 `kc-admin`，密码见 `.env.local` 的 `KEYCLOAK_ADMIN_PASSWORD`），realm `crypto-trading` 自动导入，开发账号见 [deploy/keycloak/README.md](deploy/keycloak/README.md)。`up core` 同时会创建 Nacos 命名空间 `dev`，发布 `deploy/nacos/` 中的初始配置（已存在的不覆盖），并创建服务用的 Nacos 账号 `svc-dev`、`config-admin`（密码同样在 `.env.local`），创建 / 更新 Keycloak 服务 client（`scripts/keycloak-service-clients.sh`），最后执行 `scripts/vault-init.sh` 初始化 Vault（见下面的"密钥"一节）。

   需要完整交易链路时，一次启动全部（不含可观测性）：

   ```bash
   scripts/dev.sh up core mq mock
   ```

   `up mock` 会先用 Jib 构建 alpaca-mock 镜像。Kafka 不自动建 Topic，首次启动 `mq`（或删除数据卷后）要创建 Topic 并注册 Avro Schema，两个脚本都可以重复执行：

   ```bash
   scripts/kafka-topics.sh
   scripts/schema-register.sh
   ```

   Kafka UI：http://localhost:8089；Apicurio Registry：http://localhost:8088。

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

6. 启动其余服务（需要 `scripts/dev.sh up core mq mock`），每个服务一个终端，或用 IntelliJ 中同名的运行配置。建议顺序：

   ```bash
   ./gradlew :services:ledger:bootRun
   ./gradlew :services:market-data:bootRun
   ./gradlew :services:risk:bootRun
   ./gradlew :services:order:bootRun
   ./gradlew :services:strategy:bootRun
   ```

   - **ledger**（8085）：新用户首次登录时由 account 调用它开户（PLATFORM 资金池划拨 1,000 USD），所以要在用户登录前启动。`http/ledger.http` 查询余额、分录、资金池和对账差异。
   - **market-data**（8082）：启动后从 alpaca-mock 接收行情。`http/market-data.http` 查询交易对、快照和 K 线。故障切换演练时再用运行配置 `market-data-2` 启动第二个实例（8092），两个实例选举 Leader，杀掉 Leader 后另一个接管。
   - **risk**（gRPC 9095）：没有 HTTP 接口，8084 只有 Actuator；依赖 market-data 写入 Redis 的交易规则和价格。
   - **order**（8083）：下单需要 risk、ledger 已在运行。`http/order.http` 下单、撤单、查询。
   - **strategy**（8086）：需要 market-data、order、ledger。`http/strategy.http` 创建、启动、暂停策略和查询信号。
   - **audit-service**（8087）：`./gradlew :services:audit-service:bootRun`，汇总各服务的审计记录。数据库运行账号是 `audit_app`（`up core` 创建），Flyway 用 schema 属主 `audit`；Grafana 用只读账号 `grafana_audit`（同样由 `up core` 创建，只能读审计记录的元数据）。

   连真实模拟盘（仅在任务要求时）：`ALPACA_TARGET=paper ./gradlew :services:<name>:bootRun`。

7. 启动前端（http://localhost:5173，需要 gateway 和 account 同时运行）：

   ```bash
   pnpm -C web install
   pnpm -C web dev
   ```

   点"登录"跳到 Keycloak，可以自助注册，也可以用开发账号 `alice`。前端检查：`pnpm -C web test`、`pnpm -C web lint`、`pnpm -C web build`（`./gradlew build` 也会全部执行）。后端接口变化后，在服务运行时用 `pnpm -C web gen:api` 重新生成 `web/src/shared/api/types.ts`。

   | 页面 | 内容 | 需要的服务 |
   | --- | --- | --- |
   | `/` | 行情列表（实时推送） | market-data |
   | `/trade/BTC-USD` | K 线、订单簿、下市价 / 限价单、当前委托与撤单 | market-data、order、risk、ledger |
   | `/orders` | 订单历史和成交明细 | order |
   | `/portfolio` | 资产：总资产与盈亏（按实时价格估值）、持仓、资产分布、净值曲线（1 天 / 7 天 / 30 天）、各币种余额 | ledger、market-data |
   | `/admin/platform` | 资金池管理：PLATFORM 余额、可开户人数、对账结果与差异确认（需要 `admin` 角色，开发账号 `admin`） | ledger |
   | `/admin/audit` | 审计日志查询与修改前后对比（admin） | audit-service |
   | `/admin/configs` | 业务配置修改：编辑 YAML、差异预览、必填原因（admin） | account |
   | `/settings` | 个人资料、偏好、重置账户（二次确认、进度）、我的操作记录 | account、audit-service |
   | `/strategies` | 策略：创建（表单按参数 schema 生成）、启动 / 暂停 / 删除、信号与对应订单 | strategy、order |

   页面支持中英文切换。

   E2E 测试（需要 `core mq mock` 和 gateway、account、ledger、market-data、order、risk、audit-service、strategy 全部在运行，启动前会逐个检查；`smoke.spec.ts` 覆盖注册登录、开户、行情、语言切换，`trading.spec.ts` 覆盖下单、撤单、订单历史，`reset.spec.ts` 覆盖自助重置（含重置时策略自动暂停），`strategies.spec.ts` 覆盖三种策略的创建、运行与定投首笔订单，`admin.spec.ts` 用开发账号 `admin`（密码从 `.env.local` 读取）修改配置后在审计页查到记录）：首次先 `pnpm -C web exec playwright install chromium`，之后 `pnpm -C web e2e`。8 个服务可以用 `scripts/e2e-stack.sh up` 一次启动（以 jar 进程运行，环境与 `bootRun` 相同，已经在运行的不动；`status` 查看、`down` 停止它启动的进程）。GitHub Actions 的 `E2E` 工作流（`.github/workflows/e2e.yml`）每天 18:00 UTC 用同样的方式在运行器上跑全部用例，也可以在 Actions 页面手动触发。失败时截图、录像在 `web/test-results/`，报告用 `pnpm -C web e2e:report` 打开。

8. 查看指标：

   ```bash
   scripts/dev.sh up core obs
   ```

   Prometheus：http://localhost:9090/targets；Grafana：http://localhost:3000，点 "Sign in with Keycloak"，用 Keycloak 中有 `admin` 角色的账号登录（开发账号 `admin`），首页就是 `Service Instances` 大盘；另有 `Overview`、`Trading`、`Platform Funds`、`Market Data`、`Middleware`、`Audit`、`Autoscaling`、`Nodes & Cluster`（后两个在 P9 的 k3d 中才有数据），每个大盘顶部的 "Dashboards" 下拉可以切换，变量 `Service` 过滤服务（`Audit` 直接查审计库，需要 audit-service 至少启动过一次以完成授权）。没有 `admin` 角色的用户会被拒绝。Grafana 内置管理员 `grafana-admin`（密码是 `.env.local` 的 `GRAFANA_ADMIN_PASSWORD`）只在应急时用，用法见 [P1 计划](docs/plans/P1-auth-gateway-frontend.md) 中 P1-T08 的说明。新服务要在 `deploy/compose/prometheus/targets/*.json` 中加抓取目标。中间件的指标：Nacos、Keycloak 自带（`core` 就有），PostgreSQL、Redis、Kafka 要再启动 `scripts/dev.sh up core mq obs obs-extra`，都在 Prometheus 的 `middleware` 任务里（`application` 标签为 `nacos`、`keycloak`、`postgres`、`redis`、`kafka`）。

   链路与日志（P8 起）：服务把 Trace 用 OTLP 发到 OTel Collector（`localhost:4317` / `4318`），Collector 转给 Tempo（http://localhost:3200）；Alloy 把仓库根目录 `logs/*.json`（服务在 `dev` profile 下写的 JSON 日志，已忽略）送进 Loki（http://localhost:3100），Alloy 调试界面 http://localhost:12345。在 Grafana Explore 中，日志行的 "View trace" 跳到 Tempo，Trace 的 "Logs for this trace" 跳回 Loki，指标面板的 Exemplar 跳到 Trace。Collector 做尾部采样：错误和慢请求（> 1 秒）全部保留，其余保留 10%；本地排查时可以用 `OTEL_SAMPLING_PERCENTAGE=100 scripts/dev.sh up obs` 临时全部保留（否则大部分 Exemplar 指向的 Trace 已被丢弃）。服务的导出地址在 Nacos `common.yaml`。用 `./gradlew :services:<name>:bootRun`（或 IntelliJ 运行配置）启动的服务带 profile `dev`，日志同时写到 `logs/<服务名>.json`；Keycloak 的日志（含登录等用户事件、管理事件）写到 `logs/keycloak.json`。在 Grafana Explore 中用 Loki 按 `{service_name="order"}`、`| trace_id="..."` 查询。`scripts/check-log-secrets.sh` 检查这些日志中有没有令牌、密钥。服务运行时 `./gradlew :libs:common-observability:metricsCheck` 对照 design.md 9.3 检查业务指标和标签。告警规则在 `deploy/grafana/provisioning/alerting/alerts.yml`，只在 Grafana 的 Alerting 页面查看。排查运行中的服务（Arthas、JFR）见 [docs/operations/diagnostics.md](docs/operations/diagnostics.md)。内存紧张时可以停掉不用的组件，见 [docs/verification/memory.md](docs/verification/memory.md) P8-T01。

9. 停止中间件：`scripts/dev.sh down`（保留数据卷）；`scripts/dev.sh stats` 查看容器内存；`scripts/dev.sh reset` 删除全部数据卷（会先确认）。其他命令见 [docs/plan.md](docs/plan.md) 第 5 节。

## 镜像

服务、alpaca-mock 用 Jib 构建（约定插件 `crypto-trading.container-image`，基础镜像 Temurin 25 JRE，JVM 参数 `-XX:MaxRAMPercentage=50`，P9-T09 起；k3d 限额 768 MiB，堆 384 MiB；gateway 1280 MiB、market-data 1 GiB），前端用 `web/Dockerfile`（Nginx，非 root，端口 8080）。

```bash
./gradlew jibDockerBuild
```

```bash
docker build -t crypto-trading/web:dev web
```

本地构建只有本机架构（Apple 芯片上是 arm64），镜像名 `crypto-trading/<模块>:dev`，之后可以导入 k3d。推送到 GHCR 只由 CI 完成：main 分支的构建和 Schema 检查都通过后，`ci.yml` 的 `images` 作业推送 `ghcr.io/<owner>/crypto-trading/<模块>:<提交 SHA>`（`linux/arm64` + `linux/amd64`，8 个服务、alpaca-mock、observability-probe 和 `web`）。前端的 `VITE_*` 在构建时确定，不传 `--build-arg` 时用 `web/.env` 的本地地址。

## k3d 集群（P9 起）

先停掉 Compose（`scripts/dev.sh down`，本机内存不够同时运行），安装 `brew install k3d helm`（kubectl 用 Docker Desktop 自带的），可以在 `.env.local` 填 `GHCR_USERNAME`、`GHCR_READ_TOKEN`（只有 `read:packages` 的 classic 令牌，见 [docs/setup/macos.md](docs/setup/macos.md)；GHCR 上的镜像是公开的，不填也能拉取）：

```bash
deploy/k3d/create-cluster.sh
```

```bash
deploy/k3d/delete-cluster.sh
```

单节点 k3s（版本固定在 `deploy/k3d/cluster.yaml`），kubectl 上下文 `k3d-crypto-trading`；入口 https://localhost:8443（P9-T06 起）。节点带着令牌从 GHCR 拉镜像；本地构建的镜像用 `deploy/k3d/import-images.sh` 导入。环境差异（副本范围等）在 `deploy/helm/values-local.yaml` / `values-ec2.yaml`。

安装中间件（命名空间 `ct-infra`：CloudNativePG 的 PostgreSQL + TimescaleDB、Strimzi Kafka、Redis、Nacos、Keycloak、Vault、Apicurio，以及和 Compose 相同的初始化），可重复执行，空集群约 4 分钟：

```bash
deploy/k3d/install-infra.sh
```

然后安装应用（命名空间 `ct-app`：8 个服务、alpaca-mock、web），默认用本地镜像（先 `./gradlew jibDockerBuild` 和 `docker build -t crypto-trading/web:dev web`），`--tag <提交 SHA>` 改用 GHCR 上 CI 推送的镜像：

```bash
deploy/k3d/install-apps.sh
```

日常用 Argo CD 部署（P9-T05）：它从 GitOps 仓库 [crypto-trading-gitops](https://github.com/botasky1014/crypto-trading-gitops) 同步全部组件，main 分支的每个提交在 CI 推送镜像后自动部署。在空集群或上面两个脚本装好的集群上执行一次：

```bash
deploy/k3d/bootstrap-argocd.sh
```

之后改副本数等写在 GitOps 仓库的 `envs/local.yaml`；改了 `.env.local` 就再执行一次这个脚本。入口（P9-T06，Envoy Gateway）全部在 https://localhost:8443：前端 `/`，API、WebSocket、Swagger UI 经 gateway，Keycloak `/auth`（管理控制台 `/auth/admin`），Argo CD `/argocd`。证书由集群里的自签名 CA 签发；不想看到浏览器警告就把这个 CA 加入"钥匙串访问"并设为信任（会改系统的信任设置，自己决定）：

```bash
kubectl -n cert-manager get secret crypto-trading-ca -o jsonpath='{.data.ca\.crt}' | base64 -d > crypto-trading-ca.crt
```

```bash
sudo security add-trusted-cert -d -r trustRoot -k /Library/Keychains/System.keychain crypto-trading-ca.crt
```

E2E 测试也可以对着 k3d 跑：`E2E_BASE_URL=https://localhost:8443 pnpm -C web e2e`。前端镜像要按 k3d 的地址构建：`docker build --build-arg VITE_MODE=k8s -t crypto-trading/web:dev web`（CI 推送的就是这样构建的）。

自动扩缩容（P9-T09）：每个服务一个 KEDA ScaledObject（HPA `keda-hpa-<服务>`），按 design.md 10.4 的流量指标（请求速率、WebSocket 连接数、运行中策略数、Kafka 积压）和 CPU（每个 Pod 700m）扩容，扩容每 30 秒最多翻倍、缩容 5 分钟窗口每分钟减 1；本地副本范围和阈值（设计值的 0.1 倍）在 `deploy/helm/values-local.yaml`。压测：

```bash
./gradlew :perf:gatlingRun --simulation com.cryptotrading.perf.ScalingSimulation
```

规模用 `PERF_*` 环境变量调整，测试用户 `perf-001`… 自动在 Keycloak 中创建（密码 `PERF_USER_PASSWORD`），方法和结果见 [docs/verification/perf/README.md](docs/verification/perf/README.md)；扩缩容过程在 Grafana 的 Autoscaling 大盘看。

金丝雀发布（P9-T10）：order 是 Argo Rollouts 的 `Rollout`，新版本先占一半副本，之后 5 分钟内每分钟检查一次新 Pod 的 5xx 比例（≤ 1%）和 UNKNOWN 订单数（= 0），全部通过才推进到 100%，任一次不通过自动回到旧版本。`deploy/k3d/install-apps.sh order` 会等到推进完成或报告回滚；进度用 `kubectl -n ct-app get rollout order` 和 `kubectl -n ct-app get analysisrun` 看。

网络隔离与 mTLS（P9-T11）：k3d 中 `ct-app` 默认拒绝全部网络访问，每个服务只放行 design.md 7.2 的调用方、gateway、中间件和监控；只有 order、market-data、ledger 能访问外网（Alpaca）。服务之间全部走 HTTPS，证书由 cert-manager 的内部 CA 签发，续期后服务不重启就换上新证书；内部接口 `/internal/**` 除了服务令牌还要求客户端证书。Compose 和 `bootRun` 不受影响，仍是明文 HTTP。

混沌实验与零停机（P9-T12）：`deploy/k3d/install-chaos.sh` 临时装上 Chaos Mesh，`deploy/chaos/run.sh` 在负载下杀掉 market-data / order 的 Leader、让 Kafka 停 1 分钟、给 order 到 Alpaca 的网络加 6 秒延迟，`deploy/chaos/rolling-upgrade.sh` 在负载下滚动升级全部服务；之后 `deploy/chaos/check-consistency.sh` 检查订单全部终态且与 alpaca-mock、账本一致、K 线不断档，`./gradlew :perf:pushProbe` 检查浏览器行情推送的中断时间。做法和结果见 [docs/verification/chaos/README.md](docs/verification/chaos/README.md)。

对照实验（P9-T08）：`deploy/k3d/install-apps.sh --k8s-native` 把 8 个服务切到 Spring profile `k8s-native`：配置从 ConfigMap（Chart `deploy/helm/k8s-native`，内容即 `deploy/nacos/dev`）读，服务之间经 Kubernetes Service 调用，market-data 用 Lease 对象选 Leader；不带参数再执行一次切回默认（Nacos + JDBC 锁）。这个模式下 account 的业务配置管理不可用。两种方式的对比和实测数字见 [docs/experiments/k8s-native.md](docs/experiments/k8s-native.md)。

Argo CD 界面：https://localhost:8443/argocd，用户 `admin`，密码 `kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d`。

可观测性（P9-T07，命名空间 `ct-obs`，Argo CD Application `observability`）：Grafana 在 https://localhost:8443/grafana（和 Compose 一样用 Keycloak 中有 `admin` 角色的账号登录），大盘、告警与 Compose 是同一批文件；服务由 ServiceMonitor 自动抓取，不用目标文件。Tempo 默认关闭（内存），需要看链路时把 `deploy/helm/values-local.yaml` 的 `observability.tempo.enabled` 改成 `true` 并提交到 main（CI 更新 `revision` 后由 Argo CD 部署）。直接访问 Prometheus / Loki 用端口转发：`kubectl -n ct-obs port-forward svc/prometheus-operated 9090`、`kubectl -n ct-obs port-forward svc/loki 3100`。

备用 EC2（P9-T13，design.md 10.6）：本机资源不够（按设计副本验证扩缩容、较大的压测、全部可观测性组件）时，在一台 16 vCPU / 64 GiB 的 EC2 上用同样的 k3d、Chart 和 Argo CD 运行，环境值是 `deploy/helm/values-ec2.yaml`（设计副本和阈值、Tempo 打开、保留期更长）。实例在 AWS 控制台手动创建（安全组只开放 SSH 给自己的 IP），在实例上执行 `deploy/ec2/bootstrap.sh` 装好工具、克隆仓库，再 `deploy/k3d/create-cluster.sh` 和 `deploy/k3d/bootstrap-argocd.sh --env ec2`；在自己的电脑上先停掉本地集群（`k3d cluster stop crypto-trading`），再建立隧道：

```bash
scripts/ec2-tunnel.sh --identity ~/.ssh/crypto-trading-ec2.pem <EC2 地址>
```

之后 https://localhost:8443 就是 EC2 上的环境，Nacos 控制台在 http://localhost:8849。k3d 里的服务默认连 alpaca-mock，GitOps 仓库 `envs/<env>.yaml` 的 `alpacaTarget: paper`（P9-T14）让这个环境连真实模拟盘（需要 `.env.local` 里的 Alpaca Key，只在新建的集群上切换）；同一时间只能有一个环境连接真实 Alpaca 模拟盘，切换前先停掉原环境的 market-data 和 order。完整步骤见 [docs/operations/ec2.md](docs/operations/ec2.md)。

Chart 在 `deploy/helm/library`（共用模板）和 `deploy/helm/apps/<名称>`（每个应用只写差异），改了以后用 `deploy/helm/check-charts.sh` 校验（需要 `brew install kubeconform`）。

密钥从 `.env.local` 读出后写成集群里的 Secret `infra-secrets` / `app-secrets`，不进 Git；改了 `.env.local` 再执行一次即可（相关的初始化 Job 会重跑）。PostgreSQL 镜像（`deploy/postgres/Dockerfile`）由脚本在本机构建后导入节点。调试时用 `kubectl -n ct-infra port-forward svc/<名称> <端口>`；看 Vault 日志时注意 dev 模式会打印根令牌。

## Alpaca 工具

- **alpaca-mock**（`tools/alpaca-mock`，REST 8099 / WebSocket 8098）：在内存中模拟 Alpaca 的交易 API、行情 API 和两个 WebSocket 流，回放录制的行情并撮合订单；测试和本地开发默认连它。`/admin` 下有重置、故障注入（429、延迟、成交回报丢失 / 重复 / 乱序、拒单、断开连接）、设置订单簿等接口。启动：`scripts/dev.sh up mock` 或 `./gradlew :tools:alpaca-mock:bootRun`。详见 [docs/alpaca-mock/README.md](docs/alpaca-mock/README.md)。
- **alpaca-probe**（`tools/alpaca-probe`）：命令行查看账户、行情，下单、撤单，订阅流。下单前总会要求输入 `yes`。

  ```bash
  scripts/alpaca-probe.sh --target=mock            # 交互式，help 列出命令
  scripts/alpaca-probe.sh --target=mock account    # 执行一条命令后退出
  ```

  `--target=paper` 连真实模拟盘（Key 从 Vault 读取，需要 `core`；先停掉 market-data、order）。详见 [docs/alpaca-mock/alpaca-probe.md](docs/alpaca-mock/alpaca-probe.md)。

## 目录

| 目录 | 用途 |
| --- | --- |
| `docs/` | 设计、计划、环境准备、alpaca-mock 文档、验证记录 |
| `scripts/` | 开发脚本，见下表 |
| `build-logic/`、`platform/` | Gradle 约定插件、版本平台 |
| `libs/` | 公共库：`common-core`、`common-web`、`common-mybatis`、`common-observability`、`common-kafka`（Kafka / Avro / Outbox）、`common-leader`（Leader 选举：JDBC 锁，`k8s-native` 下 market-data 用 Lease）、`common-k8s-native`（P9-T08 对照实验：Spring Cloud Kubernetes 的配置、服务发现，只在 profile `k8s-native` 下生效）、`common-audit`（`@Audited` 审计，与业务同事务写入 `audit_outbox`）、`architecture-rules`（ArchUnit 规则）、`alpaca-spring-boot-starter`（Alpaca 客户端、两级令牌桶限流、WebSocket 客户端、live 环境保护）；服务间契约 `events-schema`（Avro 事件：行情、余额、订单、审计、策略信号）、`risk-proto`（gRPC）、`ledger-api` / `order-api` / `strategy-api` / `market-data-api`（内部 HTTP 接口） |
| `services/` | 微服务：`gateway`、`account`、`market-data`、`order`、`risk`、`ledger`、`strategy`、`audit-service`，见"服务一览" |
| `perf/` | Gatling 压测（P9-T09，关键场景 10、12）：对着 k3d 入口下单、查询、批量建策略、WebSocket 连接；记录在 [docs/verification/perf/](docs/verification/perf/README.md) |
| `tools/` | `alpaca-mock`（Alpaca 模拟服务）、`alpaca-probe`（Alpaca 命令行）、`observability-probe`（只依赖 common-observability 的空服务，验证新服务自动接入） |
| `web/` | Vue 前端（Vite、pnpm）；`src/modules/` 按页面分模块，`e2e/` 是 Playwright 测试；`Dockerfile` + `nginx.conf` 是前端镜像（Nginx） |
| `deploy/compose/` | 本地 Docker Compose 中间件（`docker-compose.yml`，PostgreSQL 初始化脚本、Prometheus 抓取目标、Apicurio 配置，Loki / Tempo / Alloy / OTel Collector 配置） |
| `deploy/k3d/` | k3d 集群配置与创建、删除、导入本地镜像、安装中间件的脚本（P9） |
| `deploy/ec2/` | 备用 EC2 的初始化脚本 `bootstrap.sh`（P9-T13，见 [docs/operations/ec2.md](docs/operations/ec2.md)） |
| `deploy/helm/infra/` | k3d 中间件 Chart（命名空间 `ct-infra`，P9-T03） |
| `deploy/helm/library/`、`deploy/helm/apps/` | 应用的库 Chart 和每个应用的 Chart（命名空间 `ct-app`，P9-T04） |
| `deploy/argocd/`、`deploy/gitops/` | Argo CD 的安装值；GitOps 仓库的初始内容和 CI 用的 `update-revision.sh`（P9-T05） |
| `deploy/helm/k8s-native/` | 对照实验的 ConfigMap（每个 Nacos Data ID 一个，P9-T08） |
| `deploy/helm/ingress/` | 入口：自签名 CA 和证书（cert-manager）、Envoy Gateway 的 Gateway 和按路径的路由（P9-T06） |
| `deploy/postgres/` | CloudNativePG 用的 PostgreSQL + TimescaleDB 镜像（P9-T03） |
| `deploy/helm/` | Helm 环境配置 `values-local.yaml` / `values-ec2.yaml`（P9；Chart 在 P9-T04 加入） |
| `deploy/keycloak/` | Keycloak realm 配置（启动时自动导入） |
| `deploy/nacos/` | Nacos 初始配置（`<命名空间>/<Data ID>`，各服务一个 `<服务名>.yaml`，公共的 `common.yaml`） |
| `deploy/grafana/` | Grafana 数据源（Prometheus、Tempo、Loki、审计库）、9 个大盘与告警规则（`provisioning/alerting/alerts.yml`，design.md 9.4，只在 Grafana 中查看；启动时自动导入） |
| `http/` | IntelliJ HTTP Client 请求文件：`account`、`gateway`、`ledger`、`market-data`、`order`、`strategy`（环境在 `http-client.env.json`） |
| `.run/` | 共享的 IntelliJ 运行配置：每个服务一个，另有 `market-data-2`（第二个实例，8092） |
| `.github/workflows/` | `ci.yml`（构建、集成测试、覆盖率、Avro 兼容性检查；main 上通过后把镜像推送到 GHCR）、`e2e.yml`（每日 E2E） |

### 脚本

| 脚本 | 用途 |
| --- | --- |
| `scripts/doctor.sh` | 本机环境自检 |
| `scripts/dev.sh` | 中间件：`up <profile...>`、`down`、`stats`、`reset`；`env` 只补全 `.env.local`（只跑 k3d 的机器用，如 EC2） |
| `scripts/ec2-tunnel.sh` | 在自己的电脑上建立到备用 EC2 的 SSH 隧道：8443（入口）、8849（Nacos 控制台）（P9-T13） |
| `scripts/vault-init.sh` | 把 Alpaca Key 和服务 client 密钥写入 Vault，创建只读策略和 AppRole（`up core` 自动执行） |
| `scripts/keycloak-service-clients.sh` | 在运行中的 Keycloak 里创建 / 更新服务 client 和 internal scope（`up core` 自动执行） |
| `scripts/check-observability.sh` | 关键场景 11：新服务自动出现在 Prometheus、Grafana 服务变量、Tempo、Loki 中（先 `up core obs` 并 `./gradlew :tools:observability-probe:bootRun`） |
| `scripts/keycloak-export.sh` | 把控制台中改过的 realm 导出回 `deploy/keycloak/`（去掉密钥） |
| `scripts/audit-archive.sh` | 手动归档并删除超过 1 年的审计分区（先 `pg_dump` 到 `backups/audit/`，写入哈希链锚点；需要输入确认，`--dry-run` 只列出） |
| `scripts/kafka-topics.sh` | 创建 / 校正 Kafka Topic 及死信 Topic（`--check` 只比较） |
| `scripts/schema-register.sh` | 向 Apicurio 注册 Avro Schema 并设置 `BACKWARD` 兼容规则（`--dry-run` 只检查） |
| `scripts/alpaca-probe.sh` | 运行 alpaca-probe |
| `scripts/e2e-stack.sh` | 一次启动 / 查看 / 停止 8 个服务（jar 进程，E2E 和每日工作流用） |
| `scripts/arthas.sh` | 用 Arthas 连接本机运行的服务（`scripts/arthas.sh order -c 'thread -n 3;stop'`；首次运行从 Maven Central 下载 Arthas，见 [docs/operations/diagnostics.md](docs/operations/diagnostics.md)） |
| `scripts/check-dashboards.sh` | 检查 Grafana 大盘的 `application` 变量与查询写法（`./gradlew build` 会执行） |
| `scripts/check-log-secrets.sh` | 扫描 `logs/` 中的凭据（模式在 `scripts/log-secret-patterns.txt`，另加 `.env.local` 中的密钥原值，只输出键名） |
| `scripts/check-no-chinese.sh` | 检查代码中没有中文（Markdown 和前端中文语言包除外；`./gradlew build` 会执行） |
| `scripts/check-no-audit-markers.sh` | 检查代码中没有遗留的 `// AUDIT:` 标注（P6-T04 起一律用 `@Audited`；`./gradlew build` 会执行） |

## 密钥

密钥只放在 `.env.local`（已被 git 忽略）或 Vault，不要提交到仓库。

平台的 Alpaca 模拟盘 Key 需要自己填进 `.env.local` 的 `ALPACA_KEY_ID`、`ALPACA_SECRET_KEY`（`dev.sh` 不会为它们生成值）。`scripts/vault-init.sh` 把它写入 Vault `secret/crypto-trading/alpaca`，把服务 client 的密钥写入 `secret/crypto-trading/keycloak/<client>`，并为每个服务创建只读策略和 AppRole（role-id / secret-id 也在 `.env.local`）。Vault 是 dev 模式，重启会丢数据，`scripts/dev.sh up core` 每次都会重新执行这个脚本，填好 Key 后也可以单独执行。连 alpaca-mock 时 mock 不检查 Key，但服务启动时仍要从 Vault 读到它。
