package com.cma.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.StringSchema;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** OpenAPI 元数据（T0-05）；接口由 springdoc 从 @RestController 扫描生成，见 docs/api/README.md */
@Configuration
public class OpenApiConfig {

    /** 分发文件通过响应头传递摘要，springdoc 无法从 ResponseEntity 推断。 */
    @Bean
    public OpenApiCustomizer agentDownloadDigests() {
        return api -> {
            for (String file : new String[]{"install.ps1", "ca.crt"}) {
                var path = api.getPaths().get("/api/v1/public/agents/" + file);
                if (path != null) {
                    path.getGet().getResponses().get("200").addHeaderObject("X-Content-SHA256",
                            new Header().required(true).description("响应体的 SHA-256 十六进制摘要")
                                    .schema(new StringSchema().pattern("^[0-9a-f]{64}$")));
                }
            }
        };
    }

    @Bean
    public OpenAPI cmaOpenApi() {
        return new OpenAPI().info(new Info()
                .title("云迁移助手 API")
                .description("接口约定见 docs/api/README.md，错误码见 docs/api/errors.md")
                .version("1.0.0"));
    }
}
