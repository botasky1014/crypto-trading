# P0 环境与工程骨架

**目标：** 准备本机环境，搭好 Gradle 多项目骨架和本地中间件，验证 Spring Cloud Alibaba 与 Boot 4.1 的兼容性，并让第一个服务的指标出现在 Grafana 中。

**前置条件：** 无。

**阶段结束时能看到：**
- `./gradlew build` 全部通过；
- Nacos 控制台中看到示例服务 `hello` 已注册，修改 Nacos 配置后服务实时生效；
- Grafana（http://localhost:3000）"服务实例"大盘（英文标题 `Service Instances`）中看到 `hello` 的 JVM 内存、GC、线程数。

**需要的 Compose profile：** `core`、`obs`

---

## P0-T01 本机环境准备

**目标：** 确认本机工具齐全，Docker Desktop 资源设置合理。

**实现要点：**
- 编写 `scripts/doctor.sh`，逐项检查并打印 OK / 缺失：git、jq、curl、Docker（引擎可连接、架构为 arm64）、Docker Desktop 分配内存 ≥ 10GB、Node.js ≥ 22.12、pnpm（corepack）、可用磁盘 ≥ 30GB。
- 不检查 JDK：JDK 由 Gradle Toolchain 自动下载。
- 在 `docs/setup/macos.md` 中写明：Docker Desktop 设置（内存 10GB、Swap 2GB、CPU 6）；IntelliJ 设置（Project SDK 选 Temurin 25、Gradle JVM 选 Temurin 25、启用 Annotation Processing）；corepack 启用命令。

**产出：** `scripts/doctor.sh`、`docs/setup/macos.md`

**验证：**
```bash
scripts/doctor.sh
```
预期：每项均为 OK；缺失项给出安装提示。

**Checklist：**
- [x] `doctor.sh` 可执行并覆盖上述全部检查项
- [x] 在本机运行全部 OK（如有缺失，提示用户安装后重跑）
- [x] `docs/setup/macos.md` 写清 Docker Desktop 与 IntelliJ 设置

---

## P0-T02 仓库初始化

**目标：** 建立仓库基本结构和文档位置。

**实现要点：**
- `git init`，默认分支 `main`。
- `.gitignore`：Gradle、IntelliJ（保留 `.run/`）、macOS、Node、`.env.local`、`*.local.yaml`。
- `.editorconfig`：UTF-8、LF、Java 4 空格、前端 2 空格。
- 目录：`docs/`（放入 design.md、plan.md、plans/）、`docs/verification/`、`scripts/`、`deploy/compose/`、`http/`、`.run/`。
- `README.md`：项目一句话介绍、文档索引、快速开始（指向 `docs/setup/macos.md`）。

**产出：** 上述文件和目录

**验证：**
```bash
git status && tree -L 2 -a -I '.git'
```
预期：目录结构与上述一致；`.env.local` 被忽略（创建一个空文件后 `git status` 不显示）。

**Checklist：**
- [x] `.gitignore` 忽略 `.env.local`
- [x] design.md、plan.md、plans/ 已放入 `docs/`
- [x] 已给出首个提交的建议提交信息（由用户手动提交）

**说明：** Git 不跟踪空目录，所以 `docs/verification/`、`deploy/compose/`、`http/`、`.run/` 里放了 `.gitkeep`，等目录里有真实文件后再删。本机没有装 `tree`，验证时可以 `brew install tree`，或者用 `find . -maxdepth 2 -not -path './.git*' | sort` 代替。

---

## P0-T03 Gradle 多项目骨架

**目标：** 建好构建骨架：Wrapper、版本目录、约定插件、版本平台。

**实现要点：**
- Gradle Wrapper 使用 9.x 最新稳定版（≥ 9.1）。
- `settings.gradle`：`includeBuild('build-logic')`；启用 foojay-resolver 插件；`include` 暂时只有 `platform`。
- `gradle.properties`：开启构建缓存、配置缓存、并行构建；JVM 内存参数适配 16GB 机器（`-Xmx2g`）。
- `gradle/libs.versions.toml`：Spring Boot 4.1.x、Spring Cloud 2025.1.x、Spring Cloud Alibaba 2025.1.0.0、MyBatis-Plus（Boot 4 starter）、以及本阶段用到的插件版本。全部取各自**当前最新稳定版**，并在文件中注释版本来源（Maven Central 或官方发布页）。
- `platform/build.gradle`（`java-platform`）：导入 Boot、Spring Cloud、SCA、MyBatis-Plus 四个 BOM，确保 Spring Cloud 使用 2025.1.x 最新版。注意：Gradle 的 `platform(...)` 与 Maven 不同，**BOM 的书写顺序不影响结果**，同一个库有多个版本时默认选最高的。所以要检查的是实际解析出的版本（用 `dependencyInsight`），而不是 BOM 的顺序；需要强制版本时用 `enforcedPlatform(...)` 或 `strictly`。
- `build-logic`（Groovy 预编译脚本插件）：
  - `crypto-trading.java-conventions`：Java Toolchain 25（Temurin）、`-parameters`、UTF-8、依赖 `platform`。
  - `crypto-trading.spring-service`：在 java-conventions 基础上应用 Spring Boot 插件。
  - `crypto-trading.test-conventions`：JUnit Platform；JVM Test Suite 定义 `test`、`integrationTest` 两个套件（`contractTest` 在 P5 加入）。

**产出：** `settings.gradle`、`build.gradle`、`gradle.properties`、`gradle/`、`build-logic/`、`platform/`

**验证：**
```bash
./gradlew build
./gradlew :platform:dependencies --configuration classpath | head -40
./gradlew javaToolchains
```
预期：构建成功；依赖输出中 Spring Boot 为 4.1.x、Spring Cloud 为 2025.1.x；Toolchain 列表中有 Temurin 25。

**停止条件：** 任一 BOM 的目标版本在 Maven Central 不存在，或 SCA BOM 强制把 Spring Cloud 降级。

**Checklist：**
- [x] Wrapper 版本 ≥ 9.1
- [x] 版本目录中每个版本都注明来源
- [x] 三个约定插件可被子项目应用
- [x] `platform` 中 Spring Cloud 版本为 2025.1.x 最新
- [x] `./gradlew build` 通过，配置缓存无警告

**说明（2026-11-21 完成时）：**
- 选定版本：Gradle 9.9.2（Wrapper 带 `distributionSha256Sum` 校验）、Spring Boot 4.1.3、Spring Cloud 2025.1.5、Spring Cloud Alibaba 2025.1.0.0、MyBatis-Plus 3.5.18.1、foojay-resolver 1.0.0。start.spring.io 显示 Spring Cloud 2025.1.x 兼容 Boot `>=4.0.0 and <4.2.0-M1`。
- 验证命令原来写的是 `--configuration apiElements`。`java-platform` 的 `apiElements` 是只供消费的配置，报告里显示 "No dependencies"，所以改用可解析的 `classpath`。
- 子项目里实际解析出的 `spring-cloud-commons` 是 5.0.5，和 Spring Cloud 2025.1.5 BOM 声明的一致，说明 SCA BOM 没有把 Spring Cloud 降级。（SCA 2025.1.0.0 的 BOM 本身也没有导入 Spring Cloud BOM；而且按 Gradle 的规则，它就算写了旧版本也会输给更高的版本。）JUnit 6.0.3 由 Boot BOM 管理。
- 本阶段 `settings.gradle` 只 include 了 `platform`。约定插件是用一个临时子项目验证的：同时应用三个插件，引入 Nacos Discovery 和 MyBatis-Plus starter，`build integrationTest` 通过，测试运行在 Temurin 25 上。临时子项目验证完已删除。
- `spring-service` 同时应用了 `java-conventions` 和 `test-conventions`，服务模块只写 `id 'crypto-trading.spring-service'` 就行。库模块按需应用 `java-conventions`，要测试的话再加 `test-conventions`。
- Gradle Daemon 用本机默认的 JDK 运行（本机是 JDK 27，Gradle 9.8 起支持）。编译和测试一律走 Toolchain（Temurin 25），首次构建时由 foojay 自动下载。

---

## P0-T04 Compose `core` 中间件

**目标：** 一条命令启动 PostgreSQL（含 TimescaleDB）、Redis、Nacos、Vault。

**实现要点：**
- `deploy/compose/docker-compose.yml`，按 profile 组织；本任务只实现 `core`：PostgreSQL 18 + TimescaleDB、Redis 8、Nacos 3.x（单机模式，开启鉴权；控制台端口 8849）、Vault（dev 模式）。Keycloak 在 P1 加入。
- 所有镜像固定到具体版本标签，并确认支持 `linux/arm64`。
- 内存限制按 design.md 10.1：PostgreSQL `shared_buffers=128MB`、Redis `maxmemory 128mb`、Nacos 堆 384MB。
- PostgreSQL 初始化脚本 `deploy/compose/postgres/init/`：创建各服务的数据库用户和 schema（account、market、order、ledger、strategy、audit、keycloak、apicurio），并启用 `timescaledb` 扩展（仅 market schema 使用）。
- Nacos 使用 PostgreSQL 还是内置存储：使用 Nacos 单机模式内置存储（减少依赖）；数据目录挂载卷。
- 所有服务都配置健康检查。
- `scripts/dev.sh`：`up <profiles...>`、`down`、`ps`、`stats`（`docker stats --no-stream`）、`logs <service>`、`reset`（删除卷，执行前要求确认）。
- 密码、令牌放在 `.env.local`：仓库提供 `.env.example` 列出所有键，`dev.sh up` 为缺少的键生成随机值，不改已有的值。

**产出：** `deploy/compose/docker-compose.yml`、`deploy/compose/postgres/init/*.sh`、`scripts/dev.sh`、`.env.example`

**验证：**
```bash
scripts/dev.sh up core
scripts/dev.sh ps                                                                   # 全部 healthy
docker exec crypto-trading-postgres-1 psql -U postgres -d crypto -c '\dn'           # 看到各服务 schema
docker exec crypto-trading-postgres-1 psql -U postgres -d crypto -c "select extversion from pg_extension where extname='timescaledb'"
scripts/dev.sh stats
```
浏览器打开 http://localhost:8849 登录 Nacos 控制台（用户 `nacos`，密码为 `.env.local` 中的 `NACOS_ADMIN_PASSWORD`）。

预期：4 个容器全部 healthy；schema 齐全；TimescaleDB 扩展可用；总内存占用约 1.3GB 以内。

**停止条件：** 找不到同时支持 PostgreSQL 18、TimescaleDB 和 arm64 的镜像；或 Nacos 3.x 没有 arm64 镜像。报告可选的替代版本。

**Checklist：**
- [x] 镜像全部固定版本且为 arm64
- [x] 健康检查全部通过
- [x] 各服务数据库用户只能访问自己的 schema（用 `account` 用户访问 `order` schema 应被拒绝）
- [x] Nacos 控制台可登录
- [x] `dev.sh` 各子命令可用
- [x] 内存占用记录到 `docs/verification/memory.md`

**说明（2026-11-23 完成时）：**
- 镜像：`timescale/timescaledb:2.32.1-pg18`（PostgreSQL 18.7；用非 `-oss` 版本，因为需要连续聚合）、`redis:8.8.4-alpine`、`nacos/nacos-server:v3.3.0`、`hashicorp/vault:2.2.2`，均有 `linux/arm64`。端口只绑定 `127.0.0.1`。
- **Nacos 控制台端口改为 8849（已与用户确认）。** Nacos 3.x 把控制台拆成单独的应用，默认端口 8080，与 gateway 冲突；8848 只提供 API，打开 `/nacos` 只显示提示。已同步更新 plan.md §4 和 design.md 10.6。首次启动时 `dev.sh` 通过 API 设置 `nacos` 用户的密码（Nacos 3 没有默认密码）。
- 初始化脚本是 `10-service-schemas.sh` 而不是 `.sql`：各服务用户的密码来自环境变量，需要用 psql 变量传入。脚本按文件单独挂载，因为镜像自带的 TimescaleDB 初始化脚本也在 `/docker-entrypoint-initdb.d/` 里。
- 权限：每个服务用户只拥有自己的 schema，`search_path` 指向自己的 schema；`public` schema 只给 `market` 使用（TimescaleDB 扩展装在 `public`）；数据库 `crypto` 和 `postgres` 都收回了 PUBLIC 的 CONNECT。实测 `account` 访问 `order` schema、在 `public` 建表、连接 `postgres` 库都被拒绝；`market` 能创建超表。
- Redis 使用 `noeviction`：令牌桶、锁、租约不能被悄悄淘汰。开启 AOF。
- 验证命令原来用宿主机的 `psql`，本机没有安装，而且 `\dn` 没带 `-d crypto` 时看的是 `postgres` 库，所以改成 `docker exec` 进容器执行；`docker compose ps` 也改为 `dev.sh ps`（compose 文件要求的变量来自 `.env.local`）。
- Nacos 内存比估算高约 10%，调优过程见 `docs/verification/memory.md`。

---

## P0-T05 公共库：common-core、common-web、架构规则

**目标：** 建立后续所有服务共用的基础库和架构约束。

**实现要点：**
- `libs/common-core`：
  - 金额工具 `Money` / `Decimals`：基于 `BigDecimal`，提供按"最小单位"舍入（向下）、比较、校验非负；单元测试覆盖舍入边界。
  - 统一错误码枚举基类和业务异常基类。错误码是稳定的英文大写下划线编码，异常信息只用英文；后端不做国际化，由前端按错误码翻译（design.md 12.4）。
- `libs/common-web`：
  - 全局异常处理，统一返回 RFC 9457 Problem Details（含 `code`、`traceId` 字段；`title`、`detail` 只用英文）。
  - Jackson 3 配置：`BigDecimal` 序列化为字符串、不使用科学计数法；时间为 ISO-8601 UTC。
  - API 版本化配置（请求头 `API-Version`）。
- `libs/architecture-rules`：用 ArchUnit 实现 design.md 11.2 的通用规则（调用方向、`@Transactional` 只在 `service.impl`、`model` 纯净、禁止 `double`/`float` 表示金额字段——按字段名 `amount|qty|price|notional|balance|fee` 判断），提供给各服务的测试直接引用。
- `test-conventions` 插件中让所有服务的 `test` 套件自动依赖 `architecture-rules`。

**产出：** `libs/common-core`、`libs/common-web`、`libs/architecture-rules`

**验证：**
```bash
./gradlew :libs:common-core:test :libs:common-web:test :libs:architecture-rules:test
```
预期：全部通过。`architecture-rules` 自带一组反例测试（故意违反规则的样例类），证明规则能拦住违规代码。

**Checklist：**
- [x] 金额舍入测试覆盖 0、最小单位、超出精度、负数
- [x] Problem Details 格式有测试
- [x] `BigDecimal` JSON 序列化为字符串有测试
- [x] 每条 ArchUnit 规则都有一个反例测试

**说明（2026-11-23 完成时）：**
- 版本：新增 ArchUnit 1.5.1（`libs.versions.toml`）。它不在任何导入的 BOM 里，所以在 `platform` 中用 `constraints` 管理版本。只用 `archunit` 核心库，不用 `archunit-junit5` 测试引擎：规则在普通 JUnit 测试中用 `rule.check(classes)` 执行，避开测试引擎与 JUnit 6 的兼容问题。
- `common-core`（纯 Java，无 Spring 依赖）：
  - `Decimals.roundDown(value, increment)`：舍入到最小单位的整数倍，**向零截断**（负数也是向零，绝对值不会变大），结果的小数位数与最小单位一致；支持非 10 的幂的最小单位（如 5、0.25）。另有 `requireNonNegative`、`requirePositive`、`isMultipleOf`，以及按数值比较、忽略小数位数的 `eq/gt/ge/lt/le`。
  - `Money`（资产 + 金额）：按数值判等（`1.0 USD` 等于 `1.00 USD`），不同资产之间不能运算。
  - 错误码：Java 枚举不能继承基类，所以"错误码枚举基类"实现为接口 `ErrorCode`。各服务用枚举实现它，枚举常量名就是错误码，`title` 默认由错误码生成（`INSUFFICIENT_PLATFORM_FUNDS` → `Insufficient platform funds`）。通用错误码在 `CommonErrorCode` 中。业务异常基类是 `BusinessException`，可以用 `withProperty` 附加机器可读字段，这些字段会出现在 Problem Details 中，供前端填充翻译文案。
- `common-web`（Boot 自动配置，服务只需加依赖）：
  - `ProblemDetailsExceptionHandler`：所有异常都返回 `application/problem+json`，带 `code`、`traceId`、`instance` 字段。`type` 省略，按 RFC 9457 等同于 `about:blank`。参数校验失败返回 `VALIDATION_FAILED`，并附 `errors: [{field, code}]`，其中 `code` 是约束名（如 `NotBlank`）。未知异常返回 `INTERNAL_ERROR` 和通用 detail，不泄露异常信息，堆栈只写日志。
  - `traceId` 的来源依次是：MDC 的 `traceId`（P8 接入 Micrometer Tracing 后自动有值）、W3C `traceparent` 请求头、新生成的值。新生成的值会和错误日志一起记录。
  - Jackson 3：`BigDecimal` 输出为字符串、不用科学计数法，输入时字符串和数字都接受；无类型目标（`Map`）里的小数读成 `BigDecimal`；时间输出 ISO-8601 UTC，`OffsetDateTime` 也会换算到 UTC。这个定制器排在 Boot 自身定制器之前，服务里的 `spring.jackson.*` 配置仍然优先。
  - API 版本化：请求头 `API-Version`，不带时默认为 `1`；不带版本的接口对所有版本生效；未知版本返回 400 `UNSUPPORTED_API_VERSION`。
  - Spring MVC 依赖是 `compileOnly`，由服务自己引入 `spring-boot-starter-webmvc`。这样非 Servlet 模块（例如 WebFlux 的 gateway）引入 common-web 时，只会用到 Jackson 部分。
- `architecture-rules`：
  - 规则共 8 条：
    - 调用方向 3 条：controller 不依赖 mapper / client；service 不依赖 controller；mapper / client 不依赖 service / controller；
    - `@Transactional` 2 条：类级别、方法级别各一条，Spring 和 Jakarta 两种注解都检查；
    - `@Audited` 1 条：注解还不存在，暂时按简单类名匹配，P6 改为全限定名；
    - model 纯净 1 条；
    - 金额字段禁止 `double`/`float` 1 条：包括包装类和数组，字段名匹配不区分大小写。
  - 每条规则都有反例样本（`samples.bad.*`）和一个全部合规的样本模块（`samples.good`）。
  - design.md 11.2 的"服务隔离""模块隔离"与具体服务相关，到对应服务再加规则。
  - 服务的用法：在根包放 `class ArchitectureTest extends AbstractArchitectureTest {}`。`common-core` 和 `common-web` 已经这样接入。
- `test-conventions` 给除 `architecture-rules` 自身以外的所有模块的 `test` 套件加上 `architecture-rules` 依赖，同时给所有测试套件加上 AssertJ。
- 测试时 JVM 会打印 `Sharing is only supported for boot loader classes...` 警告。这是 Mockito（随 `spring-boot-starter-test` 引入）动态加载 agent 导致的，不影响结果。

---

## P0-T06 示例服务 hello 与版本兼容性验证（design.md Q1 / A4）

**目标：** 用一个最小服务验证 Boot 4.1 + Spring Cloud 2025.1.x + Spring Cloud Alibaba 2025.1.0.0 能一起工作。

**实现要点：**
- `services/hello`（临时服务，P1-T09 删除），按 design.md 11.1 的目录结构：`controller/`、`service/`、`service/impl/`、`model/dto/`、`config/`。
- 接口：`GET /hello` 返回 Nacos 配置项 `hello.greeting` 的当前值。
- 接入 Nacos Discovery 与 Nacos Config（`spring.config.import=nacos:hello.yaml`，命名空间 `dev`）。
- 虚拟线程开启。
- 测试根包放 `ArchitectureTest extends AbstractArchitectureTest`（P0-T05），检查 design.md 11.2 的规则。
- IntelliJ 运行配置 `.run/hello.run.xml`。
- `http/hello.http`。

**产出：** `services/hello`、`.run/hello.run.xml`、`http/hello.http`

**验证：**
```bash
./gradlew :services:hello:bootRun
curl -s localhost:8090/hello
```
1. Nacos 控制台"服务列表"中看到 `hello`，状态健康。
2. 在 Nacos 控制台把 `hello.yaml` 中的 `hello.greeting` 改为新值，不重启服务，再次 `curl` 看到新值。
3. 启动日志中没有 Spring Cloud 兼容性校验失败。

**停止条件（重要）：** 出现以下任一情况，**停止 P0 后续任务**，向用户报告错误信息、尝试过的办法，以及可选方案（例如退回 Boot 4.0.x、等待 SCA 新版、关闭兼容性校验后手工验证）：
- 应用启动失败或兼容性校验报错；
- 服务无法注册到 Nacos；
- 配置无法动态刷新。

**Checklist：**
- [x] 目录结构符合 design.md 11.1
- [x] 注册成功
- [x] 配置动态刷新成功
- [x] 在 `docs/verification/compatibility.md` 记录实际版本组合与结论（对应 design.md Q1）

**说明（2026-11-23 完成时）：**
- **结论：兼容，没有触发停止条件。** Boot 4.1.3 + Spring Cloud 2025.1.5 + SCA 2025.1.0.0（Nacos 客户端 3.1.1）连 Nacos 服务端 3.3.0，启动、注册、动态刷新都正常，启动日志里没有 Spring 或 Nacos 的 WARN / ERROR（只有 nacos-client 内部用到 `sun.misc.Unsafe` 时 JDK 打印的提示，见 compatibility.md）。另外用错误的版本范围启动了一次，确认 Spring Cloud 兼容性校验确实在运行。版本组合和验证过程见 `docs/verification/compatibility.md`。
- 目录：`controller/`、`service/` + `service/impl/`、`model/dto/`、`config/`。`GET /hello` 返回 `{"greeting": "..."}`（`GreetingResponse`）。配置项绑定在 `config/HelloProperties`，它是普通的可变类而不是 record：Spring Cloud 刷新配置时靠 setter 重新绑定，record 不会更新。
- **Nacos 初始配置。** 设计里规定的 `deploy/nacos/`（design.md 11）在本任务建立，按 `deploy/nacos/<命名空间>/<Data ID>` 存放。`scripts/dev.sh up core` 在 Nacos 就绪后创建缺少的命名空间（`dev`），并发布 Nacos 中**还不存在**的配置，已存在的不覆盖（之后的修改都在 Nacos 里做）。重复执行不会有副作用。
- **本地密钥传给服务。** `crypto-trading.spring-service` 插件让 `bootRun` 读取根目录 `.env.local`，作为进程环境变量（已在环境中的变量优先）；同时给 `bootRun` 加上 `-Xmx256m -XX:+UseSerialGC`（design.md 10.1）。环境变量在**执行时**才解析：如果在配置阶段解析，环境会被存进配置缓存，之后命令行里设置的变量（例如 `NACOS_USERNAME=... ./gradlew ...bootRun`）和 `.env.local` 的修改都会被忽略。这个问题已实测：复用配置缓存时，命令行覆盖仍然生效。`.run/hello.run.xml` 是 Gradle 类型的运行配置，执行的就是 `bootRun`，所以 IntelliJ 里启动也能拿到密钥。
- **Nacos 账号（已与用户确认）。** 按最小权限分开账号，`scripts/dev.sh up core` 会幂等地创建用户、同名角色和权限，每次执行都把密码同步为 `.env.local` 中的值：
  | 账号 | 使用者 | 权限 | 密码键 |
  | --- | --- | --- | --- |
  | `nacos` | 人，控制台应急 | 管理员 | `NACOS_ADMIN_PASSWORD` |
  | `svc-dev` | 所有服务 | `dev:*:config/*` 只读，`dev:*:naming/*` 读写 | `NACOS_SERVICE_PASSWORD` |
  | `config-admin` | 只给 account 的配置管理接口（P6-T05） | `dev:*:config/*` 读写（P6-T05 收窄为白名单中 6 个 `dev:DEFAULT_GROUP:config/<Data ID>`） | `NACOS_CONFIG_ADMIN_PASSWORD` |
| `ops` | 人在 Nacos 控制台应急修改配置（P6-T05 新增） | `dev:*:config/*` 读写 | `NACOS_OPS_PASSWORD` |

  hello 默认用 `svc-dev`，可以用 `NACOS_USERNAME` / `NACOS_PASSWORD` 覆盖。用 nacos-client 3.1.1 实测：`svc-dev` 在 `dev` 中能读配置、能注册，但写配置被拒绝（`publishConfig` 返回 `false`；临时加上写权限后返回 `true`，证明是权限拦下的），访问其他命名空间返回 403，调用管理 API 也返回 403；`config-admin` 能读写配置，但不能注册服务（403）。所以 account 服务仍用 `svc-dev` 注册和读配置，只在写配置时用 `config-admin`。
  - Nacos 3.3 的权限资源格式是 `<命名空间>:<分组>:<类型>/<名称>`，支持 `*`。控制台只能按整个命名空间授权，细粒度的资源要通过 API 授予。
  - 用户、角色重复创建时返回 HTTP 500，所以脚本先查询列表再创建。
  - Nacos 3 删除了 v1 / v2 OpenAPI（`/nacos/v1/cs/configs`、`/nacos/v2/cs/config` 都返回 404）；`config-admin` 可以通过 `POST /nacos/v3/admin/cs/config` 写配置（已实测），P6-T05 用这个接口。
- 单元测试不连 Nacos：`@WebMvcTest` 中关闭 Nacos 配置与注册，并设置 `spring.config.on-not-found=ignore`，否则必选的 `nacos:hello.yaml` 导入会让测试上下文启动失败。服务本身仍然是必选导入，Nacos 不可用时启动失败。
- 验证中的"在 Nacos 控制台修改配置"用 Nacos 管理 API 完成（控制台调用的也是它），效果相同；控制台中也能看到 `hello` 服务和 `hello.yaml`。验证后已把 `hello.greeting` 恢复为初始值。
- `.run/`、`http/` 有了真实文件，删除了其中的 `.gitkeep`。

---

## P0-T07 最小可观测性：指标进入 Grafana

**目标：** 让服务指标从第一天起就能在 Grafana 里看到。

**实现要点：**
- `libs/common-observability` v0：引入 Actuator、Micrometer Prometheus；统一公共标签 `application`、`instance`；暴露 `health`、`info`、`prometheus` 端点；健康检查分组 `liveness`、`readiness`；结构化 JSON 日志（ECS 格式）。
- `hello` 依赖该库。
- Compose `obs` profile 本阶段只包含 **Prometheus 和 Grafana**（其余组件在 P8 加入），内存限制按 design.md 10.1。
- Prometheus 使用 `file_sd`：`deploy/compose/prometheus/targets/services.json` 列出 `host.docker.internal:<端口>`；本阶段只有 hello。
- Grafana 预置：Prometheus 数据源；"服务实例"大盘 v0（标题 `Service Instances`，面板名全部英文；按服务选择：JVM 堆 / 非堆、GC 次数与耗时、线程数、CPU、HTTP 请求量与延迟）。大盘 JSON 放在 `deploy/grafana/dashboards/`。
- Grafana 本阶段使用本地管理员账号（P1-T08 改为 Keycloak 单点登录）。

**产出：** `libs/common-observability`、Compose `obs`、`deploy/compose/prometheus/`、`deploy/grafana/`

**验证：**
```bash
scripts/dev.sh up core obs
./gradlew :services:hello:bootRun
curl -s localhost:8090/actuator/prometheus | head
for i in $(seq 1 50); do curl -s localhost:8090/hello >/dev/null; done
```
浏览器：http://localhost:9090/targets 中 hello 为 UP；http://localhost:3000 打开"服务实例"大盘（`Service Instances`），看到 hello 的 JVM 指标和刚才 50 次请求。

**Checklist：**
- [x] Prometheus 目标为 UP
- [x] 大盘以文件形式预置，重建容器后仍在
- [x] 日志为 JSON 格式
- [x] 内存占用更新到 `docs/verification/memory.md`

**说明（2026-11-24 完成时）：**
- 镜像：`prom/prometheus:v3.16.0`、`grafana/grafana:13.3.1`，均有 `linux/arm64`，端口只绑定 `127.0.0.1`。Grafana 管理员 `admin`，密码是 `.env.local` 的 `GRAFANA_ADMIN_PASSWORD`（`dev.sh up` 自动生成）；关闭注册、匿名访问和对外的更新检查，未登录访问接口返回 401。
- `common-observability` 通过 `EnvironmentPostProcessor`（`ObservabilityDefaults`）提供默认配置，优先级最低，服务自己的配置、Nacos、环境变量都能覆盖。服务只需加依赖：
  - 暴露 `health`、`info`、`prometheus` 三个端点，其余不暴露（`/actuator/env` 等返回 404）；
  - `management.endpoint.health.probes.enabled=true`：在 Kubernetes 之外也有 `liveness` / `readiness` 分组，Compose 和 k3d 用同一套探针；
  - 公共标签 `application`（`spring.application.name`）、`instance`（`<地址>:<端口>`，本地是 Spring Cloud 解析出的 IP，和注册到 Nacos 的地址一致）；`http.server.requests` 开启直方图分桶，大盘可以跨实例算 P50 / P99；
  - 控制台日志为 ECS JSON（`logging.structured.format.console=ecs`）。
  - Boot 4 把指标拆成了单独的模块，所以除了 `spring-boot-starter-actuator`，还要依赖 `spring-boot-starter-micrometer-metrics`；测试里要保留 Prometheus 端点需加 `@AutoConfigureMetrics`。
- **`instance` 标签与 Prometheus。** Prometheus 默认会用抓取地址（`host.docker.internal:8090`）覆盖 `instance`，所以 `services` 作业设置了 `honor_labels: true`，保留服务自己报的值。代价是 Prometheus 自己生成的 `up` 指标的 `instance` 仍是抓取地址，和服务指标不一样；大盘不用 `up`。Pod 的 `instance` 取值在 P9 再确认。design.md 9.2 的第三个公共标签 `namespace` 在 Compose 阶段没有意义，P9 接入 k3d 时加入。
- **日志中仍有少量非 JSON 行。** Nacos 客户端在加载 `nacos:` 配置导入时会打印几行日志，这时 Spring Boot 还没初始化日志系统，只能用默认格式输出；JDK 的 `sun.misc.Unsafe` 提示也不是 JSON（见 compatibility.md）。日志系统初始化之后全部是 JSON。P8 用 Alloy 采集日志时需要容忍这几行。
- 内存：Grafana 13 启动后 anon 约 240 MiB，打开大盘后约 350 MiB，原定的 384 MiB 上限余量不够，提高到 512 MiB；Prometheus 约 50 MiB。读数和"`docker stats` 含页缓存"的说明见 `docs/verification/memory.md`。
- Prometheus：`file_sd` 读取 `deploy/compose/prometheus/targets/*.json`，30 秒刷新，新增服务不用重启；保留 2 天；`GOMEMLIMIT=320MiB`。
- Grafana：数据源和大盘都从仓库预置（`deploy/grafana/provisioning/`、`deploy/grafana/dashboards/`），大盘挂载到 `/etc/grafana/dashboards`，和数据卷分开；界面上的修改不会写回文件，要改大盘就改 JSON。默认首页就是 `Service Instances`。
- `Service Instances` 大盘 v0：变量 `Service`（`application`）和 `Instance`（可多选）；分区 Summary（实例数、运行时长、启动时间、堆使用率）、CPU、JVM memory（堆 / 非堆及各内存池）、Garbage collection、Threads、HTTP（请求量和 P50 / P99，排除 `/actuator`）。虚拟线程数、连接池、重启次数等面板在 P8 补齐。
- 验证：Prometheus 中 `services` 作业的 hello 目标为 `up`；50 次请求后 `http_server_requests_seconds_count{uri="/hello"}` 为 50；把大盘的每个查询代入 `application="hello"` 后在 Prometheus 中执行，全部有数据；删除 Grafana 容器**和数据卷**后重新启动，大盘仍然存在（重新从文件预置）。

---

## P0-T08 代码质量工具

**目标：** 把格式、静态检查、覆盖率接入构建，从第一行代码开始执行。

**实现要点：**
- 在 `crypto-trading.java-conventions` 中加入：Spotless（Palantir Java Format）、Error Prone + NullAway（以 JSpecify 注解为准，只检查 `com.cryptotrading` 包）、JaCoCo（`test` 和 `integrationTest` 合并报告）。
- Lombok 与 MapStruct 注解处理器及 `lombok-mapstruct-binding` 的配置也放在这里（本阶段还没有使用，配置好即可）。
- `./gradlew build` 包含 `spotlessCheck`。
- 中文检查（design.md 12.4）：`scripts/check-no-chinese.sh` 扫描 `git ls-files` 列出的全部文件，发现中文字符（CJK 统一表意文字和中文标点）就打印"文件:行号"并以非 0 退出。例外只有 `*.md` 和 `web/src/locales/zh-CN.*`。根项目注册 `checkNoChinese` 任务调用该脚本，并挂到 `check` 上，使 `./gradlew build` 包含此检查；CI 随 `build` 一起执行。

**产出：** 更新后的 `build-logic`、`scripts/check-no-chinese.sh`、根 `build.gradle`

**验证：**
1. 故意在 hello 中写一段格式错误的代码，`./gradlew build` 失败并提示运行 `spotlessApply`；运行后通过。
2. 故意写一个可能返回 null 却未标注的方法，NullAway 报错；修复后通过。
3. `./gradlew jacocoTestReport` 生成报告，打开 `build/reports/jacoco/` 查看。
4. 故意在 hello 的注释里写一个中文字符，`./gradlew build` 失败并指出文件和行号；删除后通过。

**Checklist：**
- [x] 格式错误会导致构建失败
- [x] NullAway 生效
- [x] 覆盖率报告可生成
- [x] 中文检查生效（`zh-CN` 语言包和 Markdown 除外）
- [x] 验证用的错误代码已删除

**说明（2026-11-24 完成时）：**
- 版本（`libs.versions.toml`，均注明来源）：Spotless Gradle 插件 8.12.0、Palantir Java Format 2.103.0、Error Prone 2.53.0（Gradle 插件 `net.ltgt.errorprone` 5.2.0）、NullAway 0.14.4、JaCoCo 0.8.16、MapStruct 1.6.3（1.7 仍是 Beta）、lombok-mapstruct-binding 0.2.0。Lombok 1.18.48 和 JSpecify 1.0.1 由 Boot BOM 管理；其余库版本在 `platform` 中用 `constraints` 管理。
- **Gradle Daemon 改为 Temurin 25。** Spotless 在 Daemon 进程里运行 Palantir Java Format，而它依赖 javac 内部 API：在本机 JDK 27 上报 `NoSuchFieldError: JCCompilationUnit ... endPositions`，2.103.0 已是最新版。所以用 `./gradlew updateDaemonJvm --jvm-version=25 --jvm-vendor=adoptium` 生成 `gradle/gradle-daemon-jvm.properties`，让 Daemon 也用 Temurin 25（缺少时由 Gradle 自动下载）。这改变了 P0-T03 说明中"Daemon 用本机默认 JDK"的做法；编译、测试仍走 Toolchain，和以前一样。
- `crypto-trading.java-conventions`：
  - Spotless：只格式化 `src/*/java/**/*.java`，Palantir 格式 + 删除行尾空格 + 文件末尾换行。格式不对时 `spotlessCheck` 失败并提示 `Run './gradlew spotlessApply'`。接入时对已有代码执行了一次 `spotlessApply`，只有换行调整。
  - Error Prone：默认规则，ERROR 级问题使构建失败，WARNING 只提示；生成代码不检查。
  - NullAway：ERROR 级；`AnnotatedPackages=com.cryptotrading`（只检查本项目的包），`JSpecifyMode=true`，可空用 `org.jspecify.annotations.Nullable` 标注，没标注的就是非空。**只检查生产代码**，测试代码不跑 NullAway（Mockito、`@Autowired` 字段等会产生大量误报），Error Prone 的其他规则在测试代码中照常执行。
  - 接入时修复了已有代码中的问题：`BusinessException` 的 `cause` 参数、`TraceIds.resolve` 的参数、`ProblemDetailsExceptionHandler` 的几个方法（返回值与 Spring 基类一致，标为 `@Nullable`）。`DecimalsTest` 里故意演示 `BigDecimal.equals` 陷阱的测试加了 `@SuppressWarnings("BigDecimalEquals")`。
  - Lombok：`compileOnly` + 注解处理器；MapStruct：只配置注解处理器和 `lombok-mapstruct-binding`，用到 MapStruct 的模块自己加 `implementation 'org.mapstruct:mapstruct'`。原本想全局加 `-Amapstruct.unmappedTargetPolicy=ERROR`，但没有 `@Mapper` 的模块里 javac 会警告"没有处理器识别该选项"，所以放到第一个使用 MapStruct 的模块再加。根目录 `lombok.config`：`lombok.addLombokGeneratedAnnotation = true`，让 JaCoCo 忽略 Lombok 生成的代码。
  - Lombok 在 javac 中使用 `sun.misc.Unsafe`，JDK 25 每次编译都会打印弃用提示，所以给编译进程加了 `--sun-misc-unsafe-memory-access=allow`，避免真正的编译警告被淹没。
- `crypto-trading.test-conventions`：应用 `jacoco`；`jacocoTestReport` 汇总 `build/jacoco/` 下所有已运行套件的数据（`test`、`integrationTest`），输出 HTML 和 XML。要看合并结果，执行 `./gradlew test integrationTest jacocoTestReport`。各测试套件也可以用 Lombok。
- 中文检查：`scripts/check-no-chinese.sh` 用 perl 实现（macOS 和 CI 的 Linux 都有，不依赖 GNU grep）。扫描范围是 `git ls-files --cached --others --exclude-standard`：除了已跟踪的文件，还包括**新建但还没 `git add` 的文件**，这样提交前就能发现问题。跳过二进制文件和已删除的文件。根项目的 `checkNoChinese`（`Exec`）挂在 `check` 上。
- 验证：
  1. 把 `GreetingServiceImpl` 中的 `currentGreeting()` 写成 `currentGreeting(  )   {`：`spotlessJavaCheck` 失败，显示差异并提示 `Run './gradlew spotlessApply'`；执行后文件恢复原样，构建通过。
  2. 新增一个可能返回 `null` 但未标注的方法：`[NullAway] returning @Nullable expression from method with @NonNull return type`，构建失败；加上 `@Nullable` 后通过。
  3. `./gradlew jacocoTestReport` 为 5 个模块生成 `build/reports/jacoco/test/html/index.html`；行覆盖率：architecture-rules 97%、common-core 88%、common-observability 100%、common-web 96%、hello 88%。
  4. 在注释里写入中文：`checkNoChinese` 失败，输出 `services/hello/.../GreetingServiceImpl.java:19: ...`；删除后通过。另外验证了例外：`web/src/locales/zh-CN.json` 含中文时通过，`en-US.json` 含中文时失败；docs 下的 Markdown 本来就含中文，检查通过。
  - 验证用的代码已全部恢复，`git status` 中 hello 没有改动。

---

## P0-T09 持续集成

**目标：** 推送后由 GitHub Actions 自动构建和测试。

**实现要点：**
- `.github/workflows/ci.yml`：触发于 push 和 pull_request；Temurin 25；Gradle 缓存（`gradle/actions/setup-gradle`）；运行 `./gradlew build integrationTest`；上传测试和覆盖率报告。
- 集成测试使用 Testcontainers，在 GitHub 托管的 Linux 运行器上可直接运行 Docker。
- 只做构建与测试；镜像构建和推送在 P9 加入。

**产出：** `.github/workflows/ci.yml`

**验证：**
1. 本地用 `actionlint` 检查工作流文件无错误。
2. 告诉用户：推送到 `<github-owner>/crypto-trading` 后，在 GitHub Actions 页面确认工作流通过。

**Checklist：**
- [x] `actionlint` 无错误
- [x] 用户推送后工作流通过（由用户确认，2026-11-24）

**说明（2026-11-24 完成时）：**
- 运行器 `ubuntu-24.04`，超时 30 分钟，`permissions: contents: read`；同一分支或 PR 有新的运行时取消旧的。
- Action 全部固定到 commit SHA，注释里写明对应的版本（2026-11-24 查到的最新版）：`actions/checkout` v7.0.1、`actions/setup-java` v6.3.0（Temurin 25）、`gradle/actions/setup-gradle` v6.4.1、`actions/upload-artifact` v7.0.2。固定 SHA 是为了防止标签被改指向别的代码；升级时同时改 SHA 和注释。
- `setup-gradle` 设置了 `cache-provider: basic`：它的默认值 `enhanced` 是 Gradle 公司的商业缓存服务，有单独的使用条款，这里改用基于 GitHub Actions 缓存的开源实现。只有 `main` 写缓存，其他分支和 PR 只读。`setup-gradle` 默认还会校验 Gradle Wrapper jar 的校验和。
- 执行 `./gradlew build integrationTest jacocoTestReport --continue`：`build` 已包含单元测试、ArchUnit、Spotless、Error Prone / NullAway 和中文检查；加 `jacocoTestReport` 才会生成覆盖率报告；`--continue` 让所有失败的模块都显示出来。CI 上没有 `.env.local`，构建和测试不需要它。
- 测试报告（`build/reports/tests/`、`build/test-results/`）和覆盖率报告（`build/reports/jacoco/`）分成两个 artifact 上传，保留 14 天；构建失败时也上传（`!cancelled()`）。
- Gradle Daemon（`gradle/gradle-daemon-jvm.properties`）和 Toolchain 都能直接用 `setup-java` 装好的 Temurin 25，不需要额外下载。
- 验证：本机用 Homebrew 安装 actionlint 1.7.12，`actionlint` 对 `ci.yml` 报 0 个错误（同时用 shellcheck 检查了 `run` 脚本）；故意把运行器写成不存在的 `ubuntu-2404`，actionlint 能报出来。本机执行与 CI 相同的命令（加 `--rerun-tasks`）构建成功，5 个模块都生成了测试和覆盖率报告；目前还没有集成测试，`integrationTest` 均为 `NO-SOURCE`。`gradlew` 和 `scripts/*.sh` 在 git 中都是可执行权限（`100755`），Linux 运行器上能直接执行。
- 用户推送后确认：GitHub Actions 上的 `CI` 工作流通过（2026-11-24）。

---

## P0-T10 阶段收尾：内存实测

**目标：** 记录本阶段的实际内存占用，为后续阶段提供依据（design.md Q10）。

**实现要点：**
- 启动 `core` + `obs` + hello，记录 `scripts/dev.sh stats` 与 hello 进程内存。
- 与 design.md 10.1 的估算值对比，写入 `docs/verification/memory.md`。

**验证：** `docs/verification/memory.md` 中有实测表格。

**停止条件：** 实测值比估算高出 30% 以上，向用户报告并给出调整建议（降低堆大小、减少组件或提前使用备用 EC2）。

**Checklist：**
- [x] 实测表格完成
- [x] 与估算的差异已说明

**说明（2026-11-24 完成时）：**
- 6 个容器连续运行约 3 小时后测量，hello 预热 1,000 次请求，再每分钟读一次、共 4 次，读数稳定。表格和分析见 `docs/verification/memory.md` 的"P0-T10"一节。从 P0-T07 起表格同时记录 `docker stats`（含可回收的页缓存）和 cgroup `anon`（进程真实占用）两种口径。
- 结果：P0 运行的组件合计 1,335 MiB（`docker stats`）/ 984 MiB（anon），估算约 1.65 GB，低 21% / 42%；可观测性目前只有 2 个组件，约 446 MiB，占 1.3 GB 预算的 1/3。
- **停止条件：用户确认不算触发（2026-11-24）。** 合计没有超出；按单个组件、`docker stats` 口径 Nacos +38%、Vault +32%，但 Vault 几乎全是页缓存（进程只用 8 MiB），Nacos 的真实占用 712 MiB，比估算 0.6 GB 高 16%。按用户决定修正了 design.md 10.1：Nacos 改为 0.75 GB，合计约 8 GB，增加"P0 实测"列和测量口径说明；Q10 记录了结论。

---

## P0 阶段验收

- [x] `./gradlew build` 通过
- [x] `scripts/dev.sh up core obs` 后全部容器 healthy
- [x] hello 注册到 Nacos，配置动态刷新生效
- [x] Grafana"服务实例"大盘显示 hello 的指标
- [x] 兼容性结论已记录（Q1），若不兼容已由用户决定方案
- [x] 内存实测已记录（Q10）；用户确认不触发停止条件，design.md 10.1 已按实测修正
- [x] CI 工作流已提交，GitHub Actions 上通过（用户确认）
