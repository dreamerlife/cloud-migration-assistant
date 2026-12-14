# 变更记录

格式参照 Keep a Changelog，版本遵循语义化版本。

## [未发布]

### 新增

- 项目骨架：前端、控制台服务、节点、db-sync、协议、部署与 CI
- 开发环境检查 `make dev-check`（JDK 21、Maven、Go、Node.js、Docker、protoc 及插件）与脚本测试 `make test-scripts`；新增 `make verify`、`make build`、`make help`；README 补充环境配置与首次构建（T0-01）
- CI 流水线 `.github/workflows/ci.yml`（GitHub Actions，ADR-14）：lint、单元测试、Trivy 漏洞扫描与 SBOM、多架构镜像构建，`ci-ok` 汇总阻断合并；新增 ESLint、Checkstyle、golangci-lint 配置与 `make lint`；删除 `.ci/pipeline.yml`（T0-02）
- 协议代码生成接入构建：Java 由 protobuf-maven-plugin 在 `cma-node-gateway` 构建时生成，Go 由 `make proto` 生成，生成代码不入库；CI 相应安装 protoc 与插件（T0-03）
- 后端基础：错误码 `ErrorCode` 与全局异常处理（统一返回结构，40001 附字段错误）、分页 `PageQuery` / `PageResult`、UUIDv7 `Ids`、接口安全基线（未认证 40101、无权限 40301）、MinIO 客户端与 `minio` 健康检查、Testcontainers 集成测试基座；新增错误码 40501、41301、41501；新增配置 `DB_PORT`、`REDIS_PORT`、`MINIO_AUTO_CREATE_BUCKET`、`CMA_AI_PROVIDER`（T0-04）
- MinIO 镜像改为由官方源码自建并发布到 GHCR（ADR-15），集成测试与 compose 统一引用；私有化 compose 增加 `CMA_AI_PROVIDER`（T0-04）
- 离线包改用自建 MinIO 镜像，安装脚本设置 MinIO 数据目录属主；部署手册补充升级说明（T0-04）

### 安全

- 升级 Spring Boot 3.5.14、Spring AI 1.1.6、PostgreSQL JDBC 42.7.12、MinIO 8.6.0，并覆盖 Tomcat、Netty、Spring Framework、Spring Data、Jackson、gRPC、protobuf、BouncyCastle、Kafka、Jetty 等传递依赖版本，修复 Trivy 检出的 HIGH / CRITICAL 漏洞；须大版本升级才能修复的 6 个登记于 `.trivyignore`，2027-03-14 复查（T0-02）

### 修复

- 未配置模型密钥时控制台无法启动：模型接入改由 `CMA_AI_PROVIDER` 控制，默认 `none`（T0-04）
- 修复首次 lint 发现的 ESLint 2 处、Checkstyle 4 处、golangci-lint 2 处问题（T0-02）
- 固定 maven-surefire-plugin 3.4.0，使 ArchUnit 测试实际执行（skeleton-build）
