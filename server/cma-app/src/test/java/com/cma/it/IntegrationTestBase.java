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

/**
 * 集成测试基座（T0-04）：继承本类的 *IT 共用一组容器与同一个 Spring 上下文。
 * 镜像版本与 deploy/compose/docker-compose.infra.yml 保持一致。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("it")
@Import(ItSecurityConfig.class)
public abstract class IntegrationTestBase {

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15");

    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7").withExposedPorts(6379);

    // 原计划 RELEASE.2023-09-04T19-57-37Z 已从 Docker Hub 下架（pull 返回 denied），改用当前可用的固定版本
    static final MinIOContainer MINIO = new MinIOContainer("minio/minio:RELEASE.2025-04-22T22-12-26Z");

    static {
        Startables.deepStart(POSTGRES, REDIS, MINIO).join();
    }

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("cma.storage.endpoint", MINIO::getS3URL);
        registry.add("cma.storage.access-key", MINIO::getUserName);
        registry.add("cma.storage.secret-key", MINIO::getPassword);
        registry.add("cma.storage.bucket", () -> "cma-it");
    }
}
