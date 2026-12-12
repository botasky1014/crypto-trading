# 对照实验：Spring Cloud Kubernetes（P9-T08）

日期：2026-12-12。设计依据：design.md 5.2.2（"K8s 阶段增加对照实现：Spring Cloud Kubernetes Leader 选举（Lease 对象）"）、10.3。

默认部署**不变**：Nacos 做配置和服务发现，market-data / order 用 JDBC 锁选 Leader。实验在 Spring profile `k8s-native` 中换成 Kubernetes 自己的机制，同一套镜像，只靠环境开关切换。

## 1. 范围（用户决定，2026-12-12）

| 项目 | 默认（Nacos + JDBC） | `k8s-native` |
| --- | --- | --- |
| 配置 | Nacos `nacos:common.yaml` + `nacos:<服务>.yaml`（命名空间 `dev`），长轮询推送 | ConfigMap `common` + `<服务>`（内容与 `deploy/nacos/dev` 相同），`kubernetes:` 配置导入，Watch 事件触发刷新 |
| 服务发现 | Nacos 注册中心，`lb://<服务>` 由 Spring Cloud LoadBalancer 按实例列表选择 | Kubernetes Service（LoadBalancer `SERVICE` 模式：`lb://<服务>` 解析为 `http://<服务>.<命名空间>.svc.cluster.local:<http 端口>`），不注册 |
| market-data Leader | `JdbcLockRegistry` + `LockRegistryLeaderInitiator` | Lease 对象 `market-data-leader`（fabric8 `LeaderElector`） |
| order Leader | JDBC 锁 | 不变（仍是 JDBC 锁） |
| Fencing epoch | 数据库 `leader_epoch` | 不变：Lease 只负责选举，当选后照样从数据库取 epoch |
| account 业务配置管理（P6-T05） | 读写 Nacos，审计 `CONFIG_UPDATE` | **不可用**：`/api/admin/configs*` 返回 503 `CONFIG_SERVICE_UNAVAILABLE`（前端显示"暂时无法连接配置服务"） |
| 密钥 | Vault | 不变（Vault） |

切换方法：

- 本机直接装：`deploy/k3d/install-apps.sh --k8s-native`（先装 ConfigMap 的 Chart `deploy/helm/k8s-native`，应用 Chart 带 `--set k8sNative.enabled=true`）；不带参数再执行一次就切回默认，同时删掉实验的 ConfigMap。
- Argo CD：GitOps 仓库 `envs/<env>.yaml` 设 `k8sNative: true`（生成 Application `k8s-native-config`，wave -1，每个应用的 `valuesObject` 带 `k8sNative.enabled`），实验后改回 `false`。

## 2. 实现

| 位置 | 内容 |
| --- | --- |
| `libs/common-k8s-native` | 依赖 `spring-cloud-starter-kubernetes-fabric8-config`（Spring Cloud 2025.1.5 BOM 中的 Spring Cloud Kubernetes 5.0.5，fabric8 7.4.1）。`K8sNativeDefaults`（EnvironmentPostProcessor）：没有 profile 时设 `spring.main.cloud-platform=none`，Spring Cloud Kubernetes 的自动配置全部不生效；有 profile 时关闭 Nacos 配置和注册、LoadBalancer 用 `SERVICE` 模式、配置重载（事件 + `refresh`）。`K8sNativeClientAutoConfiguration`：见 4.1 |
| 8 个服务的 `application.yml` | Nacos 的导入移到 `on-profile: "!k8s-native"` 的文档；`on-profile: k8s-native` 的文档导入 `kubernetes:`，`sources` 为 `common` 和服务自己的 ConfigMap，`fail-fast: true`、`retry.enabled: false`（见 4.2）。market-data 另加 Lease 参数（10 秒 / 续约期限 8 秒 / 重试 2 秒，与 JDBC 锁的 10 秒 TTL 对齐）；account 加 `account.config-admin.enabled: false` |
| 依赖 | 调用别的服务的（gateway、account、order、risk、strategy）加 `spring-cloud-kubernetes-fabric8-loadbalancer`；market-data 加 `spring-cloud-kubernetes-fabric8-leader` |
| `libs/common-leader` | 当选 / 卸任的公共部分抽成 `LeaderTerms`（取 epoch、`LeaderState`、发 `LeaderGrantedEvent` / `LeaderRevokedEvent`），JDBC 的 `EpochCandidate` 和新的 `LeaseLeaderElection` 都用它。`spring.cloud.kubernetes.leader.election.enabled=true` 时用 Lease（监听 Spring Cloud Kubernetes 的 `StartLeadingEvent` / `StopLeadingEvent`），否则用 JDBC。Granted 监听器抛异常时 JDBC 会让出锁重新竞选，Lease 没有"放弃"的接口，所以结束任期并把存活状态设为 `BROKEN`，由 Kubernetes 重启 Pod |
| 库 Chart | `k8sNative.enabled`（环境开关）× `k8sNative.available`（应用 Chart 声明支持）同时为真时：Pod 用自己的 ServiceAccount（挂载令牌）、环境变量 `SPRING_PROFILES_INCLUDE=k8s-native`，另生成 ServiceAccount、Role（ConfigMap get/list/watch，Service get/list，Pod get，加上应用的 `k8sNative.rules`）、RoleBinding。market-data 的 `rules` 加 Lease get/create/update/patch |
| `deploy/helm/k8s-native` | 每个 Nacos Data ID 一个 ConfigMap（`files/` 下是指向 `deploy/nacos/dev` 和 k3d 版 `nacos-common.yaml` 的符号链接，内容和 Nacos 完全一致） |

alpaca-mock 和 web 不受影响。默认部署时 Pod 仍不挂载 ServiceAccount 令牌，也不生成 RBAC 对象。

## 3. 实测

环境：Linux aarch64 主机（16 CPU、30 GiB）上的 k3d 单节点集群，`ct-infra` 由 `install-infra.sh` 安装，入口（cert-manager、Envoy Gateway、`deploy/helm/ingress`）按 GitOps 仓库的版本手动安装，没有 Argo CD 和可观测性。两种模式用同一批本地镜像。

### 3.1 能否完整运行

| 检查 | 默认 | `k8s-native` |
| --- | --- | --- |
| 10 个应用就绪 | 是 | 是（来回切换各做过两次，切回默认后 E2E 6 / 6） |
| E2E（`E2E_BASE_URL=https://localhost:8443 pnpm -C web e2e`） | 6 / 6 通过 | 5 / 6 通过；失败的是 `admin.spec.ts`（改业务配置），因为该功能按决定不可用（503 `CONFIG_SERVICE_UNAVAILABLE`），其余注册登录、下单成交撤单、重置、三种策略全部通过 |
| 服务发现 | Nacos | Nacos 命名空间 `dev` 中注册的服务数为 0；gateway → 8 个服务、account → ledger / order / strategy、strategy → order / ledger / market-data、risk → ledger 都经 Kubernetes Service |
| 配置来源 | Nacos | ConfigMap（`Fabric8EventBasedConfigMapChangeDetector` 已启动） |
| Leader | JDBC 锁 | Lease `market-data-leader` 的持有者 = Leader Pod；`leader_epoch` 照常递增，消息头带 epoch |

### 3.2 配置变更生效时间

把 risk 的 `risk.max-orders-per-minute` 改 3 次（31 → 32 → 30），从写入配置到 risk 生效（Nacos：`Refresh keys changed`；ConfigMap：`Risk rule parameters applied`，两者都在同一次刷新内）：

| 方式 | 3 次结果 |
| --- | --- |
| Nacos 管理接口发布（`ops` 账号） | 1.57 / 0.19 / 0.17 秒 |
| 修改 ConfigMap | 0.26 / 0.23 / 0.24 秒 |

两者都是推送，都在 1 秒左右，没有实质差别。差别在"写入配置"之前的那一步，见第 4、5 节。

### 3.3 market-data Leader 切换耗时

market-data 2 个副本。"计划内"是删除 Leader 的 Pod（`preStop` 10 秒后正常关闭），从旧 Leader 记录 `No longer leader` 算起；"崩溃"是在节点上 `kill -9` Leader 的 JVM，从发出信号算起。都到另一个 Pod 记录 `Became leader` 为止。各 3 次：

| 场景 | JDBC 锁（TTL 10 s，心跳 1 s，重试 0.5 s） | Lease（10 s / 8 s / 2 s） |
| --- | --- | --- |
| 计划内 | 0.1 / 0.1 / 0.0 秒 | 2.5 / 3.1 / 3.3 秒（修复 4.1 之前：10.8 / 10.7 / 10.9 秒） |
| 崩溃 | 10.1 / 9.1 / 9.7 秒 | 9.9 / 10.5 / 10.4 秒（修复后再测：11.7 / 11.8 / 10.7 秒） |

- 崩溃时两者都由 TTL 决定，约 10 秒；Lease 的候选人每 2 秒（带最多 20% 的抖动）才看一次，平均多约 1 秒。把 Lease 的重试间隔调小可以追平，但每个副本对 API Server 的写请求也成比例增加。
- 计划内切换 JDBC 几乎是瞬时的：旧 Leader 解锁时删掉锁行，另一个实例下一次尝试就拿到。Lease 释放时把持有者清空，另一个候选人要等到下一次重试，所以是 0.5 秒（旧 Leader 结束任期到释放 Lease 之间）+ 最多 2.4 秒。
- 两种方式都保持"先结束旧任期、后产生新 Leader"，epoch 每次加 1，没有出现两个 Leader 同时发消息。

### 3.4 启动时间与内存

8 个服务同时重启，就绪 2 分钟后读日志的 `Started ... in` 和 Pod cgroup `memory.stat` 的 `anon`（各 1 次读数）：

| 服务 | 启动（默认 / k8s-native） | anon（默认 / k8s-native） |
| --- | --- | --- |
| gateway | 10.7 / 10.8 s | 281 / 282 MiB |
| account | 14.8 / 14.6 s | 366 / 379 MiB |
| market-data | 17.2 / 17.7 s | 456 / 469 MiB |
| order | 15.5 / 15.6 s | 369 / 375 MiB |
| risk | 11.7 / 11.8 s | 302 / 317 MiB |
| ledger | 15.7 / 15.6 s | 373 / 374 MiB |
| strategy | 15.4 / 15.6 s | 402 / 404 MiB |
| audit-service | 12.2 / 12.2 s | 329 / 340 MiB |

启动时间相同。k8s-native 每个服务多 1–15 MiB（fabric8 客户端、Vert.x、ConfigMap 的 Watch），合计约 60 MiB；但 k8s-native 下 Nacos 没人用了，如果真的换过去，`ct-infra` 里 Nacos 这一份（anon 约 0.66–0.71 GiB，见 `docs/verification/memory.md` P9-T03）可以省掉。

## 4. 实验中遇到的问题（Spring Cloud Kubernetes 5.0.5）

### 4.1 计划内切换要等 Lease 过期（已解决）

现象：删除 Leader 的 Pod 后，另一个 Pod 要约 10.8 秒才当选，Lease 一直没有被释放（观察 Lease 对象，持有者从未变成空）。

原因：用配置导入 `kubernetes:` 时，`Fabric8ConfigDataLocationResolver` 在准备环境时就创建 fabric8 客户端，注册成单例 `configKubernetesClient`，并在 `ContextClosedEvent` 时关闭它。`Fabric8AutoConfiguration` 的客户端是 `@ConditionalOnMissingBean`，于是 Leader 选举、配置 Watch、LoadBalancer 用的都是这一个。而 `ContextClosedEvent` 早于 Lifecycle 停止和 bean 销毁，Leader 选举在 `@PreDestroy` 里释放 Lease 时客户端已经关闭，失败也没有日志（fabric8 DEBUG 日志里只看到 `The client and associated httpclient ... have been closed`，比 `preDestroy called on the leader initiator` 早 0.8 秒）。

处理：`common-k8s-native` 的 `K8sNativeClientAutoConfiguration` 在存在 `configKubernetesClient` 时另建一个 `@Primary` 客户端，由容器按依赖顺序在使用它的 bean 之后关闭。修复后计划内切换从约 10.8 秒降到 2.5–3.3 秒。

### 4.2 打开 fail-fast 后配置不再自动刷新（已解决）

现象：改了 ConfigMap，服务没有任何反应。

原因：`fail-fast: true` 且 classpath 上有 spring-retry（经 Spring Cloud 依赖传递进来）时，解析器把 `Fabric8ConfigMapPropertySourceLocator` 包装成 `ConfigDataRetryableConfigMapPropertySourceLocator` 再注册；而 Watch 的 bean 是 `@ConditionalOnBean(Fabric8ConfigMapPropertySourceLocator.class)`，于是不创建。

处理：k8s-native 文档里设 `spring.cloud.kubernetes.config.retry.enabled: false`（保留 fail-fast：缺少 ConfigMap 时启动失败，Kubernetes 重启 Pod，起到重试的作用）。这个属性必须写在 `application.yml` 里：`K8sNativeDefaults` 在配置导入处理完之后才运行，解析器读不到它。

### 4.3 Lease 续约用 PATCH（已解决）

第一次部署只授予了 Lease 的 get/create/update，fabric8 续约发的是 PATCH，每次续约都 403，Leader 每 10 秒失去一次又重新当选（epoch 连涨）。Role 加上 `patch` 后稳定。

### 4.4 切回默认时 Pod 建不出来（已解决）

关掉实验后，7 个服务的新 ReplicaSet 报 `FailedCreate`（引用的 ServiceAccount 已被 Helm 删掉），旧的 k8s-native Pod 还在运行。原因是应用删除 `serviceAccountName` 时，API Server 从已废弃的 `serviceAccount` 字段把它补回来。库 Chart 在默认模式下显式写 `serviceAccountName: default` 后，切换来回都正常。

### 4.5 其他注意点

- 刷新路径不同：Nacos 经 `RefreshEvent`（日志 `Refresh keys changed`），Spring Cloud Kubernetes 的 `refresh` 策略直接调 `ContextRefresher.refresh()`（日志 `Detected change in config maps/secrets`）。两者都会发 `EnvironmentChangeEvent`，所以依赖它的代码（risk 的 `RiskConfigChangeListener`、可变的 `@ConfigurationProperties`）不用改；只监听 `RefreshEvent` 的代码在 k8s-native 下收不到。
- Leader 选举要等 Pod 就绪（`waitForPodReady`）后才开始竞选，这和 JDBC 不同：Leader 故障切换前后，新 Pod 先就绪才能当选；只剩一个实例且就绪探针失败时，就没有 Leader。
- 在 Kubernetes 外（`bootRun`、测试、Compose）`spring.main.cloud-platform=none`，所有 Spring Cloud Kubernetes 自动配置都不生效，探针和 `X-Forwarded-*` 仍由 common-observability / common-web 显式打开。

## 5. 对比

### 5.1 配置

| 方面 | Nacos | ConfigMap |
| --- | --- | --- |
| 修改入口 | Nacos 控制台、管理接口、account 的业务配置管理页面（带审计 `CONFIG_UPDATE`、`md5` 乐观锁、白名单） | 改 Git（`deploy/nacos/dev/*.yaml`）→ CI 构建镜像、更新 GitOps 的 `revision` → Argo CD 同步。在集群里直接改会被 `selfHeal` 还原 |
| 从决定改到生效 | 发布后约 1 秒 | ConfigMap 写入后约 0.25 秒，但前面还有提交、CI 全部检查和镜像推送、Argo CD 同步，整条流水线是分钟级；临时调参（如风控阈值）不方便 |
| 审计 | 平台自己的审计日志（谁、原因、前后对比） | Git 历史 + Argo CD 同步记录；平台的审计日志里没有 |
| 权限 | Nacos 账号（`svc-dev` 只读、`config-admin` 白名单读写、`ops`） | Kubernetes RBAC；每个服务的 Role 能读命名空间里的**全部** ConfigMap（`list`/`watch` 不能按名称限制） |
| 一致性 | Compose 和 k3d 用同一批 Data ID | 内容同上（符号链接），但要多维护一个 Chart |
| 应用代码 | 不用改 | 不用改（同样触发 `EnvironmentChangeEvent`）；account 的配置管理接口没有对应物 |

### 5.2 服务发现

| 方面 | Nacos | Kubernetes Service |
| --- | --- | --- |
| 实例列表 | 客户端拿到每个实例，Spring Cloud LoadBalancer 每个请求轮询 | 只有 Service 的虚拟 IP，由 kube-proxy 按连接分配；连接复用时请求不一定均匀 |
| 健康判断 | Nacos 心跳（临时实例，约 15 秒标记不健康） | 就绪探针决定 EndpointSlice，和滚动发布、PDB 一致 |
| 额外组件 | Nacos（anon 约 0.7 GiB）+ 每个服务的注册和心跳 | 没有（DNS、Service 本来就有） |
| 集群外 | Compose / `bootRun` 照常用 | 不能用（只在 Kubernetes 里） |

### 5.3 Leader 选举

| 方面 | JDBC 锁 | Lease |
| --- | --- | --- |
| 崩溃接管 | 约 9–10 秒 | 约 10–12 秒 |
| 计划内切换 | 约 0.1 秒 | 约 2.5–3.3 秒（修复 4.1 之后） |
| 依赖 | 服务自己的 PostgreSQL（`INT_LOCK` 表） | API Server；每个副本每 2 秒一次读写请求，RBAC 要包括 Lease 的 patch |
| Fencing | 数据库序列 `leader_epoch` | 仍需要数据库（Lease 的 `leaseTransitions` 只在一个对象上计数，不能代替持久的、单调的 epoch；这里继续用 `leader_epoch`） |
| 观察 | 查 `INT_LOCK` 表、`leader_*` 指标 | `kubectl get lease`（持有者、续约时间、切换次数），更直观 |
| 集群外 | Compose 和测试照常用 | 不能用 |

### 5.4 运维复杂度

- k8s-native 去掉了一个中间件（Nacos）和它的账号、初始化 Job，服务的 Pod 也不再依赖 Nacos 的可用性启动；代价是每个服务多一套 ServiceAccount / Role / RoleBinding（共 24 个对象）、9 个 ConfigMap，以及服务对 API Server 的依赖（启动读配置、Watch、Lease）。
- 业务配置的修改从"运行时、带审计的平台功能"变成"走 Git 的部署变更"。对于 design.md 5.9.1 要求审计的风控阈值等，这意味着要么接受 Git 历史作为审计，要么另做一个写 ConfigMap 的管理接口（需要写权限，并且要关掉 Argo CD 对这些 ConfigMap 的 `selfHeal`）。
- 默认部署依赖的是"进程在哪里都一样"：同一份配置在 Compose、`bootRun`、测试和 k3d 中都能用。k8s-native 只在 Kubernetes 中成立，本地开发仍然需要 Nacos，等于两套。
- Spring Cloud Kubernetes 5.0.5 的两个问题（4.1、4.2）都是组合使用时才出现、没有日志的，排查要读源码；切换本身也有 Kubernetes 的坑（4.4）。

## 6. 结论

- `k8s-native` profile 可以完整运行：8 个服务的配置、服务发现、market-data 的 Leader 都换成 Kubernetes 的机制，除按决定不可用的业务配置管理外，E2E 全部通过。
- 性能上没有决定性差别：配置推送都在 1 秒内；崩溃接管都由 10 秒的 TTL 决定；只有计划内切换 JDBC 明显更快（0.1 秒对 2.5–3.3 秒）。
- 运维上各有代价：k8s-native 少一个中间件，但业务配置的运行时修改和审计没有了，本地开发仍要 Nacos。
- 因此保持现状：默认部署继续用 Nacos 和 JDBC 锁，`k8s-native` 作为对照实现保留在代码里（开关默认关闭）。本次实验用 `install-apps.sh --k8s-native` 在本机集群上进行，结束后已切回默认；GitOps 的 `k8sNative` 一直是 `false`。
