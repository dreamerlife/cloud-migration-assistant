# ADR-15：MinIO 镜像由官方源码自建，发布到项目 GHCR

| 项 | 内容 |
|---|---|
| 状态 | 已采纳 |
| 日期 | 2026-12-14 |
| 关联任务 | T0-04 |

## 背景

ADR-08 选定 MinIO 作为私有化与开发环境的文件存储。T0-04 集成测试在 CI 中拉取 `minio/minio` 返回 404：官方镜像已从 Docker Hub 下架，quay.io 匿名拉取被拒，官方也不再提供预编译二进制，只保留源码发布标签。`deploy/compose` 中的私有化部署与本地依赖同样受影响。

## 决策

- 按官方源码固定发布标签（当前 `RELEASE.2025-10-15T17-29-55Z`）构建镜像，发布为 `ghcr.io/dreamerlife/minio:RELEASE.2025-10-15T17-29-55Z`，支持 amd64、arm64。
- 镜像定义在 `deploy/images/minio/`，版本号以 `VERSION` 文件为准；工作流 `.github/workflows/minio-image.yml` 只在镜像定义变化或手动触发时构建，日常 CI 直接拉取。
- 集成测试（`IntegrationTestBase.MINIO_IMAGE`）、`deploy/compose/docker-compose.infra.yml`、`docker-compose.yml` 统一引用该镜像。
- 镜像包在 GHCR 设为公开，开发者与 CI 无需登录即可拉取；私有化离线包（T9）随附该镜像。
- SaaS 生产环境使用所在云的对象存储（S3 协议），不使用该镜像。
- 镜像漏洞扫描只报告不阻断：上游依赖由 MinIO 项目维护，升级发布标签时复查。

## 备选方案

| 方案 | 优点 | 缺点 |
|---|---|---|
| 自建并发布到项目 GHCR（采纳） | 来源可追溯到官方源码标签；构建一次、各处复用；不依赖第三方转存 | 需要维护构建工作流；升级需改版本号 |
| 第三方转存镜像（如 ghcr.io/coollabsio/minio） | 立即可用 | 来源与更新节奏不受控 |
| CI 每次从源码构建 | 无需镜像仓库 | 每次增加数分钟，私有化部署仍缺镜像 |
| 换用 SeaweedFS 等 S3 兼容存储 | 有官方镜像 | 偏离 ADR-08，需重新验证兼容性 |

## 影响

- 升级 MinIO：修改 `deploy/images/minio/VERSION` 与 Dockerfile 默认值，并同步三处引用；合并请求中工作流先构建推送新标签。
- 数据目录权限：镜像以非 root 用户（UID / GID 65532）运行。新部署的数据目录须归该用户：私有化 `./data/minio` 由 `deploy/offline/install.sh` 执行 `chown -R 65532:65532`；从旧的 `minio/minio`（root 运行）升级时，先停止 MinIO 并对原数据目录执行同样命令；本地开发的旧命名卷 `miniodata` 可直接删除后重建（`make infra-down && docker volume rm compose_miniodata`，卷名以 `docker volume ls` 为准）。
- 首次引入新版本时，同一提交会同时触发 ci 与 minio-image，test-java 可能在镜像推送前拉取失败；待 minio-image 完成后重跑失败任务即可。
- 许可：MinIO 为 AGPL-3.0，镜像标签注明；按工作约定不因许可证设限，私有化交付时在第三方组件清单中列出。
