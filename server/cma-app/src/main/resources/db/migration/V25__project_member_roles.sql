-- 每个项目每名成员仍只有一行。原角色原样转成单元素数组，不推断或授予额外权限。
alter table member rename column role to roles;
alter table member alter column roles type varchar(16)[] using array[roles]::varchar(16)[];
-- 与 Role 中的顺序一致，使重复、混选、空数组、非法值或空元素均无法入库。
alter table member add constraint member_roles_valid check (
    roles::text[] in (
        '{ENGINEER}', '{ARCHITECT}', '{PM}', '{CUSTOMER}',
        '{ENGINEER,ARCHITECT}', '{ENGINEER,PM}', '{ARCHITECT,PM}', '{ENGINEER,ARCHITECT,PM}'
    )
);
comment on column member.roles is '按固定顺序存储服务方角色集合，客户角色独立';
