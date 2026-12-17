package com.cma.discovery.domain;

/** 失败主机明细（对应协议 HostFailure；reason 为 T2-06 定稿的六类原因码或 unknown） */
public record CollectTaskFailure(String target, String reason, String detail) {
}
