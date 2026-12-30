package com.cma.auth.infra;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * 管理员与账号开通 SQL。app_user 不在租户插件拦截范围内，所有查询显式带 tenant_id；
 * 平台管理员解析（findPlatformAdmin）按 admin_level 全局查平台保留租户内的账号。
 */
@Mapper
public interface AdminAccountMapper {

    @Select("select id, tenant_id, email, name, admin_level, customer_account, password_hash, created_at from app_user"
            + " where tenant_id = #{tenantId} and email = #{email}")
    List<AdminAccountRow> selectByEmail(@Param("tenantId") UUID tenantId, @Param("email") String email);

    @Select("select id, tenant_id, email, name, admin_level, customer_account, password_hash, created_at from app_user"
            + " where id = #{userId} and tenant_id = #{tenantId} for update")
    List<AdminAccountRow> selectById(@Param("userId") UUID userId, @Param("tenantId") UUID tenantId);

    @Select("select u.id, u.tenant_id, u.email, u.name, u.admin_level, u.customer_account, u.password_hash, u.created_at"
            + " from app_user u join tenant t on t.id = u.tenant_id"
            + " where u.admin_level = 'PLATFORM_ADMIN' and t.kind = 'platform'"
            + " order by u.created_at asc, u.id asc limit 1")
    List<AdminAccountRow> selectPlatformAdmin();

    @Select("select id, tenant_id, email, name, admin_level, customer_account, password_hash, created_at from app_user"
            + " where tenant_id = #{tenantId} order by created_at desc, id desc")
    List<AdminAccountRow> selectByTenant(@Param("tenantId") UUID tenantId);

    @Select({"<script>",
        "select id, tenant_id, email, name, admin_level, customer_account, password_hash, created_at from app_user",
        "where tenant_id = #{tenantId} and id in",
        "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
        "</script>"})
    List<AdminAccountRow> selectByIds(@Param("tenantId") UUID tenantId, @Param("ids") Collection<UUID> ids);

    @Insert("insert into app_user (id, tenant_id, email, name, password_hash, admin_level, created_at)"
            + " values (#{id}, #{tenantId}, #{email}, #{name}, #{passwordHash,jdbcType=VARCHAR},"
            + " #{adminLevel,jdbcType=VARCHAR}, #{createdAt})"
            + " on conflict do nothing")
    int insertAccount(@Param("id") UUID id, @Param("tenantId") UUID tenantId, @Param("email") String email,
                      @Param("name") String name, @Param("passwordHash") String passwordHash,
                      @Param("adminLevel") String adminLevel, @Param("createdAt") Instant createdAt);

    @Select("select id from tenant where id = #{tenantId} and kind = 'customer' for update")
    UUID lockCustomerTenant(@Param("tenantId") UUID tenantId);

    @Select("select exists(select 1 from app_user where tenant_id = #{tenantId} and admin_level = 'TENANT_ADMIN')")
    boolean hasTenantAdmin(@Param("tenantId") UUID tenantId);

    @Update("update app_user set admin_level = 'TENANT_ADMIN' where tenant_id = #{tenantId} and id = #{userId}"
            + " and admin_level is null and not customer_account and password_hash is not null")
    int grantTenantAdmin(@Param("tenantId") UUID tenantId, @Param("userId") UUID userId);
}
