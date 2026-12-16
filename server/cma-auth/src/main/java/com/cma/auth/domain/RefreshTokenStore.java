package com.cma.auth.domain;

import java.util.Optional;
import java.util.UUID;

/**
 * 刷新令牌（7 天）的保存与吊销，会话存 Redis（架构 5.3）。
 * 令牌为不透明随机串，服务端只保存其摘要；刷新时轮换，旧令牌立即失效。
 */
public interface RefreshTokenStore {

    /** 签发新的刷新令牌 */
    String issue(UUID userId, UUID tenantId);

    /** 校验并一次性消费刷新令牌（轮换）：有效时删除并返回会话，无效或已过期返回空 */
    Optional<Session> consume(String token);

    /** 吊销刷新令牌（退出登录）；令牌不存在时静默忽略 */
    void revoke(String token);

    /** 刷新令牌对应的会话 */
    record Session(UUID userId, UUID tenantId) {}
}
