package com.cma.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** OpenAPI 元数据（T0-05）；接口由 springdoc 从 @RestController 扫描生成，见 docs/api/README.md */
@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI cmaOpenApi() {
        return new OpenAPI().info(new Info()
                .title("云迁移助手 API")
                .description("接口约定见 docs/api/README.md，错误码见 docs/api/errors.md")
                .version("1.0.0"));
    }
}
