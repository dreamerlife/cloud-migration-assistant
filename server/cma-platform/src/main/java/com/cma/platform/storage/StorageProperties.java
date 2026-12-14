package com.cma.platform.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 对象存储配置（S3 协议，默认 MinIO），见 docs/ops/configuration.md */
@ConfigurationProperties("cma.storage")
public record StorageProperties(
        String endpoint,
        String accessKey,
        String secretKey,
        @DefaultValue("cma") String bucket,
        @DefaultValue("true") boolean autoCreateBucket) {

    /** 不输出密钥（技术约定：日志不记录凭据） */
    @Override
    public String toString() {
        return "StorageProperties[endpoint=" + endpoint + ", bucket=" + bucket + ", autoCreateBucket=" + autoCreateBucket + "]";
    }
}
