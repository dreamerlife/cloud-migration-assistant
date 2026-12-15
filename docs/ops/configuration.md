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

固定配置（不经环境变量）：HTTP 端口 8080、gRPC 端口 9090（经负载均衡对外 443）、健康检查 `/actuator/health`（含 `db`、`redis`、`minio` 组件）、OpenAPI 描述 `/v3/api-docs`（`dev`/`test`/`it` 环境免认证，其他环境须认证）。
