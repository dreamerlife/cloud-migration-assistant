package com.cma.auth.infra;

import com.cma.auth.domain.CmaPrincipal;
import com.cma.common.BizException;
import com.cma.common.Permission;
import com.cma.common.ProjectRoleContext;
import com.cma.common.ProjectRoleResolver;
import com.cma.common.RequirePerm;
import com.cma.common.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 权限拦截器：按项目解析角色并校验权限码 */
@ExtendWith(MockitoExtension.class)
class PermissionInterceptorTest {

    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();

    /** 标注样例：方法级与类级声明 */
    static class SampleController {

        @RequirePerm(Permission.TASK)
        public void task() {}

        public void open() {}
    }

    @RequirePerm(Permission.MEMBER)
    static class ClassAnnotatedController {

        public void manage() {}
    }

    @Mock
    private ProjectRoleResolver roleResolver;

    private PermissionInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new PermissionInterceptor(roleResolver);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new CmaPrincipal(USER_ID, TENANT_ID, "user@example.com"), null, List.of()));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        ProjectRoleContext.clear();
    }

    private static HandlerMethod method(Class<?> type, String name) throws Exception {
        return new HandlerMethod(type.getDeclaredConstructor().newInstance(), type.getMethod(name));
    }

    private static MockHttpServletRequest requestWithProjectInPath() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("projectId", PROJECT_ID.toString()));
        return request;
    }

    @Test
    void allowsMethodWithoutAnnotation() throws Exception {
        boolean allowed = interceptor.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(),
                method(SampleController.class, "open"));

        assertTrue(allowed);
        assertEquals(List.of(), ProjectRoleContext.roles());
        verify(roleResolver, never()).resolve(any(), any());
    }

    @Test
    void allowsPermittedRoleAndWritesContext() throws Exception {
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(List.of(Role.ENGINEER));

        boolean allowed = interceptor.preHandle(requestWithProjectInPath(), new MockHttpServletResponse(),
                method(SampleController.class, "task"));

        assertTrue(allowed);
        assertEquals(PROJECT_ID, ProjectRoleContext.projectId());
        assertEquals(List.of(Role.ENGINEER), ProjectRoleContext.roles());
    }

    @Test
    void deniesRoleWithoutPermission() throws Exception {
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(List.of(Role.PM));

        BizException e = assertThrows(BizException.class, () -> interceptor.preHandle(requestWithProjectInPath(),
                new MockHttpServletResponse(), method(SampleController.class, "task")));

        assertEquals(40301, e.code());
        assertEquals(List.of(), ProjectRoleContext.roles(), "被拒绝的请求不写角色上下文");
    }

    @Test
    void deniesNonMember() throws Exception {
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(List.of());

        BizException e = assertThrows(BizException.class, () -> interceptor.preHandle(requestWithProjectInPath(),
                new MockHttpServletResponse(), method(SampleController.class, "task")));

        assertEquals(40301, e.code());
        assertEquals("不是该项目的成员", e.getMessage());
    }

    @Test
    void readsClassLevelAnnotation() throws Exception {
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(List.of(Role.PM));

        assertTrue(interceptor.preHandle(requestWithProjectInPath(), new MockHttpServletResponse(),
                method(ClassAnnotatedController.class, "manage")));
    }

    @Test
    void resolvesProjectFromQueryParameter() throws Exception {
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(List.of(Role.ENGINEER));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setParameter("projectId", PROJECT_ID.toString());

        assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(),
                method(SampleController.class, "task")));
    }

    @Test
    void resolvesProjectFromHeader() throws Exception {
        when(roleResolver.resolve(PROJECT_ID, USER_ID)).thenReturn(List.of(Role.ENGINEER));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Project-Id", PROJECT_ID.toString());

        assertTrue(interceptor.preHandle(request, new MockHttpServletResponse(),
                method(SampleController.class, "task")));
    }

    @Test
    void deniesWhenProjectMissing() throws Exception {
        BizException e = assertThrows(BizException.class, () -> interceptor.preHandle(new MockHttpServletRequest(),
                new MockHttpServletResponse(), method(SampleController.class, "task")));

        assertEquals(40301, e.code());
        assertEquals("缺少项目上下文", e.getMessage());
    }

    @Test
    void rejectsMalformedProjectId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setParameter("projectId", "not-a-uuid");

        BizException e = assertThrows(BizException.class, () -> interceptor.preHandle(request,
                new MockHttpServletResponse(), method(SampleController.class, "task")));

        assertEquals(40001, e.code());
    }

    @Test
    void rejectsUnauthenticatedRequest() throws Exception {
        SecurityContextHolder.clearContext();

        BizException e = assertThrows(BizException.class, () -> interceptor.preHandle(requestWithProjectInPath(),
                new MockHttpServletResponse(), method(SampleController.class, "task")));

        assertEquals(40101, e.code());
    }

    @Test
    void ignoresNonHandlerRequests() {
        assertTrue(interceptor.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(),
                new Object()));
    }

    @Test
    void clearsContextAfterCompletion() {
        ProjectRoleContext.set(PROJECT_ID, List.of(Role.ENGINEER));

        interceptor.afterCompletion(new MockHttpServletRequest(), new MockHttpServletResponse(), null, null);

        assertEquals(List.of(), ProjectRoleContext.roles());
        assertNull(ProjectRoleContext.projectId());
    }
}
