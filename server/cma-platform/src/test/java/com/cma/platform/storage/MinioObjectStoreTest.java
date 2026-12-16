package com.cma.platform.storage;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.TenantContext;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.errors.ServerException;
import io.minio.messages.ErrorResponse;
import okhttp3.Headers;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 文件存储：路径前缀强制、越权拒绝、存储异常映射（T1-07） */
@ExtendWith(MockitoExtension.class)
class MinioObjectStoreTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID OTHER_TENANT = UUID.randomUUID();
    private static final UUID OTHER_PROJECT = UUID.randomUUID();
    private static final String BUCKET = "cma";

    @Mock
    private MinioClient client;

    private MinioObjectStore store;

    @BeforeEach
    void setUp() {
        store = new MinioObjectStore(client, new StorageProperties("http://localhost:9000", "cma", "secret",
                BUCKET, true));
        TenantContext.set(TENANT.toString(), UUID.randomUUID().toString());
    }

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    private static ErrorResponseException errorResponse(String code) {
        Request request = new Request.Builder().url("http://localhost:9000/" + BUCKET + "/obj").build();
        Response response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(404)
                .message("Not Found").build();
        return new ErrorResponseException(new ErrorResponse(code, "msg", BUCKET, "obj", "", "", ""), response, "");
    }

    private static BizException assertBiz(ErrorCode expected, Runnable action) {
        BizException e = assertThrows(BizException.class, action::run);
        assertEquals(expected, e.errorCode());
        return e;
    }

    @Test
    void putComposesPathWithinTenantAndProject() throws Exception {
        String path = store.put(PROJECT, "reports/a.pdf", new ByteArrayInputStream(new byte[] {1}), 1,
                "application/pdf");

        assertEquals(TENANT + "/" + PROJECT + "/reports/a.pdf", path);
        ArgumentCaptor<PutObjectArgs> captor = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(client).putObject(captor.capture());
        assertEquals(BUCKET, captor.getValue().bucket());
        assertEquals(path, captor.getValue().object());
        assertEquals("application/pdf", captor.getValue().contentType());
    }

    @Test
    void putAcceptsUnknownSizeAndLeadingSlash() throws Exception {
        String path = store.put(PROJECT, "/logs/node-1.log", new ByteArrayInputStream(new byte[0]), -1, null);

        assertEquals(TENANT + "/" + PROJECT + "/logs/node-1.log", path);
        verify(client).putObject(any(PutObjectArgs.class));
    }

    @Test
    void putRejectsBlankAndTraversalKey() {
        assertBiz(ErrorCode.BAD_REQUEST,
                () -> store.put(PROJECT, "  ", new ByteArrayInputStream(new byte[0]), 0, null));
        assertBiz(ErrorCode.BAD_REQUEST,
                () -> store.put(PROJECT, "reports/../../etc/passwd", new ByteArrayInputStream(new byte[0]), 0,
                        null));
        verifyNoInteractions(client);
    }

    @Test
    void putRequiresTenantContext() {
        TenantContext.clear();

        assertBiz(ErrorCode.UNAUTHORIZED,
                () -> store.put(PROJECT, "a.txt", new ByteArrayInputStream(new byte[0]), 0, null));
        verifyNoInteractions(client);
    }

    @Test
    void putMapsStorageFailure() throws Exception {
        when(client.putObject(any(PutObjectArgs.class))).thenThrow(new ServerException("boom", 500, ""));

        assertBiz(ErrorCode.INTERNAL_ERROR,
                () -> store.put(PROJECT, "a.txt", new ByteArrayInputStream(new byte[0]), 0, null));
    }

    @Test
    void getReturnsObjectStream() throws Exception {
        GetObjectResponse response = new GetObjectResponse(Headers.of(), BUCKET, "", "obj",
                new ByteArrayInputStream(new byte[] {1, 2}));
        when(client.getObject(any(GetObjectArgs.class))).thenReturn(response);

        InputStream in = store.get(PROJECT, TENANT + "/" + PROJECT + "/reports/a.pdf");

        assertSame(response, in);
        ArgumentCaptor<GetObjectArgs> captor = ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(client).getObject(captor.capture());
        assertEquals(TENANT + "/" + PROJECT + "/reports/a.pdf", captor.getValue().object());
    }

    @Test
    void getRejectsOtherTenantPath() {
        assertBiz(ErrorCode.FORBIDDEN,
                () -> store.get(PROJECT, OTHER_TENANT + "/" + OTHER_PROJECT + "/reports/a.pdf"));
        verifyNoInteractions(client);
    }

    @Test
    void getRejectsOtherProjectInSameTenant() {
        assertBiz(ErrorCode.FORBIDDEN, () -> store.get(PROJECT, TENANT + "/" + OTHER_PROJECT + "/reports/a.pdf"));
        verifyNoInteractions(client);
    }

    @Test
    void getRejectsBlankAndTraversalPath() {
        assertBiz(ErrorCode.BAD_REQUEST, () -> store.get(PROJECT, "  "));
        assertBiz(ErrorCode.BAD_REQUEST, () -> store.get(PROJECT, TENANT + "/" + PROJECT + "/../../" + OTHER_TENANT
                + "/x"));
        verifyNoInteractions(client);
    }

    @Test
    void getMapsMissingObjectToNotFound() throws Exception {
        when(client.getObject(any(GetObjectArgs.class))).thenThrow(errorResponse("NoSuchKey"));

        assertBiz(ErrorCode.NOT_FOUND, () -> store.get(PROJECT, TENANT + "/" + PROJECT + "/a.txt"));
    }

    @Test
    void getMapsOtherStorageErrorToInternalError() throws Exception {
        when(client.getObject(any(GetObjectArgs.class))).thenThrow(errorResponse("InternalError"));

        assertBiz(ErrorCode.INTERNAL_ERROR, () -> store.get(PROJECT, TENANT + "/" + PROJECT + "/a.txt"));
    }

    @Test
    void deleteRemovesObject() throws Exception {
        store.delete(PROJECT, TENANT + "/" + PROJECT + "/reports/a.pdf");

        ArgumentCaptor<RemoveObjectArgs> captor = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).removeObject(captor.capture());
        assertEquals(TENANT + "/" + PROJECT + "/reports/a.pdf", captor.getValue().object());
    }

    @Test
    void deleteIgnoresMissingObject() throws Exception {
        doThrow(errorResponse("NoSuchKey")).when(client).removeObject(any(RemoveObjectArgs.class));

        assertDoesNotThrow(() -> store.delete(PROJECT, TENANT + "/" + PROJECT + "/a.txt"));
    }

    @Test
    void deleteRejectsOtherTenantPath() {
        assertBiz(ErrorCode.FORBIDDEN,
                () -> store.delete(PROJECT, OTHER_TENANT + "/" + OTHER_PROJECT + "/reports/a.pdf"));
        verifyNoInteractions(client);
    }

    @Test
    void deleteMapsStorageFailure() throws Exception {
        doThrow(new ServerException("boom", 500, "")).when(client).removeObject(any(RemoveObjectArgs.class));

        assertBiz(ErrorCode.INTERNAL_ERROR, () -> store.delete(PROJECT, TENANT + "/" + PROJECT + "/a.txt"));
    }
}
