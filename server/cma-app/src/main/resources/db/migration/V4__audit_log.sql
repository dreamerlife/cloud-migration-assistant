-- 审计日志（T1-06，需求 D-11）：按项目查询与导出需要 project_id；按月分区自动创建。

alter table audit_log add column if not exists project_id uuid;

create index if not exists audit_log_project_idx on audit_log (tenant_id, project_id, created_at desc);

-- 预建当月与下月分区；后续分区由 AuditPartitionMaintainer 每日补建
do $$
declare
    month_start date := date_trunc('month', now())::date;
    part_name text;
    from_date date;
    to_date date;
begin
    for i in 0..1 loop
        from_date := (month_start + (i || ' month')::interval)::date;
        to_date := (month_start + ((i + 1) || ' month')::interval)::date;
        part_name := format('audit_log_%s', to_char(from_date, 'YYYYMM'));
        execute format('create table if not exists %I partition of audit_log for values from (%L) to (%L)',
            part_name, from_date, to_date);
    end loop;
end $$;
