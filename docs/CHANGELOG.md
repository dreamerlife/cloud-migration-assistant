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
- 前端基础（T0-05）：请求封装统一解包 `data`、按错误码提示、40001 字段错误映射、40101 清理令牌并跳转登录、网络错误与超时提示、支持 `AbortController` 与重复请求取消；Pinia 令牌存储；路由守卫（未登录跳 `/login`、无权限跳使用说明、登录占位页）；`v-perm` 置灰与提示；Element Plus 按需子路径导入、ECharts/Element Plus `manualChunks` 拆包；引入 Vitest + jsdom + `@vue/test-utils`，覆盖请求封装、守卫、`v-perm` 与令牌存储（29 个用例，覆盖率 ≥ 60%），CI `test-web` 增加 `npm run test`
- OpenAPI 与前端类型（T0-05）：`cma-app` 引入 springdoc-openapi 2.8.17，`/v3/api-docs` 仅 `dev`/`test`/`it` 环境免认证；`make openapi` 一条命令导出 `docs/api/openapi.json` 并由 `openapi-typescript` 生成 `web/src/api/generated/schema.d.ts`，两个生成文件入库（ADR-16）
- 节点长连接技术验证（T0-06，ADR-09）：节点 `session` 实现 gRPC 双向流握手（Hello/Welcome 协议协商）、30 秒心跳与 Ack、指数退避重连（1 s → 30 s）、HTTP CONNECT 代理（支持 Basic 认证，配置 `https_proxy` 或环境变量 `HTTPS_PROXY`/`https_proxy`）与 mTLS（TLS 1.2+）；控制台 `cma-node-gateway` 实现 `NodeService.Connect` 服务端、协议协商与会话注册表（同节点重连替换旧流）、客户端证书拦截与 `cma.node-gateway.tls.*` mTLS 配置；节点配置新增 `node_id`，控制台新增环境变量 `GRPC_TLS_ENABLED`、`GRPC_TLS_CERT`、`GRPC_TLS_KEY`、`GRPC_TLS_CA`（compose 与 Helm 同步）；新增 docker compose 验证环境 `deploy/test/t0-06/` 与压测工具 `node/test/sessionverify`：nginx 443 TLS 直通 + tinyproxy HTTP CONNECT + toxiproxy，经代理环境注入 1000 次断线（断负载均衡 30%、断代理 30%、网络抖动 30%、重启控制台 10%）**1000/1000 全部恢复**（P50 1076.9 ms、P95 8330.1 ms、最大 8609.5 ms，结果在 `node/test/results/`），并完成 TLS 直通/终止对比、负载均衡空闲超时与心跳间隔、代理不支持 HTTP/2 等实验（结论见 ADR-09 与附件）；修正 `docs/protocol/node-v1.md` 中 `TaskControl` 与 `AgentReport` 字段表
- 架构文档修订至 V1.3（2026-12-15）：写回实施计划 1.1 的 5 处补充设计决定、Go 1.26、GitHub Actions CI（架构 10.4）、MinIO 自建镜像（ADR-15）与 OpenAPI 生成方式（ADR-16）；第 11 章补登记 ADR-09、ADR-14 ~ ADR-16；同步更新 README 与实施计划依据版本（T0-06）
- 数据库增量同步技术验证（T0-08，ADR-11）：`db-sync` 基于 Debezium 3.7.1.Final 嵌入式引擎实现 MySQL→MySQL、PostgreSQL→PostgreSQL 同构增量同步，按主键幂等 upsert/delete（复合主键、目标列类型映射、HikariCP 连接池、批量大小/提交间隔可配、文件偏移量持久化、`/health` 与 `/status` 延迟接口、`ddlPolicy=ignore|fail` 策略）；新增数据生成/持续写入工具与按主键分桶的行数+哈希校验器 `ChecksumVerifier`、1 小时长跑脚本 `db-sync/scripts/t0-08-longrun.sh`（docker compose：MySQL 8.0 / PostgreSQL 14）及缩短版 Testcontainers 集成测试；1000 万行源表持续写入 1 小时中途重启，校验差异 0，延迟 P50/P95/P99 = 187/985/1150 ms（MySQL）、230/383/471 ms（PostgreSQL），结论与推荐参数见 ADR-11 及附件，运维说明见 `docs/ops/db-sync.md`

### 安全

- 升级 Spring Boot 3.5.14、Spring AI 1.1.6、PostgreSQL JDBC 42.7.12、MinIO 8.6.0，并覆盖 Tomcat、Netty、Spring Framework、Spring Data、Jackson、gRPC、protobuf、BouncyCastle、Kafka、Jetty 等传递依赖版本，修复 Trivy 检出的 HIGH / CRITICAL 漏洞；须大版本升级才能修复的 6 个登记于 `.trivyignore`，2027-03-14 复查（T0-02）
- db-sync 升级 Debezium 2.7.3.Final → 3.7.1.Final，移除 Kafka/Guava/protobuf 等旧依赖覆盖，仅保留 Jackson 2.21.7、lz4-java 1.11.4、snappy-java 1.1.10.9、Jetty 12.0.36 四组修复覆盖；`.trivyignore` 删除 Jetty 9.4 的 `CVE-2026-2332`、`CVE-2026-10050` 两条豁免；Trivy HIGH/CRITICAL 扫描通过（T0-08）

### 修复

- 未配置模型密钥时控制台无法启动：模型接入改由 `CMA_AI_PROVIDER` 控制，默认 `none`（T0-04）
- 修复首次 lint 发现的 ESLint 2 处、Checkstyle 4 处、golangci-lint 2 处问题（T0-02）
- 固定 maven-surefire-plugin 3.4.0，使 ArchUnit 测试实际执行（skeleton-build）
