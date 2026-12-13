# crypto-trading

学习用的加密货币交易微服务项目：Spring Boot / Spring Cloud 后端 + Vue 前端，接入 Alpaca **加密货币现货模拟盘**（禁止连接 live 环境）。用户在网页上注册登录后获得 1,000 USD 的模拟资金，可以看实时行情、下市价 / 限价单、运行均线交叉 / 网格 / 定投策略、查看持仓盈亏；所有用户共用平台的一个 Alpaca 模拟盘账户，由本地账本记账。

P0–P9 全部完成（2026-12-13），进度与各阶段的验证记录见 [docs/plan.md](docs/plan.md)。

## 目录

- [文档](#文档)
- [服务一览](#服务一览)
- [运行方式一览](#运行方式一览)
- [环境准备](#环境准备)
- [方式 A：Compose 中间件 + 本机运行服务（开发）](#方式-acompose-中间件--本机运行服务开发)
- [按需部署：每个功能要启动什么](#按需部署每个功能要启动什么)
- [方式 B：一次启动全部（联调、E2E）](#方式-b一次启动全部联调e2e)
- [方式 C：k3d 集群（云原生）](#方式-ck3d-集群云原生)
- [备用 EC2](#备用-ec2)
- [连真实模拟盘](#连真实模拟盘)
- [测试](#测试)
- [可观测性](#可观测性)
- [Alpaca 工具](#alpaca-工具)
- [仓库结构](#仓库结构)
- [密钥](#密钥)

## 文档

| 文档 | 内容 |
| --- | --- |
| [docs/design.md](docs/design.md) | 系统设计（唯一依据） |
| [docs/plan.md](docs/plan.md) | 实施总览：执行规则、端口约定、常用命令、关键场景与测试的对应、进度（P0–P9 已全部完成） |
| [docs/plans/](docs/plans/) | 各阶段（P0–P9）的任务、验证步骤、停止条件和实际验证记录 |
| [docs/setup/macos.md](docs/setup/macos.md) | macOS 本机环境准备（Linux 见[环境准备](#环境准备)） |
| [docs/alpaca-mock/](docs/alpaca-mock/) | alpaca-mock 接口与故障注入（`README.md`）、回放文件格式（`replay-format.md`）、命令行工具 alpaca-probe（`alpaca-probe.md`） |
| [docs/operations/diagnostics.md](docs/operations/diagnostics.md) | 诊断工具：Arthas、JFR（虚拟线程 pinning）、"订单卡在 SUBMITTING"排查示例，本机进程和 k3d Pod 两种做法 |
| [docs/operations/ec2.md](docs/operations/ec2.md) | 备用 EC2 环境（16 vCPU / 64 GiB）：实例要求、初始化、SSH 隧道、按设计副本压测、单一 Alpaca 连接与环境切换 |
| [docs/verification/](docs/verification/) | 验证记录：版本兼容性（`compatibility.md`）、内存实测（`memory.md`）、Alpaca 模拟盘实测结论（`alpaca-findings.md`）、大盘截图（`dashboards/`）、压测（`perf/`）、混沌实验（`chaos/`） |
| [docs/experiments/k8s-native.md](docs/experiments/k8s-native.md) | 对照实验：Spring Cloud Kubernetes（ConfigMap、Kubernetes Service、Lease）与默认的 Nacos + JDBC 锁 |
| [deploy/keycloak/README.md](deploy/keycloak/README.md) | Keycloak realm、开发账号、client 与服务间认证 |
| [deploy/gitops/README.md](deploy/gitops/README.md) | GitOps 仓库（App of Apps）的结构与 CI 更新方式 |
| [CLAUDE.md](CLAUDE.md) | 给 AI 编码助手的工作规则与实现约定 |

## 服务一览

| 服务 | 端口 | 职责 | Compose 中间件（`scripts/dev.sh up …`） | 依赖的其他服务 |
| --- | --- | --- | --- | --- |
| `gateway` | 8080 | 所有浏览器请求的入口：JWT 校验、路由、每用户限流，聚合各服务文档提供 Swagger UI | `core` | 它路由到的服务 |
| `account` | 8081 | 用户档案与偏好（`/api/me`），首次登录开户（调用 ledger 划拨初始资金），业务配置管理（`/api/admin/configs`，写 Nacos 并审计），自助重置账户（`/api/me/reset`，Saga：撤单 → 卖出 → 账本重置 → 暂停策略） | `core` `mq` | ledger（开户）；重置还要 order、strategy |
| `market-data` | 8082（第二个实例 8092） | 订阅 Alpaca 行情流（只有 Leader 持有连接）、订单簿、K 线聚合（Kafka Streams）与回补、行情写入 Redis 供风控和策略使用、浏览器 WebSocket 推送（`/ws`，含余额、订单等用户私有频道）；给 strategy 的历史 K 线内部接口 | `core` `mq` `mock` | — |
| `risk` | 9095（gRPC）/ 8084（Actuator） | 下单前风控（参数在 Nacos `risk.yaml`，不重启刷新），读 market-data 写入 Redis 的交易规则和价格；R06 / R07 读 ledger 的持仓汇总；阈值变化时发审计 | `core` `mq` | market-data（Redis 数据）；R06 / R07 打开时要 ledger |
| `order` | 8083 | 下单（Saga：自成交检查 → 风控 → 冻结 → 提交 Alpaca）、撤单、查询；成交回报（只有 Leader 持有回报连接）；UNKNOWN 恢复与未完结订单轮询；给 account、strategy 的内部下单 / 撤单接口 | `core` `mq` `mock` | risk、ledger |
| `ledger` | 8085 | 账本：PLATFORM 资金池、开户划拨、冻结 / 解冻、成交入账、分录、与 Alpaca 对账、每日手续费调整；余额、分录、资金池管理接口；持仓与盈亏读模型（`/api/portfolio`、净值曲线） | `core` `mq` `mock` | — |
| `strategy` | 8086 | 策略实例管理（`MA_CROSS` 均线交叉、`GRID` 网格、`DCA` 定投），多实例按 HRW 分片运行，信号经 Outbox 写入后由执行器调用 order 内部接口下单 | `core` `mq` | market-data、order、ledger |
| `audit-service` | 8087 | 汇总各服务的审计事件（`audit.events`），只追加存储，每个 Kafka 分区一条 SHA-256 哈希链，定时校验；管理员审计查询、立即校验，用户的操作记录 `/api/me/activity` | `core` `mq` | — |

另有 `web`（Vue 前端，开发服务器 5173，镜像里是 Nginx 8080）、`alpaca-mock`（REST 8099 / WebSocket 8098）、`alpaca-probe`（命令行）、`observability-probe`（8090，只用来验证新服务自动接入可观测性）。

- 配置来自 Nacos（命名空间 `dev`，`common.yaml` + `<服务名>.yaml`，初始内容在 `deploy/nacos/dev/`），密钥来自 Vault（AppRole）和 `.env.local`；数据库是同一个 PostgreSQL（含 TimescaleDB）中各自的 schema 和登录角色。
- 服务之间：order → risk 走 gRPC（`libs/risk-proto`）；同步调用走内部 HTTP 接口 `/internal/**`（Keycloak client_credentials 令牌，契约在 `libs/<被调用方>-api`）；事件经 Outbox 写入 Kafka（Avro，`libs/events-schema`）。
- 连接 Alpaca 的服务（market-data、order、ledger）默认连 alpaca-mock，见[连真实模拟盘](#连真实模拟盘)。

## 运行方式一览

design.md 10.2 的三种模式，**同一台机器同一时间只运行其中一种**。16 GB 的 Mac 内存放不下两种；内存够的 Linux 主机上端口虽然不冲突，但要注意两点：inotify 上限（见[环境准备](#环境准备)），以及**磁盘**——k3d 节点里的镜像约 15–20 GiB，Compose 的镜像和数据卷再加十几 GiB，磁盘可用空间低于约 15% 时 kubelet 会删除镜像、驱逐 Pod，被驱逐的 Pod 重新拉取镜像又把磁盘占满，整个集群反复重启（2026-12-13 在一台 48 GB 根卷的主机上实际发生过）。磁盘不到 100 GB 时不要让两种同时运行。

| 模式 | 适合 | 中间件 | 服务 | 入口 | 内存（大约） |
| --- | --- | --- | --- | --- | --- |
| A：Compose + 本机服务 | 日常开发、调试某几个服务 | Docker Compose，按 profile 启动 | `./gradlew :services:<name>:bootRun` 或 IntelliJ，只启动需要的几个 | 前端 http://localhost:5173，gateway http://localhost:8080 | 中间件 2–4 GiB + 每个服务 0.3 GiB |
| B：Compose + 全部服务 | 联调、本机 E2E、每日 E2E 工作流 | Compose `core mq mock`（可加 `obs`） | `scripts/e2e-stack.sh up`（8 个服务以 jar 进程运行） | 同上 | 约 6–7 GiB |
| C：k3d | 云原生：Helm、Argo CD、扩缩容、金丝雀、mTLS、混沌实验 | 集群内（`ct-infra`） | 集群内（`ct-app`），镜像来自 GHCR 或本地构建 | https://localhost:8443 | 约 9–10 GiB（Docker 至少 12 GiB） |

## 环境准备

| 项 | 要求 |
| --- | --- |
| 机器 | macOS（Apple 芯片，开发用的本机，按 [docs/setup/macos.md](docs/setup/macos.md) 准备），或 Linux（Ubuntu 24.04 / Amazon Linux 2023，arm64 或 x86_64；重型实验和备用 EC2 用） |
| Docker | macOS：Docker Desktop，内存 ≥ 12 GiB、CPU 10 个（k3d 需要；只用 Compose 时 10 GiB / 6 个即可）。Linux：发行版的 Docker Engine，没有虚拟机限制 |
| JDK | 不用手动装：Gradle Toolchain 自动下载 Temurin 25（Gradle 守护进程也固定为 Temurin 25）。启动 Gradle Wrapper 本身需要任意 JDK 17+ |
| Node.js | 当前 LTS（≥ 22.12），pnpm 由 corepack 启用（版本固定在 `web/package.json`） |
| k3d、kubectl、Helm | 只有方式 C 需要。macOS：`brew install k3d helm kubeconform`（kubectl 用 Docker Desktop 自带的）；Linux：`deploy/ec2/bootstrap.sh` 安装与本机相同的固定版本 |
| 其他 | git、jq、curl、`lsof`；改 CI 工作流时要 actionlint |

Linux 主机可以直接用 `deploy/ec2/bootstrap.sh`（不只在 EC2 上能用）：装 Docker、git、jq、JDK 21、k3d、kubectl、Helm，调大 inotify 上限，克隆仓库并生成 `.env.local`；Node.js 和 pnpm 要另装（只有前端和 E2E 需要）。没用这个脚本的 Linux 主机至少要调大 inotify 实例数（发行版默认 128，所有容器共用宿主机内核，k3d 运行时再启动 Compose，Nacos 会因 `User limit of inotify instances reached` 启动失败）：

```bash
sudo sysctl -w fs.inotify.max_user_instances=512
```

（`bootstrap.sh` 写入 `/etc/sysctl.d/90-crypto-trading-k3d.conf`，重启后仍有效。）磁盘：只跑方式 A / B 至少 30 GB 可用；方式 C 按 [docs/operations/ec2.md](docs/operations/ec2.md) 的估算（镜像 15–20 GiB 加持久卷），建议根卷 100 GB 以上。

做完后自检，所有必需项应为 OK（脚本按 macOS 给出安装提示；在 Linux 上关于 Docker Desktop 内存、Homebrew 的项可以忽略）：

```bash
scripts/doctor.sh
```

首次构建（编译、单元测试、ArchUnit、契约测试、Spotless、前端测试与构建，全部要通过）：

```bash
./gradlew build
```

## 方式 A：Compose 中间件 + 本机运行服务（开发）

### 1. 启动中间件

`scripts/dev.sh up <profile...>` 按 profile 启动并等到健康；首次运行会在 `.env.local` 中为缺少的键生成随机密码（Alpaca Key 除外，见[密钥](#密钥)）。

| Profile | 组件（宿主机端口） | 需要它的场景 |
| --- | --- | --- |
| `core` | PostgreSQL 5432（含 TimescaleDB）、Redis 6379、Nacos 8848 / 控制台 8849、Keycloak 8180、Vault 8200 | 所有服务 |
| `mq` | Kafka 9092、Apicurio Registry 8088、Kafka UI 8089（必须和 `core` 一起） | 除 gateway 外所有服务 |
| `mock` | alpaca-mock REST 8099 / WebSocket 8098（首次启动会先用 Jib 构建镜像） | market-data、order、ledger |
| `obs` | Prometheus 9090、Grafana 3000、Loki 3100、Tempo 3200、OTel Collector 4317 / 4318、Alloy 12345 | 看指标、链路、日志、告警 |
| `obs-extra` | PostgreSQL、Redis、Kafka 的 exporter（不发布端口，只给 Prometheus） | Middleware 大盘；需要 `core mq obs` |

最常用的组合是完整交易链路：

```bash
scripts/dev.sh up core mq mock
```

`up core` 每次都会：创建 Nacos 命名空间 `dev` 并发布 `deploy/nacos/` 中**还不存在**的配置（不覆盖已有修改）、创建 Nacos 账号（`svc-dev`、`config-admin`、`ops`）、创建 / 更新 Keycloak 的服务 client、执行 `scripts/vault-init.sh`（Vault 是 dev 模式，重启丢数据，所以每次都重写）。

首次启动 `mq`（或 `scripts/dev.sh reset` 删除数据卷之后），创建 Topic 并注册 Avro Schema（Kafka 关闭了自动建 Topic，服务不自动注册 Schema；两个脚本都可以重复执行）：

```bash
scripts/kafka-topics.sh
```

```bash
scripts/schema-register.sh
```

控制台：Nacos http://localhost:8849（用户 `nacos`，密码 `.env.local` 的 `NACOS_ADMIN_PASSWORD`）；Keycloak http://localhost:8180（管理员 `kc-admin` / `KEYCLOAK_ADMIN_PASSWORD`，realm `crypto-trading` 自动导入，开发账号 `alice`（普通用户）、`admin`（管理员）的密码见 [deploy/keycloak/README.md](deploy/keycloak/README.md)）；Kafka UI http://localhost:8089；Apicurio http://localhost:8088。

其他命令：`scripts/dev.sh ps`（状态）、`scripts/dev.sh stats`（内存）、`scripts/dev.sh logs <容器服务名>`（跟随日志）、`scripts/dev.sh down`（停止，保留数据卷）、`scripts/dev.sh reset`（删除全部数据卷，会先确认）。

### 2. 启动服务

每个服务一个终端（或 IntelliJ 中同名的运行配置 `.run/<服务>.run.xml`，内容同样是 `bootRun`，注释里写了需要的 profile）：

```bash
./gradlew :services:<name>:bootRun
```

`bootRun` 把 `.env.local` 读成环境变量、打开 Spring profile `dev`（ECS JSON 日志同时写到 `logs/<服务名>.json`），连 Alpaca 的服务默认用 profile `mock`。按依赖关系建议的启动顺序：

1. **ledger**（8085）：新用户首次登录时由 account 调用它开户（PLATFORM 资金池划拨 1,000 USD），PLATFORM 在第一次启动时从 alpaca-mock 账户（初始 10 万 USD）初始化。
2. **account**（8081）：`GET /api/me` 建档并开户。ledger 没在运行时档案停在 `PENDING`，下次访问再试。
3. **market-data**（8082）：启动后从 alpaca-mock 回放行情（新环境 1–2 分钟后才有第一笔成交），把交易规则、最新价、订单簿写进 Redis。故障切换演练时再用运行配置 `market-data-2`（`--server.port=8092`）启动第二个实例。
4. **risk**（gRPC 9095，8084 只有 Actuator）：依赖 market-data 写入 Redis 的数据，可以先启动。
5. **order**（8083）：下单需要 risk、ledger 在运行。
6. **audit-service**（8087）：消费各服务的审计事件；没运行时事件留在 Kafka，启动后补上。
7. **strategy**（8086）：需要 market-data、order、ledger。
8. **gateway**（8080）：浏览器和 `http/gateway.http` 的入口；Swagger UI http://localhost:8080/swagger-ui.html（点 Authorize 用 Keycloak 登录）。

服务直接调用：`http/<服务>.http`（IntelliJ HTTP Client，环境 `dev`，`{{$auth.token("keycloak")}}` 会弹出 Keycloak 登录）。

### 3. 启动前端

```bash
pnpm -C web install
```

```bash
pnpm -C web dev
```

打开 http://localhost:5173，点"登录"跳到 Keycloak，可以自助注册，也可以用开发账号。页面支持中英文切换。后端接口变化后，在 gateway 和服务运行时用 `pnpm -C web gen:api` 重新生成 `web/src/shared/api/types.ts`。

| 页面 | 内容 |
| --- | --- |
| `/` | 行情列表（实时推送） |
| `/trade/BTC-USD` | K 线、订单簿、最新成交、下市价 / 限价单、当前委托与撤单 |
| `/orders` | 订单历史和成交明细 |
| `/portfolio` | 总资产与盈亏（按实时价格估值）、持仓、资产分布、净值曲线（1 天 / 7 天 / 30 天）、各币种余额 |
| `/strategies` | 策略：创建（表单按参数 schema 生成）、启动 / 暂停 / 删除、信号与对应订单 |
| `/settings` | 个人资料、偏好、重置账户（二次确认、进度）、我的操作记录 |
| `/admin/platform` | 资金池：PLATFORM 余额、可开户人数、对账结果与差异确认（`admin` 角色） |
| `/admin/audit` | 审计日志查询、修改前后对比、哈希链校验（`admin`） |
| `/admin/configs` | 业务配置：编辑 YAML、差异预览、必填原因（`admin`） |

## 按需部署：每个功能要启动什么

方式 A 下只启动要用的部分就行。下表是每个功能**最少**需要的中间件和服务（都要先 `./gradlew build` 过一次；前端页面还要 `pnpm -C web dev`）：

| 要做的事 | `scripts/dev.sh up` | 要运行的服务 | 说明 |
| --- | --- | --- | --- |
| 登录、个人资料、语言切换 | `core mq` | gateway、account、ledger | 不启动 ledger 也能登录，但开户状态停在 `PENDING`，余额为空 |
| 行情列表、K 线、订单簿 | `core mq mock` | gateway、account、ledger、market-data | 行情推送经 market-data 的 `/ws` |
| 下单、撤单、订单历史 | `core mq mock` | 上一行 + risk、order | 下单时 order 同步调用 risk（gRPC）和 ledger（冻结） |
| 资产页（持仓、盈亏、净值曲线） | `core mq mock` | gateway、account、ledger、market-data | 持仓读模型在 ledger；估值用 market-data 的最新价 |
| 策略 | `core mq mock` | 交易那一行 + strategy | strategy 读 K 线、经 order 下单、经 ledger 查余额 |
| 自助重置账户 | `core mq mock` | gateway、account、ledger、market-data、risk、order、strategy | Saga 依次调 order（撤单、卖出）、ledger、strategy（暂停策略） |
| 审计查询、我的操作记录 | `core mq` | gateway、account、audit-service（+ 产生审计的服务） | 审计记录与业务同事务写进各服务的 `audit_outbox`，audit-service 晚启动也会补上 |
| 业务配置管理 | `core mq` | gateway、account（+ audit-service 看审计） | 白名单 Data ID 在 account 的 `application.yml` |
| 资金池管理、对账 | `core mq mock` | gateway、account、ledger | |
| 只开发某个服务的接口 | 该服务那一行的 profile | 该服务 + 它依赖的服务 | 用 `http/<服务>.http` 直接调，不必启动 gateway 和前端 |
| 指标、大盘、告警 | 再加 `obs`（Middleware 大盘再加 `obs-extra`） | 要观察的服务 | 见[可观测性](#可观测性) |
| 链路与日志 | 再加 `obs` | 要观察的服务 | 用 `bootRun` 启动才会写 `logs/*.json` 给 Loki |
| Alpaca 接口试验 | `core mock`（paper 只要 `core`） | 无（`scripts/alpaca-probe.sh`） | 见[Alpaca 工具](#alpaca-工具) |
| 新服务自动接入可观测性（关键场景 11） | `core obs` | `./gradlew :tools:observability-probe:bootRun` | 然后 `scripts/check-observability.sh` |
| 单元 / 集成 / 契约测试 | 不需要（集成测试用 Testcontainers） | 无 | 见[测试](#测试) |

内存紧张（16 GB 的 Mac）时：不需要 Kafka UI 时可以 `docker stop crypto-trading-kafka-ui-1`；`obs-extra` 和 `obs` 只在看监控时启动；没在开发的服务不要启动。各组件的实测内存见 [docs/verification/memory.md](docs/verification/memory.md)。

## 方式 B：一次启动全部（联调、E2E）

```bash
scripts/dev.sh up core mq mock
```

```bash
scripts/kafka-topics.sh && scripts/schema-register.sh
```

```bash
scripts/e2e-stack.sh up
```

`e2e-stack.sh up` 构建 8 个服务的 bootJar，复制到 `build/e2e-stack/` 后以 jar 进程启动（环境与 `bootRun` 相同：`.env.local`、profile `dev`，`-Xmx256m`、SerialGC），按上面的依赖顺序启动并等到全部就绪；已经在端口上运行的服务（例如正在 IntelliJ 里调试的）不动。控制台输出在 `logs/<服务>.log`。需要 JDK 25：`java` 不是 25 时设 `JAVA_HOME`（例如 Gradle 下载的 `~/.gradle/jdks/` 下的 Temurin 25）。

```bash
scripts/e2e-stack.sh status
```

```bash
scripts/e2e-stack.sh down
```

`down` 只停止它自己启动的进程。然后照常 `pnpm -C web dev` 打开前端，或者跑 E2E（见[测试](#测试)）。

## 方式 C：k3d 集群（云原生）

单节点 k3s（版本固定在 `deploy/k3d/cluster.yaml`），kubectl 上下文 `k3d-crypto-trading`，只监听 `127.0.0.1`（入口 8443、API Server 6550）。

| 命名空间 | 内容 |
| --- | --- |
| `ct-infra` | CloudNativePG 的 PostgreSQL + TimescaleDB、Strimzi Kafka、Redis、Nacos、Keycloak、Vault、Apicurio，以及和 Compose 相同的初始化 Job |
| `ct-app` | 8 个服务、alpaca-mock、web |
| `ct-obs` | kube-prometheus-stack（Prometheus、Grafana、kube-state-metrics、node-exporter）、Loki、Alloy、OTel Collector、exporter；Tempo 按需 |
| `argocd` | Argo CD、Argo Rollouts |
| 其他 | `cnpg-system`、`cert-manager`、`envoy-gateway-system`、`keda` |

有两种装法：

| | C1：Argo CD（推荐，日常） | C2：脚本直接装（不经 Argo CD） |
| --- | --- | --- |
| 装什么 | 全部：中间件、应用、入口（Envoy Gateway + cert-manager）、可观测性、KEDA、Argo Rollouts | 只有中间件（CNPG、Strimzi 两个 Operator + `deploy/helm/infra`）和应用（`deploy/helm/apps/*`） |
| 镜像 | GHCR 上 CI 推送的、main 某个提交的镜像（GitOps `envs/<env>.yaml` 的 `revision`） | 默认本地构建的镜像；`--tag <提交 SHA>` 用 GHCR 的 |
| 更新 | main 上的每个提交在 CI 推送镜像后自动部署 | 重新执行脚本 |
| 适合 | 完整体验和验证（https://localhost:8443、Grafana、扩缩容、金丝雀） | 试本地未提交的改动；不想依赖 GitHub 时 |

### 1. 创建集群

macOS 上先停掉 Compose（`scripts/dev.sh down`，内存不够同时运行）。`.env.local` 要有全部键（没有就 `scripts/dev.sh env` 生成，它只补全 `.env.local`，不启动容器）。GHCR 上的镜像是公开的，`GHCR_USERNAME` / `GHCR_READ_TOKEN` 可以留空。

```bash
deploy/k3d/create-cluster.sh
```

删除集群（集群内全部数据都会丢失）：`deploy/k3d/delete-cluster.sh [--yes]`；暂停 / 恢复：`k3d cluster stop crypto-trading` / `k3d cluster start crypto-trading`。

### 2a. 交给 Argo CD（C1）

```bash
deploy/k3d/bootstrap-argocd.sh
```

脚本安装 Argo CD，把 `.env.local` 写成集群里的 Secret，应用 GitOps 仓库 [crypto-trading-gitops](https://github.com/botasky1014/crypto-trading-gitops) 的根 Application（App of Apps），之后由 Argo CD 按 sync wave 依次部署 Operator、中间件、应用、入口和可观测性。空集群首次同步要拉全部镜像，十几到三十分钟；全部 `Synced` / `Healthy` 即完成：

```bash
kubectl -n argocd get applications
```

- 部署新版本：推送到 main，CI（`ci.yml` 的 `images`、`gitops` 作业）推送镜像并改 GitOps 仓库的 `revision`，Argo CD 每分钟检查一次并同步。
- 按环境调整（副本范围、`optionalApps`、`k8sNative`、`alpacaTarget`）：改 GitOps 仓库 `envs/local.yaml`；环境的默认值在主仓库 `deploy/helm/values-local.yaml`。
- 改了 `.env.local`：再执行一次 `bootstrap-argocd.sh`（相关的初始化 Job 重跑，读密钥的 Pod 重启）。
- 全部自动同步并 `selfHeal`：在集群里手动改的东西会被还原；要临时调试，先在 Argo CD 里关掉该 Application 的自动同步。交给 Argo CD 之后，`install-infra.sh` / `install-apps.sh` 拒绝执行。
- Argo CD 界面：https://localhost:8443/argocd，用户 `admin`，密码：

  ```bash
  kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d
  ```

### 2b. 用脚本直接装（C2）

中间件（可重复执行，空集群约 4 分钟；PostgreSQL 镜像 `deploy/postgres/Dockerfile` 在本机构建后导入）：

```bash
deploy/k3d/install-infra.sh
```

应用默认用本地镜像，先构建：

```bash
./gradlew jibDockerBuild
```

```bash
docker build --build-arg VITE_MODE=k8s -t crypto-trading/web:dev web
```

```bash
deploy/k3d/install-apps.sh
```

`install-apps.sh [--env local|ec2] [--tag <SHA>] [--alpaca-target mock|paper] [--k8s-native] [应用...]`：不带应用名时装 8 个服务、alpaca-mock 和 web；带名字只装这几个（例如改了 order 后 `./gradlew :services:order:jibDockerBuild && deploy/k3d/install-apps.sh order`）。本地镜像按内容哈希打标签后导入，内容没变的不会滚动。order 是 Argo Rollouts 的 `Rollout` 时脚本会等金丝雀分析完成（约 5 分钟）。

C2 不装入口、可观测性、KEDA 和 Argo Rollouts：没有 https://localhost:8443，访问服务用端口转发（`kubectl -n ct-app port-forward svc/gateway 8080`、`kubectl -n ct-infra port-forward svc/<名称> <端口>`）；没有 KEDA 时 Deployment 按 `minReplicas` 固定副本；没有 Rollout CRD 时 order 是普通 Deployment。需要这些时用 C1。

### 3. 入口与访问（C1）

全部在 https://localhost:8443：前端 `/`；API、WebSocket、Swagger UI 经 gateway；Keycloak `/auth`（管理控制台 `/auth/admin`）；Argo CD `/argocd`；Grafana `/grafana`。证书由集群里的自签名 CA 签发；不想看到浏览器警告就把这个 CA 设为信任（会改系统的信任设置，自己决定）：

```bash
kubectl -n cert-manager get secret crypto-trading-ca -o jsonpath='{.data.ca\.crt}' | base64 -d > crypto-trading-ca.crt
```

```bash
sudo security add-trusted-cert -d -r trustRoot -k /Library/Keychains/System.keychain crypto-trading-ca.crt
```

（Linux：复制到 `/usr/local/share/ca-certificates/` 后 `sudo update-ca-certificates`；Chrome 另有自己的证书库。）

Nacos 控制台：`kubectl -n ct-infra port-forward svc/nacos 8849`。开发账号与 Compose 相同（密码来自同一个 `.env.local`），但 Keycloak 是集群里的另一份数据。

### 4. 集群里的功能

| 功能 | 说明 |
| --- | --- |
| 自动扩缩容（P9-T09） | 每个服务一个 KEDA ScaledObject（HPA `keda-hpa-<服务>`），按 design.md 10.4 的流量指标（请求速率、WebSocket 连接数、运行中策略数、Kafka 积压）和 CPU 扩容；本地副本范围和阈值（设计值 × 0.1）在 `deploy/helm/values-local.yaml`。`kubectl -n ct-app get hpa`；Grafana 的 Autoscaling 大盘 |
| 金丝雀发布（P9-T10） | order：新版本先占一半副本，之后 5 分钟内每分钟检查 5xx 比例和 UNKNOWN 订单数，通过才推进到 100%，否则自动回滚。`kubectl -n ct-app get rollout order`、`get analysisrun` |
| 网络隔离与 mTLS（P9-T11） | `ct-app` 默认拒绝，每个服务只放行 design.md 7.2 的调用方；只有 order、market-data、ledger 能访问外网。服务之间 HTTPS（cert-manager 内部 CA），证书续期不重启；`/internal/**` 还要求客户端证书 |
| 混沌实验（P9-T12） | `deploy/k3d/install-chaos.sh`（临时装 Chaos Mesh，`--delete` 卸载）→ `deploy/chaos/run.sh leader-kill market-data\|order` / `kafka-failure` / `order-alpaca-delay`、`deploy/chaos/rolling-upgrade.sh` → `deploy/chaos/check-consistency.sh --from <开始时间>`；做法和结果见 [docs/verification/chaos/README.md](docs/verification/chaos/README.md) |
| 压测（P9-T09） | `./gradlew :perf:gatlingRun --simulation com.cryptotrading.perf.ScalingSimulation`（或 `WebSocketSimulation`），对着 https://localhost:8443；规模用 `PERF_*` 环境变量，见 [docs/verification/perf/README.md](docs/verification/perf/README.md) |
| k8s-native 对照实验（P9-T08） | C2：`deploy/k3d/install-apps.sh --k8s-native`（不带参数再执行一次切回）；C1：GitOps `envs/local.yaml` 的 `k8sNative: true`。配置读 ConfigMap、服务发现用 Kubernetes Service、market-data 用 Lease 选 Leader；account 的配置管理不可用。见 [docs/experiments/k8s-native.md](docs/experiments/k8s-native.md) |
| 可观测性（P9-T07） | Grafana https://localhost:8443/grafana（Keycloak `admin` 角色），大盘、告警与 Compose 是同一批文件；Tempo 默认关闭，`values-local.yaml` 的 `observability.tempo.enabled: true` 提交到 main 后打开。Prometheus / Loki：`kubectl -n ct-obs port-forward svc/prometheus-operated 9090`、`svc/loki 3100` |
| Pod 内诊断 | Arthas、`jcmd`、JFR 见 [docs/operations/diagnostics.md](docs/operations/diagnostics.md) 2.2；Pod 里没有 shell，用 `kubectl debug <Pod> --image=curlimages/curl:8.17.0 --profile=restricted` |

Chart：`deploy/helm/library`（共用模板）+ `deploy/helm/apps/<名称>`（每个应用只写差异），环境差异只在 `deploy/helm/values-local.yaml` / `values-ec2.yaml`。改了 Chart 用 `deploy/helm/check-charts.sh [--env local|ec2]` 校验（需要 kubeconform 和网络）。

### 镜像

```bash
./gradlew jibDockerBuild
```

```bash
docker build -t crypto-trading/web:dev web
```

本地构建只有本机架构，镜像名 `crypto-trading/<模块>:dev`（8 个服务、alpaca-mock、observability-probe），用 `deploy/k3d/import-images.sh [模块...]` 或 `install-apps.sh` 导入 k3d。前端的 `VITE_*` 在构建时确定：给 k3d 用要加 `--build-arg VITE_MODE=k8s`（API 同源、Keycloak 在 `/auth`），不加则是 Compose 的本地地址。默认 JVM 参数 `-XX:MaxRAMPercentage=50 -XX:+UseSerialGC -Xss512k`；k3d 限额 768 MiB（gateway 1280 MiB、market-data 1 GiB）。

推送到 GHCR 只由 CI 完成：main 的构建和 Schema 兼容性检查都通过后，`ci.yml` 的 `images` 作业推送 `ghcr.io/botasky1014/crypto-trading/<模块>:<提交 SHA>`（`linux/arm64` + `linux/amd64`），`gitops` 作业再更新 GitOps 仓库的 `revision`。

## 备用 EC2

本地资源不够（按设计副本验证扩缩容、较大的压测、全部可观测性组件）时，在一台 16 vCPU / 64 GiB 的 EC2 上用同样的 k3d、Chart 和 Argo CD 运行，环境值是 `deploy/helm/values-ec2.yaml`（设计副本和阈值、Tempo 打开、保留期更长）。实例在 AWS 控制台手动创建（安全组只开放 SSH），然后在实例上：

```bash
curl -fsSLO https://raw.githubusercontent.com/botasky1014/crypto-trading/main/deploy/ec2/bootstrap.sh && bash bootstrap.sh
```

重新登录后：

```bash
cd ~/crypto-trading && deploy/k3d/create-cluster.sh && deploy/k3d/bootstrap-argocd.sh --env ec2
```

在自己的电脑上先停掉本地集群（`k3d cluster stop crypto-trading`），再建立隧道，之后 https://localhost:8443 就是 EC2 上的环境，Nacos 控制台在 http://localhost:8849：

```bash
scripts/ec2-tunnel.sh --identity ~/.ssh/crypto-trading-ec2.pem <EC2 地址>
```

完整步骤、日常操作和停用方法见 [docs/operations/ec2.md](docs/operations/ec2.md)。

## 连真实模拟盘

默认一律连 alpaca-mock；只有明确需要时才连 Alpaca 真实模拟盘，**同一时间只能有一个环境连接**（同一个 Key 只能有一条行情连接，成交回报会串到另一个环境），切换前先停掉原环境的 market-data、order、ledger。live 地址无论如何都会在启动时被拒绝（`AlpacaLiveGuard`）。

1. 在 `.env.local` 填 `ALPACA_KEY_ID`、`ALPACA_SECRET_KEY`（模拟盘的 Key；`dev.sh` 不生成）。
2. 按运行方式切换：

| 运行方式 | 做法 |
| --- | --- |
| 方式 A | `scripts/vault-init.sh`（把 Key 写进 Vault），然后 `ALPACA_TARGET=paper ./gradlew :services:<market-data\|order\|ledger>:bootRun` |
| 方式 B | `ALPACA_TARGET=paper scripts/e2e-stack.sh up` |
| 方式 C（Argo CD） | 新建集群，GitOps `envs/<env>.yaml` 的 `alpacaTarget: paper`，再 `deploy/k3d/bootstrap-argocd.sh`（只在新建的集群上切换：账本和订单属于它连过的账户） |
| 方式 C（脚本） | 新建集群，`deploy/k3d/install-apps.sh --alpaca-target paper` |
| 命令行 | `scripts/alpaca-probe.sh --target=paper` |

查看 k3d 当前连的目标：`kubectl -n ct-app get deploy,rollout -L crypto-trading/alpaca-target`。详细规则见 [docs/operations/ec2.md](docs/operations/ec2.md) 第 6 节；模拟盘的实测行为见 [docs/verification/alpaca-findings.md](docs/verification/alpaca-findings.md)。

## 测试

| 测试 | 命令 | 需要 |
| --- | --- | --- |
| 构建与全部检查：单元测试、ArchUnit、契约测试（Spring Cloud Contract）、Spotless、Error Prone / NullAway、无中文检查、审计标注检查、大盘检查，以及前端的测试、ESLint、Prettier、构建 | `./gradlew build` | Docker 不需要；PATH 上有 `node` / `pnpm` |
| 集成测试（Testcontainers：PostgreSQL、Redis、Kafka、Apicurio；alpaca-mock 和故障切换用独立进程） | `./gradlew integrationTest` | Docker |
| 覆盖率报告 | `./gradlew test integrationTest jacocoTestReport`（`build/reports/jacoco/`） | Docker |
| 前端单独检查 | `pnpm -C web test`、`pnpm -C web lint`、`pnpm -C web build` | |
| E2E（Playwright，对着本机：方式 A / B） | 首次 `pnpm -C web exec playwright install chromium`，之后 `pnpm -C web e2e` | `core mq mock` + 8 个服务（启动前会逐个检查）；Vite 开发服务器由 Playwright 自动启动 |
| E2E（对着 k3d） | `E2E_BASE_URL=https://localhost:8443 pnpm -C web e2e` | 方式 C1；前端镜像要按 `VITE_MODE=k8s` 构建（CI 推送的就是） |
| 业务指标对照 design.md 9.3 | `./gradlew :libs:common-observability:metricsCheck` | 服务在运行。`trade_order_rejected_total` 的 `reason` 不是固定集合，第一次拒单后才出现：新环境先下一笔会被拒的单（例如低于最小金额），否则检查报 `not exported by [order]` |
| 日志中没有凭据 | `scripts/check-log-secrets.sh [文件或目录]` | 有 `logs/` |

E2E 用例：`smoke.spec.ts`（注册登录、开户、行情、语言切换）、`trading.spec.ts`（市价买入、成交与余额、限价单撤单、订单历史）、`reset.spec.ts`（自助重置，含重置时策略自动暂停）、`strategies.spec.ts`（三种策略的创建、运行与定投首笔订单）、`admin.spec.ts`（开发账号 `admin` 修改配置后在审计页查到记录，密码从 `.env.local` 读）。失败时截图、录像、trace 在 `web/test-results/`，报告用 `pnpm -C web e2e:report` 打开。GitHub Actions 的 `E2E` 工作流（`.github/workflows/e2e.yml`）每天 18:00 UTC 用方式 B 跑全部用例，也可以手动触发。

design.md 第 13 节 12 个关键场景对应的自动化测试见 [docs/plan.md](docs/plan.md) 第 7 节。

## 可观测性

方式 A / B 中：

```bash
scripts/dev.sh up core obs
```

- **指标**：Prometheus http://localhost:9090/targets（服务目标在 `deploy/compose/prometheus/targets/*.json`，`host.docker.internal:<端口>`）。中间件指标：Nacos、Keycloak 自带；PostgreSQL、Redis、Kafka 要再启动 `obs-extra`。
- **大盘**：Grafana http://localhost:3000，点 "Sign in with Keycloak"，用有 `admin` 角色的账号（开发账号 `admin`）登录；其他用户被拒绝。9 个大盘：`Service Instances`（首页）、`Overview`、`Trading`、`Platform Funds`、`Market Data`、`Middleware`、`Audit`（直接查审计库，需要 audit-service 至少启动过一次）、`Autoscaling`、`Nodes & Cluster`（后两个只在 k3d 中有数据）。截图见 [docs/verification/dashboards/](docs/verification/dashboards/)。内置管理员 `grafana-admin` 只作应急。
- **链路**：服务用 OTLP 发到 OTel Collector（4317 / 4318），尾部采样（错误、> 1 秒全留，其余 10%；`OTEL_SAMPLING_PERCENTAGE=100 scripts/dev.sh up obs` 全留）后进 Tempo。
- **日志**：`bootRun` / `e2e-stack.sh` 启动的服务把 ECS JSON 日志写到 `logs/<服务>.json`，Keycloak 写到 `logs/keycloak.json`，Alloy 送进 Loki；Grafana Explore 中 `{service_name="order"} | trace_id="..."`。日志行、Trace、指标的 Exemplar 之间可以互相跳转。
- **告警**：`deploy/grafana/provisioning/alerting/alerts.yml`（design.md 9.4），只在 Grafana 的 Alerting 页面查看，没有外部通知。
- **诊断**：Arthas（`scripts/arthas.sh <服务名或 pid>`）、JFR，见 [docs/operations/diagnostics.md](docs/operations/diagnostics.md)。

k3d 中的可观测性见方式 C 的"集群里的功能"。

## Alpaca 工具

- **alpaca-mock**（`tools/alpaca-mock`，REST 8099 / WebSocket 8098）：在内存中模拟 Alpaca 的交易 API、行情 API 和两个 WebSocket 流，回放录制的行情并撮合订单；测试、本地开发和 k3d 默认都连它。`/admin` 下有重置、故障注入（429、延迟、成交回报丢失 / 重复 / 乱序、拒单、断开连接）、设置订单簿等接口。启动：`scripts/dev.sh up mock` 或 `./gradlew :tools:alpaca-mock:bootRun`。账户在内存里，重启后和 ledger 对不上（对账告警会触发）。详见 [docs/alpaca-mock/README.md](docs/alpaca-mock/README.md)。
- **alpaca-probe**（`tools/alpaca-probe`）：命令行查看账户、行情，下单、撤单，订阅流；Key 从 Vault 读取（需要 `core`）。下单前总会要求输入 `yes`。

  ```bash
  scripts/alpaca-probe.sh --target=mock            # 交互式，help 列出命令
  ```

  ```bash
  scripts/alpaca-probe.sh --target=mock account    # 执行一条命令后退出
  ```

  `--target=paper` 连真实模拟盘（先停掉连 paper 的 market-data、order）。详见 [docs/alpaca-mock/alpaca-probe.md](docs/alpaca-mock/alpaca-probe.md)。

## 仓库结构

| 目录 | 用途 |
| --- | --- |
| `docs/` | 设计、计划、环境准备、运维、alpaca-mock 文档、验证记录、对照实验 |
| `build-logic/`、`platform/`、`gradle/` | Gradle 约定插件、版本平台（BOM）、版本目录 `libs.versions.toml` |
| `libs/` | 公共库：`common-core`、`common-web`、`common-mybatis`、`common-observability`、`common-kafka`（Kafka / Avro / Outbox）、`common-leader`（Leader 选举：JDBC 锁，`k8s-native` 下 market-data 用 Lease）、`common-k8s-native`（只在 profile `k8s-native` 下生效）、`common-audit`（`@Audited`）、`architecture-rules`（ArchUnit）、`alpaca-spring-boot-starter`（Alpaca 客户端、两级令牌桶、WebSocket 客户端、live 保护）；契约 `events-schema`（Avro）、`risk-proto`（gRPC）、`ledger-api` / `order-api` / `strategy-api` / `market-data-api`（内部 HTTP 接口） |
| `services/` | 8 个微服务，见[服务一览](#服务一览) |
| `tools/` | `alpaca-mock`、`alpaca-probe`、`observability-probe` |
| `web/` | Vue 前端（Vite、pnpm）；`src/modules/` 按页面分模块，`e2e/` 是 Playwright 测试；`Dockerfile` + `nginx.conf` 是前端镜像 |
| `perf/` | Gatling 压测（对着 k3d 入口），推送中断探针 `pushProbe` |
| `deploy/compose/` | Docker Compose 中间件与其配置（PostgreSQL 初始化、Prometheus 目标、Loki / Tempo / Alloy / OTel Collector） |
| `deploy/nacos/`、`deploy/keycloak/`、`deploy/kafka/`、`deploy/grafana/` | Nacos 初始配置、Keycloak realm、Topic 列表、Grafana 数据源 / 大盘 / 告警；Compose 和 k3d 共用 |
| `deploy/k3d/` | k3d 集群配置与脚本：创建 / 删除、导入镜像、装中间件、装应用、交给 Argo CD、装 Chaos Mesh |
| `deploy/helm/` | Chart：`infra`（中间件）、`library` + `apps/*`（应用）、`app-namespace`（默认拒绝、内部 CA）、`ingress`、`observability`、`k8s-native`；环境值 `values-local.yaml` / `values-ec2.yaml`；`check-charts.sh` |
| `deploy/argocd/`、`deploy/gitops/` | Argo CD 安装值；GitOps 仓库的初始内容和 CI 用的 `update-revision.sh`（以 GitOps 仓库为准） |
| `deploy/postgres/` | CloudNativePG 用的 PostgreSQL + TimescaleDB 镜像 |
| `deploy/chaos/` | 混沌实验、滚动升级、一致性检查 |
| `deploy/ec2/` | 备用 EC2 / Linux 主机初始化脚本 `bootstrap.sh` |
| `http/` | IntelliJ HTTP Client 请求文件（环境在 `http-client.env.json`） |
| `.run/` | IntelliJ 运行配置：每个服务一个，另有 `market-data-2`（8092） |
| `.github/workflows/` | `ci.yml`（构建、集成测试、覆盖率、Avro 兼容性；main 上推送镜像并更新 GitOps）、`e2e.yml`（每日 E2E） |
| `scripts/` | 开发脚本，见下表 |

本地生成、已忽略的目录：`logs/`（JSON 日志）、`recordings/`（行情录制与回放文件）、`backups/`（审计归档）、`build/e2e-stack/`。

### 脚本

| 脚本 | 用途 |
| --- | --- |
| `scripts/doctor.sh` | 本机环境自检 |
| `scripts/dev.sh` | Compose 中间件：`up <profile...>`、`down`、`ps`、`stats`、`logs <服务>`、`reset`；`env` 只补全 `.env.local`（只跑 k3d 的机器用） |
| `scripts/kafka-topics.sh` | 创建 / 校正 Kafka Topic 及死信 Topic（`--check` 只比较） |
| `scripts/schema-register.sh` | 向 Apicurio 注册 Avro Schema 并设置 `BACKWARD` 兼容规则（`--dry-run` 只检查） |
| `scripts/vault-init.sh` | 把 Alpaca Key 和服务 client 密钥写入 Vault，创建只读策略和 AppRole（`up core` 自动执行） |
| `scripts/keycloak-service-clients.sh` | 在运行中的 Keycloak 里创建 / 更新服务 client 和 internal scope（`up core` 自动执行） |
| `scripts/keycloak-export.sh` | 把控制台中改过的 realm 导出回 `deploy/keycloak/`（去掉密钥） |
| `scripts/e2e-stack.sh` | 一次启动 / 查看 / 停止 8 个服务（jar 进程） |
| `scripts/alpaca-probe.sh` | 运行 alpaca-probe |
| `scripts/audit-archive.sh` | 手动归档并删除超过 1 年的审计分区（`pg_dump` 到 `backups/audit/`，写哈希链锚点；输入 `archive` 确认，`--dry-run` 只列出） |
| `scripts/arthas.sh` | 用 Arthas 连接本机运行的服务（首次从 Maven Central 下载） |
| `scripts/check-observability.sh` | 关键场景 11：新服务自动出现在 Prometheus、Grafana、Tempo、Loki 中 |
| `scripts/check-log-secrets.sh` | 扫描 `logs/` 中的凭据（只输出键名） |
| `scripts/check-dashboards.sh`、`check-no-chinese.sh`、`check-no-audit-markers.sh` | 构建检查（`./gradlew build` 会执行） |
| `scripts/ec2-tunnel.sh` | 在自己的电脑上建立到备用 EC2 的 SSH 隧道（8443、8849） |

## 密钥

密钥只放在 `.env.local`（已被 git 忽略）或 Vault，不要提交到仓库。新增密钥时在 `.env.example` 里加一个空值的键，`scripts/dev.sh` 会为缺少的键生成随机值。

- 平台的 Alpaca 模拟盘 Key 要自己填进 `.env.local` 的 `ALPACA_KEY_ID`、`ALPACA_SECRET_KEY`（`dev.sh` 不生成）。**连 alpaca-mock 时也不能留空**：market-data、order、ledger 启动时从 Vault 读 Key，`AlpacaLiveGuard` 发现为空就拒绝启动（`vault-init.sh` 对空值只给警告、不写 Vault）。mock 不检查 Key 的值，没有模拟盘账户时随便填一对非空的值即可。
- `scripts/vault-init.sh` 把 Alpaca Key 写入 Vault `secret/crypto-trading/alpaca`，把服务 client 的密钥写入 `secret/crypto-trading/keycloak/<client>`，并为每个服务创建只读策略和 AppRole（role-id / secret-id 也在 `.env.local`，重启后不变）。
- k3d 中由 `install-infra.sh` / `install-apps.sh` / `bootstrap-argocd.sh` 把 `.env.local` 写成集群里的 Secret（`infra-secrets`、`app-secrets`、`obs-secrets`），不进 Git。
- Vault 是 dev 模式，**它的日志里有根令牌**：不要输出 Vault 容器 / Pod 的原始日志。
