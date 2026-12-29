package com.cma.it;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MinIOContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.DockerImageName;

/**
 * 集成测试基座（T0-04）：继承本类的 *IT 共用一组容器与同一个 Spring 上下文。
 * 镜像与 deploy/compose/docker-compose.infra.yml 一致；MinIO 为项目自建镜像（ADR-15）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("it")
@Import(ItSecurityConfig.class)
public abstract class IntegrationTestBase {

    /** 与 deploy/images/minio/VERSION 一致 */
    static final String MINIO_IMAGE = "ghcr.io/dreamerlife/minio:RELEASE.2025-10-15T17-29-55Z";

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15");

    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7").withExposedPorts(6379);

    static final MinIOContainer MINIO = new MinIOContainer(
            DockerImageName.parse(MINIO_IMAGE).asCompatibleSubstituteFor("minio/minio"));

    /** 集成测试启动时由 bootstrap 幂等创建的平台管理员（供管理员开通链路测试登录使用） */
    static final String PLATFORM_ADMIN_EMAIL = "platform-admin-it@example.com";
    static final String PLATFORM_ADMIN_PASSWORD = "platform-it-password";

    static {
        Startables.deepStart(POSTGRES, REDIS, MINIO).join();
    }

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("cma.storage.endpoint", MINIO::getS3URL);
        registry.add("cma.storage.access-key", MINIO::getUserName);
        registry.add("cma.storage.secret-key", MINIO::getPassword);
        registry.add("cma.storage.bucket", () -> "cma-it");
        // 内置 CA 的自动生成目录：放在临时目录，避免污染工作区
        registry.add("cma.node-gateway.ca.directory", () -> System.getProperty("java.io.tmpdir") + "/cma-it-ca");
        registry.add("cma.bootstrap.platform-admin-email", () -> PLATFORM_ADMIN_EMAIL);
        registry.add("cma.bootstrap.platform-admin-password", () -> PLATFORM_ADMIN_PASSWORD);
        registry.add("cma.bootstrap.platform-admin-name", () -> "平台管理员");
    }
}
