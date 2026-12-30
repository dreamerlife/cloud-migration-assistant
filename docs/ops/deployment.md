# 部署手册

> 迭代 9（T9-05、T9-06）完成；此前每个迭代新增的组件、端口、依赖须先登记在下表。

## 1. 组件与端口

| 组件 | 端口 | 说明 |
|---|---|---|
| web | 443 | Nginx 静态资源与 `/api` 反向代理；`/api/` 已关闭缓冲并放宽读超时到 10 分钟，供节点状态推送（SSE）流式转发 |
| console | 8080（HTTP）、9090（gRPC） | 控制台服务；9090 供采集节点长连接（mTLS），nginx 只反代 `/api`，须单独暴露或由负载均衡转发 |
| PostgreSQL | 5432 | |
| Redis | 6379 | |
| MinIO | 9000 | 自建镜像 `ghcr.io/dreamerlife/minio`（ADR-15），以 UID 65532 运行，数据目录须归该用户 |
| 采集节点 | 8443（Agent 接入） | 出向连接控制台 9090（gRPC，mTLS）；经负载均衡把 gRPC 终结在 443 时也可复用 443 |
| db-sync（迁移执行节点子进程） | 18080（HTTP 状态接口） | 增量同步状态 `/health`、`/status`，默认仅绑定 `127.0.0.1`（`--status-port` 可配；T0-08，详见 [db-sync.md](db-sync.md)） |

## 2. SaaS 部署

待 T9-05。

## 2.1 私有化：MinIO 数据目录

离线安装脚本会创建 `./data/minio` 并执行 `chown -R 65532:65532`。从旧版本（`minio/minio`，root 运行）升级时，先 `docker compose stop minio`，执行 `chown -R 65532:65532 ./data/minio` 后再启动。

## 2.2 私有化：节点 CA（T1-08）

控制台用内置 CA 为采集节点签发 mTLS 客户端证书。**生产环境（`CMA_PROFILE=prod`）禁用自动生成**：未显式配置 CA 时控制台启动失败。

- 离线安装脚本 `deploy/offline/install.sh` 首次安装时用 openssl 生成 CA 到 `./data/console/ca`（`ca.crt` / `ca.key`，私钥权限 600），已存在则沿用。
- **CA 私钥必须纳入备份**，与数据库、对象存储同等级别。丢失后已注册节点无法续签，只能逐台注销后重新注册（每台都要交付工程师生成新令牌）。
- **数据库备份与恢复使用超级用户**：业务表已启用 `FORCE ROW LEVEL SECURITY`（任务 #14，V6），普通账号（包括表属主）的 `pg_dump` 只能导出当前租户数据，未设置 `app.tenant_id` 时导出为空；`pg_dump` / `pg_restore` 请使用超级用户（或带 `BYPASSRLS` 的备份角色），见 2.4 数据库账号拆分。
- 升级镜像时保留 `./data/console` 卷；compose 默认 `CMA_NODE_CA_CERT=/var/lib/cma/ca/ca.crt`、`CMA_NODE_CA_KEY=/var/lib/cma/ca/ca.key`，指向该卷内的 CA，可零中断升级。
- 从「自动生成」升级到「显式配置」的既有部署：把 `CMA_NODE_CA_CERT` / `CMA_NODE_CA_KEY` 指向卷里已生成的 `ca.crt` / `ca.key` 即可，无需重新注册节点。
- 手工生成命令见 [configuration.md](configuration.md) 的「节点 CA 与信任根」。

## 2.3 私有化：`CMA_PROFILE` 必须为 `prod`

compose 与 Helm 已默认 `CMA_PROFILE=prod`。若被改为 `dev` / `test` / `it`，`/v3/api-docs` 会**免认证公开全部接口清单**（`SecurityConfig` 只在这三个 profile 下放行），且 `application-prod.yml` 的 OpenAPI 关闭与 CA 自动生成禁用都不生效。

## 2.4 私有化：数据库账号拆分（FORCE RLS，任务 #14）

业务表启用 `FORCE ROW LEVEL SECURITY` 后，表属主也必须遵守租户策略；控制台不能再使用超级用户连接数据库，否则数据库层隔离不会生效。compose 与离线包已拆分为两个账号：

- **PostgreSQL 超级用户**：`POSTGRES_USER=cma`（密码 `DB_PASSWORD`），仅用于初始化、运维与备份恢复（`pg_dump` / `pg_restore`）。
- **应用账号**：`DB_APP_USER`（默认 `cma_app`，密码 `DB_APP_PASSWORD`，留空时沿用 `DB_PASSWORD`），由 `deploy/compose/initdb/01-app-role.sh` 幂等创建为 **非超级用户、无 `BYPASSRLS`**，拥有 `public` 模式与业务表；控制台以该账号执行 Flyway 与业务读写，新建表属主即应用账号。
- **新装**：`docker compose up -d` 首次初始化数据卷时自动执行上述脚本。
- **升级既有数据卷**：`deploy/offline/install.sh` 会先启动 PostgreSQL 并再次执行上述脚本，把 `cma` 名下的表、分区、序列、视图与函数所有权转给 `cma_app` 后再启动其余服务；手工执行等价命令：

```bash
docker compose exec -T postgres sh /docker-entrypoint-initdb.d/01-app-role.sh
```

- **本地开发**：`deploy/compose/docker-compose.infra.yml` 同步创建 `cma_app`（密码 `cma`），控制台默认 `DB_USER=cma_app`；旧本地 `pgdata` 卷需执行同一脚本或删除卷重建。
- **SaaS / 托管数据库**：由 DBA 预置非超级用户表属主账号（不授予 `SUPERUSER` / `BYPASSRLS`），迁移与备份使用独立高权限账号；`.env.example` 已增加 `DB_APP_USER`、`DB_APP_PASSWORD`。

### 项目多角色升级（V25）

V25 变更成员列的名称和类型，旧版控制台无法读取新结构。升级前核对原角色仅含 ENGINEER、ARCHITECT、PM、CUSTOMER，按备份流程完成可恢复备份并预留表改写窗口。停止旧版写入，在维护窗口统一升级服务、前端和调用脚本，刷新旧浏览器资源。核对成员数、原单角色映射、各项目经理人数和跨租户拒绝。应用镜像回退不会回滚数据库，禁止直接让旧容器连接新结构；需要整体回退时按恢复方案还原配套备份，不能将多角色截断为单角色。

## 2.4.1 平台管理员初始化与账号开通

首次部署需创建首个平台管理员：在 `.env`（或 Helm `bootstrap.existingSecret`）临时配置 `CMA_BOOTSTRAP_PLATFORM_ADMIN_EMAIL`、`CMA_BOOTSTRAP_PLATFORM_ADMIN_PASSWORD`（≥ 8 位）与可选 `CMA_BOOTSTRAP_PLATFORM_ADMIN_NAME`，启动控制台后由启动引导幂等创建（已存在平台管理员则跳过）。初始化完成后移除这两个环境变量；详见 [configuration.md](configuration.md) 的「平台管理员初始化（Bootstrap）与管理员锁死处置」。

升级前检查重复平台管理员、同租户多个管理员、客户邀请账号与管理身份重叠的记录。如有冲突，先由负责人确认处置，迁移不会自动删号或选任管理员。V24 依据本租户历史邀请标记客户来源，保留全部项目关系。已有客户账号若从外部导入且没有邀请记录，升级前须核实来源，不能仅依赖当前项目角色判断。

存量租户没有管理员时，由平台管理员进入「租户管理 → 设置管理员」，新建账号或按邮箱指定本租户已激活的普通服务方账号。后者保留原密码，重新登录后从项目列表之后的「账号管理」进入。管理员从头像菜单可复制本人的租户标识，平台管理员也可在租户列表中复制目标租户标识。平台和租户管理员分别从租户管理、账号管理进入「管理审计」，读取各自范围内的开户、重发、设置及激活事件。

平台管理员登录后创建客户租户与首个租户管理员；租户管理员在「账号管理」开通服务方账号，项目经理在项目设置中按邮箱邀请已激活的服务方成员并多选服务方项目角色。客户只能单独选择。账号激活链接有效期为 7 天、一次性，重发激活会撤销旧链接。本期不包含已激活账号的密码找回，管理员锁死时按 configuration.md 的运维处置说明处理。

## 2.5 AWS 双主机自动部署（GitHub OIDC + SSM）

应用与中间件分机部署，适用于开发/演示环境（详见 `deploy/aws/README.md`）：

| 主机 | 部署文件 | 说明 |
|---|---|---|
| 应用主机 | `deploy/compose/docker-compose.app.yml` + `deploy/aws/deploy-app.sh` | 只运行 console/web，镜像为 CI 推送的 GHCR `:<完整 commit SHA>`；由 GitHub Actions OIDC + SSM 自动更新 |
| 中间件主机 | `deploy/compose/docker-compose.middleware.yml` + `deploy/compose/initdb/01-app-role.sh` | PostgreSQL / Redis / MinIO，仅绑定 VPC 内网 IP，数据持久化在 `/opt/cma/data`，不随 CI 自动升级 |

- GitHub Environment `production` 配置变量 `AWS_ROLE_ARN`、`AWS_REGION`、`EC2_INSTANCE_ID`；分支策略限制 `main`。
- `.github/workflows/deploy.yml` 在 `ci` 对 `main` 成功后触发，将 `docker-compose.app.yml` 与 `deploy-app.sh` 经 SSM 下发到应用主机 `/opt/cma` 执行；支持 `workflow_dispatch` 手动重试/指定 SHA。
- 应用主机 `.env` 中 `DB_HOST`、`REDIS_HOST`、`MINIO_ENDPOINT` 指向中间件主机内网 IP；中间件主机 `.env` 设置 `CMA_MIDDLEWARE_BIND_IP`，端口只对应用主机安全组/内网开放，不暴露公网。
- Agent 一键安装（`CMA_AGENT_*`）：`deploy-app.sh` 在 `CMA_AGENT_DEFAULT_CONSOLE_URL` 为空时按 EC2 公网域名（无则公网 IP）写入 `https://<host>`；采集节点可达地址写入 `CMA_AGENT_DEFAULT_SERVER_ADDR=<节点可达地址>:8443`（多节点或跨网络环境按实际组织，页面表单可修改）；控制台为自签证书时设置 `CMA_AGENT_DEFAULT_INSECURE=true`，生成命令附带 `curl -k` 与 `--insecure`。节点侧批量下发需在 `node.yaml` 配置 `agent_server_addr`、`agent_install_console` 与（自签时）`agent_install_insecure: true`。
- 应用主机首次部署前需准备 `.env`、自签或正式 TLS 证书 `certs/tls.crt`/`tls.key` 与节点 CA `data/console/ca`；SSM 角色须附加 `AmazonSSMManagedInstanceCore`。
- `deploy-app.sh` 每次部署用节点 CA 自动签发节点 gRPC 服务端证书到 `certs/node-tls/`（SAN 覆盖 `CMA_NODE_PUBLIC_GRPC_ADDR` 与 EC2 公/私网地址），并在 `.env` 启用 `GRPC_TLS_ENABLED=true`；节点连接报 `tls: first record does not look like a TLS handshake` 时先检查部署日志与 `certs/node-tls`（见 `deploy/aws/README.md`）。
- 部署失败时 `deploy-app.sh` 自动恢复上一 `CMA_VERSION` 并重新启动；Flyway 已执行新迁移时回滚旧应用镜像可能不兼容新 schema，需按迁移兼容策略处理。

## 3. 节点安装（T1-12）

控制台「采集任务 → 采集节点」页由交付工程师生成注册命令（权限码 `TASK`），复制到客户服务器执行即可：

1. 确认客户服务器能访问控制台 HTTPS 地址（REST 与安装包下载）及 gRPC 端口（默认 9090，mTLS）。私有化 compose 已暴露 `${CMA_NODE_GRPC_PORT:-9090}:9090`；把节点可达的地址写入 `CMA_NODE_PUBLIC_GRPC_ADDR`，页面生成命令时据此填 `--grpc-addr`。
2. 在页面选择节点模式（采集 / 迁移）、填写节点名称，按需填写「Agent 接入地址」（私有化环境填内网可达地址，公网采集填公网 IP 或域名:8443，格式 `host:8443`；会写入节点 `/etc/cma/node.yaml` 的 `agent_advertise_addr` 并用于后续一键安装命令预填），确认接入地址后生成命令。**注册令牌只显示一次，24 小时内单次有效。**控制台使用自签证书时勾选「跳过校验」（仅跳过下载与注册阶段控制台 Web 证书校验，不影响 8443 的 TLS/mTLS）。
3. 在客户服务器执行命令：命令从控制台下载并校验 `cma-node`（Linux amd64 / arm64），安装到 `/usr/local/bin/cma-node`，在节点本地生成私钥并完成注册，随后安装并启动 systemd 服务 `cma-node.service`（按所选模式执行 `--mode collect|migrate`，`Restart=always`，日志 `journalctl -u cma-node -f`）；无 systemd 时打印手动启动命令。节点主机需要 `curl`、`sudo`（或 root）与 `sha256sum`/`shasum`。
4. 节点上线后列表 5 秒内自动刷新（SSE）；注销节点会立即吊销证书并断开其长连接。

节点二进制随控制台镜像分发（`server/node-dist`，由 CI `build-node-dist` 或本地 `make node-dist` 生成），不依赖外网；节点安装手册等客户安全审批材料仍按 T9-06 交付。
