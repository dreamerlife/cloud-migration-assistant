package com.cma.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** 返回结构、分页、错误码与安全基线在完整上下文中的行为 */
class ApiConventionIT extends IntegrationTestBase {

    @Autowired
    TestRestTemplate rest;

    @Test
    void pageResult() {
        JsonNode body = ok("/api/v1/_it/page?page=3&size=10&sort=name,desc");
        assertEquals(3, body.path("data").path("page").asInt());
        assertEquals(10, body.path("data").path("size").asInt());
        assertEquals(1000, body.path("data").path("total").asLong());
        assertEquals(20, body.path("data").path("items").get(0).asInt());
    }

    @Test
    void pageSizeLimit() {
        ResponseEntity<JsonNode> res = rest.getForEntity("/api/v1/_it/page?size=101", JsonNode.class);
        assertEquals(HttpStatus.BAD_REQUEST, res.getStatusCode());
        assertEquals(40001, res.getBody().path("code").asInt());
        assertEquals("size", res.getBody().path("data").get(0).path("field").asText());
    }

    @Test
    void bizErrorCode() {
        ResponseEntity<JsonNode> res = rest.getForEntity("/api/v1/_it/archived", JsonNode.class);
        assertEquals(HttpStatus.FORBIDDEN, res.getStatusCode());
        assertEquals(40302, res.getBody().path("code").asInt());
    }

    @Test
    void unexpectedErrorHidden() {
        ResponseEntity<String> res = rest.getForEntity("/api/v1/_it/boom", String.class);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, res.getStatusCode());
        assertFalse(res.getBody().contains("secret-detail"), res.getBody());
    }

    @Test
    void notFoundAndMethodNotAllowed() {
        ResponseEntity<JsonNode> missing = rest.getForEntity("/api/v1/_it/missing", JsonNode.class);
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        assertEquals(40401, missing.getBody().path("code").asInt());
        ResponseEntity<JsonNode> wrongMethod = rest.exchange("/api/v1/_it/page", HttpMethod.DELETE, null, JsonNode.class);
        assertEquals(HttpStatus.METHOD_NOT_ALLOWED, wrongMethod.getStatusCode());
        assertEquals(40501, wrongMethod.getBody().path("code").asInt());
    }

    @Test
    void unauthenticatedApiReturns40101() {
        ResponseEntity<JsonNode> res = rest.getForEntity("/api/v1/projects", JsonNode.class);
        assertEquals(HttpStatus.UNAUTHORIZED, res.getStatusCode());
        assertEquals(40101, res.getBody().path("code").asInt());
    }

    @Test
    void apiDocsAvailableInTestProfile() {
        ResponseEntity<JsonNode> res = rest.getForEntity("/v3/api-docs", JsonNode.class);
        assertEquals(HttpStatus.OK, res.getStatusCode());
        assertFalse(res.getBody().path("openapi").asText().isEmpty());
        assertEquals("云迁移助手 API", res.getBody().path("info").path("title").asText());
    }

    @Test
    void uuidv7FromApi() {
        UUID id = UUID.fromString(ok("/api/v1/_it/id").path("data").asText());
        assertEquals(7, id.version());
    }

    private JsonNode ok(String path) {
        ResponseEntity<JsonNode> res = rest.getForEntity(path, JsonNode.class);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        assertEquals(0, res.getBody().path("code").asInt());
        return res.getBody();
    }
}
