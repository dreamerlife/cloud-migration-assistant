package com.cma.auth.infra;

import com.cma.common.ApiResponse;
import com.cma.common.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * 接口安全基线（T0-04）：无状态、关闭表单与 Basic 登录；健康检查、登录与免登录问卷放行，其余须认证。
 * 未认证返回 40101，无权限返回 40301。JWT 认证过滤器在 T1-01 加入。
 * OpenAPI 描述（T0-05）仅开发与测试环境免认证，生产环境须认证。
 */
@Configuration
public class SecurityConfig {

    private static final Set<String> OPENAPI_PROFILES = Set.of("dev", "test", "it");

    @Bean
    public SecurityFilterChain apiSecurity(HttpSecurity http, ObjectMapper mapper, Environment env,
                                           JwtAuthenticationFilter jwtAuthenticationFilter) throws Exception {
        final boolean openApiPublic = isOpenApiPublic(env);
        http.csrf(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> {
                    a.requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                            .requestMatchers("/api/v1/public/**").permitAll()
                            .requestMatchers("/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout")
                            .permitAll()
                            .requestMatchers("/api/v1/auth/invitations/**").permitAll()
                            // 节点注册：免认证，由 24 小时单次有效的注册令牌鉴权（T1-08）
                            .requestMatchers("/api/v1/nodes/register").permitAll();
                    if (openApiPublic) {
                        a.requestMatchers("/v3/api-docs", "/v3/api-docs/**").permitAll();
                    }
                    a.anyRequest().authenticated();
                })
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> write(res, mapper, ErrorCode.UNAUTHORIZED))
                        .accessDeniedHandler((req, res, ex) -> write(res, mapper, ErrorCode.FORBIDDEN)));
        return http.build();
    }

    private static boolean isOpenApiPublic(Environment env) {
        for (String profile : env.getActiveProfiles()) {
            if (OPENAPI_PROFILES.contains(profile)) {
                return true;
            }
        }
        return false;
    }

    static void write(HttpServletResponse res, ObjectMapper mapper, ErrorCode code) throws IOException {
        res.setStatus(code.httpStatus());
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        mapper.writeValue(res.getOutputStream(), ApiResponse.fail(code));
    }
}
