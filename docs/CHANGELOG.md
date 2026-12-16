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
- 四云只读 API 技术验证（T0-10，ADR-13）：完成阿里云、华为云、腾讯云、天翼云 D-02 接口清单/权限策略/限流值调研（`docs/adr/attachments/ADR-13-四云接口清单.md`，查询日期 2026-12-15）与最小只读策略 JSON（`docs/delivery/permissions/`，RAM/IAM/CAM/天翼云 IAM）；在 `node/internal/collectors/cloud` 实现统一 Provider/资源与监控模型、能力声明与需补齐项、限流令牌桶、失败重试 3 次指数退避、分页、错误映射、凭据仅从环境变量读取与脱敏日志，以及四云适配（阿里云官方 SDK；华为云官方 SDK + OBS SDK、project_id 支持 IAM 自动查询；腾讯云官方 SDK + COS SDK；天翼云官方 SDK + 官方 EOP 签名轻量客户端）；新增 mock Transport 单元测试（`cloud` 95.2%、各云 84.5%–88.3% 覆盖率）与默认跳过的只读实测冒烟测试；2026-12-15 使用只读 AK 完成四云实测（阿里云 cn-hangzhou、华为云 cn-north-1、腾讯云 ap-guangzhou、天翼云长沙42 资源池 200000002401）：资源接口与监控 API 可达性/签名验证通过，缺失项（腾讯云 COS 桶统计、天翼云 ZOS 桶统计、四云内存/磁盘指标需 Agent 等）按门禁由主机内采集或客户导入补齐并列入 PRD 标注清单；补充 `docs/ops/configuration.md` 采集环境变量说明；Trivy HIGH/CRITICAL 扫描 0 漏洞
- Agent 短连接采集技术验证（T0-07，D-03，ADR-10）：`node/internal/collectors/agent` 实现 `/proc/net/tcp{,6}` 解析 + netlink `sock_diag`（`INET_DIAG`）1 秒轮询、CO-RE eBPF（`raw_tracepoint/inet_sock_set_state`，兼容 3/4 参数 tracepoint 签名）补充捕获 < 1 秒短连接、轮询/eBPF 事件 5 秒窗口去重合并与 60 秒记录保留、内核版本/BTF/加载失败自动回退并上报能力结构；资源自限为 CPU ≤ 2%（自适应轮询节流）与内存 ≤ 100 MB（GOMEMLIMIT 85% 软限制）；`cma-agent` 保留原有 `--collector`/`--interval` 并新增 `--enable-ebpf`、`--poll-interval`、`--cpu-limit`、`--memory-limit-mb`、`--capabilities` 及自测输出参数（`docs/ops/configuration.md` 登记）；新增验证工具 `node/test/agentverify`（短连接发生器/服务端/比对）与 Docker 代表性矩阵脚本 `deploy/test/t0-07/`（资源采样 `sample-resources.sh`、`build-ebpf.sh`、`run-matrix.sh`、`aggregate.py`、`summarize.py`）；单元测试覆盖率 95.2%，`go vet`/`go test -race`/`golangci-lint`/`shellcheck`/Trivy 均通过；Docker 代表性矩阵 19 个发行版/架构组合 eBPF 模式稳态 CPU 平均 1.34%~1.90%、RSS 峰值 18.29~56.23 MB、5 秒内短连接捕获率 100%，1 小时长跑（Ubuntu 24.04 ARM64，3600 秒）CPU 平均 1.59%、RSS 峰值 23.26 MB；轮询回退模式对 <1 秒短连接捕获率 41.4%~45.5%（未达 95%，需产品决策 PRD 指标分档），完整结果与待真实主机复核清单见 ADR-10 及附件
- 架构文档修订至 V1.3（2026-12-15）：写回实施计划 1.1 的 5 处补充设计决定、Go 1.26、GitHub Actions CI（架构 10.4）、MinIO 自建镜像（ADR-15）与 OpenAPI 生成方式（ADR-16）；第 11 章补登记 ADR-09、ADR-14 ~ ADR-16；同步更新 README 与实施计划依据版本（T0-06）
- 数据库增量同步技术验证（T0-08，ADR-11）：`db-sync` 基于 Debezium 3.7.1.Final 嵌入式引擎实现 MySQL→MySQL、PostgreSQL→PostgreSQL 同构增量同步，按主键幂等 upsert/delete（复合主键、目标列类型映射、HikariCP 连接池、批量大小/提交间隔可配、文件偏移量持久化、`/health` 与 `/status` 延迟接口、`ddlPolicy=ignore|fail` 策略）；新增数据生成/持续写入工具与按主键分桶的行数+哈希校验器 `ChecksumVerifier`、1 小时长跑脚本 `db-sync/scripts/t0-08-longrun.sh`（docker compose：MySQL 8.0 / PostgreSQL 14）及缩短版 Testcontainers 集成测试；1000 万行源表持续写入 1 小时中途重启，校验差异 0，延迟 P50/P95/P99 = 187/985/1150 ms（MySQL）、230/383/471 ms（PostgreSQL），结论与推荐参数见 ADR-11 及附件，运维说明见 `docs/ops/db-sync.md`
- 节点 rclone 属性保留技术验证（T0-09，ADR-12）：固定 rclone v1.76.1（SHA256 校验，不提交二进制）；`node/internal/migration/rclone` 封装参数构造（`--metadata`/`--links`/`--create-empty-src-dirs`/`--s3-upload-cutoff 100M` 等）、remote 配置（local/s3/sftp/smb/NFS 挂载，口令按 rclone obscure 混淆）、rclone rc 客户端、JSON 日志进度解析与 rclone 后属性同步补齐入口（`chown`/`chmod`/`touch`/重建符号链接、S3 CopyObject 元数据 REPLACE）；32 个 Go 测试，覆盖率 95.3%；新增验证环境 `deploy/test/t0-09/`（MinIO 两实例、NFSv4、Samba、OpenSSH SFTP），实跑 11 个代表性组合（本地/NFS/SMB/SFTP 文件组合与 MinIO S3→S3），输出 64 条 PRD 3.10.1 组合清单与组合 × 属性支持矩阵 `docs/adr/attachments/ADR-12-支持矩阵.md`：本地/NFS 文件属性与 MinIO 对象元数据全部保留，SMB/SFTP 源的 POSIX 权限位/属主/符号链接及对象存储类需在 rclone 后补属性同步步骤（门禁通过）；真实四家云对象/文件存储与 NFSv3/Windows SMB 待环境复核；新增 `docs/ops/rclone.md`

- 迭代 0 交付报告（`docs/iterations/iteration-0.md`）：汇总 10 个任务完成情况、文档更新、测试结果（后端单元 70 / 集成 12、前端 29、Go 156 个测试函数、db-sync 54）、五项技术验证门禁结论、按第 8 章需要调整的后续任务与人天估算（约 +7.5 人天）以及需修订 PRD/架构文档的内容清单（未修改 PRD/架构）；迭代末执行 `make openapi` 重新导出 OpenAPI 与前端类型
- 迭代 0 评审决定落地（2026-12-16）：PRD 升至 V1.5（D-03/3.2.2 Agent 短连接按内核能力分档、D-02/3.3/第 8 章云 API 指标依赖与缺失项补齐、ST-06/3.10.2 属性保留与补齐说明）；架构升至 V1.4（4.3/12 Agent 能力分级、4.4 rclone v1.76.1 与属性同步步骤、6.2 云 API 缺失项补齐）；实施计划升至 V1.3（T3-01 ~ T3-07、T3-09、T3-10、T7-10、T7-12 范围与人天调整，合计约 +7.5 人天）；ADR-10 状态与评审决定、ADR 索引、`docs/iterations/iteration-0.md` 评审确认记录同步更新
- 生产环境关闭 OpenAPI 描述：新增 `cma-app` 的 `application-prod.yml`（`springdoc.api-docs.enabled=false`），`dev`/`test`/`it` 与 `make openapi` 导出不受影响；同步更新 `docs/api/README.md`、`docs/ops/configuration.md` 与 ADR-16
- CI 中 Node 升级至 22（`NODE_VERSION: '22'`），开发环境最低 Node 升至 22（README、`scripts/dev-check.sh` 与 `scripts/test/dev-check_test.sh` 同步，新增 Node 20 不通过用例）
- 协作流程调整：按迭代批次提 PR 与触发 CI（每迭代 2 个 PR：任务批次汇总 PR + 迭代收尾报告 PR），迭代内任务在 `feat/iter-N` 分支本地提交与验证；同步更新 `docs/IMPLEMENTATION.md` 第 9 章与 `docs/ops/ci.md` 第 5 节
- 迭代 0 收尾：更新 `docs/iterations/iteration-0.md`、本变更记录；仅新增报告与索引记录，未改动 `docs/REQUIREMENTS.md`、`docs/ARCHITECTURE.md` 与业务代码
- 账号与登录（T1-01，PJ-03）：`cma-auth` 实现用户名密码登录（BCrypt）、访问令牌（HS256 JWT，15 分钟）与刷新令牌（不透明随机串，存 Redis，7 天，刷新时轮换）、退出登录、当前用户查询；连续 5 次密码错误锁定 15 分钟（`app_user.failed_attempts` + V1 的 `locked_until`，V2 脚本 `V2__auth_login.sql`），锁定到期自动解锁；邮箱在租户内唯一，跨租户重名时登录须指定 `tenantId`（`40001`）；账号不存在与密码错误返回同一提示；`SecurityConfig` 放行登录、刷新、退出并挂载令牌认证过滤器；新增配置 `cma.auth.jwt-secret`（环境变量 `CMA_JWT_SECRET`，必填，至少 32 字节，缺失时启动失败）、`cma.auth.access-token-ttl`、`cma.auth.refresh-token-ttl`；`cma-platform` 新增全局 `UuidTypeHandler`（MyBatis 未内置 UUID 类型处理器，经 `mybatis-plus.type-handlers-package` 注册）；父 pom 接入 JaCoCo 覆盖率报告（验证第 4 章覆盖率要求，只生成报告不阻断构建）；单元测试 cma-auth 43 个、`UuidTypeHandler` 3 个，集成测试 `AuthIT` 12 个；`OpenApiExportTest` 为带依赖的控制器登记桩 Bean

### 安全

- 升级 Spring Boot 3.5.14、Spring AI 1.1.6、PostgreSQL JDBC 42.7.12、MinIO 8.6.0，并覆盖 Tomcat、Netty、Spring Framework、Spring Data、Jackson、gRPC、protobuf、BouncyCastle、Kafka、Jetty 等传递依赖版本，修复 Trivy 检出的 HIGH / CRITICAL 漏洞；须大版本升级才能修复的 6 个登记于 `.trivyignore`，2027-03-14 复查（T0-02）
- db-sync 升级 Debezium 2.7.3.Final → 3.7.1.Final，移除 Kafka/Guava/protobuf 等旧依赖覆盖，仅保留 Jackson 2.21.7、lz4-java 1.11.4、snappy-java 1.1.10.9、Jetty 12.0.36 四组修复覆盖；`.trivyignore` 删除 Jetty 9.4 的 `CVE-2026-2332`、`CVE-2026-10050` 两条豁免；Trivy HIGH/CRITICAL 扫描通过（T0-08）

### 修复

- 未配置模型密钥时控制台无法启动：模型接入改由 `CMA_AI_PROVIDER` 控制，默认 `none`（T0-04）
- 修复首次 lint 发现的 ESLint 2 处、Checkstyle 4 处、golangci-lint 2 处问题（T0-02）
- 固定 maven-surefire-plugin 3.4.0，使 ArchUnit 测试实际执行（skeleton-build）
