package com.cma.platform.storage;

import java.io.InputStream;

/** 文件存储接口：私有化默认 MinIO，SaaS 可切换为所在云对象存储（S3 协议） */
public interface ObjectStore {

    /** 路径必须以 {tenantId}/{projectId}/ 开头（架构 5.4） */
    void put(String path, InputStream in, long size, String contentType);

    InputStream get(String path);

    void delete(String path);
}
