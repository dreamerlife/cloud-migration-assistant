-- 成员邀请（T1-05，需求 PJ-03）：客户方成员通过邮箱邀请，首次登录时设置密码。
-- 令牌只保存 SHA-256 摘要，明文仅出现在邀请邮件链接中。

create table invitation (
    id uuid primary key,
    tenant_id uuid not null references tenant(id),
    project_id uuid not null references project(id),
    user_id uuid not null references app_user(id),
    token_hash varchar(64) not null unique,
    role varchar(16) not null,                          -- ENGINEER | ARCHITECT | PM | CUSTOMER
    expires_at timestamptz not null,
    accepted_at timestamptz,
    created_by uuid not null,
    created_at timestamptz not null default now()
);

create index invitation_project_idx on invitation (project_id, user_id);

-- 不启用行级安全：接受邀请发生在登录之前，此时还没有租户上下文（与 app_user 同理），
-- 租户条件由仓储显式追加；令牌摘要在全库唯一且不可猜测。
