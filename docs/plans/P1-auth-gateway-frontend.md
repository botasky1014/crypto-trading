# P1 登录、网关与前端骨架

**目标：** 打通"注册 → 登录 → 经网关调用后端 → 页面显示结果"的完整链路，建立前端骨架和后端服务的标准结构。

**前置条件：** P0 完成。

**阶段结束时能看到：**
- 浏览器打开 http://localhost:5173，点击登录跳转 Keycloak，自助注册后回到首页，右上角显示用户名；
- 设置页显示个人信息，可切换语言（中 / 英）、主题（亮 / 暗）、涨跌颜色（默认红涨绿跌），刷新后保留；
- http://localhost:8080/swagger-ui.html 用 Keycloak 登录后可直接调用 account 接口；
- Grafana 用 Keycloak 的管理员账号单点登录，普通用户被拒绝。

**需要的 Compose profile：** `core`、`obs`

---

## P1-T01 Keycloak 与 realm 配置

**目标：** 本地 Keycloak 可用，realm 配置以文件形式进入仓库。

**实现要点：**
- Compose `core` 加入 Keycloak 26.x（开发模式，使用 PostgreSQL 的 `keycloak` schema，堆 384MB），端口 8180。
- `deploy/keycloak/realm-crypto-trading.json`，启动时自动导入：
  - 开放自助注册，**不验证邮箱**；登录失败锁定策略开启。
  - Realm 角色 `user`（注册默认赋予）、`admin`。
  - Client `web`：public client，授权码 + PKCE，回调地址 `http://localhost:5173/*`、`http://localhost:8080/swagger-ui/*`、IntelliJ HTTP Client 回调地址；Web Origins 对应设置。
  - Client `grafana`：confidential client，回调 `http://localhost:3000/login/generic_oauth`，令牌中包含 realm 角色。
  - 访问令牌 5 分钟，刷新令牌 30 分钟。
  - 开启 realm 国际化：支持 `en`、`zh-CN`，默认 `en`；登录 / 注册页可切换语言，并根据前端传入的 `ui_locales` 参数显示对应语言（design.md 12.4）。使用 Keycloak 自带的翻译，不在仓库中写中文。
  - 预置两个**仅本地开发用**的账号：`admin`（角色 admin + user）、`alice`（角色 user）；初始密码从 `.env.local` 读取，导入脚本替换占位符。
- `scripts/keycloak-export.sh`：在控制台修改 realm 后导出为 JSON，方便回写仓库。

**产出：** Compose 更新、`deploy/keycloak/`、`scripts/keycloak-export.sh`

**验证：**
1. `scripts/dev.sh up core`，打开 http://localhost:8180，用 Keycloak 管理员登录，看到 `crypto-trading` realm。
2. 打开 `http://localhost:8180/realms/crypto-trading/account`，点击注册，用新邮箱注册成功并登录（无需验证邮件）。
3. 获取 OIDC 配置：`curl -s localhost:8180/realms/crypto-trading/.well-known/openid-configuration | jq .issuer`。

**Checklist：**
- [x] realm 从文件自动导入，删除卷重建后仍正确
- [x] 自助注册可用且不要求验证邮箱
- [x] 新注册用户自动拥有 `user` 角色
- [x] 开发账号密码不在仓库中
- [x] 内存占用更新到 `docs/verification/memory.md`

**说明（2026-11-26 完成时）：**
- 镜像 `quay.io/keycloak/keycloak:26.8.2`（26.x 最新，有 `linux/arm64`）。`start-dev --import-realm`，数据库 PostgreSQL `crypto` 库的 `keycloak` schema（用户 `keycloak`，P0-T04 已建好）。容器内也监听 8180（`KC_HTTP_PORT`），端口只绑定 `127.0.0.1`。健康检查：镜像里没有 curl / wget，用 bash 的 `/dev/tcp` 请求管理端口 9000 的 `/health/ready`。
- **issuer 固定。** `KC_HOSTNAME=http://localhost:8180` + `KC_HOSTNAME_BACKCHANNEL_DYNAMIC=true`：令牌的 issuer 永远是 `http://localhost:8180/realms/crypto-trading`（浏览器和宿主机上的服务用这个地址），容器里的组件（P1-T08 的 Grafana）可以通过 `http://keycloak:8180` 做后端请求，issuer 不变。
- **密钥用占位符。** 计划写的是"导入脚本替换占位符"，实际用的是 Keycloak 导入时自带的环境变量替换：realm 文件里写 `${KEYCLOAK_DEV_ALICE_PASSWORD}` 这样的占位符，值由 Compose 从 `.env.local` 传给容器。实测：开发账号能用 `.env.local` 中的密码登录，用占位符字面量登录被拒绝；`grafana` 的 client secret 和 `.env.local` 一致。新增密钥键：`KEYCLOAK_ADMIN_PASSWORD`（master realm 管理员 `kc-admin`）、`KEYCLOAK_DEV_ADMIN_PASSWORD`、`KEYCLOAK_DEV_ALICE_PASSWORD`、`GRAFANA_OAUTH_CLIENT_SECRET`。master realm 管理员叫 `kc-admin`，避免和业务 realm 的开发账号 `admin` 混淆。
- realm 设置（`deploy/keycloak/realm-crypto-trading.json`，说明见同目录 README）：
  - 自助注册开启，不验证邮箱，可用用户名或邮箱登录；注册表单是 Keycloak 默认的（用户名、邮箱、名、姓、密码）。
  - 登录失败锁定：5 次失败后临时锁定，等待时间从 60 秒递增，最长 15 分钟；不永久锁定。具体数值计划没有规定，是我定的。
  - 默认角色 `default-roles-crypto-trading` 包含 `user`（以及 `account` 的 `view-profile`、`manage-account`，用于个人账户页）。Keycloak 导入时还会自动给默认角色加上 `offline_access`、`uma_authorization`，属于 Keycloak 默认行为，保留。
  - 访问令牌 300 秒；刷新令牌 30 分钟（SSO 会话空闲超时 1800 秒），会话最长 10 小时。
  - 国际化：`en`、`zh-CN`，默认 `en`；`ui_locales=zh-CN` 时登录页和注册页显示 Keycloak 自带的中文（"登录到 crypto-trading"），页面上有语言切换。仓库里没有写中文。
  - 开启了用户事件和管理事件（保留 7 天），供 design.md 5.9.1 的 Keycloak 审计使用（P8 经 Alloy 送入 Loki）。计划没有要求，属于提前打开开关。
  - `web`：public client，只开授权码流程，PKCE `S256`，回调地址 `http://localhost:5173/*`、`http://localhost:8080/swagger-ui/*`、`http://localhost:12345/http-client/callback`。最后一个是 IntelliJ HTTP Client 用的：JetBrains 文档没有写默认回调地址，所以在仓库里固定这个值，P1-T03 的 `http-client.env.json` 用同一个地址（`"Redirect URL"`，并设置 `"PKCE": true`）。
  - `grafana`：confidential client，回调 `http://localhost:3000/login/generic_oauth`；加了 realm 角色映射器，ID 令牌、访问令牌、userinfo 中都有 `roles` 声明。
  - 开发账号 `admin`（`admin` + `user`）、`alice`（`user`），邮箱 `@example.com`。
- **令牌里的角色。** 用 Keycloak 的"生成示例令牌"接口确认：`web` 的访问令牌有 `realm_access.roles`（P1-T02 的角色映射用它），`grafana` 的 ID 令牌和访问令牌有 `roles`。注意：Keycloak 26 的 `admin-cli` 默认签发"轻量访问令牌"，不带角色等声明，所以不能用 `admin-cli` 的令牌检查角色。
- `scripts/keycloak-export.sh`：在运行中的容器里执行 `kc.sh export`。必须加 `--health-enabled=false --metrics-enabled=false`，否则导出进程要占用管理端口 9000（已被运行中的服务占用），导出完成后报错退出。导出后用 jq 清理：删除签名 / 加密密钥（含私钥、HMAC / AES 密钥，导入时重新生成），客户端密钥换回占位符（`grafana` → `${GRAFANA_OAUTH_CLIENT_SECRET}`，其他客户端 → `${KEYCLOAK_CLIENT_SECRET_<ID>}` 并提示补到 `.env.example`），只保留 `admin`、`alice` 且密码换回占位符，删除自助注册的用户；清理后如果仍检测到密码哈希或私钥就不写文件。实测：导出结果中查不到 `.env.local` 里的任何实际值；把导出结果导入一个临时的 Keycloak 容器，导入成功。仓库里的 realm 文件仍是手写的精简版，导出版本包含 Keycloak 的全部默认值，会长很多。
- 验证：
  1. `scripts/dev.sh up core` 后 Keycloak 约 16 秒 healthy，日志 `Realm 'crypto-trading' imported`；`kc-admin` 登录后能看到 `master`、`crypto-trading` 两个 realm（通过管理 API 验证，和控制台相同）。
  2. 用 curl 走完真实的注册表单：授权码 + PKCE 请求 → 提交注册表单 → 直接重定向回 `http://localhost:5173/callback` 并带授权码（没有验证邮件步骤）→ 用 `code_verifier` 换到令牌，`email_verified: false`，`realm_access.roles` 含 `user`，有效期 300 秒。中文注册页（`ui_locales=zh-CN`）也注册成功。
  3. `curl -s localhost:8180/realms/crypto-trading/.well-known/openid-configuration | jq .issuer` → `"http://localhost:8180/realms/crypto-trading"`。
  - 登录失败锁定：对测试用户连续输错密码后，`attack-detection` 显示该用户 `disabled: true`（临时锁定）。
  - 删除卷重建：确认 PostgreSQL 中只有 `keycloak` schema 有表（其他 schema 为空）后，删除 PostgreSQL 数据卷重新启动：realm 重新导入，只剩 `admin`、`alice` 两个用户，设置全部正确，开发账号能登录，自助注册仍可用。
  - 验证 1、2 的控制台 / 个人账户页面没有在浏览器里手动点过，用的是相同的接口和表单。
- 内存：Keycloak 约 4 分钟后稳定在 537 MiB（anon），比估算 0.6 GB 低 13%，见 `docs/verification/memory.md`。

---

## P1-T02 公共库：安全与 MyBatis-Plus

**目标：** 准备所有业务服务共用的认证与数据访问配置。

**实现要点：**
- `libs/common-web` 增加安全配置：
  - OAuth2 Resource Server（JWT），`issuer-uri` 指向 Keycloak realm。
  - 自定义 `JwtAuthenticationConverter`：把 `realm_access.roles` 映射为 `ROLE_USER`、`ROLE_ADMIN`。
  - 工具类 `CurrentUser`：从 JWT 取 `sub` 作为用户 ID、取 `preferred_username`、`email`。
  - 默认规则：`/actuator/health/**`、`/v3/api-docs/**` 匿名可访问；`/api/admin/**` 需要 `ADMIN`；`/internal/**` 暂时拒绝所有（P4 开放给服务账号）；其余需要登录。
- `libs/common-mybatis`：
  - MyBatis-Plus 配置：分页、乐观锁、防全表更新删除插件。
  - 字段自动填充：`created_at`、`created_by`、`updated_at`、`updated_by`；执行者取当前用户 ID，无用户上下文时取 `system:<应用名>`。
  - 基础实体类 `BaseEntity`（四个审计字段 + `version`）。
  - **确认 MyBatis-Plus 在 Boot 4 下的测试切片注解**（design.md Q7），在 `docs/verification/compatibility.md` 记录；如果不存在专用注解，记录替代做法（例如 `@SpringBootTest` + Testcontainers）。

**产出：** `libs/common-web`、`libs/common-mybatis` 更新

**验证：**
```bash
./gradlew :libs:common-web:test :libs:common-mybatis:test
```
预期：JWT 角色映射、`CurrentUser`、自动填充均有测试并通过。

**Checklist：**
- [x] 角色映射测试覆盖 user、admin、无角色
- [x] 自动填充测试覆盖"有用户"和"系统任务"两种情况
- [x] Q7 结论已记录

**说明（2026-11-26 完成时）：**
- **`libs/common-web` 的安全配置**（`security/` 包，自动配置，服务只需依赖 common-web）：
  - common-web 以 `api` 依赖引入 `spring-boot-starter-security-oauth2-resource-server`。这样业务服务不会因为漏加依赖而变成没有安全保护；P1-T04 的 WebFlux gateway 本来也要用 Resource Server，它的响应式安全链自己配置，servlet 规则不会生效（按 servlet 应用条件启用）。
  - `issuer-uri` 默认是 `http://localhost:8180/realms/crypto-trading`（`SecurityDefaults`，最低优先级，服务配置或环境变量可以覆盖，P9 要覆盖）。公钥在收到第一个令牌时才去取，Keycloak 没起来时服务照样能启动。
  - `KeycloakJwtAuthenticationConverter`：`realm_access.roles` 里的每个角色都变成 `ROLE_<大写>`（`-` 换成 `_`），所以 `user` → `ROLE_USER`、`admin` → `ROLE_ADMIN`。Keycloak 自带的 `offline_access` 等角色也会映射，但没有规则用到它们。`scope` 照常映射成 `SCOPE_*`，留给 P4 的服务账号（`internal.ledger` 等）。principal 名称取 `sub`。另外 Spring Security 7 自己还会加一个 `FACTOR_BEARER` 权限（新的多因素认证模型），不影响角色判断。
  - `CurrentUser`（record）：`id`（`sub`）、`username`（`preferred_username`）、`email`（可能为空）。`CurrentUser.get()` 在没有登录用户时抛 `UNAUTHORIZED`；`find()` 返回 `Optional`；`from(Jwt)` 配合 `@AuthenticationPrincipal Jwt` 使用。
  - 默认规则按顺序是：
    - `OPTIONS` 预检请求放行；
    - `/actuator/health/**`、`/actuator/info`、`/actuator/prometheus`、`/v3/api-docs/**`、`/error` 匿名访问；
    - `/internal/**` 全部拒绝；
    - `/api/admin/**` 需要 `ADMIN`；
    - 其余请求需要登录。
    
    无状态，不建会话，关闭 CSRF（只用 Bearer 令牌）。`/actuator/prometheus` 和 `/actuator/info` 是计划之外新加的匿名路径：不放行的话，Prometheus 抓指标会拿到 401。这是用户的决定（方案"匿名放行"），已写进 design.md 8.2。服务如果需要不同的规则，自己定义一个 `SecurityFilterChain` bean，默认的就不再生效。
  - 401 / 403 也返回 Problem Details（`ProblemDetailsSecurityHandler`，`code` 是 `UNAUTHORIZED` / `FORBIDDEN`，带 `traceId`）。安全失败发生在过滤器链里，到不了 `@RestControllerAdvice`，所以单独实现。RFC 6750 规定的 `WWW-Authenticate` 头仍由 Spring 设置；Spring Security 7 会在头里加 `resource_metadata="…/.well-known/oauth-protected-resource"`（RFC 9728），这个元数据端点本身也匿名可访问，是框架的默认行为。
  - **控制器切片测试同样生效：** common-web 把自己注册到了 `@WebMvcTest` 的自动配置列表（`META-INF/spring/org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest.imports`）。所以 `@WebMvcTest` 里也有安全规则、Problem Details 和 JSON 约定，P1-T03 直接用 spring-security-test 的 `jwt()` 即可（见 `WebMvcSliceTest`）。依赖是 `testImplementation 'org.springframework.boot:spring-boot-starter-security-oauth2-resource-server-test'`。
  - 原有的 `ProblemDetailsTest` 和 `ApiVersioningTest` 加了 `@WithMockUser`，因为示例接口现在需要登录。`hello` 的控制器测试加了 `jwt()`；`hello` 的 `/hello` 现在需要令牌。
- **`libs/common-mybatis`**（新模块，自动配置）：
  - 依赖 `mybatis-plus-spring-boot4-starter` 和 `mybatis-plus-jsqlparser`。从 3.5.9 起，分页插件和防全表更新删除插件都在后者里，不加就找不到这两个类。
  - 插件按 MyBatis-Plus 推荐的顺序注册：分页（`POSTGRE_SQL`）→ 乐观锁 → 防全表更新删除。
  - 自动填充 `AuditFieldsMetaObjectHandler`：
    - 插入时写 `createdAt`、`createdBy`、`updatedAt`、`updatedBy`，`version` 为空时设为 0；
    - 更新时写 `updatedAt`、`updatedBy`；
    - 总是覆盖已有值，调用方伪造不了审计字段。另一个原因是 MyBatis-Plus 的 `strictUpdateFill` 遇到已有值会跳过，查出来再更新的实体就不会刷新 `updatedAt`；
    - 时间截断到微秒（PostgreSQL `TIMESTAMPTZ` 的精度），使用 `Clock` bean（没有就用 UTC 系统时钟）。
  - 执行者：`ActorProvider`。默认实现读取 Spring Security 上下文的 principal 名称（也就是 `sub`）；没有登录用户或者是匿名用户时，返回 `system:<spring.application.name>`。P6 的 `AuditContext.runAsSystem("system:xxx")` 替换这个 bean 即可。common-mybatis 对 spring-security 是 `compileOnly`：classpath 上没有 Security 时，一律返回系统执行者。
  - `BaseEntity`：四个审计字段（`Instant` / `String`）加 `@Version Long version`，对应的 DDL 写在类注释里。`created_by` / `updated_by` 用 `VARCHAR(64)`，因为 `sub` 是 UUID 字符串。**限制：** 只有传实体的写操作会自动填充（`insert`、`updateById`、`update(entity, wrapper)`）；只用 wrapper 的更新和手写 SQL 要自己设置 `updated_*`。
- **Q7 结论：** MyBatis-Plus 3.5.18.1 提供 `mybatis-plus-spring-boot4-starter-test`，切片注解是 `@MybatisPlusTest`（`com.baomidou.mybatisplus.test.autoconfigure`）。配合 `@AutoConfigureTestDatabase(replace = NONE)`、Testcontainers PostgreSQL（`@ServiceConnection`，镜像和 Compose 相同）和 Flyway 建表，放在 `integrationTest` 里。common-mybatis 把自己注册到了 `@MybatisPlusTest` 的自动配置列表，所以切片测试里的插件和自动填充和服务里一样。详见 `docs/verification/compatibility.md`。
- 验证：`./gradlew :libs:common-web:test :libs:common-mybatis:test` 通过：common-web 47 个测试（角色映射 5、`CurrentUser` 6、安全规则 15、切片 3 等），common-mybatis 11 个（自动填充 7，覆盖有用户、系统任务、匿名用户、伪造字段等情况）。`./gradlew :libs:common-mybatis:integrationTest` 7 个测试通过（真实 PostgreSQL 上的填充、乐观锁、分页、防全表操作）。`./gradlew build` 通过。另外用真实 Keycloak 令牌（curl 走 alice / admin 的登录表单）调用 `hello`，结果如下：
  - 不带令牌：401 Problem Details；
  - alice 的令牌：200；篡改过的令牌：401；
  - alice 访问 `/api/admin/**`：403；admin 能通过安全检查；
  - admin 访问 `/internal/**`：403；
  - `/actuator/health`、`/prometheus` 匿名可访问：200；
  - 启动日志里没有 WARN / ERROR。

---

## P1-T03 account 服务：`/api/me` 与偏好设置

**目标：** 第一个正式业务服务，按标准结构实现。

**实现要点：**
- `services/account`，目录结构按 design.md 11.1（controller / service / service/impl / model/{entity,dto,enums} / mapper / converter / config / exception）。
- Flyway：`user_profile`（user_id 为 Keycloak `sub`，用户名、邮箱、状态 `ACTIVE`、创建时间等）、`user_preference`（语言、主题、涨跌颜色，默认 `RED_UP`）。
- 接口：
  - `GET /api/me`：用户首次访问时**幂等地**创建档案（并发两次请求只创建一条），返回档案和偏好。开户划拨资金在 P4 加入，本阶段在代码中留 `// P4: provision funds` 注释。
  - `PUT /api/me/preferences`：修改语言、主题、涨跌颜色；校验枚举值。
- 接入 Nacos Discovery / Config、`common-observability`、springdoc（声明 OAuth2 授权码 + PKCE 安全方案）。
- 测试：
  - 控制器切片测试（使用 spring-security-test 的 `jwt()` 模拟令牌）；
  - Mapper 测试（P1-T02 确定的方式）；
  - 集成测试：Testcontainers PostgreSQL，验证并发首次访问只创建一条档案；
  - ArchUnit 规则全部通过。
- `.run/account.run.xml`、`http/account.http`（使用 IntelliJ HTTP Client 的 OAuth2 授权码 + PKCE 配置，`http-client.env.json` 中只放非敏感配置）。
- Prometheus 目标文件加入 account（8081）。

**产出：** `services/account`、运行配置、HTTP 文件

**验证：**
```bash
./gradlew :services:account:build :services:account:integrationTest
./gradlew :services:account:bootRun
```
1. IntelliJ 打开 `http/account.http`，执行 `GET /api/me`，弹出 Keycloak 登录，用 alice 登录后返回档案；再执行一次，返回同一档案。
2. 执行 `PUT /api/me/preferences` 改为英文和暗色，再 `GET /api/me` 看到变化。
3. 不带令牌请求返回 401，Problem Details 格式。
4. Grafana"服务实例"大盘中出现 account。

**Checklist：**
- [x] 目录结构符合 design.md 11.1
- [x] 首次访问幂等创建（并发测试通过）
- [x] 默认涨跌颜色为红涨绿跌
- [x] 401 / 400 返回 Problem Details
- [x] ArchUnit 通过
- [x] Grafana 可见

**说明（2026-11-30 完成时）：**
- **目录。** `services/account`，根包 `com.cryptotrading.account`：`controller/`（`MeController`）、`service/` + `service/impl/`（`ProfileService`）、`model/{entity,dto,enums}`、`mapper/`、`converter/`（MapStruct `ProfileConverter`）、`config/`（`OpenApiConfig`）。`exception/` 没有建：本任务只用到 common-core 的通用错误码（`CONFLICT` 等），按"用不到的目录不建"处理，P4 有了 `AccountErrorCode` 再建。
- **表结构**（Flyway `V1__user_profile_and_preference.sql`，schema `account`）：
  - `user_profile`：`user_id`（Keycloak `sub`，主键，`VARCHAR(64)`）、`username`、`email`、`status`（`ACTIVE` / `RESETTING`，`RESETTING` 留给 P6）、四个审计字段和 `version`。
  - `user_preference`：`user_id`（主键，外键指向 `user_profile`）、`language`（`zh-CN` / `en-US`）、`theme`（`LIGHT` / `DARK`）、`price_color`（`RED_UP` / `GREEN_UP`，默认 `RED_UP`）、审计字段和 `version`。取值都有 CHECK 约束。
  - **用户决定（2026-11-30）：`language`、`theme` 在用户第一次修改之前为 `NULL`**，表示"还没选过"，前端继续跟随浏览器语言 / 系统主题；这样中文浏览器的用户第一次登录后不会被切成英文。已写进 design.md 12.2 / 12.4。
  - **用户决定（2026-11-30）：用户名、邮箱跟随令牌更新。** `GET /api/me` 发现令牌里的 `preferred_username` / `email` 和库里不同（用户在 Keycloak 个人账户页改过）时更新档案，只在有变化时写库；令牌里没有的声明（例如没申请 `email` scope）保留原值。
- **幂等创建。** `GET /api/me` 先按 `sub` 查档案，不存在时执行 `INSERT ... ON CONFLICT (user_id) DO NOTHING`（`UserProfileMapper.insertIfAbsent`），然后重新查询；偏好表同样处理。并发的首次请求在主键上排队，只有一个真正插入，其他的返回 0 行、不报错。没有用"普通 INSERT + 捕获主键冲突"，因为 PostgreSQL 里语句失败会让整个事务作废，之后的查询也执行不了。自定义的 `@Insert` 方法同样会被 common-mybatis 自动填充审计字段（实体作为唯一参数时，MyBatis-Plus 照常调用 `insertFill`），集成测试验证过。只有真正插入的那个请求会走到 `// P4: provision funds` 注释处。
- **接口：**
  - `GET /api/me` 返回 `userId`、`username`、`email`、`status`、`createdAt`、`preferences{language, theme, priceColor}`。
  - `PUT /api/me/preferences` 是整体替换：`priceColor` 必填（缺少时 400 `VALIDATION_FAILED`，带 `errors[{field, code}]`）；`language`、`theme` 可以为 `null`（恢复"跟随浏览器 / 系统"）。未知的枚举值（例如 `fr-FR`，或者把 `en-US` 写成枚举名 `EN_US`）返回 400 `BAD_REQUEST`。返回修改后的偏好。用户第一次请求就是 PUT 时，先创建档案再修改。两个修改并发、乐观锁冲突时返回 409 `CONFLICT`。标注了 `// AUDIT: PROFILE_UPDATE`。
  - 语言在 JSON 和数据库里都用 BCP 47 标签（`zh-CN`、`en-US`），和前端语言包文件名一致（`Language` 枚举的 `@JsonValue` / `@EnumValue`）。
- **springdoc**：只引入 `springdoc-openapi-starter-webmvc-api`（只有 `/v3/api-docs`，匿名可访问），Swagger UI 由 P1-T04 的 gateway 聚合提供。文档只包含 `/api/**`，声明了 OAuth2 授权码安全方案 `keycloak`（授权、令牌地址取自 `issuer-uri`）。OpenAPI 3 没有描述 PKCE 的字段，PKCE 由 Swagger UI 那边打开（P1-T04）。版本 3.2.0：这是最后一个基于 Boot 4.1.x 构建的版本，3.2.1 基于 Boot 4.2.0，暂不升级。`springdoc.api-docs.enabled` 显式写成 `true`，不写的话 springdoc 启动时会打一条"生产环境请关闭"的 WARN。
- **配置。** 端口 8081；数据源 `jdbc:postgresql://localhost:5432/crypto`，用户 `account`，密码 `DB_PASSWORD_ACCOUNT`（`.env.local`，P2 起由 Vault 提供）；Hikari `schema: account`（服务角色的 `search_path` 本来就是 `account`，显式写出来是为了测试容器里的超级用户也能找到表）；Flyway 不建 schema（schema 由 PostgreSQL 初始化脚本创建，属于 `account` 角色）。Nacos 初始配置 `deploy/nacos/dev/account.yaml` 目前是空的 `account: {}`，重置间隔等配置在 P6 加入；文件必须存在，因为服务用 `spring.config.import: nacos:account.yaml` 必选导入。
- **测试：**
  - 单元测试 18 个：
    - `MeControllerTest` 9 个（`@WebMvcTest` + `jwt()`）：用户 ID 取自令牌、401 / 400 的 Problem Details、语言标签解析、`null` 值；
    - `ProfileServiceImplTest` 8 个：首次创建、并发时输给另一个请求、老用户只读不写、用户名和邮箱同步、偏好整体替换、乐观锁冲突；
    - ArchUnit 1 个。
  - 集成测试 7 个（Testcontainers PostgreSQL，镜像和 Compose 相同）：
    - `AccountMapperTest` 4 个（`@MybatisPlusTest`）：`insertIfAbsent` 只插入一次并填充审计字段、默认偏好、语言按标签存储并能改回 `NULL`、外键；
    - `FirstVisitIntegrationTest` 3 个（`@SpringBootTest` 随机端口，真实 HTTP 和安全过滤器链，只把 `JwtDecoder` 换成 mock）：**16 个并发的首次 `GET /api/me` 全部返回 200、`createdAt` 相同，库里只有 1 条档案和 1 条偏好**；偏好修改后再查询能看到；不带令牌返回 401。
  - 不连 Nacos 的测试用 `classpath:no-nacos.properties`（`@TestPropertySource`），内容就是 CLAUDE.md 里那三个属性；集成测试的版本还多一个 `spring.flyway.create-schemas=true`。
  - `integrationTest` 套件只能看到服务自己的类，看不到服务的 `implementation` 依赖，所以 `build.gradle` 里给它重新列了 common-web、common-mybatis、webmvc。
- **其他产出：** `.run/account.run.xml`；`http/account.http` 和 `http/http-client.env.json`（环境 `dev`，OAuth2 配置 `keycloak`：client `web`、授权码 + PKCE、回调 `http://localhost:12345/http-client/callback`，请求里用 `{{$auth.token("keycloak")}}`；文件里只有地址和 client ID，没有密码）；Prometheus 目标加入 `host.docker.internal:8081`。
- 顺带修正：`ProblemDetailsExceptionHandler` 有一行没用到的 `import org.springframework.core.Ordered`（P1-T02 留下的），`spotlessApply` 把它删了。
- 验证：
  - `./gradlew :services:account:build :services:account:integrationTest` 通过（单元 18 个、集成 7 个），`./gradlew build` 通过。
  - `scripts/dev.sh up core obs` 后 `./gradlew :services:account:bootRun`：Flyway 执行了 V1，服务注册到 Nacos，`Started AccountApplication in 1.81 seconds`，启动日志里没有 WARN / ERROR。
  - 第 1、2 步用的是真实的 Keycloak 令牌：用 curl 走 `web` client 的登录表单（授权码 + PKCE），和 IntelliJ HTTP Client 的流程相同；IntelliJ 本身没有手动点过。
    1. alice 第一次 `GET /api/me` 返回档案（`status: ACTIVE`，`language` / `theme` 为 `null`，`priceColor: RED_UP`）；再请求一次，返回同一档案（`createdAt` 相同）。
    2. `PUT /api/me/preferences` 改成 `en-US` + `DARK`，再 `GET /api/me` 能看到变化。验证完已改回 `null`。
    3. 不带令牌：`401`，`Content-Type: application/problem+json`，`code: UNAUTHORIZED`，带 `traceId`。另外：`fr-FR` 返回 400 `BAD_REQUEST`；缺少 `priceColor` 返回 400 `VALIDATION_FAILED`。
    4. Prometheus 目标 `host.docker.internal:8081` 为 `up`；Grafana "Service Instances" 大盘的 `application` 下拉框里有 `account`（经 Grafana 数据源接口查询），"Instances up" 为 1。
  - 另外用 admin 的令牌同时发了 20 个首次 `GET /api/me`：全部 200，库里只有 1 条档案，`created_by` 是 admin 的 `sub`，日志里 `Created profile` 只出现一次。
- 内存：account 预热（500 次请求）后 RSS 304 MiB，比估算的每个服务 0.4 GB 低约 26%，见 `docs/verification/memory.md`。

---

## P1-T04 gateway 服务

**目标：** 所有浏览器请求经过网关：校验令牌、限流、路由。

**实现要点：**
- `services/gateway`（Spring Cloud Gateway Server WebFlux 版），端口 8080。
- 路由：`/api/me/**` → `lb://account`（通过 Nacos 发现）；路由表放 Nacos `gateway.yaml`，新增服务时只改配置。
- 作为 Resource Server 校验 JWT；校验通过后**原样转发 `Authorization` 头**（不使用 TokenRelay）。
- 按用户限流：RequestRateLimiter + Redis，`KeyResolver` 取 JWT 的 `sub`；默认每秒 20 个请求、突发 40（配置在 Nacos）。超限返回 429 Problem Details。
- CORS：允许 `http://localhost:5173`。
- 转发 `X-Forwarded-For`，供后续审计取客户端 IP。
- springdoc 聚合：Swagger UI 列出各服务的 OpenAPI 文档；Swagger UI 中可用 `web` client 以授权码 + PKCE 登录。
- Prometheus 目标加入 gateway。

**产出：** `services/gateway`、Nacos 初始配置 `deploy/nacos/`（启动时由脚本导入）

**验证：**
```bash
./gradlew :services:gateway:bootRun   # account 同时运行
curl -i localhost:8080/api/me                       # 401
# 用 http/gateway.http 带令牌请求              # 200
# http/gateway.http 中的压测请求连续发送 100 次   # 出现 429
```
浏览器打开 http://localhost:8080/swagger-ui.html，点 Authorize 登录，调用 `GET /api/me` 成功。

**Checklist：**
- [x] 无令牌 401，有令牌 200
- [x] 令牌原样转发到 account（见说明：用集成测试和 account 返回的 `userId` 验证，account 本身不逐请求打日志）
- [x] 按用户限流生效，且只影响该用户
- [x] Swagger UI 聚合并可登录调用（登录弹窗里输入密码这一步没有在浏览器里手动做，见说明）
- [x] Nacos 配置脚本可重复执行

**说明（2026-11-30 完成时）：**
- **模块。** `services/gateway`，Spring Cloud Gateway Server WebFlux 5.0.5（Spring Cloud 2025.1.5），端口 8080，注册到 Nacos。依赖 common-web：用它的 Jackson 约定、错误码、Resource Server starter 和 `issuer-uri` 默认值；common-web 的 servlet 部分（Problem Details 处理器、安全过滤器链）在响应式应用里不生效。classpath 上没有 spring-webmvc。目录：`config/`、`filter/`（限流）、`problem/`（Problem Details）；gateway 没有 controller / service / mapper。
- **Nacos 配置：**
  - 新增 `deploy/nacos/dev/common.yaml`：Redis 地址（design.md 5.10 规定 `common.yaml` 放中间件地址，Kafka、OTel 以后再加）。Redis 密码不放 Nacos，来自 `.env.local` 的 `REDIS_PASSWORD`。
  - 新增 `deploy/nacos/dev/gateway.yaml`：路由、限流参数、CORS 来源、`trusted-proxies`、Swagger UI 文档列表。新增服务只改这个文件：一条 API 路由（带 `RequestRateLimiter`）、一条文档路由、一个 Swagger UI 条目。
  - 路由：`/api/me/**` → `lb://account`；`/api-docs/account` → `lb://account` 的 `/v3/api-docs`。`/internal/**` 没有路由，带令牌访问返回 404 Problem Details。
- **认证。** 响应式 Resource Server，角色映射复用 common-web 的 `KeycloakJwtAuthenticationConverter`。规则：`OPTIONS` 放行；健康检查、`/actuator/info`、`/actuator/prometheus`、Swagger UI（`/swagger-ui.html`、`/swagger-ui/**`、`/webjars/**`）、`/v3/api-docs/**`、`/api-docs/**` 匿名；`/api/admin/**` 需要 `admin`（服务里还会再检查一次）；其余需要登录。无状态，没有会话，关闭 CSRF。不用 TokenRelay，`Authorization` 头由 Spring Cloud Gateway 原样转发（集成测试断言后端收到的头和原请求完全相同）。
- **按用户限流**（用的是 `RequestRateLimiter` 过滤器，换了限流器）：
  - Spring Cloud Gateway 自带的 `RedisRateLimiter` 的键是 `request_rate_limiter.{<路由 ID>.<用户>}`，每个用户在**每条路由**上各有一个桶，和 design.md 6.3 的 `gw:rl:{userId}`（每个用户一个桶）不一样。所以写了 `UserRateLimiter`：复用 Spring Cloud Gateway 自带的 Lua 令牌桶脚本，键是 `gw:rl:{<sub>}:tokens` / `gw:rl:{<sub>}:timestamp`，所有路由共用。花括号同时是 Redis Cluster 的 hash tag。和 `UserKeyResolver`（取 JWT 的 `sub`）一起声明为 `@Primary`，`RequestRateLimiter` 默认就用它们，路由里只写过滤器名。
  - 参数在 Nacos `gateway.rate-limit`（每秒 20、突发 40），每个请求读取当前值，改了立即生效。
  - Redis 不可用时放行请求并打 WARN（和 Spring Cloud Gateway 自带的限流器行为一致），Redis 故障不会让整个 API 不可用。
  - 响应头带 `X-RateLimit-Remaining`、`X-RateLimit-Replenish-Rate`、`X-RateLimit-Burst-Capacity`。
- **Problem Details。** 网关自己产生的错误都是 RFC 9457 格式，字段和 common-web 一样（`code`、`traceId`、`instance`）：
  - `ProblemDetailsWebFilter`（排在最前面，在 Spring Security 之前）：Spring Security 的 401 / 403、`RequestRateLimiter` 的 429、被拒绝的 CORS 请求，这些组件都只设状态码、不写响应体，这个过滤器给它们补上响应体。从服务转发回来的响应带响应体，原样通过。
  - `ProblemDetailsErrorWebExceptionHandler` 替换 Boot 默认的错误 JSON：没有路由时返回 404，找不到服务实例时返回 503，其他异常返回 500（`detail` 是通用文案，堆栈只写进日志）。
- **CORS。** 放在 Spring Security 过滤器链里处理，在认证之前，这样 401、429 响应也带 CORS 头。前端遇到 401 要续期令牌，如果没有 CORS 头，浏览器不会把 401 交给前端，前端只能看到网络错误。允许的来源在 Nacos `gateway.cors.allowed-origins`（目前是 `http://localhost:5173`），每个请求读取当前值。不带 cookie，`allowCredentials=false`。
- **X-Forwarded-For。** Spring Cloud Gateway 5 只有在设置了 `spring.cloud.gateway.server.webflux.trusted-proxies` 时才添加 `X-Forwarded-*`，否则一个都不发。现在设成本机回环地址加私有网段（本地浏览器从回环地址连过来；P9 中 Envoy 在私有网段）。
  - 服务这边：common-web 新增默认配置 `server.forward-headers-strategy=native`（`WebDefaults`）。Tomcat 的 `RemoteIpValve` 只信任来自内网地址的 `X-Forwarded-*`，所以服务拿到的客户端 IP 是浏览器的地址（P6 审计用），生成的 OpenAPI 服务器地址也是 `http://localhost:8080`，Swagger UI 的 "Try it out" 会走网关。
  - gateway 自己是入口，设为 `none`。
- **Swagger UI。** `springdoc-openapi-starter-webflux-ui` 3.2.0。WebFlux 下 Swagger UI 默认在 `/webjars/swagger-ui/`，它的 OAuth2 回调地址就不在 Keycloak `web` client 允许的 `http://localhost:8080/swagger-ui/*` 范围内；所以设了 `springdoc.webjars.prefix` 为空，页面改到 `/swagger-ui/index.html`，回调地址是 `/swagger-ui/oauth2-redirect.html`，没有改 realm。OAuth 设置：client `web`、开启 PKCE、scope `openid profile email`。文档路由用 `/api-docs/<服务>`，不用 `/v3/api-docs/<服务>`，免得和 gateway 自己的 springdoc 接口（`/v3/api-docs/{group}`）冲突。
- **启动日志。** 以下几条 WARN / ERROR 已经处理：
  - Netty 在 macOS 上找不到原生 DNS 解析库，打一条 ERROR：只在 Mac 上构建时加 `netty-resolver-dns-native-macos`（按 CPU 架构取 classifier），Linux 构建不带。
  - Hibernate Validator 9 对 Spring Cloud Gateway 自己的路由属性类（`@Valid List<...>`）打 3 条弃用 WARN，我们这边没法修改，只把这一个 logger 调到 ERROR。
  - springdoc 的两个"生产环境请关闭"WARN：显式设置 `enabled: true` 后消失。
  
  处理之后 gateway 启动没有 WARN / ERROR。
- **测试：**
  - 单元测试 16 个：`UserKeyResolver` 3 个；`UserRateLimiter` 5 个（键、允许 / 拒绝、每次请求读取当前参数、Redis 故障放行）；`ProblemDetailsWebFilter` 4 个；`ProblemDetailsErrorWebExceptionHandler` 3 个；ArchUnit 1 个。common-web 的 `WebDefaultsTest` 2 个。
  - 集成测试 `GatewayIntegrationTest` 8 个：真实的 gateway、Testcontainers Redis，后端用 JDK HttpServer 代替（记录收到的请求头），只把 `ReactiveJwtDecoder` 换成 mock。覆盖：
    - 无令牌 401 Problem Details，带 CORS 头和 `WWW-Authenticate`；
    - 有令牌时转发，`Authorization` 不变，带 `X-Forwarded-For` / `-Proto` / `-Host`；
    - 按用户限流：429 Problem Details，另一个用户不受影响，Redis 键是 `gw:rl:{sub}:tokens`；
    - `/api/admin/**` 的角色检查；
    - `/internal/**` 返回 404；
    - CORS 预检：允许的来源通过，其他来源返回 403；
    - Swagger UI 和文档匿名可访问，回调地址正确。
  - account 的集成测试在 `native` 策略下仍然全部通过。
- **其他产出：** `http/gateway.http`（`http-client.env.json` 增加 `gatewayUrl`）、`.run/gateway.run.xml`、Prometheus 目标 `host.docker.internal:8080`。
- 验证（`scripts/dev.sh up core obs`，account 和 gateway 都用 `bootRun` 启动，用 curl 走登录表单拿真实 Keycloak 令牌）：
  - `curl -i localhost:8080/api/me` → `401`，`application/problem+json`，`code: UNAUTHORIZED`，带 `WWW-Authenticate: Bearer`。
  - 带 alice 的令牌 → 200，返回 alice 的档案（`userId` 等于令牌的 `sub`），响应头 `X-RateLimit-Remaining: 39`。account 能返回这个用户，说明它收到并重新校验了同一个令牌；集成测试另外断言了请求头没有变化。
  - 连续发送 100 次 → 59 个 200、41 个 429（Problem Details，`code: TOO_MANY_REQUESTS`）。前 40 个用掉突发容量，之后按每秒 20 个补充，所以 200 比 40 多。同时 admin 的请求返回 200。Redis 中只有 `gw:rl:{<sub>}:tokens` / `:timestamp`，没有 `request_rate_limiter.*` 键。
  - 动态刷新：通过 Nacos API 把 `burst-capacity` 改成 5，约 1 秒后响应头 `X-RateLimit-Burst-Capacity` 变成 5，日志 `Refresh keys changed: [gateway.rate-limit.burst-capacity]`，没有重启；之后已改回 40。
  - `/internal/accounts/x/provision`（带 admin 令牌）→ 404 Problem Details。来自 `http://localhost:5173` 的 401 响应带 `Access-Control-Allow-Origin`。
  - Swagger UI：`/swagger-ui.html` → `/swagger-ui/index.html`，在内置浏览器中打开后显示 account 的文档，服务器地址是 `http://localhost:8080`；Authorize 对话框显示 "authorizationCode with PKCE"、client_id `web`；`swagger-initializer.js` 中 `usePkceWithAuthorizationCodeGrant: true`；Keycloak 接受回调地址 `http://localhost:8080/swagger-ui/oauth2-redirect.html`（授权请求返回登录页，而不是"无效的回调地址"）。**没做的：** 在弹出的 Keycloak 登录页输入密码、再点 "Try it out" 这一步没有在浏览器里手动操作，等价的请求（带同一 client 的令牌经网关调用 `GET /api/me`）用 curl 验证过。
  - 再次执行 `scripts/dev.sh up core obs`：没有发布任何配置（Nacos 里已有的保持不变）。
  - Prometheus 目标 `host.docker.internal:8080` 为 `up`，`application` 标签值有 `gateway`，所以 Grafana 大盘里能选到。
- 内存：gateway 预热后 RSS 232 MiB，比估算的每个服务 0.4 GB 低，见 `docs/verification/memory.md`。

---

## P1-T05 前端骨架

**目标：** Vue 前端可登录，有统一的布局、主题和多语言。

**实现要点：**
- `web/`：Vite 8 + Vue 3.5 + TypeScript + pnpm。目录按 design.md 12.1（`modules/`、`shared/`、`locales/`、`router/`、`styles/`）。
- Tailwind CSS 4 + shadcn-vue（Reka UI）；`styles/tokens.css` 定义设计令牌：主色蓝、中性灰阶、涨跌色（按偏好切换红涨绿跌 / 绿涨红跌）、圆角（卡片 16px、按钮全圆角）、间距 4 的倍数；亮 / 暗两套主题；字体 Inter，数字使用 `tabular-nums`。视觉参考 Coinbase 风格，**不使用 Coinbase 的名称、Logo、字体**。
- vue-i18n：`zh-CN`、`en-US`，默认跟随浏览器语言；登录后以服务端偏好为准。规则见 design.md 12.4：
  - 所有页面的文案（菜单、按钮、表单校验、提示、空状态、错误信息、图表标题）都走语言包，组件里不写任何文案；数字、金额、日期用 `Intl` 按当前语言格式化。
  - 中文只能出现在 `web/src/locales/zh-CN.*`；`.vue`、`.ts`、测试和注释里只用英文。
  - 语言包的 key 用英文点号分层（如 `nav.market`、`errors.INSUFFICIENT_PLATFORM_FUNDS`）；加一个测试校验 `zh-CN` 与 `en-US` 的 key 完全一致。
  - 跳转 Keycloak 登录时带上 `ui_locales`，让登录页与当前语言一致。
- 认证：oidc-client-ts，授权码 + PKCE，静默续期；路由守卫；未登录访问受保护页面时跳转登录。
- HTTP 客户端：自动带令牌，401 时尝试续期一次；错误按 Problem Details 的 `code` 到语言包中取文案（`errors.<code>`），找不到时显示通用错误提示并附 `traceId`。
- Pinia（用户、偏好）+ TanStack Query（服务端数据）。
- 页面：顶部导航（Logo 用项目自己的文字标识、行情、交易、资产、订单、策略、设置；未实现的页面显示"即将推出"）、首页占位、设置页（个人信息、语言、主题、涨跌颜色，修改后调用 `PUT /api/me/preferences`）。
- 工具：ESLint + Prettier；Vitest + Vue Test Utils + MSW（模拟 `/api/me`）。

**产出：** `web/`

**验证：**
```bash
pnpm -C web install
pnpm -C web test
pnpm -C web build
pnpm -C web dev
```
浏览器打开 http://localhost:5173：
1. 点击登录 → Keycloak 注册新用户 → 回到首页，右上角显示用户名。
2. 设置页切换英文、暗色、绿涨红跌，刷新页面后保持；切换语言后所有页面（含导航、"即将推出"占位、错误提示）都变成对应语言，登录页也跟着变。
3. 退出登录后访问设置页，自动跳到登录。

**Checklist：**
- [x] 目录结构符合 design.md 12.1（`shared/` 多了 `auth/`、`stores/`，已补进 design.md 12.1）
- [x] 登录、退出、静默续期可用
- [x] 中英文切换完整（无硬编码文案），`zh-CN` 与 `en-US` 的 key 一致性测试通过
- [x] 除 `web/src/locales/zh-CN.*` 外，`web/` 中没有中文（`scripts/check-no-chinese.sh` 通过）
- [x] 亮 / 暗主题、涨跌颜色切换生效并持久化到服务端
- [x] 单元测试通过，构建无警告

**说明（2026-11-30 完成时）：**
- **版本**（2026-11-30 的最新稳定版）：Vite 8.4、Vue 3.5.46、vue-router 5.5、Pinia 4.1、TanStack Vue Query 5.108、vue-i18n 11.4、oidc-client-ts 3.5、Tailwind CSS 4.3、reka-ui 2.12（shadcn-vue 2.9 的 CLI 生成组件）、`@lucide/vue`（`lucide-vue-next` 已弃用）、Vitest 5.1、MSW 3.0、ESLint 10、Prettier 3.10。pnpm 12.21（`packageManager` 固定），Node 26 LTS（`engines` 要求 ≥ 22.12）。
  - **TypeScript 用 6.0.3，不用最新的 7.0。** typescript-eslint 8.74 只支持 `typescript <6.1.0`；TS 7 是原生编译器，vue-tsc、typescript-eslint 依赖的 JS API 还没有完全跟上。
  - pnpm 12 默认拒绝执行依赖的安装脚本。唯一有脚本的依赖是 `vue-demi`（TanStack Query 带进来的），它的 postinstall 只负责在 Vue 2 / 3 的构建之间切换，Vue 3 是默认值，所以在 `web/pnpm-workspace.yaml` 里用 `allowBuilds: { vue-demi: false }` 明确禁止。
  - shadcn-vue CLI 生成组件时有两个问题，已手工修正：多装了一个无关的 npm 包 `cn`（CLI 把 utils 别名误当成包名，组件里的 `import { cn } from "cn"` 也改成了 `@/shared/utils/cn`）；根 `tsconfig.json` 必须带 `paths`，否则 CLI 报 `resolvedPaths: Required`。
- **目录**（design.md 12.1）：`modules/{market,trade,portfolio,orders,strategies,settings}`、`shared/{components/ui,components,composables,api,utils}`、`locales/`、`router/`、`styles/`、`main.ts`；`admin` 模块到 P4 再建。另外加了两个目录，已补进 design.md 12.1：
  - `shared/auth/`：OIDC 客户端和登录回调页；
  - `shared/stores/`：全局 Pinia store（登录状态、偏好），这两个 store 每个页面都要用，不属于某一个模块。
  
  测试辅助代码在 `src/test/`（MSW 模拟服务、挂载辅助函数）。
- **视觉。** 设计令牌在 `styles/tokens.css`（CSS 变量），Tailwind 通过 `@theme inline` 读取：
  - 主色蓝（oklch）、中性灰阶；
  - 圆角：卡片 16px，按钮全圆角（生成的 `Button` 改成了 `rounded-full`）；
  - 亮 / 暗两套主题：`<html>` 上的 `.dark` 类；
  - 涨跌色：`<html data-price-color="red-up|green-up">` 切换 `--up` / `--down`，组件里用 `text-up` / `text-down`；
  - 字体 Inter（`@fontsource-variable/inter`，本地打包，不走 CDN），中文回退到系统字体；数字用 `tabular-nums`。
  
  Logo 是自己画的折线图标加文字，名称走语言包（`app.name`）。没有使用 Coinbase 的名称、Logo、字体。
- **偏好**（`shared/stores/preferences.ts` + `shared/composables/useApplyPreferences.ts`）：
  - 偏好为 `null` 时跟随浏览器语言 / 系统主题（P1-T03 的用户决定）。浏览器语言里第一个受支持的语言生效，任何 `zh*` 都映射到 `zh-CN`，都不支持时用英文。
  - 登录后 `GET /api/me` 返回的服务端偏好覆盖本地值。
  - 修改时先在页面上生效（乐观更新），然后 `PUT /api/me/preferences`，失败就回滚并提示错误。多次修改放在同一个 TanStack mutation scope 里依次执行，快速连续点击不会互相冲突，触发乐观锁的 409。
  - 最近一次的偏好缓存在 `localStorage`，刷新页面时先用缓存显示，不会先闪一下浏览器语言。
  - **退出登录不清除偏好**：退出后的页面和下一次登录页仍然是用户选的语言。最初写的是退出时恢复"跟随浏览器"，实测发现选了英文的用户退出后，登录页变成了中文，不符合"登录页也跟着变"，所以改掉了。
- **认证**（oidc-client-ts，`shared/auth/userManager.ts` + `shared/stores/auth.ts`）：
  - 授权码 + PKCE（S256），client `web`，回调地址 `/callback`，scope `openid profile email`。
  - 令牌存在 `sessionStorage`（当前标签页），刷新页面后保持登录。
  - 静默续期用刷新令牌：在访问令牌到期前 60 秒自动续期；不用隐藏 iframe，也不用 check-session iframe（`monitorSession: false`，大多数浏览器默认拦截第三方 cookie）。
  - 跳转登录和退出时都带上 `ui_locales`：`zh-CN` / `en`，是 realm 的语言代码。
  - 路由守卫：`meta.requiresAuth` 的页面（交易、资产、订单、策略、设置）未登录时先跳登录，登录完成后回到原来要去的地址。首页（行情）不需要登录。
- **HTTP 客户端**（`shared/api/http.ts`）：直接请求网关 `VITE_API_BASE_URL`（`web/.env`，默认 `http://localhost:8080`，跨域由网关的 CORS 处理），不用 Vite 代理。
  - 自动带令牌；收到 401 时续期一次再重试。
  - 错误转成 `ApiError`（`status`、`code`、`traceId`、`detail`）；连不上服务器时 `code` 是前端自己定义的 `NETWORK_ERROR`。
  - 界面上通过 `useErrorMessage` 显示：语言包里有 `errors.<code>` 就用它，没有就显示通用提示并附 `traceId`。语言包里覆盖了 common-core 的全部错误码。
- **接口类型。** `shared/api/me.ts` 里的类型暂时是手写的，P1-T06 改成从 OpenAPI 生成。
- **页面：**
  - 顶部导航：图标、行情、交易、资产、订单、策略、设置；右上角已登录时显示用户名和下拉菜单（设置、退出），未登录时显示"登录"。
  - 首页：简介和登录按钮，下面是行情的"即将推出"占位。
  - 交易、资产、订单、策略：显示"即将推出"占位。
  - 设置页：
    - 个人信息：用户名、邮箱、注册时间（按当前语言用 `Intl` 格式化）、状态、用户 ID；
    - 偏好：语言（跟随浏览器 / 简体中文 / 英文）、主题（跟随系统 / 浅色 / 深色）、涨跌颜色，带涨跌示例，示例的百分比也用 `Intl` 格式化。
  - 404 页面、登录回调页、错误提示（可重试）。
- **语言包与检查：**
  - `locales/en-US.json`、`zh-CN.json` 是纯 JSON。语言名称在英文包里写英文（`Chinese (Simplified)`），因为中文只能出现在 `zh-CN.*` 里。
  - ESLint 打开了 `@intlify/vue-i18n/no-raw-text`：模板里出现任何文字（包括 `+2.35%`、`404` 这样的数字文本）都报错，实际抓到了这几处，已改成走 `Intl` 或变量。还打开了 `no-missing-keys`。
  - 测试代码同样不能有中文：中文断言一律读 `zh-CN.json` 的值，CJK 正则用 `\u` 转义写。
- **工具。** `pnpm lint`（ESLint，`--max-warnings 0`）、`pnpm format` / `format:check`（Prettier）、`pnpm test`（Vitest + jsdom + MSW）、`pnpm build`（`vue-tsc --build` 加 `vite build`）。生成的 shadcn-vue 组件保持原样，只调整了按钮圆角和 `cn` 的导入路径。
- **测试**（9 个文件，49 个）：
  - 语言包：key 完全一致、没有空文案、两种语言的占位符相同、英文包里没有中文、覆盖后端全部错误码；浏览器语言识别；Keycloak 语言代码。
  - HTTP 客户端：带令牌、401 后续期一次再重试、续期失败、未登录时不续期、解析 Problem Details、没有 `code` 时按状态码推断、网络错误、JSON 请求体。
  - 错误文案：中英文、`traceId`、未知错误码。
  - 偏好 store：跟随浏览器 / 系统、选定的值优先、`localStorage` 缓存；应用到 `<html>`（`lang`、`.dark`、`data-price-color`）。
  - 登录 store（用假的 UserManager）：恢复会话、过期后用刷新令牌续期、HTTP 客户端拿到令牌、登录带 `ui_locales` 和返回地址、回调后回到原页面、续期失败视为退出、退出带 `id_token_hint` 和 `ui_locales` 并保留偏好。
  - 导航：中英文、未登录显示登录按钮、已登录显示用户名、当前页高亮。
  - 路由守卫；"即将推出"占位（中英文）。
  - 设置页（MSW 模拟 `/api/me`）：显示档案、默认红涨绿跌、修改后 PUT 的请求体和页面效果、切换语言后整页变中文、保存失败回滚并提示、服务端偏好、加载失败的中文提示。
- **其他产出：** `.claude/launch.json`，给 Claude Code 的浏览器预览启动 `pnpm -C web dev` 用（2026-12-13 删除，`.claude/` 整个加进 `.gitignore`）。
- 验证：
  - `pnpm -C web install`、`test`（49 个通过）、`build`（无警告）、`lint`、`format:check` 都通过；`./gradlew build` 通过（包含中文检查）。
  - 浏览器验证（Claude Code 的内置浏览器，系统语言中文、深色模式；`scripts/dev.sh up core obs` 加 account、gateway 的 `bootRun` 和 `pnpm -C web dev`）：
    1. 首页按浏览器语言显示中文、按系统设置显示深色。点"登录"跳到 Keycloak 中文登录页（`ui_locales=zh-CN`、`code_challenge_method=S256`），自助注册一个测试用户 `e2e-bob` 后回到首页，右上角显示 `e2e-bob`；account 日志出现 `Created profile`，请求经过网关（`OPTIONS` 预检和 `GET http://localhost:8080/api/me` 都返回 200）。
    2. 设置页切换为英文、深色、绿涨红跌：整页（导航、日期格式、"即将推出"占位）立即变成英文，状态显示 "Saved"，数据库中是 `en-US / DARK / GREEN_UP`。刷新后保持不变。切换浅色同样生效。
       - 清空本地缓存后，页面先按浏览器显示中文；重新登录后，页面换成服务端保存的英文、浅色、绿涨红跌，并回到原来要去的 `/settings`。
       - 停掉 gateway 再打开设置页，显示英文错误提示 "Cannot reach the server…" 和重试按钮。
    3. 从菜单退出（Keycloak 会话一起结束）后访问 `/settings`，自动跳到 Keycloak 登录页，而且是英文（`ui_locales=en`），因为保留了用户选的语言。
  - 静默续期：把 `sessionStorage` 中令牌的到期时间改成 65 秒后再刷新页面，几秒内自动续期，换成了新的访问令牌、重新有 5 分钟有效期，Keycloak 令牌端点返回 200，页面没有跳转。没有等真实的 4 分钟。
  - 浏览器控制台没有错误。
  - 测试用户 `e2e-bob` 留在了本地 Keycloak 里（`scripts/dev.sh reset` 会清掉）。它的密码是临时生成的，没有写进仓库。

---

## P1-T06 前端接入 Gradle 与 API 类型生成

**目标：** 一条 Gradle 命令同时构建前后端；前端类型从后端 OpenAPI 自动生成。

**实现要点：**
- `web/build.gradle` 使用 `com.github.node-gradle.node` 插件：`./gradlew :web:build` 执行 `pnpm install --frozen-lockfile`、`pnpm test`、`pnpm build`。
- `pnpm gen:api`：用 openapi-typescript 从 gateway 聚合的 OpenAPI 文档生成 `shared/api/types.ts`（需要服务在运行），生成结果提交到仓库。
- `settings.gradle` 加入 `web`。

**验证：**
```bash
./gradlew build          # 包含 web 的测试与构建
pnpm -C web gen:api      # 服务运行时
git diff --stat web/src/shared/api/types.ts
```

**Checklist：**
- [x] `./gradlew build` 包含前端
- [x] 类型生成可用，前端调用 `/api/me` 使用生成的类型

**说明（2026-11-30 完成时）：**
- **Gradle 接入**（`web/build.gradle`，插件 `com.github.node-gradle.node` 7.1.0，版本在 `libs.versions.toml`）：
  - **不让 Gradle 下载 Node 和 pnpm**（`download = false`），用 PATH 上的 `node`（fnm 安装的 LTS）和 `pnpm`（corepack，版本由 `packageManager` 固定）。这是 `docs/setup/macos.md` 早就要求把 fnm 初始化写进 `~/.zprofile` 的原因。插件默认的 `pnpmSetup` 会用 npm 往 `web/.gradle` 里装最新版 pnpm（实测装的是 12.23.0，不是固定的 12.21.0），所以把这个任务关掉了。没有选择让插件下载 Node，因为那需要在项目里加 Node 发行版的仓库，和 `FAIL_ON_PROJECT_REPOS` 冲突，还要在 settings 里另配仓库。
  - 任务：
    - `pnpmInstall`：`pnpm install --frozen-lockfile`，锁文件和 `package.json` 不一致时直接失败；
    - `check` 依赖 `webTest`（`pnpm test`）、`webLint`（`pnpm lint`）、`webFormatCheck`（`pnpm format:check`）；
    - `assemble` 依赖 `webBuild`（`pnpm build`，输出 `web/dist`）。
    
    计划只写了"install、test、build"，我把 lint 和格式检查也放进了 `check`，这样 CI 也会检查。
  - 增量：每个任务以 `web/` 下除 `node_modules`、`dist`、`build` 以外的全部文件为输入；测试和检查任务没有产出文件，用 `web/build/pnpm/*.stamp` 记录成功，所以没改动时第二次运行全部是 UP-TO-DATE。
  - `settings.gradle` 加入 `web`。`./gradlew build` 现在包含前端，`./gradlew :web:build` 只构建前端。
- **OpenAPI 的空值规则**（common-web `NullabilityModelConverter`，springdoc 自动注册）：
  - 原来 springdoc 生成的文档里所有属性都是可选的、都不能为 `null`，按这个生成的类型是 `userId?: string`，和实际不符。
  - 现在 `com.cryptotrading` 下的类（枚举除外）和代码的空值约定（NullAway / JSpecify）一致：
    - 所有属性都列进 `required`（Jackson 会输出 `null`，所以键总是存在）；
    - 字段带 `@Nullable` 的属性允许 `null`：`type` 加上 `"null"`，有 `enum` 的话 `enum` 也加上 `null`，`$ref` 改成 `oneOf: [$ref, {type: null}]`。
  - account 的文档因此变成了：`username: string | null`、`language: 'zh-CN' | 'en-US' | null`、`userId: string`（必有）。只在服务引入了 springdoc 时生效（common-web 对 springdoc 是 `compileOnly`）。计划里没有这一项，是为了让生成的类型可用才加的。
- **类型生成**（`pnpm gen:api` → `web/scripts/gen-api.ts`，Node 直接运行 TypeScript）：
  - 先从网关的 Swagger UI 配置（`/v3/api-docs/swagger-config`）读出服务列表，也就是 Nacos `gateway.yaml` 里的 `springdoc.swagger-ui.urls`，再用 openapi-typescript 逐个生成，每个服务一个命名空间（`account.components['schemas']['MeResponse']`，服务名里的 `-` 转成驼峰），最后用 Prettier 格式化，写入 `src/shared/api/types.ts`。新增服务不用改脚本。
  - 网关地址默认 `http://localhost:8080`，可以用 `API_GATEWAY_URL` 覆盖。网关连不上时报一条说明怎么启动的错误，不覆盖已有文件。
  - 生成结果是确定的：重复生成，文件哈希不变。生成的文件开头有 `eslint-disable`，因为 `@typescript-eslint/no-namespace` 不允许命名空间。
  - `shared/api/me.ts` 改成从生成的类型取 `Me`、`Preferences`、`UpdatePreferencesRequest`、`Language` 等，原来手写的类型已删除；页面和测试不需要改动。
  - **openapi-typescript 7.13.0 的 peerDependency 是 `typescript ^5.x`**，本项目是 6.0.3（见 P1-T05 的说明），pnpm 会提示 peer 不匹配。实测生成正常（它只用 TypeScript 的 AST 工厂函数）。openapi-typescript 支持 TS 6 之后，这条提示会消失。
- **CI**（`.github/workflows/ci.yml`）：在 Gradle 之前加了 `actions/setup-node`（v7.1.0，固定到 commit SHA，`node-version: lts/*`），以及启用 pnpm 的步骤：`npm install --global corepack` 加 `corepack enable pnpm`，因为 Node 25 起不再自带 corepack。`actionlint` 通过。还没有在 GitHub 上实际跑过，推送后确认。
- 验证：
  - `./gradlew build` 通过。删掉 `web/node_modules`、`web/dist` 后从头运行，依次执行了 `pnpmInstall`（frozen）、`webFormatCheck`、`webTest`（49 个通过）、`webLint`、`webBuild`；再运行一次，`:web` 的任务全部是 UP-TO-DATE。
  - `pnpm -C web gen:api`（account、gateway 用 `bootRun` 启动）：生成 `account` 命名空间，写入 `web/src/shared/api/types.ts`；再生成一次，文件不变。`git diff --stat web/src/shared/api/types.ts` 目前没有输出，因为文件是新加的、还没有提交（`git status` 显示为 `??`）。
  - 前端改用生成的类型后，`vue-tsc`、ESLint、Prettier、49 个测试都通过。common-web 新增 `NullabilityModelConverterTest` 5 个测试，account、gateway 的集成测试仍然全部通过。

---

## P1-T07 E2E 冒烟测试

**目标：** 用一个端到端测试覆盖登录主流程，之后每个阶段往里加场景。

**实现要点：**
- `web/e2e/`，Playwright；测试前提：Compose `core` 与 gateway、account、web 已启动。
- 场景：注册新用户 → 登录 → 设置页显示该用户邮箱 → 切换语言 → 退出。
- `pnpm -C web e2e` 运行；CI 中暂不运行（P8 后加入每日任务）。

**验证：** `pnpm -C web e2e` 通过，失败时生成截图和录像。

**Checklist：**
- [x] 冒烟测试本地通过
- [x] 失败时有截图

**说明（2026-11-30 完成时）：**
- **工具：** `@playwright/test` 1.65.1，浏览器是 Playwright 自带的 Chromium（Chrome for Testing 159）。浏览器只需下载一次（`pnpm -C web exec playwright install chromium`），放在 `~/Library/Caches/ms-playwright`，不在仓库里。
- **配置**（`web/playwright.config.ts`）：
  - `baseURL` 是 `http://localhost:5173`；浏览器语言固定 `en-US`、浅色，测试结果不受本机语言影响；单 worker，不重试，因为所有测试共用一套本地环境。
  - `webServer` 自动启动 `pnpm dev`，已有 dev server 在跑时直接复用。
  - **失败时保存截图、录像和 trace**（`screenshot: 'only-on-failure'`、`video` / `trace: 'retain-on-failure'`），放在 `web/test-results/`；HTML 报告在 `web/playwright-report/`（`pnpm -C web e2e:report` 打开）。这两个目录已经在 `.gitignore` 里，也排除出了 Gradle 前端任务的输入和 Prettier 检查。
  - `e2e/global-setup.ts` 先检查 Keycloak、gateway、account 是否在运行，缺哪个就报哪个，并给出启动命令，不会等到测试超时。
- **场景**（`e2e/smoke.spec.ts`，一个测试分 5 步）：
  1. 首页显示标题；
  2. 点右上角"登录"，跳到 Keycloak，检查 `ui_locales=en`、PKCE `S256`；在注册页注册一个随机用户 `e2e-<随机串>`（随机密码，只在这次运行里存在）；回到首页，右上角显示这个用户名；
  3. 导航到设置页，显示这个用户的邮箱和用户名；
  4. 切换到简体中文：等到 `PUT /api/me/preferences` 返回 200 且 `language` 为 `zh-CN`；标题、导航变成中文，`<html lang="zh-CN">`；刷新后仍是中文（偏好从服务端取回）；
  5. 从账户菜单退出：回到首页，显示"登录"按钮；再访问 `/settings`，跳到 Keycloak 并显示登录表单（说明 Keycloak 会话也结束了），`ui_locales=zh-CN`。
  
  文案全部从 `src/locales/*.json` 读取，测试代码里没有中文，文案改了测试也不用跟着改。Keycloak 页面用字段 id 定位（`#username`、`#password-confirm` 等），不依赖 Keycloak 页面上的文字。
- **类型检查：** 新增 `tsconfig.e2e.json`（加入根 `tsconfig.json` 的 references），`pnpm build` 的 `vue-tsc --build` 也会检查 E2E 代码，ESLint、Prettier 也覆盖。Vitest 只跑 `src/**/*.spec.ts`，`./gradlew build` 不运行 E2E。按计划 CI 中暂不运行，P8 加入每日任务。
- 验证（`scripts/dev.sh up core obs`，account、gateway 用 `bootRun`，dev server 由 Playwright 启动）：
  - `pnpm -C web e2e`：1 个通过（约 3 秒）。再用 `--repeat-each=3` 连续跑 3 次也全部通过，没有出现不稳定。
  - 失败时的产物：临时加了一个故意失败的测试（跑完就删了），失败后 `web/test-results/<测试名>/` 下生成了 `test-failed-1.png`（截图，打开确认是失败时的页面）、`video.webm`、`trace.zip`、`error-context.md`。
  - 停掉 gateway 后运行：在 global setup 阶段直接失败，列出 gateway、account 两项和启动命令。
  - `./gradlew build` 和中文检查都通过。
  - 每次运行都会在本地 Keycloak 留下一个 `e2e-*` 用户（这次验证留下了 4 个），`scripts/dev.sh reset` 会清掉。

---

## P1-T08 Grafana 单点登录

**目标：** Grafana 改为 Keycloak 登录，只有管理员能进入。

**实现要点：**
- Grafana Generic OAuth 指向 Keycloak `grafana` client；`role_attribute_path` 把 `admin` 角色映射为 Editor；**严格模式**：没有 `admin` 角色的用户拒绝登录。
- 关闭 Grafana 本地登录表单（保留 Grafana 内置管理员仅作应急，密码在 `.env.local`）。

**验证：**
1. 用 `admin` 账号登录 Grafana 成功，可编辑大盘。
2. 用 `alice` 登录被拒绝。

**Checklist：**
- [x] 管理员可登录
- [x] 普通用户被拒绝
- [x] 本地登录表单已隐藏

**说明（2026-11-30 完成时）：**
- **配置**全部是 Compose 里 Grafana 的环境变量（`deploy/compose/docker-compose.yml`），没有新增文件：
  - Generic OAuth，client `grafana`（confidential，密钥 `GRAFANA_OAUTH_CLIENT_SECRET`，P1-T01 已经放进 realm 和 `.env.local`），scope `openid profile email`，开启 PKCE（S256）。
  - 浏览器跳转用 `http://localhost:8180`；Grafana 容器换令牌、取 userinfo 时走 Compose 内部网络 `http://keycloak:8180`。issuer 不变，靠的是 P1-T01 的 `KC_HOSTNAME_BACKCHANNEL_DYNAMIC`。
  - `GF_SERVER_ROOT_URL=http://localhost:3000/`，所以回调地址正好是 realm 里登记的 `http://localhost:3000/login/generic_oauth`。
  - 登录名取 `preferred_username`，邮箱、姓名取对应声明。用户在第一次用 Keycloak 登录时创建（`allow_sign_up`）；Grafana 自己的注册仍然关闭。
  - **角色：** `role_attribute_path = contains(roles[*], 'admin') && 'Editor'`，`roles` 声明来自 `grafana` client 的 realm 角色映射器。`role_attribute_strict = true`：表达式没有给出角色的用户（没有 `admin` 角色的人）登录被拒绝，而不是变成 Viewer。不能通过 SSO 获得 Grafana Server Admin。每次登录都会按 Keycloak 重新同步角色。
  - 退出：`signout_redirect_url` 指向 Keycloak 的 logout 端点（`client_id=grafana`，回到 `/login`），所以 Keycloak 会话也一起结束。实测 Keycloak 接受这个回跳地址。
- **本地登录表单关闭**：`GF_AUTH_DISABLE_LOGIN_FORM`，默认 `true`。登录页只剩 "Sign in with Keycloak" 按钮，`POST /login` 用户名密码登录也被拒绝（返回 400 `auth.client.notConfigured`）。
- **内置管理员只作应急：**
  - 改名为 `grafana-admin`，原来叫 `admin`，和 Keycloak 开发账号 `admin` 同名，Grafana 可能把两者关联起来，或者拒绝 SSO 登录。新建的数据卷由 `GF_SECURITY_ADMIN_USER` 直接创建为这个名字；已有的数据卷用 Grafana API（`PUT /api/users/1`）改名，没有删卷，原有数据都在。密码仍是 `.env.local` 的 `GRAFANA_ADMIN_PASSWORD`。
  - 应急用法：
    - 临时打开登录表单：`GRAFANA_LOGIN_FORM_DISABLED=false scripts/dev.sh up obs`，用完执行一次 `scripts/dev.sh up obs` 恢复（实测两个方向都生效）；
    - 或者直接用 HTTP Basic 认证调用 API（`curl -u grafana-admin:<密码> http://localhost:3000/api/...`）。Basic 认证没有关闭，端口只绑定 `127.0.0.1`。
- 验证（`scripts/dev.sh up core obs`）：
  - 登录页（内置浏览器截图确认）：只有 "Sign in with Keycloak"，没有用户名、密码输入框。
  - 1、2 两步用脚本走完真实的 SSO 流程：Grafana `/login/generic_oauth` → Keycloak 登录表单（PKCE S256）→ 回调 Grafana。脚本自己从 `.env.local` 读取开发账号密码，没有在浏览器里手动操作：
    1. `admin`：回调后跳到 `/`，`/api/user` 显示 `admin`（`admin@example.com`，`authLabels: Generic OAuth`，不是 Server Admin），组织角色 `Editor`；用这个会话创建大盘返回 200（测试用的大盘已删除）。
    2. `alice`：回调后被送回 `/login`，没有会话（`/api/user` 401）。Grafana 日志：`role_attribute_strict_violation ... could not evaluate any valid roles`。Grafana 里也没有创建 alice 这个用户，用户列表只有 `admin`（Generic OAuth）和 `grafana-admin`。
  - Grafana 启动日志里的 WARN 都是 Grafana 自己的提示（插件去重、`x_xss_protection` 弃用、搜索清单），和本次修改无关。

---

## P1-T09 清理示例服务

**目标：** 删除 P0 的 hello 服务。

**实现要点：** 删除 `services/hello`（以及 `settings.gradle` 中的 include）、运行配置 `.run/hello.run.xml`、HTTP 文件 `http/hello.http`、Prometheus 目标与 Nacos 配置（初始配置 `deploy/nacos/dev/hello.yaml`，以及 Nacos 命名空间 `dev` 中已发布的 `hello.yaml`）。

**验证：** `./gradlew build` 通过；Prometheus 目标中不再有 hello。

**Checklist：**
- [x] 所有 hello 相关文件已删除

**说明（2026-11-30 完成时）：**
- 删除：`services/hello`（含本地的 `build/`）、`settings.gradle` 中的 `include 'services:hello'`、`.run/hello.run.xml`、`http/hello.http`、`deploy/nacos/dev/hello.yaml`，以及 Prometheus 目标文件中的 `host.docker.internal:8090`。
- Nacos：通过管理 API 删除了命名空间 `dev` 中已发布的 `hello.yaml`。删除前确认过内容就是最初的初始配置，没有人改过。现在 `dev` 中只有 `account.yaml`、`common.yaml`、`gateway.yaml`。服务列表里也没有 `hello`：它是临时实例，进程停掉后就自动注销了。`deploy/nacos/dev/` 里已经没有这个文件，以后执行 `scripts/dev.sh up core` 也不会再发布它。
- 文档：README 删掉了"启动 hello"这一步（后面的步骤重新编号），目录表里去掉 hello；`docs/plan.md` 端口表删掉 8090 一行。P0 的计划说明、`docs/verification/` 中的实测记录、design.md 10.1 里"示例服务 hello RSS 234 MiB"这一实测值是历史记录，保留不改。
- 验证：
  - `./gradlew build` 通过，`./gradlew projects` 中不再有 `:services:hello`。
  - Prometheus 中 `services` 任务的目标只剩 `host.docker.internal:8080`（gateway）和 `:8081`（account）。
  - `git grep -i hello` 只能在上面说的历史记录里找到。

---

## P1 阶段验收

- [x] 浏览器可注册、登录、退出（P1-T05 的浏览器验证，P1-T07 的 E2E）
- [x] 设置页修改语言、主题、涨跌颜色并持久化（P1-T05：刷新后保持，数据库中有记录）
- [x] 所有请求经过 gateway，未登录 401，超频 429（P1-T04）
- [x] Swagger UI 可登录调用（见下面的说明）
- [x] Grafana 只允许管理员单点登录（P1-T08）
- [x] E2E 冒烟测试通过（P1-T09 结束时再跑了一次，通过）
- [x] `./gradlew build` 通过（含前端）

**阶段验收说明（2026-11-30）：**
- **Swagger UI 可登录调用。** P1-T04 时没有在浏览器里走完登录弹窗这一步，所以阶段验收时补做，用的是一个临时的 Playwright 脚本，跑完就删了，没有加进 E2E 用例：
  - 先在前端注册一个临时用户（`e2e-sw-<随机串>`），这样已经有了 Keycloak 会话；
  - 打开 `http://localhost:8080/swagger-ui.html`，点 Authorize，在对话框里确认（"authorizationCode with PKCE"，client `web`）。弹窗直接用已有的 Keycloak 会话完成登录并自动关闭，对话框显示 "Authorized"；
  - 对 `GET /api/me` 执行 "Try it out"：请求发到 `http://localhost:8080/api/me`，带 `Authorization: Bearer …`，返回 200 和这个用户的档案，响应头里有网关的 `X-RateLimit-*`。
  
  截图在本地 `web/test-results/swagger-ui-me.png`（不提交）。
- P1 的结果：浏览器里可以注册、登录、退出；设置页的语言、主题、涨跌颜色保存在服务端；所有接口都经过网关，带 JWT 校验、按用户限流和 Problem Details 格式的错误；Swagger UI 和 Grafana 都用 Keycloak 登录。前端测试、构建和 E2E 冒烟测试都可以用一条命令运行。
- 本阶段留在本地 Keycloak 里的测试用户（`e2e-*`、`e2e-sw-*`）用 `scripts/dev.sh reset` 清除。
