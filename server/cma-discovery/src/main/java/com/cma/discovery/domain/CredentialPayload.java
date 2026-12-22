package com.cma.discovery.domain;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.Ids;

/**
 * 经内存与 mTLS 流下发到节点 vault 的凭据明文载荷（T2-01）。
 * 不落控制台数据库、不写日志、不进入响应。
 */
public record CredentialPayload(String alias, CredentialType type, String username, byte[] secret,
                                String passphrase, boolean autoDelete, String version) {

    public CredentialPayload(String alias, CredentialType type, String username, byte[] secret,
                             String passphrase, boolean autoDelete) {
        this(alias, type, username, secret, passphrase, autoDelete, Ids.uuidv7().toString());
    }

    public CredentialPayload {
        if (alias == null || alias.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "凭据别名不能为空");
        }
        if (type == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "凭据类型不能为空");
        }
        if (username == null || username.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "用户名不能为空");
        }
        if (secret == null || secret.length == 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "凭据内容不能为空");
        }
        secret = secret.clone();
        passphrase = passphrase == null ? "" : passphrase;
    }
}
