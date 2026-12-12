# 内存实测

本文件记录各阶段实测的内存占用，和 design.md 10.1 的估算对比（对应 design.md Q10）。数据来自 `scripts/dev.sh stats`（`docker stats --no-stream`），容器启动并稳定约 1 分钟后读取。

## P0-T04：Compose `core`（2026-11-23）

环境：Apple 芯片 Mac 16GB，Docker Desktop 29.9.3（内存 10GB），镜像均为 `linux/arm64`。

| 容器 | 镜像 | 主要配置 | 实测 | 容器上限 | design.md 10.1 估算 | 差异 |
| --- | --- | --- | --- | --- | --- | --- |
| postgres | `timescale/timescaledb:2.32.1-pg18` | `shared_buffers=128MB`，`max_connections=200` | 47 MiB | 512 MiB | 0.4 GB | 远低于估算（空库，没有连接） |
| redis | `redis:8.8.4-alpine` | `maxmemory 128mb`，`noeviction`，AOF | 10 MiB | 256 MiB | 0.15 GB | 远低于估算（空库） |
| nacos | `nacos/nacos-server:v3.3.0` | 堆 384MB，见下方说明 | 663 MiB | 1 GiB | 0.6 GB | **高约 10%** |
| vault | `hashicorp/vault:2.2.2` | dev 模式，内存存储 | 46 MiB | 256 MiB | 0.1 GB | 低于估算 |
| **合计** | | | **约 766 MiB** | | **约 1.25 GB** | 低于估算；计划目标"约 1.3GB 以内"满足 |

PostgreSQL 和 Redis 目前是空库，接入服务后会上涨，P0-T10 和后续阶段再复测。

### Nacos 的内存调优

Nacos 3.3 在一个 JVM 里同时运行服务端（8848）和控制台（8849），线程约 270 个。只设置堆 384MB 时，进程 RSS 稳定在约 **760 MiB**，几乎顶满当时 768 MiB 的容器上限。原因和处理：

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 非堆内存不受限 | 镜像启动脚本在单机模式下只设置堆参数；`JAVA_OPT_EXT` 被放在 `-jar` 之后，成了程序参数 | 改用 `JAVA_TOOL_OPTIONS`：`-XX:+UseSerialGC -XX:MaxMetaspaceSize=192m -XX:ReservedCodeCacheSize=64m -XX:MaxDirectMemorySize=64m -Xss512k` |
| glibc malloc 区域约 150 MiB | 线程多，每个线程可能分到一个 malloc arena | `MALLOC_ARENA_MAX=2` |
| 加载了 AI 注册中心模块 | 默认 `FUNCTION_MODE=all` | `FUNCTION_MODE=microservice`（只要注册与配置） |

调整后稳定在约 **663–691 MiB**，容器上限放宽到 1 GiB 留余量。比估算高约 10–15%，没有超过 P0-T10 停止条件的 30%。

## P0-T07：Compose `core` + `obs`（Prometheus、Grafana）+ hello（2026-11-24）

环境同上。`scripts/dev.sh up core obs`，hello 用 `bootRun` 在宿主机运行（`-Xmx256m -XX:+UseSerialGC`），发出 100 次 `/hello` 请求，Grafana 重建后稳定约 2 分钟读取。

**读数说明：** `docker stats` 的 MEM USAGE 包含容器内仍活跃的页缓存（读过的镜像文件、数据文件等）。这部分内存在不够时可以被内核回收，不会导致 OOM。所以本表同时列出 cgroup `memory.stat` 中的 `anon`（进程自己申请的内存），它才是真正的占用。P0-T04 的表只有 `docker stats` 读数。

| 组件 | `docker stats` | 其中 anon（实际占用） | 容器上限 | design.md 10.1 估算 | 说明 |
| --- | --- | --- | --- | --- | --- |
| postgres | 88 MiB | 14 MiB | 512 MiB | 0.4 GB | 空库 |
| redis | 32 MiB | 15 MiB | 256 MiB | 0.15 GB | 空库 |
| nacos | 819 MiB | 687 MiB | 1 GiB | 0.6 GB | 和 P0-T04 的 663–691 MiB 一致；多出的是页缓存 |
| vault | 193 MiB | 12 MiB | 256 MiB | 0.1 GB | 几乎全是页缓存（P0-T04 读到 46 MiB 是因为刚启动） |
| prometheus | 47 MiB | 54 MiB | 384 MiB | 可观测性合计 1.3 GB | 只有 hello 一个目标；保留 2 天 |
| grafana | 362 MiB | 353 MiB | 512 MiB | （同上） | 刚启动时约 240 MiB，打开大盘、执行查询后升到约 350 MiB |
| **容器合计** | **约 1.54 GiB** | **约 1.11 GiB** | | | |
| hello（宿主机进程） | — | RSS 112 MiB（JVM 已用堆 + 非堆 64 MiB） | 堆上限 256 MiB | 每个服务约 0.4 GB（8 个服务约 3.2 GB） | 低于估算 |

**和估算的差异：**
- **Grafana 13 比预想的重。** 一开始给了 384 MiB 上限，刚启动 anon 就到 237 MiB、`docker stats` 到 350 MiB，余量不够，所以把上限提高到 **512 MiB**。Prometheus + Grafana 实际约 0.4 GB，P8 还要加入 OTel Collector、Tempo、Loki、Alloy，可观测性合计 1.3 GB 的估算目前看够用，P8 再复测。
- Nacos 仍比估算高约 15%，原因和调优见上一节，没有变化。
- 总体：容器实际占用约 1.1 GiB，加上 hello 约 1.2 GiB，没有超过估算，也没有触发 P0-T10 的停止条件（高出 30% 以上）。P0-T10 再做一次完整记录。

## P0-T10：阶段收尾实测（2026-11-24）

**条件：** `scripts/dev.sh up core obs` 的 6 个容器已连续运行约 3 小时（稳态）；hello 用 `bootRun` 在宿主机运行（`-Xmx256m -XX:+UseSerialGC`），先发 1,000 次请求预热，之后每分钟读一次、读之前再发 200 次请求，共读 4 次。4 次读数几乎一样，下表取最后一次（Vault 的页缓存在 34–137 MiB 之间波动，取最大值）。Docker Desktop 分配内存 10 GiB。

**读数说明：** `docker stats` 包含容器内活跃的页缓存，内存紧张时可被内核回收；`anon` 是进程自己申请的内存（cgroup `memory.stat`），代表真实占用。两列都列出，和估算的差异两种口径都算。

### 实测与估算对比

| 组件 | 配置 | `docker stats` | anon（实际） | design.md 10.1 估算 | 差异（stats / anon） |
| --- | --- | --- | --- | --- | --- |
| postgres | `shared_buffers=128MB` | 89 MiB | 16 MiB | 0.4 GB | −78% / −96% |
| redis | `maxmemory 128mb` | 32 MiB | 14 MiB | 0.15 GB | −79% / −91% |
| nacos | 堆 384MB，见 P0-T04 调优 | 845 MiB | 712 MiB | 0.6 GB | **+38%** / +16% |
| vault | dev 模式 | 135 MiB | 8 MiB | 0.1 GB | **+32%** / −92% |
| hello（宿主机进程） | 堆上限 256 MiB | RSS 234 MiB | 同左 | 约 0.4 GB（3.2 GB / 8） | −43% |
| **以上合计** | | **1,335 MiB** | **984 MiB** | **约 1.65 GB** | **−21% / −42%** |
| prometheus | 保留 2 天，1 个服务目标 | 59 MiB | 54 MiB | 可观测性 6 个组件合计 1.3 GB | — |
| grafana | 13.3.1 | 387 MiB | 380 MiB | （同上） | — |
| **可观测性小计（6 个中的 2 个）** | | **446 MiB** | **434 MiB** | 1.3 GB | 已用约 1/3 |

hello 的 JVM：堆已用 81 MiB、已提交 249 MiB（SerialGC 的初始堆按物理内存的 1/64 算，16GB 机器正好约 256 MiB，所以一启动就提交到上限），非堆 65 MiB，线程 103 个（大部分是 Nacos 客户端的线程）。

宿主机（`vm_stat` / `memory_pressure`）：系统空闲内存比例 66%，压缩内存约 3.2 GB，没有内存压力。

### 差异分析

- **总量低于估算。** 按任何一种口径，P0 实际运行的组件都比估算少 20% 以上：PostgreSQL、Redis 目前是空库，hello 也比估算的每服务 0.4 GB 小。
- **Nacos 是唯一真实偏高的组件。** anon 从 P0-T04 的 663–691 MiB 缓慢升到 712 MiB（运行 3 小时），比估算高 16%；加上页缓存后 `docker stats` 为 845 MiB，高 38%。1 GiB 的容器上限仍有余量。
- **Vault 的 +32% 只是页缓存。** 它自己只用 8 MiB；页缓存在几次读数间在 34–137 MiB 之间变化。
- **Grafana 13 比较重。** 一个组件就用了约 380 MiB；P8 再加 OTel Collector、Tempo、Loki、Alloy 时，1.3 GB 的可观测性预算会比较紧，P8 需要复测。
- **后续风险：** 估算里最大的一块是 8 个 Java 服务（3.2 GB），按 hello 的情况看，每个服务的 RSS 约 230 MiB 加上业务代码，估算偏保守。真正需要关注的是 P1 起加入的 Keycloak 和 P3 的 Kafka。

### 关于 P0-T10 停止条件（实测值比估算高出 30% 以上）

- 按合计：不触发（−21% / −42%）。
- 按单个组件、`docker stats` 口径：Nacos +38%、Vault +32% 超过 30%；按 anon（真实占用）口径：只有 Nacos 高出 16%，不超过 30%。
- **用户决定（2026-11-24）：不算触发，按实测修正 design.md 10.1。** 理由：停止条件是为了发现"内存不够用"，而合计明显低于估算；超出部分要么是可回收的页缓存（Vault），要么只高 16%（Nacos 的真实占用）。
- design.md 10.1 的修改：Nacos 估算 0.6 GB → **0.75 GB**，合计约 7.8 GB → 约 8 GB；表格加了"P0 实测"列；写明测量口径以 cgroup `anon` 为准。PostgreSQL、Redis 目前是空库，hello 没有业务代码，这几项不按 P0 读数下调，保留原估算，后续阶段再复测。

## P1-T01：Compose `core` 加入 Keycloak（2026-11-26）

`scripts/dev.sh up core`（本次没有启动 `obs`）。Keycloak 26.8.2 开发模式，存储用 PostgreSQL 的 `keycloak` schema，堆固定 384 MiB（`JAVA_OPTS_KC_HEAP=-Xms384m -Xmx384m`），容器上限 1 GiB。删除 PostgreSQL 数据卷重建、realm 导入、自助注册 3 个用户、若干次登录之后，每分钟读一次。

| 组件 | `docker stats` | anon（实际） | design.md 10.1 估算 | 差异（stats / anon） |
| --- | --- | --- | --- | --- |
| keycloak（启动后约 2 分钟） | 522 MiB | 475 MiB | | |
| keycloak（约 4 分钟，读数稳定） | 589 MiB | 537 MiB | 0.6 GB | −4% / −13% |
| postgres（Keycloak 已建 101 张表） | 96 MiB | 31 MiB | 0.4 GB | 低于估算 |
| nacos | 810 MiB | 680 MiB | 0.75 GB | −11%（anon） |

- Keycloak 进程有 53 个线程。启动后几分钟内 anon 还在上涨（475 → 537 MiB），之后稳定；在估算之内，但余量不大（约 80 MiB）。P1 后续任务有 gateway、account 一起运行时再复测。
- PostgreSQL 因为有了 Keycloak 的表和连接，anon 从 16 MiB 升到 31 MiB。
- 不需要调整 design.md 10.1。

## P1-T03：account 服务（2026-11-30）

`scripts/dev.sh up core obs`，account 用 `bootRun` 在宿主机运行（`-Xmx256m -XX:+UseSerialGC`，虚拟线程），连接 PostgreSQL、Nacos，接收真实 Keycloak 令牌。启动后先发 20 个并发首次请求、再发 500 次 `GET /api/me` 预热，然后读取。

| 组件 | 读数 | design.md 10.1 估算 | 差异 |
| --- | --- | --- | --- |
| account（宿主机进程） | RSS 304 MiB（堆已用 93 MiB / 已提交 248 MiB，非堆 108 MiB，线程 121 个） | 每个服务约 0.4 GB | −26% |

- 比 P0-T10 的 hello（RSS 234 MiB）多约 70 MiB：多了 MyBatis-Plus、Flyway、Hikari 连接池（最多 10 个连接）、springdoc 和 MapStruct 生成的类，非堆从 65 MiB 涨到 108 MiB。
- 堆已提交 248 MiB，原因和 hello 一样：SerialGC 在 16GB 机器上的初始堆约 256 MiB，一启动就提交到上限。实际只用了 93 MiB。
- 不需要调整 design.md 10.1。容器的内存本次没有重新记录（和 P1-T01 相同的组合，没有变化）。

## P1-T04：gateway（2026-11-30）

`scripts/dev.sh up core obs`，gateway 和 account 都用 `bootRun` 在宿主机运行（`-Xmx256m -XX:+UseSerialGC`）。经网关发 100 次连续请求（触发限流）、再以约每秒 15 次的速度发 300 次之后读取。

| 组件 | 读数 | design.md 10.1 估算 | 差异 |
| --- | --- | --- | --- |
| gateway（宿主机进程，WebFlux / Netty） | RSS 232 MiB（堆已用 62 MiB / 已提交 248 MiB，非堆 112 MiB，线程 121 个） | 每个服务约 0.4 GB | −43% |
| account（同时运行，刚重启过） | RSS 215 MiB | 每个服务约 0.4 GB | −46% |

- gateway 的非堆（112 MiB）和 account 差不多：Spring Cloud Gateway、Reactor Netty、Lettuce、springdoc 的类加起来和 account 的 MyBatis-Plus、Flyway、Tomcat 相当。
- account 这次比 P1-T03 的 304 MiB 低，因为刚重启、只经网关处理了几百个请求；P1-T03 的读数是更多预热之后的。两次读数都在估算以内。
- 不需要调整 design.md 10.1。

## P2-T07：alpaca-mock（2026-12-06）

`scripts/dev.sh up core mock`，镜像 `crypto-trading/alpaca-mock:dev`（Jib，`eclipse-temurin:25.0.5.1_2-jre-noble`，`linux/arm64`），JVM 参数 `-Xmx128m -XX:MaxMetaspaceSize=96m -XX:+UseSerialGC -Xss512k`，容器上限 256 MiB。没有回放文件（P2-T09 录制），用 `/admin/orderbooks` 设置订单簿，通过 REST 下单、成交、撤单，两个 WebSocket 各连一条、断开一次之后读取。

| 组件 | `docker stats` | anon（实际） | 容器上限 | design.md 10.1 估算 | 差异 |
| --- | --- | --- | --- | --- | --- |
| alpaca-mock | 157 MiB | 159 MiB | 256 MiB | 0.25 GB（堆 128MB） | −39% / −38% |

- 占用主要是 JVM 非堆（Spring Boot、Tomcat、WebSocket 的类和线程栈），堆只用了几十 MiB。回放文件加入后，订单簿和 K 线（每个交易对最多保留 20,000 根）会再占一些堆，P2-T09 放入默认回放文件后复查。
- 不需要调整 design.md 10.1。

- P2-T09 放入默认回放文件（1.8 MB，10 分钟）后复查：回放运行中 `docker stats` 160 MiB，anon 163 MiB，仍在 256 MiB 上限内。

## P3-T01：Compose `mq`（Kafka、Apicurio、Kafka UI）（2026-12-06）

`scripts/dev.sh up core mq`（`core` 和 `mock` 已在运行），`scripts/kafka-topics.sh` 建好 18 个 Topic，浏览器打开 Kafka UI 和 Apicurio 控制台、翻看 Topic 列表与配置后读取。Kafka 已运行约 6 分钟，其余 3 个容器约 2 分钟。还没有任何消息和 Schema，P3 后续任务接入 market-data 后复测。

| 组件 | 镜像 | 主要配置 | `docker stats` | anon（实际） | 容器上限 | design.md 10.1 估算 | 差异（stats / anon） |
| --- | --- | --- | --- | --- | --- | --- | --- |
| kafka | `apache/kafka:4.4.0` | KRaft 单节点，堆固定 512 MiB | 443 MiB | 428 MiB | 1 GiB | 0.8 GB | −46% / −48% |
| apicurio | `apicurio/apicurio-registry:3.3.6` | 堆固定 256 MiB，SerialGC，存储 PostgreSQL | 288 MiB | 289 MiB | 640 MiB | 0.4 GB（含控制台） | −28% / −25%（与控制台合计） |
| apicurio-ui | `apicurio/apicurio-registry-ui:3.3.6` | nginx，同时代理 `/apis/` | 8 MiB | 13 MiB | 128 MiB | （同上） | |
| kafka-ui | `kafbat/kafka-ui:v1.5.1` | 堆固定 192 MiB，SerialGC | 331 MiB | 334 MiB | 512 MiB | **未列入** | — |
| **`mq` 合计** | | | **1,070 MiB** | **1,064 MiB** | | 1.2 GB（不含 Kafka UI） | 含 Kafka UI 仍低于 1.2 GB |
| postgres（多了 Apicurio 的表和连接） | | | 146 MiB | 57 MiB | 512 MiB | 0.4 GB | 从 P1-T01 的 31 MiB 上涨 |

- Kafka 和 Apicurio 都低于估算。Kafka 的堆一启动就固定为 512 MiB（`-Xms512m`），没有消息时 anon 主要是已提交的堆，后续有流量时再看非堆和页缓存。
- **Kafka UI 不在 design.md 10.1 的预算表里**，实测约 0.33 GB，比 Apicurio 还大（Spring Boot + WebFlux，堆 192 MiB 已固定提交）。design.md Q10 已写明内存不够时先关闭它。**用户决定（2026-12-06）：** 在 design.md 10.1 加一行 Kafka UI，估算 0.35 GB，合计从约 8 GB 改为约 8.3 GB；Kafka、Apicurio 两行填入 P3 实测值。
- Apicurio 镜像默认用 ParallelGC、最大堆为容器上限的 80%，用 `GC_CONTAINER_OPTIONS=-XX:+UseSerialGC` 和 `JAVA_OPTS_APPEND=-Xms256m -Xmx256m` 覆盖（直接在 `JAVA_OPTS_APPEND` 里加 `-XX:+UseSerialGC` 会和镜像的 ParallelGC 冲突，JVM 拒绝启动）。

## P3-T03：market-data（2026-12-06）

`scripts/dev.sh up core mock obs`，market-data 用 `bootRun` 在宿主机运行（`-Xmx256m -XX:+UseSerialGC`，虚拟线程），连 PostgreSQL、Redis、Nacos、Vault 和 alpaca-mock，启动时完成一次资产同步。发 300 次请求（未登录，401）后读取。

| 组件 | 读数 | design.md 10.1 估算 | 差异 |
| --- | --- | --- | --- |
| market-data（宿主机进程） | RSS 180 MiB（堆已用 90 MiB / 已提交 247 MiB，非堆 131 MiB，线程 126 个） | 每个服务约 0.4 GB | −55% |

- 非堆比 account（108 MiB）多约 20 MiB：多了 Spring Cloud Vault、Lettuce（Redis）、Caffeine、ShedLock 和 Alpaca starter（Resilience4j、两个 WebSocket 客户端的类）。
- macOS 上 RSS 低于"堆已用 + 非堆"，因为部分已提交但不常用的页被系统压缩了；和前几次读数的口径相同。
- 行情流、订单簿和推送（P3-T05 到 P3-T08）加入后复测。不需要调整 design.md 10.1。

## P3-T05：market-data 接入行情流（2026-12-06）

`scripts/dev.sh up core mq mock obs`，两个 market-data 实例用 `bootRun` 运行；读数取自接管后作为 Leader 运行约 1 分钟、已发出 1,222 条消息的实例（行情流连接、Kafka 生产者、Avro 序列化、Redis 写入都在工作）。

| 组件 | 读数 | design.md 10.1 估算 | 差异 |
| --- | --- | --- | --- |
| market-data（Leader，宿主机进程） | RSS 227 MiB（堆已用 76 MiB，非堆 146 MiB，线程 130 个） | 每个服务约 0.4 GB | −43% |

- 比 P3-T03 的 180 MiB 多约 50 MiB：Kafka 客户端、Apicurio 序列化器（JDK HttpClient、Kiota、Jackson 2）、Spring Integration 和 WebSocket 客户端。非堆从 131 MiB 涨到 146 MiB。
- 订单簿、K 线聚合（Kafka Streams）和推送加入后复测。不需要调整 design.md 10.1。

## P3-T06：market-data 加入订单簿（2026-12-06）

条件同 P3-T05（`core mq mock obs`，单实例作为 Leader，行情流、订单簿、校验任务都在运行，约 5 分钟后读取）。

| 组件 | 读数 | design.md 10.1 估算 | 差异 |
| --- | --- | --- | --- |
| market-data（Leader，宿主机进程） | RSS 310 MiB（堆已用 83 MiB，非堆 149 MiB，线程 145 个） | 每个服务约 0.4 GB | −24% |

- 比 P3-T05 的 227 MiB 多约 80 MiB，堆和非堆变化不大（+7 / +3 MiB），主要是线程（+15 个）和已提交但未被压缩的堆页：本次读数时进程运行时间更长、处理过一次重连。还在估算之内；K 线聚合（Kafka Streams，P3-T07）和推送（P3-T08）加入后会继续上涨，到时候重点复测。

## P3-T07：market-data 加入 K 线落库、Kafka Streams 聚合（2026-12-07）

条件同 P3-T05 / P3-T06（单实例作为 Leader），另外有 Kafka Streams（3 个内存窗口存储）和两个落库监听器，刚处理完全部积压的 K 线后读取。

| 组件 | 读数 | design.md 10.1 估算 | 差异 |
| --- | --- | --- | --- |
| market-data（Leader，宿主机进程） | RSS 213 MiB（堆已用 85 MiB，非堆 159 MiB，线程 179 个） | 每个服务约 0.4 GB | −47% |

- Kafka Streams 加了约 30 个线程（流线程、状态更新线程、内部生产者和消费者），非堆 +10 MiB。窗口存储放在内存里，没有 RocksDB 的本地内存。
- RSS 比 P3-T06 的 310 MiB 低，是因为本次进程刚启动不久（那次运行了约 30 分钟、处理过一次重连）；堆和非堆的用量都略高于 P3-T06，和新增的组件相符。推送（P3-T08）加入后做一次长时间运行的复测。

## P5-T01：risk（2026-12-07）

`scripts/dev.sh up core mq mock obs`，risk 和 market-data 用 `bootRun` 在宿主机运行（`-Xmx256m -XX:+UseSerialGC`，虚拟线程）。risk 只连 Nacos 和 Redis，经 grpcurl 处理约 45 次检查（包括连续 31 次触发 R05）、一次 Nacos 配置修改后读取。

| 组件 | 读数 | design.md 10.1 估算 | 差异 |
| --- | --- | --- | --- |
| risk（宿主机进程，gRPC Netty + Tomcat 只给 Actuator） | RSS 146～166 MiB（非堆 94 MiB，线程 129 个） | 每个服务约 0.4 GB | 约 −60% |

- 目前最小的服务：没有数据库、Vault、Kafka。非堆比 market-data（131～159 MiB）少，多出来的只有 grpc-java / Netty 和 protobuf 的类。

## P5-T02：order 骨架（2026-12-07）

`scripts/dev.sh up core mq mock obs`，order 用 `bootRun` 在宿主机运行（`-Xmx256m -XX:+UseSerialGC`），只连 PostgreSQL 和 Nacos，Flyway 建表后空闲约 30 秒读取。

| 组件 | 读数 | design.md 10.1 估算 | 差异 |
| --- | --- | --- | --- |
| order（宿主机进程，骨架） | RSS 175 MiB | 每个服务约 0.4 GB | 约 −57% |

- 只是骨架（没有 Kafka、Vault、Alpaca starter、gRPC 客户端），P5 后续任务接入下单链路后复测。

## P5-T03：order 下单链路（2026-12-07）

`scripts/dev.sh up core mq mock obs`，risk、ledger、account、market-data、gateway、order 用 `bootRun` 在宿主机运行，order 接入 gRPC 客户端（risk）、OAuth2 客户端 + LoadBalancer（ledger）、Redis、Vault 后，经 gateway 下了 6 笔单后读取。

| 组件 | 读数 | design.md 10.1 估算 | 差异 |
| --- | --- | --- | --- |
| order（宿主机进程，下单链路） | RSS 313 MiB | 每个服务约 0.4 GB | 约 −22% |

- 比骨架（175 MiB）多约 140 MiB，主要是 gRPC（Netty）、OAuth2 客户端、Redis 和 Vault 客户端。P5-T04 接入 Alpaca starter 和 Kafka 后复测。

## P5-T04：order 提交 Alpaca（2026-12-07）

同 P5-T03 的环境，order 另外接入 Alpaca starter（限流、Resilience4j）、common-kafka（Outbox 投递）和定时任务后，经 gateway 下单、提交到 alpaca-mock 并发出 4 条事件后读取。

| 组件 | 读数 | design.md 10.1 估算 | 差异 |
| --- | --- | --- | --- |
| order（宿主机进程，下单 + 提交） | RSS 170 MiB | 每个服务约 0.4 GB | 约 −58% |

- 比 P5-T03 的读数（313 MiB）低：那次是刚启动、连续下了 6 笔单后立即读取，这次是启动约 1 分钟、处理完请求后读取（堆回收后 RSS 下降）。RSS 波动较大，P5 结束时在稳定负载下再测一次。

## P8-T01：`obs` 补齐 Loki、Tempo、Alloy、OTel Collector（2026-12-10）

`scripts/dev.sh up obs`（`core`、`mq`、`mock` 已在运行；本次宿主机上没有运行 Java 服务）。服务还没有接入链路追踪和日志文件（P8-T02 / P8-T03），所以用脚本经 OTLP/HTTP 向 Collector 发了 2,000 个 span（100 条 Trace），并向 `logs/obs-check.json` 写了 2,000 行 ECS JSON 日志（Alloy 采集进 Loki），之后在启动约 3 分钟和约 5 分钟时各读一次，两次读数相差不超过 5 MiB，下表取第二次。anon 从 cgroup `memory.stat` 读取（这几个镜像里没有 `cat`，用一个 `--cgroupns=host` 的 busybox 容器读 `/sys/fs/cgroup/docker/<容器 ID>/memory.stat`）。

| 组件 | 镜像 | 主要配置 | `docker stats` | anon（实际） | 容器上限 |
| --- | --- | --- | --- | --- | --- |
| otel-collector | `otel/opentelemetry-collector-contrib:0.166.0` | `memory_limiter` 140 MiB，`GOMEMLIMIT=150MiB` | 61 MiB | 59 MiB | 192 MiB |
| tempo | `grafana/tempo:3.1.1` | 单进程，本地磁盘，保留 24 小时，`GOMEMLIMIT=200MiB` | 175 MiB | 173 MiB | 256 MiB |
| loki | `grafana/loki:3.7.11` | 单进程，文件系统，保留 48 小时，`GOMEMLIMIT=200MiB` | 92 MiB | 89 MiB | 256 MiB |
| alloy | `grafana/alloy:v1.22.0` | 只采集 `logs/*.json`，`GOMEMLIMIT=150MiB` | 64 MiB | 62 MiB | 192 MiB |
| prometheus | `prom/prometheus:v3.16.0` | 保留 2 天，新开 Exemplar 存储，多了 4 个抓取目标 | 95 MiB | 89 MiB | 384 MiB |
| grafana | `grafana/grafana:13.3.1` | 新增 Loki、Tempo 数据源 | 285 MiB | 254 MiB | 512 MiB |
| **可观测性合计（6 个组件）** | | | **772 MiB** | **726 MiB** | 1,792 MiB |

design.md 10.1 对可观测性 6 个组件的估算是 1.3 GB：实测 `docker stats` −42%、anon −44%，**低于估算**，不需要调整。

全部运行中的容器（`core mq obs mock`，共 16 个，不含已退出的一次性容器 `obs-healthcheck-tools`）：`docker stats` 合计约 4.4 GiB，anon 合计约 3.8 GiB，Docker Desktop 分配 10 GiB；宿主机 `memory_pressure` 显示空闲内存 55%。

- **Tempo 是新增组件里最大的**（173 MiB，容器上限的 68%）：活跃 Trace 和 WAL 都在内存里。P8-T02 服务接入、本地采样临时调到 100% 后流量会比这次的合成数据大，届时复测；如果接近上限，先缩短 `tempo.yml` 的保留期或提高上限到 384 MiB。
- 新增的 4 个组件合计 anon 383 MiB（Collector、Loki、Alloy 都在 100 MiB 以内）；Prometheus 比 P0-T10 多了约 35 MiB（目标更多，开了 Exemplar 存储）。
- **内存紧张时可以按需关闭的组件**（总量目前没有接近上限，只作记录）：
  1. Kafka UI（anon 395 MiB，Q10 已写明最先关）；
  2. Tempo（173 MiB）和 OTel Collector（59 MiB）：不看链路时停掉，`docker stop crypto-trading-tempo-1 crypto-trading-otel-collector-1`；服务的 OTLP 导出失败只会记日志，不影响业务；
  3. Loki + Alloy（151 MiB）：不看集中日志时停掉；
  4. 整个 `obs`（726 MiB）：不看大盘时不启动。

## P8-T02：服务接入链路追踪后的 Collector 与 Tempo（2026-12-10）

`core mq obs mock` + 8 个服务（bootRun），Collector 以 `OTEL_SAMPLING_PERCENTAGE=100` 运行（全部保留，比默认 10% 的流量大），策略实例持续下单，运行约 20 分钟后读数（anon 读法同 P8-T01）：

| 组件 | `docker stats` | anon（实际） | 容器上限 |
| --- | --- | --- | --- |
| otel-collector（加了 `tail_sampling`，最多缓存 20,000 条 Trace 10 秒） | 87 MiB | 81 MiB | 192 MiB |
| tempo | 225 MiB | 103 MiB | 256 MiB |

- Collector 比 P8-T01 多约 22 MiB（尾部采样要把 Trace 在内存里留到 `decision_wait` 结束），离 `memory_limiter` 的 140 MiB 还远。
- Tempo 的 `docker stats` 接近上限，但其中一半以上是页缓存（块文件），anon 只有 103 MiB，没有 OOM 或重启；不需要调整。默认 10% 采样时写入量更小。
- 服务导出失败（Collector 停掉）不影响业务：OTel SDK 的批处理导出器只记日志、丢弃 span。

## P8-T05：`obs-extra`（中间件 exporter）（2026-12-10）

`core mq obs obs-extra mock` + 8 个服务（bootRun），exporter 启动约 3 分钟后读数（anon 读法同 P8-T01）：

| 组件 | `docker stats` | anon（实际） | 容器上限 |
| --- | --- | --- | --- |
| postgres-exporter | 23 MiB | 15 MiB | 64 MiB |
| redis-exporter | 15 MiB | 10 MiB | 64 MiB |
| kafka-exporter | 23 MiB | 15 MiB | 64 MiB |
| prometheus（加了 `middleware` 任务，head series 约 3.3 万） | 143 MiB | 139 MiB | 384 MiB |

- 三个 exporter 合计约 40 MiB anon。Prometheus 比 P8-T01 的 89 MiB 多约 50 MiB：一半来自中间件的约 1.4 万条序列（PostgreSQL 每张表、每个超表分块一组，Kafka 每个分区、每个消费组一组），一半来自 P8-T01 之后接入的服务指标。离上限还有余量。
- 内存紧张时不启动 `obs-extra` 即可，Nacos、Keycloak 的指标仍然有（它们自己提供端点）。

## P9-T02：空的 k3d 集群（2026-12-10）

Compose 全部停止，`deploy/k3d/create-cluster.sh` 创建后只有 k3s 自带组件（CoreDNS、local-path-provisioner、metrics-server）：

| 容器 | cgroup `anon` | `docker stats` |
| --- | --- | --- |
| `k3d-crypto-trading-server-0`（k3s server + containerd + 自带组件） | 589 MiB | 731 MiB |
| `k3d-crypto-trading-serverlb`（k3d 的 Nginx 负载均衡器） | 22 MiB | 17 MiB |

`kubectl top node` 显示 936 Mi（含页缓存）。P9-T03 在此基础上加入中间件。

## P9-T03：基础设施进入 k3d（2026-12-10）

k3d 单节点集群（Docker Desktop 分配 10.16 GiB），命名空间 `ct-infra` 全部就绪、初始化 Job 全部完成后约 5 分钟读数。Pod 的 anon 取节点容器内每个 Pod cgroup 的 `memory.stat`，节点合计取节点容器的 cgroup；`kubectl top` 是工作集（含活跃页缓存）。

| 组件 | 配置 | anon | `kubectl top` | 上限 | design.md 10.1 估算 / Compose 实测 |
| --- | --- | --- | --- | --- | --- |
| Keycloak | 堆 384 MiB，开发模式 | 687 MiB | 720 MiB | 1 GiB | 0.6 GB |
| Nacos | 堆 384 MiB，非堆限制同 Compose | 657 MiB | 707 MiB | 1 GiB | 0.75 GB（Compose 712 MiB） |
| Kafka（Strimzi，KRaft 单节点，4.3.2） | 堆 512 MiB | 437 MiB | 467 MiB | 1 GiB | 0.8 GB（Compose 428 MiB） |
| Apicurio Registry（无控制台） | 堆 256 MiB | 297 MiB | 299 MiB | 640 MiB | 0.4 GB（Compose 289 MiB） |
| Strimzi Cluster Operator | Chart 默认 | 239 MiB | 253 MiB | 384 MiB | **新增** |
| Strimzi Entity Operator（只有 Topic Operator） | | 153 MiB | 180 MiB | 256 MiB | **新增** |
| PostgreSQL（CNPG，TimescaleDB） | `shared_buffers=128MB` | 90 MiB | 166 MiB | 512 MiB | 0.4 GB |
| Vault（dev 模式 + 初始化容器） | | 37 MiB | 39 MiB | 256 + 128 MiB | 0.1 GB |
| CloudNativePG Operator | Chart 默认 | 32 MiB | 42 MiB | — | **新增** |
| Redis | `maxmemory 128mb` | 8 MiB | 9 MiB | 256 MiB | 0.15 GB |
| k3s 自带（metrics-server、CoreDNS、local-path） | | 56 MiB | 111 MiB | | P9-T02 已计入 |
| **Pod 合计** | | **2,693 MiB** | | | |
| **节点合计**（`k3d-crypto-trading-server-0`，含 k3s 本身） | | **3,793 MiB** | 4,801 MiB | | `docker stats` 4.67 GiB；负载均衡容器 19 MiB |

- 中间件本身和 Compose 相当：Compose `core mq obs mock` 16 个容器 anon 约 3.8 GiB（P8-T01），k3d 的 `ct-infra`（不含可观测性、alpaca-mock、Kafka UI）加 k3s 也是约 3.8 GiB。多出来的是两个 Operator（Strimzi 约 0.39 GiB、CNPG 约 0.03 GiB）和 k3s 本身：空集群时节点约 0.6 GiB（P9-T02），现在扣掉 Pod 后约 1.1 GiB（更多对象和 CRD 的 watch）。
- **停止条件判断：** 没有触发。按已实测的服务内存（每个 0.15–0.35 GiB，见上文 P1–P5），8 个服务各 1 副本约 2.5–3 GiB，加 alpaca-mock 和 web，节点合计预计约 7 GiB，低于 Docker 的 10.16 GiB。之后还要加入可观测性（P8-T01 实测约 0.73 GiB）、Argo CD、KEDA、Envoy Gateway、cert-manager，预计接近 9–9.5 GiB，余量不大，P9-T04 / P9-T05 / P9-T07 各自复测。

## P9-T04：全部应用进入 k3d（2026-12-10）

`ct-infra`（P9-T03）+ `ct-app` 的 10 个应用各 1 副本（`install-apps.sh` 默认集合，不含 observability-probe），下单、开户各跑过一次后约 5 分钟读数（读法同 P9-T03）。服务容器上限 640 MiB（`MaxRAMPercentage=75`，堆上限 480 MiB）。

| 应用 | anon | `kubectl top` | 宿主机 RSS（P1–P5 bootRun，见上文） |
| --- | --- | --- | --- |
| market-data | 487 MiB | 492 MiB | 180–310 MiB |
| order | 437 MiB | 447 MiB | 170–313 MiB |
| ledger | 430 MiB | 438 MiB | — |
| strategy | 410 MiB | 414 MiB | — |
| account | 397 MiB | 401 MiB | 215–304 MiB |
| audit-service | 337 MiB | 340 MiB | — |
| risk | 323 MiB | 326 MiB | 146–166 MiB |
| gateway | 317 MiB | 365 MiB | 232 MiB |
| alpaca-mock（堆 128 MiB） | 160 MiB | 163 MiB | — |
| web（nginx） | 5 MiB | 6 MiB | — |
| **`ct-app` 合计** | **3,303 MiB** | | design.md 10.1：8 个服务约 3.2 GB + mock 0.25 GB |
| `ct-infra` 合计 | 2,978 MiB | | P9-T03：2,693 MiB（服务连上后 PostgreSQL、Kafka、Nacos 上涨） |
| **节点合计** | **7,305 MiB** | 7,946 MiB（`docker stats`） | Docker 分配 10.16 GiB |

- 和 P9-T03 的预计（约 7 GiB）一致，没有触发停止条件。
- 容器里的服务比宿主机 RSS 高 100–180 MiB：macOS 会压缩不常用的页，RSS 偏低（P3-T03 记过）；容器里 anon 是实际申请的量，读数更可信。8 个服务平均约 392 MiB，在 design.md 10.1 的估算（约 0.4 GB）之内。
- 剩余约 2.2 GiB 给 P9-T05（Argo CD）、P9-T06（Envoy Gateway、cert-manager）、P9-T07（可观测性，Compose 实测约 0.73 GiB）和 P9-T09（KEDA）。按各组件官方默认值估计会用完大部分余量，这几个任务各自复测；不够时先关 Tempo、调低服务的内存上限（堆用量实测只有 90 MiB 左右），再考虑 P9-T13 的 EC2。

## P9-T05：Argo CD（2026-12-10）

Argo CD 接管后、全部 Application 健康约 10 分钟时读数（读法同 P9-T03）：

| 组件 | anon |
| --- | --- |
| argocd-application-controller | 179 MiB |
| argocd-repo-server | 44 MiB |
| argocd-server | 27 MiB |
| argocd-redis | 6 MiB |
| **`argocd` 合计**（不装 Dex、通知，ApplicationSet 副本 0） | **256 MiB** |
| `ct-app` / `ct-infra` | 3,362 / 2,984 MiB |
| **节点合计** | **8,011 MiB**（`docker stats` 8.32 GiB / 10.16 GiB） |

- 比 P9-T04 多约 0.7 GiB：Argo CD 0.26 GiB，其余是 Pod 重启后服务、PostgreSQL 的工作集重新增长和 k3s 管理更多对象。
- Docker 剩约 1.8 GiB。P9-T06（Envoy Gateway、cert-manager）和 P9-T07（可观测性，Compose 实测约 0.73 GiB）之后可能接近上限，届时先关 Tempo、把服务容器上限从 640 MiB 调到 512 MiB（堆实际只用约 90 MiB）。

## P9-T06：入口（2026-12-10）

| 组件 | anon |
| --- | --- |
| cert-manager（controller / cainjector / webhook） | 28 / 44 / 10 MiB |
| envoy-gateway（控制器） | 41 MiB |
| Envoy 代理 | 45 MiB |
| **合计** | **168 MiB** |
| **节点合计** | **8,591 MiB**（`docker stats` 8.87 GiB / 10.16 GiB；`ct-app` 3,556、`ct-infra` 3,083、`argocd` 285 MiB） |

Docker 剩约 1.3 GiB 给 P9-T07（可观测性在 Compose 实测约 0.73 GiB）。

### requests 与实测对齐（2026-12-11，用户决定：加大 Docker 内存）

全部服务同时换镜像时新 Pod 一度 Pending（节点内存 requests 99%）。实测后发现 requests 偏离实际用量两个方向都有：

- **偏低：** Spring 服务每个 320–494 MiB，requests 只有 384 MiB；Keycloak 737 / 640；Argo CD 控制器 280 / 256。以 order 为例，堆只提交了 128 MiB（用 108），非堆 206 MiB（Metaspace 149），其余约 110 MiB 是线程、Netty、Kafka 等本地内存，缩小堆省不了多少。
- **偏高：** Strimzi Operator 234 / 384，Apicurio 281 / 384，alpaca-mock 173 / 256，Redis 9 / 64，实体 Operator 144 / 192。

只调低 requests 会让调度器放进装不下的 Pod，内存紧张时由内核杀进程，所以按实测对齐（服务 480 Mi、alpaca-mock 192、Keycloak 768、Apicurio 320、Redis 32、实体 Operator 160、Strimzi Operator 256、Argo CD 控制器 320 Mi）。Docker 内存调到 12 GiB（原 10.16 GiB，用户在 Docker Desktop 中调整）。

复测（2026-12-11，Docker 12.11 GiB，`b6f94a7` 由 Argo CD 部署）：节点内存 requests 8,460 Mi（68%，之前的 99% 含滚动中新旧两份 Pod），Pod 合计 anon 7,122 MiB，`docker stats` 9.88 GiB / 12.11 GiB；18 个 Application 健康，完整 E2E 6 个场景通过。剩约 3.8 GiB requests 给 P9-T07 的可观测性（约 0.9 GiB）和滚动更新时多出的 Pod。这比 design.md 10.1 假设留给系统、IDE、浏览器的 5–6 GB 少，k3d 运行时少开别的程序。

## P9-T07：可观测性（2026-12-11）

| 组件（`ct-obs`） | anon | requests |
| --- | --- | --- |
| Prometheus（2 天，服务 + 中间件 + cAdvisor / kube-state-metrics / node-exporter） | 283–351 MiB | 384 Mi |
| Grafana | 299–306 MiB | 320 Mi |
| Loki | 84–92 MiB | 128 Mi |
| Alloy（含配置重载） | 61–63 MiB | 96 Mi |
| OTel Collector | 43–46 MiB | 64 Mi |
| Tempo（按需，验证时临时打开） | 53 MiB | 128 Mi |
| kube-state-metrics / Operator / node-exporter | 21–25 / 21 / 9–10 MiB | 32 / 32 / 16 Mi |
| postgres / redis / kafka exporter | 15 / 7 / 11 MiB | 24 / 16 / 24 Mi |
| **合计（不含 Tempo）** | **931 MiB** | |

- 比 Compose 的 726 MiB 多约 0.2 GiB：Prometheus 抓的序列多（cAdvisor、kube-state-metrics），另加 exporter、kube-state-metrics、node-exporter、Operator。Argo CD 的 repo-server 上限从 512 Mi 提到 1 Gi（requests 不变，渲染时才用）。
- 节点（Tempo 关闭）：Pod 合计 anon 8,148 MiB（`ct-app` 3,423、`ct-infra` 3,102、`ct-obs` 931、`argocd` 410 MiB），requests 9,582 Mi（77%），`docker stats` 10.49 GiB / 12.11 GiB。
- **负载叠加时的情况：** 验证中 E2E、kube-prometheus-stack 等 Application 同步、Grafana 滚动、临时的 Tempo 和 observability-probe 叠在一起时，Pod 合计 anon 到约 8.6 GiB，节点空闲内存只剩约 110 MB、I/O 等待 10%，6 个 CPU 打满约 10 分钟（Nodes & Cluster 大盘 22:28–22:40）：API Server 超时、account / ledger / strategy 被存活探针重启、Envoy 一度不就绪。关掉 Tempo、删掉 probe、负载过去后恢复，之后 E2E 和 9 个大盘都正常。12 GiB 能放下全部组件，但余量只够一件重活：按需打开 Tempo、跑关键场景时，避免同时做全量滚动或压测。

### CPU：全量换镜像时的重启循环（2026-12-12，用户决定：Docker 改为 10 个 CPU）

P9-T07 推送后，CI 部署 `5992e09`：全部服务同时换镜像，新旧 Pod 并存，又赶上 Argo CD 接管可观测性的 7 个 Application（对大 CRD 做服务端 diff）和 `keycloak-clients` Job 重新执行。Docker 6 个 CPU 时节点 CPU 600%（全满）、load average 64，内存还有余量（10.3 / 12.1 GiB）：

- JVM 启动慢到超过探针的时间预算，被杀后重启又从头启动，循环了约 30 分钟没有恢复（P9-T06 那次约 15 分钟自行恢复）。order、risk 的新旧 Pod 都在 CrashLoopBackOff，CloudNativePG Operator 重启 22 次，API Server 一直超时。
- 占 CPU 最多的：Argo CD 控制器约 0.8 核、`keycloak-clients` Job 约 0.5 核、market-data 约 0.5 核、ledger 约 0.3 核，其余是各服务的启动。

处理：`k3d cluster stop crypto-trading`，Docker Desktop 把 CPU 从 6 改为 10，`k3d cluster start crypto-trading`。冷启动约 30 分钟内全部就绪，之后节点 CPU 约 48%，26 个 Application 全部健康，Redis 正常读取 AOF。

结论：瓶颈是 CPU 而不是内存。k3d 运行时 Docker 至少 10 个 CPU、12 GiB 内存。全量换镜像（每个 main 提交都会触发）仍是最重的时刻，以后如果再卡住，先看节点 CPU，不必先加内存。

## P9-T08：k8s-native 对照实验（2026-12-12）

在一台 Linux aarch64 主机（16 CPU、30 GiB）的 k3d 上测，不是本机 Mac；只比较两种模式的差值。8 个服务同时重启、就绪 2 分钟后读 Pod cgroup 的 `anon`（各 1 次）：

| 服务 | 默认（Nacos） | k8s-native | 差 |
| --- | --- | --- | --- |
| gateway | 281 MiB | 282 MiB | +1 |
| account | 366 MiB | 379 MiB | +13 |
| market-data | 456 MiB | 469 MiB | +13 |
| order | 369 MiB | 375 MiB | +6 |
| risk | 302 MiB | 317 MiB | +15 |
| ledger | 373 MiB | 374 MiB | +1 |
| strategy | 402 MiB | 404 MiB | +2 |
| audit-service | 329 MiB | 340 MiB | +11 |

- 合计多约 60 MiB（fabric8 客户端、Vert.x、ConfigMap 的 Watch；market-data 还有 Lease 选举），在单次读数的波动范围附近。启动时间两种模式相同（10.7–17.7 秒）。requests（480 Mi）不用改。
- k8s-native 下 Nacos 不再被使用（注册的服务为 0），实验没有删掉它；如果真的换过去，可以省掉 Nacos 的约 0.7 GiB（P9-T03）。

## P9-T09：压测中的内存（2026-12-12）

同一台 Linux aarch64 主机（16 CPU、30 GiB）的 k3d，不是本机 Mac。最后一轮压测（第 6 轮，10:28–10:41 UTC：60 个交易员、781 请求/秒、300 个运行中的策略，同时 2000 个 WebSocket）中各容器的峰值，取所有副本中最大的一个（Prometheus `max_over_time`，cAdvisor `container_memory_rss` 近似 `anon`；堆为 `jvm_memory_used_bytes{area="heap"}`）。镜像 `MaxRAMPercentage=50`：

| 容器 | RSS 峰值 | 堆峰值 / 堆上限 | 限额 |
| --- | --- | --- | --- |
| gateway | 907 MiB | 432 / 618 MiB | 1280 MiB |
| market-data | 766 MiB | 347 / 494 MiB | 1 GiB |
| ledger | 624 MiB | 167 / 371 MiB | 768 MiB |
| strategy | 600 MiB | 173 / 371 MiB | 768 MiB |
| order | 577 MiB | 160 / 371 MiB | 768 MiB |
| account | 482 MiB | 122 / 371 MiB | 768 MiB |
| risk | 419 MiB | 93 / 371 MiB | 768 MiB |
| audit-service | 413 MiB | 99 / 371 MiB | 768 MiB |
| PostgreSQL | 316 MiB（连接峰值 97 个） | — | 1 GiB |
| KEDA（operator + metrics-apiserver + webhooks） | 52 + 37 + 13 MiB | — | — |

- **前 5 轮其实是 75% 的镜像：** `deploy/k3d/install-apps.sh` 的本地镜像标签只按镜像层计算，Jib `jvmFlags` 改成 50% 只改了镜像配置、层不变，节点上一直是 75% 的旧镜像（Pod 里 `JAVA_TOOL_OPTIONS` / 进程参数可以确认）。第 5 轮时 gateway RSS 968 MiB（1 GiB 限额，堆上限 768 MiB）、market-data 716 MiB（768 MiB，堆上限 576 MiB），离限额都只有 50 多 MiB。修复（标签含镜像配置）后重新部署，并按用户决定把 gateway 调到 1280 MiB、market-data 调到 1 GiB（`deploy/helm/apps/<服务>/values.yaml` 的 `resources.limits`），第 6 轮最小余量 258 MiB（market-data）。
- **之前的 OOMKilled（已解决，用户决定）：** 第一轮 PostgreSQL 在 512 MiB 限额下被 OOMKilled 4 次（扩容后 171 个连接，每个副本 Hikari 10 个空闲连接），market-data 在 640 MiB 下被 OOMKilled（`MaxRAMPercentage=75`，堆上限 480 MiB + 堆外 160–241 MiB）；改为 Hikari 每副本最多 5、空闲 1，PostgreSQL 1 GiB，JVM 50% + 768 MiB。gateway 在 768 MiB（75%）下堆到 399 MiB 时被 OOMKilled（Netty 的直接内存在堆外）。
- gateway 和 market-data 的堆外比其他服务大（gateway 约 475 MiB、market-data 约 420 MiB，其他 400–460 MiB 含页表和线程栈），随连接数增长；WebSocket 更多时先看这两个。
- KEDA 三个组件合计约 100 MiB；扩到最大副本时应用多用约 4–5 GiB，requests 仍按 480 Mi 计算。
