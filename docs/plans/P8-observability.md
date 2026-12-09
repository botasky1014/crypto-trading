# P8 可观测性完整

**目标：** 补齐链路追踪、集中日志、全部业务指标、9 个 Grafana 大盘和告警，做到"从告警追到链路，再追到日志"。

**前置条件：** P7 完成。

**阶段结束时能看到：**
- 下一笔单后，在 Grafana 中打开一条 Trace，看到"信号 → 风控 → 冻结 → 下单 → 回报 → 入账"的完整调用链，并能跳到对应日志；
- design.md 9.1 的 9 个大盘全部存在并有数据（"服务器 / 集群"与"弹性伸缩"大盘在 P9 才有完整数据）；
- 人为制造故障（例如停止 order）后，对应告警触发。

**需要的 Compose profile：** `core`、`mq`、`obs`、`mock`

---

## P8-T01 补齐可观测性组件

**实现要点：**
- Compose `obs` 增加 Loki、Tempo、Alloy、OTel Collector（均单实例、本地存储、短保留期，内存按 design.md 10.1）。
- Grafana 数据源关联：Prometheus Exemplar → Tempo；Tempo → Loki（按 traceId 查日志）；Loki → Tempo（日志中的 traceId 可点击）。
- 更新 `docs/verification/memory.md`；如总内存接近上限，记录哪些组件可按需关闭。

**实现记录（2026-12-10）：**
- 配置文件：`deploy/compose/otel-collector/config.yml`、`tempo/tempo.yml`、`loki/loki.yml`、`alloy/config.alloy`；Grafana 数据源 `deploy/grafana/provisioning/datasources/{prometheus,tempo,loki}.yml`。版本与兼容性要点见 `docs/verification/compatibility.md` P8-T01。
- Collector（contrib 0.166.0）：OTLP 4317 / 4318 发布到宿主机，只有 traces 管道（`memory_limiter` → `batch` → Tempo），尾部采样在 P8-T02 加。
- Tempo 3.1.1 单进程（`-target=all`），保留 24 小时，没开 metrics generator；Loki 3.7.11 保留 48 小时；Alloy 1.22.0 采集仓库根目录 `logs/*.json`（已加入 `.gitignore`，`dev.sh up obs` 会先创建），文件名即 `service_name` 标签，`trace_id` 作为结构化元数据。Keycloak 容器日志在 P8-T03 加。
- 关联：Prometheus `exemplarTraceIdDestinations`（标签 `trace_id` → Tempo，Prometheus 加 `--enable-feature=exemplar-storage`）；Tempo `tracesToLogsV2`（`service.name` → `service_name`，按 traceId 过滤）；Loki 派生字段（结构化元数据 `trace_id` → Tempo）。
- Loki、Collector 镜像没有 shell，健康检查用一次性容器 `obs-healthcheck-tools` 放进数据卷的静态 busybox；Tempo 用自带的 `-health`；Alloy 用 bash `/dev/tcp`。
- Prometheus 新增抓取任务 `observability`（四个组件的自身指标，Compose 网络内地址）。

**验证结果（2026-12-10）：**
- `scripts/dev.sh up obs`：`otel-collector`、`tempo`、`loki`、`alloy` 均为 `healthy`；Prometheus 的 `observability` 任务 4 个目标都是 `up`。
- 服务还没有链路和日志文件，用合成数据验证：经 OTLP/HTTP 向 Collector 发一条 `service.name=obs-check` 的 Trace，并向 `logs/obs-check.json` 写一行带相同 `trace.id` 的 ECS 日志。Tempo `GET /api/v2/traces/<id>` 查到该 span；Loki `{service_name="obs-check"} | trace_id="<id>"` 查到该行，结构化元数据带 `trace_id`。
- Grafana：三个数据源的健康检查都是 OK。Explore 中 Loki 日志行展开后有 `TraceID` 字段和 "View trace" 链接，点开在右侧打开 Tempo 中的该 Trace（Loki → Tempo）；在 Trace 上点 "Logs for this trace" 打开 Loki，查询为 `{service_name="obs-check"}` 加该 traceId 过滤，查到同一行（Tempo → Loki）。
- Prometheus → Tempo 的 Exemplar 链接只验证了配置（数据源 `exemplarTraceIdDestinations` 已生效、Prometheus 已开 Exemplar 存储）：服务在 P8-T02 才产生 Exemplar，到时按该任务的验证步骤从面板点 Exemplar 打开 Trace。
- 内存：可观测性 6 个组件 anon 合计 726 MiB（估算 1.3 GB），记录在 `docs/verification/memory.md` P8-T01，含可按需关闭的组件清单。

**Checklist：**
- [x] 四个组件 healthy
- [x] 数据源之间可互相跳转（Loki ↔ Tempo 已在 Explore 中点击验证；Exemplar → Tempo 待 P8-T02 有数据后点击验证）
- [x] 内存记录已更新

---

## P8-T02 链路追踪

**实现要点：**
- `common-observability`：Micrometer Tracing + OpenTelemetry，OTLP 发到 Collector；HTTP、gRPC、Kafka（生产与消费的 Observation）、JDBC 都产生 span；Outbox 投递时还原原始 trace 上下文。
- Collector 尾部采样：错误与慢请求（> 1 秒）全部保留，其余 10%（本地开发可临时调为 100%）。
- 指标开启 Exemplar。

**验证：** 在浏览器下单 → Grafana"交易"大盘的下单延迟面板点 Exemplar → 打开 Trace，看到跨 gateway、order、risk、ledger、Kafka、Alpaca（mock）的 span。

**Checklist：**
- [ ] 经过 Kafka 与 Outbox 后链路不断
- [ ] gRPC span 存在
- [ ] 采样策略生效

---

## P8-T03 集中日志

**实现要点：**
- 本地开发时服务在 IDE 中运行，标准输出无法被 Alloy 采集，因此：服务在 `dev` profile 下额外把 ECS JSON 日志写到 `./logs/<服务名>.json`，Alloy 采集该目录；k3d 阶段改为采集 Pod 标准输出（P9 配置）。
- 日志字段：`trace.id`、`span.id`、`service.name`、`user.id`、`order.id`（有则带）。
- Keycloak 开启用户事件与管理事件日志（jboss-logging 监听器），Alloy 采集 Keycloak 容器日志进 Loki。
- 敏感信息检查：日志中不出现令牌、密钥（加一个测试扫描日志样本）。

**验证：** Grafana Explore 中按 traceId 查到该请求在各服务的日志；查到 Keycloak 的登录事件。

**Checklist：**
- [ ] 日志与 Trace 互相跳转
- [ ] Keycloak 事件可查
- [ ] 敏感信息扫描测试通过

---

## P8-T04 业务指标补齐

**实现要点：**
- 在 `common-observability` 中集中定义 design.md 9.3 的全部指标名与标签（`TradeMetrics`、`LedgerMetrics`、`MarketMetrics`、`AuditMetrics` 等门面），各服务改为通过门面上报。
- 测试：启动各服务后抓取 `/actuator/prometheus`，断言 9.3 表中每个指标都存在、标签集合正确、没有 userId / orderId 等高基数标签。

**Checklist：**
- [ ] 9.3 表中指标全部存在
- [ ] 无高基数标签（测试）

---

## P8-T05 中间件指标

**实现要点：** Compose 增加子 profile `obs-extra`：Kafka、PostgreSQL、Redis 的 exporter；Nacos 与 Keycloak 自带的指标端点加入 Prometheus 目标文件。内存紧张时可不启动 `obs-extra`。

**Checklist：**
- [ ] 中间件指标在 Prometheus 中可见

---

## P8-T06 全部大盘

**实现要点：** 按 design.md 9.1 完成 9 个大盘（总览、交易、平台资金、行情、服务实例、弹性伸缩、服务器 / 集群、中间件、审计），全部以 JSON 文件提交；所有大盘用 `application` 变量过滤服务，不写死服务名。审计大盘加入 Keycloak 注册与登录失败趋势（Loki 查询）。"弹性伸缩"和"服务器 / 集群"大盘的面板先建好，数据在 P9 出现。

**验证：** 逐个打开大盘截图存档到 `docs/verification/dashboards/`。

**Checklist：**
- [ ] 9 个大盘齐全
- [ ] 没有写死服务名
- [ ] 截图已存档

---

## P8-T07 新服务自动接入（关键场景 11）

**实现要点：** 在 `tools/observability-probe` 建一个只依赖 `common-observability` 的空服务；把它加入 Prometheus 目标文件并启动；脚本 `scripts/check-observability.sh` 验证：Prometheus 中 `up{application="observability-probe"} == 1`，"服务实例"大盘的服务变量中出现它，Tempo 中有它的 span，Loki 中有它的日志。

**Checklist：**
- [ ] 场景 11 脚本通过
- [ ] k3d 阶段的自动发现方式已在 P9 计划中对应

---

## P8-T08 告警

**实现要点：**
- **开始前询问用户告警通知发到哪里**（design.md 未规定，例如只在 Grafana 中查看、邮件、Slack 或其他）；按用户的选择配置联系点。
- 按 design.md 9.4 用文件定义全部告警规则（Grafana Alerting provisioning）。
- 逐条演练：停止 market-data（行情中断）、mock 注入下单超时（订单卡住）、篡改审计记录（审计链断裂）、把 PLATFORM 余额调低（资金池不足）等，确认告警触发与恢复。

**Checklist：**
- [ ] 通知渠道已由用户决定
- [ ] 每条告警都演练过并记录结果

---

## P8-T09 诊断工具文档

**实现要点：** `docs/operations/diagnostics.md`：Arthas 的常用命令（`watch`、`trace`、`thread`）与在本地 / k3d Pod 中的使用方法；JFR 录制与分析虚拟线程 pinning 的方法；以"订单卡在 SUBMITTING"为例演示一次排查。

**Checklist：**
- [ ] 文档中的示例实际执行过

---

## P8-T10 每日 E2E 工作流

**实现要点：** `.github/workflows/e2e.yml`：每日定时 + 手动触发；在 GitHub 运行器上用 Compose 启动全部中间件、mock 与服务，运行 Playwright 全部用例；失败时上传截图、录像和服务日志。

**Checklist：**
- [ ] 工作流文件通过 `actionlint`
- [ ] 用户推送后手动触发一次并通过（由用户确认）

---

## P8 阶段验收

- [ ] 一次下单能从指标追到 Trace 再追到日志
- [ ] 9 个大盘齐全
- [ ] 场景 11 通过
- [ ] 告警全部演练过
- [ ] 每日 E2E 工作流已提交
