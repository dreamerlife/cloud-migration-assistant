package com.cma.auth.infra;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 租户目录读写。tenant 不在行级安全与租户插件范围内，SQL 显式按标识与类型过滤。 */
@Mapper
public interface TenantMapper {

    @Insert("insert into tenant (id, name, kind, created_at) values (#{id}, #{name}, #{kind}, #{createdAt})"
            + " on conflict do nothing")
    int insertTenant(@Param("id") UUID id, @Param("name") String name, @Param("kind") String kind,
                     @Param("createdAt") Instant createdAt);

    @Select("select id, name, kind, created_at from tenant where kind = 'platform'"
            + " order by created_at asc, id asc limit 1")
    List<TenantRow> selectPlatformTenant();

    @Select("select id, name, kind, created_at from tenant where id = #{tenantId}")
    List<TenantRow> selectById(@Param("tenantId") UUID tenantId);

    @Select("""
            select t.id as tenant_id, t.name as tenant_name, t.created_at as tenant_created_at,
                   u.id as admin_user_id, u.name as admin_name, u.email as admin_email,
                   (u.password_hash is not null) as admin_activated
            from tenant t
            left join lateral (
                select id, name, email, password_hash
                from app_user
                where tenant_id = t.id and admin_level = 'TENANT_ADMIN'
                order by created_at asc, id asc
                limit 1
            ) u on true
            where t.kind = 'customer'
            order by t.created_at desc, t.id desc
            """)
    List<TenantAdminRow> selectCustomerTenants();
}
