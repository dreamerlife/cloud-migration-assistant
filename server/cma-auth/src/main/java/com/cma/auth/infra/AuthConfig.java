package com.cma.auth.infra;

import com.cma.auth.domain.LoginPolicy;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 认证相关的 Bean 装配：配置项与领域策略（时钟由 cma-platform 的 PlatformConfig 提供） */
@Configuration
@EnableConfigurationProperties(AuthProperties.class)
public class AuthConfig {

    @Bean
    public LoginPolicy loginPolicy() {
        return new LoginPolicy();
    }

    /**
     * 令牌过滤器只挂到安全过滤链（SecurityConfig），关闭 Spring Boot 的自动注册，
     * 避免同一次请求被解析两次。
     */
    @Bean
    public FilterRegistrationBean<JwtAuthenticationFilter> jwtAuthenticationFilterRegistration(
            JwtAuthenticationFilter filter) {
        FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
