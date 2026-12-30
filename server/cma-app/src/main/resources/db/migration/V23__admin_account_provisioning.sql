-- 平台/租户管理员开通账号（账号级管理身份 + 统一账号激活令牌）。
-- 1. tenant 区分平台保留租户与客户租户；2. app_user 增加管理身份（与项目角色正交）；
-- 3. 新增独立的 account_activation 表（不改造 invitation：项目成员邀请仍属于项目域）。
-- 不改变任何业务表行级安全策略，也不修改应用数据库账号权限。

alter table tenant
    add column kind varchar(16) not null default 'customer'
        check (kind in ('platform', 'customer'));

comment on column tenant.kind is '租户类型：platform 平台保留租户 / customer 客户租户';

-- 平台保留租户全局唯一，保证多副本启动时幂等复用同一平台租户
create unique index tenant_platform_singleton_idx on tenant (kind) where kind = 'platform';

alter table app_user
    add column admin_level varchar(16)
        check (admin_level in ('PLATFORM_ADMIN', 'TENANT_ADMIN'));

comment on column app_user.admin_level is '账号级管理身份：PLATFORM_ADMIN / TENANT_ADMIN；普通账号为空';

create index app_user_tenant_admin_idx on app_user (tenant_id, admin_level);

create table account_activation (
    id uuid primary key,
    tenant_id uuid not null references tenant(id),
    user_id uuid not null references app_user(id),
    token_hash varchar(64) not null unique,
    expires_at timestamptz not null,
    accepted_at timestamptz,
    revoked_at timestamptz,
    created_by uuid not null,
    created_at timestamptz not null default now()
);

create index account_activation_user_idx on account_activation (tenant_id, user_id, created_at desc);

-- 同一账号同时只保留一个未消费、未撤销的激活令牌
create unique index account_activation_active_user_uniq on account_activation (tenant_id, user_id)
    where accepted_at is null and revoked_at is null;

comment on table account_activation is
    '账号激活令牌：仅存 SHA-256 摘要，7 天有效、一次性、重发撤销旧令牌；账号激活发生在登录之前，无租户上下文，不启用行级安全（与 app_user、invitation 同理），按令牌摘要全库查询，其余读写显式带 tenant_id';
