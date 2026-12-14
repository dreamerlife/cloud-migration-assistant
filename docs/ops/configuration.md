# 配置项

> 控制台全部配置通过环境变量注入；新增配置时同步更新本表与 `deploy/compose/.env.example`、`deploy/helm/cma/values.yaml`。

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `CMA_AI_API_KEY` | `（空）` | |
| `CMA_AI_BASE_URL` | `（空）` | |
| `CMA_AI_MODEL` | `deepseek-chat` | |
| `CMA_DEPLOY_MODE` | `saas` | |
| `CMA_PROFILE` | `dev` | |
| `DB_HOST` | `localhost` | |
| `DB_NAME` | `cma` | |
| `DB_PASSWORD` | `cma` | |
| `DB_USER` | `cma` | |
| `MINIO_ACCESS_KEY` | `cma` | |
| `MINIO_BUCKET` | `cma` | |
| `MINIO_ENDPOINT` | `http://localhost:9000` | |
| `MINIO_SECRET_KEY` | `cma-secret` | |
| `REDIS_HOST` | `localhost` | |
| `REDIS_PASSWORD` | `（空）` | |
