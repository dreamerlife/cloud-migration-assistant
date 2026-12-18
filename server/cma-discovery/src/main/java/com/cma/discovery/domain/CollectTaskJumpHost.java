package com.cma.discovery.domain;

/** 跳板机配置（T2-04/T2-07）：地址与该级独立凭据别名 */
public record CollectTaskJumpHost(String address, String credentialAlias) {
}
