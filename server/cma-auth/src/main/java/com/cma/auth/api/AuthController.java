package com.cma.auth.api;

import com.cma.auth.app.AuthService;
import com.cma.auth.app.InvitationAcceptService;
import com.cma.auth.domain.CmaPrincipal;
import com.cma.common.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证与账号接口（T1-01、T1-05，需求 PJ-03）。
 * 登录、刷新、退出、接受邀请免认证；当前用户需携带访问令牌。
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final InvitationAcceptService invitationAcceptService;

    public AuthController(AuthService authService, InvitationAcceptService invitationAcceptService) {
        this.authService = authService;
        this.invitationAcceptService = invitationAcceptService;
    }

    @PostMapping("/login")
    public ApiResponse<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        AuthService.LoginResult result = authService.login(request.email(), request.password(), request.tenantId());
        return ApiResponse.ok(TokenResponse.of(result.tokens(), result.user()));
    }

    @PostMapping("/refresh")
    public ApiResponse<TokenResponse> refresh(@Valid @RequestBody RefreshRequest request) {
        AuthService.LoginResult result = authService.refresh(request.refreshToken());
        return ApiResponse.ok(TokenResponse.of(result.tokens(), result.user()));
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(@Valid @RequestBody LogoutRequest request) {
        authService.logout(request.refreshToken());
        return ApiResponse.ok(null);
    }

    @GetMapping("/me")
    public ApiResponse<UserResponse> me(@AuthenticationPrincipal CmaPrincipal principal) {
        return ApiResponse.ok(UserResponse.from(authService.currentUser(principal)));
    }

    /** 设置密码并直接登录（T1-05）：接受项目成员邀请或账号激活令牌 */
    @PostMapping("/invitations/{token}/accept")
    public ApiResponse<TokenResponse> acceptInvitation(@PathVariable String token,
                                                       @Valid @RequestBody AcceptInvitationRequest request) {
        AuthService.LoginResult result = invitationAcceptService.accept(token, request.password());
        return ApiResponse.ok(TokenResponse.of(result.tokens(), result.user()));
    }
}
