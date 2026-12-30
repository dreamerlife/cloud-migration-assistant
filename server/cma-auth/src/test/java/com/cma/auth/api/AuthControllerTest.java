package com.cma.auth.api;

import com.cma.auth.app.AuthService;
import com.cma.auth.app.InvitationAcceptService;
import com.cma.auth.domain.AuthUser;
import com.cma.auth.domain.CmaPrincipal;
import com.cma.auth.domain.TokenPair;
import com.cma.common.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 认证接口：参数透传与返回结构映射；请求体校验与安全过滤链由 AuthIT 覆盖 */
@ExtendWith(MockitoExtension.class)
class AuthControllerTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final String EMAIL = "user@example.com";
    private static final String PASSWORD = "correct-horse";
    private static final TokenPair TOKENS = new TokenPair("access.jwt", "refresh-token", 900);
    private static final AuthUser USER =
            new AuthUser(USER_ID, TENANT_ID, EMAIL, "张三", "$2a$10$hash", 0, null, null, false);

    @Mock
    private AuthService authService;
    @Mock
    private InvitationAcceptService invitationAcceptService;

    private AuthController controller;

    @BeforeEach
    void setUp() {
        controller = new AuthController(authService, invitationAcceptService);
    }

    @Test
    void loginReturnsTokensAndUser() {
        when(authService.login(EMAIL, PASSWORD, TENANT_ID))
                .thenReturn(new AuthService.LoginResult(TOKENS, USER));

        ApiResponse<TokenResponse> res = controller.login(new LoginRequest(EMAIL, PASSWORD, TENANT_ID));

        assertEquals(0, res.code());
        assertEquals("access.jwt", res.data().accessToken());
        assertEquals("refresh-token", res.data().refreshToken());
        assertEquals(900, res.data().expiresIn());
        assertEquals(USER_ID, res.data().user().id());
        assertEquals(TENANT_ID, res.data().user().tenantId());
        assertEquals(EMAIL, res.data().user().email());
        assertEquals("张三", res.data().user().name());
        assertNull(res.data().user().adminLevel());
        verify(authService).login(EMAIL, PASSWORD, TENANT_ID);
    }

    @Test
    void refreshReturnsRotatedTokens() {
        when(authService.refresh("old-refresh")).thenReturn(new AuthService.LoginResult(TOKENS, USER));

        ApiResponse<TokenResponse> res = controller.refresh(new RefreshRequest("old-refresh"));

        assertEquals(0, res.code());
        assertEquals("refresh-token", res.data().refreshToken());
        verify(authService).refresh("old-refresh");
    }

    @Test
    void logoutRevokesToken() {
        ApiResponse<Void> res = controller.logout(new LogoutRequest("refresh-token"));

        assertEquals(0, res.code());
        assertNull(res.data());
        verify(authService).logout("refresh-token");
    }

    @Test
    void meReturnsCurrentUser() {
        when(authService.currentUser(new CmaPrincipal(USER_ID, TENANT_ID, EMAIL))).thenReturn(USER);

        ApiResponse<UserResponse> res = controller.me(new CmaPrincipal(USER_ID, TENANT_ID, EMAIL));

        assertEquals(0, res.code());
        assertEquals(EMAIL, res.data().email());
    }

    @Test
    void acceptInvitationReturnsTokens() {
        when(invitationAcceptService.accept("invite-token", PASSWORD))
                .thenReturn(new AuthService.LoginResult(TOKENS, USER));

        ApiResponse<TokenResponse> res = controller.acceptInvitation("invite-token",
                new AcceptInvitationRequest(PASSWORD));

        assertEquals(0, res.code());
        assertEquals("access.jwt", res.data().accessToken());
        verify(invitationAcceptService).accept("invite-token", PASSWORD);
    }
}
