# 数据库设计

> 维护规则：每次新增 Flyway 脚本，同步更新本文档与 `changelog.md`。本文档由 `V1__init.sql` 生成初版，以脚本为准。

| 项 | 内容 |
|---|---|
| 数据库 | PostgreSQL 15 |
| 迁移工具 | Flyway，脚本位于 `server/cma-app/src/main/resources/db/migration/` |
| 当前版本 | V5 |
| 主键 | UUIDv7 |
| 时间类型 | `timestamptz` |
| 多租户 | 业务表带 `tenant_id`，启用行级安全，策略 `tenant_id = current_setting('app.tenant_id')::uuid`（架构 5.4） |

## 1. 表清单

| 表 | 说明 | 分区 |
|---|---|---|
| [`tenant`](#tenant) | 租户；私有化只有一个 | — |
| [`app_user`](#app_user) | 用户账号 | — |
| [`project`](#project) | 项目（PJ-01、PJ-02、PJ-06） | — |
| [`member`](#member) | 项目成员与角色（PJ-03） | — |
| [`node`](#node) | 采集节点与迁移执行节点 | — |
| [`node_registration_token`](#node_registration_token) | 节点注册令牌（24 小时、单次） | — |
| [`node_upload`](#node_upload) | 上报序号账本（按序号幂等） | — |
| [`application`](#application) | 应用（重要性、使用 SaaS 替代） | — |
| [`collect_task`](#collect_task) | 采集任务（D-01 ~ D-08） | — |
| [`host`](#host) | 合并后的主机记录（D-04） | — |
| [`host_snapshot`](#host_snapshot) | 每个来源的原始采集结果 | — |
| [`metric_1m`](#metric_1m) | 1 分钟粒度性能指标，按天分区（P-01） | range (ts) |
| [`metric_stat`](#metric_stat) | 统计值：平均值、P95、峰值（P-02） | — |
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
| created_at | `timestamptz` | not null default now() | — |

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
| created_at | `timestamptz` | not null default now() | — |
| （约束） | `unique (tenant_id, email)` | — | 邮箱在租户内唯一，跨租户可重名；登录时命中多个租户须指定 `tenantId` |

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
| role | `varchar(16)` | not null | ENGINEER / ARCHITECT / PM / CUSTOMER |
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
| role | `varchar(16)` | not null | 邀请时指定的角色 |
| expires_at | `timestamptz` | not null | 有效期 7 天 |
| accepted_at | `timestamptz` | — | 接受时间；令牌一次性有效 |
| created_by | `uuid` | not null | 邀请人 |
| created_at | `timestamptz` | not null default now() | — |

不启用行级安全：接受邀请发生在登录之前，此时还没有租户上下文（与 `app_user` 同理），租户条件由仓储显式追加；令牌摘要在全库唯一且不可猜测。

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

索引：`node_project_idx (tenant_id, project_id, last_seen desc)`（V5）。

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
启用行级安全；每日清理早于 14 天的记录（节点本地队列保留 7 天）。

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| node_id | `uuid` | not null references node(id) | 与 seq 组成主键 |
| tenant_id | `uuid` | not null | — |
| seq | `bigint` | not null | 上报序号 |
| kind | `varchar(32)` | not null | 消息类型（`NodeMessage.BodyCase` 名） |
| received_at | `timestamptz` | not null default now() | — |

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
| method | `varchar(16)` | not null | — |
| targets | `jsonb` | not null | — |
| options | `jsonb` | not null default '{}' | — |
| status | `varchar(16)` | not null | 词表由 T2-07 定稿；T1-04 归档项目时把未结束的 `pending` / `running` 任务置为 `stopped`，已结束的任务不改动 |
| percent | `int` | not null default 0 | — |
| created_by | `uuid` | not null | — |
| created_at | `timestamptz` | not null default now() | — |

### host

合并后的主机记录（D-04）

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| project_id | `uuid` | not null references project(id) | — |
| ip | `inet` | — | — |
| hostname | `varchar(255)` | — | — |
| os_name | `varchar(64)` | — | — |
| os_version | `varchar(64)` | — | — |
| vcpu | `int` | — | — |
| mem_gb | `int` | — | — |
| app_id | `uuid` | references application(id) | — |
| sources | `varchar(16)[]` | not null default '{}' | — |
| flags | `varchar(32)[]` | not null default '{}' | — |
| strategy | `varchar(16)` | — | 冗余当前策略，加速列表 |
| field_sources | `jsonb` | not null default '{}' | — |
| updated_at | `timestamptz` | not null default now() | — |
| （约束） | `unique (project_id, ip)` | — | — |

### host_snapshot

每个来源的原始采集结果

| 列 | 类型 | 约束 / 默认 | 说明 |
|---|---|---|---|
| id | `uuid` | primary key | — |
| tenant_id | `uuid` | not null | — |
| host_id | `uuid` | not null references host(id) | — |
| source | `varchar(16)` | not null | — |
| collected_at | `timestamptz` | not null | — |
| payload | `jsonb` | not null | — |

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
| first_seen | `timestamptz` | not null | — |
| last_seen | `timestamptz` | not null | — |
| count | `bigint` | not null | — |
| （约束） | `unique (project_id, src_host, dst_ip, dst_port)` | — | — |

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
| 行级安全策略 `tenant_isolation` | 作用于全部业务表；`tenant`、`app_user`、`metric_1m`、`audit_log` 以外 |
| 分区维护 | `metric_1m` 每天预建未来 3 天分区，采集周期结束 30 天后删除；`audit_log` 由 `AuditPartitionMaintainer` 每日 02:10 预建当月与下月分区，并删除上界早于「今天 − 180 天」的分区（T3-12、T1-06） |

### 3.1 多租户隔离的执行方式（T1-02）

| 层 | 机制 | 说明 |
|---|---|---|
| 应用层 | MyBatis-Plus 租户插件 | 自动为业务表追加 `tenant_id` 条件；默认拦截，只放行 `tenant`、`app_user` 与 `flyway_*`（`app_user` 在登录时尚无租户上下文，租户条件由仓储显式追加） |
| 数据库层 | 行级安全 + 会话参数 | 连接取出时执行 `set_config('app.tenant_id', <租户>, false)`；无租户上下文时写入哨兵 `00000000-0000-0000-0000-000000000000`，策略比较不成立、查不到任何行 |
| 文件存储 | 对象路径前缀 | `{tenant_id}/{project_id}/`，读写前由 `ObjectPathGuard` 校验前缀，越界返回 `40301` |

已知限制：PostgreSQL 的行级安全对表属主与超级用户不生效（V1 未使用 `force row level security`）。私有化 compose 中应用账号即建表账号且为超级用户，数据库层隔离目前依赖应用层插件兜底；是否改用非属主应用账号或启用 `force row level security` 待迭代 1 评审决定。

## 4. ER 关系

```
tenant 1─n app_user
tenant 1─n project 1─n member n─1 app_user
project 1─n application 1─n host
project 1─n collect_task      node 1─n collect_task / migration_task
host 1─n host_snapshot / metric_1m / metric_stat / connection(src)
host 1─1 assessment_auto      host 1─n assessment_override
project 1─n assessment_version / risk / migration_task 1─n migration_diff
application 1─n survey_answer / survey_link
```
