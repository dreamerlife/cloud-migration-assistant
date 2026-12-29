package com.cma;

import com.cma.auth.app.AuthService;
import com.cma.auth.app.InvitationAcceptService;
import com.cma.auth.app.PlatformAdminService;
import com.cma.auth.app.TenantAdminService;
import com.cma.config.OpenApiConfig;
import com.cma.discovery.api.CollectTaskStream;
import com.cma.discovery.app.AgentInstallService;
import com.cma.discovery.app.CloudSyncService;
import com.cma.discovery.app.CollectTaskService;
import com.cma.discovery.app.InventoryImportService;
import com.cma.discovery.app.SamplingService;
import com.cma.discovery.app.CredentialService;
import com.cma.discovery.app.HostQueryService;
import com.cma.platform.audit.AuditQueryService;
import com.cma.platform.audit.AuditService;
import com.cma.nodegateway.api.NodeStatusStream;
import com.cma.nodegateway.domain.NodeCertificateAuthority;
import com.cma.perf.app.HostMetricsQueryService;
import com.cma.nodegateway.app.NodeManagementService;
import com.cma.nodegateway.app.NodeRegistrationService;
import com.cma.project.app.MemberService;
import com.cma.project.app.ProjectService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.security.servlet.ManagementWebSecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 离线导出 OpenAPI（T0-05）：只加载控制器与 springdoc，不连接数据库、Redis、MinIO，也不启动 gRPC。
 * 设置 -Dopenapi.output=<路径> 时写出 JSON；未设置时仅验证生成结果（mvn verify 会执行）。
 */
@SpringBootTest(classes = OpenApiExportTest.ExportApp.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "springdoc.api-docs.enabled=true",
                "logging.level.root=WARN"
        })
class OpenApiExportTest {

    @Configuration
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class,
            DataSourceTransactionManagerAutoConfiguration.class,
            FlywayAutoConfiguration.class,
            RedisAutoConfiguration.class,
            RedisRepositoriesAutoConfiguration.class,
            SecurityAutoConfiguration.class,
            ManagementWebSecurityAutoConfiguration.class,
            UserDetailsServiceAutoConfiguration.class
    })
    @Import(OpenApiConfig.class)
    @ComponentScan(basePackages = "com.cma", useDefaultFilters = false,
            includeFilters = {
                    @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = RestController.class),
                    @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = Controller.class)
            },
            excludeFilters = {
                    @ComponentScan.Filter(type = FilterType.REGEX, pattern = "com\\.cma\\.it\\..*"),
                    @ComponentScan.Filter(type = FilterType.CUSTOM, classes = AutoConfigurationExcludeFilter.class)
            })
    static class ExportApp {

        /**
         * 控制器依赖的应用层服务用桩替代：本测试只导出接口描述，不加载数据库、Redis 与安全配置。
         * 新增带依赖的控制器时，在此登记对应的桩 Bean。
         */
        @Bean
        AuthService authService() {
            return Mockito.mock(AuthService.class);
        }

        @Bean
        InvitationAcceptService invitationAcceptService() {
            return Mockito.mock(InvitationAcceptService.class);
        }

        @Bean
        PlatformAdminService platformAdminService() {
            return Mockito.mock(PlatformAdminService.class);
        }

        @Bean
        TenantAdminService tenantAdminService() {
            return Mockito.mock(TenantAdminService.class);
        }

        @Bean
        ProjectService projectService() {
            return Mockito.mock(ProjectService.class);
        }

        @Bean
        MemberService memberService() {
            return Mockito.mock(MemberService.class);
        }

        @Bean
        AuditQueryService auditQueryService() {
            return Mockito.mock(AuditQueryService.class);
        }

        @Bean
        AuditService auditService() {
            return Mockito.mock(AuditService.class);
        }

        @Bean
        NodeRegistrationService nodeRegistrationService() {
            return Mockito.mock(NodeRegistrationService.class);
        }

        @Bean
        NodeManagementService nodeManagementService() {
            return Mockito.mock(NodeManagementService.class);
        }

        @Bean
        NodeStatusStream nodeStatusStream() {
            return Mockito.mock(NodeStatusStream.class);
        }

        @Bean
        CredentialService credentialService() {
            return Mockito.mock(CredentialService.class);
        }

        @Bean
        CollectTaskService collectTaskService() {
            return Mockito.mock(CollectTaskService.class);
        }

        @Bean
        CollectTaskStream collectTaskStream() {
            return Mockito.mock(CollectTaskStream.class);
        }

        @Bean
        HostQueryService hostQueryService() {
            return Mockito.mock(HostQueryService.class);
        }

        @Bean
        AgentInstallService agentInstallService() {
            return Mockito.mock(AgentInstallService.class);
        }

        @Bean
        NodeCertificateAuthority nodeCertificateAuthority() {
            return Mockito.mock(NodeCertificateAuthority.class);
        }

        @Bean
        CloudSyncService cloudSyncService() {
            return Mockito.mock(CloudSyncService.class);
        }

        @Bean
        InventoryImportService inventoryImportService() {
            return Mockito.mock(InventoryImportService.class);
        }

        @Bean
        HostMetricsQueryService hostMetricsQueryService() {
            return Mockito.mock(HostMetricsQueryService.class);
        }

        @Bean
        SamplingService samplingService() {
            return Mockito.mock(SamplingService.class);
        }
    }

    @LocalServerPort
    int port;

    @Test
    void exportOpenApi() throws IOException {
        String body = RestClient.create().get()
                .uri("http://localhost:" + port + "/v3/api-docs")
                .retrieve()
                .body(String.class);
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode doc = (ObjectNode) mapper.readTree(body);
        assertFalse(doc.path("openapi").asText().isEmpty(), body);
        assertEquals("云迁移助手 API", doc.path("info").path("title").asText(), body);
        for (String file : new String[]{"install.ps1", "ca.crt"}) {
            var headers = doc.path("paths").path("/api/v1/public/agents/" + file)
                    .path("get").path("responses").path("200").path("headers");
            assertEquals("^[0-9a-f]{64}$", headers.path("X-Content-SHA256").path("schema").path("pattern").asText());
        }
        // 去掉运行时随机端口，保证入库文件稳定
        doc.remove("servers");
        String output = System.getProperty("openapi.output");
        if (output != null && !output.isBlank()) {
            Path out = Path.of(output);
            if (out.getParent() != null) {
                Files.createDirectories(out.getParent());
            }
            Files.writeString(out, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(doc) + "\n");
        }
    }
}
