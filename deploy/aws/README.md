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

节点 gRPC mTLS：`deploy-app.sh` 每次部署会用 `data/console/ca/ca.crt`+`ca.key` 签发 `certs/node-tls/tls.crt`（SAN 覆盖 `CMA_NODE_PUBLIC_GRPC_ADDR` 与 EC2 公网 DNS/公网 IP/内网 IP/`localhost`），同步 `certs/node-tls/ca.crt`，并在 `.env` 写入 `GRPC_TLS_ENABLED=true` 与 `GRPC_TLS_CERT/KEY/CA`；`CMA_NODE_PUBLIC_GRPC_ADDR` 为空时按 EC2 公网 IP（没有则公网 DNS）:9090 自动补齐。部署后无需手工生成证书；`openssl` 缺失或节点 CA 不存在时部署失败并保留旧容器。

Agent 一键安装地址：应用主机 `.env` 配置 `CMA_AGENT_DEFAULT_SERVER_ADDR=<采集节点可达地址>:8443`（如节点在中间件主机内网可用 `172.31.39.182:8443`）、`CMA_AGENT_DEFAULT_CONSOLE_URL=https://<控制台公网域名>`（留空时 `deploy-app.sh` 每次部署按 EC2 公网域名自动补齐，不覆盖已有值）、自签控制台设置 `CMA_AGENT_DEFAULT_INSECURE=true`；节点侧 `node.yaml` 同步配置 `agent_server_addr`、`agent_install_console`、`agent_install_insecure: true` 以修复批量下发命令地址。

回滚：部署脚本失败时自动恢复上一 `CMA_VERSION` 并重新 `up -d`；注意 Flyway 新迁移已执行时旧应用镜像可能不兼容新 schema，应优先修复前向兼容或手工处理数据库恢复。

## 排障备忘（2026-12-18 首次接入验证）

- **OIDC `sub` 使用不可变主体格式**：本仓库实际为 `repo:dreamerlife@25647780/cloud-migration-assistant@1495724747:environment:production`（以及对应 `:ref:refs/heads/main`）。IAM Role Trust Policy 必须匹配实际 `sub`，仅写 `repo:owner/repo:...` 会返回 `Not authorized to perform sts:AssumeRoleWithWebIdentity`；可在诊断 workflow 中解码 OIDC token 的 `sub` 确认。
- **SSM 托管文档 ARN**：`AWS-RunShellScript` 是 AWS 托管文档，ARN 账户段为空：`arn:aws:ssm:<region>::document/AWS-RunShellScript`；策略同时保留 `arn:aws:ec2:<region>:<account>:instance/<app-instance-id>` 才能 `ssm:SendCommand`。
- **节点连接报 `tls: first record does not look like a TLS handshake`**：说明控制台 gRPC 9090 仍是明文监听。确认 `/opt/cma/.env` 的 `GRPC_TLS_ENABLED=true` 且 `/opt/cma/certs/node-tls/{tls.crt,tls.key,ca.crt}` 存在（`deploy-app.sh` 会自动准备）；查看部署日志中的 `node mTLS enabled: ...` 行确认 SAN 包含节点 `node.yaml` 中 `console:` 的 host。
- **手动验证**：`gh workflow run deploy.yml --ref main -f tag=<完整 commit SHA>`；应用主机 `/var/log/cma-deploy.log` 记录每次部署与回滚。
- 本机/CloudShell 初始化脚本与排障脚本仅用于管理员本地操作，不入仓库；不要提交任何 `.env`、TLS 私钥或节点 CA 私钥。
