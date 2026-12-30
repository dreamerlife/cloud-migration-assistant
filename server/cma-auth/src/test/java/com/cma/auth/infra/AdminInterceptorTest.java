package com.cma.auth.infra;

import com.cma.auth.domain.AuthUser;
import com.cma.auth.domain.UserAccountRepository;
import com.cma.common.AdminLevel;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.RequireAdmin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/** 管理员身份拦截器：平台/租户管理员、普通账号、未登录与注解缺省 */
@ExtendWith(MockitoExtension.class)
class AdminInterceptorTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();

    static class SampleController {

        @RequireAdmin(AdminLevel.PLATFORM_ADMIN)
        public void platform() {}

        @RequireAdmin(AdminLevel.TENANT_ADMIN)
        public void tenant() {}

        public void open() {}
    }

    @Mock
    private UserAccountRepository accounts;

    private static HandlerMethod method(String name) throws Exception {
        return new HandlerMethod(new SampleController(), SampleController.class.getMethod(name));
    }

    private static void authenticate() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new com.cma.auth.domain.CmaPrincipal(USER_ID, TENANT_ID, "admin@example.com"), null, List.of()));
    }

    private static AuthUser user(AdminLevel level) {
        return new AuthUser(USER_ID, TENANT_ID, "admin@example.com", "管理员", "hash", 0, null, level, false);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void platformAdminPassesPlatformEndpointAndFailsTenantEndpoint() throws Exception {
        authenticate();
        when(accounts.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(user(AdminLevel.PLATFORM_ADMIN)));
        AdminInterceptor interceptor = new AdminInterceptor(accounts);

        assertTrue(interceptor.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(),
                method("platform")));
        BizException e = assertThrows(BizException.class, () -> interceptor.preHandle(
                new MockHttpServletRequest(), new MockHttpServletResponse(), method("tenant")));
        org.junit.jupiter.api.Assertions.assertEquals(40301, e.code());
    }

    @Test
    void tenantAdminPassesTenantEndpointAndFailsPlatformEndpoint() throws Exception {
        authenticate();
        when(accounts.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(user(AdminLevel.TENANT_ADMIN)));
        AdminInterceptor interceptor = new AdminInterceptor(accounts);

        assertTrue(interceptor.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(),
                method("tenant")));
        BizException e = assertThrows(BizException.class, () -> interceptor.preHandle(
                new MockHttpServletRequest(), new MockHttpServletResponse(), method("platform")));
        org.junit.jupiter.api.Assertions.assertEquals(40301, e.code());
    }

    @Test
    void normalOrMissingAccountIsForbidden() throws Exception {
        authenticate();
        when(accounts.findById(USER_ID, TENANT_ID)).thenReturn(Optional.of(user(null)));
        AdminInterceptor interceptor = new AdminInterceptor(accounts);
        BizException normal = assertThrows(BizException.class, () -> interceptor.preHandle(
                new MockHttpServletRequest(), new MockHttpServletResponse(), method("tenant")));
        org.junit.jupiter.api.Assertions.assertEquals(ErrorCode.FORBIDDEN.code(), normal.code());

        when(accounts.findById(USER_ID, TENANT_ID)).thenReturn(Optional.empty());
        BizException missing = assertThrows(BizException.class, () -> interceptor.preHandle(
                new MockHttpServletRequest(), new MockHttpServletResponse(), method("tenant")));
        org.junit.jupiter.api.Assertions.assertEquals(40301, missing.code());
    }

    @Test
    void unauthenticatedIsUnauthorized() throws Exception {
        AdminInterceptor interceptor = new AdminInterceptor(accounts);
        BizException e = assertThrows(BizException.class, () -> interceptor.preHandle(
                new MockHttpServletRequest(), new MockHttpServletResponse(), method("platform")));
        org.junit.jupiter.api.Assertions.assertEquals(40101, e.code());
    }

    @Test
    void endpointWithoutAnnotationIsNotChecked() throws Exception {
        AdminInterceptor interceptor = new AdminInterceptor(accounts);
        assertTrue(interceptor.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(),
                method("open")));
    }
}
