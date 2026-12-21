# 数据库变更记录

| 脚本 | 迭代 / 任务 | 日期 | 变更 |
|---|---|---|---|
| V1__init.sql | 骨架 | 2026-12-11 | 初始 22 张表、行级安全、定版快照触发器 |
| V2__auth_login.sql | 迭代 1 / T1-01 | 2026-12-16 | `app_user` 增加 `failed_attempts`（连续登录失败计数，配合 V1 的 `locked_until` 实现 5 次失败锁定 15 分钟） |
| V3__member_invitation.sql | 迭代 1 / T1-05 | 2026-12-16 | 新增 `invitation` 表（成员邀请：项目、用户、令牌摘要、角色、过期与接受时间）；不启用行级安全，接受邀请时尚无租户上下文 |
| V5__node_registration.sql | 迭代 1 / T1-08 | 2026-12-16 | `node` 增加 `project_id`、`registered_at`、`cert_serial`、`last_seq`、`revoked_at` 与索引 `(tenant_id, project_id, last_seen desc)`；新增 `node_registration_token`（24 小时单次令牌，不启用行级安全）与 `node_upload`（`(node_id, seq)` 主键，按序号幂等入账，启用行级安全） |
| V4__audit_log.sql | 迭代 1 / T1-06 | 2026-12-16 | `audit_log` 增加 `project_id` 与索引 `(tenant_id, project_id, created_at desc)`，用于按项目查询与导出；预建当月与下月分区，后续由 `AuditPartitionMaintainer` 每日补建并清理 |
| V6__force_row_level_security.sql | 迭代 1 / 任务 #14 | 2026-12-16 | 新增 `node_directory`（节点目录：握手前按 node_id 解析租户，不启用行级安全，回填已有节点）；18 张业务表重建 `tenant_isolation` 策略为 `nullif(current_setting('app.tenant_id', true), '')::uuid` 并启用 `force row level security`（表属主同样受策略约束） |
| V7__credential_meta.sql | 迭代 2 / T2-01 | 2026-12-17 | 新增 `credential` 表（凭据元数据：别名、类型、所在节点、任务完成后自动删除标记；控制台不保存凭据明文），启用并强制行级安全（`tenant_isolation` 策略同 V6） |
| V8__collect_task_runtime.sql | 迭代 2 / T2-07 | 2026-12-17 | `collect_task` 增加 `failures`（失败主机明细，重试依据）、`retry_of`（重试来源）、`started_at`、`finished_at`、`updated_at` 与索引 `(tenant_id, project_id, created_at desc)`；状态词表定稿为 `pending` / `running` / `completed` / `failed` / `cancelled` / `stopped` |
| V9__host_merge_indexes.sql | 迭代 2 / T2-08 | 2026-12-17 | 主机合并索引与注释：`host` 增加 `(tenant_id, project_id, lower(hostname))` 索引与 `ip is null` 同名主机唯一部分索引（同项目仅一条无 IP 同名主机），`host_snapshot` 增加 `(tenant_id, host_id, collected_at desc)` 索引；`sources` / `field_sources` / `host_snapshot` 补注释；不改变行级安全 |
| V10__host_middleware_detection.sql | 迭代 2 / T2-09 | 2026-12-17 | `host` 增加 `roles`（主机角色数组 `database` / `cache` / `file` / `web` / `app`）；新增 `host_middleware` 表（中间件/数据库识别结果：类型、版本、实例标识、依据 JSONB、识别时间，唯一 `(host_id, type, instance_key)` 与两个索引），启用并强制行级安全（`tenant_isolation` 策略同 V6） |
| V11__host_query_indexes.sql | 迭代 2 / T2-11 | 2026-12-18 | 资源清单查询索引：`host` 增加 `(tenant_id, project_id, updated_at desc, id desc)` 分页索引、`(tenant_id, project_id, app_id)` 部分索引与 `sources` / `flags` GIN 索引；不改变行级安全 |
| V12__agent_install.sql | 迭代 3 / T3-02 | 2026-12-20 | 新增 `agent_install_token` 表（Agent 安装令牌，仅存 SHA-256 摘要，7 天有效期，启用并强制行级安全 `FORCE ROW LEVEL SECURITY`，策略与 V6/V10 一致：`nullif(current_setting('app.tenant_id', true), '')::uuid`）；`host` 增加 `agent_mode`、`agent_fallback`、`agent_fallback_reason` 字段用于统计回退系统 |
| V13__cloud_sync.sql | 迭代 3 / T3-04 | 2026-12-20 | 新增 `cloud_resource` 表（云盘、VPC、子网、安全组、SLB、EIP、对象存储桶等非主机云资源）与 `cloud_sync_supplement` 表（ADR-13 缺失项与补齐来源 `host_collect`/`customer_import`）；两张表均启用并强制行级安全 `FORCE ROW LEVEL SECURITY`，策略统一为 `nullif(current_setting('app.tenant_id', true), '')::uuid` |

- **V14 (`V14__permission_incomplete.sql`, T3-08 / D-07)**：`host` 表新增 `permission_incomplete boolean not null default false` 与 `permission_gap_reason varchar(255)`，区分「Linux 只读权限不足」与「Agent 无 eBPF 回退」两种导致「依赖不完整」的原因；未新增表，不涉及 RLS 表清单变更。

- **V15 (`V15__inventory_import.sql`, T3-09 / D-09)**：新增 `inventory_import`（导入暂存与四类比对结果）与 `inventory_adjustment`（字段冲突解决与调整记录），均启用并强制 `FORCE ROW LEVEL SECURITY`，已同步 `DatabaseIT`。

- **V16 (`V16__metric_1m_constraints.sql`, T3-12 / P-01)**：为按天分区表 `metric_1m` 增加唯一索引 `ux_metric_1m_tenant_host_metric_ts (tenant_id, host_id, metric, ts)`，支持 PostgreSQL `COPY` 批量写入后的幂等 upsert 与按租户/主机/指标/时间范围查询；`metric_1m` 保持不启用 RLS，由仓储层显式校验并过滤 `tenant_id`；分区由 `MetricPartitionMaintainer` 在启动与每日 02:15 预建今天（UTC）起未来 3 天分区并按项目采集周期结束 30 天后清理。

- **V17 (`V17__metric_gap.sql`, T3-14 / P-03)**：新增 `metric_gap` 表（`id`、`tenant_id`、`project_id`、`host_id`、`start_ts`、`end_ts`、`created_at`、`updated_at`），记录单台主机连续无数据超过 1 小时的缺失时段供 T3-16 性能曲线标灰渲染；`unique (tenant_id, host_id, start_ts)` 支持幂等替换，索引 `idx_metric_gap_tenant_host_range (tenant_id, host_id, start_ts, end_ts)` 支持按主机时间范围查询；启用并强制 `FORCE ROW LEVEL SECURITY`，策略为 `tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid`，已同步 `DatabaseIT`。
