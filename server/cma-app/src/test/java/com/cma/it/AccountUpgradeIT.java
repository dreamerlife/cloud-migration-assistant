package com.cma.it;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 从 V23 升级，保留历史项目关系，客户身份来自邀请而非项目角色。 */
class AccountUpgradeIT {

    @Test
    void preservesMembershipAndRevokesMismatchedActivations() {
        try (var pg = new PostgreSQLContainer<>("postgres:15")) {
            pg.start();
            var init = new JdbcTemplate(new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()));
            String password = UUID.randomUUID().toString();
            init.execute("create role cma_app login nosuperuser nobypassrls password '" + password + "'");
            init.execute("grant create, usage on schema public to cma_app");
            var source = new DriverManagerDataSource(pg.getJdbcUrl(), "cma_app", password);
            Flyway.configure().dataSource(source).target("23").load().migrate();
            try (var connection = new SingleConnectionDataSource(pg.getJdbcUrl(), "cma_app", password, true)) {
                var sql = new JdbcTemplate(connection);
                UUID tenant = UUID.randomUUID();
                UUID user = UUID.randomUUID();
                UUID project = UUID.randomUUID();
                sql.queryForObject("select set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
                sql.update("insert into tenant(id,name) values (?, '历史租户')", tenant);
                sql.update("insert into app_user(id,tenant_id,email,name) values (?,?,'client@example.org','客户')",
                        user, tenant);
                sql.update("insert into project(id,tenant_id,name,customer,clouds,start_date,end_date)"
                        + " values (?,?,'原项目','客户','{aliyun}',current_date,current_date)", project, tenant);
                sql.update("insert into member(project_id,tenant_id,user_id,role) values (?,?,?,'ENGINEER')",
                        project, tenant, user);
                sql.update("insert into invitation(id,tenant_id,project_id,user_id,token_hash,role,expires_at,created_by)"
                        + " values (gen_random_uuid(),?,?,?,'example','CUSTOMER',now()+interval '1 day',?)",
                        tenant, project, user, user);
                sql.update("insert into account_activation(id,tenant_id,user_id,token_hash,expires_at,created_by)"
                        + " values (gen_random_uuid(),?,?,'example-two',now()+interval '1 day',?)", tenant, user, user);
                Flyway.configure().dataSource(source).target("24").load().migrate();
                assertTrue(sql.queryForObject("select customer_account and admin_level is null from app_user"
                        + " where id=?", Boolean.class, user));
                assertTrue(sql.queryForObject("select revoked_at is not null from account_activation", Boolean.class));
                assertFalse(sql.queryForObject("select revoked_at is not null from invitation", Boolean.class));
                assertEquals("ENGINEER", sql.queryForObject("select role from member where user_id=?", String.class, user));
                Flyway.configure().dataSource(source).target("25").load().migrate();
                assertEquals("ENGINEER", sql.queryForObject("select roles[1] from member where user_id=?",
                        String.class, user));
                assertEquals(1, sql.queryForObject("select cardinality(roles) from member where user_id=?",
                        Integer.class, user));
                for (String invalid : java.util.List.of("{}", "{PM,CUSTOMER}", "{PM,PM}", "{UNKNOWN}", "{NULL}")) {
                    org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                            () -> sql.update("update member set roles=?::varchar[] where user_id=?", invalid, user));
                }
            }
        }
    }
}
