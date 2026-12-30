package com.cma.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 首次部署平台管理员引导配置（cma.bootstrap.*），见 docs/ops/configuration.md。
 * 仅在不存在平台管理员时生效；密码只从环境变量读取，不写入仓库、镜像与日志；初始化完成后应移除。
 */
@ConfigurationProperties("cma.bootstrap")
public record BootstrapProperties(String platformAdminEmail, String platformAdminPassword, String platformAdminName) {}
