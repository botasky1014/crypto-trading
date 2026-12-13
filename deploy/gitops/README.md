# crypto-trading-gitops

GitOps 仓库（P9-T05，design.md 10.3）：Argo CD 用 App of Apps 从这里同步 k3d 集群。Chart 本身在主仓库
[botasky1014/crypto-trading](https://github.com/botasky1014/crypto-trading)（`deploy/helm/`），这里只决定**部署哪个提交、按哪个环境、有哪些覆盖**。

> 这份内容最初放在主仓库的 `deploy/gitops/`，用来创建本仓库；创建之后以本仓库为准，主仓库那份只作初始内容和 CI 脚本（`update-revision.sh`）的来源。

## 结构

| 路径 | 内容 |
| --- | --- |
| `bootstrap/root-<env>.yaml` | 根 Application（`argocd` 命名空间，名称 `root`），由主仓库的 `deploy/k3d/bootstrap-argocd.sh --env <env>` 应用一次 |
| `apps/` | App of Apps 的 Helm Chart：生成 Operator（CloudNativePG、Strimzi；入口的 Envoy Gateway、cert-manager；KEDA，P9-T09；Argo Rollouts，P9-T10）、`ct-app` 的默认拒绝和内部 CA（`deploy/helm/app-namespace`，P9-T11，wave -1）、中间件（`deploy/helm/infra`）、可观测性（`deploy/helm/observability`，它再生成各官方 Chart 的 Application，P9-T07）和每个应用（`deploy/helm/apps/<名称>`）的 Application |
| `envs/<env>.yaml` | 环境的值：`revision`（主仓库的提交，Chart 和镜像标签都用它）、`postgresTag`、`optionalApps`、`k8sNative`（P9-T08 对照实验的开关，默认 `false`）、`services`（按应用覆盖主仓库 `deploy/helm/values-<env>.yaml` 的值） |

同步顺序（sync wave）：Operator（-2）→ 中间件、可观测性、KEDA（-1；KEDA 的 ServiceMonitor 要等 kube-prometheus-stack 的 CRD，Application 带 `SkipDryRunOnMissingResource`）→ 应用（0）→ 入口（1）。全部子 Application 自动同步、`prune` + `selfHeal`：在集群里手动改的东西会被还原。

## 谁改什么

- **CI**（主仓库 `ci.yml` 的 `gitops` 作业）：main 分支构建通过、镜像推送到 GHCR 后，把各环境的 `revision` 改成该提交（不会用旧提交覆盖新提交）；`deploy/postgres/VERSION` 变化时同时改 `postgresTag`（换镜像会让 CloudNativePG 重启 PostgreSQL，所以只在版本变化时换）。用的是本仓库的部署密钥（写权限）。
- **人**：副本数等覆盖写在 `envs/<env>.yaml` 的 `services` 下，例如

  ```yaml
  services:
    order:
      autoscaling: {minReplicas: 2}
  ```

  提交到 main 后 Argo CD 在 1 分钟内同步。要回滚就把 `revision` 改回旧提交。
- **对照实验**（P9-T08）：`envs/<env>.yaml` 设 `k8sNative: true` 后，多一个 Application `k8s-native-config`（wave -1，主仓库 `deploy/helm/k8s-native` 的 ConfigMap），各应用 Chart 带 `k8sNative.enabled=true`：8 个服务改用 ConfigMap、Kubernetes Service 和（market-data）Lease。实验后改回 `false`，`prune` 会删掉 ConfigMap 和 RBAC 对象。对比见主仓库 `docs/experiments/k8s-native.md`。
- **Alpaca**（P9-T14）：`envs/<env>.yaml` 的 `alpacaTarget` 是 `mock`（默认，集群里的 alpaca-mock）或 `paper`（真实模拟盘），传给 market-data、order、ledger。**同一时间只能有一个环境用 `paper`**，而且只在新建的集群上切换（账本和订单属于它连过的账户）；步骤见主仓库 `docs/operations/ec2.md` 第 6 节。
- **密钥不在这里**：由主仓库的 `deploy/k3d/bootstrap-argocd.sh` 从 `.env.local` 写成集群 Secret；改了密钥重新执行它。

## 校验

在主仓库执行 `deploy/helm/check-charts.sh`（会一起渲染并校验 `deploy/gitops/apps`）；改本仓库的 Chart 时同步改主仓库那份。
