package com.cma.auth.infra;

import com.cma.auth.domain.AccessTokenIssuer;
import com.cma.auth.domain.CmaPrincipal;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 访问令牌认证过滤器：仅在 Bearer 令牌有效时写入安全上下文 */
@ExtendWith(MockitoExtension.class)
class JwtAuthenticationFilterTest {

    private static final CmaPrincipal PRINCIPAL =
            new CmaPrincipal(UUID.randomUUID(), UUID.randomUUID(), "user@example.com");

    @Mock
    private AccessTokenIssuer accessTokens;

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletResponse filter(String authorization) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (authorization != null) {
            request.addHeader(HttpHeaders.AUTHORIZATION, authorization);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = new MockFilterChain();
        new JwtAuthenticationFilter(accessTokens).doFilter(request, response, chain);
        return response;
    }

    @Test
    void validTokenAuthenticates() throws Exception {
        when(accessTokens.parse("good-token")).thenReturn(Optional.of(PRINCIPAL));

        filter("Bearer good-token");

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        assertEquals(PRINCIPAL, authentication.getPrincipal());
    }

    @Test
    void invalidTokenLeavesRequestUnauthenticated() throws Exception {
        when(accessTokens.parse("bad-token")).thenReturn(Optional.empty());

        filter("Bearer bad-token");

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void missingHeaderIsIgnored() throws Exception {
        filter(null);

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        verifyNoInteractions(accessTokens);
    }

    @Test
    void nonBearerHeaderIsIgnored() throws Exception {
        filter("Basic dXNlcjpwYXNz");

        assertNull(SecurityContextHolder.getContext().getAuthentication());
        verifyNoInteractions(accessTokens);
    }

    @Test
    void tokenIsTrimmedAndChainContinues() throws Exception {
        when(accessTokens.parse("good-token")).thenReturn(Optional.of(PRINCIPAL));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer  good-token ");
        MockFilterChain chain = new MockFilterChain();

        new JwtAuthenticationFilter(accessTokens).doFilter(request, new MockHttpServletResponse(), chain);

        assertEquals(1, chain.getRequest() == null ? 0 : 1, "过滤器链必须继续执行");
        verify(accessTokens).parse("good-token");
    }
}
