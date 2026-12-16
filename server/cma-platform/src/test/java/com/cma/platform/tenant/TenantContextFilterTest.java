package com.cma.platform.tenant;

import com.cma.common.TenantAware;
import com.cma.common.TenantContext;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 租户上下文过滤器：请求内写入、请求后清理 */
class TenantContextFilterTest {

    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();

    private record Principal(UUID tenantId, UUID userId) implements TenantAware {}

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    private static void authenticate(Object principal) {
        Authentication authentication = new UsernamePasswordAuthenticationToken(principal, null, List.of());
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    @Test
    void writesContextDuringRequestAndClearsAfter() throws Exception {
        authenticate(new Principal(TENANT_ID, USER_ID));
        AtomicReference<String> tenantInChain = new AtomicReference<>();
        AtomicReference<String> userInChain = new AtomicReference<>();
        FilterChain chain = (request, response) -> {
            tenantInChain.set(TenantContext.tenantId());
            userInChain.set(TenantContext.userId());
        };

        new TenantContextFilter().doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

        assertEquals(TENANT_ID.toString(), tenantInChain.get());
        assertEquals(USER_ID.toString(), userInChain.get());
        assertNull(TenantContext.tenantId(), "请求结束后必须清理，避免线程复用串租户");
        assertNull(TenantContext.userId());
    }

    @Test
    void clearsContextWhenChainThrows() {
        authenticate(new Principal(TENANT_ID, USER_ID));
        FilterChain chain = (request, response) -> {
            throw new IllegalStateException("boom");
        };

        try {
            new TenantContextFilter().doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);
        } catch (Exception expected) {
            // 过滤器必须仍然清理上下文
        }

        assertNull(TenantContext.tenantId());
    }

    @Test
    void unauthenticatedRequestHasNoTenant() throws Exception {
        AtomicReference<String> tenantInChain = new AtomicReference<>("set");
        FilterChain chain = (request, response) -> tenantInChain.set(TenantContext.tenantId());

        new TenantContextFilter().doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

        assertNull(tenantInChain.get());
    }

    @Test
    void principalWithoutTenantIsIgnored() throws Exception {
        authenticate("anonymous-user");
        AtomicReference<String> tenantInChain = new AtomicReference<>("set");
        FilterChain chain = (request, response) -> tenantInChain.set(TenantContext.tenantId());

        new TenantContextFilter().doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

        assertNull(tenantInChain.get());
    }

    @Test
    void chainContinues() throws Exception {
        MockFilterChain chain = new MockFilterChain();

        new TenantContextFilter().doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

        assertNotNull(chain.getRequest(), "过滤器链必须继续执行");
    }
}
