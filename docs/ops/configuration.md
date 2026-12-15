# 配置项

> 控制台全部配置通过环境变量注入；新增配置时同步更新本表与 `deploy/compose/.env.example`、`deploy/helm/cma/values.yaml`。补齐于 T0-04（2026-12-14）。

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `CMA_PROFILE` | `dev` | Spring 配置环境 |
| `CMA_DEPLOY_MODE` | `saas` | 部署形态：`saas` / `private` |
| `DB_HOST` | `localhost` | PostgreSQL 地址 |
| `DB_PORT` | `5432` | PostgreSQL 端口 |
| `DB_NAME` | `cma` | 数据库名 |
| `DB_USER` | `cma` | 数据库账号 |
| `DB_PASSWORD` | `cma` | 数据库密码；生产环境必须覆盖 |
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
| `GRPC_TLS_ENABLED` | `false` | 节点网关 gRPC 服务端 mTLS 开关；生产环境必须设为 `true`，默认关闭仅用于本地开发（T0-06，ADR-09） |
| `GRPC_TLS_CERT` | （空） | gRPC 服务端证书链（PEM 文件路径，PKCS#8 私钥对应），启用时必填 |
| `GRPC_TLS_KEY` | （空） | gRPC 服务端私钥（PEM 文件路径），启用时必填 |
| `GRPC_TLS_CA` | （空） | 签发节点客户端证书的 CA（PEM 文件路径），启用时必填；用于校验节点证书 |

固定配置（不经环境变量）：HTTP 端口 8080、gRPC 端口 9090（经负载均衡对外 443）、健康检查 `/actuator/health`（含 `db`、`redis`、`minio` 组件）、OpenAPI 描述 `/v3/api-docs`（`dev`/`test`/`it` 环境免认证，其他环境须认证）、节点心跳间隔 30 秒（`cma.node-gateway.heartbeat-seconds`，经 `Welcome` 下发）、节点离线判定 90 秒。

## 节点配置（`/etc/cma/node.yaml`）

节点配置文件为每行 `key: value`，由节点启动参数 `--config` 指定路径（默认 `/etc/cma/node.yaml`）。T0-06 起与控制台会话相关的配置项如下：

| 配置项 | 默认值 | 说明 |
|---|---|---|
| `node_id` | （空，必填） | 节点标识，握手 `Hello` 中上报；由注册流程分配（T1-08） |
| `console` | （空，必填） | 控制台地址 `host:443`；经负载均衡对外 443 |
| `cert` / `key` / `ca` | （空，必填） | 节点客户端证书、私钥与 CA（PEM 文件路径）；证书由控制台签发（T1-08） |
| `https_proxy` | （空） | 出网 HTTP CONNECT 代理 `http://[user:pass@]host:port`；设置后经 CONNECT 隧道建立 mTLS，支持 Basic 认证。未配置该项时回退读取环境变量 `HTTPS_PROXY` / `https_proxy`（配置项优先） |
| `data_dir` | `/var/lib/cma` | 本地数据目录（SQLite 缓存、凭据保险箱） |
| `agent_listen` | `:8443` | Agent 接入监听地址 |

节点重连退避固定为初始 1 秒、上限 30 秒（握手成功后重置），无需配置。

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
