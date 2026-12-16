package com.cma.auth.infra;

import com.cma.common.AllowArchivedWrite;
import com.cma.common.BizException;
import com.cma.common.ProjectStatus;
import com.cma.common.ProjectStatusResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 归档项目只读守卫：写方法在已归档项目上返回 40302 */
@ExtendWith(MockitoExtension.class)
class ArchivedProjectInterceptorTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();

    static class SampleController {

        public void write() {}

        @AllowArchivedWrite
        public void unarchive() {}
    }

    @AllowArchivedWrite
    static class AllowedController {

        public void write() {}
    }

    @Mock
    private ProjectStatusResolver statusResolver;

    private ArchivedProjectInterceptor interceptor;

    private static HandlerMethod method(Class<?> type, String name) throws Exception {
        return new HandlerMethod(type.getDeclaredConstructor().newInstance(), type.getMethod(name));
    }

    private static MockHttpServletRequest request(String httpMethod, boolean withProject) {
        MockHttpServletRequest request = new MockHttpServletRequest(httpMethod, "/api/v1/projects/x");
        if (withProject) {
            request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
                    Map.of("projectId", PROJECT_ID.toString()));
        }
        return request;
    }

    @Test
    void rejectsWriteOnArchivedProject() throws Exception {
        interceptor = new ArchivedProjectInterceptor(statusResolver);
        when(statusResolver.resolve(PROJECT_ID)).thenReturn(Optional.of(ProjectStatus.ARCHIVED));

        BizException e = assertThrows(BizException.class, () -> interceptor.preHandle(
                request("POST", true), new MockHttpServletResponse(), method(SampleController.class, "write")));

        assertEquals(40302, e.code());
    }

    @Test
    void allowsWriteOnActiveProject() throws Exception {
        interceptor = new ArchivedProjectInterceptor(statusResolver);
        when(statusResolver.resolve(PROJECT_ID)).thenReturn(Optional.of(ProjectStatus.ACTIVE));

        assertTrue(interceptor.preHandle(request("PUT", true), new MockHttpServletResponse(),
                method(SampleController.class, "write")));
    }

    @Test
    void allowsReadOnArchivedProject() throws Exception {
        interceptor = new ArchivedProjectInterceptor(statusResolver);

        assertTrue(interceptor.preHandle(request("GET", true), new MockHttpServletResponse(),
                method(SampleController.class, "write")));
        verify(statusResolver, never()).resolve(any());
    }

    @Test
    void allowsAnnotatedMethodOnArchivedProject() throws Exception {
        interceptor = new ArchivedProjectInterceptor(statusResolver);

        assertTrue(interceptor.preHandle(request("POST", true), new MockHttpServletResponse(),
                method(SampleController.class, "unarchive")));
        verify(statusResolver, never()).resolve(any());
    }

    @Test
    void allowsAnnotatedClassOnArchivedProject() throws Exception {
        interceptor = new ArchivedProjectInterceptor(statusResolver);

        assertTrue(interceptor.preHandle(request("DELETE", true), new MockHttpServletResponse(),
                method(AllowedController.class, "write")));
        verify(statusResolver, never()).resolve(any());
    }

    @Test
    void skipsRequestsWithoutProjectContext() throws Exception {
        interceptor = new ArchivedProjectInterceptor(statusResolver);

        assertTrue(interceptor.preHandle(request("POST", false), new MockHttpServletResponse(),
                method(SampleController.class, "write")));
        verify(statusResolver, never()).resolve(any());
    }

    @Test
    void allowsWriteWhenProjectMissing() throws Exception {
        interceptor = new ArchivedProjectInterceptor(statusResolver);
        when(statusResolver.resolve(PROJECT_ID)).thenReturn(Optional.empty());

        assertTrue(interceptor.preHandle(request("POST", true), new MockHttpServletResponse(),
                method(SampleController.class, "write")));
    }

    @Test
    void ignoresNonHandlerRequests() {
        interceptor = new ArchivedProjectInterceptor(statusResolver);

        assertTrue(interceptor.preHandle(request("POST", true), new MockHttpServletResponse(), new Object()));
        verify(statusResolver, never()).resolve(any());
    }

    @Test
    void rejectsMalformedProjectId() throws Exception {
        interceptor = new ArchivedProjectInterceptor(statusResolver);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/projects/x");
        request.setParameter("projectId", "not-a-uuid");

        BizException e = assertThrows(BizException.class, () -> interceptor.preHandle(request,
                new MockHttpServletResponse(), method(SampleController.class, "write")));

        assertEquals(40001, e.code());
    }
}
