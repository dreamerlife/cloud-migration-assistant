package com.cma.discovery.domain;

/** 一条中间件/数据库识别结果（T2-09）：类型、版本（缺失为 null）、实例标识与识别依据。 */
public record MiddlewareDetection(MiddlewareType type, String version, String instanceKey,
                                  MiddlewareEvidence evidence) {
}
