# 配置项

> 控制台全部配置通过环境变量注入；新增配置时同步更新本表与 `deploy/compose/.env.example`、`deploy/helm/cma/values.yaml`。补齐于 T0-04（2026-12-14）。

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `CMA_PROFILE` | `dev` | Spring 配置环境：`dev` / `test` / `it` / `prod`。**部署时必须设为 `prod`**：`dev` / `test` / `it` 下 `/v3/api-docs` 免认证公开全部接口清单（`SecurityConfig.OPENAPI_PROFILES`），且 `prod` 关闭 OpenAPI 描述（`application-prod.yml`）。compose 与 Helm 已默认 `prod`；未设置时默认 `dev`，等于把接口清单公开暴露 |
| `CMA_DEPLOY_MODE` | `saas` | 部署形态：`saas` / `private` |
| `CMA_JWT_SECRET` | （无） | 访问令牌 HS256 签名密钥，至少 32 字节；**必填**，缺失或过短时控制台启动失败（T1-01） |
| `CMA_BOOTSTRAP_PLATFORM_ADMIN_EMAIL` | （空） | 首次部署平台管理员引导邮箱；仅当配置了邮箱与密码且数据库中不存在任何平台管理员时创建，存在平台管理员时跳过（平台/租户管理员开通闭环） |
| `CMA_BOOTSTRAP_PLATFORM_ADMIN_PASSWORD` | （空） | 首次部署平台管理员引导密码，至少 8 位；只经环境变量传入并立即 BCrypt 编码，不写日志、不落库明文；**初始化完成后必须移除该变量**；Helm 通过 `bootstrap.existingSecret` 的 `platform-admin-password` 键注入 |
| `CMA_BOOTSTRAP_PLATFORM_ADMIN_NAME` | `平台管理员` | 平台管理员姓名（可选） |
| `DB_HOST` | `localhost` | PostgreSQL 地址 |
| `DB_PORT` | `5432` | PostgreSQL 端口 |
| `DB_NAME` | `cma` | 数据库名 |
| `DB_USER` | `cma_app` | 应用数据库账号。必须是**非超级用户且不带 `BYPASSRLS` 的表属主**（FORCE RLS 生效前提）；compose/离线包通过 `.env` 的 `DB_APP_USER` 注入该变量 |
| `DB_PASSWORD` | `cma` | 应用数据库密码；生产环境必须覆盖。compose/离线包通过 `DB_APP_PASSWORD` 注入 |
| `DB_APP_USER` | `cma_app` | 仅部署 compose/离线包（`.env`）：PostgreSQL 初始化创建的应用账号，同时注入控制台 `DB_USER`；非超级用户 |
| `DB_APP_PASSWORD` | （空，沿用 `DB_PASSWORD`） | 仅部署 compose/离线包（`.env`）：应用账号密码；建议与超级用户 `DB_PASSWORD` 分开 |
| `REDIS_HOST` | `localhost` | Redis 地址 |
| `REDIS_PORT` | `6379` | Redis 端口 |
| `REDIS_PASSWORD` | （空） | Redis 密码；生产环境必须设置 |
| `MINIO_ENDPOINT` | `http://localhost:9000` | 对象存储地址（S3 协议） |
| `MINIO_ACCESS_KEY` | `cma` | 对象存储访问密钥 ID |
| `MINIO_SECRET_KEY` | `cma-secret` | 对象存储访问密钥；生产环境必须覆盖 |
| `MINIO_BUCKET` | `cma` | 存储桶 |
| `MINIO_AUTO_CREATE_BUCKET` | `true` | 启动时存储桶不存在则创建；使用云厂商对象存储且无建桶权限时设为 `false` |
| `CMA_AI_PROVIDER` | `none` | 模型接入：`none` 不接模型，AI 助手使用规则问答；`openai` 为 OpenAI 兼容接口（如 DeepSeek），须同时设置下面三项 |
| `CMA_AI_BASE_URL` | （空） | 模型接口地址 |
| `CMA_AI_API_KEY` | （空） | 模型接口密钥 |
| `CMA_AI_MODEL` | `deepseek-chat` | 模型名称 |
| `CMA_MAIL_ENABLED` | `false` | 是否发送真实邮件（邀请、提醒）；为 `false` 时只记录日志，邀请链接随接口返回由项目经理手工转发（T1-05） |
| `CMA_MAIL_FROM` | （空） | 发件人地址 |
| `CMA_MAIL_BASE_URL` | （空） | 控制台前端地址，用于拼接邀请链接（如 `https://console.example.com`） |
| `SPRING_MAIL_HOST` | （空） | SMTP 服务器地址；未设置时不创建邮件发送器 |
| `SPRING_MAIL_PORT` | `25` | SMTP 端口 |
| `SPRING_MAIL_USERNAME` | （空） | SMTP 账号 |
| `SPRING_MAIL_PASSWORD` | （空） | SMTP 密码 |
| `GRPC_TLS_ENABLED` | `false` | 节点网关 gRPC 服务端 mTLS 开关；生产环境必须设为 `true`，默认关闭仅用于本地开发（T0-06，ADR-09） |
| `GRPC_TLS_CERT` | （空） | gRPC 服务端证书链（PEM 文件路径，PKCS#8 私钥对应），启用时必填 |
| `GRPC_TLS_KEY` | （空） | gRPC 服务端私钥（PEM 文件路径），启用时必填 |
| `GRPC_TLS_CA` | （空） | 签发节点客户端证书的 CA（PEM 文件路径），启用时必填；用于校验节点证书 |
| `CMA_NODE_SWEEP_INTERVAL_MS` | `30000` | 离线会话清理周期（毫秒）；超过 90 秒未收到上行消息的会话会被关闭（T1-08） |
| `CMA_NODE_CA_CERT` | （空） | 内置节点 CA 证书（PEM 文件路径）；与 `CMA_NODE_CA_KEY` 同时设置时直接加载（T1-08） |
| `CMA_NODE_CA_KEY` | （空） | 内置节点 CA 私钥（PEM 文件路径）；**生产环境必须显式配置并备份**，丢失后已签发的节点证书无法续签 |
| `CMA_NODE_CA_DIR` | `./data/ca` | 未显式配置 CA 时自动生成的存放目录（`ca.crt` / `ca.key`） |
| `CMA_NODE_CA_AUTO_GENERATE` | `true`（`prod` 环境为 `false`） | 未显式配置 CA 时是否自动生成自签 CA（EC P-256，有效期 10 年）。`application-prod.yml` 已设为 `false`：生产环境缺失 CA 即启动失败，把「备份 CA 私钥」变成部署前置条件；环境变量优先级高于该文件，可显式覆盖 |
| `CMA_AGENT_DEFAULT_SERVER_ADDR` | （空） | Agent 一键安装命令的默认采集节点地址 `host:8443`（仅作可选私有化兜底，SaaS 留空；节点在 Hello 上报 `agent_advertise_addr` 后页面优先预填节点值，两者均空时要求工程师填写，T3-02，compose/Helm 已同步） |
| `CMA_AGENT_DEFAULT_CONSOLE_URL` | （空） | Agent 一键安装命令的默认控制台地址（目标主机可达；页面优先预填此地址，留空时使用当前访问地址，未配置时 API 调用方必须显式传入，T3-02，compose/Helm 已同步） |
| `CMA_AGENT_DEFAULT_INSECURE` | `false` | 生成一键安装命令时是否默认附带 `curl -k` 与 `--insecure`（仅自签证书私有化部署开启，T3-02，compose/Helm 已同步） |
| `CMA_AGENT_DIST_DIR` | 沿用 `node-dist` | Agent 二进制目录（默认随控制台镜像 `/app/node-dist`，一般无需覆盖，T3-02） |

### 节点 CA 与信任根（T1-08，架构 7.3）

控制台内置 CA 负责为节点签发客户端证书：节点在 `POST /api/v1/nodes/register` 提交 CSR，**私钥不离开节点**，控制台签发有效期 1 年的证书（CN = 节点标识，扩展密钥用法仅 `clientAuth`，SAN URI `urn:cma:node:{节点标识}`），到期前 30 天在 gRPC 流内用 `CertRenewRequest` / `CertRenewResponse` 续签。

- **节点侧信任根**：节点应使用注册响应中的 `caCertificatePem` 作为 `ca` 配置项（校验服务端证书），不要另外内置 CA 证书。
- **服务端证书**：建议由同一 CA 签发，使节点只需信任一个根；也可使用客户现有 CA 签发的服务端证书，此时节点仍需信任内置 CA（`caCertificatePem`）与该服务端 CA 两条链。
- **多副本部署必须显式配置 CA**：自动生成的 CA 落在容器本地目录，各副本各生成一份，会导致 A 副本签发的节点证书在 B 副本上校验失败、节点在负载均衡后随机握手失败。Helm 与多副本 compose 必须把同一份 CA 证书与私钥挂载到全部副本（`CMA_NODE_CA_CERT` / `CMA_NODE_CA_KEY`）。
- **生产环境禁用自动生成**：`prod` 环境下 `auto-generate` 默认 `false`，未配置 CA 时控制台启动失败。自动生成的 CA 私钥只落在容器数据卷里，一旦卷丢失，**已注册节点无法续签，只能逐台注销后重新注册**（每台都要交付工程师生成新令牌）。私有化安装脚本 `deploy/offline/install.sh` 首次安装时用 openssl 生成 CA 并提示备份；compose 把 CA 放在 `./data/console/ca`（容器内 `/var/lib/cma/ca`），升级镜像后必须保留。
- **CA 私钥必须纳入备份范围**，与数据库、对象存储同等级别。
- 离线安装生成 CA 的命令（脚本内已封装，可手工执行）：

```bash
CA_DIR=data/console/ca
mkdir -p "$CA_DIR"
openssl ecparam -name prime256v1 -genkey -noout -out "$CA_DIR/ca.key"
openssl req -new -x509 -key "$CA_DIR/ca.key" -out "$CA_DIR/ca.crt" -days 3650 \
  -subj "/CN=CMA Node CA/O=Cloud Migration Assistant" \
  -addext "basicConstraints=critical,CA:TRUE,pathlen:0" \
  -addext "keyUsage=critical,keyCertSign,cRLSign"
chmod 600 "$CA_DIR/ca.key"
```

固定配置（不经环境变量）：HTTP 端口 8080、gRPC 端口 9090（经负载均衡对外 443）、健康检查 `/actuator/health`（含 `db`、`redis`、`minio` 组件）、OpenAPI 描述 `/v3/api-docs`（`dev`/`test`/`it` 环境免认证；`prod` 环境由 `application-prod.yml` 关闭 `springdoc.api-docs.enabled=false`）、节点心跳间隔 30 秒（`cma.node-gateway.heartbeat-seconds`，经 `Welcome` 下发）、节点离线判定 90 秒、节点注册令牌有效期 24 小时且单次使用、证书续签窗口 30 天、上报序号账本保留 14 天（每日 03:20 清理）。

### 平台管理员初始化（Bootstrap）与管理员锁死处置

- 首次部署：在部署环境变量（compose `.env` 或 Helm `bootstrap.existingSecret`）配置 `CMA_BOOTSTRAP_PLATFORM_ADMIN_EMAIL` 与 `CMA_BOOTSTRAP_PLATFORM_ADMIN_PASSWORD`（≥ 8 位）后启动控制台；服务启动时仅在不存在任何平台管理员时创建平台保留租户（`tenant.kind=platform`）与平台管理员账号，幂等跳过重启与多副本并发，日志只记录结果与邮箱，不记录密码。
- 未配置且不存在平台管理员时启动只输出告警；只配置邮箱或密码之一时输出配置不完整告警；邮箱格式非法或密码过短时启动失败并给出明确原因。
- **初始化完成后请从部署配置中移除 `CMA_BOOTSTRAP_PLATFORM_ADMIN_*` 变量**：平台管理员已存在时变量不再生效。
- 标准私有化 Compose、离线包和应用主机 Compose 均向 console 传递上述三个变量。Helm 配置 `bootstrap.platformAdminEmail`、`bootstrap.platformAdminName` 与 `bootstrap.existingSecret`，密码只从 Secret 注入。重复启动不会替换已有管理员，多副本必须使用一致的引导配置。
- 激活通知邮件需同时配置可用 SMTP 和用户可达的 `CMA_MAIL_BASE_URL`（生产使用 HTTPS）。未配置时，管理员须在自己使用的可达控制台域名下复制完整链接和租户标识，安全转交。不要使用内部地址作为对外链接。邮件成功只表示 SMTP 接受。
- Web 镜像的访问日志仅记录脱敏路径、请求方法、协议、状态和响应大小等信息，不记原始请求行、查询串及 Referer。外部入口、网关和监控也必须屏蔽 `/invitations/` 与 `/api/v1/auth/invitations/` 后的令牌，不采集邀请响应体。验收使用合成路径，不使用真实令牌。
- **管理员忘记密码（本期不支持自助重置）**：平台管理员/租户管理员激活后忘记密码时，无自助找回入口；由运维按受控流程处理（例如在数据库使用现有 BCrypt 哈希工具生成新哈希后更新对应 `app_user.password_hash`，并写入运维变更记录），不要通过删除管理员记录重新执行 bootstrap 的方式重置。

认证固定配置（T1-01）：访问令牌有效期 15 分钟（`cma.auth.access-token-ttl`）、刷新令牌有效期 7 天（`cma.auth.refresh-token-ttl`，存 Redis，键前缀 `cma:refresh:`，刷新时轮换）、连续登录失败 5 次锁定 15 分钟（`app_user.failed_attempts` 与 `locked_until`）。凭据下发到节点的确认超时固定为 5 秒（`cma.node-gateway.credential-timeout-ms`，T2-01）。

## 节点配置（`/etc/cma/node.yaml`）

节点配置文件为每行 `key: value`，由节点启动参数 `--config` 指定路径（默认 `/etc/cma/node.yaml`）。T0-06 起与控制台会话相关的配置项如下：

| 配置项 | 默认值 | 说明 |
|---|---|---|
| `node_id` | （空，必填） | 节点标识，握手 `Hello` 中上报；由注册流程分配，必须与客户端证书 CN 一致，否则握手返回 `40301`（T1-08） |
| `console` | （空，必填） | 控制台地址 `host:443`；经负载均衡对外 443 |
| `cert` / `key` / `ca` | （空，必填） | 节点客户端证书、私钥与 CA（PEM 文件路径）；证书由控制台内置 CA 签发，`ca` 建议直接使用注册响应中的 `caCertificatePem`（T1-08） |
| `https_proxy` | （空） | 出网 HTTP CONNECT 代理 `http://[user:pass@]host:port`；设置后经 CONNECT 隧道建立 mTLS，支持 Basic 认证。未配置该项时回退读取环境变量 `HTTPS_PROXY` / `https_proxy`（配置项优先） |
| `data_dir` | `/var/lib/cma` | 本地数据目录（SQLite 缓存、凭据保险箱） |
| `agent_listen` | `:8443` | Agent 接入监听地址 |
| `ssh_known_hosts` | 配置同目录的 `known_hosts` | 注册时初始化，已有内容保留。目标和跳板机共用，每次 SSH 握手读取，未确认的密钥默认拒绝 |
| `ssh_insecure_ignore_host_key` | `false` | 显式跳过 SSH 主机密钥校验，**仅用于测试/临时环境**；启用时节点日志输出告警，生产环境不得开启 |
| `agent_advertise_addr` | 注册自动探测 | 目标主机可达的采集节点地址 `host:port`，批量安装与 Hello 上报、一键命令预填共用，文件优先于环境变量 `CMA_NODE_AGENT_ADVERTISE_ADDR` |
| `agent_install_console` | 注册时的 Web 地址 | 批量下发的安装脚本和程序下载地址，保留协议、主机及显式端口。未保存此值的旧节点仍使用 `https://<console 主机>`，Windows 要求可信 HTTPS |
| `agent_install_insecure` | `false` | 仅 Linux 目标下载 Agent 时跳过控制台证书校验，**仅限自签证书的私有化部署**（T3-02） |
| `agent_tls_cert` / `agent_tls_key` / `agent_tls_ca` | 沿用 `cert` / `key` / `ca` | AgentService（8443）服务端证书、私钥与校验 Agent 客户端证书的 CA；`agent_listen` 设为 `off` 可关闭监听（T3-03） |

**Agent 地址与升级**  注册时依次采用显式地址、环境变量和系统到 gRPC 地址（走代理时为代理）的出站 IPv4。没有可用路由时仅接受唯一有效的非回环、非链路本地 IPv4，自动端口为 8443。无法确定会在提交注册令牌前报错。多网卡、NAT、VIP 或公网映射时应显式指定目标机可达地址，监听端口与对外端口可不同。探测无法证明跨网可达性。

升级时仅有旧键 `agent_server_addr` 或两项相同，加载后原子改写为 `agent_advertise_addr`，只读挂载保留内存合并结果并记录告警。两个非空值冲突（含旧键与环境变量兜底冲突）时保留原文件、停止启动。升级前请核实并仅保留正确的新键。两项均缺失的旧节点按监听地址与端口自动补齐，通配监听沿用出站探测，无法确定时不猜测控制台地址，批量安装返回缺失提示。关闭监听时不再上报地址，控制台保留历史值。存量节点 Web 下载入口与默认值不同时须保留原 `agent_install_console`。

**首次确认 SSH 主机指纹**  主机管理员通过可信渠道提供 SSH 服务实际使用的主机公钥 SHA256 指纹。在采集节点按任务中的地址逐一确认目标和跳板机，非默认端口必须填写。不要直接信任首次连接返回的指纹。

```bash
sudo cma-node trust-ssh --host 10.0.0.9:22 --fingerprint 'SHA256:…'
```

直连只获取主机公钥，不提交登录凭据。经跳板且无法直连时加 `--public-key /path/host.pub` 指向可信来源的 OpenSSH 主机公钥。非默认配置用 `--config` 指定。相同密钥重复确认幂等，冲突或已撤销时拒绝写入。合法换钥须由管理员先核实、更新旧信任记录。下次连接即时生效，已失败任务需重试。

节点重连退避固定为初始 1 秒、上限 30 秒（握手成功后重置），无需配置。节点 gRPC keepalive 固定为 `Time=30s`、`Timeout=10s`、`PermitWithoutStream=true`（ADR-09 第 5 节），用于发现半开连接；控制台侧对应放行配置见下文「节点网关 keepalive」。

执行器固定参数（T2-02）：并发默认 50、上限 200（`CollectTask.concurrency` 超过上限按 200 执行，缺省取 50）；单主机执行超时 30 秒（`context.WithTimeout`，超时后该主机记为失败并继续其他主机）；任务取消（`TaskControl.action=cancel`）会取消未完成主机并关闭已建立连接；命令白名单按操作系统精确比对，sudo 仅 PRD 3.2.3 四条，详见 `docs/delivery/whitelist.md`。

跳板机（T2-04）：按 `CollectTask.jump_hosts` 顺序经 SSH `direct-tcpip` 建立多级 ProxyJump 隧道（支持一级或多级），每级按各自 `credential_alias` 从节点 vault 读取独立凭据（`ssh_password` / `ssh_key`，支持私钥口令）；任一跳或目标主机失败按原因码分类并关闭已建立的全部连接；会话关闭时按建立顺序逆序关闭全部连接。主机密钥校验对跳板机与目标主机统一生效（`ssh_known_hosts` / `ssh_insecure_ignore_host_key`），默认拒绝未知主机密钥。

云 API 同步（T3-04~T3-07）：`CollectTask(method=cloud_api)` 的 `targets` 为 `provider:region`（如 `aliyun:cn-hangzhou`、`huawei:cn-north-4`），使用节点 vault 中的 `cloud_ak_sk` 凭据（`username`=AccessKey、`secret`=SecretKey，仅节点内存使用，控制台不落库/不写日志）；节点复用 T0-10 各云 `Provider`/`CollectAll` 与 ADR-13 限流表控制请求频率，日志与错误经 `Redact` 脱敏（含 AK/SK、`X-Auth-Token` 请求头与查询参数）；实例经 `HostBatch(source=cloud_api)` 合并，非主机云资源与缺失项随首条实例记录或无实例时 `cloud.summary=true` 的摘要记录入库，14 天监控经 `MetricBatch` 上报，由节点侧聚合器（T3-11）按分钟桶聚合、控制台 `MetricBatchHandler` 入库 `metric_1m`（T3-12）。华为云补充：`project_id` 不设节点全局环境变量（避免多租户节点串用），由 Provider 按凭据 AK 经 IAM 自动解析；EIP 使用 VPC 终端节点 `vpc.<region>.myhuaweicloud.com`；OBS 桶统计依赖 `obs:bucket:GetBucketStorage`（缺失时桶记录带 Notes 并计入缺失项）；Telescope 未安装时内存/磁盘指标缺失项以 `host_collect` 上报。腾讯云补充：CPU 使用免组件的 `BaseCpuUsage`，内存/磁盘 `MemUsage`/`CvmDiskUsage` 依赖 CVM 监控组件（未安装时以 `host_collect` 上报）；COS 无直接获取桶对象数/容量/存储类型的 API（官方 FAQ 436/50743），桶记录带 Notes 并以 `customer_import` 上报缺失项（T3-09 清单导入补齐）。天翼云补充：`region` 为资源池 `RegionID`（如长沙42 `200000002401`）；EOP HMAC-SHA256 签名客户端自实现并与官方 SDK 对照校验；EBS 磁盘列表因官方 ctebs SDK 将 `provisionedIops` 声明为 string 而实测 XSSD 盘返回数字，改为 EOP 自实现（忽略该字段）；禁用官方 SDK 默认含 AK 的日志 hook（改用仅输出 User-Agent 的 hook），日志与错误经 `Redact` 脱敏；监控查询维度键为 `uuid`；资源池未开通 ZOS（`RegionNotOrdered`）或桶统计缺失时记入 `cloud_errors` 与 `customer_import` 缺失项，不中断其余资源入库；UVP VMTools/监控 Agent 未安装时内存/磁盘指标以 `host_collect` 上报。

Windows WinRM 采集器（T2-05）：使用节点 vault 中的 `winrm_password` 凭据，通过 NTLM 直接连接目标 WinRM，不继承环境 HTTP 代理。控制台长连接的代理配置保持独立；目标未指定端口时先尝试 `5985 HTTP`，连接被拒绝/非 WinRM 响应再尝试 `5986 HTTPS`（HTTPS 使用系统根证书校验，可由 `windows.Options.TLSConfig` 注入自定义信任根），目标写成 `host:port` 时只尝试该端口（5986 自动 HTTPS）；连接失败归类 `winrm_disabled`（WinRM 未开启）、认证失败 `credential_invalid`、超时 `connect_timeout`、其他网络错误 `network_unreachable`。开启脚本与组策略步骤见 `deploy/scripts/enable-winrm.ps1` 与 `docs/ops/winrm-gpo.md`；只读 PowerShell 白名单见 `docs/delivery/whitelist.md`。

### 本地上报队列（T1-10）

节点在 `data_dir` 下维护 SQLite 数据库 `upload.db`（WAL 模式、单连接），缓存断连期间的业务上报：

| 项 | 取值 | 说明 |
|---|---|---|
| 保留时长 | 7 天 | 按**入队时间**判断，超过即丢弃并写日志、累加 `dropped_total`；与是否已发送无关 |
| 序号分配 | 入队时分配并持久化 | 序号水位存在 `queue_meta.last_seq`，队列清空或节点重启后仍继续递增，保证跨连接、跨重启单调 |
| 续传窗口 | 32 条 | 每次握手成功后按序号升序发送，收到控制台 `Ack` 后按前缀删除 |
| 确认等待 | 30 秒 | 超时后重新读取队列重发；控制台按 `(node_id, seq)` 幂等入账，重发不产生重复数据 |
| 丢弃记录 | 启动日志 + `queue_meta.dropped_total` | 丢弃时记录条数与序号区间 |

- 握手、心跳与证书续签不入队列；被拒绝的消息不消耗序号。
- 队列参数固定，无需配置；磁盘占用随断连时长与上报量增长，**当前没有条数或字节上限**，长时间断网需关注 `data_dir` 所在分区容量。
- 排查可用 `sqlite3 /var/lib/cma/upload.db 'select count(*), min(seq), max(seq) from upload_queue'`。
- 任务检查点（T2-06）：同一 `upload.db` 中的 `task_checkpoint` 表保存未完成任务已成功主机列表（`task_id`、`completed` 主机、`updated_at`），用于任务中断后从中断处续跑并跳过已成功主机；任务取消时保留，任务完成/失败后删除；排查可用 `sqlite3 /var/lib/cma/upload.db 'select task_id, updated_at from task_checkpoint'`。
- 无代理采样作业（A-03）：同一 `upload.db` 中的 `perf_sampler_job` 表按 `sampling_id` 保存逐主机采样作业（目标、方法、主凭据与跳板别名及版本、周期与授权截止、版本、状态、下次执行时间、最近成功时间、失败次数与待补发回执标记，**不含任何凭据明文**）；节点重启后自动恢复未到期作业，终态记录保留 7 天后清理。调度默认并发 20、周期 60 秒按 `sampling_id` 错峰、单轮硬超时 30 秒、可恢复失败退避 60 秒/5 分钟/15 分钟、活动作业上限 500（超限返回 `failed/capacity_exceeded`）。参数当前为节点内置默认值，无需配置；排查可用 `sqlite3 /var/lib/cma/upload.db 'select sampling_id, updated_at from perf_sampler_job'`。
- 指标聚合持久化（B-07 补齐）：同一 `upload.db` 中的 `metric_open_bucket` 表保存未封口/已封口的 1 分钟指标桶（主机、指标、分钟起点、`sampling_id`、`source`、`sum/max/count`、是否已封口及已吸收观测指纹），`queue_meta.aggregator_watermark` 保存已封口水位；未封口桶随样本增量写入，封口入队（`MetricBatch` 分配 `seq`）、桶状态更新与水位推进在同一事务提交。节点异常退出重启后恢复未封口桶并封口上报，已入队消息按原序号续传；已封口桶保留 `MaxLateDrop + 10 分钟` 用于迟到补采按指纹合并。排查可用 `sqlite3 /var/lib/cma/upload.db 'select count(*), sum(sealed) from metric_open_bucket'`。
- 控制台采样调度（A-04）：`SamplingScheduler` 每 `cma.discovery.sampling-tick-ms`（默认 30000 毫秒）逐租户推进到期/授权耗尽、在线复核续期（签发满 30 分钟、凭据版本与保留型校验）并补发未确认的 `start_sampling` / `stop_sampling`；采样相关新增配置仅此内部调度间隔，未新增部署环境变量。
- 离线授权耗尽后暂停采样。重连时，控制台仅对原周期内的活动作业复核项目可写、节点在线、主机归属及全部凭据版本与保留策略。复核通过且新版授权持久化成功后才可恢复，截止时间不超过原采样周期。握手本身不会延长离线授权。

### 凭据保险箱（T2-01）

节点在 `data_dir/vault/` 下保存经 mTLS 流下发的凭据：

| 文件 | 权限 | 说明 |
|---|---|---|
| `vault/master.key` | `0600` | 32 字节 AES-256-GCM 主密钥；首次启动自动生成，已有文件权限会被收紧为 `0600` |
| `vault/credentials.json` | `0600` | 各别名凭据的密文（AES-256-GCM，含随机 nonce）；磁盘上不保存明文 |
| `vault/` | `0700` | 目录权限 |

- 控制台只在请求内存中经节点 mTLS 长连接下发凭据（`CredentialStoreRequest` / `CredentialDeleteRequest`），节点用 vault 加密保存并回传 `CredentialResponse`（`seq = 0`）确认后，控制台才保存别名与元数据；控制台不保存用户名、密码、私钥或口令，不写日志。
- 主密钥丢失后已保存凭据无法解密，需要重新录入；备份 `data_dir` 时按客户要求决定是否包含 `vault/`（不包含时需保留控制台侧别名元数据并重新下发凭据）。
- 控制台侧凭据下发确认超时固定为 5 秒（`cma.node-gateway.credential-timeout-ms`）；节点离线返回 `50301`，未确认/确认失败/超时返回 `50303`。

### 节点注册命令（T1-09）

控制台「采集节点」页生成的一键命令先下载安装脚本，再由脚本从控制台下载同版本的 `cma-node`、校验 SHA-256、安装到 `/usr/local/bin/cma-node` 并执行注册：

```bash
f=$(mktemp) && curl -fsSL 'https://<控制台>/api/v1/public/nodes/install.sh' -o "$f" && bash "$f" \
  --token '<注册令牌>' \
  --console 'https://<控制台>' \
  --grpc-addr '<host:port>' \
  --name 'web-01' \
  --mode 'collect' \
  --agent-advertise-addr '<host:8443>' \
  --config /etc/cma/node.yaml \
  --data-dir /var/lib/cma
rm -f "$f"
```

- 分发包只放在控制台镜像的 `node-dist` 目录（`cma.node-gateway.node-dist-dir`，默认相对工作目录 `node-dist`，镜像内为 `/app/node-dist`），SaaS 与私有化都从控制台获取，不依赖外网；`make node-dist` 同时构建 `cma-node-linux-{amd64,arm64}` 与 `cma-agent-linux-{amd64,arm64}`、`cma-agent-windows-amd64.exe`（T3-02、B-05）。
- 控制器节点需为 Linux amd64 / arm64，且具备 `curl`、`sha256sum`（或 `shasum`）与 `sudo`（或 root）。
- 控制台使用自签证书时勾选「节点安装与注册时跳过校验」：命令中的 `curl` 增加 `-k`，安装脚本向 `cma-node register` 传入 `--insecure`，并跳过安装包下载的证书校验。
- 注册成功后脚本写入 `/etc/systemd/system/cma-node.service`（`ExecStart=/usr/local/bin/cma-node --mode <collect|migrate> --config <config>`，`Restart=always`），执行 `daemon-reload`、`enable` 并重启服务；无 systemd 时打印手动启动命令。`--mode` 由页面按所选节点模式传入，服务日志用 `journalctl -u cma-node -f` 查看。
- 安装脚本等价于直接执行 `cma-node register`，其余参数见下表。

```bash
cma-node register \
  --token <注册令牌> \
  --console console.example.com:443 \
  --name web-01 \
  --config /etc/cma/node.yaml \
  --data-dir /var/lib/cma
```

| 参数 | 默认值 | 说明 |
|---|---|---|
| `--token` | （必填） | 控制台「采集节点」页生成的注册令牌（24 小时有效、单次使用） |
| `--console` | （必填） | 控制台地址，接受 `host`、`host:port` 或 `https://host[:port]` |
| `--grpc-addr` | 由 `--console` 推导 | 写入配置的 gRPC 握手地址 `host:port`；REST 与 gRPC 端口不同的部署须显式指定 |
| `--name` | （必填） | 节点名称，最长 64 字符 |
| `--mode` | 由页面传入 | `collect` / `migrate`，与令牌匹配，迁移模式跳过 Agent 和 SSH 初始化 |
| `--agent-advertise-addr` | 自动探测 | 显式指定 Agent 可达的节点地址 `host:port`，注册后写入配置并打印结果 |
| `--agent-install-insecure` | `false` | 仅 Linux Agent 批量下载跳过 Web 证书校验，与节点注册的 `--insecure` 分开选择，不影响 Windows 和节点 mTLS |
| `--config` | `/etc/cma/node.yaml` | 节点配置文件路径 |
| `--data-dir` | `/var/lib/cma` | 证书与数据目录，产出 `node.crt` / `node.key` / `ca.crt` |
| `--proxy` | （空） | 出网 HTTP CONNECT 代理；留空回退读取 `HTTPS_PROXY` / `https_proxy` |
| `--bootstrap-ca` | （空） | 校验控制台服务端证书的 CA（PEM）；留空使用系统根证书 |
| `--insecure` | `false` | 跳过控制台服务端证书校验，**仅限自签证书的私有化部署** |
| `--timeout` | `30s` | 注册请求超时 |

注册流程：节点在本地生成 EC P-256 密钥对与 CSR → 用令牌调用 `POST /api/v1/nodes/register` → 控制台返回节点标识、客户端证书与 CA 证书 → 节点把三者与 `node.yaml` 写入本地。**私钥始终不离开节点**，文件权限 600。

- 令牌经明文 HTTP 提交时会输出告警；生产环境应通过 HTTPS 访问控制台。
- 令牌无效、已使用或已过期统一返回 `40001`，控制台不区分具体原因。
- 注册成功后请立即备份 `--data-dir`，并按注册输出启动节点：`cma-node --mode collect --config /etc/cma/node.yaml`（迁移节点为 `--mode migrate`）。

### 证书续签（T1-09）

证书有效期 1 年，节点在到期前 30 天内自动在已建立的 mTLS 流内提交 `CertRenewRequest` 续签，无需重新注册，也无需人工干预。

- 节点生成**新的**密钥对与 CSR，收到 `CertRenewResponse` 后依次校验：证书与新私钥配对、证书由响应中的 CA 签发、证书 CN 等于自身节点标识；任一步失败都不改动磁盘上的现有证书，保持连接并在下一小时重试。
- 写盘成功后节点**立即断开重连**，用新证书重新握手（退避重置为 1 秒，约 1~2 秒恢复），以便当场验证新证书可用。
- 响应中的 `caCertificatePem` 与本地现有 CA 合并去重后写盘，CA 轮换期间同时信任新旧两条链。

## 节点接入与状态推送（T1-12）

控制台「采集任务 → 采集节点」页据此生成可直接在客户服务器执行的注册命令，并把节点状态实时推给浏览器。

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `CMA_NODE_PUBLIC_GRPC_ADDR` | （空） | 节点接入的 gRPC 地址 `host:port`，写入注册命令的 `--grpc-addr`；**必须是客户服务器可达的地址**（nginx 只反代 `/api`，gRPC 需单独暴露或由负载均衡转发）。留空时页面提示工程师手工填写 |
| `CMA_NODE_STREAM_INTERVAL_MS` | `2000` | 节点状态推送的比对周期，须小于 5 秒（完成标准：节点上线后 5 秒内列表刷新） |
| `CMA_NODE_STREAM_MAX_SUBSCRIBERS` | `20` | 单个项目的 SSE 并发订阅上限，超出返回 `40901` |

推送内容与 `GET /api/v1/projects/{projectId}/nodes` 同构；单条连接最长 5 分钟，到期由前端自动重连。

## 采集任务（T2-07）

控制台创建采集任务（目标解析 IP / CIDR / 主机名并去重，展开去重后 ≤ 500；超过返回 `40002`）后经选中在线采集节点的 mTLS 长连接下发 `CollectTask`；节点离线返回 `50301` 且不保留任务记录。节点上报 `TaskEvent` / `HostBatch` / `ConnectionBatch` / `AuditBatch` 按 `(node_id, seq)` 幂等落库；归档项目拒绝节点上报（`40302`）；任务成功终态 `completed` 落库提交后按凭据 `autoDelete` 异步自动删除凭据，`failed` / `cancelled` 保留凭据。

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `CMA_COLLECT_TASK_STREAM_INTERVAL_MS` | `2000` | 采集任务进度 SSE 推送的比对周期（`cma.discovery.collect-task-stream-interval-ms`） |
| `CMA_COLLECT_TASK_STREAM_MAX_SUBSCRIBERS` | `20` | 单个项目的采集任务 SSE 并发订阅上限（`cma.discovery.collect-task-stream-max-subscribers`），超出返回 `40901` |

推送内容与 `GET /api/v1/projects/{projectId}/collect-tasks` 条目同构（最近 200 个任务快照）；单条连接最长 5 分钟，无变化每 15 秒发 `: ping` 注释帧，到期由前端自动重连。

## 资产清单导入（T3-09）

控制台 `application.yml` 配置 `spring.servlet.multipart.max-file-size=10MB`、`max-request-size=12MB`（与 `InventoryFileParser.MAX_FILE_BYTES=10MB` 一致；超出由解析器返回 `40003`）；数据行上限 2000（`MAX_ROWS`，主机与对象存储桶合计），CSV/XLSX 单元格对 `=`/`+`/`-`/`@` 开头内容加前导单引号防公式注入；对象存储桶导入按 `provider + region + bucketName` upsert `cloud_resource`（`resource_kind=bucket`），与云 API 同步写入同一行。

## 节点网关 keepalive（T1-09）

节点每 30 秒发送 HTTP/2 PING。net.devh 默认 `permit-keep-alive-time` 为 5 分钟，节点的 PING 会被判为 `too_many_pings` 并被 GOAWAY 断开，因此控制台必须显式放行：

```yaml
grpc:
  server:
    enable-keep-alive: true
    keep-alive-time: 30s
    keep-alive-timeout: 10s
    permit-keep-alive-time: 10s       # 必须小于节点的 PING 间隔（30s）
    permit-keep-alive-without-calls: true
```

## 云 API 采集环境变量（T0-10，ADR-13）

四云只读 API 采集（`node/internal/collectors/cloud`）的凭据只从环境变量读取，不写入任何文件与日志；请使用最小只读权限（策略样例见 `docs/delivery/permissions/`）。未设置值的变量不会出现在错误日志中，仅报告变量名。

| 环境变量 | 说明 |
|---|---|
| `ALIYUN_ACCESS_KEY_ID` | 阿里云只读 AccessKey ID；兼容别名 `ALIBABA_CLOUD_ACCESS_KEY_ID`、`ALICLOUD_ACCESS_KEY_ID`、`ALICLOUD_ACCESS_KEY` |
| `ALIYUN_ACCESS_KEY_SECRET` | 阿里云只读 AccessKey Secret；兼容别名 `ALIBABA_CLOUD_ACCESS_KEY_SECRET`、`ALICLOUD_ACCESS_KEY_SECRET`、`ALICLOUD_SECRET_KEY` |
| `ALIYUN_REGION_ID` | 阿里云地域，如 `cn-hangzhou`；兼容别名 `ALIBABA_CLOUD_REGION_ID`、`ALICLOUD_REGION_ID`、`ALICLOUD_REGION` |
| `HUAWEI_ACCESS_KEY` | 华为云只读 AK；兼容别名 `HUAWEICLOUD_SDK_AK`、`HUAWEI_AK`、`HW_ACCESS_KEY` |
| `HUAWEI_SECRET_KEY` | 华为云只读 SK；兼容别名 `HUAWEICLOUD_SDK_SK`、`HUAWEI_SK`、`HW_SECRET_KEY` |
| `HUAWEI_REGION` | 华为云地域，如 `cn-north-1`；兼容别名 `HUAWEICLOUD_SDK_REGION`、`HUAWEI_REGION_ID`、`HW_REGION` |
| `HUAWEI_PROJECT_ID` | 可选，华为云 IAM 项目 ID；未设置时通过 IAM 项目查询接口自动解析（兼容别名 `HUAWEICLOUD_SDK_PROJECT_ID`、`HUAWEICLOUD_PROJECT_ID`、`HW_PROJECT_ID`） |
| `TENCENT_SECRET_ID` | 腾讯云只读 SecretId；兼容别名 `TENCENTCLOUD_SECRET_ID`、`TENCENT_ACCESS_KEY_ID`、`TENCENTCLOUD_SECRETID` |
| `TENCENT_SECRET_KEY` | 腾讯云只读 SecretKey；兼容别名 `TENCENTCLOUD_SECRET_KEY`、`TENCENT_ACCESS_KEY_SECRET`、`TENCENTCLOUD_SECRETKEY` |
| `TENCENT_REGION` | 腾讯云地域，如 `ap-guangzhou`；兼容别名 `TENCENTCLOUD_REGION`、`TENCENT_REGION_ID`、`TENCENTCLOUD_REGION_ID` |
| `CTYUN_ACCESS_KEY` | 天翼云只读 AccessKey（官方 SDK 要求 32 位）；兼容别名 `CTYUN_AK`、`CTYUN_ACCESS_KEY_ID` |
| `CTYUN_SECRET_KEY` | 天翼云只读 SecretKey（官方 SDK 要求 32 位）；兼容别名 `CTYUN_SK`、`CTYUN_ACCESS_KEY_SECRET` |
| `CTYUN_REGION` | 天翼云资源池 RegionID，如长沙42 `200000002401`；兼容别名 `CTYUN_REGION_ID` |

限流、失败重试（3 次指数退避）与 API 版本锁定已内置，无需额外配置；实测冒烟测试通过 `CMA_CLOUD_REAL_TEST=1` 启用，另可用 `CMA_CLOUD_REAL_PROVIDER=aliyun|huawei|tencent|ctyun` 只测单家云。
## Agent 配置（`cma-agent` 启动参数，T0-07 / T3-01，ADR-10）

Agent 为单文件无运行时依赖程序（`CGO_ENABLED=0`），不监听端口，主动连接采集节点 TCP 8443：首次使用安装令牌调用 `AgentService.Enroll` 换取客户端证书（私钥不离开 Agent 主机），随后以 mTLS 调用 `AgentService.Report`（T3-01 上报、T3-03 采集节点 8443 mTLS 接入与令牌换证）。Linux 实现面向 procfs / sock_diag / eBPF（x86_64 与 ARM64）；Windows 实现已补齐性能采样、连接/进程采集、本机配置采集、Windows Service 托管、构建分发与批量安装（B-01～B-06：Win32 计数器 + `GetExtendedTcpTable` + PowerShell 白名单 + `install.ps1`）；真实 Windows 矩阵验收见 B-07。

| 参数 | 默认值 | 说明 |
|---|---|---|
| `--collector` | （空，必填） | 采集节点地址 `host:8443`；仅验证/自测模式（提供 `--events-out`/`--summary-out`/`--capabilities`）可省略 |
| `--host-ip` | （空） | 上报主机标识 IP（写入证书 CN 并作为指标/主机匹配键）；为空时自动探测本机非回环 IPv4（其次全局 IPv6），探测失败才退回 `hostname`；一键安装脚本自动探测并写入 `--host-ip`，批量下发对 IP 目标显式传入 |
| `--tls` | `false` | 启用 mTLS 连接采集节点（TLS 1.2+，校验服务端证书与客户端证书） |
| `--tls-cert` / `--tls-key` / `--tls-ca` / `--tls-server-name` | （空） | mTLS 客户端证书、私钥、CA 证书路径与服务端名称校验（`--tls=true` 时必填前三个） |
| `--max-queue` | `512` | 上报有界内存队列最大批次数；满时丢弃最旧批次并计入 `reports_dropped`，保证内存 ≤ 100 MB |
| `--work-dir` | （空） | Agent 工作目录（证书与数据）；远程 `uninstall` 时清理 |
| `--config-dir` | （空） | Agent 配置目录（CA、证书、私钥、安装令牌，安装脚本默认 `/etc/cma-agent`）；远程 `uninstall` 时清理 |
| `--token-file` | （空） | 安装令牌文件路径（T3-02 安装脚本写入 `/etc/cma-agent/token`，权限 600）；仅读入内存，不写日志，T3-03 用于换取 Agent 证书 |
| `--service-unit` | （空） | systemd 服务单元文件路径；远程 `uninstall` 时删除并执行 `systemctl daemon-reload` |
| `--install-service` | `false` | Windows：注册/更新自动启动服务 `CmaAgent`（需管理员），其余参数写入服务启动命令并剔除该标志；非 Windows 返回错误 |
| `--uninstall-service` | `false` | Windows：停止并删除服务 `CmaAgent`（需管理员）；非 Windows 返回错误 |
| `--config-interval` | `5m` | 本机 PRD 3.2.1 配置项采集上报间隔；`0` 关闭 |
| `--disk-path` | （空） | 磁盘使用率（`disk_used`）采样位置；为空时 Linux/darwin 使用 `/`，Windows 使用 `C:\` |
| `--interval` | `10s` | 性能采样间隔（CPU / 内存 / 磁盘 IOPS 与吞吐 / 磁盘使用率 / 网络收发 9 类指标） |
| `--poll-interval` | `1s` | 连接轮询间隔（Linux/darwin：`/proc/net/tcp{,6}`、`/proc/net/udp{,6}` + netlink `sock_diag`；Windows：`GetExtendedTcpTable` / `GetExtendedUdpTable`）；CPU 自限触发时自动放大（最大 4 倍） |
| `--enable-ebpf` | `true` | 内核 ≥ 4.18 且具备 BTF/权限时启用 eBPF（`raw_tracepoint/inet_sock_set_state`）补充捕获短连接；加载或运行失败自动回退轮询并在能力结构上报原因 |
| `--disable-sock-diag` | `false` | 禁用 netlink `sock_diag`，仅使用 `/proc/net` |
| `--cpu-limit` | `2` | CPU 自限百分比（100 = 1 核）；基于进程 CPU 时间自适应放大轮询间隔 |
| `--memory-limit-mb` | `100` | Agent 与 PowerShell 子进程合计内存上限 MB（PRD 内存上限，不随修复提高）：Linux/darwin 为进程 GOMEMLIMIT（85% 软限制）；Windows 为进程树共享预算，Go 软限取总预算的 20%，每进程工作集按总预算的 96% 分四份（默认每进程 24 MiB）。实际合计以进程树采样为准 |
| `--short-conn-threshold` | `5s` | 短连接判定阈值（观测时长 ≤ 该值计为短连接） |
| `--dedupe-window` | `5s` | 轮询与 eBPF 事件去重窗口 |
| `--retention` | `60s` | 已关闭连接记录在内存中的保留时长（限制长期运行内存增长） |
| `--capabilities` | `false` | 打印能力上报 JSON（`mode`、`ebpf.*`、`fallback_reason` 等）后退出，用于安装前探测/自测 |
| `--duration` / `--events-out` / `--summary-out` / `--proc-net-dir` / `--cpuprofile` | — | 验证与自测参数：最长运行时长、事件 JSONL、汇总 JSON、`/proc/net` 目录、CPU profile |

Agent 运行条件（能力上报字段）：内核 ≥ 4.18 且内核提供 BTF（`/sys/kernel/btf/vmlinux`）并具备 `CAP_BPF`/`CAP_SYS_ADMIN`（或 root）时 `ebpf.active=true`、`mode="ebpf+poll"`；否则 `mode="poll"`、`fallback=true` 并给出 `fallback_reason`。eBPF 挂载点为 `raw_tracepoint/inet_sock_set_state`，加载器自动兼容 3 参数（sk, oldstate, newstate）与 4 参数（sk, other, oldstate, newstate）两种 tracepoint 签名。最小内核（4.18 但无 BTF）与 < 4.18 内核（如 CentOS 7 3.10）自动仅用轮询，短连接捕获率会低于 eBPF 模式（见 ADR-10）。

Windows 版（B-01～B-04）：性能指标按实际枚举的物理磁盘和网卡 LUID 分别差分后汇总（设备集合变化或部分读取失败时跳过对应组并重新预热，不补零。首轮 `mem`/`disk_used`，次轮起 `cpu` 与磁盘/网络速率，计数器回退时重建基线）；连接通过 `GetExtendedTcpTable` 采集（`mode="poll"`、`fallback=true`、`fallback_reason="windows_no_ebpf"`）；`GetExtendedUdpTable` 仅返回本地端点与 `OwningPid`（无远端地址），本地端点本身不入库。Agent 只读订阅启动后 Windows 安全日志已有的 5156 UDP 事件，首次主动读取，再由通知驱动，每轮最多 64 条，读取后继续分批枚举至无新数据，仅上报 10 秒内且方向、地址、端口和 PID 可核对的远端。不会开启审计或改动策略，也不留存原始日志。没有匹配记录时配置上报 `udp_remote` 缺失，主机仍标记「依赖不完整」。本机配置项由 `windows` 采集器生成 `source=agent` payload（与 WinRM 字段一致，默认每 5 分钟）：`LocalCommandRunner.RunBatch`（`executor.BatchCommandRunner`）逐条按 Windows 白名单精确校验后，系统版本、主机名、可见物理内存、逻辑处理器数量、进程和 TCP/UDP 端点优先通过只读原生接口采集。无法读取的项目和其余只读命令共用 PowerShell 批处理预算。每条命令输出与退出码独立成帧，超时保留原生结果和已完整接收的帧，未完成项记录缺失，不再重启整轮逐条查询。单轮采集不重入且首轮错峰；进程名/启动参数按 PID + 创建时间缓存（60 秒），每条连接转换内按 PID 去重。CPU 自限使用 `GetProcessTimes` 调节轮询；Windows 按单核百分比配置 CPU，Go 并行度限制为 1。处理器数量不超过单组位宽时，作业内的 Agent 及其子进程共用进程获准使用的一个逻辑核。Job Object 调度速率与 5 秒滚动预算均取目标的 75%，避免重复折减。子进程达到该预算时暂停，回落至预算的 60% 后恢复。滚动窗口使用作业累计 CPU，保留乱序采样前的有效历史，子进程运行时只保留一个预算采样源。工作集按 Agent、PowerShell 和各自的控制台宿主分配，默认每进程 24 MiB。Job 限额不等于实测达标，需同时核对进程树和滚动窗口。不采用会计算地址空间保留量的提交内存硬限额，避免真实 RSS 未超限时误报 OOM。限额无法应用时不启动采集。Windows 本机配置命令单条超时 90 秒、批量超时 4 分钟，进程所属用户不可读时记录 `process_owner` 缺失；服务名 `CmaAgent`（SCM Stop/Shutdown 取消运行上下文并优雅退出），远程 `stop` 禁用服务启动并停止服务，远程 `uninstall` 先验证 `work`/`config`/`bin` 三个目录的 `.cma-agent` 归属标记，禁用并标记删除服务，清理已知文件（证书/私钥/令牌/CA）、`install-*` 回滚备份、空目录，程序目录中正在运行的 EXE 由退出后的隐藏清理进程删除并在目录为空时移除归属标记与目录；目录仍有客户文件时保留目录与归属标记以便直接重装且不误删。控制指令按 Agent 安装实例隔离、默认有效期 120 秒，执行结果经 `AgentReport.control_result` 回传。Windows 服务首次收到成功的 mTLS 上报确认后将当前 PID 写入工作目录的 `online`，供安装器确认本次启动成功。

升级控制台后，运行中的旧 Agent 可通过近期性能点恢复控制地址绑定，不依赖完整配置采集。Windows 本机采集修复需要更新目标机上的 Agent 程序并重启服务，保留原服务参数、证书、私钥和工作目录。单独更新控制台分发包不会替换目标机程序。

上报与远程控制（T3-01）：

- 首次成功上报随 `AgentReport.capabilities` 发送能力字段；之后每 10 秒上报指标与有变化的连接（TCP 与已连接 UDP，含进程名与 `/proc/<pid>/cmdline` 启动参数），每 5 分钟上报一次本机配置项 payload（`source = agent`，与无代理采集同合同，命令经同一只读白名单）。
- 上报失败按指数退避重试（1 秒 → 30 秒），未确认批次放回有界队列；`AgentAck.control_action` 为 `stop` 时停止采集并退出（systemd 单元 `Restart=on-failure`，正常退出不再拉起），为 `uninstall` 时先清理 `--work-dir`、`--config-dir` 与 `--service-unit` 并 `systemctl daemon-reload`，再停止进程退出。
- 标准系统服务运行形态（T3-02 安装脚本会写入同等单元，可参考）：

```ini
[Unit]
Description=CMA Agent
After=network-online.target

[Service]
ExecStart=/usr/local/bin/cma-agent --collector cma-node.internal:8443 --tls \
  --tls-cert /etc/cma-agent/agent.crt --tls-key /etc/cma-agent/agent.key --tls-ca /etc/cma-agent/ca.crt \
  --host-ip 10.0.0.10 --work-dir /var/lib/cma-agent --config-dir /etc/cma-agent \
  --service-unit /etc/systemd/system/cma-agent.service
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
```

Agent 安装与分发（T3-02）：

- 控制台配置：`cma.agent.default-server-addr`（`CMA_AGENT_DEFAULT_SERVER_ADDR`，默认空，仅作私有化可选兜底）与 `cma.agent.default-console-url`（`CMA_AGENT_DEFAULT_CONSOLE_URL`，默认空）用于生成一键安装命令的默认值，`cma.agent.default-insecure`（`CMA_AGENT_DEFAULT_INSECURE`，默认 `false`）仅控制 Linux 是否默认附带 `curl -k` 与 `--insecure`，compose 与 Helm 已同步；「一键安装命令」切换采集节点时优先预填该节点的 `agentAdvertiseAddr`（节点在 Hello 上报），无节点值或未选节点时回退 `default-server-addr`，仍为空则要求填写（`40001`），允许手动覆盖。页面优先使用配置的控制台地址，留空时以当前 `window.location.origin` 预填，可在表单中修改控制台地址与 Agent 接入地址，控制台未配置任一地址时不会回退到 `127.0.0.1`。`cma.agent.agent-dist-dir`（`CMA_AGENT_DIST_DIR`，默认沿用 `cma.node-gateway.node-dist-dir`，镜像内为 `/app/node-dist`）为 Agent 二进制目录。AWS 部署示例：`CMA_AGENT_DEFAULT_SERVER_ADDR=<采集节点可达地址>:8443`（或由节点 `agent_advertise_addr` 上报）、`CMA_AGENT_DEFAULT_CONSOLE_URL=https://<控制台公网域名>`、自签控制台设置 `CMA_AGENT_DEFAULT_INSECURE=true`。
- 一键安装脚本 `GET /api/v1/public/agents/install.sh` 参数：`--token <安装令牌>`（必填，7 天有效）、`--server <采集节点 host:8443>`（必填）、`--console <控制台地址>`（必填）、`--host-ip <主机 IP>`（可选，缺省自动探测 `hostname -I` / `ip -4 addr` 首个全局 IP，探测失败要求显式指定）、`--work-dir`（默认 `/var/lib/cma-agent`）、`--config-dir`（默认 `/etc/cma-agent`）、`--proxy`、`--insecure`。脚本下载 `cma-agent-linux-<arch>` 并校验 SHA-256，安装到 `/usr/local/bin/cma-agent`，写入 `/etc/cma-agent/token`（0600）、`/etc/cma-agent/ca.crt`（控制台 CA，0644）与 `cma-agent.service`（`--collector`、`--tls --tls-ca /etc/cma-agent/ca.crt --tls-cert /etc/cma-agent/agent.crt --tls-key /etc/cma-agent/agent.key`、`--host-ip`、`--token-file`、`--work-dir`、`--config-dir`、`--service-unit`，`Restart=on-failure`）。
- Windows 一键命令直接粘贴到管理员 x64 Windows PowerShell。要求目标信任控制台 HTTPS 证书，私有 CA 需预先纳入系统信任。HTTP 控制台只返回 Linux 命令。Windows 拒绝 `-Insecure`，不会绕过校验。脚本与 CA 依赖原样保留的 `X-Content-SHA256`，反向代理不得改写正文或过滤该响应头。EXE 仍按 `.sha256` 校验。所有下载禁止重定向。
- `GET /api/v1/public/agents/install.ps1` 参数为 `-Token`、`-Server`、`-Console`，可选 `-HostIP`、`-Proxy`、`-ConfigDir`、`-WorkDir`。默认程序目录 `%ProgramFiles%\CmaAgent`，配置目录 `%ProgramData%\CmaAgent`，工作目录位于配置目录下的 `work`。仅允许本机专属绝对路径，拒绝根、重解析点、未标记的已有目录及不匹配的服务。目录 DACL 限定为 SYSTEM、Administrators，验证后才写入令牌、CA 和私钥。自定义 Linux 工作和配置目录也须由安装器创建并持有归属标记。
- 安装或覆盖升级前以临时 EXE 执行能力预检。旧服务停止后才替换程序，等待 45 秒以内本次启动进程的首个成功上报。超时或失败恢复前一版本文件和服务配置。若回滚本身失败，保留受限的 `install-*` 备份供管理员恢复，可能包含密钥，禁止外发。WinRM 安装任务默认单机 3 分钟上限，普通无代理采集仍为 30 秒。
- Windows Server 2012 R2 是产品兼容目标。Go 1.26 的[官方 Windows Server 支持下限](https://go.dev/wiki/MinimumRequirements#windows)为 2016。交叉编译与 2022 原生单测不能代替 2012 R2 实机验证。旧系统预检失败时不替换现有服务，不将失败报告为安装成功。
- Agent 启动时若 `--tls` 且证书缺失或 7 天内过期，自动用 `--token-file` 中的安装令牌生成密钥与 CSR（CN=`agent:<host_ip>`），经采集节点 8443 `AgentService.Enroll` 转发控制台校验令牌并由**控制台内置 CA** 签发客户端证书（有效期 1 年；节点不持有 CA 私钥），校验证书链与密钥配对后写入 `--tls-cert`/`--tls-key`；失败按 5s→30s 退避重试。节点 `agent_listen`（默认 `:8443`）使用 `cert`/`key`/`ca`（或 `agent_tls_*` 覆盖）提供 TLS，`VerifyClientCertIfGiven`：Enroll 允许无客户端证书，Report 强制校验 `agent:<host_ip>` 客户端证书并拒绝无证/伪造/过期证书；Report 的主机配置与能力写入 `HostBatch(source=agent)`（回退时控制台写 `agent_mode/agent_fallback` 并追加「依赖不完整」标记），连接转 `ConnectionBatch`，指标交节点侧聚合器（T3-11，1 分钟桶 avg/max、≤5000 点/批）并经本地队列转发 `MetricBatch`（历史补采走 `Backfill`）。
- 批量下发 `POST /projects/{projectId}/agents/deploy` 创建 `method=agent` 任务，节点按 vault 凭据类型经 SSH/WinRM 探测目标系统后执行同一安装脚本与 `cma-agent --capabilities`，结果经 `AgentInstallBatch` 回传：回退轮询的主机写 `host.agent_mode/agent_fallback` 并在 `flags` 追加「依赖不完整」；3.2.2 不支持的主机（CentOS/RHEL 6 及更早、Windows Server 2008 R2 及更早、32 位）自动跳过并创建无代理回退任务；受支持 Windows 经 WinRM 执行 `install.ps1`，确认首次上报且 `cma-agent.exe --capabilities` 通过后上报 `installed`（B-06）。
