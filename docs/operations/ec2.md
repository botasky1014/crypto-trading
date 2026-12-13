# 备用 EC2 环境（P9-T13）

design.md 10.6：本地 16GB 机器不够时，在一台 EC2 上用**与本地完全相同**的 k3d 方式运行全部组件。和本地 k3d 的区别只有环境配置 `deploy/helm/values-ec2.yaml`（副本取设计值、扩缩容阈值取设计值、Tempo 打开、保留期更长）和 GitOps 仓库的 `envs/ec2.yaml`。

> **默认只连 alpaca-mock。** 平台只有一个 Alpaca 账户和一个 Key：同一个 Key 只能有一条行情连接（假设 A1），成交回报由 order 的 Leader 独占（A2）。**同一时间只能有一个环境连接真实 Alpaca 模拟盘**，切换前先停掉原环境的 market-data 和 order，见第 6 节。

仓库只提供脚本和文档；是否启用、何时启用由用户决定。实例由用户在 AWS 控制台手动创建（不用 Terraform 等工具，design.md 10.6）。

| 文件 | 作用 |
| --- | --- |
| `deploy/ec2/bootstrap.sh` | 在新实例上安装 Docker、k3d、kubectl、Helm（以及 git、jq、JDK 等），调整 inotify 上限，克隆仓库，生成 `.env.local` |
| `scripts/ec2-tunnel.sh` | 在自己的电脑上执行：SSH 端口转发 8443（入口）和 8849（Nacos 控制台） |
| GitOps 仓库 `envs/<env>.yaml` 的 `alpacaTarget` | 这个环境连 alpaca-mock（默认）还是真实模拟盘（P9-T14，第 6 节） |
| `deploy/helm/values-ec2.yaml` | EC2 的环境值：设计副本、设计阈值、PostgreSQL 连接数和卷、可观测性保留期与限额 |
| GitOps 仓库 `envs/ec2.yaml` | Argo CD 部署哪个提交（CI 自动更新，与 `local` 相同）和按应用的覆盖 |

---

## 1. 创建实例（AWS 控制台，手动）

| 项 | 要求 |
| --- | --- |
| 规格 | **16 vCPU / 64 GiB**（用户决定，2026-12-13）。推荐 `m7g.4xlarge`（Graviton，arm64，与 Apple 芯片 Mac 同架构）；x86 可选 `m7i.4xlarge` / `m6i.4xlarge`。全部镜像（服务、web、PostgreSQL、中间件、可观测性）都有 `linux/arm64` 和 `linux/amd64` |
| AMI | **Ubuntu Server 24.04 LTS**（登录用户 `ubuntu`）；也支持 Amazon Linux 2023（登录用户 `ec2-user`）。`bootstrap.sh` 只支持这两种 |
| 磁盘 | 根卷 **gp3 200 GiB**。估算：k3s 节点里的镜像约 15–20 GiB（每个 main 提交都换一批镜像，旧镜像要等磁盘用到 85% 才被 kubelet 回收；本地这台 Linux 主机上实测 17 GiB），持久卷按 `values-ec2.yaml` 合计约 100 GiB（PostgreSQL、Kafka、Prometheus、Loki、Tempo 各 20 GiB，按实际用量占用），加上 Docker、Gradle 缓存和仓库约 10 GiB |
| 网络 | 默认 VPC 的公有子网，自动分配公有 IP（停止再启动后 IP 会变；需要固定地址时绑一个弹性 IP） |
| 安全组 | **入站只有一条：TCP 22，来源"我的 IP"（`x.x.x.x/32`）**。不开放 443、8443 等任何其他端口：前端、Grafana、Keycloak、Argo CD、Nacos 全部经 SSH 转发访问（design.md 10.6）。出站保持默认（拉镜像、GitHub、Alpaca） |
| 密钥对 | 新建一个 ED25519 密钥对，私钥（`.pem`）只放在自己的电脑上，`chmod 600` |
| 元数据 | IMDSv2 必需（控制台默认） |

k3d 集群只监听 EC2 本机的 `127.0.0.1`（API Server 6550、入口 8443，`deploy/k3d/cluster.yaml`），即使安全组误开了端口，外部也连不上集群。

自己的 IP 变了（换网络）时，在安全组里改入站规则的来源，不要改成 `0.0.0.0/0`。

## 2. 初始化

用 SSH 登录（Amazon Linux 把 `ubuntu` 换成 `ec2-user`）：

```bash
ssh -i ~/.ssh/crypto-trading-ec2.pem ubuntu@<EC2 地址>
```

在 EC2 上下载并执行初始化脚本（仓库是公开的；脚本可以重复执行，已有的保留，版本不对的工具换成固定版本）：

```bash
curl -fsSLO https://raw.githubusercontent.com/botasky1014/crypto-trading/main/deploy/ec2/bootstrap.sh && bash bootstrap.sh
```

它做的事：

- 安装 Docker（发行版自带的 `docker.io` / `docker`，启动并设为开机自启，把当前用户加进 `docker` 组）、git、jq、curl、openssl、`shasum`，以及 JDK 21（只用来启动 Gradle Wrapper 跑压测，Gradle 守护进程自己下载 Temurin 25）；
- 安装固定版本的 k3d v5.9.0、kubectl v1.37.4、Helm v4.3.3（与本机一致，下载后校验 SHA-256；版本在脚本开头）；
- 把 inotify 上限调到 512 个实例 / 524288 个 watch（`/etc/sysctl.d/90-crypto-trading-k3d.conf`）：所有 Pod 都跑在同一个内核上，发行版默认的 128 个实例在设计副本下不够；
- 克隆仓库到 `~/crypto-trading`（`--dir` 可改；已有则快进到 `origin/main`）；
- `scripts/dev.sh env` 生成 EC2 自己的 `.env.local`（随机值）。**不要把本机的 `.env.local` 复制过去**：两个环境各一套密钥。`ALPACA_KEY_ID` / `ALPACA_SECRET_KEY` **不能留空**：即使只连 alpaca-mock，market-data、order、ledger 启动时也要从 Vault 读到 Key（`AlpacaLiveGuard` 发现为空就拒绝启动，`vault-init.sh` 对空值不写 Vault）。mock 不检查 Key 的值，只连 mock 时填一对任意的非空值即可；要让这个环境连真实模拟盘时才填真实的 Key（见第 6 节）。GHCR 镜像是公开的，`GHCR_*` 也可以留空。

脚本结束后**退出 SSH 再登录一次**（`docker` 组生效），然后创建集群并交给 Argo CD：

```bash
cd ~/crypto-trading && deploy/k3d/create-cluster.sh
```

```bash
cd ~/crypto-trading && deploy/k3d/bootstrap-argocd.sh --env ec2
```

GitOps 仓库的 `envs/ec2.yaml` 和 `envs/local.yaml` 一样由 CI 在每次 main 构建后更新 `revision`，所以 EC2 上部署的总是 main 的最新提交，镜像从 GHCR 拉取（本机不用构建）。首次同步要拉全部镜像、启动全部组件，完成前用下面的命令观察，全部 `Synced` / `Healthy` 即可：

```bash
kubectl -n argocd get applications
```

```bash
kubectl get pods -A
```

Linux 上的 Docker 没有虚拟机，k3s 节点直接看到 16 vCPU / 64 GiB，不需要像 Docker Desktop 那样调资源。

## 3. 从自己的电脑访问

先停掉本机的 k3d（它同样占用 8443），再建立隧道（前台运行，Ctrl-C 结束）：

```bash
k3d cluster stop crypto-trading
```

```bash
scripts/ec2-tunnel.sh --identity ~/.ssh/crypto-trading-ec2.pem <EC2 地址>
```

- Amazon Linux 加 `--user ec2-user`；也可以用环境变量 `EC2_HOST`、`EC2_USER`、`EC2_IDENTITY`，或者 `~/.ssh/config` 里的 Host 别名。
- 之后地址与本地完全相同：https://localhost:8443（前端）、`/auth`（Keycloak，管理控制台 `/auth/admin`）、`/argocd`、`/grafana`；Nacos 控制台 http://localhost:8849（隧道在 EC2 上运行 `kubectl port-forward`，Nacos 重启后自动重连；不需要时加 `--no-nacos`）。
- 本地端口只监听 `127.0.0.1`。本地端口被占用时脚本直接报错。

**证书：** EC2 的集群有自己的自签名 CA（名字同样是 "crypto-trading local CA"，但不是同一个）。要消除浏览器警告，把它取到本机后按 README 的方法信任：

```bash
ssh -i ~/.ssh/crypto-trading-ec2.pem ubuntu@<EC2 地址> "kubectl -n cert-manager get secret crypto-trading-ca -o jsonpath='{.data.ca\.crt}'" | base64 -d > crypto-trading-ca-ec2.crt
```

**账号：** EC2 的 Keycloak 是另一套，开发账号 `admin` / `alice` 的密码在 EC2 的 `.env.local`（`KEYCLOAK_DEV_ADMIN_PASSWORD`、`KEYCLOAK_DEV_ALICE_PASSWORD`）。浏览器里本地环境的登录状态在 EC2 上无效（同一个来源，令牌却来自另一个 Keycloak），重新登录即可。Argo CD 的 `admin` 密码在 EC2 上执行 README 中的命令读取。

`kubectl`、`helm`、`deploy/k3d/*`、`deploy/chaos/*` 都在 EC2 上执行（SSH 登录后），不把 EC2 集群的 API Server 转发到本机，避免和本地集群的上下文 `k3d-crypto-trading` 混淆。

## 4. 日常操作

| 操作 | 做法 |
| --- | --- |
| 部署新版本 | 推送到 main，CI 推送镜像并更新 GitOps 仓库后 Argo CD 自动同步（与本地相同） |
| 改副本范围等 | GitOps 仓库 `envs/ec2.yaml` 的 `services`（覆盖 `values-ec2.yaml`）；环境的默认值改主仓库 `deploy/helm/values-ec2.yaml` |
| 改了 EC2 的 `.env.local` | 再执行一次 `deploy/k3d/bootstrap-argocd.sh --env ec2` |
| 更新仓库 / 工具 | 再执行一次 `bash ~/crypto-trading/deploy/ec2/bootstrap.sh`（仓库快进到 main，工具换成脚本里的版本） |
| 暂停（省钱） | 在控制台停止实例。按小时计费的是实例；EBS 卷和弹性 IP 停止后仍收费 |
| 恢复 | 启动实例：Docker 开机自启，k3d 的容器是 `unless-stopped`，集群自动恢复（Vault 是 dev 模式，Pod 的 `init` 容器会重新写入数据）；冷启动按本地经验要十几到三十分钟，看 `kubectl -n argocd get applications`。公有 IP 变了时改隧道命令的地址 |
| 停用 | EC2 上 `deploy/k3d/delete-cluster.sh`，然后在控制台终止实例，删除卷（终止时默认删除根卷）、弹性 IP、安全组和密钥对 |

## 5. 按设计副本验证扩缩容

P9-T13 的最后一项（用户启用 EC2 时做）：在 EC2 上按设计副本完成一次扩缩容验证（design.md 10.4、关键场景 10）。

- 副本范围是设计值（gateway 2–10、risk 2–8、audit-service 1–6、其余 2–6），扩容阈值是设计值（`values-ec2.yaml` 没有 `autoscalingThresholdFactor`）。确认：`kubectl -n ct-app get hpa`。
- 压测在 EC2 上执行（经 SSH 隧道从本机压测，瓶颈会在隧道上）：

  ```bash
  cd ~/crypto-trading && PERF_TRADERS=90 ./gradlew :perf:gatlingRun --simulation com.cryptotrading.perf.ScalingSimulation
  ```

  规模变量见 `docs/verification/perf/README.md`。注意两个上限：网关每个用户 20 次 / 秒，所以请求量随交易员人数增长；每个交易员开户占 PLATFORM 1000 USD，alpaca-mock 初始 10 万 USD，交易员数量不能超过 PLATFORM 剩余的可开户数（`GET /api/admin/platform`）。本地 60 个交易员约 780 请求 / 秒（P9-T09），对 gateway 的设计阈值（每副本 300 QPS）能扩到 3 个副本；要扩得更多需要更多用户，是否为此调大 alpaca-mock 的初始资金（`MOCK_ACCOUNT_INITIALCASH`，必须在 ledger 初始化 PLATFORM 之前设置）由用户决定。
- 在 Grafana 的 Autoscaling 大盘观察扩容和结束后的缩容；结果记到 `docs/verification/perf/`，内存记到 `docs/verification/memory.md`（`values-ec2.yaml` 里 PostgreSQL、Prometheus、Loki、Tempo 的限额是估算，首次使用时实测并修正）。

## 6. 单一 Alpaca 连接与环境切换

**规则：同一时间只能有一个环境连接真实 Alpaca 模拟盘，另一个环境必须使用 alpaca-mock。** 实测（`docs/verification/alpaca-findings.md`）：同一个 Key 的第二条行情连接被拒绝（`406 connection limit exceeded`，starter 一直退避重连），后启动的环境收不到行情；成交回报流 Alpaca 允许多条，两个环境的 order 会收到彼此订单的回报。两个环境共用一个账户下单，各自的账本都会与 Alpaca 账户对不上（对账告警）。

会连真实模拟盘的：

- k3d 环境（本地或 EC2）中 `alpacaTarget: paper` 的 market-data、order、ledger（P9-T14，下面的开关；默认 `mock`，连集群里的 alpaca-mock）；
- 本机以 `ALPACA_TARGET=paper` 运行的 `bootRun` / `scripts/e2e-stack.sh`；
- `scripts/alpaca-probe.sh --target=paper`。

查看 k3d 环境当前的目标（在该环境的机器上执行）：

```bash
kubectl -n ct-app get deploy,rollout -L crypto-trading/alpaca-target
```

### 6.1 开关（P9-T14）

| 部署方式 | 位置 |
| --- | --- |
| Argo CD（日常） | GitOps 仓库 `envs/<env>.yaml` 的 `alpacaTarget: mock`（默认）或 `paper`，提交到 main 后 Argo CD 同步，三个服务按新目标重启 |
| 不经 Argo CD | `deploy/k3d/install-apps.sh [--env local\|ec2] --alpaca-target paper` |

- `paper` 需要该环境 `.env.local` 里的 `ALPACA_KEY_ID` / `ALPACA_SECRET_KEY`（模拟盘的 Key，经 `infra-secrets` 写入集群里的 Vault）；`bootstrap-argocd.sh` 和 `install-apps.sh` 发现为空时拒绝执行。填了 Key 之后要再执行一次 `deploy/k3d/bootstrap-argocd.sh --env <env>`。
- **只在新建的集群上切换目标。** 集群的账本（PLATFORM 期初余额来自它第一次连的账户、对账）和订单（`UNKNOWN` 订单的恢复会按 `client_order_id` 到新账户查询，查不到就重新提交）都属于它连过的账户。`install-apps.sh` 会拒绝改变已安装服务的目标；经 GitOps 切换时没有这个检查，必须自己先 `deploy/k3d/delete-cluster.sh`、`create-cluster.sh`，再改 `alpacaTarget` 并 `bootstrap-argocd.sh`。切回 `mock` 也一样。
- live 地址无论如何都会被 starter 的 `AlpacaLiveGuard` 在启动时拒绝。

### 6.2 切换步骤

任何环境要改连真实模拟盘之前，按顺序：

1. **先停掉原环境的 market-data 和 order**（行情流、成交回报流的 Leader），以及 ledger 和 alpaca-probe：
   - 本机 `bootRun`：停止这几个服务的进程；`scripts/e2e-stack.sh down`；
   - k3d（本地或 EC2）中 `alpacaTarget: paper` 的环境：`k3d cluster stop crypto-trading`（Argo CD 会还原对单个 Deployment 的修改，所以停整个集群），不再用它时把 GitOps 的 `alpacaTarget` 改回 `mock`，并在下次启动前重建集群。
2. 确认原环境里没有它们的进程或 Pod 还在运行（`scripts/e2e-stack.sh status`、`k3d cluster list`、上面的 `kubectl ... -L crypto-trading/alpaca-target`）。
3. 再启动新环境中连真实模拟盘的服务（k3d：新建集群 → GitOps `alpacaTarget: paper` → `bootstrap-argocd.sh`）。启动后看 market-data 的日志：出现 `406 connection limit exceeded` 说明还有别的行情连接，立即停掉新环境并回到第 1 步（成交回报流没有这个信号，所以第 2 步必须确认）。

注意 GitOps 的 `envs/local.yaml` 和 `envs/ec2.yaml` 是两个独立的开关：**两个都设成 `paper` 就是两个环境同时连真实模拟盘**，改之前先看另一个文件。EC2 和本地 k3d 同时运行、都连各自的 alpaca-mock 是允许的（但 8443 只能转发一个，见第 3 节）。
