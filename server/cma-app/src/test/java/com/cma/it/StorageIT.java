package com.cma.it;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 启动时自动创建存储桶，对象可写入、读取、删除 */
class StorageIT extends IntegrationTestBase {

    @Autowired
    MinioClient minio;

    @Test
    void bucketCreatedAndObjectRoundTrip() throws Exception {
        assertTrue(minio.bucketExists(BucketExistsArgs.builder().bucket("cma-it").build()));
        byte[] data = "hello".getBytes(StandardCharsets.UTF_8);
        String path = "t-1/p-1/it/hello.txt";
        minio.putObject(PutObjectArgs.builder().bucket("cma-it").object(path)
                .stream(new ByteArrayInputStream(data), data.length, -1).contentType("text/plain").build());
        try (InputStream in = minio.getObject(GetObjectArgs.builder().bucket("cma-it").object(path).build())) {
            assertEquals("hello", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        minio.removeObject(RemoveObjectArgs.builder().bucket("cma-it").object(path).build());
    }
}
