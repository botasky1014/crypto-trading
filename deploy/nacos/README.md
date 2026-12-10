# Nacos 初始配置

目录名是命名空间 ID（design.md 5.10），文件名就是 Data ID，分组固定为 `DEFAULT_GROUP`。

`deploy/nacos/init.sh` 会在 Nacos 就绪后（Compose 中由 `scripts/dev.sh up core` 执行，k3d 中由 `deploy/helm/infra` 的 `nacos-init` Job 执行，P9-T03；k3d 的 `common.yaml` 换成集群内地址版本 `deploy/helm/infra/files/nacos-common.yaml`）：

1. 创建缺少的命名空间（目前只有 `dev`）；
2. 发布 Nacos 中**还不存在**的配置。已存在的配置不会被覆盖：之后的修改都在 Nacos 里进行（P6 起通过管理接口），这里的文件只作为首次启动的初始值。

同一脚本还设置管理员 `nacos` 的密码和服务账号 `svc-dev` / `config-admin` / `ops` 的权限（`NACOS_ACCOUNTS`）。

想让文件里的新内容生效，可以在 Nacos 控制台删除对应配置后重新执行 `scripts/dev.sh up core`，或执行 `scripts/dev.sh reset` 清空全部数据。
