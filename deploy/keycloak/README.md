# Keycloak realm

`realm-crypto-trading.json` 是 realm `crypto-trading` 的完整配置（design.md 8.1），Compose `core` 启动 Keycloak 时自动导入（`start-dev --import-realm`）。

- **只在 realm 不存在时导入。** 已存在的 realm 不会被文件覆盖（`IGNORE_EXISTING`）。要让文件里的修改生效，可以在管理控制台删除 realm 后重启 Keycloak，或删除 PostgreSQL 数据卷（Keycloak 的数据在 `keycloak` schema 中）。
- **文件里没有密钥。** `${KEYCLOAK_DEV_ADMIN_PASSWORD}`、`${KEYCLOAK_DEV_ALICE_PASSWORD}`、`${GRAFANA_OAUTH_CLIENT_SECRET}`、`${KEYCLOAK_CLIENT_SECRET_SVC_*}` 是占位符，导入时 Keycloak 从容器环境变量（来自 `.env.local`）替换。签名密钥不放在文件里，导入时自动生成。
- **在控制台改了配置后**，用 `scripts/keycloak-export.sh` 导出回这个文件，再看 `git diff`。脚本会删除签名密钥、把客户端密钥和开发账号密码换回占位符、去掉自助注册的用户。导出文件包含 Keycloak 的全部默认值，比手写的版本长很多，这是正常的。

| 账号 | Realm | 角色 | 密码（`.env.local`） | 用途 |
| --- | --- | --- | --- | --- |
| `kc-admin` | `master` | Keycloak 管理员 | `KEYCLOAK_ADMIN_PASSWORD` | 管理控制台 http://localhost:8180（k3d：https://localhost:8443/auth/admin） |
| `admin` | `crypto-trading` | `admin`、`user` | `KEYCLOAK_DEV_ADMIN_PASSWORD` | 仅本地开发：平台管理员 |
| `alice` | `crypto-trading` | `user` | `KEYCLOAK_DEV_ALICE_PASSWORD` | 仅本地开发：普通用户 |

| Client | 类型 | 回调地址 |
| --- | --- | --- |
| `web` | public，授权码 + PKCE（S256） | `http://localhost:5173/*`（前端）、`http://localhost:8080/swagger-ui/*`（Swagger UI）、`http://localhost:12345/http-client/callback`（IntelliJ HTTP Client，P1-T03 的 `http-client.env.json` 使用同一地址） |
| `grafana` | confidential | `http://localhost:3000/login/generic_oauth`、k3d 的 `https://localhost:8443/grafana/login/generic_oauth`（P9-T07）；令牌（ID、访问、userinfo）带 `roles` 声明，供 P1-T08 判断 `admin` |
| `svc-account`、`svc-order`、`svc-strategy`、`svc-risk` | confidential，只开 client_credentials（P4-T04；`svc-risk` 在 P7-T02 加入） | 无；默认 scope 只有 `basic` 和授予的 internal scope，令牌没有 realm 角色 |

服务 client 与 client scope（design.md 7.2、8.1）：

| Client | 默认 client scope | 密钥（`.env.local`，同时由 `scripts/vault-init.sh` 写入 Vault） |
| --- | --- | --- |
| `svc-account` | `basic`、`internal.ledger`、`internal.order`、`internal.strategy` | `KEYCLOAK_CLIENT_SECRET_SVC_ACCOUNT` |
| `svc-order` | `basic`、`internal.ledger` | `KEYCLOAK_CLIENT_SECRET_SVC_ORDER` |
| `svc-strategy` | `basic`、`internal.order`（策略下单，P7-T09）、`internal.market-data`（读取历史 K 线，P7-T05）、`internal.ledger`（卖出按可用余额截断，P7-T09） | `KEYCLOAK_CLIENT_SECRET_SVC_STRATEGY` |
| `svc-risk` | `basic`、`internal.ledger`（读取持仓汇总，R06 / R07） | `KEYCLOAK_CLIENT_SECRET_SVC_RISK` |

- realm 已存在时（文件不会重新导入），`scripts/keycloak-service-clients.sh` 在运行中的 Keycloak 里幂等地创建 / 更新这些 scope 和 client，并把密钥设为 `.env.local` 中的值；`scripts/dev.sh up core` 每次都会执行它。真正的步骤在 `deploy/keycloak/service-clients.sh`（`kcadm.sh`，P9-T03 移出）：Compose 中送进 Keycloak 容器执行，k3d 中由 `deploy/helm/infra` 的 `keycloak-clients` Job 执行（密钥来自 Secret `infra-secrets`）。

## k3d（P9-T06）

- Keycloak 在 Envoy Gateway 的 `/auth` 下（路由去掉前缀，`KC_HOSTNAME=https://localhost:8443/auth`），令牌的 issuer 是 `https://localhost:8443/auth/realms/crypto-trading`（Compose 仍是 `http://localhost:8180/realms/crypto-trading`）。服务在集群内取密钥和令牌（`library.platformEnv`），只用这个地址检查 `iss`。
- 没有打开 `KC_HOSTNAME_BACKCHANNEL_DYNAMIC`：Envoy 转发时去掉了 Host 里的端口，Keycloak 会把浏览器请求当成后端请求，发现文档里的令牌端点变成 `https://localhost/realms/...`。集群内不用发现文档。
- client `web` 的回调、Web 来源、登出回调都加了 `https://localhost:8443`（realm 文件和 `service-clients.sh`；后者让已导入的 realm 也更新，三份列表要一致）。
