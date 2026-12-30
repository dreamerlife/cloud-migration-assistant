package com.cma.auth.infra;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 账号激活令牌读写。account_activation 不启用行级安全（接受激活时尚无租户上下文），
 * 令牌摘要全库唯一不可猜测；除按摘要查询外，SQL 显式带 tenant_id 与 user_id。
 */
@Mapper
public interface AccountActivationMapper {

    @Insert("insert into account_activation (id, tenant_id, user_id, token_hash, expires_at, created_by, created_at)"
            + " values (#{id}, #{tenantId}, #{userId}, #{tokenHash}, #{expiresAt}, #{createdBy}, #{createdAt})"
            + " on conflict do nothing")
    int insertActivation(@Param("id") UUID id, @Param("tenantId") UUID tenantId, @Param("userId") UUID userId,
                         @Param("tokenHash") String tokenHash, @Param("expiresAt") Instant expiresAt,
                         @Param("createdBy") UUID createdBy, @Param("createdAt") Instant createdAt);

    @Select("select a.id, a.tenant_id, a.user_id, u.email, a.expires_at, a.accepted_at, a.revoked_at"
            + " from account_activation a"
            + " join app_user u on u.id = a.user_id and u.tenant_id = a.tenant_id"
            + " where a.token_hash = #{tokenHash}")
    List<AccountActivationRow> selectByTokenHash(@Param("tokenHash") String tokenHash);

    @Update("update account_activation set accepted_at = #{acceptedAt}"
            + " where id = #{id} and tenant_id = #{tenantId} and user_id = #{userId}"
            + " and accepted_at is null and revoked_at is null and expires_at > #{acceptedAt}")
    int markAccepted(@Param("tenantId") UUID tenantId, @Param("userId") UUID userId,
                     @Param("id") UUID id, @Param("acceptedAt") Instant acceptedAt);

    @Update("update account_activation set revoked_at = #{revokedAt}"
            + " where tenant_id = #{tenantId} and user_id = #{userId}"
            + " and accepted_at is null and revoked_at is null")
    int revokeActive(@Param("tenantId") UUID tenantId, @Param("userId") UUID userId,
                     @Param("revokedAt") Instant revokedAt);
}
