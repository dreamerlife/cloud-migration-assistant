# 数据库设计

> 维护规则：每次新增 Flyway 脚本，同步更新本文档与 `changelog.md`。本文档由 `V1__init.sql` 生成初版，以脚本为准。

| 项 | 内容 |
|---|---|
| 数据库 | PostgreSQL 15 |
| 迁移工具 | Flyway，脚本位于 `server/cma-app/src/main/resources/db/migration/` |
| 当前版本 | V25 |
| 主键 | UUIDv7 |
| 时间类型 | `timestamptz` |
| 多租户 | 业务表带 `tenant_id`，启用并强制行级安全（FORCE），策略 `tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid`（架构 5.4、任务 #14） |

## 1. 表清单

| 表 | 说明 | 分区 |
|---|---|---|
| [`tenant`](#tenant) | 租户；私有化只有一个 | — |
| [`app_user`](#app_user) | 用户账号（含账号级管理身份 `admin_level`） | — |
| [`account_activation`](#account_activation) | 账号激活令牌（SHA-256 摘要，7 天有效、一次性；不启用行级安全） | — |
| [`project`](#project) | 项目（PJ-01、PJ-02、PJ-06） | — |
| [`member`](#member) | 项目成员与角色（PJ-03） | — |
| [`node`](#node) | 采集节点与迁移执行节点 | — |
| [`node_registration_token`](#node_registration_token) | 节点注册令牌（24 小时、单次） | — |
| [`node_directory`](#node_directory) | 节点目录（握手前按 node_id 解析租户；不启用行级安全） | — |
| [`node_upload`](#node_upload) | 上报序号账本（按序号幂等） | — |
| [`credential`](#credential) | 凭据元数据（控制台只存别名与必要元数据，T2-01） | — |
| [`agent_control_request`](#agent_control_request) | Agent 远程控制指令与执行结果（B-04） | — |
| [`agent_install_token`](#agent_install_token) | Agent 安装令牌（只存 SHA-256 摘要，7 天有效，T3-02） | — |
| [`application`](#application) | 应用（重要性、使用 SaaS 替代） | — |
| [`collect_task`](#collect_task) | 采集任务（D-01 ~ D-08） | — |
| [`perf_sampling`](#perf_sampling) | 逐主机无代理性能采样授权与运行状态（A-00） | — |
| [`perf_sampling_binding`](#perf_sampling_binding) | 配置任务目标到已合并主机的绑定（A-04） | — |
| [`host`](#host) | 合并后的主机记录（D-04） | — |
| [`host_snapshot`](#host_snapshot) | 每个来源的原始采集结果 | — |
| [`host_middleware`](#host_middleware) | 主机识别出的中间件与数据库实例（T2-09） | — |
| [`host_deletion_tombstone`](#host_deletion_tombstone) | 云 API 清理主机后的短期删除墓碑，屏蔽残留 Agent 上报重建主机 | — |
| [`cloud_resource`](#cloud_resource) | 云 API 同步的非主机云资源（云盘、VPC、子网、安全组、SLB、EIP、对象存储桶，T3-04） | — |
| [`cloud_sync_supplement`](#cloud_sync_supplement) | 云 API 同步缺失项与补齐来源（ADR-13，T3-04） | — |
| [`inventory_import`](#inventory_import) | 资产清单导入暂存与四类比对结果（D-09，T3-09） | — |
| [`inventory_adjustment`](#inventory_adjustment) | 资产清单导入字段冲突解决与调整记录（D-09，T3-09） | — |
| [`metric_1m`](#metric_1m) | 1 分钟粒度性能指标，按天分区（P-01） | range (ts) |
| [`metric_stat`](#metric_stat) | 统计值：平均值、P95、峰值（P-02） | — |
| [`metric_gap`](#metric_gap) | 性能指标缺失时段（连续无数据 > 1 小时，P-03，T3-14） | — |
| [`connection`](#connection) | 去重后的网络连接（A-01） | — |
| [`assessment_auto`](#assessment_auto) | 自动评估结果，可重算（E-01、E-02） | — |
| [`assessment_override`](#assessment_override) | 人工调整记录，只追加（E-11） | — |
| [`assessment_version`](#assessment_version) | 定版快照，触发器禁止修改（E-12） | — |
| [`risk`](#risk) | 风险清单（E-10） | — |
| [`survey_answer`](#survey_answer) | 问卷答案，每次修改一条（C-01、C-02） | — |
| [`survey_link`](#survey_link) | 免登录问卷链接（C-02） | — |
| [`migration_task`](#migration_task) | 数据迁移任务（DB-01、ST-01） | — |
| [`migration_diff`](#migration_diff) | 迁移校验差异（DB-04、ST-09） | — |
| [`ai_call_log`](#ai_call_log) | 模型调用日志（I-04） | — |
| [`audit_log`](#audit_log) | 审计日志，按月分区（D-11） | range (created_at) |

## 2. 表结构

### tenant

租户；私有化只有一个

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| name | `varchar(128)` | not null | — |
| kind | `varchar(16)` | not null default 'customer'，check (`platform` / `customer`) | V23：`platform` 平台保留租户 / `customer` 客户租户 |
| created_at | `timestamptz` | not null default now() | — |
| （索引） | `tenant_platform_singleton_idx` | `(kind) where kind = 'platform'` | V23：平台保留租户全局唯一，保证多副本启动幂等 |

### app_user

用户账号

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null references tenant(id) | — |
| email | `varchar(255)` | not null | — |
| name | `varchar(64)` | not null | — |
| password_hash | `varchar(100)` | — | BCrypt；为空表示受邀客户尚未设置密码 |
| locked_until | `timestamptz` | — | 锁定到期时间；到期自动解锁 |
| failed_attempts | `int` | not null default 0 | 连续登录失败次数，达到 5 次锁定 15 分钟（V2，T1-01） |
| customer_account | `boolean` | not null default false | V24：由项目客户邀请创建时设置。存量按同租户邀请回填，客户不能拥有管理身份 |
| （唯一索引） | `app_user_platform_admin_uniq` | 平台管理员全局唯一 | 多副本启动争用由数据库仲裁 |
| （唯一索引） | `app_user_first_admin_uniq` | 每个租户至多一个租户管理员 | 补设操作另持有目标租户行锁 |
| admin_level | `varchar(16)` | —，check (`PLATFORM_ADMIN` / `TENANT_ADMIN`) | V23：账号级管理身份，与项目角色正交；普通账号为空 |
| created_at | `timestamptz` | not null default now() | — |
| （约束） | `unique (tenant_id, email)` | — | 邮箱在租户内唯一，跨租户可重名；登录时命中多个租户须指定 `tenantId` |
| （索引） | `app_user_tenant_admin_idx` | `(tenant_id, admin_level)` | V23 |

### project

项目（PJ-01、PJ-02、PJ-06）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null references tenant(id) | — |
| name | `varchar(128)` | not null | — |
| customer | `varchar(128)` | not null | — |
| clouds | `varchar(16)[]` | not null | 目标云编码：`aliyun` / `huawei` / `tencent` / `ctyun`，至少一个（T1-04） |
| start_date | `date` | not null | — |
| end_date | `date` | not null | 不早于 `start_date`（T1-04） |
| status | `varchar(16)` | not null default 'active' | active / archived；归档后写接口返回 `40302`（T1-04） |
| retention_days | `int` | not null default 180 | 归档后保留天数；可调整范围（30–730）属 PJ-06（P1，二期） |
| archived_at | `timestamptz` | — | — |
| created_at | `timestamptz` | not null default now() | — |
| updated_at | `timestamptz` | not null default now() | — |

### member

项目成员与角色（PJ-03）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| project_id | `uuid` | not null references project(id) | — |
| tenant_id | `uuid` | not null | — |
| user_id | `uuid` | not null references app_user(id) | — |
| roles | `varchar(16)[]` | not null，`member_roles_valid` | V25：按 ENGINEER、ARCHITECT、PM 固定顺序的非空子集，或仅 CUSTOMER。禁止重复、空元素和混选 |
| （约束） | `primary key (project_id, user_id)` | — | — |

### invitation

成员邀请（PJ-03，T1-05）：客户方成员通过邮箱邀请，首次登录时设置密码

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null references tenant(id) | — |
| project_id | `uuid` | not null references project(id) | — |
| user_id | `uuid` | not null references app_user(id) | 被邀请人；邀请时已加入 `member` |
| token_hash | `varchar(64)` | not null unique | 邀请令牌的 SHA-256 摘要，库中不存明文 |
| role | `varchar(16)` | not null | 客户邮件邀请的历史角色（仅 CUSTOMER），不作为当前成员授权来源 |
| expires_at | `timestamptz` | not null | 有效期 7 天 |
| revoked_at | `timestamptz` | 可空 | V24：同一账号首次密码设置成功后撤销其他未消费邀请 |
| accepted_at | `timestamptz` | — | 接受时间；令牌一次性有效 |
| created_by | `uuid` | not null | 邀请人 |
| created_at | `timestamptz` | not null default now() | — |

不启用行级安全：接受邀请发生在登录之前，此时还没有租户上下文（与 `app_user` 同理），租户条件由仓储显式追加；令牌摘要在全库唯一且不可猜测。

### account_activation

账号激活令牌（V23）：平台管理员创建租户管理员、租户管理员开通服务方账号或重发激活时签发，被开通账号通过 `/api/v1/auth/invitations/{token}/accept` 设置密码并直接登录。与 `invitation` 独立，不改变项目成员邀请表（`project_id`/`role` 仍为必填）。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null references tenant(id) | 账号所属租户 |
| user_id | `uuid` | not null references app_user(id) | 被激活账号 |
| token_hash | `varchar(64)` | not null unique | 激活令牌的 SHA-256 摘要，库中不存明文 |
| expires_at | `timestamptz` | not null | 有效期 7 天 |
| accepted_at | `timestamptz` | — | 接受时间；令牌一次性有效 |
| revoked_at | `timestamptz` | — | 重发激活时撤销旧令牌 |
| created_by | `uuid` | not null | 签发人（平台管理员或租户管理员） |
| created_at | `timestamptz` | not null default now() | — |

索引：`account_activation_user_idx (tenant_id, user_id, created_at desc)`、`account_activation_active_user_uniq (tenant_id, user_id) where accepted_at is null and revoked_at is null`（同一账号同时只保留一个活动令牌）。

不启用行级安全：账号激活接受发生在登录之前，无租户上下文（与 `invitation` 同理）；按令牌摘要全库查询，其余读写显式带 `tenant_id` 与 `user_id`；该表同时加入 MyBatis-Plus 租户插件放行清单。

### node

采集节点与迁移执行节点

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| mode | `varchar(16)` | not null | collect / migrate |
| name | `varchar(64)` | not null | — |
| version | `varchar(32)` | — | 握手时由节点上报 |
| project_id | `uuid` | references project(id) | V5 新增；节点按项目注册，接口按项目角色校验（用户决定） |
| cert_serial | `varchar(64)` | — | V5 新增；当前节点证书序列号 |
| cert_expires_at | `timestamptz` | — | 节点证书到期时间（1 年，到期前 30 天续签） |
| registered_at | `timestamptz` | — | V5 新增 |
| last_seen | `timestamptz` | — | 最后一次上行消息时间；在线状态由它派生（90 秒未收到即离线） |
| last_seq | `bigint` | not null default 0 | V5 新增；已处理的最大上报序号 |
| revoked_at | `timestamptz` | — | V5 新增；注销时间 |
| agent_advertise_addr | `varchar(255)` | — | V27 新增；节点在 Hello 上报的 Agent 接入地址 `host:port`，供一键安装命令按节点预填；未上报为空 |

索引：`node_project_idx (tenant_id, project_id, last_seen desc)`（V5）。

### node_directory

节点目录（任务 #14）：握手发生在租户上下文建立之前，而 `node` 表启用并强制行级安全，
因此用这张不启用行级安全的映射表把 `node_id` 解析为 `tenant_id`，再建立上下文鉴权。
只包含节点与租户标识，不含业务数据；注册时写入，V6 回填已有节点。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| node_id | `uuid` | primary key | 节点标识（与 `node.id` 相同） |
| tenant_id | `uuid` | not null | 节点所属租户 |
| created_at | `timestamptz` | not null default now() | — |

索引：`node_directory_tenant_idx (tenant_id)`（V6）。

### node_registration_token

节点注册令牌（T1-08，架构 7.3）：24 小时有效、单次使用，只保存令牌摘要。
不启用行级安全（注册请求尚无租户上下文），与 `invitation` 同理。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | not null references project(id) | 节点归属项目 |
| token_hash | `varchar(64)` | not null unique | 令牌 SHA-256 摘要 |
| mode | `varchar(16)` | not null | collect / migrate |
| expires_at | `timestamptz` | not null | 生成时间 + 24 小时 |
| used_at | `timestamptz` | — | 使用后写入，保证单次有效 |
| created_by | `uuid` | not null | — |
| created_at | `timestamptz` | not null default now() | — |

### node_upload

上报序号账本（T1-08，架构 9 断连续传）：同一节点同一序号只入账一次。
启用并强制行级安全；每日清理早于 14 天的记录（节点本地队列保留 7 天），清理任务按 `node_directory` 中的租户逐个建立上下文。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| node_id | `uuid` | not null references node(id) | 与 seq 组成主键 |
| tenant_id | `uuid` | not null | — |
| seq | `bigint` | not null | 上报序号 |
| kind | `varchar(32)` | not null | 消息类型（`NodeMessage.BodyCase` 名） |
| received_at | `timestamptz` | not null default now() | — |

### credential

凭据元数据（T2-01）：控制台只保存别名与必要元数据，凭据明文只在采集节点 vault 加密保存。
启用并强制行级安全；按项目 + 别名唯一，更新时保留 `created_at`、刷新 `updated_at`。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| tenant_id | `uuid` | not null | 租户标识（行级安全策略列） |
| project_id | `uuid` | not null references project(id) | 与 alias 组成主键 |
| alias | `varchar(64)` | not null | 凭据别名（项目内唯一） |
| credential_type | `varchar(32)` | not null | `ssh_password` / `ssh_key` / `winrm_password` / `cloud_ak_sk`（T3-04） |
| node_id | `uuid` | not null references node(id) | 保存凭据的采集节点 |
| auto_delete | `boolean` | not null default false | 仅单次模式的主凭据可在任务完成后自动删除 |
| credential_version | `varchar(36)` | not null default '' | 每次保存产生独立版本，旧记录为空串 |
| vault_versioned | `boolean` | not null default false | 节点已回显匹配的 vault 版本 |
| cleanup_status | `varchar(12)` | not null default 'ready' | ready / deleting / failed |
| created_at | `timestamptz` | not null default now() | — |
| updated_at | `timestamptz` | not null default now() | — |

索引：`credential_node_idx (tenant_id, node_id)`。

### agent_install_token

Agent 安装令牌（T3-02）：只保存 SHA-256 摘要，7 天有效，可限制使用次数；启用并强制行级安全（策略与 V6 一致）。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | 租户标识（行级安全策略列） |
| project_id | `uuid` | not null references project(id) | — |
| node_id | `uuid` | — | 关联的采集节点（可空） |
| token_hash | `varchar(64)` | not null unique | 令牌 SHA-256 摘要（不存明文） |
| max_uses | `int` | not null default 1 | 最大使用次数（批量下发按支持主机数） |
| used_count | `int` | not null default 0 | 已使用次数（令牌换证时递增，T3-03） |
| expires_at | `timestamptz` | not null | 到期时间（创建后 7 天） |
| created_by | `uuid` | not null | 创建人 |
| created_at | `timestamptz` | not null default now() | — |

索引：`agent_install_token_project_idx (tenant_id, project_id, created_at desc)`。

### agent_control_request

Agent 远程控制指令（B-04，V21）：记录控制台生成的指令标识、目标主机、动作与有效期（默认 120 秒），以及 Agent 经采集节点回传的执行结果；启用并强制行级安全（策略与 V6 一致）。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | 控制指令标识（`control_id`，UUIDv7） |
| tenant_id | `uuid` | not null | 租户标识（行级安全策略列） |
| project_id | `uuid` | not null references project(id) | — |
| host_id | `uuid` | not null references host(id) | 目标主机 |
| node_id | `uuid` | — | V30 新增，指令下发的唯一采集节点，旧记录为空 |
| host_ip | `varchar(255)` | not null | 下发时 Agent 的原始上报地址，回执须同时匹配该地址与采集节点 |
| action | `varchar(16)` | not null check in (`stop`, `uninstall`) | 控制动作 |
| status | `varchar(16)` | not null default `issued` check in (`issued`, `completed`, `failed`) | `issued` 已下发待确认；`completed` / `failed` 为 Agent 回传结果；超过 `expires_at` 仍为 `issued` 时接口按 `expired` 返回 |
| error | `varchar(255)` | — | Agent 回传的失败原因（产品级描述） |
| requested_by | `uuid` | not null | 发起人 |
| issued_at | `timestamptz` | not null | 指令签发时间 |
| expires_at | `timestamptz` | not null | 有效期截止（`issued_at + 120 秒`）；过期后采集节点与 Agent 均不再执行 |
| completed_at | `timestamptz` | — | Agent 回传执行结果的时间 |
| updated_at | `timestamptz` | not null default now() | — |

索引：`agent_control_request_host_idx (tenant_id, project_id, host_id, issued_at desc)`。

### application

应用（重要性、使用 SaaS 替代）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | not null references project(id) | — |
| name | `varchar(128)` | not null | — |
| criticality | `varchar(8)` | — | 核心 / 重要 / 一般 |
| saas_replace | `boolean` | not null default false | — |
| （约束） | `unique (project_id, name)` | — | — |

### collect_task

采集任务（D-01 ~ D-08）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | not null references project(id) | — |
| node_id | `uuid` | references node(id) | — |
| name | `varchar(128)` | not null | — |
| method | `varchar(16)` | not null | `ssh` / `winrm`（T2-07） |
| targets | `jsonb` | not null | 解析去重后的目标数组（IP / 主机名，展开去重后 ≤ 500） |
| options | `jsonb` | not null default '{}' | 采集选项：`credentialAlias`、`jumpHosts`、`items`、`perfDays`、`concurrency`、`samplingEnabled`（缺省关闭）、`credentialVersions`（内部使用） |
| sampling_skips | `jsonb` | not null default '[]' | 逐主机跳过原因数组，单列计数 |
| status | `varchar(16)` | not null | 状态词表（T2-07 定稿）：`pending` / `running` / `completed` / `failed` / `cancelled` / `stopped`，终态为后四者；归档项目把未结束的 `pending` / `running` 置为 `stopped`，已结束的任务不改动 |
| percent | `int` | not null default 0 | 完成主机百分比（0 ~ 100） |
| failures | `jsonb` | not null default '[]' | 失败主机明细（`HostFailure` 数组：`target` / `reason` / `detail`），重试失败主机依据（V8，T2-07） |
| retry_of | `uuid` | references collect_task(id) | 重试任务对应的原任务标识（V8，T2-07） |
| created_by | `uuid` | not null | 创建人（同时作为下发 `CollectTask.operator` 与命令审计操作人） |
| created_at | `timestamptz` | not null default now() | — |
| updated_at | `timestamptz` | not null default now() | 最近状态/进度更新时间（V8，T2-07） |
| started_at | `timestamptz` | — | 首次收到节点上报或取消的时间（V8，T2-07） |
| finished_at | `timestamptz` | — | 进入终态的时间（V8，T2-07） |
| （索引） | `collect_task_project_created_idx` | `(tenant_id, project_id, created_at desc)` | 项目任务列表与 SSE 快照（V8，T2-07） |

### perf_sampling

每行对应来源任务中的一个已合并主机。启用并强制 RLS，`tenant_isolation` 对查询和写入均检查 `app.tenant_id`。V19 不启动任务，不自动补建历史作业。

| 列 | 类型 | 约束 / 含义 |
|---|---|---|
| id | `uuid` | 主键，UUIDv7 |
| tenant_id / project_id / node_id / task_id | `uuid` | 非空，合并引用 `collect_task` 的租户、项目、节点及主键 |
| host_id | `uuid` | 非空，与租户、项目共同引用 `host` |
| target / method | `varchar(253)` / `varchar(8)` | 非空，访问目标及 ssh / winrm |
| status / desired_status | `varchar(16)` | 非空。pending、running、degraded 的期望状态为 running，stopping、stopped、completed、failed 的期望状态为 stopped |
| revision | `bigint` | 正数，控制指令版本 |
| started_at / expires_at | `timestamptz` | 固定采样窗口，左闭右开 |
| issued_at / authorized_until | `timestamptz` | 签发时刻位于采样窗口内，授权截止取签发后 90 分钟和采样截止的较早值 |
| last_sampled_at / updated_at | `timestamptz` | 最近成功采样时间可空，更新时间非空且默认 now() |
| failure_count / failure_reason | `int` / `varchar(64)` | 连续失败次数非负且默认 0，原因码可空 |
| stop_reason | `varchar(32)` | 仅 stopping、stopped 必填，取 manual / project_archived / agent_takeover |

- 同一 `(tenant_id, task_id, host_id)` 唯一。`ux_perf_sampling_active_host` 在 pending / running / degraded / stopping 期间按 `(tenant_id, project_id, host_id)` 排他，跨节点和任务生效。`ix_perf_sampling_node` 用于按租户、项目、节点和状态查询。
- 凭据使用关系由任务选项、未结束的配置任务及上述有效作业推导。别名去重后按固定顺序获取事务锁。完成、停止或失败后释放该作业占用，其他任务的使用关系仍生效。表内不存凭据内容。

### perf_sampling_binding

配置任务目标到已合并主机的绑定（A-04，V20）；节点 HostBatch 合并出 host_id 后按原始目标（IP / CIDR 展开 IP / 主机名）精确匹配写入，配置任务完成或乱序到达时幂等核对创建采样作业。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| tenant_id | `uuid` | not null | 租户隔离键 |
| project_id | `uuid` | not null | — |
| task_id | `uuid` | not null | 引用 `collect_task (tenant_id, project_id, id)`，任务删除级联 |
| target | `varchar(253)` | not null | 任务原始目标（不把主机名当 IP 写入） |
| host_id | `uuid` | not null | 引用 `host (tenant_id, project_id, id)` |
| created_at | `timestamptz` | not null default now() | — |
| （主键） | `(tenant_id, task_id, target)` | — | 同任务同目标唯一，重复上报幂等更新 host_id |
| （索引） | `ix_perf_sampling_binding_task` | `(tenant_id, project_id, task_id)` | 按任务读取绑定 |

- 启用并强制行级安全（`FORCE ROW LEVEL SECURITY`），策略同 V6：`tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid`。

### host

合并后的主机记录（D-04；云 API 主机按 `cloud.provider + cloud.region + cloud.instance_id` 优先匹配已有主机并刷新 IP/主机名等字段，其余按同项目 IP 合并，IP 为空按主机名匹配；字段按来源优先级 Agent > 无代理 > 云 API > 导入清单取值）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | not null references project(id) | — |
| ip | `inet` | — | — |
| hostname | `varchar(255)` | — | 统一小写、去末尾点 |
| os_name | `varchar(64)` | — | — |
| os_version | `varchar(64)` | — | — |
| vcpu | `int` | — | — |
| mem_gb | `int` | — | 由 `resources.mem_bytes` 四舍五入到 GiB（至少 1） |
| app_id | `uuid` | references application(id) | — |
| sources | `varchar(16)[]` | not null default '{}' | 来源枚举（`agent` / `ssh` / `winrm` / `cloud_api` / `import`）按优先级排序（T2-08） |
| flags | `varchar(32)[]` | not null default '{}' | — |
| strategy | `varchar(16)` | — | 冗余当前策略，加速列表 |
| field_sources | `jsonb` | not null default '{}' | 逐字段取值来源 `{field: source}`（T2-08） |
| roles | `varchar(16)[]` | not null default '{}' | 主机角色（`database` / `cache` / `file` / `web` / `app`，按顺序，T2-09 推断） |
| agent_mode | `varchar(32)` | — | Agent 采集模式：`ebpf+poll` / `poll`（T3-02） |
| agent_fallback | `boolean` | not null default false | 是否因内核/BTF/权限原因回退轮询（T3-02，回退时 `flags` 追加「依赖不完整」） |
| agent_fallback_reason | `varchar(255)` | — | Agent 回退原因摘要（T3-02） |
| permission_incomplete | `boolean` | not null default false | Linux 只读账号无法读取其他用户进程与连接对应关系（D-07，T3-08）；与 `agent_fallback` 任一为 true 时 `flags` 保留「依赖不完整」 |
| permission_gap_reason | `varchar(255)` | — | 权限不足原因摘要（如 `network_process`、`process_cmdline`，T3-08） |
| agent_status | `varchar(16)` | — | V28 新增；当前 Agent 状态：`installed` / `stopped` / `uninstalled`（与历史来源 `sources` 解耦）；未安装或仅无代理/云 API/导入发现为空，约束 `host_agent_status_check` |
| agent_last_seen_at | `timestamptz` | — | V28 新增；最近一次收到 Agent 上报（`source=agent`）的时间 |
| agent_control_at | `timestamptz` | — | V28 新增；最近一次 Agent 停止/卸载成功回执的时间 |
| agent_node_id | `uuid` | 与 agent_host_ip 同时为空或非空 | V30 新增，接收 Agent 主机上报或近期有效性能点的采集节点 |
| agent_host_ip | `varchar(128)` | — | V30 新增，Agent 上报的 IP 原文，保留 IPv6 文本形式供节点精确匹配。已安装主机可由下一次 Agent 主机上报或近期有效性能点自动建立绑定 |
| agent_reported_at | `timestamptz` | — | V30 新增，控制绑定对应的主机采集时间或指标分钟时间，防止较早的离线补传覆盖新绑定 |
| public_ips | `inet[]` | not null default '{}' | V29 新增；云侧公网地址集合（EIP/固定公网 IP），仅云 API 同步整体刷新（键缺失保持原值、空数组清空），只读；用于跨网采集辅助匹配与清单展示，`host.ip` 仍以私网 IP 为主身份 |
| updated_at | `timestamptz` | not null default now() | — |
| （约束） | `unique (project_id, ip)` | — | — |
| （索引） | `host_project_hostname_idx` | `(tenant_id, project_id, lower(hostname)) where hostname is not null` | 按主机名匹配（V9，T2-08） |
| （约束） | `host_project_hostname_noip_uniq` | `unique (tenant_id, project_id, lower(hostname)) where ip is null and hostname is not null` | 同一项目仅一条无 IP 同名主机（V9，T2-08） |
| （索引） | `host_project_updated_idx` | `(tenant_id, project_id, updated_at desc, id desc)` | 资源清单分页（V11，T2-11） |
| （索引） | `host_public_ips_idx` | `gin (public_ips)` | 云侧公网地址辅助匹配（V29） |
| （索引） | `host_project_app_idx` | `(tenant_id, project_id, app_id) where app_id is not null` | 按应用筛选（V11，T2-11） |
| （索引） | `host_sources_gin_idx` | `gin (sources)` | 按来源筛选（V11，T2-11） |
| （索引） | `host_flags_gin_idx` | `gin (flags)` | 按标签筛选（V11，T2-11） |

### host_snapshot

每个来源的原始采集结果（T2-08 合并依据）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| host_id | `uuid` | not null references host(id) | — |
| source | `varchar(16)` | not null | 来源枚举（`agent` / `ssh` / `winrm` / `cloud_api` / `import`） |
| collected_at | `timestamptz` | not null | — |
| payload | `jsonb` | not null | 原始采集结果（字段合同见 `docs/protocol/node-v1.md`） |
| （索引） | `host_snapshot_host_collected_idx` | `(tenant_id, host_id, collected_at desc)` | 按主机读取快照（V9，T2-08） |
| （索引） | `host_snapshot_cloud_identity_idx` | `(tenant_id, (payload->'cloud'->>'provider'), (payload->'cloud'->>'region'), (payload->'cloud'->>'instance_id')) where source = 'cloud_api'` | 云 API 主机按实例身份匹配与二次同步清理（V22，T3-04） |

### host_middleware

主机识别出的中间件与数据库实例（T2-09，D-10，PRD 3.2.5）；每次识别按主机替换

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | not null references project(id) | — |
| host_id | `uuid` | not null references host(id) | — |
| type | `varchar(32)` | not null | `nginx` / `apache` / `tomcat` / `iis` / `mysql` / `postgresql` / `redis` / `oracle` / `sql_server` / `mongodb` |
| version | `varchar(64)` | — | 从快照软件包/进程参数解析；缺失为 null |
| instance_key | `varchar(255)` | not null default '' | 实例标识（`pid:<pid>` 或 进程名+参数），支持同类型多实例 |
| evidence | `jsonb` | not null default '{}' | 识别依据：processName / pid / args / ports / versionSource / versionPackage / path |
| detected_at | `timestamptz` | not null default now() | — |
| （约束） | `unique (host_id, type, instance_key)` | — | 同主机同类型同实例唯一 |
| （索引） | `host_middleware_host_idx` | `(tenant_id, project_id, host_id)` | 按主机查询识别结果（V10，T2-09） |
| （索引） | `host_middleware_type_idx` | `(tenant_id, project_id, type)` | 按类型统计（V10，T2-09） |

### host_deletion_tombstone

云 API 二次同步删除主机后的短期删除墓碑（V31，D-02）：仅保存主机标识与过期时间（默认 7 天），用于屏蔽在途或残留的 Agent 上报把已删除主机重新创建为仅 Agent 来源的主机；命中残留 Agent 上报时滑动续期，仅在云实例重新出现并创建主机时清除，不保存主机业务数据。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | not null references project(id) | — |
| identifier | `varchar(300)` | not null | 主机标识：`ip:<规范化 IP>` 或 `host:<小写主机名>`；`(tenant_id, project_id, identifier)` 唯一 |
| deleted_at | `timestamptz` | not null | 主机被云同步清理的时间 |
| expires_at | `timestamptz` | not null | 墓碑失效时间（默认 `deleted_at + 7 天`，命中残留 Agent 上报时滑动续期为当前时间 + 7 天）；过期后不再屏蔽 Agent 上报 |
| （索引） | `host_deletion_tombstone_expiry_idx` | `(tenant_id, project_id, expires_at)` | 过期墓碑清理与匹配 |

### cloud_resource

云 API 同步的非主机云资源（T3-04~T3-07）：云盘、VPC、子网、安全组、SLB、EIP、对象存储桶；启用并强制行级安全。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | 租户标识（行级安全策略列） |
| project_id | `uuid` | not null references project(id) | — |
| provider | `varchar(16)` | not null | `aliyun` / `huawei` / `tencent` / `ctyun` |
| region | `varchar(64)` | not null | 地域 |
| resource_kind | `varchar(32)` | not null | `disk` / `vpc` / `subnet` / `security_group` / `load_balancer` / `eip` / `bucket` |
| resource_id | `varchar(255)` | not null | 云厂商资源标识（对象存储桶用桶名） |
| name | `varchar(255)` | — | 资源名称 |
| payload | `jsonb` | not null default '{}' | 同步原始属性（脱敏后，不含 AK/SK） |
| synced_at | `timestamptz` | not null default now() | 最近同步时间 |
| （约束） | `unique (project_id, provider, region, resource_kind, resource_id)` | — | 同步 upsert 键 |
| （索引） | `cloud_resource_project_idx` | `(tenant_id, project_id, provider, resource_kind)` | 按项目/厂商/类型查询（V13，T3-04） |

### cloud_sync_supplement

云 API 同步缺失项与补齐来源（ADR-13，T3-04~T3-07）；启用并强制行级安全。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | 租户标识（行级安全策略列） |
| project_id | `uuid` | not null references project(id) | — |
| provider | `varchar(16)` | not null | 云厂商编码 |
| region | `varchar(64)` | not null | 地域 |
| item | `varchar(128)` | not null | 缺失项标识（如 `memory_usage`、`alb_nlb`） |
| reason | `varchar(512)` | — | 缺失原因（来自 Capabilities/Supplements） |
| fallback | `varchar(32)` | not null | 补齐方式：`host_collect` / `customer_import` / `monitor_api` / `none` |
| updated_at | `timestamptz` | not null default now() | 最近同步时间 |
| （约束） | `unique (project_id, provider, region, item)` | — | 同步 upsert 键 |
| （索引） | `cloud_sync_supplement_project_idx` | `(tenant_id, project_id, provider)` | 按项目/厂商查询（V13，T3-04） |

### inventory_import

资产清单导入暂存与四类比对结果（T3-09，D-09）；启用并强制行级安全。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | 租户标识（行级安全策略列） |
| project_id | `uuid` | not null references project(id) | — |
| filename | `varchar(255)` | not null | 上传文件名（脱敏保存） |
| status | `varchar(32)` | not null default 'pending' | `pending` / `applied` |
| total_rows | `int` | not null | 主机清单数据行数 |
| matched_count | `int` | not null default 0 | 已匹配数量 |
| uncollected_count | `int` | not null default 0 | 清单有未采集数量 |
| extra_count | `int` | not null default 0 | 已采集清单无数量 |
| conflict_count | `int` | not null default 0 | 字段冲突数量 |
| diff_json | `jsonb` | not null | 四类比对明细与桶行（`DiffPayload`） |
| created_by | `uuid` | not null | 上传人 |
| created_at | `timestamptz` | not null default now() | — |
| applied_at | `timestamptz` | — | 确认合并时间 |
| applied_by | `uuid` | — | 确认合并人 |
| （索引） | `inventory_import_project_idx` | `(tenant_id, project_id, created_at desc)` | 按项目查询导入批次（V15） |

### inventory_adjustment

资产清单导入字段冲突解决与调整记录（T3-09，D-09），只追加；启用并强制行级安全。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | 租户标识（行级安全策略列） |
| project_id | `uuid` | not null references project(id) | — |
| import_id | `uuid` | not null references inventory_import(id) | 导入批次 |
| host_id | `uuid` | references host(id) | 冲突主机 |
| field_name | `varchar(64)` | not null | 冲突字段（`hostname` / `app_name`） |
| collected_value | `text` | — | 采集值 |
| import_value | `text` | — | 清单值 |
| chosen_source | `varchar(16)` | not null | 最终选择：`collected` / `import` |
| created_by | `uuid` | not null | 操作人 |
| created_at | `timestamptz` | not null default now() | — |
| （索引） | `inventory_adjustment_import_idx` | `(tenant_id, project_id, import_id)` | 按导入批次查询调整记录（V15） |

### metric_1m

1 分钟粒度性能指标，按天分区（P-01）；partition by range (ts)

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| tenant_id | `uuid` | not null | — |
| host_id | `uuid` | not null | — |
| metric | `varchar(16)` | not null | cpu / mem / disk_iops_r / disk_iops_w / disk_bps_r / disk_bps_w / disk_used / net_rx / net_tx |
| ts | `timestamptz` | not null | — |
| avg | `double` | precision not null | — |
| max | `double` | precision not null | — |
| source | `varchar(16)` | not null default '' | 指标来源（V20，A-04）：`agent` / `ssh` / `winrm` / `cloud_api`；空串表示历史数据或来源未知；同分钟冲突按 Agent > 无代理 > 云 API 优先级取优 |
| （索引） | `ux_metric_1m_tenant_host_metric_ts` | `unique (tenant_id, host_id, metric, ts)` | V16 唯一索引，支持 COPY + 幂等 upsert 与按租户/主机/指标/时间范围查询 |

### metric_gap

性能指标缺失时段（连续无数据 > 1 小时，P-03，V17）；启用并强制行级安全（`FORCE ROW LEVEL SECURITY`），供 T3-16 性能曲线在前端标灰渲染。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | not null references project(id) | — |
| host_id | `uuid` | not null references host(id) | — |
| start_ts | `timestamptz` | not null | 缺口起点（含最后一条连续样本时间） |
| end_ts | `timestamptz` | not null | 缺口终点 |
| created_at | `timestamptz` | not null default now() | — |
| updated_at | `timestamptz` | not null default now() | — |
| （约束） | `unique (tenant_id, host_id, start_ts)` | — | 幂等 upsert |
| （索引） | `idx_metric_gap_tenant_host_range` | `(tenant_id, host_id, start_ts, end_ts)` | 按主机时间范围查询缺失时段 |

### metric_stat

统计值：平均值、P95、峰值（P-02）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| host_id | `uuid` | not null | — |
| tenant_id | `uuid` | not null | — |
| metric | `varchar(16)` | not null | — |
| window_days | `int` | not null | — |
| avg | `double` | precision | — |
| p95 | `double` | precision | — |
| peak | `double` | precision | — |
| （约束） | `primary key (host_id, metric)` | — | — |

统计口径（T3-13）：主键 `(host_id, metric)` 保存每台主机每指标最新一次窗口重算结果（覆盖写入，记录 `window_days` 为 7/14/30，默认 14）；`avg` 为窗口内 `metric_1m.avg` 的均值，`p95` 为 `percentile_cont(0.95) within group (order by metric_1m.avg)`，`peak` 为 `max(metric_1m.max)`；窗口为 `[now - window_days, now]`，空窗口不写入新行且保留历史统计值（`metric_1m` 分区过期删除后统计值长期保留）。

### connection

去重后的网络连接（A-01）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | not null | — |
| src_host | `uuid` | not null | — |
| dst_ip | `inet` | not null | — |
| dst_port | `int` | not null | — |
| process | `varchar(128)` | — | — |
| protocol | `varchar(16)` | not null default `'tcp'` | 连接协议：`tcp` / `udp`（V18，T3-01） |
| process_args | `jsonb` | not null default `'[]'` | 进程启动参数 JSON 数组（V18，T3-01） |
| first_seen | `timestamptz` | not null | — |
| last_seen | `timestamptz` | not null | — |
| count | `bigint` | not null | — |
| （约束） | `unique (project_id, src_host, dst_ip, dst_port, protocol)` | — | V18 唯一索引 `ux_connection_project_src_dst_port_protocol`，区分同端口的 TCP/UDP |

### assessment_auto

自动评估结果，可重算（E-01、E-02）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| host_id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| rule_version | `varchar(16)` | not null | — |
| strategy | `varchar(16)` | not null | — |
| sizing | `jsonb` | — | — |
| reasons | `jsonb` | not null | — |
| computed_at | `timestamptz` | not null default now() | — |

### assessment_override

人工调整记录，只追加（E-11）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| host_id | `uuid` | not null | — |
| field | `varchar(16)` | not null | strategy / sizing / app |
| old_value | `text` | — | — |
| new_value | `text` | not null | — |
| reason | `text` | not null | — |
| created_by | `uuid` | not null | — |
| created_at | `timestamptz` | not null default now() | — |

### assessment_version

定版快照，触发器禁止修改（E-12）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | not null | — |
| no | `int` | not null | — |
| frozen_by | `uuid` | not null | — |
| frozen_at | `timestamptz` | not null default now() | — |
| snapshot | `jsonb` | not null | — |
| （约束） | `unique (project_id, no)` | — | — |

### risk

风险清单（E-10）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | not null | — |
| level | `varchar(8)` | not null | high / medium / low |
| type | `varchar(32)` | not null | — |
| target_type | `varchar(16)` | not null | — |
| target_id | `uuid` | — | — |
| status | `varchar(16)` | not null default 'open' | open / resolved / accepted |

### survey_answer

问卷答案，每次修改一条（C-01、C-02）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| application_id | `uuid` | not null references application(id) | — |
| fields | `jsonb` | not null | — |
| filled_by | `varchar(128)` | not null | — |
| filled_at | `timestamptz` | not null default now() | — |

### survey_link

免登录问卷链接（C-02）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| token | `varchar(64)` | primary key | — |
| tenant_id | `uuid` | not null | — |
| application_id | `uuid` | not null references application(id) | — |
| expires_at | `timestamptz` | not null | — |

### migration_task

数据迁移任务（DB-01、ST-01）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | not null references project(id) | — |
| node_id | `uuid` | references node(id) | — |
| type | `varchar(8)` | not null | db / obj / file |
| name | `varchar(128)` | not null | — |
| source | `jsonb` | not null | — |
| target | `jsonb` | not null | — |
| options | `jsonb` | not null default '{}' | — |
| stage | `varchar(16)` | not null | — |
| status | `varchar(16)` | not null | — |
| total_bytes | `bigint` | — | — |
| done_bytes | `bigint` | not null default 0 | — |
| lag_seconds | `int` | — | — |
| created_by | `uuid` | not null | — |
| created_at | `timestamptz` | not null default now() | — |

### migration_diff

迁移校验差异（DB-04、ST-09）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| task_id | `uuid` | not null references migration_task(id) | — |
| path | `varchar(1024)` | not null | — |
| reason | `varchar(32)` | not null | — |

### ai_call_log

模型调用日志（I-04）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | — | — |
| user_id | `uuid` | not null | — |
| model | `varchar(64)` | not null | — |
| masked_summary | `text` | — | — |
| tools | `jsonb` | — | — |
| created_at | `timestamptz` | not null default now() | — |

### audit_log

审计日志，按月分区（D-11）；partition by range (created_at)

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | not null | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | — | V4 新增；登录等与项目无关的操作为空，按项目查询与导出以此过滤 |
| actor | `varchar(128)` | not null | 操作人用户标识 |
| action | `varchar(64)` | not null | 动作，取值见 `AuditActions` |
| target | `varchar(255)` | — | 操作对象（项目名、邮箱、用户标识等） |
| detail | `jsonb` | — | 详情，键值随动作而定 |
| created_at | `timestamptz` | not null default now() | — |

索引：`audit_log_project_idx (tenant_id, project_id, created_at desc)`（V4）。

写入与查询说明（T1-06）：

- 不启用行级安全、也不在 MyBatis-Plus 租户插件拦截范围内，写入与查询都显式带 `tenant_id`。
- 分区由 V4 迁移预建当月与下月，之后由 `AuditPartitionMaintainer` 每日 02:10 补建并清理（保留 ≥ 180 天）。
- 写入失败只记录日志，不影响业务事务。

## 3. 特殊约束

| 对象 | 说明 |
|---|---|
| `assessment_version_immutable` 触发器 | 禁止更新与删除定版快照；仅在会话参数 `cma.purge = on` 时允许（项目到期删除流程） |
| 行级安全策略 `tenant_isolation` | 作用于全部业务表并启用 FORCE；`tenant`、`app_user`、`invitation`、`account_activation`、`node_registration_token`、`node_directory`、`metric_1m`、`audit_log` 等原本就不启用 RLS 的表除外 |
| 分区维护 | `metric_1m` 由 `MetricPartitionMaintainer` 在启动与每日 02:15 预建今天（UTC）起未来 3 天日分区（`metric_1m_yyyyMMdd`，属主与主表一致为 `cma_app`）；清理口径：当天及未来分区不删，非空分区逐租户建立 `TenantContext` 校验是否存在 `project.end_date + 30 天 >= 今天` 的有效数据，均已过期才删，空分区在上界 `<= 今天 - 30 天` 时删除；`audit_log` 由 `AuditPartitionMaintainer` 每日 02:10 预建当月与下月分区，并删除上界早于「今天 − 180 天」的分区（T3-12、T1-06） |

### 3.1 多租户隔离的执行方式（T1-02）

| 层 | 机制 | 说明 |
|---|---|---|
| 应用层 | MyBatis-Plus 租户插件 | 自动为业务表追加 `tenant_id` 条件；默认拦截，只放行 `tenant`、`app_user`、`invitation`、`account_activation`、`node_registration_token`、`node_directory` 与 `flyway_*`（无租户上下文的表由仓储显式带租户条件） |
| 数据库层 | 行级安全（FORCE）+ 会话参数 | 连接取出时执行 `set_config('app.tenant_id', <租户>, false)`；无租户上下文时写入哨兵 `00000000-0000-0000-0000-000000000000`，策略比较不成立、查不到任何行。V6 起强制行级安全（`force row level security`），表属主同样受策略约束（任务 #14） |
| 文件存储 | 对象路径前缀 | `{tenant_id}/{project_id}/`，读写前由 `ObjectPathGuard` 校验前缀，越界返回 `40301` |

应用账号：应用数据库账号必须是**非超级用户且不带 `BYPASSRLS` 的表属主**（默认 `cma_app`），控制台以该账号执行 Flyway 与业务读写；compose/离线包通过 `deploy/compose/initdb/01-app-role.sh` 幂等创建该账号并在升级时转移既有对象所有权；超级用户（默认 `cma`）仅用于初始化、运维与备份恢复。

无租户上下文的路径（任务 #14，V6 启用 FORCE ROW LEVEL SECURITY 后逐项处理）：

- 节点注册（免认证）：校验令牌后在事务开始前按令牌的租户与创建人建立 `TenantContext`，在同一事务内写 `node` 与 `node_directory`。
- 节点握手：先从不启用行级安全的 `node_directory` 解析租户（同时校验证书 CN 与 `node_id`），再建立上下文调用 `node` 查询；握手前的查找才能看到该节点。
- gRPC 流内后续消息：每条 `onNext` 回调都显式建立本节点的租户上下文并在结束后恢复，不依赖回调线程复用（避免落到哨兵租户被静默丢弃）。
- 定时任务：节点状态推送按订阅的「租户 + 项目」建立上下文；账本清理按 `node_directory` 中的租户逐个建立上下文，单个租户失败只记录告警并继续其余租户。
- 集成测试中直接操作 RLS 表（`NodeIT`、`PermissionIT`、`ProjectIT`、`TenantIsolationIT` 的造数与断言）同样通过 `TenantContext.runAs/callAs` 建立上下文。

运维与限制：

- 策略使用 `nullif(current_setting('app.tenant_id', true), '')::uuid`：未设置该会话参数的连接（例如 DBA 直接查询）看到 0 行而不是报错；需要查看某租户数据时先执行 `select set_config('app.tenant_id', '<租户 UUID>', false)`。
- 超级用户与带 `BYPASSRLS` 属性的角色始终绕过行级安全：**数据库备份与恢复须使用超级用户**（如 `pg_dump`），否则导出的业务表为空；应用账号不得授予 `SUPERUSER` 或 `BYPASSRLS`（否则 FORCE RLS 不生效）。
- 后续 Flyway 脚本如包含对业务表的回填 DML，需要在同一脚本内先建立 `app.tenant_id` 上下文或由超级用户执行；纯 DDL 不受行级安全影响。

## 4. ER 关系

```
tenant 1─n app_user
tenant 1─n project 1─n member n─1 app_user
project 1─n application 1─n host
project 1─n collect_task      node 1─n collect_task / migration_task
collect_task 1─n perf_sampling      host 1─n perf_sampling
host 1─n host_snapshot / host_middleware / metric_1m / metric_stat / connection(src)
host 1─1 assessment_auto      host 1─n assessment_override
project 1─n assessment_version / risk / migration_task 1─n migration_diff
application 1─n survey_answer / survey_link
```
