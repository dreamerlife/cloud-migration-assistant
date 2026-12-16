package com.cma.auth.infra;

import com.cma.auth.domain.LoginPolicy;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/** 认证相关的 Bean 装配：配置项、时钟与领域策略 */
@Configuration
@EnableConfigurationProperties(AuthProperties.class)
public class AuthConfig {

    /** 统一使用 UTC 时钟，测试可替换为固定时钟 */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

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
