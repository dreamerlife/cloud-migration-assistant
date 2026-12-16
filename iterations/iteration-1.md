# 迭代 1 交付报告

| 项 | 内容 |
|---|---|
| 迭代 | 1：平台底座 |
| 周期 | 2026-12-16 ~ 2026-12-16 |
| 退出标准 | 四个角色登录后可执行与不可执行的操作与 PRD 2.1 完全一致；节点在控制台显示在线并能收到测试任务 |
| 结论 | 有条件通过：T1-01 ~ T1-12 及收尾安全任务 #14 全部完成，角色权限矩阵、节点注册/会话与在线状态展示均有自动化验证；退出标准中「节点收到测试任务」的任务下发链路属 T2-07（依赖 T1-08，迭代 2 范围），迭代 1 只完成会话层 `ConsoleMessage` 接收回调，尚未端到端验证，见第 4 节 |

## 1. 任务完成情况

| 任务 | 状态 | 说明 |
|---|---|---|
| T1-01 账号与登录 | 已完成 | `cma-auth` 实现邮箱密码登录（BCrypt）、HS256 访问令牌（15 分钟）、Redis 刷新令牌（7 天、刷新轮换）、退出与当前用户；连续 5 次失败锁定 15 分钟（V2 增加 `failed_attempts`）；跨租户同邮箱登录须带 `tenantId`；`AuthIT` 12 个，覆盖率 domain / app / api 100%、infra 67.7%；PR #19 |
| T1-02 多租户隔离 | 已完成 | `TenantContextFilter`、MyBatis-Plus 租户插件（默认拦截、显式放行）、`TenantAwareDataSource` 连接会话参数 `app.tenant_id`、`ObjectPathGuard` 对象路径前缀校验；`TenantIsolationIT` 6 个（含遍历全部 GET 接口不泄露其他租户数据、缺省会话参数、FORCE RLS 作用到表属主）；**用户决定启用 FORCE RLS，任务 #14 落地 V6 迁移**；PR #19 |
| T1-03 权限 | 已完成 | `@RequirePerm`、`PermissionInterceptor`、`ProjectRoleResolver` / `ProjectRoleContext`、`CustomerScope`（未定版 `40303`）；`PermissionIT` 5 个，按 PRD 2.1 生成 4 角色 × 8 权限码逐接口校验，非成员全拒；PR #19 |
| T1-04 项目 | 已完成 | 创建（创建人成为项目经理）、列表、详情、编辑、归档、取消归档；归档后写接口统一 `40302`、归档停止未结束采集任务；`ProjectIT` 9 个；采集任务状态词表待 T2-07 定稿；PR #19 |
| T1-05 成员 | 已完成 | 按账号邀请、按邮箱邀请客户（7 天一次性令牌 + 邀请邮件）、修改角色、移除；项目至少保留一名项目经理（`40901`）；Flyway `V3__member_invitation.sql`；`MemberIT` 8 个；未配置 SMTP 时返回邀请链接由项目经理手工转发；PR #19 |
| T1-06 审计 | 已完成 | Flyway `V4__audit_log.sql` 增加 `project_id` 与索引、预建月分区；`AuditService`、`AuditQueryService`、`AuditPartitionMaintainer`、`AuditController`（查询与 CSV 导出，导出写 `EXPORT` 审计）；登录、接受邀请、项目与成员操作已接入；`AuditIT` 11 个；PR #19 |
| T1-07 文件存储 | 已完成 | `MinioObjectStore` 实现收紧后的 `ObjectStore`（`put/get/delete` 显式项目与路径前缀校验，跨租户/跨项目 `40301`，缺租户 `40101`，对象不存在 `40401`）；`ObjectStoreIT` 5 个，storage 包覆盖率 70.2%；HTTP 上传/下载接口留待 T3/T5/T7 接入；PR #19 |
| T1-08 节点网关 | 已完成 | Flyway `V5__node_registration.sql`；内置 CA（EC P-256，显式配置优先，生产禁用自动生成）、注册令牌（24 小时单次）、CSR 换 1 年期证书、gRPC Connect 服务端、握手鉴权、心跳 90 秒离线判定、按 `(node_id, seq)` 幂等账本、流内证书续签、离线会话与账本清理；`NodeIT` 8 个；权限码 `TASK` / `WORKBENCH`；修复显式配置 CA 的 EC 算法名与 issuer DN 编码缺陷；PR #19 |
| T1-09 节点会话 | 已完成 | `certkit`、`register` 与 `session`：Hello/Welcome、30 秒心跳、指数退避重连、HTTP CONNECT 代理、gRPC keepalive、证书续签；心跳/握手/续签 `seq = 0`，业务上报序号由调用方提供；`deploy/test/t1-09/` 实测注册后 2 秒上线、控制台重启后 **8 秒**恢复（标准 ≤ 60 秒）、心跳账本 0 行；Go 覆盖率 session 86.9%、certkit 80.6%、register 84.0%；PR #19 |
| T1-10 本地上报队列 | 已完成 | `node/internal/buffer` SQLite（WAL、单连接）缓存断连上报，入队时持久化分配序号（水位存 `queue_meta.last_seq`），保留 7 天、按 Ack 前缀删除、按序号续传；完成标准测试 `TestOffline24HoursThenResumeDeliversEverything` 模拟断网 24 小时并重启后完整不重复送达；Go 覆盖率 84.0%；PR #19 |
| T1-11 前端登录页与项目设置 | 已完成 | 登录页（跨租户邮箱租户提示）、受邀设置密码页、项目列表与创建、项目设置（信息 / 成员 / 权限矩阵）、`AppLayout` 真实菜单与项目切换、会话恢复与令牌单飞刷新；归档只读与客户仅已定版口径修正；Vitest 77 个（T1-11 时点；全量 98 个）、覆盖率 96.5%；未做浏览器端到端联调；PR #19 |
| T1-12 前端采集节点管理 | 已完成 | 采集任务页「采集节点」页签：生成注册命令（令牌 + 命令复制）、节点列表（模式、版本、在线状态、最后心跳、证书到期、最后序号、注销）；新增 `GET /api/v1/projects/{projectId}/nodes/registration-info` 与 `GET /api/v1/stream/nodes`（SSE，2 秒比对、5 秒内刷新、15 秒保活、单连接 5 分钟、单项目上限 20）；`NodeIT` 新增 2 个；compose/Helm 补 gRPC 暴露与接入地址配置；PR #19 |
| 任务 #14 FORCE RLS（用户决定） | 已完成 | Flyway `V6__force_row_level_security.sql`：新增不启用 RLS 的 `node_directory`（握手解析租户、回填已有节点），18 张业务表重建 `tenant_isolation` 策略（`missing_ok` + `nullif`）并启用 FORCE；节点注册、握手、gRPC 每条回调、SSE 推送、账本清理与集成测试逐项建立租户上下文；`TenantContext` 新增 `callAs`/`runAs`；`DatabaseIT`/`TenantIsolationIT` 补充 FORCE 与表属主约束用例；PR #19 |

## 2. 文档更新

| 文档 | 变更 |
|---|---|
| `database/schema.md`、`database/changelog.md` | V2 ~ V6 全部同步：登录失败计数；`invitation`；`audit_log` 分区与索引；`node` 扩展字段、`node_registration_token`、`node_upload`；V6 `node_directory`、18 张表 FORCE RLS 与策略修订、无租户路径与运维限制 |
| `api/endpoints.md`、`api/README.md`、`api/openapi.json`、`web/src/api/generated/schema.d.ts` | 认证、项目与成员、节点、审计共 19 个路径状态改为「已实现」并补齐请求/响应与错误说明；迭代末执行 `make openapi` 重新导出（与提交版本一致，无新增差异） |
| `protocol/node-v1.md` | 会话流程定稿（Hello/Welcome、心跳、Ack、离线判定、mTLS、重连）；补「序号语义（T1-09）」「证书续签（T1-08、T1-09）」；追加 `CertRenewRequest` / `CertRenewResponse` 字段表 |
| `adr/` | 无新增 ADR；`ADR-09-节点长连接传输方案.md` 补 T1-09 变更记录（keepalive 参数落地、序号语义、证书续签、联调结论）；沿用 ADR-12/14/15/16 的结论 |
| `ops/configuration.md`、`ops/deployment.md` | 新增 `CMA_JWT_SECRET`、邮件 `CMA_MAIL_*` / `SPRING_MAIL_*`、节点 CA（`CMA_NODE_CA_*`、生产禁用自动生成）、`CMA_NODE_SWEEP_INTERVAL_MS`、`CMA_NODE_PUBLIC_GRPC_ADDR`、`CMA_NODE_STREAM_*`、注册命令参数与本地队列口径；部署手册补节点 CA、`CMA_PROFILE=prod`、节点安装与备份要求（含 FORCE RLS 下备份恢复须用超级用户） |
| `IMPLEMENTATION.md` 附录 B、`CHANGELOG.md` | 附录 B 写入 T1-01 ~ T1-12 完成记录、批次 PR #19 与 T1-02 FORCE RLS 决策；CHANGELOG 逐任务记录功能、修复、安全加固与验证数据 |
| `iterations/iteration-1.md` | 本报告 |

## 3. 测试结果

| 类型 | 数量 | 通过 | 覆盖率 |
|---|---|---|---|
| 后端单元（JUnit 5） | 407 | 407 | 行覆盖率：`cma-common` 86.8%、`cma-platform` 70.1%、`cma-auth` 82.0%、`cma-project` 97.6%、`cma-node-gateway` 88.3%（排除 protobuf 生成代码）、`cma-assessment` / `cma-ai` 100%、`cma-app` 75.0%；领域层：`cma-auth` / `cma-node-gateway` 100%、`cma-project` 92.5% |
| 后端集成（`*IT`，Testcontainers） | 77 | 77 | —（`AuthIT` 12、`AuditIT` 11、`ProjectIT` 9、`ApiConventionIT` 8、`MemberIT` 8、`NodeIT` 8、`TenantIsolationIT` 6、`PermissionIT` 5、`ObjectStoreIT` 5、`DatabaseIT` 3、`StorageIT` 1、`HealthIT` 1） |
| 前端（Vitest + jsdom） | 98（14 个测试文件） | 98 | 语句/行 96.4%，分支 90.09%，函数 92.7% |
| 节点（Go test，36 个测试文件、200 个测试函数） | 200 | 200（live eBPF / 只读云冒烟默认跳过） | `buffer` 84.0%、`certkit` 80.6%、`register` 84.0%、`session` 86.9%、`collectors/agent` 95.2%、`collectors/cloud` 95.2%、`migration/rclone` 95.1% 等 |
| db-sync（Java 21） | 54 | 54 | 未改动（T0-08 基线：core 93.2%、总体 80.3%） |
| 开发脚本测试（`make test-scripts`） | 22 | 22 | — |

可复现验证记录：

- **T1-09 端到端联调**：`deploy/test/t1-09/run-e2e.sh`（openssl CA、mTLS、prod profile），结果 `deploy/test/t1-09/e2e-result.json`：注册后 2 秒上线、控制台重启后 8 秒重新握手恢复、`HEARTBEAT` 账本 0 行。
- **T1-10 断网 24 小时**：`TestOffline24HoursThenResumeDeliversEverything`（48 条、每 30 分钟一条模拟断网并在期间重启节点，恢复后按序号完整、不重复送达、零丢弃）。
- **T1-11 / T1-12 权限口径**：`PermissionIT` 4 角色 × 8 权限码矩阵、`NodesPanel.test.ts` / `project/index.test.ts` 按角色和归档状态渲染断言；前端未做浏览器端到端联调。
- **任务 #14**：`DatabaseIT` 校验 18 张业务表 `relforcerowsecurity = true` 且 `node_directory` 不启用 RLS；`TenantIsolationIT` 校验缺省会话参数按无权限处理、表属主同样受 FORCE 约束。
- **CI**：批次 PR [#19](https://github.com/dreamerlife/cloud-migration-assistant/pull/19) 首次运行（run 49755282763）因 Trivy 检出 `golang.org/x/net` v0.62.0 的 2 个 HIGH 漏洞失败，升级至 v0.64.0 后重跑通过 `ci-ok`（run 49756862577）；合并后 main 提交 `636768e` 的 `ci-ok` 通过（run 49758596005）。

## 4. 遗留问题与下迭代调整

| 项 | 说明 | 归属 |
|---|---|---|
| 退出标准「节点收到测试任务」 | 控制台侧采集任务创建/下发尚未实现（属 T2-07，依赖 T1-08）；迭代 1 已完成节点会话的 `ConsoleMessage` 接收回调与节点在线展示。建议将「创建任务 → 节点收到并回报 → 控制台展示」作为迭代 2 的首个联调验收项，本报告按第 4.1 节列为有条件通过 | 迭代 2（T2-07） |
| 归档停止采集任务词表 | `ActiveTaskStopper` 目前只把 `pending` / `running` 置为 `stopped`（正向白名单，用户决定）；待 T2-07 定稿状态词表后补一行 SQL | T2-07 |
| 归档项目节点上报 | 节点上报侧尚未拒绝已归档项目的写入，归档后仍在运行的采集任务可继续入账，需在 T2 接入采集任务时拦截 | T2 |
| 审计动作接入范围 | 凭据使用、采集命令、人工调整、定版、报告导出、模型调用已在 `AuditActions` 登记动作，但对应功能尚未实现，待 T2-01 / T2-02 / T4 / T5 / T6 落地时调用 `AuditService`；退出登录按 PRD 未要求未审计 | T2 / T4 ~ T6 |
| 文件存储 HTTP 接口 | T1-07 仅交付 `ObjectStore` 端口与 MinIO 实现；HTTP 上传/下载与大小限制由 T3 资产清单导入、T5 报告、T7 迁移日志接入时补齐 | T3 / T5 / T7 |
| 客户仅已定版范围 | `CustomerScope.requireFrozen()` 与前端 `hasFrozenVersion` 机制已就位；定版接口与真实定版状态在 T5 落地后启用 | T5 |
| 本地队列容量 | `node/internal/buffer` 无条数/字节上限，长时间断网需关注 `data_dir` 分区容量（已在 `docs/ops/configuration.md` 标注）；业务上报生产者由 T2 接入并做端到端联调 | T2 |
| 前端联调与 E2E | T1-11 / T1-12 未做浏览器端到端联调，接口契约以 `openapi.json` 与后端实现为准；建议在 T9-01 前补关键路径 E2E（登录、项目切换、成员邀请、节点注册命令与 SSE 刷新） | T9-01 / 迭代 2 |
| FORCE RLS 残余限制 | 超级用户与 `BYPASSRLS` 角色始终绕过行级安全；**评审后已拆分 compose 账号**：应用使用非超级用户表属主 `cma_app`，超级用户 `cma` 仅保留初始化/运维/备份恢复；仍须注意备份恢复使用超级用户，后续 Flyway 若含业务表回填 DML 需先建立 `app.tenant_id` 上下文（见 `docs/database/schema.md` 3.1 与 `docs/ops/deployment.md` 2.4） | 运维 / 后续迭代 |
| 节点 CA 运维 | 生产禁用自动生成，多副本必须共用同一份 CA 并挂载 Helm `cma-node-ca` 密钥；CA 私钥丢失后已注册节点需逐台注销重注册，须纳入备份 | 部署 / 运维 |
| 架构文档修订 | **评审后已处理**：`docs/ARCHITECTURE.md` 升至 V1.5，5.4 写入 FORCE RLS、`node_directory`、无租户上下文路径与节点租户解析，7.2 记录数据库账号拆分，10.1 同步仓库目录布局 | 已完成 |
| 依赖与既有测试 | PR #19 CI 的 Trivy 扫描发现 `golang.org/x/net` v0.62.0 的 CVE-2026-97044 / CVE-2026-97047（HIGH），已升级到 v0.64.0（并行升级 `x/sys`、`x/text`、`x/sync`）并重新触发 CI；`.trivyignore` 剩余 4 条（Spring Framework 3 条、MCP SDK 1 条，2027-03-14 复查）；Maven Central 429 偶发；**评审后已修复**既有偶发用例 `JwtAccessTokenServiceTest.tamperedTokenRejected`（改为篡改签名段首字符） | 已完成 / 后续维护 |

### 4.1 需用户评审确认的事项（2026-12-16 已全部接受，见第 5 节）

1. 是否接受第 1 节与「退出标准」的结论表述：将「节点收到测试任务」的端到端验收明确归入迭代 2（T2-07）。
2. 是否同意按第 4 节修订 `docs/ARCHITECTURE.md` 5.4（FORCE RLS、`node_directory`、无租户路径）以及是否现在就拆分 compose 默认超级用户账号。
3. 是否在进入迭代 2 前单独修复 `JwtAccessTokenServiceTest.tamperedTokenRejected` 偶发用例。

## 5. 迭代 1 评审确认（2026-12-16）

| 事项 | 评审决定 | 落地位置 |
|---|---|---|
| 迭代 1 验收 | 接受本报告并关闭迭代 1；同意将「节点收到测试任务」的端到端验收明确归入迭代 2（T2-07），作为迭代 2 首个联调验收项 | 本节；`IMPLEMENTATION.md` V1.4（T2-07 完成标准） |
| 架构文档修订 | 同意修订 `docs/ARCHITECTURE.md` 5.4（FORCE RLS、`node_directory`、无租户上下文路径与节点租户解析）及 7.2 私有化数据库账号、10.1 仓库目录 | `docs/ARCHITECTURE.md` V1.5 |
| compose 默认超级用户拆分 | 同意拆分：应用使用非超级用户表属主账号（默认 `cma_app`），超级用户 `cma` 仅用于初始化、运维与备份恢复；部署 compose、本地 infra compose、离线安装脚本与文档同步 | `deploy/compose/initdb/01-app-role.sh`、`deploy/compose/docker-compose*.yml`、`deploy/offline/install.sh`、`docs/ops/deployment.md` 2.4 |
| 偶发测试修复 | 修复 `JwtAccessTokenServiceTest.tamperedTokenRejected`：改为篡改签名段首字符，避免原字符等于替换字符或落在 base64url 填充位 | `server/cma-auth/src/test/java/com/cma/auth/infra/JwtAccessTokenServiceTest.java` |
| 文档目录规则 | 实施计划、任务进展、迭代报告、CHANGELOG 移至仓库根目录（`IMPLEMENTATION.md`、`iterations/`、`CHANGELOG.md`）；`docs/` 只保留工程技术文档，参照 GitHub 标准项目目录 | `README.md`、`docs/README.md`、`docs/ARCHITECTURE.md` 10.1、`IMPLEMENTATION.md` 第 6 章 |
| PR 规则 | 每个迭代只提 **1 个 PR**：迭代内任务在 `feat/iter-N` 本地提交与验证，迭代完成后连同迭代报告一次性推送并合并 | `IMPLEMENTATION.md` 第 9 章、`docs/ops/ci.md` 第 5 节、`HANDOFF.md`、`HANDOFF-CLAUDECODE.md` |
