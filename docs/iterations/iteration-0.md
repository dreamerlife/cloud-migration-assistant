# 迭代 0 交付报告

| 项 | 内容 |
|---|---|
| 迭代 | 0：工程基础与技术验证 |
| 周期 | 2026-12-14 ~ 2026-12-15 |
| 退出标准 | 5 项技术验证全部有结论并写入 ADR；CI 在合并请求上自动运行并通过 |
| 结论 | 通过（退出标准满足：ADR-09 ~ ADR-13 已分别记录 5 项技术验证结论；CI 在 PR #12 ~ #15 与 main 自动运行并通过 `ci-ok`。门禁评审：T0-06、T0-08 通过；T0-09 按门禁采用补齐方案后通过；T0-10 有条件通过；T0-07 的 eBPF 模式通过、无 eBPF 内核的轮询回退模式短连接捕获率未达标，按第 8 章列入下迭代调整，见第 4 节；2026-12-16 用户评审确认通过，见第 5 节） |

## 1. 任务完成情况

| 任务 | 状态 | 说明 |
|---|---|---|
| T0-01 开发环境脚本 | 已完成 | `make dev-check` 检查 JDK 21、Maven、Go、Node、Docker、protoc 及插件；README 写明 JAVA_HOME 与 PATH；`make verify` / `make build` / `make help`；脚本测试 21 个用例 |
| T0-02 CI 流水线 | 已完成 | GitHub Actions（ADR-14）：lint、单元/集成测试、Trivy 漏洞扫描与 SBOM、多架构镜像构建，`ci-ok` 分支保护生效（PR #2 验证测试失败阻断合并）；`.trivyignore` 登记 6 条须大版本升级的漏洞；PR #3 依赖漏洞修复并推送 4 个镜像到 GHCR |
| T0-03 protoc 代码生成 | 已完成 | Java 由 protobuf-maven-plugin 生成、Go 由 `make proto` 生成，均不入库；Go 1.26 修复 gRPC 依赖漏洞；PR #4 |
| T0-04 后端基础 | 已完成 | 全局异常处理与错误码表（`docs/api/errors.md` 定稿 21 个错误码）、分页、UUIDv7、Flyway V1、Testcontainers 基座；MinIO 改为官方源码自建镜像（ADR-15）；PR #5 |
| T0-05 前端基础 | 已完成 | 请求封装与错误提示、Pinia 令牌存储、路由守卫、`v-perm`、Element Plus/ECharts 拆包；springdoc 导出 OpenAPI 与 `make openapi` 生成前端类型（ADR-16）；Vitest 29 用例、覆盖率 96.4%；PR #8 |
| T0-06 技术验证 1：节点 ↔ 控制台 gRPC 双向流 | 已完成 | gRPC 双向流 over mTLS、经负载均衡 443 TLS 直通、HTTP CONNECT 代理、指数退避重连；控制台 `NodeService.Connect` 最小服务端与会话注册表；docker compose 验证环境实测 **1000/1000** 次断线重连恢复（P50 1076.9 ms、P95 8330.1 ms、最大 8609.5 ms）；结论见 ADR-09 及附件；PR #10 |
| T0-07 技术验证 2：Agent 短连接采集 | 已完成 | `/proc/net/tcp{,6}` + `sock_diag` 1 秒轮询、内核 ≥ 4.18 CO-RE eBPF 补充（3/4 参数 tracepoint 自适应、失败自动回退并上报能力）、CPU ≤ 2% / 内存 ≤ 100 MB 自限；41 个测试函数覆盖率 95.2%（Linux 90.3%）；Docker 代表性矩阵 19 个发行版/架构组合 eBPF 模式 CPU 平均 1.34% ~ 1.90%、RSS 峰值 18.29 ~ 56.23 MB、短连接捕获率 100%，Ubuntu 24.04 ARM64 1 小时长跑 CPU 平均 1.59%、RSS 峰值 23.26 MB；轮询回退模式捕获率 41.4% ~ 45.5%（未达 95%，见第 4 节）；ADR-10 及附件；PR #15 |
| T0-08 技术验证 3：db-sync 增量同步 | 已完成 | Debezium 3.7.1.Final 嵌入式引擎（MySQL 8.0→8.0、PostgreSQL 14→14），按主键幂等 upsert/delete、偏移量持久化、DDL 策略、状态端口、64 桶主键分段哈希校验器；1000 万行源表各 100 TPS 持续写入 1 小时并中途重启，校验差异 0，延迟 P50/P95/P99 = 187/985/1150 ms（MySQL）、230/383/471 ms（PostgreSQL），P95 ≤ 5 s 门禁通过；54 个测试（52 单元 + 2 Testcontainers 集成），core 覆盖率 93.2%、总体 80.3%；升级 Debezium 并删除 `.trivyignore` 中 Jetty 两条豁免；ADR-11 及附件；PR #14 |
| T0-09 技术验证 4：rclone 属性保留 | 已完成 | 固定 rclone v1.76.1（SHA256 校验）；`node/internal/migration/rclone` 封装参数/remote/进度/rc/属性补齐，32 个测试覆盖率 95.3%；实跑 11 个代表性组合，输出 PRD 3.10.1 全部 64 条组合 × 属性支持矩阵：本地/NFS 文件属性与 MinIO 对象元数据全部保留，SMB/SFTP 源权限位/属主/符号链接与对象存储类需在 rclone 后补属性同步步骤（门禁通过，补齐方案已封装）；ADR-12 及支持矩阵附件；PR #13 |
| T0-10 技术验证 5：四云只读 API | 已完成 | 阿里云、华为云、腾讯云、天翼云 D-02 接口清单/权限策略/限流值调研（ADR-13 附件，查询日期 2026-12-15）与四份最小只读策略 JSON（`docs/delivery/permissions/`）；统一 Provider/资源与监控模型/能力声明/限流/重试 3 次/分页/脱敏与四云适配，60 个测试覆盖率 84.4% ~ 95.2%；2026-12-15 使用只读 AK 完成四云冒烟实测（阿里云 cn-hangzhou、华为云 cn-north-1、腾讯云 ap-guangzhou、天翼云长沙42 资源池 200000002401），接口可达与签名通过；缺失项写入 ADR-13 与 PRD 标注清单；PR #12 |

## 2. 文档更新

| 文档 | 变更 |
|---|---|
| `database/schema.md`、`database/changelog.md` | 迭代 0 无新增 Flyway 脚本，V1（22 张表）保持不变 |
| `api/errors.md` | T0-04 定稿 21 个错误码；`ErrorCodeDocTest` 校验文档与 `ErrorCode` 一致 |
| `api/endpoints.md` | 迭代 0 未实现 REST 接口，16 组接口状态仍为"计划" |
| `api/openapi.json`、`web/src/api/generated/schema.d.ts` | 迭代末执行 `make openapi` 重新导出（`paths`/`components` 为空，与当前无 REST 接口一致；前端类型同步生成） |
| `protocol/node-v1.md` | T0-03 生成协议基线；T0-06 修正 `TaskControl`/`AgentReport` 字段表；迭代 0 无字段追加（T0-07 能力字段建议在 T3-01 追加） |
| `adr/` | 新增并登记 ADR-09（节点长连接传输方案）、ADR-10（Agent 短连接采集方式）、ADR-11（数据库增量同步方案）、ADR-12（rclone 属性保留补齐方案）、ADR-13（四云 API 数据可得性）；新增 ADR-14（CI 平台）、ADR-15（MinIO 镜像）、ADR-16（OpenAPI 与前端类型生成）；各 ADR 附件与索引已更新 |
| `ops/configuration.md` | 补齐：控制台环境变量与固定配置（T0-04/T0-06）、MinIO 自建镜像说明、节点配置（T0-06）、四云只读采集环境变量（T0-10）、`cma-agent` 启动参数（T0-07） |
| `ops/deployment.md`、`ops/ci.md`、`ops/db-sync.md`、`ops/rclone.md` | 登记 db-sync 状态端口 18080 与组件端口；CI 流程与豁免规则；db-sync 运行/任务规格/偏移量/长跑脚本；rclone 版本/参数/remote/属性同步步骤 |
| `delivery/permissions/` | 新增四家云最小只读权限策略 JSON（阿里云 RAM、华为云 IAM、腾讯云 CAM、天翼云 IAM） |
| `CHANGELOG.md` | 逐合并请求记录迭代 0 全部变更（含迭代报告条目） |
| `docs/iterations/iteration-0.md` | 本报告 |

## 3. 测试结果

| 类型 | 数量 | 通过 | 覆盖率 |
|---|---|---|---|
| 后端单元（JUnit 5） | 70 | 70 | 未统一汇总全量覆盖率；已记录：`cma-node-gateway` domain 层 100%、app/infra 按 ADR-09（其余模块按各任务记录） |
| 后端集成（`*IT`，Testcontainers） | 12 | 12 | — |
| 前端（Vitest + jsdom） | 29 | 29 | 语句/行 96.4%，分支 87.32% |
| 节点（Go test，31 个测试文件、156 个测试函数） | 156 | 156（默认配置；live eBPF 与只读云冒烟测试默认跳过） | `collectors/agent` 95.2%、`collectors/cloud` 95.2%、`aliyun` 86.6%、`huawei` 84.4%、`tencent` 88.3%、`ctyun` 85.0%、`migration/rclone` 95.1%、`session` 87.5%、`whitelist` 88.9%、`vault` 65.4% |
| db-sync（Java 21） | 54（52 单元 + 2 Testcontainers 集成） | 54 | JaCoCo：`core` 93.2%、总体 80.3% |
| 开发脚本测试（`make test-scripts`） | 21 | 21 | — |

技术验证实测记录（均可通过脚本复现）：

- **T0-06**：`deploy/test/t0-06/` + `node/test/results/t0-06-*.json`，1000/1000 次断线重连恢复，TLS 直通/终止、负载均衡空闲超时、代理 HTTP/2 表现与 keepalive 建议见 ADR-09 及其附件。
- **T0-07**：`deploy/test/t0-07/` + `node/test/results/t0-07/`，19 个发行版/架构组合（Docker 代表性矩阵，共享宿主机内核 6.10.11-linuxkit）+ Ubuntu 24.04 ARM64 1 小时长跑；结果见 ADR-10 及附件，真实主机复核清单见第 4 节。
- **T0-08**：`db-sync/scripts/t0-08-longrun.sh` + `db-sync/results/`，MySQL/PostgreSQL 各 1 小时长跑（1000 万行、100 TPS 混合写、中途重启），差异 0、延迟 P95 ≤ 5 s；CI 保留缩短版 Testcontainers 集成测试。
- **T0-09**：`deploy/test/t0-09/` + `node/test/results/t0-09-results.json`，11 个代表性组合实跑 + 64 条 PRD 3.10.1 组合支持矩阵，见 ADR-12 及附件。
- **T0-10**：`node/internal/collectors/cloud/smoke`（`CMA_CLOUD_REAL_TEST=1`），四云只读 AK 冒烟实测；接口清单/策略/限流见 ADR-13 及附件。
- **CI**：PR #12 ~ #15 均通过 `ci-ok`；main 最新 run（`a2779a0`，run 49500212726）全部检查通过（T0-07 与 T0-10 首次运行遇 Maven Central 429，按规则重跑一次通过）。

## 4. 遗留问题与下迭代调整

### 4.1 五项技术验证门禁结论汇总

| 风险 / 门禁 | 任务 | 结论 | 关键验证数据 | 后续处理 |
|---|---|---|---|---|
| gRPC 长连接经客户代理不稳定 | T0-06 | **通过** | 代理环境下 1000/1000 次断线重连全部恢复；负载均衡采用 TLS 直通；心跳 30 秒、离线判定 90 秒、空闲超时 ≥ 60 秒；代理无需支持 HTTP/2 | 无需评估 WebSocket 备选；T1-08、T1-09 按 ADR-09 实现（含节点 gRPC keepalive 建议值） |
| Agent 资源占用或短连接捕获率不达标 | T0-07 | **附条件 / 部分未通过**：eBPF 模式通过；无 eBPF 内核的轮询回退模式捕获率未达标 | eBPF 模式 19 个组合 CPU 平均 1.34% ~ 1.90%、RSS 峰值 18.29 ~ 56.23 MB、5 秒内捕获率 100%；1 小时长跑 CPU 平均 1.59%、RSS 峰值 23.26 MB。轮询回退模式 CPU 0.63% ~ 0.94%、RSS 9.06 ~ 45.89 MB 达标，但 < 1 秒短连接捕获率仅 41.4% ~ 45.5%（< 95%，1 秒轮询的固有上限） | 按第 8 章"未通过时"：改为仅采集长连接或按内核能力分档调整 PRD 指标；不直接修改 PRD，调整清单见 4.2/4.3 |
| db-sync 增量一致性或延迟不达标 | T0-08 | **通过** | 1000 万行源表、100 TPS 混合写入 1 小时并中途重启：校验差异 0；延迟 P95 = 985 ms（MySQL）/ 383 ms（PostgreSQL），均 ≤ 5 s | 无需改用 Debezium + Kafka Connect；迭代 8 不增加 5 人天 |
| rclone 属性保留不满足 ST-06 | T0-09 | **通过（按门禁补齐）**：rclone 单独对 SFTP/SMB 源与对象存储类不满足 ST-06，已采用"rclone + 属性同步步骤" | 本地/NFS 文件属性（mtime、空目录、权限位、属主、符号链接、硬链接）与 MinIO 对象元数据（Content-Type/Encoding/Cache-Control/Disposition、自定义元数据）保留；SMB/SFTP 源权限位/属主/符号链接及对象存储类需补齐步骤；11 个代表性组合实跑、64 条组合矩阵 | 按第 8 章"未通过时"已给出补齐方案并封装入口（ADR-12）；T7-10/T7-12 实现补齐步骤并在真实环境复核 |
| 云 API 拿不到 D-02 所需数据 | T0-10 | **通过（有条件）** | 四云 D-02 资源/监控接口清单、限流值、最小只读策略样例完成；四云真实只读 AK 冒烟实测可达/签名通过；腾讯 COS 桶对象数/容量/存储类型、天翼云 ZOS 桶统计、内存/磁盘指标依赖监控 Agent 等缺失项明确 | 缺失项按第 8 章改由主机内采集（D-01/D-03）或客户导入补齐；PRD 标注清单见 4.3 |

### 4.2 需要调整的后续任务（按第 8 章"未通过时"；人天为估算，待迭代 0 评审核定）

| 来源门禁 | 后续任务 | 调整内容 | 原人天 | 人天变化 |
|---|---|---|---|---|
| T0-07 | T3-01 Agent 程序 | 按内核能力分档：eBPF 可用系统保持 1 秒轮询 + eBPF 短连接采集；无 eBPF 内核仅采集长连接（或按修订后的 PRD 指标），随首次上报 `Capabilities` 与回退原因，主机标记"依赖不完整" | 5 | +1 |
| T0-07 | T3-02 Agent 安装 | 安装前用 `cma-agent --capabilities` 探测；对无法启用 eBPF 的系统统计/标记并按产品策略自动改用无代理采集 | 3 | +0.5 |
| T0-07 | T3-03 Agent 接入 | `AgentService` 接收 Agent 能力上报（协议字段仅追加），按能力展示与存储，配合主机标记"依赖不完整" | 2 | +0.5 |
| T0-09 | T7-10 属性保留与不迁移项 | 实现 rclone 后属性同步步骤：传输前生成 `SourceManifest`（SSH/SFTP/WinRM），rclone 后执行 `AttributeSyncer.FixFile`（chown/chmod/touch/重建符号链接）与 `FixObjectMetadata`（S3 CopyObject REPLACE 补齐 Content-*、自定义元数据、存储类）；SMB/Windows 不可获取项列入提示或不迁移项 | 3 | +1 |
| T0-09 | T7-12 校验 | 属性校验以 `SourceManifest` 为期望值；文件→对象启用 `--s3-directory-markers` 时忽略 `/` 结尾的目录标记对象；大对象元数据修复后 ETag 变化处理 | 2 | +0.5 |
| T0-10 | T3-04 ~ T3-07 云 API 同步 | 复用 `collectors/cloud` 的 `Capabilities`/`Supplements` 上报缺失项，按地域/资源池循环；缺失项写入同步结果供客户导入/主机采集补齐；华为云建议显式设置 `HUAWEI_PROJECT_ID`；天翼云确认目标资源池已开通产品 | 各 3 | 各 +0.5（合计 +2） |
| T0-10 | T3-09 资产清单导入 | 扩展导入数据以补齐缺失统计：对象存储桶清单/对象数/容量/存储类型、缺失监控数据等 | 3 | +1 |
| T0-10、T0-07 | T3-10 前端清单导入/采集任务页 | 展示 Agent 能力与回退提示、云 API 缺失项与补齐来源（主机内采集/客户导入） | 3 | +1 |

> 合计估算增加约 7.5 人天（T0-07 约 +2、T0-09 约 +1.5、T0-10 约 +4）。T0-08 门禁通过不触发 Kafka Connect 方案，迭代 8 不增加 5 人天；T0-06 门禁通过不触发 WebSocket 方案，T1-08/T1-09 按 ADR-09 推进。上述估算未写入 `docs/IMPLEMENTATION.md` 的任务表，待评审确认后由维护人更新。

### 4.3 需要修订 PRD / 架构文档的内容清单（只列出，未修改）

| 文档 / 位置 | 建议修订内容 | 来源 |
|---|---|---|
| PRD D-03、3.2.2 | 按内核能力分档承诺：eBPF 可用内核（≥ 4.18 且具备 BTF 与权限）承诺 5 秒内短连接捕获率 ≥ 95%；无 eBPF 内核（如 CentOS 7/RHEL 7 3.10、无 BTF 内核）退回 1 秒轮询，仅承诺长连接采集或按分档指标承诺，并明确"依赖不完整"标记；补充采样频率与 CPU ≤ 2% / 内存 ≤ 100 MB 自限口径 | T0-07 |
| PRD D-02、3.3、第 8 章 | 内存、磁盘（及部分网络）监控指标依赖云主机内监控 Agent/VMTools（阿里云云监控 Agent、华为云 Telescope、腾讯云 CVM 监控组件、天翼云 UVP VMTools），未安装时由主机内采集（D-01/D-03）补齐；腾讯云 CPU 基础指标使用 `BaseCpuUsage` | T0-10 |
| PRD D-02 | 腾讯云 COS 无直接获取桶对象数/容量/存储类型 API，需客户导入或后续版本补齐；天翼云 ZOS 桶对象数/容量需客户导入或后续补齐且需目标资源池开通 ZOS；阿里云首版负载均衡仅含 CLB，ALB/NLB 由客户导入或后续扩展；监控粒度/保留期以各云文档为准，首版按单地域/资源池同步，跨地域需逐地域执行 | T0-10 |
| PRD ST-06、3.10.1、3.10.2 | 注明 SMB/SFTP 源不暴露 POSIX 权限位/属主/符号链接，需源端清单 + rclone 后属性同步步骤补齐；文件→对象以目录标记对象保留空目录，ST-09 校验需忽略 `/` 结尾目录标记对象；四家云对象存储类（标准/低频）映射待真实环境复核 | T0-09 |
| 架构 4.3 采集节点内部结构、12 技术风险 | 补充 Agent 能力分级与回退口径：无 eBPF 内核仅轮询/长连接，能力字段随 Agent 上报、主机标记"依赖不完整"（与 PRD 调整同步） | T0-07 |
| 架构 4.4 迁移执行节点内部结构 | 补充 rclone 固定版本 v1.76.1 及 rclone 后置属性同步步骤（`SourceManifest` + `AttributeSyncer`）；校验按清单比对与忽略目录标记对象 | T0-09 |
| 架构 4.3/6.2 云 API 同步 | 标注云 API 缺失项（云监控 Agent 依赖、腾讯 COS/天翼 ZOS 桶统计、ALB/NLB 范围等）由主机内采集或客户导入补齐，同步结果携带 `Capabilities`/`Supplements` | T0-10 |

### 4.4 其他遗留问题与下迭代注意事项

- **待真实主机/镜像复核（T0-07）**：RHEL 7/8/9、银河麒麟 V10、统信 UOS 20 无公开官方镜像，需用户提供真实主机或镜像；建议补充真实内核复核 CentOS 7（3.10 轮询回退）、Ubuntu 18.04（4.15）、RHEL 8/Rocky/Alma（4.18 BTF）、openEuler、Debian 10 与 x86_64 原生主机。T0-07 矩阵为 Docker 容器（共享 Docker Desktop 内核 6.10.11-linuxkit），不等同真实主机内核；1 小时长跑单秒最大 CPU 10.89% 为 GC/事件处理瞬态尖峰，平均 1.59% 达标，需在真实主机确认。
- **待真实环境复核（T0-09）**：四家云对象存储/文件存储测试桶与挂载点、NFSv3 源（Linux 宿主）、Windows SMB 测试机、对象存储类映射（MinIO 不支持 `STANDARD_IA`）；Docker Desktop 不支持 NFSv3 客户端挂载与 CIFS 挂载，SMB 以 rclone 原生后端验证。
- **待复核（T0-10）**：当前实测账号对应地域/资源池基本为空，非空分页、14 天真实监控数据点（尤其腾讯云）待有资源时复跑 `TestRealReadOnlySmoke`；最小只读策略尚未用子账号实际绑定验证；天翼云 ZOS 在长沙42 未开通；限流值未主动触发验证，文档未标注接口按保守 5 QPS。
- **T0-08 后续（T8-04）**：DDL/TRUNCATE 同步策略与割接配合、`kill -9` 崩溃点重放、JSON/BLOB/枚举等类型与多表高并发需在生产化阶段补充；当前仅同构 DML。
- **T0-06 后续（T1-08/T1-09）**：节点 gRPC keepalive（`Time=30s`、`Timeout=10s`、`PermitWithoutStream=true`）与控制台放行参数按 ADR-09 建议接入。
- **CI 与依赖**：`.trivyignore` 剩余 4 条（Spring Framework 3 条、MCP SDK 1 条），2027-03-14 复查；CI 中 Node 20 已过官方支持期，可评估升级 22/24；Maven Central 429 在 T0-07/T0-10 首次 CI 出现，频繁时考虑配置 Maven 镜像或重试；db-sync 的旧 `org.lz4:lz4-java` 覆盖已随 T0-08 升级清理。
- **待用户决定**：4.2 的后续任务调整与人天估算、4.3 的 PRD/架构修订清单需迭代 0 评审确认；确认后再更新 `docs/IMPLEMENTATION.md` 与发起 PRD/架构修订。

## 5. 迭代 0 评审确认（2026-12-16）

| 事项 | 评审决定 | 落地位置 |
|---|---|---|
| 迭代 0 验收 | 接受本报告并关闭迭代 0；迭代 1 暂不开始 | 本节记录 |
| T0-07 门禁方案 | 采用方案 A（按内核能力分档）：eBPF 可用内核承诺 5 秒内短连接捕获率 ≥ 95%；无 eBPF 内核回退轮询仅承诺长连接采集并标记"依赖不完整" | PRD V1.5（D-03、3.2.2、第 8 章验收说明）、架构 V1.4（4.3、12）、ADR-10 评审决定 |
| 后续任务调整 | 同意第 4.2 节估算约 +7.5 人天并纳入实施计划：T3-01 6、T3-02 3.5、T3-03 2.5、T3-04 ~ T3-07 各 3.5、T3-09 4、T3-10 4、T7-10 4、T7-12 2.5；T0-08 不触发 Kafka Connect | `docs/IMPLEMENTATION.md` V1.3（第 2、3、8 章） |
| PRD / 架构修订 | 同意按第 4.3 节清单修订：PRD 升至 V1.5、架构升至 V1.4（仅按清单修订） | `docs/REQUIREMENTS.md`、`docs/ARCHITECTURE.md` |
| 后续小事项 | 生产环境关闭 `/v3/api-docs`；CI 中 Node 升级到 22；Maven 429 频繁时再配置镜像/重试；T0-10 钥匙串 AK 清理 | `application-prod.yml`、`ci.yml`、本文档与交接文档 |
| 真实环境复核 | T0-07/T0-09/T0-10 待真实主机、云资源与账号按第 4.4 节在相应迭代前提供 | 沿用第 4.4 节清单 |
