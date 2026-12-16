package com.cma.platform;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/** 平台公共 Bean：统一使用 UTC 时钟，测试可替换为固定时钟 */
@Configuration
public class PlatformConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
