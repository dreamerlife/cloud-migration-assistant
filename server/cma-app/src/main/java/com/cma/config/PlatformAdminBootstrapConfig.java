package com.cma.config;

import com.cma.auth.app.PlatformBootstrapService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 启动时幂等创建平台管理员（仅当配置了邮箱与密码且尚不存在平台管理员）。
 * 输出的日志只包含结果与邮箱，不记录密码。
 */
@Configuration
@EnableConfigurationProperties(BootstrapProperties.class)
public class PlatformAdminBootstrapConfig {

    private static final Logger log = LoggerFactory.getLogger(PlatformAdminBootstrapConfig.class);

    @Bean
    public ApplicationRunner platformAdminBootstrap(PlatformBootstrapService bootstrap,
                                                     BootstrapProperties properties) {
        return args -> {
            try {
                PlatformBootstrapService.Outcome outcome = bootstrap.ensurePlatformAdmin(
                        properties.platformAdminEmail(), properties.platformAdminPassword(),
                        properties.platformAdminName());
                switch (outcome) {
                    case CREATED -> log.info("平台管理员 bootstrap 完成：{}；请从部署配置移除 CMA_BOOTSTRAP_PLATFORM_ADMIN_* 环境变量",
                            properties.platformAdminEmail());
                    case EXISTS -> log.info("已存在平台管理员，跳过 bootstrap");
                    case NOT_CONFIGURED -> log.warn("未配置平台管理员 bootstrap 且尚不存在平台管理员；"
                            + "如需初始化请设置 CMA_BOOTSTRAP_PLATFORM_ADMIN_EMAIL 与 CMA_BOOTSTRAP_PLATFORM_ADMIN_PASSWORD");
                    case INCOMPLETE -> log.warn("平台管理员 bootstrap 配置不完整：需同时设置 "
                            + "CMA_BOOTSTRAP_PLATFORM_ADMIN_EMAIL 与 CMA_BOOTSTRAP_PLATFORM_ADMIN_PASSWORD");
                    default -> throw new IllegalStateException("未知的 bootstrap 结果：" + outcome);
                }
            } catch (RuntimeException e) {
                // 配置非法或创建失败时启动失败并给出明确原因；异常信息不包含密码明文
                log.error("平台管理员 bootstrap 失败：{}", e.getMessage());
                throw e;
            }
        };
    }
}
