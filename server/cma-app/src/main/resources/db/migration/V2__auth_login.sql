-- T1-01 账号与登录：连续登录失败计数。
-- 锁定时间沿用 V1 的 app_user.locked_until；连续失败 5 次锁定 15 分钟，锁定时计数清零。

alter table app_user add column failed_attempts int not null default 0;

comment on column app_user.failed_attempts is '连续登录失败次数，达到 5 次锁定 15 分钟（T1-01）';
