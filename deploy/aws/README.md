# AWS 双主机自动部署（应用主机 + 中间件主机）

部署拓扑：

| 主机 | 服务 | 说明 |
|---|---|---|
| 应用主机 | `console`、`web`（`deploy/compose/docker-compose.app.yml`） | 只拉取 CI 推送的 GHCR 镜像，`/opt/cma/deploy-app.sh` 更新，无状态可重建 |
| 中间件主机 | `postgres`、`redis`、`minio`（`deploy/compose/docker-compose.middleware.yml`） | 仅绑定内网 IP，数据持久化在 `/opt/cma/data`，不随 CI 自动升级 |

自动部署：仓库 `main` 的 `ci` 成功后，`.github/workflows/deploy.yml` 通过 GitHub OIDC 假定 `AWS_ROLE_ARN`，使用 SSM `SendCommand` 在应用主机执行 `/opt/cma/deploy-app.sh <完整 commit SHA>`。SSM 命令同时把仓库中的 `docker-compose.app.yml` 与 `deploy-app.sh` 写入 `/opt/cma/`，主机只保存 `.env` 密钥、证书和 `data/console`。

首次初始化应用主机前需：

1. 实例挂载带 `AmazonSSMManagedInstanceCore` 的 Instance Profile；安装 Docker Compose 与 amazon-ssm-agent。
2. `/opt/cma` 放置 `.env`（包含 `CMA_VERSION`、`CMA_JWT_SECRET`、`DB_*`、`REDIS_*`、`MINIO_*` 及指向中间件内网 IP 的 `DB_HOST`/`REDIS_HOST`/`MINIO_ENDPOINT`）、`certs/tls.crt`+`tls.key`（自签或正式证书）与 `data/console/ca` 节点 CA。
3. GitHub 仓库 Environment `production` 配置变量：`AWS_ROLE_ARN`、`AWS_REGION`、`EC2_INSTANCE_ID`；分支策略限定 `main`。

回滚：部署脚本失败时自动恢复上一 `CMA_VERSION` 并重新 `up -d`；注意 Flyway 新迁移已执行时旧应用镜像可能不兼容新 schema，应优先修复前向兼容或手工处理数据库恢复。
