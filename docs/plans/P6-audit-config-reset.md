# P6 审计、配置管理与重置

**目标：** 为所有重要数据修改加上审计（与业务同事务、防篡改、可查询），实现业务配置的受控修改入口，以及用户自助重置账户。

**前置条件：** P5 完成。

**阶段结束时能看到：**
- 管理员审计页能查到每一次下单、撤单、开户、资金划拨、配置修改等操作，包括修改前后内容、操作人、IP、结果；
- 用户在设置页看到"我的操作记录"，并能一键重置账户（每 24 小时一次）；
- 管理员在配置页修改风控阈值，填写原因后立即生效，并留下审计记录；
- 人为篡改审计表中任一记录，校验任务立即告警。

**需要的 Compose profile：** `core`、`mq`、`obs`、`mock`

---

## P6-T01 审计事件契约

**实现要点：**
- `events-schema` 增加 `AuditEvent`，字段按 design.md 5.9.2；`before` / `after` 为 JSON 字符串。
- `audit.events` 的 key 为 `resourceType:resourceId`，6 个分区（P3-T01 已创建）。

**验证：** Schema 注册成功，兼容规则为 `BACKWARD`。

**Checklist：**
- [x] 字段与 design.md 一致

**完成说明（2026-12-08）：**
- Schema：`libs/events-schema/src/main/avro/audit/AuditEvent.avsc`（生成类 `com.cryptotrading.events.audit.AuditEvent`），公共字段 `eventId`、`eventType`（默认 `AuditEvent`）、`occurredAt`、`producer` 之后依次是 design.md 5.9.2 的字段。`service` 与公共字段 `producer` 取值相同，两者都保留（5.9.2 与 6.2 各自要求）。必填：`service`、`action`、`resourceType`、`resourceId`、`actorType`、`actorId`、`result`；可空（默认 `null`）：`onBehalfOf`、`clientIp`、`userAgent`、`traceId`、`errorCode`、`before`、`after`、`reason`。`actorType`、`result` 用字符串（与 `OrderEvent` 的 `side`、`status` 一致）。字段说明同步到 design.md 6.2。
- Topic 常量 `Topics.AUDIT_EVENTS`；`scripts/schema-register.sh` 的 `TOPIC_SCHEMAS` 加了 `audit.events|audit/AuditEvent.avsc`。`audit.events` 已由 `scripts/kafka-topics.sh` 建好（6 个分区，保留 30 天）。
- 测试：`audit/SchemaFilesTest`（`.avsc` 与生成类逐字一致）、`audit/AuditEventSchemaTest`（字段顺序与 design.md 一致、只有上述 8 个字段可空且都有默认值、缺必填字段时构建失败、二进制往返保留全部字段）。
- 验证：`scripts/schema-register.sh --dry-run` 8 个 Topic 全部兼容；正式注册 `audit.events-value` version 1，`GET .../artifacts/audit.events-value/rules/COMPATIBILITY` 返回 `BACKWARD`；再执行一次版本不变；`kafka-topics.sh --check` 无问题，`audit.events` `PartitionCount: 6`。

---

## P6-T02 `common-audit` 公共库（关键场景 8）

**目标：** 一个注解完成审计记录，且与业务变更同生同死。

**实现要点：**
- `@Audited(action, resourceType, resourceId = SpEL)`，只允许用在 `service.impl`（ArchUnit 规则）。
- 切面在业务方法所在事务内执行：方法执行前通过 `AuditSnapshotProvider` 取修改前快照，执行后取修改后快照，写入本服务的 `audit_outbox`（同一本地事务）。
- 执行者：有 JWT 时取 `sub`、角色决定 `USER` / `ADMIN`；`AuditContext.runAsSystem("system:xxx", ...)` 声明系统任务；`onBehalfOf` 由调用方设置（策略下单、重置卖单）。
- 上下文：`clientIp`（`X-Forwarded-For` 第一个值）、`userAgent`、`traceId`。
- 失败（业务异常）与拒绝（权限不足）在 `REQUIRES_NEW` 事务中记录，结果为 `FAILURE` / `DENIED`；权限不足通过安全层的拒绝处理器捕获。
- 脱敏：密钥、令牌、密文字段不记录（按字段名与注解 `@AuditMasked` 判断）。
- `audit_outbox` 投递复用 P4-T01 的 Outbox 组件，发送到 `audit.events`。

**验证（场景 8）：** 集成测试：
- 业务成功 → 审计记录存在；
- 业务回滚 → 审计记录不存在；
- 审计写入失败（模拟）→ 业务回滚；
- 权限不足 → 有 `DENIED` 记录；
- 快照中不含敏感字段。

**Checklist：**
- [x] 场景 8 全部断言通过
- [x] ArchUnit 规则限制注解位置
- [x] 系统任务执行者正确

**完成说明（2026-12-08）：**
- 用户决定：
  1. 安全过滤链的 403（已登录但没有角色或 scope）记为通用动作 `ACCESS_DENIED`：资源类型 `ENDPOINT`，资源 ID `<方法> <路径>`，结果 `DENIED`，错误码 `FORBIDDEN`，单独事务；401 不记。`@Audited` 方法内抛出的 `AccessDeniedException` 记在该方法自己的动作下。已加入 design.md 5.9.1。
  2. 服务 client 令牌（如 `svc-account` 调 ledger 内部接口）的执行者是 `SYSTEM`、`system:<client>`；`onBehalfOf` 由被调用方从请求里取（注解的 `onBehalfOf` 表达式或 `AuditContext.runOnBehalfOf`）。
- 新库 `libs/common-audit`（包 `com.cryptotrading.common.audit`，自动配置，服务只需加依赖）：
  - 公开：`@Audited(action, resourceType, resourceId, onBehalfOf, reason)`（后三项 SpEL，参数按名称、`#result` 为返回值）、`@AuditMasked`、`AuditSnapshotProvider`（每种资源类型一个 bean，重复时启动失败）、`AuditContext`（`runAsSystem` / `callAsSystem`、`runOnBehalfOf` / `callOnBehalfOf`，基于 `ScopedValue`）、`ActorType`、`AuditResult`、表结构 `db/fragments/audit_outbox.sql`（order、ledger 的 V1 已有同样的表，account 在 P6-T04 加）。
  - 切面是 `@Role(INFRASTRUCTURE)` 的 advisor（不依赖 AspectJ）。它和 `@Transactional` 的 advisor 默认都是最低优先级、顺序不确定，所以 `TransactionAdvisorFirst`（`PriorityOrdered` 的 BeanPostProcessor）把事务 advisor 提前一位，审计 advice 一定在业务事务里；没有事务时调用前抛 `IllegalStateException`。
  - 成功调用后 `resourceId` 仍为 null 视为配置错误，业务回滚；失败记录取不到 ID 时用 `-`。失败记录本身写入失败只记错误日志，抛给调用方的仍是业务异常。
  - 上下文：`clientIp` 取 `X-Forwarded-For` 第一个值（没有时取远端地址），`userAgent`（最长 512），`traceId` 取 MDC `traceId`，其次 `traceparent` 请求头。
  - 脱敏：用服务的 `JsonMapper` 序列化（金额与接口一致是字符串），去掉 `@AuditMasked` 属性和名称像密钥的属性 / Map 键（任意层级，整个对象一并去掉，如 `credentials`）。
- 复用 Outbox：common-mybatis 的 `OutboxStore` 可以指定表名；common-kafka 新增公开的 `OutboxFactory`（`eventOutbox(store)`、`dispatcher(store)`），默认的 `outbox` 也由它创建。common-audit 为 `audit_outbox` 建自己的 `EventOutbox` 和投递线程（`autowireCandidate = false`，不影响服务按类型注入 `OutboxDispatcher`），配置同 `crypto-trading.outbox.*`。Outbox 指标都加了 `table` 标签（`outbox` / `audit_outbox`），投递线程名改为 `outbox-dispatcher-<表名>`。
- common-web：新增 `AccessDeniedListener`，`ProblemDetailsSecurityHandler` 在写 403 之前通知所有监听器（异常只记日志）。
- ArchUnit：`AUDITED_ONLY_IN_SERVICE_IMPL` 改为按全名 `com.cryptotrading.common.audit.Audited` 匹配；common-audit 的 `AuditedPlacementTest` 用真实注解确认规则生效（改名会让它失败）。
- 测试：单元测试 15 个（脱敏、执行者判定、请求上下文、`AuditContext`、注解位置规则、ArchUnit）；集成测试 `AuditScenarioIntegrationTest` 11 个（PostgreSQL，投递关闭，从 `audit_outbox` 解码）：成功有记录且前后快照正确、调用方事务回滚后记录不存在、业务异常回滚并单独记 `FAILURE`、审计写入失败（把表改名）业务回滚、无事务调用直接失败、安全层 403 记 `ACCESS_DENIED`（含 IP、UA）、方法内拒绝记 `DENIED`、用户请求的执行者 / IP / UA / traceId、管理员 / 系统任务 / `onBehalfOf`、快照不含 `apiSecret` 和 `@AuditMasked` 字段、迁移脚本与片段一致；`AuditDeliveryIntegrationTest` 1 个（Kafka 4.4.0 + Apicurio：记录以 `WALLET:<id>` 为 key 到达 `audit.events`，行变为 `SENT`）。common-mybatis、common-kafka 的集成测试和 common-web 的测试全部通过。

---

## P6-T03 audit-service（关键场景 9）

**目标：** 审计集中存储，只追加、防篡改、可扩容、可查询。

**实现要点：**
- `services/audit-service`，端口 8087，标准目录结构。
- Flyway：`audit_log` 按月分区（Flyway 创建当前与下月分区，定时任务每月提前创建下一个）；`audit_chain_head(partition, last_seq, last_hash)`；`audit_chain_check`。
- 数据库权限：服务账号对 `audit_log` 只有 `INSERT`、`SELECT`；对链头表另有 `UPDATE`；`audit_log` 上的触发器拒绝 `UPDATE` / `DELETE`。
- 写入：每条消息在同一事务中 `SELECT ... FOR UPDATE` 锁住该分区链头 → `hash = SHA-256(last_hash + 规范化后的记录内容)` → 插入（`(partition, seq)` 唯一）→ 更新链头；`eventId` 去重。
- 每日校验任务：逐分区重算哈希链，断裂时 `audit_chain_broken{partition}=1` 并记录位置。
- 查询：`GET /api/admin/audit-logs`（admin；按操作人、动作、资源、时间筛选，分页；查询本身记 `AUDIT_QUERY`）；`GET /api/me/activity`（`actorId` 或 `onBehalfOf` 为本人）。
- 保留期 1 年：过期分区的归档删除写成运维脚本 `scripts/audit-archive.sh`（不自动执行）。
- gateway 路由 `/api/admin/audit-logs/**`、`/api/me/activity` → audit-service。

**验证（场景 9）：**
- 用数据库超级用户篡改一条记录 → 手动触发校验任务 → 指标为 1，日志指出分区与序号；
- 服务账号执行 `UPDATE` / `DELETE` 被拒绝；
- 两个 audit-service 实例同时运行并触发再平衡，链不分叉（`(partition, seq)` 无冲突、校验通过）。

**Checklist：**
- [x] 场景 9 全部断言通过
- [x] 分区自动创建
- [x] 查询接口权限正确，查询本身被审计

**完成说明（2026-12-08）：**
- 用户决定：
  1. 新增运行账号 `audit_app`：schema `audit` 的属主 `audit` 只给 Flyway 用，因为属主可以绕过授权和触发器。
     - `audit_app` 由 `scripts/dev.sh up core` 创建（`DB_ROLES`，密码 `DB_PASSWORD_AUDIT_APP`）。
     - 它对 `audit_log` / `audit_chain_seq` 只有 `INSERT`、`SELECT`，对链头另有 `UPDATE`。
  2. `(partition, seq)` 唯一由不分区的小表 `audit_chain_seq` 保证（分区表的唯一约束必须含分区键 `recorded_at`）。`eventId` 去重用 `consumed_event`。
- 服务 `services/audit-service`（8087）：
  - 监听 `audit.events`，消费组 `audit-service`，链号 = Kafka 分区号。
  - `AuditLogServiceImpl` 在一个事务里完成：去重 → 确保分区存在 → 锁链头（`FOR UPDATE`）→ 计算哈希 → 写 `audit_chain_seq` 和 `audit_log` → 更新链头。
  - 哈希格式见 design.md 5.9.4 的实现说明。
- 分区与触发器：
  - 月分区由 `SECURITY DEFINER` 函数 `ensure_audit_log_partition` 以属主身份创建；Flyway 建当月和下月，`PartitionJob` 每天补建，写入前也会检查。
  - 触发器拒绝 `UPDATE` / `DELETE` / `TRUNCATE`，对属主同样生效。
- 校验：
  - `ChainCheckJob`（每天 02:15 UTC，ShedLock）和 `POST /api/admin/audit-chain/check` 都写 `audit_chain_check`。
  - 断裂时 ERROR 日志 `Audit hash chain of partition N is BROKEN at seq M: ...`。
  - `audit_chain_broken{partition}` 由每个实例每 30 秒从库里刷新；`audit_events_total{service,action,result}` 也已上报。
- 查询：
  - `GET /api/admin/audit-logs`（筛选项 actorId、action、resourceType、resourceId、result、from、to，分页，按时间倒序），本身记 `AUDIT_QUERY`：资源 `AUDIT_LOG`，资源 ID 是筛选条件，例如 `actorId=...;action=...`，没有筛选时是 `all`。
  - `GET /api/me/activity` 返回 `actorId` 或 `onBehalfOf` 为本人的记录。
  - gateway 路由已加，排在 account 前面，因为 account 的 `/api/me/**` 会先匹配。
- 归档：`scripts/audit-archive.sh`，见 design.md 5.9.4。
  - 支持 `--dry-run`、`--keep-months`、`--out`，以及 `--container` / `--db-user` / `--db-name`（集成测试用）。
  - 转储放在 `backups/`，已加入 gitignore。
- 测试：
  - 单元测试 `AuditHashesTest`（规范化格式固定）和 ArchUnit。
  - 集成测试 12 个，PostgreSQL 的账号和 Compose 一致：
    - `HashChainIntegrationTest`（8 个）：
      - 超级用户篡改、删除、重写记录都能被发现（指标、日志、检查记录）；
      - `audit_app` 的 `UPDATE` / `DELETE` / `TRUNCATE` / `DROP` / 关触发器全部被拒，属主改数据被触发器拒绝；
      - 重复投递只存一条；8 个线程每条写两次时链不分叉；
      - 远期分区自动创建且属于属主；
      - 查询权限（admin 200、普通用户 403、未登录 401、参数错误 400）；`AUDIT_QUERY` 和 `ACCESS_DENIED` 写入 `audit_outbox`；个人记录只含本人。
    - `RebalanceIntegrationTest`（Kafka + Apicurio）：600 条事件发送期间，第二个实例加入、第一个实例退出，经过两次再平衡。每条事件只存一次，6 条链的 seq 连续，校验通过。
    - `ArchiveScriptIntegrationTest`（3 个，执行脚本本身）：
      - 过期分区转储后删除，锚点正确，剩余记录校验通过，之后的篡改仍能发现；
      - 试运行和不确认时什么都不改；
      - 链断裂时拒绝归档。
- 联调：
  - 在 Compose 环境用 `bootRun` 启动服务，用开发账号 admin、alice 的令牌验证：
    - 管理员查询记了 `AUDIT_QUERY`，alice 的 403 记了 `ACCESS_DENIED`，经 `audit_outbox` → Kafka 进入 `audit_log`；
    - alice 的 `/api/me/activity` 能看到自己的两条记录。
  - 篡改验证：超级用户改一条记录后手动校验，结果 `brokenSeq=2`，`audit_chain_broken{partition="3"}` 为 1，ERROR 日志写明分区和序号；随后已改回。
  - `audit_app` 的 `UPDATE` / `DELETE` 返回 `permission denied`。
  - gateway：Nacos 中的 `gateway.yaml` 已按仓库版本更新。正在运行的 gateway 没有重新加载路由，所以另起了一个实例（18080）验证，路由全部正确，验证后已停止。

---

## P6-T04 补齐各服务审计

**目标：** 把 P1–P5 中标注的 `// AUDIT:` 全部换成 `@Audited`。

**实现要点：** 按下表逐项实现快照提供者与注解；完成后加一个测试：源码中不再出现 `// AUDIT:` 标注。

| 服务 | 动作编码 | 位置 |
| --- | --- | --- |
| account | `ACCOUNT_PROVISION`、`PROFILE_UPDATE` | 开户、修改偏好 |
| order | `ORDER_CREATE`、`ORDER_CANCEL`、`ORDER_RECOVER` | 下单、撤单、UNKNOWN 恢复 |
| ledger | `FUNDS_ALLOCATE`、`FUNDS_FREEZE`、`FUNDS_RELEASE` | 开户划拨、管理员补发、冻结、解冻 |
| ledger | `BALANCE_INIT`、`BALANCE_ADJUST`、`FEE_ADJUST` | PLATFORM 初始化、对账确认、手续费调整 |

**验证：** 浏览器中下单、撤单、修改偏好后，`/api/admin/audit-logs` 中都能查到对应记录，修改前后内容正确。

**Checklist：**
- [x] 表中每个动作都有集成测试断言审计记录
- [x] 源码中不再有 `// AUDIT:`

**完成说明（2026-12-09）：**
- 用户决定：
  1. ledger 的审计记在业务入口：管理员补发、对账确认记在 `AdminFundsServiceImpl.allocate` / `ReconcileServiceImpl.confirm`（带管理员填写的理由）；开户划拨单独一步 `OpeningAllocation`，只有真的划拨时才记。底层的 `LedgerServiceImpl.allocate` / `reconcileAdjust` 不加注解。
  2. 本地拒单记为 `ORDER_CREATE` 的 `FAILURE`：`@Audited` 新增 `failedWhen` / `errorCode`，拒单原因作为错误码，订单照常保存。
- 各动作的资源类型、记录位置和执行者见 design.md 5.9.1 的实现表；`failedWhen` 和失败记录的写入时机见 5.9.3 的补充。
- common-audit：
  - `failedWhen` / `errorCode`。
  - `PendingFailures`：被注解的方法自己开启事务时，失败记录在事务结束、连接归还后再写。
    - 起因：ledger 的并发冻结测试里，50 个被拒的冻结每个占一个连接、再要一个连接写失败记录，连接池耗尽。
    - 新增 `concurrentFailuresDoNotExhaustThePool`（连接池 4，16 个线程同时失败）；去掉修复后这个测试失败。
  - 新增 `failureInsideTheCallersTransactionIsStillRecorded`。
- account：
  - 加入 common-audit、迁移 `V4__audit_outbox.sql`、快照 `ProfileSnapshots`（`USER_PROFILE`）。
  - `FundingRecords` 记 `ACCOUNT_PROVISION`；`updatePreferences` 记 `PROFILE_UPDATE`。
- order：
  - 快照 `OrderSnapshots`（`ORDER`，即接口返回的订单，含来源）。
  - `OrderRecords`：
    - `markFrozen` / `rejectNew` 记 `ORDER_CREATE`；
    - `rejectStuck` 记 `ORDER_RECOVER`；
    - `requestCancel` 在行锁下检查归属和状态并记 `ORDER_CANCEL`。
  - 撤单：
    - 令牌只为加锁前读到的可撤订单申请。
    - 加锁前不可撤、加锁后已变成可撤的订单（刚被接受），置 `CANCEL_REQUESTED`，撤单由轮询补发（指标 `order.cancel{result="deferred_to_poll"}`）。
  - `SubmitRecords.markResubmitting`、`TradeUpdateRecords.recoverUnknown` 记 `ORDER_RECOVER`；恢复任务以 `system:order-recovery` 执行。
- ledger：
  - 快照 `LedgerSnapshots`：`BALANCE` / `FREEZE` / `RECONCILE_DIFF`。
  - 加注解的方法：
    - `LedgerServiceImpl` 的 freeze / unfreeze / reclaim / dust / adjustFee；
    - `AdminFundsServiceImpl.allocate`、`ReconcileServiceImpl.confirm`；
    - `OpeningAllocation`；
    - `PlatformRecords`（由 `PlatformServiceImpl` 拆出，执行者 `system:ledger-platform-init`）。
  - 订单事件监听器以 `system:ledger-order-events` 执行。
- 检查：根项目 `checkNoAuditMarkers`（`scripts/check-no-audit-markers.sh`，属于 `check`）扫描 git 管理的文件（Markdown 除外），出现 `// AUDIT:` 即失败。
- 测试：
  - account `FirstVisitIntegrationTest`：`PROFILE_UPDATE` 前后内容；`ACCOUNT_PROVISION` 成功、PLATFORM 不足、ledger 不可用后重试。
  - order：
    - `OrderPlacementIntegrationTest`：成功、风控拒绝、余额不足；
    - `OrderCancelIntegrationTest`：撤单成功、重复撤单 409、别人的订单 404；
    - `OrderRecoveryIntegrationTest`：查到后接受、重新提交、`NEW` 卡住后拒绝。
  - ledger：
    - `InternalApiIntegrationTest`：开户划拨只记一次；冻结、重复冻结、冲突、余额不足、解冻、重复解冻、不存在；
    - `PlatformShortOfFundsScenarioTest`：管理员补发失败与成功；
    - `ReconcileIntegrationTest`：确认与重复确认；
    - `PlatformInitIntegrationTest`：`BALANCE_INIT`；
    - `OrderEventsIntegrationTest`：终态解冻；
    - `LedgerServiceIntegrationTest`：`FEE_ADJUST`、`FUNDS_DUST`、`FUNDS_RECLAIM`。

---

## P6-T05 业务配置管理接口

**目标：** 业务配置只能通过管理接口修改，并留下审计。

**实现要点：**
- account：`GET /api/admin/configs`（可管理的 Data ID 白名单：`risk.yaml`、`order.yaml`、`ledger.yaml`、`account.yaml`、`strategy.yaml`、`market-data.yaml`）、`GET /api/admin/configs/{dataId}`、`PUT /api/admin/configs/{dataId}`（`content`、`reason` 必填；先做 YAML 语法校验；通过 Nacos OpenAPI 写入；审计 `CONFIG_UPDATE`，`before` / `after` 为修改前后内容）。
- Nacos 鉴权：创建 `config-admin` 账号（仅 account 使用，可写上述 Data ID）、`ops` 账号（运维应急）；各服务使用只读账号。账号密码在 `.env.local` / Vault。
  - P0-T06 已由 `scripts/dev.sh` 建好 `svc-dev`（所有服务：配置只读、注册读写）和 `config-admin`（P6-T05 前可写 `dev` 中全部配置，已收窄）。本任务把 `config-admin` 的权限收窄到上述白名单 Data ID（资源写成 `dev:DEFAULT_GROUP:config/risk.yaml` 这样的形式），并新增 `ops` 账号。Nacos 3 没有 v1 / v2 OpenAPI，写配置用 `POST /nacos/v3/admin/cs/config`。详见 P0-T06 的说明。
- risk 收到配置刷新事件后，以系统身份记录 `RISK_RULE_APPLIED`（含新旧阈值）。

**验证：** 管理员通过接口把 R05 改为每分钟 5 次 → 立即生效（第 6 次下单被拒）→ 审计中有 `CONFIG_UPDATE` 和 `RISK_RULE_APPLIED`；用服务的只读账号写 Nacos 被拒绝。

**Checklist：**
- [x] 白名单外的 Data ID 拒绝修改
- [x] YAML 语法错误拒绝写入
- [x] 两条审计记录都存在

**完成说明（2026-12-09）：**
- 用户决定：risk 的 `RISK_RULE_APPLIED` 直接用 KafkaTemplate 发到 `audit.events`（risk 没有数据库，不加 Outbox；每个应用了变更的实例各记一条）；并发修改用 md5 保护（GET 返回 md5，PUT 带回，不一致 409 `CONFIG_CHANGED`，写入时再用 Nacos CAS）。
- account：`controller/AdminConfigController` → `ConfigServiceImpl`（`@Audited CONFIG_UPDATE`，资源类型 `CONFIG`，快照 `ConfigSnapshots` 读 Nacos 全文）→ `client/NacosConfigClient`（`config-admin` 登录 `/v3/auth/user/login`，按 `tokenTtl` 缓存令牌；读 `GET /v3/admin/cs/config`，写 `POST`，CAS 只认请求头 `casMd5`，表单字段无效；不存在返回 20004，CAS 失败 20005，均已对真实 Nacos 实测）。错误码 `AccountErrorCode`：`CONFIG_NOT_MANAGED`（403）、`INVALID_YAML`（400）、`CONFIG_CHANGED`（409）、`CONFIG_SERVICE_UNAVAILABLE`（503）。白名单在 account 的 `application.yml`（`account.config-admin.*`），密码来自 `.env.local` 的 `NACOS_CONFIG_ADMIN_PASSWORD`。
- risk：依赖 `libs:common-kafka`；`listener/RiskConfigChangeListener` 收到含 `risk.*` 的 `EnvironmentChangeEvent` 后，`RiskConfigAuditServiceImpl` 从 Environment 重新绑定阈值（不依赖 `RiskProperties` 是否已重绑）与上次比较，有变化才经 `client/AuditEventPublisher` 发送。risk 现在启动和运行需要 `mq`（Kafka 不可用时只是审计发不出去，风控照常）。
- `scripts/dev.sh`：`config-admin` 收窄为 6 个 `dev:DEFAULT_GROUP:config/<Data ID>` 读写；新增 `ops`（`dev:*:config/*` 读写，`NACOS_OPS_PASSWORD`）；列表中已不存在的权限由 `prune_nacos_permissions` 删除。gateway 的 account 路由加 `/api/admin/configs/**`（`deploy/nacos/dev/gateway.yaml`；已有环境要在 Nacos 中同样修改）。
- 测试：account `AdminConfigIntegrationTest`（假 Nacos `NacosStub`：白名单、YAML、md5 冲突、新建、Nacos 故障、非管理员、各审计记录）、`YamlCheckTest`；risk `RiskGrpcIntegrationTest.ruleParametersChangeWithoutARestart` 断言 `RISK_RULE_APPLIED`。
- 实测：`config-admin` 读 `common.yaml`、写白名单外 Data ID 均 403，`svc-dev` 写配置 403，`ops` 可写；管理员经 gateway 把 R05 改为 5 → risk 日志 `max-orders-per-minute=30 -> 5` → 连续 6 笔限价买单第 6 笔 `REJECTED_LOCAL R05` → 审计查询到 `CONFIG_UPDATE`（SUCCESS，以及白名单外 DENIED、YAML 错误和 md5 不一致的 FAILURE）和 `RISK_RULE_APPLIED`；之后改回 30，测试订单已撤销。

---

## P6-T06 交易限制：重置期间拒单

**目标：** 实现 P5 预留的 `UserTradingGuard`。

**实现要点：**
- account 在重置开始时写 Redis `account:status:{userId} = RESETTING`，结束时删除；order 的 `UserTradingGuard` 检查该键，存在则拒绝（`REJECTED_LOCAL`，原因 `ACCOUNT_RESETTING`）。`source = RESET` 的系统订单不受限制。
- 该键已列在 design.md 6.3。

**验证：** 手动设置该键后下单被拒，删除后恢复。

**Checklist：**
- [x] 系统卖单不受限制

**完成说明（2026-12-09）：**
- order：`service/impl/ResetTradingGuard` 取代 P5 的放行实现；`UserTradingGuard.blockReason(userId, source)` 多了订单来源，`RESET` 订单直接放行、不读 Redis。键存在（不看值）即拒单，原因 `ACCOUNT_RESETTING`（新增到 `RejectReason`，前端两个语言包已加文案）。
- 文档没有规定 Redis 读不到时怎么办：按 design.md 5.3.2 中 risk 不可用时的做法不放行，拒单原因用已有的 `TRADING_BLOCKED`。
- 拒单照常记审计 `ORDER_CREATE` `FAILURE`（错误码 `ACCOUNT_RESETTING`）。
- 测试：`ResetTradingGuardTest`（无键、有键、`RESET` 不读 Redis、Redis 故障）；`OrderPlacementIntegrationTest.ordersOfAResettingAccountAreRejectedExceptTheResetsOwn`（真实 Redis：手动单被拒且不冻结、`RESET` 卖单冻结入队、删键后恢复）。
- 实测：给 admin 设 `account:status:{sub} = RESETTING` 后经 gateway 下单 → `REJECTED_LOCAL ACCOUNT_RESETTING`，审计 `ORDER_CREATE FAILURE ACCOUNT_RESETTING`；删除键后同样的单 `FUNDS_FROZEN`（之后已撤单）。

---

## P6-T07 自助重置 Saga

**目标：** 实现 design.md 5.1.2 的重置流程。

**实现要点：**
- account：Flyway `account_reset`（状态、当前步骤、开始时间、各步骤结果）；服务特有目录 `reset/`。
- `POST /api/me/reset`：检查 24 小时限制（Redis `account:reset-lock:{userId}`）→ 创建重置记录 → 异步执行；接口立即返回 202。
- 步骤（每步完成即持久化，可从断点继续）：
  1. 设置 `RESETTING`；
  2. 调用 order `POST /internal/users/{userId}/cancel-all`，等待全部订单终态；
  3. 查询 ledger 该用户非 USD 持仓；对每种资产，数量达到最小下单量的部分调用 order `POST /internal/orders` 提交市价卖单（`source = RESET`，`onBehalfOf` 为该用户，审计执行者为 `system:account-reset`），等待成交；
  4. 调用 ledger `POST /internal/accounts/{userId}/reset`：零头转给 PLATFORM（`DUST`）、全部 USD 归还 PLATFORM（`RECLAIM`）、重新划拨开户金额（`ALLOCATE`）；
  5. 调用 strategy `POST /internal/users/{userId}/pause-all`（strategy 在 P7 实现；本阶段该步骤为"服务未部署时跳过并记录"，P7-T09 去掉跳过逻辑）；
  6. 清除 `RESETTING`，推送 `user:notice` `RESET_DONE`。
- 恢复任务（ShedLock，每分钟）：继续执行卡住超过 5 分钟的重置。
- 审计 `ACCOUNT_RESET`（`before` 为重置前各资产余额）；ledger 中 `FUNDS_RECLAIM`、`FUNDS_DUST` 审计。
- order、ledger 新增的内部接口使用 `svc-account` 客户端凭证。

**验证：** 用户持有 BTC 与挂单 → 发起重置 → 挂单被撤、BTC 卖出、余额恢复 1,000 USD；24 小时内再次重置返回 429 并提示下次可用时间。

**Checklist：**
- [x] 每一步可重入
- [x] 零头处理正确
- [x] 24 小时限制正确

**完成说明（2026-12-09）：**
- 用户决定（2026-12-09）：卖不出去的资产最多卖 3 轮，剩下的作为零头转给 PLATFORM；PLATFORM 的 USD 不足时重置照常完成，余额 0 USD、`INSUFFICIENT_PLATFORM_FUNDS`，由管理员补发；审计在开始和结束各记一条 `ACCOUNT_RESET`。细节写进了 design.md 5.1.2 和 7.2。
- ledger：`GET /internal/accounts/{userId}/balances`；`POST /internal/accounts/{userId}/reset`（`AccountResetServiceImpl`，按 `resetId` 幂等，有冻结 409 `RESET_NOT_READY`；DUST → RECLAIM → 再划拨，审计 `FUNDS_DUST` / `FUNDS_RECLAIM` / `FUNDS_ALLOCATE`）。
- order：新契约库 `libs/order-api`（`OrderInternalApi`）；`InternalOrderController` 的 `POST /internal/orders`（只接受 `RESET`，复用下单的幂等键，重复调用即查询）和 `POST /internal/users/{userId}/cancel-all`（`CancelService.cancelAll`），审计执行者 `system:account-reset`、代该用户。
- account：
  - `account_reset`（V5，同一用户只能有一条 `RUNNING`，部分唯一索引）+ `shedlock`；
  - `ResetServiceImpl`（检查开户状态、`SET NX` 24 小时锁、读余额、建记录）、`ResetRecords`（每步一个事务，带版本号）、`ResetSnapshots`（资源类型 `ACCOUNT_RESET`）、`reset/ResetSaga`（步骤见 design.md 5.1.2）、`job/ResetRecoveryJob`；
  - 账户新依赖 Redis（`spring.data.redis.password`）和 ShedLock；Nacos `account.yaml` 加了 `account.reset.interval: 24h`（已有的 Nacos 配置不会被覆盖，没有这项时用默认值 24h）。
- 可重入：一个步骤的外部调用成功后、推进记录前崩溃，再执行一次结果相同（撤单幂等；卖单幂等键 = 重置 ID + 轮次 + 资产；ledger 按重置 ID 幂等；`FINISH` 先删状态键再标记完成）。
- 零头：可用量按 `qtyIncrement` 向下取整后小于 `minOrderSize` 的不卖，由 ledger 作为 `DUST` 转给 PLATFORM。
- 测试：
  - `AccountResetIntegrationTest`（PostgreSQL + Redis，`ResetWorld` 模拟 ledger 和 order）：完整流程和审计、24 小时 429、卖出一直失败 3 轮后转零头、PLATFORM 不足、恢复任务接管中途停下的重置、未开户 409；
  - ledger `InternalApiIntegrationTest` 和 order 的撤单、下单集成测试各补了重置用例；
  - 契约：ledger `contracts/account/`（balances、reset、reset_not_ready），order `contracts/account/`（reset_sell、cancel_all），account 的 `LedgerClientContractTest` / `OrderClientContractTest`；
  - 每一步崩溃后恢复、重置后对账恒等式留给 P6-T08。
- 实测（alpaca-mock，经 gateway，admin 账号）：先市价买入 100 USD 的 BTC（0.0022 BTC），再挂一笔限价买单（冻结 21.80 USD）→ `POST /api/me/reset` 202 → 约 5 秒完成：挂单 `CANCELED`，BTC 由 `source = RESET` 的市价卖单全部卖出，余额只剩 1,000 USD，档案 `ACTIVE` / `FUNDED`；`step_results` 记录了每一步，strategy 记为跳过。再次重置 429 `RESET_TOO_SOON`，`nextAvailableAt` 为开始时间加 24 小时，Redis 锁 TTL 约 86,400 秒，`account:status:{sub}` 已删除。audit-service 中依次有 `ACCOUNT_RESET`（开始，用户本人）、`ORDER_CANCEL` / `ORDER_CREATE`（`system:account-reset` 代用户）、`FUNDS_DUST`、`FUNDS_RECLAIM`、`FUNDS_ALLOCATE`、`ACCOUNT_RESET`（结束，`system:account-reset` 代用户）。

---

## P6-T08 重置场景测试（关键场景 7）

**实现要点：** 集成测试（mock）：
- 在每一步之后模拟进程崩溃，恢复任务从断点继续并最终完成；
- 重置期间用户下单被拒；
- 持仓低于最小下单量时转为零头，PLATFORM 余额相应增加；
- 全过程后对账恒等式成立。

**Checklist：**
- [x] 场景 7 全部断言通过

**完成说明（2026-12-09）：**
- 用户决定（2026-12-09）：测试按服务拆分（各服务测自己的部分，服务之间靠 P6-T07 的契约测试衔接），account 的崩溃用真实进程 `kill -9`。
- account `ResetCrashScenarioTest`（断点续做）：
  - account 作为独立进程从自己的运行时 classpath 启动（Gradle 系统属性 `scenario.service-classpath`，写法同 order / market-data 的故障切换测试，`ChildProcess` 复制了一份）；ledger、order、strategy 由测试 JVM 里的 `ResetWorld` 模拟，它在设好的 `CrashPoint` 杀掉当前进程。
  - 一次重置依次在 6 处被杀：`SET_STATUS` 之后、`CANCEL_ORDERS` 之后、卖单已下单冻结但响应丢失、`SELL_ASSETS` 之后、ledger 已重置但响应丢失、strategy 已暂停但响应丢失；每次由新进程的恢复任务（`stuck-after` 设为 2 秒）接管，第 7 个进程完成重置。
  - 断言：每次被杀时重置仍是 `RUNNING`、Redis `account:status:{userId}` 一直存在（order 据此拒单，P6-T06 的 `OrderPlacementIntegrationTest` 覆盖）；重复执行的步骤没有重复的效果（只下了一笔 BTC 卖单，ledger 重置只生效一次，ETH 零头没有卖）；结束后余额 1,000 USD、状态键已删、档案 `ACTIVE` / `FUNDED`，结束审计只有一条。
  - `FINISH` 没有外部调用、单独设崩溃点：它先删状态键、再在一个事务里标记完成，崩溃后重做也只是重复删键和通知。
  - 重置由一条卡住的 `RUNNING` 记录开始（请求路径见 P6-T07 的 `AccountResetIntegrationTest`）。整个测试约 30 秒。
- ledger `scenario/ResetScenarioTest`（零头与对账）：真实 ledger，Alpaca 账户由测试按成交独立计算（手续费 0.25%，按资产单位向上取整）。用户买入 BTC、ETH，重置卖出全部 BTC 和 ETH 中达到最小下单量的部分（`source = RESET`，经 `OrderFilled` 入账）→ 重置：0.000075 ETH 作为 `DUST` 转给 PLATFORM，PLATFORM USD 增加"用户 USD − 1,000"，用户回到 1,000 USD；前后不变式 1、3 成立，对账（不变式 4）`OK` 无差异；重复调用重置不再记分录。
- 重置期间拒单：order 的 `ResetTradingGuardTest`、`OrderPlacementIntegrationTest.ordersOfAResettingAccountAreRejectedExceptTheResetsOwn`（P6-T06）。
- 同时修改了 `ResetWorld`：卖单在第二次读余额时成交（这样崩溃后的实例能看到冻结并等待），ledger 重置按 `resetId` 幂等，增加 strategy 的 `pause-all`。

---

## P6-T09 前端：设置页、审计页、配置页

**实现要点：**
- 设置页：
  - "重置账户"按钮：说明后果，二次确认；显示下次可重置时间；重置中显示进度；完成后提示。
  - "我的操作记录"列表（分页）。
- `/admin/audit`：筛选（操作人、动作、资源、时间范围）、列表、详情（修改前后内容对比）。
- `/admin/configs`：选择 Data ID、编辑 YAML、修改前后差异预览、原因必填。
- E2E：用户重置流程；管理员修改配置后在审计页查到记录。

**Checklist：**
- [x] 重置需要二次确认
- [x] 审计详情显示前后对比
- [x] 配置修改有差异预览
- [x] E2E 通过

**完成情况（2026-12-09）：**
- 设置页（`modules/settings`）：
  - `ResetCard`：说明重置的效果；"重置账户"先弹出确认对话框（列出撤单、卖出、USD 恢复为开户金额、24 小时一次），确认后才 `POST /api/me/reset`；
  - 显示上次重置时间和下次可重置时间（`GET /api/me/reset` 的 `nextAvailableAt`），时间未到、未开户（`PENDING`）或重置进行中时按钮不可用；
  - 重置进行中每 2 秒查询一次，按步骤显示进度；同时监听 `user:notice`，收到 `RESET_DONE` 立即重新查询；
  - 完成后弹出提示（平台资金不足时提示等待补发），并让 me、余额、订单、操作记录的查询失效。
  - `ActivityCard`：`GET /api/me/activity`，每页 10 条，动作按 `audit.actions.<码>` 翻译，代用户执行的显示"系统"。
- 管理页：三个管理页面顶部共用 `AdminNav`（平台资金 / 审计日志 / 业务配置），导航栏的"管理"入口不变。
  - `/admin/audit`：按操作人、动作、资源类型、资源 ID、结果、时间范围（本地时间转成 ISO 时刻，`to` 不含）筛选，点"查询"才发请求（每次查询本身记 `AUDIT_QUERY`），每页 20 条；点一行打开详情：操作人、代表用户、原因、IP、User-Agent、trace、链号 / 序号，以及修改前后的差异。
  - `/admin/configs`：选 Data ID，编辑 YAML，下方实时显示差异，原因必填；保存时带上读取时的 `md5`，409 `CONFIG_CHANGED` 时提供"加载最新版本"；YAML 不合法时显示服务端的错误详情；有未保存修改时不能切换到其他配置，可"撤销修改"。
- 差异：`shared/utils/lineDiff.ts`（按行的 LCS，不引入依赖），`shared/components/DiffView.vue` 显示，未修改的部分只保留变化前后各 3 行。审计快照先格式化成键排序的 JSON；含换行的字符串（配置内容）按行展开成块，所以配置修改的审计记录也能看到具体改了哪几行。
- E2E：
  - `e2e/reset.spec.ts`：新用户注册后在设置页取消一次、确认一次，等到完成提示，确认按钮变为不可用，操作记录里出现"重置账户"。
  - `e2e/admin.spec.ts`：开发账号 `admin`（密码取环境变量或 `.env.local` 的 `KEYCLOAK_DEV_ADMIN_PASSWORD`）修改 `risk.yaml`，只替换一行 `# e2e-run:` 注释，规则不变；先检查空原因被拦下，保存后在审计页按 `CONFIG_UPDATE` + `risk.yaml` 查到记录，详情里能看到新增的那一行。
  - `global-setup.ts` 加了 audit-service。
- 验证：`pnpm -C web build`、`pnpm -C web test`（157 个）、`./gradlew build` 通过；`pnpm -C web e2e` 4 个场景全部通过；在浏览器中以 admin 检查了三个页面。

---

## P6-T10 Grafana"审计"大盘 v0

**实现要点：** Grafana 增加 PostgreSQL 数据源（只读账号，只能读 `audit` schema）；面板：审计事件数（按动作、结果）、最近失败 / 拒绝操作、管理员操作列表、各分区哈希链校验状态。Keycloak 登录事件在 P8 加入。

**Checklist：**
- [x] 数据源账号只读
- [x] 大盘以文件形式提交

**完成情况（2026-12-09）：**
- 只读账号 `grafana_audit`（密码 `DB_PASSWORD_GRAFANA_AUDIT`）：
  - 由 `scripts/dev.sh` 的 `DB_ROLES` 创建。`DB_ROLES` 新增第 4 个字段 `readonly`，给角色设置 `default_transaction_read_only = on`。
  - 权限由 audit-service 的 Flyway `V2__grafana_reader.sql` 授予（占位符 `readerUser`）：`audit` schema 的 USAGE、`audit_log` 元数据列的 SELECT、`audit_chain_check` / `audit_chain_head` / `audit_chain_anchor` 的 SELECT。列权限加在分区父表上，以后新建的分区同样生效。
  - 读不到 `before` / `after` 快照、`client_ip`、`user_agent`：Grafana 里的查询不留审计，而 audit-service 的管理员查询会记 `AUDIT_QUERY`，看快照要去 `/admin/audit`。
  - 实测：除 `audit` 外只能使用 TimescaleDB 自带的目录 schema（扩展授权给所有角色，里面没有业务数据）；没有 SELECT 以外的表权限。
  - `HashChainIntegrationTest.grafanaReaderOnlyReadsMetadata` 验证：能读元数据；读快照、IP、`SELECT *`、`audit_outbox`、`consumed_event` 都被拒绝；写入默认报只读事务，关掉只读后也因为没有权限被拒绝。
- 数据源 `deploy/grafana/provisioning/datasources/audit-postgres.yml`：名称 `Audit DB`，uid `audit-postgres`，连接 `postgres:5432/crypto`，最多 2 个连接。密码由 Compose 以环境变量 `DB_PASSWORD_GRAFANA_AUDIT` 传给 Grafana。
- 大盘 `deploy/grafana/dashboards/audit.json`（uid `audit`，标题 `Audit`）：
  - 变量 Service、Action：取时间范围内出现过的值，可多选，"All" 不加筛选，没有数据时也不会生成非法 SQL。
  - Overview：事件数、失败 / 拒绝数、管理员操作数、损坏的链数（大于 0 标红）、最近一次校验时间。
  - Events：按结果堆叠的事件柱状图（最小间隔 10 分钟）、按动作统计的表（成功 / 失败 / 拒绝 / 合计）。
  - Failures and administrators：最近 100 条失败 / 拒绝操作、最近 100 条管理员操作（含原因）。
  - Hash chains：每条链最近一次校验的状态（OK / BROKEN / NOT CHECKED）、校验时间、已校验条数、链头序号、之后新增的未校验条数、损坏位置和详情。
  - Keycloak 登录事件按计划在 P8 加入。
- 验证：
  - `./gradlew build`、audit-service 集成测试通过；
  - `scripts/dev.sh up core mq mock obs` 创建了账号，重启 audit-service 后 V2 已执行；Grafana 数据源健康检查返回 OK，经 Grafana 查询快照列返回 `permission denied`；
  - 浏览器中以 Keycloak `admin` 登录 Grafana 检查大盘：全部面板有数据；按服务筛选正常；没有数据的时间范围显示 0；手动校验后链状态为 OK。

---

## P6 阶段验收

- [x] 场景 7、8、9 自动化测试通过
- [x] design.md 5.9.1 表中所有已实现服务的动作都有审计
- [x] 业务配置只能通过管理接口修改
- [x] 用户可自助重置并查看操作记录
- [x] 管理员审计页、配置页、Grafana 审计大盘可用

**阶段验收说明（2026-12-09，alpaca-mock）：**
- **测试**：`./gradlew build integrationTest --continue` 通过：JVM 单元测试 929 个、集成测试 278 个、契约测试 36 个（按各模块 `build/test-results` 统计），没有失败和跳过。输入没有变化的任务复用了当天之前通过的结果。前端 158 个测试通过。
- **关键场景**（集成测试）：
  - 场景 7：account `ResetCrashScenarioTest`（真实进程 `kill -9` 后续做）、ledger `ResetScenarioTest`（零头、对账）、order `OrderPlacementIntegrationTest`（重置期间拒单）；
  - 场景 8：common-audit `AuditScenarioIntegrationTest`（审计与业务同事务）；
  - 场景 9：audit-service `HashChainIntegrationTest`（篡改检测）、`RebalanceIntegrationTest`（两实例再平衡不分叉）。
- **审计覆盖**：5.9.1 中已实现服务的 18 个动作在生产代码里都有记录位置：
  - account：`ACCOUNT_PROVISION`、`ACCOUNT_RESET`、`PROFILE_UPDATE`、`CONFIG_UPDATE`；
  - order：`ORDER_CREATE`、`ORDER_CANCEL`、`ORDER_RECOVER`；
  - ledger：`FUNDS_ALLOCATE` / `RECLAIM` / `DUST` / `FREEZE` / `RELEASE`、`BALANCE_INIT`、`BALANCE_ADJUST`、`FEE_ADJUST`；
  - risk：`RISK_RULE_APPLIED`；
  - audit-service：`AUDIT_QUERY`；
  - 安全层：`ACCESS_DENIED`。

  每个动作都有集成测试检查对应的审计记录。开发库 `audit_log` 中已出现其中 14 个；`BALANCE_INIT`、`BALANCE_ADJUST`、`FEE_ADJUST`、`ORDER_RECOVER` 在 P6 之后还没有实际发生，只由测试覆盖。strategy（P7）和 Keycloak 事件（P8）还没实现。
- **配置只能经管理接口修改**：用 Nacos v3 管理接口实测，对不存在、不在白名单里的 `acceptance-probe.yaml` 写入：
  - 匿名、`svc-dev`（服务只读账号）、`config-admin`（account）都返回 403；
  - `config-admin` 读白名单外的 `common.yaml` 也是 403；`svc-dev` 读配置正常；
  - 之后用 `ops` 确认这个 Data ID 没有被创建。
  - 代码里只有 account 的 `NacosConfigClient` 写 Nacos。`scripts/dev.sh` 只发布不存在的初始配置；`ops` 账号只供人工应急。
- **浏览器**：E2E（`pnpm -C web e2e`）4 个场景通过：`reset.spec.ts`（二次确认、完成提示、24 小时限制、操作记录）、`admin.spec.ts`（配置页差异预览与原因、审计页查到记录和前后对比），以及 smoke、trading。Grafana `Audit` 大盘在 P6-T10 中用浏览器检查过，本次又确认了数据源健康和 14 个面板都在。
- **验收中修复**：审计页用相同的筛选条件再次查询时，查询 key 不变，页面一直显示缓存、不重新请求，新到的记录看不到。E2E 在 audit-service 稍慢时会因此失败。现在相同条件再次查询会强制重新读取，并加了单元测试。
- **开发环境**：
  - 6 次重置全部 `DONE`，Redis 没有残留的 `account:status:*`；
  - account、order、ledger 的 `outbox` / `audit_outbox` 全部 `SENT`；
  - 订单没有停在中间状态的（8 `FILLED`、13 `CANCELED`、5 `REJECTED_LOCAL`）；
  - ledger 每种资产的分录之和都是 0。
- **已知问题（之后处理）**：
  - P5 验收记下的三项已知问题本次没有复查；
  - Keycloak 用户事件接入审计大盘在 P8；
  - 归档脚本 `scripts/audit-archive.sh` 只在集成测试里跑过，开发库的分区还没有到归档期限。
