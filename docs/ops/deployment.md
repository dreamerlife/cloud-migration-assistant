# 部署手册

> 迭代 9（T9-05、T9-06）完成；此前每个迭代新增的组件、端口、依赖须先登记在下表。

## 1. 组件与端口

| 组件 | 端口 | 说明 |
|---|---|---|
| web | 443 | Nginx 静态资源与 `/api` 反向代理 |
| console | 8080（HTTP）、9090（gRPC） | 控制台服务 |
| PostgreSQL | 5432 | |
| Redis | 6379 | |
| MinIO | 9000 | 自建镜像 `ghcr.io/dreamerlife/minio`（ADR-15），以 UID 65532 运行，数据目录须归该用户 |
| 采集节点 | 8443（Agent 接入） | 出向连接控制台 443 |
| db-sync（迁移执行节点子进程） | 18080（HTTP 状态接口） | 增量同步状态 `/health`、`/status`，默认仅绑定 `127.0.0.1`（`--status-port` 可配；T0-08，详见 [db-sync.md](db-sync.md)） |

## 2. SaaS 部署

待 T9-05。

## 2.1 私有化：MinIO 数据目录

离线安装脚本会创建 `./data/minio` 并执行 `chown -R 65532:65532`。从旧版本（`minio/minio`，root 运行）升级时，先 `docker compose stop minio`，执行 `chown -R 65532:65532 ./data/minio` 后再启动。

## 3. 节点安装

待 T1-12、T9-06。
