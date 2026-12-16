package com.cma.project.domain;

import java.util.Optional;
import java.util.UUID;

/**
 * 受邀账号读写端口（PJ-03）：app_user 不在租户插件的拦截范围内，租户条件由实现显式追加。
 */
public interface InvitedAccountRepository {

    /** 租户内按邮箱查账号 */
    Optional<InvitedAccount> findByEmail(UUID tenantId, String email);

    /** 新建尚未设置密码的账号，返回用户标识 */
    UUID create(UUID tenantId, String email, String name);

    /** 账号；activated 表示是否已设置密码 */
    record InvitedAccount(UUID id, String email, String name, boolean activated) {}
}
