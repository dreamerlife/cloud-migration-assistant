package com.cma.platform.storage;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.TenantContext;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.errors.MinioException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.util.Set;
import java.util.UUID;

/**
 * 文件存储的 MinIO 实现（T1-07，架构 5.4、ADR-08）。
 *
 * <p>每次读写前用 {@link ObjectPathGuard} 校验对象路径位于 {@code {tenantId}/{projectId}/} 之下：
 * 租户取自请求上下文，项目由调用方传入，跨租户与跨项目访问一律返回 40301。
 * 对象不存在的读取返回 40401，存储不可用返回 50001；日志只记录路径与异常类型，不记录凭据。
 */
@Service
public class MinioObjectStore implements ObjectStore {

    private static final Logger log = LoggerFactory.getLogger(MinioObjectStore.class);

    /** 对象大小未知时的分片大小，S3 要求不小于 5 MiB */
    private static final long UNKNOWN_SIZE_PART = 5L * 1024 * 1024;

    private static final Set<String> NOT_FOUND_CODES = Set.of("NoSuchKey", "NoSuchObject");

    private final MinioClient client;
    private final StorageProperties props;

    public MinioObjectStore(MinioClient client, StorageProperties props) {
        this.client = client;
        this.props = props;
    }

    @Override
    public String put(UUID projectId, String key, InputStream in, long size, String contentType) {
        UUID tenantId = requireTenant();
        String path = ObjectPathGuard.requireWithin(tenantId, projectId,
                ObjectPathGuard.prefix(tenantId, projectId) + ObjectPathGuard.normalize(key));
        PutObjectArgs.Builder args = PutObjectArgs.builder().bucket(props.bucket()).object(path)
                .stream(in, size, size < 0 ? UNKNOWN_SIZE_PART : -1);
        if (contentType != null && !contentType.isBlank()) {
            args.contentType(contentType);
        }
        try {
            client.putObject(args.build());
        } catch (MinioException | IOException | InvalidKeyException | NoSuchAlgorithmException e) {
            throw unavailable("put", path, e);
        }
        return path;
    }

    @Override
    public InputStream get(UUID projectId, String path) {
        String object = requireWithin(projectId, path);
        try {
            return client.getObject(GetObjectArgs.builder().bucket(props.bucket()).object(object).build());
        } catch (ErrorResponseException e) {
            throw notFoundOrUnavailable("get", object, e);
        } catch (MinioException | IOException | InvalidKeyException | NoSuchAlgorithmException e) {
            throw unavailable("get", object, e);
        }
    }

    @Override
    public void delete(UUID projectId, String path) {
        String object = requireWithin(projectId, path);
        try {
            client.removeObject(RemoveObjectArgs.builder().bucket(props.bucket()).object(object).build());
        } catch (ErrorResponseException e) {
            if (NOT_FOUND_CODES.contains(codeOf(e))) {
                return;
            }
            throw unavailable("delete", object, e);
        } catch (MinioException | IOException | InvalidKeyException | NoSuchAlgorithmException e) {
            throw unavailable("delete", object, e);
        }
    }

    private String requireWithin(UUID projectId, String path) {
        return ObjectPathGuard.requireWithin(requireTenant(), projectId, path);
    }

    private static UUID requireTenant() {
        String tenantId = TenantContext.tenantId();
        if (tenantId == null || tenantId.isBlank()) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return UUID.fromString(tenantId);
    }

    private static BizException notFoundOrUnavailable(String operation, String path, ErrorResponseException e) {
        if (NOT_FOUND_CODES.contains(codeOf(e))) {
            return new BizException(ErrorCode.NOT_FOUND, "文件不存在");
        }
        return unavailable(operation, path, e);
    }

    private static String codeOf(ErrorResponseException e) {
        return e.errorResponse() == null ? "" : String.valueOf(e.errorResponse().code());
    }

    private static BizException unavailable(String operation, String path, Exception e) {
        log.error("object storage {} failed: path={}, error={}", operation, path, e.getClass().getSimpleName(), e);
        return new BizException(ErrorCode.INTERNAL_ERROR, "对象存储不可用");
    }
}
