package com.cma.it;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;

/** 测试专用接口 /api/v1/_it/** 免认证，其余路径仍走正式安全配置 */
@TestConfiguration
class ItSecurityConfig {

    @Bean
    @Order(0)
    SecurityFilterChain itSecurity(HttpSecurity http) throws Exception {
        http.securityMatcher("/api/v1/_it/**")
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(a -> a.anyRequest().permitAll());
        return http.build();
    }
}
