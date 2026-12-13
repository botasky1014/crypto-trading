# P9 云原生与自动扩缩容

**目标：** 把全部组件部署到本地 k3d，用 GitOps 管理发布，实现按流量自动扩缩容、金丝雀发布、网络隔离与 mTLS，并验证零停机；准备好备用 EC2 环境的脚本。

**前置条件：** P8 完成。**运行 k3d 前先停止 Compose**（`scripts/dev.sh down`），本机内存不足以同时运行两者。

**阶段结束时能看到：**
- `kubectl get pods -A` 中全部组件运行；浏览器通过 `https://localhost:8443` 访问前端（自签名证书）；
- Argo CD 界面中看到全部应用由 GitOps 仓库同步；
- 运行小规模压测时，Grafana"弹性伸缩"大盘中服务副本数自动增加，结束后逐步缩回；
- 滚动升级全部服务期间，浏览器行情不中断、订单不丢失。

---

## P9-T01 镜像构建：Jib 与 GHCR

**实现要点：**
- `crypto-trading.spring-service` 插件加入 Jib：基础镜像 Temurin 25 JRE；平台 `linux/arm64` 与 `linux/amd64`（EC2 与 GitHub 运行器可能是 amd64）；JVM 参数 `-XX:MaxRAMPercentage=75`；镜像标签为提交 SHA。
- 评估 JDK 25 AOT 缓存（JEP 514/515）能否在 Jib 构建中生成；**如果需要额外的训练运行步骤且 Jib 无法支持，记录结论并询问用户是否放弃或改用其他构建方式**。
- 前端镜像：Nginx 托管 `web/dist`（多阶段 Dockerfile，或 Jib 之外的单独构建步骤）。
- CI：main 分支构建通过后推送镜像到 `ghcr.io/<github-owner>/crypto-trading/<服务名>`；本地可用 `./gradlew jibDockerBuild` 构建后导入 k3d。

**验证：** 本地 `jibDockerBuild` 生成 arm64 镜像并能运行；用户推送后 GHCR 中出现镜像（由用户确认）。

**实现记录（2026-12-10）：**
- 8 个服务各自应用 `crypto-trading.container-image`（和 alpaca-mock 一样，而不是放进 `crypto-trading.spring-service`：alpaca-probe、observability-probe 也用 `spring-service`，它们不需要镜像）。约定插件：`jibDockerBuild` 只构建本机架构（Docker 守护进程一个标签只能放一个平台），`jib` 推送 `linux/arm64` + `linux/amd64`；JVM 参数 `-XX:MaxRAMPercentage=75 -XX:+UseSerialGC -Xss512k`；`-Pimage.registry` / `-Pimage.tag` / `-Pimage.source` 决定镜像名、标签、`org.opencontainers.image.source`，不传时是 `crypto-trading/<模块>:dev`。镜像名里总带标签（不带时 Jib 还会打 `latest`）。
- 前端：`web/Dockerfile`（Node 构建阶段在构建机平台上运行一次，最终阶段 `nginxinc/nginx-unprivileged`，非 root、监听 8080，`/healthz` 给探针用，SPA 回退到 `index.html`）。`VITE_*` 在构建时读取，不传 `--build-arg` 时用 `web/.env`（本地开发地址）；k3d 的地址在 P9-T06（入口）决定（`VITE_MODE=k8s`，同源）。
- CI：`ci.yml` 新增 `images` 作业，只在推送到 main 且 `build`、`schema-compatibility` 都通过后运行，Jib 推送 8 个服务和 alpaca-mock，buildx 推送 `web`，都是 `ghcr.io/<owner>/crypto-trading/<模块>:<提交 SHA>`。
- AOT 缓存（JEP 514/515）结论见 `docs/verification/compatibility.md` P9-T01：需要训练运行，Jib 做不到。**用户决定放弃**（2026-12-10），镜像保持 Jib 默认的分层布局，design.md 10.4 已同步修改。

**Checklist：**
- [x] 多平台镜像（本地仓库验证 `jib` 推出 `linux/arm64` + `linux/amd64` 的清单列表）
- [x] AOT 缓存结论已记录（用户决定放弃，2026-12-10）
- [x] CI 推送步骤只在 main 分支执行
- [x] 用户推送后 GHCR 中出现镜像：CI 运行 48522236626（提交 `f9cb2f2`）推送了 9 个服务镜像和 web，匿名读取清单确认都是 `linux/amd64` + `linux/arm64`，标签为提交 SHA。之前一次运行（`6a2da0c`）有两个镜像在新包刚创建时被拒，加了重试后这次没有触发（见 compatibility.md）

---

## P9-T02 k3d 集群

**实现要点：** `deploy/k3d/create-cluster.sh`：单节点集群，映射 443 → 8443；配置从 GHCR 拉取的只读令牌（来自 `.env.local`）；`values-local.yaml`（本地副本范围）与 `values-ec2.yaml`（设计副本范围）。

**验证：** `kubectl get nodes` 正常；能拉取 GHCR 镜像。

**实现记录（2026-12-10）：**
- `deploy/k3d/cluster.yaml`（k3d 配置文件，k3s 固定为 `v1.37.3-k3s1`）：1 个 server、无 agent；`127.0.0.1:8443` → 负载均衡器 443；API `127.0.0.1:6550`；关闭 Traefik（入口用 Envoy Gateway，P9-T06），保留 metrics-server 和 servicelb。创建时把上下文 `k3d-crypto-trading` 写进 `~/.kube/config` 并切换过去。
- `deploy/k3d/create-cluster.sh`（Compose 在运行、集群已存在时拒绝执行）、`delete-cluster.sh`（输入 `delete` 确认，`--yes` 跳过）、`import-images.sh`（把本地 `crypto-trading/<模块>:dev` 导入集群，Pod 用 `imagePullPolicy: IfNotPresent`）。
- GHCR 只读令牌：`.env.local` 的 `GHCR_USERNAME` / `GHCR_READ_TOKEN`（classic 令牌，只有 `read:packages`；`dev.sh` 不生成），创建时写成临时的 k3s `registries.yaml` 交给 k3d 复制进节点，脚本退出时删除本地文件。节点的 containerd 统一带凭据拉取 ghcr.io，**Chart 不需要 `imagePullSecrets`**；令牌换了要重建集群。GHCR 上的镜像包保持公开（用户决定，2026-12-10），所以令牌是可选的，留着以便以后改为私有。
- `deploy/helm/values-local.yaml` / `values-ec2.yaml`：按服务名分节，副本范围取 design.md 10.4 的本地值 / 设计值，另有 `observability.tempo.enabled`（本地关、EC2 开）。格式由 P9-T04 的 Chart 使用，可在那时调整；EC2 的保留期在 P9-T07 定。

**Checklist：**
- [x] 一条命令创建与删除集群（创建约 25 秒，删除约 1 秒）
- [x] 令牌不在仓库中
- [x] `kubectl get nodes`：`k3d-crypto-trading-server-0` Ready，`v1.37.3+k3s1`，arm64；`kubectl top` 可用
- [x] 能拉取 GHCR 中本项目的镜像：节点内 `crictl pull ghcr.io/botasky1014/crypto-trading/gateway:6a2da0c…` 成功（arm64，190 MB）。注意 GHCR 给公开仓库建的包默认是公开的，所以这次拉取不依赖令牌；包改为私有后令牌才起作用

---

## P9-T03 基础设施进入 k3d

**实现要点：** 命名空间 `ct-infra`：CloudNativePG（单实例）、Strimzi Kafka（单节点 KRaft）、Redis、Nacos、Keycloak、Vault（dev 模式）、Apicurio。把 Compose 阶段的初始化（schema 与账号、Topic、Avro 注册、realm 导入、Nacos 配置、Vault 写入 Key）改为 Kubernetes Job 或 Operator 资源。内存限制沿用 design.md 10.1。

**验证：** 全部 Pod 就绪；初始化 Job 成功；记录集群总内存占用到 `docs/verification/memory.md`。

**停止条件：** 本机内存不足以运行基础设施加最小副本的全部服务，报告实测数据并询问是否转到备用 EC2（P9-T13）。

**用户决定（2026-12-10）：** PostgreSQL 用自建镜像（CNPG 镜像 + 完整版 TimescaleDB，CNPG 的 `timescaledb-oss` 没有连续聚合）；Strimzi 1.3.1 + Kafka 4.3.2（Strimzi 正式版还不支持 4.4.0）；组织方式为 Operator 官方 Chart + 自己的 Chart `deploy/helm/infra` + 安装脚本（P9-T05 改由 Argo CD 同步）。design.md 10.3 已记录。

**实现记录（2026-12-10）：**
- `deploy/k3d/install-infra.sh [--env local|ec2]`：安装 CloudNativePG（Chart 0.29.2，命名空间 `cnpg-system`）和 Strimzi（1.3.1，`ct-infra`）；从 `.env.local` 生成 Secret `infra-secrets`（`.env.example` 的全部键，GHCR 除外）和 `postgres-superuser`，并把值的哈希传给 Chart；构建并导入 PostgreSQL 镜像（节点上已有同一构建时跳过）；`helm upgrade --install infra`；删除失败升级留下的旧 Job；等待 Cluster、Kafka、Job、Pod、KafkaTopic 就绪。可重复执行，第二次运行不重跑任何 Job。
- `deploy/postgres/Dockerfile` + `VERSION`（`18.7-timescaledb-2.32.1`，CNPG 要求标签以 PostgreSQL 版本开头）；CI 的 `images` 作业多推送 `postgres:<VERSION>-<提交 SHA>`（QEMU 构建 arm64）。
- `deploy/helm/infra`：CNPG `Cluster postgres`（服务连 `postgres-rw.ct-infra:5432`，库 `crypto`）、Strimzi `KafkaNodePool dual` + `Kafka kafka`（`kafka-kafka-bootstrap.ct-infra:9092`，只开 Topic Operator）+ 18 个 `KafkaTopic`、Redis（StatefulSet）、Nacos（StatefulSet）、Keycloak（开发模式，ECS JSON 到标准输出）、Vault（dev 模式）、Apicurio（只有 API，没有控制台和 Kafka UI，省内存）。内存上限沿用 Compose（design.md 10.1）。
- 初始化与 Compose 共用同一份脚本或数据（`files/` 下是符号链接）：
  - PostgreSQL：Job `postgres-init`（`files/postgres-init.sh`，Compose 的 `10-service-schemas.sh` + `DB_ROLES` 的幂等合集）；
  - Kafka Topic：`deploy/kafka/topics.txt`（从 `scripts/kafka-topics.sh` 移出，两边都读）；
  - Avro 注册：Job `schema-register` 运行 `scripts/schema-register.sh`；
  - Keycloak：realm 文件导入 + Job `keycloak-clients` 运行 `deploy/keycloak/service-clients.sh`（从 `scripts/keycloak-service-clients.sh` 移出的容器内部分）；
  - Nacos：Job `nacos-init` 运行 `deploy/nacos/init.sh`（从 `scripts/dev.sh` 移出：管理员密码、命名空间、初始配置、`svc-dev` / `config-admin` / `ops`），`common.yaml` 换成 k3d 地址版本 `files/nacos-common.yaml`；
  - Vault：Pod 内的 `init` 容器运行 `scripts/vault-init.sh`（现在也能从环境变量读值），Vault 重启后自动重新初始化。
- Job 名带整个 Job spec 和密钥值的哈希（Job 不可变，内容变了才重跑），原因和其他实测细节见 `docs/verification/compatibility.md` P9-T03。
- 留给后续任务：服务的 Nacos 地址以外的差异（`order.yaml` 的 risk 地址由 P9-T04 的环境变量覆盖，gateway CORS 来源和 Keycloak `KC_HOSTNAME` 由 P9-T06 改，已完成）；Alloy 采集 Pod 输出时排除 Vault 的根令牌（P9-T07）；GitOps 改用 GHCR 的 PostgreSQL 镜像（P9-T05）。

**Checklist：**
- [x] 初始化全部自动化：一条命令（`install-infra.sh`）从空集群到全部就绪约 4 分钟（含拉取镜像）；验证了角色 / schema / `search_path` / 只读默认值与 Compose 一致、TimescaleDB 许可为 `timescale` 且能建连续聚合、18 个 Topic 及保留时间、9 个 Schema 注册（BACKWARD）、Nacos 9 个 Data ID 与 4 个账号（`svc-dev` 能登录并读到 k3d 的 `common.yaml`）、Vault AppRole `order` 登录后能读自己的密钥、读别人的 403、Keycloak `svc-order` 拿到 `internal.ledger` 令牌（issuer 与 Compose 相同）、Redis 认证；Vault 进程被结束后自动重新初始化
- [x] 内存实测已记录：节点 anon 3,793 MiB（Pod 合计 2,693 MiB），`docker stats` 4.67 GiB / 10.16 GiB；加全部服务预计约 7 GiB，未触发停止条件（`docs/verification/memory.md` P9-T03）

---

## P9-T04 Helm Chart

**实现要点：**
- `deploy/helm/library`：Deployment（探针、`preStop` 等待、优雅停机、资源 requests / limits、单副本时 `maxSurge: 1, maxUnavailable: 0`）、Service、ServiceMonitor、PodDisruptionBudget（副本数 ≥ 2 时生成）、KEDA ScaledObject、NetworkPolicy 模板。
- 每个服务一个 Chart，只写差异；环境差异放在 `values-local.yaml` / `values-ec2.yaml`。
- 日志：Alloy 改为采集 Pod 标准输出（P8-T03 的 k3d 方式）。
- 服务自动接入（关键场景 11，对应 P8-T07 的 Compose 方式）：库 Chart 的 ServiceMonitor 取代 `deploy/compose/prometheus/targets/*.json`，抓 `/actuator/prometheus`，`honorLabels: true`，并用 relabeling 给目标加标签 `application` = Pod 标签 `app.kubernetes.io/name`（Chart 中等于 `spring.application.name`），这样 `up{application=...}` 和 Compose 一样可用；Deployment 名也等于服务名（Autoscaling、Nodes & Cluster 大盘的变量取 kube-state-metrics 的 `deployment`）。`tools/observability-probe` 也用库 Chart 部署（不需要 KEDA、PDB）。

**验证：** `helm template` 输出通过 `kubeconform` 校验；手动 `helm install` 一个服务能运行。

**实现记录（2026-12-10）：**
- 库 Chart `deploy/helm/library`（`type: library`）：`library.all` 输出 Deployment、Service，以及按条件输出的 ServiceMonitor（集群有 `monitoring.coreos.com/v1` 时）、PodDisruptionBudget（`minReplicas ≥ 2`）、ScaledObject（应用有 KEDA 触发器且集群有 `keda.sh/v1alpha1` 时；此时 Deployment 不写 `replicas`，交给 KEDA）、NetworkPolicy（`networkPolicy.enabled`，P9-T11）。按集群能力输出，Operator 装好之前也能安装，Argo CD 渲染时同样带集群的 API 版本。默认值在 `templates/_defaults.yaml`，生效顺序：库默认值 ← 应用 Chart 的 `values.yaml` ← 环境文件（顶层 `image`、`secretsChecksum`，以及 `services.<应用名>` 一节）。
- Deployment：滚动升级固定 `maxSurge: 1, maxUnavailable: 0`（单副本时就是 design.md 10.5 的要求，多副本时同样安全）；startup / readiness / liveness 探针用 Spring Boot 的 `/actuator/health/readiness`、`/liveness`（web 用 `/healthz`）；`preStop` 用 Kubernetes 原生的 `sleep` 10 秒（JRE 镜像里没有 shell），之后 Spring Boot 优雅停机；requests / limits 默认 100m / 384Mi、1 CPU / 640Mi（`-XX:MaxRAMPercentage=75` 即堆上限 480 MiB）；非 root（Jib 镜像默认 root，固定 uid 1000，web 是 101）、只读根文件系统（`/tmp` 和 Spring 服务的 home 用 emptyDir）、丢弃全部 capability、不挂载 ServiceAccount 令牌。
- 应用 Chart `deploy/helm/apps/<名称>`（8 个服务、`alpaca-mock`、`observability-probe`、`web`）只写端口、平台地址组（`platform`：`nacos`、`vault`、`database`、`keycloak`、`alpaca-mock`、`otlp`）、要用的密钥键（`secretEnv`，Secret `app-secrets`）和个别环境变量（order 的 risk 地址 `static://risk:9095`）。名字 = Release = Deployment = Service = `spring.application.name`。`observability-probe` 加了 Jib（之前没有镜像），CI 的 `images` 作业因此也推送它。
- ServiceMonitor 抓 `/actuator/prometheus`，`honorLabels: true`，relabel 把 Pod 标签 `app.kubernetes.io/name` 写成 `application`（P9-T07 起生效）。
- 日志：k3d 中没有 `dev` profile，服务只往标准输出写 ECS JSON（P9-T07 由 Alloy 采集）。
- `deploy/k3d/install-apps.sh [--env] [--tag <SHA>] [应用...]`：建 `ct-app` 和 Secret `app-secrets`（各 Chart `secretEnv` 的并集，值来自 `.env.local`），本地镜像按层哈希打成 `dev-<哈希>` 再导入（重新构建才滚动），`helm upgrade --install` 后等待就绪。`--tag` 用 GHCR 的镜像。P9-T05 起由 Argo CD 取代。
- `deploy/helm/check-charts.sh [--env]`：渲染全部 Chart（应用 Chart 再加一遍"可选资源全开"），用 kubeconform 按 `cluster.yaml` 的 Kubernetes 版本和 datreeio CRD 目录校验。

**Checklist：**
- [x] 全部服务都有 Chart：8 个服务 + `alpaca-mock`、`observability-probe`、`web`，都由库 Chart 渲染；`install-apps.sh` 把默认 10 个装进 `ct-app`，约 30 秒全部就绪。实测（`docs/verification/compatibility.md` P9-T04）：经 gateway 访问 6 个服务的 API 文档（Nacos 服务发现）；`alice` 走 `web` client 授权码 + PKCE 登录后 `GET /api/me` 开户为 `FUNDED`（account → ledger 内部接口，Keycloak 令牌端点在集群内）；市价买单经 risk（gRPC）、ledger 冻结、alpaca-mock、成交回报流（order Leader）、`order.events`、ledger 结算后为 `FILLED`，余额扣了手续费、冻结已释放；`/api/me/activity` 有对应审计记录。删除 Pod 到退出约 21 秒（`preStop` 10 秒 + 停机约 11 秒）
- [x] 模板校验通过：`deploy/helm/check-charts.sh`，kubeconform（Kubernetes 1.37.3，`-strict`）local 125 个、ec2 132 个资源全部有效（含 `infra` Chart 的 CNPG、Strimzi 资源）

---

## P9-T05 GitOps：Argo CD

**实现要点：** 创建 GitOps 仓库 `<github-owner>/crypto-trading-gitops`（由用户在 GitHub 创建，计划提供初始内容）；Argo CD 采用 App of Apps 同步基础设施与全部服务；CI 在推送镜像后更新 GitOps 仓库中的镜像标签（需要用户配置一个有权限的令牌作为 GitHub Actions Secret）。

**验证：** 修改 GitOps 仓库中某服务的副本数，Argo CD 自动同步；CI 推送新镜像后自动部署（由用户推送后确认）。

**用户决定（2026-12-10）：** App of Apps（根 Application、生成子 Application 的 Chart、各环境的版本与覆盖值）全部放在 GitOps 仓库，主仓库 `deploy/gitops/` 只作初始内容；GitOps 仓库公开（Argo CD 不需要凭据）；CI 用 GitOps 仓库的部署密钥（写权限，Actions Secret `GITOPS_DEPLOY_KEY`）。

**实现记录（2026-12-10）：**
- GitOps 仓库 `botasky1014/crypto-trading-gitops`，初始内容 `deploy/gitops/`（见其 README）：`bootstrap/root-<env>.yaml`（根 Application `root`）、`apps/`（App of Apps 的 Helm Chart）、`envs/<env>.yaml`（`revision`、`postgresTag`、`optionalApps`、`services` 覆盖）。子 Application：Operator（CloudNativePG 官方 Helm 仓库、Strimzi OCI Chart，wave -2）→ `infra`（wave -1）→ 11 个应用中默认的 10 个（wave 0，`observability-probe` 写进 `optionalApps` 才部署）。Chart 和镜像都取主仓库同一个提交 `revision`（镜像标签 = 提交 SHA）；环境文件仍是主仓库的 `deploy/helm/values-<env>.yaml`，GitOps 仓库的 `services` 在它之上覆盖。全部自动同步、`prune` + `selfHeal`、`ServerSideApply`、`CreateNamespace`。
- PostgreSQL 镜像标签单独管理（`postgresTag`）：CloudNativePG 换镜像会重启 PostgreSQL，所以只在 `deploy/postgres/VERSION` 变化时换。
- Argo CD：官方 Chart 10.20.9（v3.6.6），`deploy/argocd/values.yaml`：不装 Dex、通知，ApplicationSet 副本 0，`server.insecure`（P9-T06 由 Envoy 终止 TLS），资源跟踪用注解（Deployment 选择器里的 `app.kubernetes.io/instance` 留给 Helm），给 `Application` 加健康检查（App of Apps 的 wave 才会等待），每分钟检查一次仓库。Argo CD 本身由脚本安装，不自管理。
- `deploy/k3d/bootstrap-argocd.sh [--env]`：装 Argo CD、写 Secret（`deploy/k3d/lib/secrets.sh`，与两个安装脚本共用，Secret 上有值的哈希注解）、删掉 `install-infra.sh` / `install-apps.sh` 留下的 Helm 发布记录（资源保留给 Argo CD 接管）、应用 GitOps 仓库的根 Application 并等全部子 Application 健康。之后改了 `.env.local` 再执行它：哈希变了就删除 `ct-infra` 的初始化 Job（Argo CD 重建并重跑）并重启读这些 Secret 的 Pod。Argo CD 接管后两个安装脚本拒绝执行。
- CI：`ci.yml` 新作业 `gitops`（`images` 之后，`concurrency: gitops`）用部署密钥检出 GitOps 仓库，`deploy/gitops/update-revision.sh` 把各环境的 `revision` 改成本次提交（已有更新的提交时不动），`VERSION` 变化时改 `postgresTag`，提交并推送（被拒时 rebase 重试）。没有配置 `GITOPS_DEPLOY_KEY` 时作业只打一条 notice。
- `deploy/helm/check-charts.sh` 同时渲染、校验 App of Apps 和根 Application（发现并修正了 `targetRevision` 没加引号的问题：全是数字或形如 `12e4…` 的 SHA 会被 YAML 当成数字）。

**Checklist：**
- [x] App of Apps 结构：用户创建 GitOps 仓库并推送初始内容、配置部署密钥后推送 main（`a10783f`），CI 的 `gitops` 作业把 `revision` / `postgresTag` 改成该提交；`bootstrap-argocd.sh` 在 P9-T04 装好的集群上接管（删除 47 条 Helm 发布记录），根 Application + 13 个子 Application 全部 `Synced` / `Healthy`，应用改用 GHCR 镜像 `:<提交 SHA>`。修改 GitOps 仓库 `envs/local.yaml` 的 `services.order.autoscaling.minReplicas: 2` 推送后约 26 秒 order 变成 2 副本（PDB 随之生成），改回后缩回 1 副本。第一次同步发现 Strimzi 的 `oci://` 来源缺 `path`，修正后推送到 GitOps 仓库（见 `docs/verification/compatibility.md` P9-T05）
- [x] 漂移检测可见（手动改动被还原）：`kubectl scale deploy/order --replicas=2` 后 2 秒内 Argo CD 自动同步回 1 副本（事件 `Partial sync operation ... succeeded`）

---

## P9-T06 入口：Envoy Gateway 与证书

**实现要点：** 安装 Envoy Gateway 与 cert-manager（自签名 Issuer）；Gateway API 路由：`/` → web，`/api`、`/ws`、`/swagger-ui` → gateway，Keycloak、Grafana、Argo CD 使用各自路径或子域（`*.localhost`）；Keycloak realm 回调地址加入 k3d 地址。

**验证：** 浏览器 `https://localhost:8443` 完成登录、行情、下单。

**用户决定（2026-12-10）：** 全部走同一个来源 `https://localhost:8443`，Keycloak、Argo CD、Grafana（P9-T07）用路径（`/auth`、`/argocd`、`/grafana`），不用 `*.localhost` 子域（Safari 等不解析，EC2 只需一个 SSH 转发）；前端镜像由 CI 按同源地址构建（`VITE_MODE=k8s`），不做运行时配置。

**实现记录（2026-12-10）：**
- 组件（GitOps 仓库 `apps/values.yaml` 的 `operators`，改成列表）：cert-manager v1.21.3（`charts.jetstack.io`，wave -2）、Envoy Gateway 1.10.1（`oci://docker.io/envoyproxy/gateway-helm`，wave -2，`crds.enabled: false`）及其自己的 CRD（`gateway-crds-helm`，wave -3，只开 `envoyGateway`）。Gateway API CRD 用 k3s 自带的（HelmChart `gateway-api-crd`，v1.7.0 standard；Envoy Gateway 1.10 打包的是 v1.6.1，两个来源装同一组 CRD 会互相覆盖），1.10 在 v1.7.0 上工作正常。
- `deploy/helm/ingress`（Argo CD Application `ingress`，wave 1，在应用之后，因为路由要放进各自的命名空间）：自签名 `ClusterIssuer` → CA 证书 `crypto-trading-ca`（`cert-manager` 命名空间，10 年）→ `ClusterIssuer crypto-trading-ca` → 入口证书 `entry`（`localhost`、`127.0.0.1`，自动续期）；`EnvoyProxy entry`（Envoy 的资源限制）、`GatewayClass envoy`、`Gateway entry`（HTTPS 443，`envoy-gateway-system`，接受所有命名空间的路由）。k3s servicelb 把 Envoy 的 LoadBalancer Service 绑到节点 443，k3d 把宿主机 8443 映射过去。
- 路由（HTTPRoute 放在后端所在的命名空间，不需要 ReferenceGrant）：`ct-app` 的 `/api`、`/ws`、`/swagger-ui`、`/v3/api-docs`、`/api-docs` → gateway，其余 → web；`ct-infra` 的 `/auth` → Keycloak（去掉前缀）；`argocd` 的 `/argocd` → argocd-server（`server.rootpath` / `server.basehref`，不改写）。
- Keycloak：`KC_HOSTNAME=https://localhost:8443/auth`、`KC_PROXY_HEADERS=xforwarded`，去掉了 `KC_HOSTNAME_BACKCHANNEL_DYNAMIC`（见 compatibility.md）。服务的 issuer 由 `library.platformEnv` 设为同一地址（OpenAPI 文档的授权地址也随之变化）。client `web` 的回调、Web 来源、登出回调加 `https://localhost:8443`：realm 文件和 `deploy/keycloak/service-clients.sh`（已导入的 realm 由 `keycloak-clients` Job 更新）。
- gateway：在 Envoy 后面看到的是 HTTP 和 `Host: localhost`，页面自己的来源 `https://localhost:8443` 对 WebSocket 来源检查和 CORS（POST 带 Origin）都是外来的，k3d 中用环境变量把两个列表换成这个来源（`deploy/helm/apps/gateway/values.yaml`）。
- 前端：`web/.env.k8s`（API 同源、OIDC authority 为路径 `/auth/realms/crypto-trading`，`createUserManager` 按页面来源解析），`web/Dockerfile` 的 `VITE_MODE`，CI 推送的 web 镜像用 `VITE_MODE=k8s`。本地 `pnpm dev` 和 Compose 不变。
- E2E 可以对着 k3d 跑：`E2E_BASE_URL=https://localhost:8443 pnpm -C web e2e`（不启动 Vite，接受自签名证书，Keycloak 页面地址不再写死 8180）。
- 浏览器信任：CA 可以导出后加入系统钥匙串（README），由用户自己决定；不信任时浏览器提示一次。

**Checklist：**
- [x] 全部页面经 HTTPS 可用：在集群上先暂停 Argo CD 的自动同步，按本次改动手动部署后验证（推送后由 Argo CD 接管，见下）。`E2E_BASE_URL=https://localhost:8443` 跑完整 E2E 6 个场景全部通过：注册 / 登录 / 个人信息 / 切换语言 / 登出、行情与 K 线、市价买入成交与余额、撤限价单、账户重置、定投 / 均线 / 网格策略、管理员改配置并在审计页查到（第一次运行审计页没等到记录，见 compatibility.md，重跑通过）。Swagger UI、Keycloak 发现文档（issuer 与各端点都是 `https://localhost:8443/auth/...`）、Argo CD 界面（Playwright 登录后看到全部 Application）经 HTTPS 可用
- [x] WebSocket 经 Envoy 正常：同源握手 101，`http://localhost:5173` 和其他来源 403；E2E 中行情状态 `open`、成交推送、余额推送正常
- 由 GitOps 接管后复验（2026-12-11）：用户推送 `a32c13f` 和 GitOps 仓库的改动后重新执行 `bootstrap-argocd.sh`，18 个 Application 全部 `Synced` / `Healthy`、全部自动同步，手动改动被 Git 中的版本替换（web 为 CI 按 `VITE_MODE=k8s` 构建的 GHCR 镜像），完整 E2E 6 个场景再次全部通过。过程中发现两个问题（见 compatibility.md P9-T06）：用户改写了已部署的 P9-T05 提交后 CI 的 `gitops` 作业没有更新 `revision`（`update-revision.sh` 的判断写反了，已修正，这一次由用户手动更新）；全部服务同时换镜像时节点的内存 requests 到 99%，部分新 Pod 一度 Pending、各服务和 CloudNativePG Operator 因 CPU 打满反复重启，约 15 分钟后自行恢复。之后按实测对齐 requests 并把 Docker 内存调到 12 GiB（用户决定，见 memory.md）。

---

## P9-T07 可观测性进入 k3d

**实现要点：** 命名空间 `ct-obs`：kube-prometheus-stack（启用 Prometheus、Grafana、kube-state-metrics、node-exporter，关闭不需要的组件以省内存）、Loki、Alloy、OTel Collector；Tempo 默认关闭、按需开启。复用 P8 的大盘与告警文件。

**验证：** 9 个大盘有数据，其中"服务器 / 集群"大盘首次有完整数据；ServiceMonitor 自动发现全部服务（不再需要目标文件）。关键场景 11 在 k3d 中复验：部署 observability-probe 的 Chart（不改任何 Prometheus 配置），端口转发 Prometheus、Grafana、Tempo、Loki 和 probe 后运行 `PROMETHEUS_URL=... GRAFANA_URL=... TEMPO_URL=... LOKI_URL=... scripts/check-observability.sh observability-probe <本地端口>`。注意两处 Compose 假设：Loki 的 `service_name` 标签要由 Alloy 从 Pod 的 `app.kubernetes.io/name` 得到（与 `spring.application.name` 相同）；大盘变量 `application_ready_time_seconds{job!="middleware"}` 排除的是 Nacos（也是 Spring Boot），k3d 中 Nacos 的抓取任务要同样命名为 `middleware`，或者相应修改变量和 `scripts/check-dashboards.sh` 之外的说明。

**实现记录（2026-12-11）：**
- `deploy/helm/observability`（Argo CD Application `observability`，GitOps 仓库 `apps/templates/observability.yaml`，wave -1，读 `values-<env>.yaml`）本身只放两类东西：① 各官方 Chart 的 Argo CD Application（`values.yaml` 的 `charts`，值在 `values/<名称>.yaml`，环境文件的 `observability.values.<名称>` 覆盖），② 与 Compose 共用的配置：P8 的大盘、告警、数据源（`files/` 下指向 `deploy/grafana` 的符号链接，数据源地址在模板里替换成集群地址）、Prometheus 的 `middleware` / `observability` 抓取任务（Secret `prometheus-scrape-configs`，任务名、标签与 Compose 一致，所以大盘变量的 `job!="middleware"` 照样排除 Nacos）、Alloy 配置、Collector 配置（Compose 文件，Tempo 关闭时导出器换成 `nop`）。
- 官方 Chart（2026-12-11 查到的最新版，镜像固定为 Compose 的版本）：kube-prometheus-stack 96.2.0（Prometheus v3.16.0、Grafana 13.3.1、kube-state-metrics、node-exporter、Operator；关闭 Alertmanager、默认规则、控制面组件、Operator 的准入 Webhook，kubelet 只抓 cAdvisor）、Loki 22.0.1（单进程、文件系统、48 小时）、Alloy 1.16.1（一个 Deployment 经 Kubernetes API 读 `ct-app` 全部 Pod 和 Keycloak 的标准输出，`service_name` = Pod 标签 `app.kubernetes.io/name`，不读 Vault）、OTel Collector 0.184.3（contrib 0.166.0）、Tempo 3.2.2（`observability.tempo.enabled`，本机关闭、EC2 打开）。Loki、Tempo、Grafana 的 Chart 已从 `grafana` 仓库迁到 `grafana-community`。
- 中间件大盘的 exporter（Compose 的 `obs-extra`）也放进 `ct-obs`：prometheus-community 的 postgres / redis / kafka exporter Chart，镜像版本、参数与 Compose 相同。
- Grafana 在 `https://localhost:8443/grafana`（`serve_from_sub_path`，入口 Chart 加一条 HTTPRoute），Keycloak client `grafana` 加 k3d 的回调地址（realm 文件和 `service-clients.sh`）；密钥在 `obs-secrets`（`bootstrap-argocd.sh` 从 `.env.local` 写入）。数据源、告警只在启动时读取：配置的校验和写在 Grafana / Collector 的 Pod 注解上，改动后自动重启。
- EC2（`values-ec2.yaml`）：Tempo 打开，Prometheus 7 天、Loki 7 天、Tempo 72 小时，卷 20 Gi（设计只写"保留期更长"，具体天数是实现时定的）。
- Argo CD：渲染 7 个官方 Chart 时 repo-server 超过 512 Mi 被 OOMKilled，改为最多同时渲染 2 个、上限 1 Gi（`deploy/argocd/values.yaml`）。

**Checklist：**
- [x] 服务自动发现：ServiceMonitor 让 Prometheus 找到 8 个服务（`up{application=...}`），中间件 5 个、可观测性组件和 kube-state-metrics / node-exporter / cAdvisor 全部 `up`；大盘变量列出全部服务。不用目标文件
- [x] 关键场景 11 在 k3d 中通过：按 GitOps 的方式部署 observability-probe（可选应用）、临时打开 Tempo，端口转发后 `scripts/check-observability.sh observability-probe 18090` 四项全部 PASS（Prometheus、Grafana 变量、Tempo、Loki），没有改任何 Prometheus 配置。之后关闭 Tempo、删除 probe
- [x] 大盘与告警复用 P8 文件：Keycloak `admin` 单点登录 `https://localhost:8443/grafana`（Editor），9 个大盘、13 条告警规则、Prometheus / Loki / 审计库数据源都正常；跑完 E2E 后逐个打开 9 个大盘（每个 1–4 秒，没有 5xx），"服务器 / 集群"大盘第一次有完整数据。仍为 No data 的只有没发生的事（5xx、拒单、手续费调整、DLT、积压）和 P9-T09 才有的 HPA / KEDA 面板。审计大盘的 SQL 和 Keycloak 事件（Loki）都有数据
- [x] Pod 内实测 Arthas 和 JFR（`diagnostics.md` 2.2、3.4 已按实测改写）：`kubectl debug --profile=restricted` 的 JDK 临时容器与服务同用户，`jcmd`（线程转储、JFR）直接可用；Arthas 要放在两个容器的同一路径 `/tmp/arthas`，并且临时容器的内存算在 Pod 的限制里——第一次没限制调试 JVM 的堆，Pod 超过 640 Mi，内核杀掉了 order 本身（随后自动重启并恢复）。做法改为先用原地扩容（`kubectl patch pod --subresource resize`，不重启）临时提高限制、调试 JVM 限制堆，用完再改回
- 容量：可观测性 11 个 Pod 实测合计 anon 931 MiB（Prometheus 351、Grafana 299、Loki 84、Alloy 63、Collector 43，其余各 7–21）。全部 Pod 约 8.1 GiB、requests 77%。验证中 E2E、多个 Application 同步和临时的 Tempo / probe 叠在一起时节点 CPU 打满约 10 分钟，几个服务被存活探针重启、Envoy 一度不就绪（删除 Pod 后恢复），详见 memory.md

---

## P9-T08 对照实验：Spring Cloud Kubernetes

**实现要点：** 在单独的 Spring profile `k8s-native` 中：服务发现改用 Kubernetes Service；配置改用 ConfigMap；market-data 的 Leader 选举改用 Lease 对象。默认部署仍使用 Nacos 与 JDBC 锁。把两种方式在配置、故障切换耗时、运维复杂度上的对比写入 `docs/experiments/k8s-native.md`。

**实现记录（2026-12-12）：**
- 范围（用户决定）：8 个服务的配置换成 ConfigMap、服务发现换成 Kubernetes Service（LoadBalancer `SERVICE` 模式）；只有 market-data 的 Leader 换成 Lease，order 仍用 JDBC 锁；Fencing epoch 仍取数据库 `leader_epoch`；account 的业务配置管理在 k8s-native 下返回 503 `CONFIG_SERVICE_UNAVAILABLE`。部署用环境开关 `k8sNative.enabled`（默认关闭），本机 `install-apps.sh --k8s-native`，GitOps 的 `envs/<env>.yaml` 有 `k8sNative`（保持 `false`）。
- 代码：新库 `libs/common-k8s-native`（Spring Cloud Kubernetes 5.0.5 fabric8；`K8sNativeDefaults` 在没有 profile 时设 `spring.main.cloud-platform=none`，让 Spring Cloud Kubernetes 完全不生效；有 profile 时关 Nacos、开 `SERVICE` 模式和配置重载；`K8sNativeClientAutoConfiguration` 见对比文档 4.1）。8 个服务的 Nacos 导入移到 `on-profile: "!k8s-native"` 的文档，另加 `on-profile: k8s-native` 的文档。common-leader 抽出 `LeaderTerms`，新增 `LeaseLeaderElection`（监听 `StartLeadingEvent` / `StopLeadingEvent`）。
- Chart：库 Chart 的 `k8sNative`（`enabled` × 应用 Chart 的 `available`）给 Pod 加 ServiceAccount、profile 和 Role / RoleBinding（market-data 加 Lease 的 get/create/update/patch）；ConfigMap 在新 Chart `deploy/helm/k8s-native`（符号链接到 `deploy/nacos/dev`，内容与 Nacos 一致）；GitOps 加 Application `k8s-native-config`（`apps/templates/k8s-native.yaml`）。
- 实测中发现并解决 Spring Cloud Kubernetes 的三个问题（对比文档第 4 节）：配置导入创建的客户端在 `ContextClosedEvent` 时关闭，Lease 释放不了，计划内切换要等 10 秒过期（另建 `@Primary` 客户端后 2.5–3.3 秒）；`fail-fast` + spring-retry 时配置 Watch 不创建（关闭 `retry`）；Lease 续约用 PATCH（Role 要有 `patch`）。另外切回默认时新 ReplicaSet 引用了已删除的 ServiceAccount（API Server 从废弃的 `serviceAccount` 字段补回 `serviceAccountName`），库 Chart 在默认模式下显式写 `serviceAccountName: default`。

**Checklist：**
- [x] `k8s-native` profile 可完整运行：k3d 中 `install-apps.sh --k8s-native` 后 10 个应用就绪，Nacos `dev` 命名空间注册的服务为 0，Lease `market-data-leader` 由 Leader Pod 持有、epoch 照常递增，ConfigMap 修改约 0.25 秒生效；完整 E2E 5 / 6 通过，唯一失败的是按决定不可用的业务配置管理（503）。默认模式下同一批镜像 E2E 6 / 6 通过；实验后已切回默认
- [x] 对比文档完成：`docs/experiments/k8s-native.md`（配置、服务发现、Leader 切换耗时：崩溃 JDBC 9–10 秒 / Lease 10–12 秒，计划内 0.1 秒 / 2.5–3.3 秒；启动时间相同，k8s-native 每个服务多 1–15 MiB；运维复杂度）

---

## P9-T09 自动扩缩容（关键场景 10、12）

**实现要点：**
- 安装 metrics-server（k3s 自带则确认可用）与 KEDA。
- 按 design.md 10.4 为每个服务配置 ScaledObject：CPU / 内存兜底 + 流量指标（Prometheus 触发器：请求速率、WebSocket 连接数、运行中策略实例数；Kafka 触发器：消费积压）；扩缩容行为（扩容 30 秒翻倍、缩容稳定窗口 5 分钟、每分钟减 1）。本地使用"本地副本"范围。
- `perf/`（Gatling Java DSL）：下单压测、WebSocket 连接压测、批量创建策略；规模适配本机。
- 场景 10：压测期间各服务扩容，结束后缩容，过程中订单不丢失（压测前后对账恒等式成立）。
- 场景 12：压测中一个用户耗尽配额，其他用户下单成功率不受影响。

**验证：** Grafana"弹性伸缩"大盘截图存档；压测报告存档到 `docs/verification/perf/`。

**实现记录（2026-12-12）：**
- 用户决定：只用 CPU 兜底、不用内存触发；KEDA 和可观测性手动安装验证，KEDA 加进 GitOps 仓库 `apps/values.yaml` 的 `operators`（wave -1，`skipDryRunOnMissingResource`）；压测中遇到 OOMKilled 后又决定：JVM `MaxRAMPercentage=50` + 限额 768 Mi（requests 仍 480 Mi），k3d 中 Hikari 每副本最多 5、空闲 1，PostgreSQL 限额 1 Gi，CPU 触发器用每个 Pod 700m 的绝对值，本地流量阈值乘 0.1（`autoscalingThresholdFactor`）；第 5 轮后 gateway 限额 1280 Mi、market-data 1 Gi。
- Chart：应用 Chart 的 `autoscaling.triggers` 简写（cpu / prometheus / kafka）由库 Chart `_scaledobject.tpl` 转成 KEDA 触发器，扩缩容行为在同一模板；每个服务的触发器和查询见各自的 `values.yaml`（design.md 10.4）。gateway 限额 1280 Mi、market-data 1 Gi。`install-apps.sh` 的本地镜像标签改为按镜像层 + 镜像配置计算（原来只改 Jib `jvmFlags` 时不换镜像，前 5 轮都是 75% 的旧镜像）。入口 Chart：Gateway 监听器去掉 `hostname`（客户端对 `localhost` 不发 SNI），新增 `BackendTrafficPolicy` `app`（Envoy 到 gateway 的连接 / 并行请求上限 16384）。Nacos `common.yaml` 加 `spring.cloud.loadbalancer.cache.ttl: 5s`（缩容时不再连到已停止的副本；已有的 Nacos 要用 `ops` 账号补上）。
- 压测：新模块 `perf`（约定插件 `crypto-trading.gatling`，Gatling 3.16.1），`ScalingSimulation`（交易员查询、下单、每人 5 个 MA_CROSS，perf-greedy 超 R05）和 `WebSocketSimulation`；测试用户经 Keycloak 管理 API 创建，登录用 client `web` 的授权码 + PKCE（原定的 `admin-cli` 密码模式签发的令牌没有 `sub` 和角色，所有接口 403），密码 `PERF_USER_PASSWORD`。
- 记录：`docs/verification/perf/README.md`（方法、6 轮结果、发现与修复）、报告与大盘截图在同一目录；版本与问题见 compatibility.md P9-T09，内存见 memory.md P9-T09。

**Checklist：**
- [x] 每个服务都有 ScaledObject：8 个服务（gateway、account、order、risk、strategy 用流量指标 + CPU，market-data 用 WebSocket 连接数 + CPU，ledger 用 `order.events` 积压 + 请求速率，audit-service 用 `audit.events` 积压），HPA `keda-hpa-<服务>`
- [x] 场景 10、12 通过：第 6 轮（50% 堆的镜像，下单与 2000 个 WebSocket 同时）610,581 个请求、WebSocket 80,000 个请求，失败都是 0，没有 Pod 重启；扩缩容后 alpaca-mock 中 3,286 笔订单全部存在且成交量一致，分录之和为 0、余额与分录一致；perf-greedy 1,394 笔被 R05 拒绝，交易员 3,286 笔全部成交、没有一笔被拒。第 5 轮（mock 没有重启）对账差额只变化了手续费估算误差（6.058 USD = ledger 估算 − mock `CFEE`）
- [x] 告警"Scaled to maximum"演练：第 2 轮把 gateway 的 `maxReplicas` 调到 2，08:44 到达上限，08:54:20 Alerting，08:55:02 恢复为 3
- [x] 缩容平稳、无抖动：第 6 轮负载停止后，各服务在指标降下来 5 分钟后开始缩容，每个服务每分钟最多减 1，10:51:30 全部回到最小值（order 等提交积压清空后最后缩），没有缩了又扩（LoadBalancer 缓存修复后）

---

## P9-T10 金丝雀发布：Argo Rollouts

**实现要点：** order 改用 Rollout：50% → 100%；AnalysisTemplate 用 Prometheus 查询 `order_unknown_current` 与 5xx 比例，超阈值自动回滚。

**验证：** 发布一个正常版本 → 自动推进；发布一个故意返回 500 的版本 → 自动回滚。

**实现记录（2026-12-12）：**
- 用户决定：异常版本用临时的本地镜像（源码临时改动，构建后立即还原，不进仓库）；分析规则：50% 后每分钟一次、共 5 次，新版本 Pod 的 5xx 比例 ≤ 1%（不含 Actuator，没有请求算 0）且 `order_unknown_current` = 0，任一次失败立即回滚（design.md 10.3）。
- Argo Rollouts 1.11.0（Chart 2.44.0，`argocd` 命名空间，GitOps 仓库 `apps/values.yaml` 的 `operators`，wave -2；本机手动安装）。
- 库 Chart：`canary`（`_defaults.yaml`）打开且集群有 Rollout CRD 时，`_deployment.tpl` 输出 `Rollout`（同一 Pod 模板，`canary.steps`：`setWeight` → `analysis`），`_analysistemplate.tpl` 输出 AnalysisTemplate `<服务>-canary`，ScaledObject 指向 Rollout。order 的 `values.yaml` 打开并写两条查询。`check-charts.sh` 在"全部打开"的渲染里加上 Rollout。
- 只能按副本数分流（调用方经 Nacos 负载均衡，不经过 Envoy），见 compatibility.md P9-T10。
- `deploy/k3d/install-apps.sh` 等 Rollout 到 `Healthy`，`Degraded` 立即失败。
- 验证时用一个脚本以 perf-001 的令牌每秒约 12 次 `GET /api/orders`（经 https://localhost:8443），分析才有数据。

**异常版本演练（以后重复时）：** 在 `OrderController.list` 开头临时抛异常（如 `if (System.nanoTime() >= 0) throw new IllegalStateException(...)`，直接 `throw` 会让后面的语句不可达而编译失败），`./gradlew :services:order:jibDockerBuild` 后立即还原源码；有流量时 `deploy/k3d/install-apps.sh order`；结束后再 `jibDockerBuild` 一次并重新发布，节点上就不会留着异常镜像。

**Checklist：**
- [x] 正常版本自动推进：13:05:35 发布 CI 为 `f0237ae` 构建的 GHCR 镜像，13:05:36 金丝雀 Pod 启动（1 新 + 1 旧），分析 13:05:57–13:09:57 五次测量 5xx 比例与 UNKNOWN 都是 0（金丝雀确实分到约一半请求），13:10:17 推进到 100%，`install-apps.sh` 正常结束；全程请求全部 200
- [x] 异常版本自动回滚：13:10:34 发布 `/api/orders` 一律 500 的本地镜像，13:10:42 金丝雀 Pod 启动，13:11:03 第一次测量 0（还没有数据），13:12:03 第二次测量 5xx 比例 = 1，分析失败、Rollout 中止（`RolloutAborted`），旧版本扩回 2 个副本、金丝雀缩到 0；500 在 13:11–13:13 出现（1,300 个请求中 360 个），之后全部 200；`install-apps.sh` 报告 `Degraded` 并退出 1；之后重新发布正常镜像恢复

---

## P9-T11 网络隔离与 mTLS

**实现要点：**
- NetworkPolicy：默认拒绝；只放行必要的服务间访问；只有 order、market-data、ledger 允许访问外网（Alpaca）。确认 k3d 中 NetworkPolicy 生效（k3s 内置控制器）。
- 服务间 mTLS：cert-manager 为每个服务签发证书，Spring Boot SSL Bundles 加载，证书更新后热重载。

**验证：** 从 account Pod 访问 Alpaca 被拒绝；从 order Pod 访问成功；不带客户端证书访问内部接口失败。

**用户决定（2026-12-13）：**
- mTLS 覆盖服务之间的全部流量、一个 HTTPS 端口：每个服务原来的端口改为 HTTPS，TLS 层客户端证书可选（`want`），`/internal/**` 另外要求有效的客户端证书；gateway → 服务、服务 → 服务的 REST 和 order → risk 的 gRPC 都用内部 CA；探针和 Prometheus 用 HTTPS 不带客户端证书。Compose 和 `bootRun` 保持明文，只有 Helm Chart 打开 mTLS。
- 只信任内部 CA、不校验主机名：每个服务一张证书（Secret `<服务>-tls`，Service 的 DNS 名），由 `ct-app` 中单独的内部 CA 签发；调用方接受该 CA 签发的任何证书，授权仍由令牌 scope 决定。
- NetworkPolicy 只管 `ct-app`：进出都默认拒绝，每个服务按 7.2 的调用方、`ct-infra` 中间件、DNS、OTLP、Prometheus 抓取、Envoy → gateway / web 放行；只有 order、market-data、ledger 能访问外网；`ct-infra`、`ct-obs` 不变。

**实现记录（2026-12-13）：**
- 命名空间 Chart `deploy/helm/app-namespace`（`install-apps.sh` 先装它；GitOps Application `app-namespace`，wave -1）：`default-deny`（`podSelector: {}`，Ingress + Egress）、`allow-dns`（kube-system 的 CoreDNS 53），内部 CA（自签名 Issuer → `internal-ca` 证书 → CA Issuer `internal-ca`）。两部分分别跟随环境文件的 `networkPolicy.enabled`、`mtls.enabled`（`values-local.yaml`、`values-ec2.yaml` 都是 true）。
- 库 Chart：
  - `networkPolicy`：应用 Chart 只写 `from`（`ct-app` 中的应用名）、`fromNamespaces`、`internet`；`_networkpolicy.tpl` 生成规则：入站是这些来源（应用的全部端口）和 `ct-obs` 到 HTTP 端口（有指标时）；出站是 `ct-app` 内全部 Pod、`ct-infra` 的中间件端口（5432、6379、9092、8848、9848、8200、8180、8080）、OTel Collector（4317 / 4318），`internet` 时 `0.0.0.0/0` 除去私有网段和 169.254.0.0/16 的 443，k8s-native 实验时 Kubernetes API（私有网段的 443 / 6443）。调用方：ledger ← gateway、order、account、strategy、risk；order ← gateway、account、strategy；market-data ← gateway、strategy；strategy ← gateway、account；risk ← order；account、audit-service ← gateway；gateway、web ← `envoy-gateway-system`；alpaca-mock ← order、ledger、market-data。
  - `mtls`：应用 Chart 写 `role`（`server`：8 个服务中除 gateway 外的 7 个；`client`：gateway；默认 `none`：web、alpaca-mock、observability-probe）和 `env`。生效时：cert-manager `Certificate`（ECDSA P-256、PKCS#8、`rotationPolicy: Always`，2160h / 提前 360h 续期，用途含 server auth 和 client auth），Secret 卷挂在 `/etc/crypto-trading/tls`（不用 subPath，续期后 kubelet 会替换文件；Pod 加 `fsGroup: 1000`，否则 uid 1000 读不了 0440 的文件），环境变量 `spring.ssl.bundle.pem.internal`（`reload-on-update`）和 `crypto-trading.tls.bundle=internal`。`server` 另有 `server.ssl.bundle=internal`、`server.ssl.client-auth=want`、Nacos `discovery.secure=true`（LoadBalancer 和 gateway 的 `lb://` 因此用 https / wss）、探针 `scheme: HTTPS`、ServiceMonitor `scheme: https`（用自己 Secret 里的 `ca.crt` 校验，`serverName` 为服务名）、Service 标签 `secured: "true"`（k8s-native 时 Spring Cloud Kubernetes 据此用 https），并去掉端口的明文协议提示（risk 的 `kubernetes.io/h2c`）。
  - 应用 Chart 的 `mtls.env`：gateway 的 HTTP 客户端 `ssl-bundle: internal-dynamic`；order 的 risk 通道 `ssl.enabled` + `bundle: internal-dynamic`；risk 的 gRPC 服务端 `ssl.bundle: internal-dynamic`、`client-auth: require`。
- common-web（`com.cryptotrading.common.web.tls`）：`crypto-trading.tls.bundle` 设了才生效。`InternalTls` 把 PEM 证书包包装成始终使用最新证书的 key / trust manager（`ReloadingManagers`，收到 `SslBundles` 的更新通知就换），注册成第二个证书包 `internal-dynamic`（在 Spring Boot 建证书包注册表时注册，gateway 的 HTTP 客户端和 gRPC 启动时就能找到），并提供 `SSLContext` 给 `InternalHttpClients`（JDK HttpClient）。trust manager 只校验证书链：JDK 的主机名校验在带 Socket / SSLEngine 的重载方法里做，这里转调不带它们的版本。`/internal/**` 在 mTLS 时还要求请求属性 `jakarta.servlet.request.X509Certificate`（Tomcat 已按内部 CA 校验过），`crypto-trading.tls.require-client-certificate=false` 可关。Netty（gateway、gRPC）没有 tcnative，用 JDK 的 SSLEngine，同样经过这个 trust manager。
- 单元测试：`InternalTlsTest`（测试证书在 `libs/common-web/src/test/resources/tls/`，openssl 一次生成、有效 100 年）：主机名不匹配仍能握手、别的 CA 签发的证书被拒、证书包更新后同一个 `SSLContext` 用新证书；`InternalClientCertificateTest`：mTLS 时 `/internal/**` 要求令牌 scope 和客户端证书，其他 API 不变。
- 第一次切换（明文 → mTLS）时新旧 Pod 互相不通（旧 Pod 不带证书、不认 HTTPS），约 1–2 分钟内部调用会失败，只发生一次；之后的升级不受影响。

**验证记录（2026-12-13，本机 k3d）：**
- 全部 Pod 就绪（HTTPS 探针穿过默认拒绝：kubelet 的探针不受 NetworkPolicy 限制）；经入口访问 6 个服务的 API 文档（gateway → 服务走 HTTPS）都是 200；Prometheus 抓 7 个服务全部 `https://…` 且 `up`（gateway 是 http）。order 金丝雀分析通过后推进。
- 外网：account Pod（临时容器 `curlimages/curl`，与 Pod 共用网络）访问 `https://paper-api.alpaca.markets`、`https://data.alpaca.markets` 连接失败（curl 7）；order Pod 访问成功（不带 Key：交易接口 401、行情 200）。
- 命名空间内：account → market-data:8082、risk:9095 连接失败，account → ledger:8085 正常。
- 内部接口（strategy Pod，`svc-strategy` 令牌，调 market-data `GET /internal/market/BTC-USD/bars`）：不带令牌 401；带令牌、不带客户端证书 403；带令牌和 strategy 的证书 200（用内部 CA 校验服务端证书也是 200）；别的 CA 签发的客户端证书在握手时被拒（curl 56）；对 HTTPS 端口发明文 HTTP 得到 400。
- 热重载：把 ledger 的 `Certificate` 状态设为 `Issuing`（与 `cmctl renew` 相同），01:00:12 Secret 换成新证书，01:01:04 ledger 日志 `mTLS bundle internal reloaded` 并由 Tomcat 重新配置连接器，之后对外出示新序列号；Pod 没有重启（kubelet 同步 Secret 卷约 50 秒）。
- E2E（`E2E_BASE_URL=https://localhost:8443 pnpm -C web e2e`）：6 个场景全部通过（57 秒），其中账户重置（account → order、ledger、strategy 的内部接口）、三种策略（strategy → order、ledger、market-data）、市价买单成交和撤单（order → risk gRPC、order → ledger）覆盖了全部经 mTLS 的内部调用。

**Checklist：**
- [x] 默认拒绝生效：`ct-app` 的 `default-deny` + 每个应用的放行规则；不在调用方列表里的 Pod 连不上（account → market-data / risk）
- [x] 外网访问只限三个服务：account 访问 Alpaca 被拒绝，order 成功；只有 order、market-data、ledger 的策略有 `internet`
- [x] mTLS 与证书热重载可用：服务间 HTTPS（REST、gRPC、gateway），`/internal/**` 不带客户端证书 403；续期后不重启即使用新证书

---

## P9-T12 混沌实验与零停机（关键场景 3 复验）

**实现要点：**
- 安装 Chaos Mesh；实验：杀掉 market-data / order 的 Leader Pod；Kafka Pod 故障 1 分钟；网络延迟注入。
- 零停机：持续压测的同时对全部服务执行滚动升级，验证行情推送不中断、订单不丢失、对账恒等式成立。

**验证：** 实验报告存档到 `docs/verification/chaos/`。

**用户决定（2026-12-13）：**
- Chaos Mesh 用脚本按需安装：`deploy/k3d/install-chaos.sh`（不装界面），实验清单在 `deploy/chaos/`，不进 GitOps，做完用 `--delete` 删除。
- 网络延迟注入在 order → Alpaca（alpaca-mock）上：6 秒、持续 2 分钟、在负载下，超过下单超时（5 秒），订单进入 `UNKNOWN`，必须按 `client_order_id` 恢复、Alpaca 侧恰好一笔（关键场景 1 在集群中复验）。
- "推送不中断"的标准：模拟前端的探针客户端在任何断开后 5 秒内重新收到消息；1 分钟 K 线不断档；升级期间下的订单全部终态，且与 alpaca-mock、账本一致。

**实现记录（2026-12-13）：**
- `deploy/k3d/install-chaos.sh [--delete]`：Chaos Mesh 2.8.9（命名空间 `chaos-mesh`，值 `deploy/chaos/values.yaml`：k3s 的 containerd 套接字，不装界面和 DNS 服务）；装完给 chaos-daemon 加 `postStart` 换成 `iptables-nft`（见 compatibility.md P9-T12）。`--delete` 先删实验，再卸载 Release、CRD 和命名空间。
- `deploy/chaos/run.sh`：`leader-kill market-data|order`（查 `leader_epoch` 找到 Leader 的 Pod，填进 `leader-kill.yaml` 的 `PodChaos`，`gracePeriod: 0`；少于 2 个副本时拒绝执行；等新 epoch 出现并输出接管秒数）、`kafka-failure`（`kafka-failure.yaml`，broker `pod-failure` 60 秒）、`order-alpaca-delay`（`order-alpaca-delay.yaml`，`NetworkChaos` 延迟，目标是 alpaca-mock Service 的 ClusterIP；注入不成功立即报错）。每个实验输出 `START` / `END` 时间。
- `deploy/chaos/rolling-upgrade.sh [应用...]`：库 Chart 新增 `podAnnotations`（`_defaults.yaml`、`_deployment.tpl`），脚本对每个 Release `helm upgrade --reuse-values` 设 `crypto-trading/rolled-at`，镜像不变，逐个等完成（Rollout 等 `Healthy`）。
- `deploy/chaos/check-consistency.sh --from … [--to …]`：窗口内订单全部终态、按 `client_order_id` 与 alpaca-mock 一致、账本不变式与逐单结算量、冻结已关闭、Outbox 没有积压、alpaca-mock 的 1 分钟 K 线都在库中，并输出对账差额（alpaca-mock − 账本）。
- 推送探针 `./gradlew :perf:pushProbe`（`perf` 模块的 `PushProbe`，JavaExec，同样读 `.env.local`）：模拟前端的票据、订阅、退避重连，统计每个客户端的最长间隔，见 `docs/verification/perf/README.md`。
- 杀 Leader 前 market-data、order 的最小副本临时调到 2（design.md 10.4），只改本机的 Helm Release。

**验证记录（2026-12-13，本机 k3d，详见 `docs/verification/chaos/README.md`）：** 负载为 10 个交易员（约 100 请求 / 秒、每秒约 1.7 笔市价单、10 个运行中的策略）。
- 杀 market-data 的 Leader：13 秒接管，K 线不断档，413 笔订单一致；推送停 7–11 秒（接管期间没有数据源）。
- 杀 order 的 Leader：约 13 秒接管，537 笔 `FILLED` + 2 笔被杀实例上停在 `NEW` 的订单由恢复任务置为 `REJECTED_LOCAL`，全部一致；网关在 Nacos 判定实例失联前有 21 个 500。
- Kafka 不可用 60 秒：Outbox 积压峰值 262 条、最老约 129 秒，全部补发，`outbox_stuck_current` 为 0；600 笔订单一致；推送停约 86 秒。
- order → alpaca-mock 延迟 6 秒：`UNKNOWN` 峰值 213 笔，解除后约 6 分钟全部恢复，没有一笔重新提交，275 笔订单在 alpaca-mock 各恰好一笔且一致。
- 滚动升级（02:22:42–02:31:17，8 个服务依次替换，order 经金丝雀）：243,441 个请求失败 0；推送探针 10 个客户端断开 23 次、最长间隔 4.5 秒（≤ 5 秒）；4,094 笔订单全部 `FILLED` 且与 alpaca-mock、账本一致，205 根 K 线不缺；对账差额相对实验前只变化了账本估算手续费与实际手续费之差（逐位相等，由每日手续费调整处理）。

**Checklist：**
- [x] 每个实验都有结果记录：`docs/verification/chaos/README.md`（4 个实验 + 滚动升级）
- [x] 滚动升级期间无订单丢失：升级期间 866 笔、整个负载期间 4,094 笔订单全部终态，按 `client_order_id` 在 alpaca-mock 中各一笔，成交量与账本一致（`check-consistency.sh` 全部通过）

---

## P9-T13 备用 EC2 环境

**实现要点：**
- `deploy/ec2/bootstrap.sh`：在全新 EC2 上安装 Docker、k3d、kubectl、Helm 并克隆仓库。
- `values-ec2.yaml`：副本取"设计副本"，可观测性组件全开、保留期更长。
- `scripts/ec2-tunnel.sh`：按 design.md 10.6 建立 SSH 端口转发。
- `docs/operations/ec2.md`：用户在 AWS 控制台手动创建实例的要求（64GB 内存、安全组只开放 SSH 给用户 IP、磁盘大小）；**环境切换步骤：先停掉原环境的 market-data 与 order，确保同一时间只有一个环境连接真实 Alpaca**。
- 本任务只准备脚本与文档；是否实际启用 EC2 由用户决定，启用时再按文档执行并验证。

**实现记录（2026-12-13）：**
- 规格：16 vCPU / 64 GiB（用户决定）。`docs/operations/ec2.md` 推荐 `m7g.4xlarge`（arm64，与 Mac 同架构；x86 可选 `m7i.4xlarge`），Ubuntu 24.04 LTS 或 Amazon Linux 2023，gp3 200 GiB，安全组入站只有 TCP 22（来源为用户 IP）。
- `deploy/ec2/bootstrap.sh`：识别 Ubuntu / Amazon Linux 2023 和 arm64 / x86_64；发行版的 Docker（开机自启、当前用户进 `docker` 组）、git、jq、curl、openssl、`shasum`、JDK 21（只启动 Gradle Wrapper，压测在 EC2 上跑）；k3d v5.9.0、kubectl v1.37.4、Helm v4.3.3 固定版本并校验 SHA-256；inotify 上限 512 / 524288；克隆或快进仓库；`scripts/dev.sh env`（新增子命令，只补全 `.env.local`）生成 EC2 自己的密钥。可重复执行。
- `scripts/ec2-tunnel.sh [--user] [--identity] [--no-nacos] <地址>`：`-L 127.0.0.1:8443:127.0.0.1:8443`（远端写 `127.0.0.1`，k3d 只监听 IPv4），Nacos 控制台 8849 由远端登录 shell 里循环执行的 `kubectl port-forward` 提供（`ssh -tt`，Ctrl-C 或断线时一起结束）；本地端口被占用（通常是本地 k3d）时报错。
- `values-ec2.yaml` 补充：设计阈值（不设 `autoscalingThresholdFactor`）；PostgreSQL `max_connections` 300（`infra.postgres.maxConnections`，新增的值，默认仍为 200：设计最大副本时 6 个有数据库的服务 36 个副本 × 5 = 180，加 Keycloak 等超过 200）、限额 2 Gi、卷 20 Gi；Kafka 卷 20 Gi；Prometheus 限额 4 Gi、Loki / Tempo 1 Gi（7 天 / 72 小时保留期）。这些限额是估算，首次启用时实测修正。
- GitOps 仓库的 `envs/ec2.yaml` 和 `bootstrap/root-ec2.yaml` 在 P9-T05 已建好，CI 同时更新两个环境的 `revision`，EC2 不需要本机构建镜像。
- k3d 中的服务一律连 alpaca-mock（库 Chart 固定 `ALPACA_TARGET=mock`；P9-T14 加了开关），文档第 6 节写明单一 Alpaca 连接规则和切换步骤（先停原环境的 market-data、order，k3d 用 `k3d cluster stop`，因为 Argo CD 会还原对单个 Deployment 的修改）。

**验证记录（2026-12-13，没有真实 EC2，用户未启用）：**
- `bootstrap.sh` 在 `ubuntu:24.04` 和 `amazonlinux:2023`（arm64）容器中以 root 执行两遍：第一遍安装全部工具、生成 49 个键的 `.env.local`，第二遍全部跳过（版本一致）、仓库快进；容器内没有 systemd 和 sysctl 权限，这两步只给出警告。发现并修正：最小镜像缺 `/etc/sysctl.d`、`tar`、`sysctl`（已显式安装）。
- 只装 JDK 21 的 `ubuntu:24.04` 容器（没有 Node）里 `./gradlew :perf:compileGatlingJava` 通过（Gradle 守护进程自动下载 Temurin 25）。
- `ec2-tunnel.sh`：用一个临时的用户级 sshd（127.0.0.1:2222）对着本机正在运行的 k3d 端到端测试，经隧道前端、Keycloak 发现文档 200，Nacos 控制台 302；隧道已在运行时再开一个报端口占用；断开 SSH 后远端的 `kubectl port-forward` 随之结束。
- `deploy/helm/check-charts.sh --env ec2`：315 个资源全部有效（`--env local` 302 个），ec2 渲染出 `max_connections: "300"`，local 仍为 `"200"`。

**Checklist：**
- [x] 脚本与文档完成：`deploy/ec2/bootstrap.sh`、`scripts/ec2-tunnel.sh`、`docs/operations/ec2.md`、`values-ec2.yaml`
- [x] 文档中强调单一 Alpaca 连接（`docs/operations/ec2.md` 开头和第 6 节）
- [ ] （用户启用时）EC2 上按设计副本完成一次扩缩容验证（方法见 `docs/operations/ec2.md` 第 5 节）

---

## P9-T14 k3d 连接真实模拟盘的开关

**背景：** P9-T13 时 k3d（本地和 EC2）的服务一律连集群里的 alpaca-mock（库 Chart 平台组 `alpaca-mock` 固定 `ALPACA_TARGET=mock`），没有办法让某个 k3d 环境作为连真实模拟盘的环境。用户决定（2026-12-13）加一个按环境的开关。

**实现要点：**
- 库 Chart：平台组改名为 `alpaca`（market-data、order、ledger），按顶层值 `alpaca.target` 渲染：`mock`（默认）= 原来的 alpaca-mock 地址；`paper` = 只设 `ALPACA_TARGET=paper`（profile `paper`，starter 默认的模拟盘 / 行情地址；地址变量会压过 profile，所以不设）；其他值渲染失败。工作负载带标签 `crypto-trading/alpaca-target`。
- 开关的位置：GitOps 仓库 `envs/<env>.yaml` 的 `alpacaTarget`（App of Apps 传给每个应用的 `alpaca.target`，默认 `mock`，与 `k8sNative` 一样是运维开关，不放进主仓库的 `values-<env>.yaml`）；不经 Argo CD 时 `deploy/k3d/install-apps.sh --alpaca-target mock|paper`。
- 保护：
  - `paper` 时 `install-apps.sh` 和 `bootstrap-argocd.sh` 要求 `.env.local` 里有 `ALPACA_KEY_ID` / `ALPACA_SECRET_KEY`（经 `infra-secrets` 写入 Vault）；
  - `install-apps.sh` 拒绝改变已安装工作负载的目标（没有标签的按 `mock` 算）：一个集群的账本（PLATFORM 期初余额、对账）和订单（`UNKNOWN` 恢复会按 `client_order_id` 查询，404 就重新提交）属于它连过的账户，切换目标要删掉集群重建。经 GitOps 切换时没有这个检查，文档要求同样只在新建的集群上切换；
  - 同一时间只有一个环境用 `paper`：无法跨环境自动检查，靠文档的步骤（先停另一个环境）和 market-data 日志中的 `406 connection limit exceeded`。
- NetworkPolicy 不用改：order、market-data、ledger 在 P9-T11 已放行外网 HTTPS。live 地址仍由 starter 的 `AlpacaLiveGuard` 在启动时拒绝。
- `deploy/helm/check-charts.sh` 在"全部打开"那次渲染里用 `paper`（环境文件那次是 `mock`），App of Apps 渲染时 `alpacaTarget=paper`。

**验证：**
- 渲染：`mock` 与改动前相比 Pod 模板只差一行 YAML 注释（提交后现有集群不会滚动，只多一个标签）；`paper` 只有 `ALPACA_TARGET=paper`；`alpaca.target=live` 渲染失败；`check-charts.sh --env local|ec2` 全部有效。
- `install-apps.sh` 的目标检查在本机运行中的集群上执行：目标 `mock` 通过；`paper` 对 market-data、order、ledger 都拒绝（它们按 mock 运行）。
- （用户提交、推送并决定后）在**新建的**集群上以 `paper` 部署一次，确认没有其他环境连着模拟盘：market-data 收到行情、PLATFORM 从真实模拟盘初始化，下一笔最小市价单并收到成交回报，之后切回 `mock` 时删除集群重建。这一步会连真实模拟盘，只在用户明确要求时执行。

**实现记录（2026-12-13）：** 按上面的要点完成。主仓库 `deploy/gitops/`（`apps/templates/apps.yaml`、`envs/*.yaml`、`README.md`）已改，**GitOps 仓库要由用户同步同样的修改**（以 GitOps 仓库为准）；GitOps 仓库没有 `alpacaTarget` 时按 `mock` 处理，所以两边先后提交都安全。

**真实模拟盘验证记录（2026-12-13，用户要求，"连真实模拟盘"）：** 在开发机（Linux arm64，不是用户的 Mac；用户确认当时没有其他环境连着模拟盘）上重建集群：`delete-cluster.sh --yes` → `create-cluster.sh` → `install-infra.sh`；这台机器的集群不经 Argo CD，入口按 GitOps 的值手动装（cert-manager v1.21.3、Envoy Gateway 1.10.1 + 它的 CRD 用 `helm template | kubectl apply --server-side`、`deploy/helm/ingress`，后者要求命名空间 `ct-app`、`argocd`、`ct-obs` 已存在，所以放在应用之后并先建空的 `argocd` / `ct-obs`）；`install-apps.sh --alpaca-target paper --tag 3e4da70…`（CI 镜像）。KEDA、Argo Rollouts、可观测性没装（order 因此渲染成 Deployment）。
- `kubectl -n ct-app get deploy -L crypto-trading/alpaca-target`：market-data、order、ledger 为 `paper`，其余为空；三者的环境变量只有 `ALPACA_TARGET`，没有地址变量。
- market-data：`Alpaca market-data stream started (wss://stream.data.alpaca.markets/v1beta3/crypto/us)` → `connected`，订阅 5 个默认交易对；资产同步 36 个 USD 交易对；`/api/market/BTC-USD/snapshot` 返回真实订单簿（买一约 48565.8）；日志中 `connection limit` 0 次。
- ledger：`PLATFORM initialized from Alpaca account … {USD=99999.57}`（真实模拟盘账户的现金）。
- order：`Alpaca trade-updates stream started (wss://paper-api.alpaca.markets/stream)` → `connected`。
- 下单：开发用户 `alice` 经入口登录（client `web`，授权码 + PKCE），`GET /api/me` 开户 1000 USD；`POST /api/orders` BTC/USD 市价买入 `notional` 11 → `FUNDS_FROZEN` → Alpaca 受理（`PENDING_NEW`）→ 成交回报 `fill APPLIED`，订单 `FILLED`，`filledQty` 0.000222009；余额 BTC 0.000221453（扣 0.25% 手续费）、USD 989.21（多冻结的部分已解冻）。
- 验证后这台机器上的集群仍连着模拟盘；切回 `mock` 要删除集群重建（第 6 节）。

**Checklist：**
- [x] 库 Chart 的 `alpaca` 平台组按 `alpaca.target` 渲染，非法值失败
- [x] GitOps `alpacaTarget` 与 `install-apps.sh --alpaca-target`，缺 Key、改变已安装目标时拒绝
- [x] 文档：`docs/operations/ec2.md` 第 6 节、design.md 10.6、README、CLAUDE.md
- [x] 新建集群上以 `paper` 完成一次真实模拟盘连接验证（2026-12-13，见上面的真实模拟盘验证记录）

---

## P9 阶段验收

- [x] 全部组件在 k3d 中运行，Argo CD 同步
- [x] HTTPS 访问前端完成全流程
- [x] 场景 10、12 在 k3d 中通过（P9-T09）
- [x] 金丝雀、网络隔离、mTLS、混沌实验、零停机验证完成（P9-T10–T12）
- [x] 备用 EC2 脚本与文档完成（P9-T13；实际启用由用户决定）
- [x] k3d 环境可以按开关连真实模拟盘（P9-T14，2026-12-13 在新建集群上实测）

**阶段验收说明（2026-12-13，开发机 Linux arm64，alpaca-mock）：** 用户决定：删除 P9-T14 连真实模拟盘的集群，按 GitOps `local` 环境重建为 mock 后复验；场景 10、12，金丝雀，网络隔离与 mTLS，混沌实验，零停机沿用 P9-T09–T12 的记录，不重跑长时间压测。
- **测试**：`./gradlew build integrationTest --continue` 通过：单元测试 1060 个、集成测试 320 个、契约测试 52 个（按 `build/test-results` 统计），全部通过，没有跳过。
- **重建与同步**：`deploy/k3d/delete-cluster.sh --yes`，然后 `create-cluster.sh`，再 `bootstrap-argocd.sh --env local`（GitOps `envs/local.yaml`：`revision` 为 `3e4da70`，与本地 main 只差 P9-T14 的文档提交；`alpacaTarget: mock`）。约 11 分钟后（07:33–07:44 UTC），根 Application 和 28 个子 Application 全部 `Synced` / `Healthy`，53 个 Pod 全部 Running。其中 Argo CD application-controller、kafka-exporter、keda-operator 在启动时各重启过一次，之后稳定。
  - 10 个应用都用 GHCR 镜像 `:3e4da70…`；
  - market-data、order、ledger 的标签 `crypto-trading/alpaca-target=mock`；
  - order 是 Rollout，8 个服务都有 ScaledObject；
  - `ct-app` 有 12 条 NetworkPolicy，9 个 Certificate（含 `internal-ca`）都已 Ready。
- **HTTPS 全流程**：`E2E_BASE_URL=https://localhost:8443 pnpm -C web e2e` 第一次 5 / 6 通过，单独重跑后 6 / 6 通过：
  - 通过的场景：管理员改配置并在审计页查到、账户重置、定投、均线 / 网格、市价买入成交与撤限价单。
  - smoke 第一次失败：首页 BTC/USD 价格 10 秒内一直是"—"。原因是全新环境冷启动：alpaca-mock 的默认回放文件开始约 72 秒后才有第一笔 BTC/USD 成交（文件第 1623 行），而行情流 07:44:00 才连上，`md:last` 只在有成交时写入；smoke 在这之前检查价格。约 1 分钟后单独重跑 smoke，通过（1.9 秒）。部署本身没有问题，交易场景按订单簿报价成交，不受影响。
- **沿用的记录**：
  - 场景 10、12 和缩容：P9-T09 第 6 轮压测，61 万个请求、0 失败，订单与账本一致；
  - 金丝雀推进与回滚：P9-T10；
  - 默认拒绝、外网只限 3 个服务、mTLS 与证书热重载：P9-T11；
  - 4 个混沌实验和滚动升级零丢单：P9-T12，`docs/verification/chaos/README.md`。
- **验收中修复（用户同意）**：
  - 新建的 mock 环境刚就绪时，首页大约 1–2 分钟没有成交价：回放先对齐整分钟，最多等 1 分钟，之后约 72 秒才有第一笔 BTC/USD 成交。没有成交价时首页显示"—"、网格不布格，这是正确行为，问题出在 E2E 的等待时间不够。
  - `web/e2e/support.ts` 新增 `FIRST_TRADE_TIMEOUT`（150 秒）。smoke 的首页价格、网格场景的信号数用它作等待上限，两个测试的总超时也相应加长；热环境里价格已经有了，不会多等。
  - 复验：删掉集群重建，07:57:53 全部就绪后立刻跑完整 E2E，6 / 6 通过。smoke 用了 19.6 秒，比修复前多等了约 17 秒才拿到第一笔成交价，按原来 10 秒的上限会失败。
