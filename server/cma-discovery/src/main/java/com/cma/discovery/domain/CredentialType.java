package com.cma.discovery.domain;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;

/** 凭据类型（T2-01）：最小合理范围覆盖无代理采集的 SSH 与 WinRM 认证。 */
public enum CredentialType {
    SSH_PASSWORD("ssh_password"),
    SSH_KEY("ssh_key"),
    WINRM_PASSWORD("winrm_password"),
    CLOUD_AK_SK("cloud_ak_sk");

    private final String value;

    CredentialType(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static CredentialType parse(String value) {
        for (CredentialType type : values()) {
            if (type.value.equals(value)) {
                return type;
            }
        }
        throw new BizException(ErrorCode.BAD_REQUEST, "不支持的凭据类型");
    }
}
