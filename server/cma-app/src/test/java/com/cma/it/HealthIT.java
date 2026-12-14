package com.cma.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** T0-04 完成标准：应用在 Testcontainers 中启动并通过健康检查 */
class HealthIT extends IntegrationTestBase {

    @Autowired
    TestRestTemplate rest;

    @Test
    void allComponentsUp() {
        ResponseEntity<JsonNode> res = rest.getForEntity("/actuator/health", JsonNode.class);
        assertEquals(HttpStatus.OK, res.getStatusCode());
        JsonNode body = res.getBody();
        assertEquals("UP", body.path("status").asText(), body.toString());
        for (String component : new String[] {"db", "redis", "minio"}) {
            assertEquals("UP", body.path("components").path(component).path("status").asText(), component + ": " + body);
        }
    }
}
