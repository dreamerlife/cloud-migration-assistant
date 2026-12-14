package com.cma.platform.storage;

import io.minio.BucketExistsArgs;
import io.minio.MinioClient;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/** 健康检查组件名 minio：存储桶可访问且存在时为 UP */
@Component
public class MinioHealthIndicator implements HealthIndicator {

    private final MinioClient client;
    private final StorageProperties props;

    public MinioHealthIndicator(MinioClient client, StorageProperties props) {
        this.client = client;
        this.props = props;
    }

    @Override
    public Health health() {
        try {
            boolean exists = client.bucketExists(BucketExistsArgs.builder().bucket(props.bucket()).build());
            return (exists ? Health.up() : Health.down()).withDetail("bucket", props.bucket()).withDetail("exists", exists).build();
        } catch (Exception e) {
            return Health.down().withDetail("bucket", props.bucket()).withDetail("error", e.getClass().getSimpleName()).build();
        }
    }
}
