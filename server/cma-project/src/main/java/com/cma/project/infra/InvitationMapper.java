package com.cma.project.infra;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 邀请读写。invitation 不在租户插件拦截范围内（接受邀请时还没有租户上下文），
 * 因此除按令牌摘要查询外，SQL 一律显式带租户条件。
 */
@Mapper
public interface InvitationMapper {

    @Insert("insert into invitation (id, tenant_id, project_id, user_id, token_hash, role, expires_at, created_by)"
            + " values (#{id}, #{tenantId}, #{projectId}, #{userId}, #{tokenHash}, #{role}, #{expiresAt}, #{createdBy})")
    int insertInvitation(@Param("id") UUID id, @Param("tenantId") UUID tenantId,
                         @Param("projectId") UUID projectId, @Param("userId") UUID userId,
                         @Param("tokenHash") String tokenHash, @Param("role") String role,
                         @Param("expiresAt") Instant expiresAt, @Param("createdBy") UUID createdBy);

    @Select("select i.id, i.tenant_id, i.project_id, i.user_id, i.role, i.expires_at, i.accepted_at, u.email"
            + " from invitation i join app_user u on u.id = i.user_id where i.token_hash = #{tokenHash} and i.revoked_at is null and u.tenant_id = i.tenant_id")
    List<InvitationRow> selectByTokenHash(@Param("tokenHash") String tokenHash);

    @Update("update invitation set accepted_at = #{acceptedAt}"
            + " where id = #{id} and tenant_id = #{tenantId} and user_id = #{userId}"
            + " and accepted_at is null and revoked_at is null and expires_at > #{acceptedAt}")
    int markAccepted(@Param("tenantId") UUID tenantId, @Param("userId") UUID userId,
                     @Param("id") UUID id, @Param("acceptedAt") Instant acceptedAt);

    @Update("update invitation set revoked_at = #{revokedAt}"
            + " where tenant_id = #{tenantId} and user_id = #{userId}"
            + " and accepted_at is null and revoked_at is null")
    int revokeActive(@Param("tenantId") UUID tenantId, @Param("userId") UUID userId,
                     @Param("revokedAt") Instant revokedAt);
}
