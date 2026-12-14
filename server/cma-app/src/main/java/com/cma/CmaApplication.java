package com.cma;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 不使用 Spring Security 默认的内存账号（会在日志打印生成的密码）；账号体系见 T1-01 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@EnableScheduling
public class CmaApplication {

    public static void main(String[] args) {
        SpringApplication.run(CmaApplication.class, args);
    }
}
