# 诊断工具

线上（本机 / k3d）排查 Java 服务时用的工具：Arthas 看运行中的方法调用，JFR 看虚拟线程 pinning 等 JVM 事件，`jcmd` 做线程转储。先用指标、日志和 Trace 缩小范围（见第 4 节的例子），再用这些工具看具体方法。

本文的命令和输出都在本机实际执行过（2026-12-10，P8-T10，JDK Temurin 25.0.5.1，Arthas 4.3.6）；k3d 中的用法（2.2、3.4 节）在 P9-T07 实测（2026-12-11）。

| 想知道 | 用 |
| --- | --- |
| 某个方法慢在哪一步 | Arthas `trace` |
| 某个方法的参数、返回值、异常 | Arthas `watch` |
| 某个方法是谁、在哪个线程上调用的 | Arthas `stack` |
| 平台线程在做什么、CPU 最高的线程 | Arthas `thread` |
| 虚拟线程在做什么 | `jcmd <pid> Thread.dump_to_file -format=json`（Arthas `thread` 看不到虚拟线程） |
| 虚拟线程有没有 pinning、卡在哪 | 指标 `jvm_threads_virtual_pinned_seconds` + JFR `jdk.VirtualThreadPinned` |

## 1. 准备

- JDK 自带 `jcmd`、`jfr`：Gradle Toolchain 的 JDK 在 `~/.gradle/jdks/<发行版>/Contents/Home/bin/`（服务用 `bootRun` 启动时就是它；`ps -o command= -p <pid>` 第一段即 java 的路径，同目录下有 `jcmd`、`jfr`）。下文的 `jcmd` / `jfr` 都指这个目录下的命令。
- Arthas：`scripts/arthas.sh` 第一次运行时从 Maven Central 下载 `arthas-packaging-4.3.6-bin.zip`（约 17 MB），按 Maven Central 发布的 SHA-1 校验后解压到 `~/.arthas/lib/4.3.6/arthas`（仓库之外）。版本写在脚本里（来源见脚本注释）。
- 服务的 pid：`lsof -nP -tiTCP:<端口> -sTCP:LISTEN`（端口见 `docs/plan.md` 第 4 节）。

## 2. Arthas

### 2.1 本机

```bash
scripts/arthas.sh order                                  # 交互式控制台（要在终端里运行）
scripts/arthas.sh order -c 'thread -n 3;stop'            # 执行几条命令后退出（命令用 ; 分隔）
```

- 参数是服务名（按端口找进程）或 pid；用目标进程自己的 java 启动 Arthas，版本一定一致。
- Arthas 连上后**一直留在目标进程里**（telnet 3658、HTTP 8563），直到执行 `stop`：`stop` 会还原所有被 `watch` / `trace` 增强过的类并关闭服务端。排查完一定要 `stop`；同一时间只能连一个服务（端口被占）。
- JDK 21 起，动态加载 agent 会在目标的标准错误里打印 `WARNING: A Java agent has been loaded dynamically ...`，不影响运行。我们**不**给服务加 `-XX:+EnableDynamicAgentLoading`：警告本身就是"有人连上过诊断工具"的记录。
- 批处理模式（`-c`）里，`watch` / `trace` / `stack` 要带 `-n <次数>`，否则一直等下去；可以放到后台运行，等触发后再看输出：

```bash
scripts/arthas.sh order -c "trace com.cryptotrading.order.service.impl.SubmitServiceImpl post -n 1" > trace.txt &
```

常用命令（类名写全名，私有方法也可以）：

```text
# 方法内每一步的耗时（只看本方法直接调用的方法；-n 1 抓一次）
trace com.cryptotrading.order.service.impl.SubmitServiceImpl post -n 1

# 参数、返回值（OGNL 表达式；-x 展开层数；-e 只在抛异常时；-b 调用前）
watch com.cryptotrading.order.service.impl.SubmitRecords markSubmitting '{params[0].id, params[0].status, returnObj}' -n 1 -x 2
watch com.cryptotrading.order.service.impl.SubmitRecords uncertain '{params[0].id, params[1]}' -n 5

# 调用栈和线程名
stack com.cryptotrading.order.service.impl.SubmitServiceImpl post -n 1

# 平台线程：CPU 最高的 3 个 / 全部列表 / 某个线程的栈 / 死锁
thread -n 3
thread --all
thread 125
thread -b
```

**虚拟线程：** 服务的 `@Scheduled` 任务、Tomcat 请求等都跑在虚拟线程上（例如 order 的 `scheduling-1` 是 `SimpleAsyncTaskScheduler` 的虚拟线程，承载线程是 `ForkJoinPool-1-worker-*`）。Arthas 的 `thread` 只列平台线程，看不到它们；`trace` / `watch` / `stack` 是在方法上插桩，和线程类型无关，输出里照样有 `thread_name=scheduling-1`。要看所有虚拟线程此刻停在哪，用 JDK 的线程转储：

```bash
jcmd <pid> Thread.dump_to_file -format=json /tmp/threads.json
```

JSON 按线程容器（执行器）分组，每个线程带 `name`、`virtual`、`state` 和栈。纯文本格式（`-format=text`）也可以，但 JSON 更容易用 `jq` / Python 过滤。

### 2.2 k3d Pod（P9-T07 实测）

服务镜像是 `eclipse-temurin:25-jre`，没有 `jcmd`，也没有 attach 需要的 `jdk.attach` 模块。做法是在 Pod 里加一个带 JDK 的临时容器，和服务容器共享进程命名空间。下面以 order 为例（2026-12-11 实测，Arthas 4.3.6）。

**1. 先给 Pod 留出内存。** 临时容器没有自己的限制，它的 JVM 和服务一起算在 Pod 的内存限制里（服务 640 Mi，实际已用约 490 Mi）。实测第一次没有准备，Arthas 的两个 JVM 一启动 Pod 就超了限制，内核杀掉的是 order 本身（OOMKilled，随后自动重启）。用原地扩容临时提高限制（Kubernetes 1.35 起正式支持，不重启容器，Argo CD 不管 Pod，不会改回）：

```bash
P=$(kubectl -n ct-app get pod -l app.kubernetes.io/name=order -o jsonpath='{.items[0].metadata.name}')
kubectl -n ct-app patch pod $P --subresource resize \
  --patch '{"spec":{"containers":[{"name":"order","resources":{"limits":{"memory":"1Gi"}}}]}}'
kubectl -n ct-app get pod $P -o jsonpath='{.status.containerStatuses[0].resources.limits.memory}'   # 生效后是 1Gi
```

JVM 的最大堆是启动时按原来的限制算的，不会变大；多出来的只给临时容器和 Arthas 的 agent 用。

**2. 加临时容器。** `--profile=restricted` 满足 Pod 的安全策略（非 root、去掉全部 capability），用户就是 Pod 的 1000，和服务相同，attach 才允许；调试用的 JVM 限制堆：

```bash
kubectl -n ct-app debug $P --image=eclipse-temurin:25-jdk --target=order --profile=restricted -c jdk \
  --env=HOME=/tmp '--env=JAVA_TOOL_OPTIONS=-Xmx64m -XX:+UseSerialGC -XX:TieredStopAtLevel=1' -- sleep 3600
kubectl -n ct-app exec $P -c jdk -- ps -eo pid,user,args     # 服务是 pid 1
```

临时容器不能删除，结束后停在 `Terminated`，Pod 下次重建时消失；同一个 Pod 再调试时换一个容器名（`-c jdk2`）。

**3. 把 Arthas 放到两个容器的同一路径。** agent 的路径由服务进程打开，Arthas 自己的 JVM 又会把 `/proc/1/root/...` 解析成真实路径 `/tmp/...`，所以两边都要有 `/tmp/arthas`（服务的 `/tmp` 是可写的 emptyDir）。用本机 `scripts/arthas.sh` 下载并校验过的那份：

```bash
cd ~/.arthas/lib/4.3.6
COPYFILE_DISABLE=1 tar --no-xattrs -cf - arthas | kubectl -n ct-app exec -i $P -c jdk -- \
  sh -c 'tar xf - -C /tmp && cp -r /tmp/arthas /proc/1/root/tmp/arthas'
kubectl -n ct-app exec -it $P -c jdk -- java -jar /tmp/arthas/arthas-boot.jar --arthas-home /tmp/arthas 1
# 或批处理：... --arthas-home /tmp/arthas 1 -c "thread -n 3;trace com.cryptotrading.order.service.impl.RecoveryServiceImpl refreshGauges -n 1;stop"
```

实测 `thread`、`trace`（`refreshGauges` 13 ms，88% 在 `countGroupByStatus` 查询）、`stop` 都正常，服务没有重启。

**4. 收尾。** 先 `stop`（还原被增强的类），再把限制改回 Chart 中的值（同样用 `--subresource resize`，`"memory":"640Mi"`）。服务 `/tmp` 里的 Arthas 文件随 Pod 消失。

## 3. JFR 与虚拟线程 pinning

### 3.1 先看指标

虚拟线程在 pinning 状态下阻塞时，承载线程被占住，其他虚拟线程只能等。common-observability 带了 `micrometer-java21`，它在每个服务里开一个 JFR 事件流（`jcmd <pid> JFR.check` 能看到名为 `Recording Stream` 的录制），把 `jdk.VirtualThreadPinned`（默认阈值 20 ms）变成指标：

```text
jvm_threads_virtual_pinned_seconds_count / _sum      pinning 次数 / 总时长（进程启动以来）
jvm_threads_virtual_live_threads{scheduling_status}  mounted / queued 的虚拟线程数
```

2026-12-10 实测：market-data 4 次（0.11 秒）、strategy 3 次（0.18 秒）、ledger 1 次（0.10 秒），之后 10 分钟的录制里一次都没有，说明都发生在启动阶段。指标只说明"有"，要知道在哪，用 JFR 录制。

### 3.2 录制

```bash
# 运行中的服务：录 10 分钟，pinning 阈值降到 1 ms（默认 20 ms）
jcmd <pid> JFR.start name=pinning settings=profile duration=10m filename=/tmp/pinning.jfr jdk.VirtualThreadPinned#threshold=1ms
jcmd <pid> JFR.check                       # 看录制状态
jcmd <pid> JFR.dump name=pinning filename=/tmp/pinning-now.jfr   # 不等结束，先导出当前内容
jcmd <pid> JFR.stop name=pinning
```

启动阶段的 pinning 要从启动就录：给 JVM 加 `-XX:StartFlightRecording=filename=/tmp/startup.jfr,settings=profile`（`bootRun` 时可以放进 `JAVA_TOOL_OPTIONS`，注意 Gradle 自己的 JVM 也会读到这个变量）。

### 3.3 分析

```bash
jfr summary /tmp/pinning.jfr | grep VirtualThread          # 各类事件的数量
jfr view pinned-threads /tmp/pinning.jfr                     # 按方法汇总：次数、最长、总时长
jfr print --events jdk.VirtualThreadPinned --stack-depth 20 /tmp/pinning.jfr   # 每次的原因和栈
```

也可以用 JDK Mission Control 打开 `.jfr` 文件。

运行中的服务没有抓到 pinning，下面用一个最小的例子演示输出。JDK 24 起（JEP 491）在 `synchronized` 里阻塞不再 pinning，仍会 pinning 的主要是：栈上有本地方法帧、正在执行类的静态初始化（`<clinit>`）。

```java
public class PinningDemo {
    static class SlowInit {
        static {
            try { Thread.sleep(java.time.Duration.ofMillis(50)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        static void touch() {}
    }
    static final Object LOCK = new Object();

    public static void main(String[] args) throws Exception {
        Thread.ofVirtual().name("pinned-by-clinit").start(SlowInit::touch).join();
        Thread.ofVirtual().name("synchronized-sleep").start(() -> {
            synchronized (LOCK) {
                try { Thread.sleep(java.time.Duration.ofMillis(50)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        }).join();
    }
}
```

```text
$ java -XX:StartFlightRecording=filename=pindemo.jfr,settings=profile PinningDemo.java
$ jfr view pinned-threads pindemo.jfr
Method                           Pinned Count Longest Pinning Total Time Pinned
-------------------------------- ------------ --------------- -----------------
PinningDemo$SlowInit.<clinit>()             1         50.7 ms           50.7 ms

$ jfr print --events jdk.VirtualThreadPinned pindemo.jfr
jdk.VirtualThreadPinned {
  duration = 50.7 ms
  blockingOperation = "LockSupport.park"
  pinnedReason = "VM call to PinningDemo$SlowInit.<clinit> on stack"
  carrierThread = "ForkJoinPool-1-worker-1" (javaThreadId = 31)
  eventThread = "pinned-by-clinit" (javaThreadId = 30, virtual)
  ...
}
```

只有 `<clinit>` 那次被记录；`synchronized` 里的 50 ms 睡眠没有事件。看 `pinnedReason` 和栈找到是哪段代码，常见的修法是把阻塞操作移出静态初始化或本地调用，或者这段工作改用平台线程。

### 3.4 k3d Pod（P9-T07 实测）

用 2.2 节的 JDK 临时容器执行 `jcmd`（只是一个短命的小 JVM，实测不必先扩容；同时开着 Arthas 时照 2.2 节先扩容）。文件写在服务容器的 `/tmp`，临时容器经 `/proc/1/root/tmp/` 读到：

```bash
kubectl -n ct-app exec $P -c jdk -- jcmd 1 JFR.start name=k3d duration=20s filename=/tmp/k3d.jfr
kubectl -n ct-app exec $P -c jdk -- jcmd 1 Thread.dump_to_file -format=json /tmp/threads.json
# 录完后取回本机（实测用 cat；服务镜像里没有 tar，kubectl cp 只能对临时容器用）
kubectl -n ct-app exec $P -c jdk -- cat /proc/1/root/tmp/k3d.jfr > k3d.jfr
jfr summary k3d.jfr
```

实测（order，20 秒）：文件 0.7 MB，`jdk.VirtualThreadPinned` 0 条。分析方法同 3.3 节。

另一种办法是在 Helm values 里给 JVM 加 `-XX:StartFlightRecording=...,filename=/tmp/x.jfr`，但要重启 Pod，现场就没了，一般不用。

## 4. 排查示例：订单卡在 SUBMITTING

**背景：** 订单冻结资金后进入 `submit_outbox`，order 的 `SubmitDispatchJob`（每 200 ms，每个实例都跑）认领后把订单置为 `SUBMITTING`，再 `POST /v2/orders`。结果只有三种：`ACCEPTED`、`REJECTED`、`UNKNOWN`（超时或 5xx，之后由恢复任务按 `client_order_id` 查询）。下单请求的超时是 5 秒，所以**正常情况下 SUBMITTING 不会超过 5 秒**；更久说明调用卡住了（超时没生效），或者实例在 SUBMITTING 之后死了（租约 60 秒到期后被另一个实例认领，直接转 `UNKNOWN`，不会重发）。

**复现：** 让 alpaca-mock 的每个 REST 请求慢 4 秒（低于 5 秒超时，所以订单会在 SUBMITTING 停 4 秒后成功），然后在交易页下一笔市价单：

```bash
curl -X POST localhost:8099/admin/faults -H 'Content-Type: application/json' -d '{"delay_ms":4000}'
# ……下单、排查……
curl -X DELETE localhost:8099/admin/faults
```

2026-12-10 04:51 UTC 实测：admin 市价买 0.0003 BTC，订单 580。

### 4.1 现象：哪些订单、停了多久

交易大盘的 "Order status distribution" 面板（`order_status_current{status="SUBMITTING"}`，每 15 秒刷新）能看到有订单停在 SUBMITTING；具体是哪些，查库：

```sql
SELECT id, user_id, status, updated_at, now() - updated_at AS stuck_for
FROM "order".orders WHERE status = 'SUBMITTING' ORDER BY updated_at;
```

实测：`580 | SUBMITTING | 04:51:11.42`。

### 4.2 日志：这笔订单经历了什么

Grafana Explore → Loki（日志里的 `order.id` 解析后是 `order_id`）：

```text
{service_name="order"} | json | order_id="580"
```

实测（时间、trace ID、消息）：

```text
04:51:11.394  5eb19cc6df3ae305b4ca6bcfc514b8bd  Order 580 placed: BUY MARKET BTC/USD (MANUAL) -> FUNDS_FROZEN
04:51:15.488  5eb19cc6df3ae305b4ca6bcfc514b8bd  Order 580 accepted by Alpaca as 52a22f02-... (PENDING_NEW)
04:51:15.491  5eb19cc6df3ae305b4ca6bcfc514b8bd  Order 580: trade update new APPLIED
04:51:15.496  5eb19cc6df3ae305b4ca6bcfc514b8bd  Order 580: trade update fill APPLIED
```

下单和"被 Alpaca 接受"之间隔了 4 秒，中间没有日志。还卡着的订单只会有第一行。

### 4.3 Trace：时间花在哪个调用上

日志行的 "View trace" 跳到 Tempo（或直接查 trace ID）。提交时接回了下单请求的 Trace（`orders.trace_parent`），所以一条 Trace 里能看到下单、风控、冻结和提交：

```text
order  http post /api/orders                    153 ms
order  crypto.risk.RiskService/Check             52 ms
ledger http post /internal/freezes               13 ms
order  order submit                            4076 ms
order    http post  (POST /v2/orders → localhost:8099, 200)   4019 ms
```

结论已经很明确：时间都在调用 Alpaca 上。慢于 1 秒的 Trace 会被 Collector 全部保留（尾部采样），所以这类问题一般都能找到 Trace。还卡着、没有结束的调用不会有 span，这时用下面的工具看现场。

### 4.4 Arthas：现场在做什么

先把命令挂上，再下单（或者等下一次提交）：

```bash
scripts/arthas.sh order -c "trace com.cryptotrading.order.service.impl.SubmitServiceImpl post -n 1" > trace.txt &
scripts/arthas.sh order -c "watch com.cryptotrading.order.service.impl.SubmitRecords markSubmitting '{params[0].id, params[0].status, params[0].clientOrderId, returnObj}' -n 1 -x 2" > watch.txt &
scripts/arthas.sh order -c "stack com.cryptotrading.order.service.impl.SubmitServiceImpl post -n 1" > stack.txt &
```

`trace`：`post()` 共 4025 ms，其中 `placeOrder()` 占 99.86%：

```text
`---ts=2026-12-10 13:51:11.467;thread_name=scheduling-1;id=125;is_daemon=true;...
    `---[4025.651084ms] com.cryptotrading.order.service.impl.SubmitServiceImpl:post()
        +---[0.00% 0.047958ms ] com.cryptotrading.order.service.impl.SubmitServiceImpl:request() #155
        +---[99.86% 4020.093292ms ] com.cryptotrading.alpaca.client.AlpacaTradingApi:placeOrder() #159
        +---[0.00% 0.079167ms ] com.cryptotrading.order.service.impl.OrderMetrics:submitted() #180
        +---[0.10% 4.013708ms ] com.cryptotrading.order.service.impl.SubmitRecords:accept() #183
        ...
```

`watch`：进入 SUBMITTING 的是哪笔订单、`client_order_id` 是什么（之后在 Alpaca 侧查它）：

```text
method=com.cryptotrading.order.service.impl.SubmitRecords.markSubmitting location=AtExit
ts=2026-12-10 13:51:11.464; [cost=8.772167ms] result=@ArrayList[
    @Long[580],
    @OrderStatus[SUBMITTING],
    @String[ct-580],
    @Boolean[true],
]
```

`stack`：调用来自 `SubmitDispatchJob.dispatch` → `dispatchDue` → `submit`（`TraceContinuation.inSpan` 接回 Trace、`LogFields.withOrderId` 设置日志字段），线程 `scheduling-1`，栈底是 `java.lang.VirtualThread.run`。

调用还没返回时，`trace` 不会有输出（它在方法结束时打印）。这时看线程转储：`scheduling-1` 是虚拟线程，Arthas `thread` 列表里没有，要用 `jcmd`：

```bash
jcmd <pid> Thread.dump_to_file -format=json /tmp/threads.json
```

实测（SUBMITTING 的那一刻抓取）：

```text
container: org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler$2@6f2c2278
scheduling-1  virtual=true  WAITING
  java.lang.VirtualThread.park
  ...
  java.util.concurrent.CompletableFuture.get
  org.springframework.http.client.JdkClientHttpRequest.executeInternal
  ...
  com.cryptotrading.alpaca.client.AlpacaAuthInterceptor.intercept
```

线程在等 HTTP 响应（JDK `HttpClient`）。如果它等的时间超过了 5 秒，说明超时没生效，要查 starter 的超时配置（`alpaca.timeouts.*`，下单默认 5 秒）和 Resilience4j；如果订单停在 SUBMITTING、却找不到正在提交它的线程，说明提交它的实例已经不在了，等租约到期由别的实例转为 `UNKNOWN`（订单卡在 UNKNOWN 有告警，P8-T08）。

### 4.5 收尾

```bash
curl -X DELETE localhost:8099/admin/faults        # 清除故障
scripts/arthas.sh order -c 'stop'                 # 还原增强过的类，关闭 Arthas
```

实测中订单 580 在 04:51:15 被接受并成交（`FILLED`）。
