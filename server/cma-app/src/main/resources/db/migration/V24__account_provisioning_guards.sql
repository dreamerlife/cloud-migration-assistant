-- 保留项目关系，按创建账号时的客户邀请事实标记来源；不从当前项目角色推断身份。
alter table app_user add column customer_account boolean not null default false;
update app_user u set customer_account = true
where exists (select 1 from invitation i where i.tenant_id = u.tenant_id and i.user_id = u.id);
comment on column app_user.customer_account is '项目邀请创建的客户账号，仅可分配客户角色';

-- 存量冲突交由运维核查，不自动删除、合并或提升账号。
alter table app_user add constraint app_user_customer_not_admin check (not customer_account or admin_level is null);
create unique index app_user_platform_admin_uniq on app_user (admin_level) where admin_level = 'PLATFORM_ADMIN';
create unique index app_user_first_admin_uniq on app_user (tenant_id) where admin_level = 'TENANT_ADMIN';

alter table invitation add column revoked_at timestamptz;
update invitation i set revoked_at = now()
where i.accepted_at is null and exists (
    select 1 from app_user u where u.tenant_id = i.tenant_id and u.id = i.user_id and u.password_hash is not null
);
update account_activation a set revoked_at = now()
where a.accepted_at is null and a.revoked_at is null and exists (
    select 1 from app_user u where u.tenant_id = a.tenant_id and u.id = a.user_id
        and (u.customer_account or u.password_hash is not null)
);
