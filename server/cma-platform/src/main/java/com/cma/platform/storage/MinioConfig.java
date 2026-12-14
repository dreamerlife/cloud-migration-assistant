package com.cma.platform.storage;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** MinIO 客户端与存储桶初始化；ObjectStore 的实现见 T1-07 */
@Configuration
@EnableConfigurationProperties(StorageProperties.class)
public class MinioConfig {

    private static final Logger log = LoggerFactory.getLogger(MinioConfig.class);

    @Bean
    public MinioClient minioClient(StorageProperties props) {
        return MinioClient.builder().endpoint(props.endpoint()).credentials(props.accessKey(), props.secretKey()).build();
    }

    /** 存储桶不存在时创建；对象存储不可用不阻止启动，由健康检查反映 */
    @Bean
    public ApplicationRunner bucketInitializer(MinioClient client, StorageProperties props) {
        return args -> {
            if (!props.autoCreateBucket()) {
                return;
            }
            try {
                if (!client.bucketExists(BucketExistsArgs.builder().bucket(props.bucket()).build())) {
                    client.makeBucket(MakeBucketArgs.builder().bucket(props.bucket()).build());
                    log.info("created bucket {}", props.bucket());
                }
            } catch (Exception e) {
                log.warn("object storage unavailable at startup ({}): {}", props.endpoint(), e.getMessage());
            }
        };
    }
}
