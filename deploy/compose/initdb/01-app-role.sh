#!/bin/sh
# PostgreSQL 初始化脚本（任务 #14 收尾）：创建非超级用户的应用账号，并让其拥有 public 模式与既有对象。
# 控制台以该账号执行 Flyway 与业务读写 —— 表属主受 FORCE ROW LEVEL SECURITY 约束，数据库层隔离才真正生效；
# POSTGRES_USER（默认 cma）保留为超级用户，仅用于初始化、运维与备份恢复。
set -eu

APP_USER="${CMA_APP_DB_USER:-cma_app}"
APP_PASSWORD="${CMA_APP_DB_PASSWORD:-${POSTGRES_PASSWORD:-}}"
if [ -z "${APP_PASSWORD}" ]; then
  echo "需要 CMA_APP_DB_PASSWORD 或 POSTGRES_PASSWORD" >&2
  exit 1
fi

psql -v ON_ERROR_STOP=1 --username "${POSTGRES_USER:?}" --dbname "${POSTGRES_DB:?}" \
  -v app_user="$APP_USER" -v app_password="$APP_PASSWORD" <<'EOSQL'
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS',
              :'app_user', :'app_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'app_user')
\gexec

SELECT format('ALTER ROLE %I LOGIN PASSWORD %L NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS',
              :'app_user', :'app_password')
\gexec

SELECT format('GRANT CONNECT ON DATABASE %I TO %I', current_database(), :'app_user')
\gexec

-- public 模式归应用账号所有，Flyway 以其账号建表，表属主即应用账号
SELECT format('ALTER SCHEMA public OWNER TO %I', :'app_user')
\gexec
SELECT format('GRANT USAGE, CREATE ON SCHEMA public TO %I', :'app_user')
\gexec

-- 既有数据卷升级：把 POSTGRES_USER 名下的表、分区、序列、视图与函数转给应用账号（新库为空操作）
SELECT format('ALTER TABLE public.%I OWNER TO %I', c.relname, :'app_user')
FROM pg_class c
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p') AND pg_get_userbyid(c.relowner) = current_user
\gexec

SELECT format('ALTER SEQUENCE public.%I OWNER TO %I', c.relname, :'app_user')
FROM pg_class c
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'public' AND c.relkind = 'S' AND pg_get_userbyid(c.relowner) = current_user
\gexec

SELECT format('ALTER VIEW public.%I OWNER TO %I', c.relname, :'app_user')
FROM pg_class c
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE n.nspname = 'public' AND c.relkind = 'v' AND pg_get_userbyid(c.relowner) = current_user
\gexec

SELECT format('ALTER FUNCTION public.%I(%s) OWNER TO %I',
              p.proname, pg_get_function_identity_arguments(p.oid), :'app_user')
FROM pg_proc p
JOIN pg_namespace n ON n.oid = p.pronamespace
WHERE n.nspname = 'public' AND pg_get_userbyid(p.proowner) = current_user
\gexec
EOSQL
