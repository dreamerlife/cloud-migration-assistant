package com.cma.it;

import com.cma.auth.infra.BcryptPasswordVerifier;
import com.fasterxml.jackson.databind.JsonNode;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.NumericDate;
import org.jose4j.keys.HmacKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T1-01 账号与登录：登录、刷新、退出、锁定与解锁在完整上下文中的行为。
 * 覆盖完成标准"单元与集成测试覆盖登录、刷新、锁定、解锁"。
 */
class AuthIT extends IntegrationTestBase {

    private static final String PASSWORD = "correct-horse-battery";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private BcryptPasswordVerifier passwordVerifier;
    @Value("${cma.auth.jwt-secret}")
    private String jwtSecret;

    private record Account(UUID tenantId, UUID userId, String email) {}

    private Account seed(String email) {
        return seed(email, UUID.randomUUID());
    }

    private Account seed(String email, UUID tenantId) {
        UUID userId = UUID.randomUUID();
        jdbc.update("insert into tenant (id, name) values (?, ?)", tenantId, "租户-" + tenantId);
        jdbc.update("insert into app_user (id, tenant_id, email, name, password_hash) values (?, ?, ?, ?, ?)",
                userId, tenantId, email, "测试用户", passwordVerifier.encode(PASSWORD));
        return new Account(tenantId, userId, email);
    }

    private ResponseEntity<JsonNode> post(String path, Object body, String bearer) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> get(String path, String bearer) {
        HttpHeaders headers = new HttpHeaders();
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private static Map<String, Object> loginBody(String email, String password) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("password", password);
        return body;
    }

    private JsonNode loginOk(Account account) {
        ResponseEntity<JsonNode> res = post("/api/v1/auth/login", loginBody(account.email(), PASSWORD), null);
        assertEquals(HttpStatus.OK, res.getStatusCode(), String.valueOf(res.getBody()));
        assertEquals(0, res.getBody().path("code").asInt());
        return res.getBody().path("data");
    }

    @Test
    void loginReturnsTokensAndAccessesCurrentUser() {
        Account account = seed(uniqueEmail());

        JsonNode data = loginOk(account);

        assertFalse(data.path("accessToken").asText().isBlank());
        assertFalse(data.path("refreshToken").asText().isBlank());
        assertEquals(900, data.path("expiresIn").asLong());
        assertEquals(account.email(), data.path("user").path("email").asText());
        assertEquals(account.userId().toString(), data.path("user").path("id").asText());

        ResponseEntity<JsonNode> me = get("/api/v1/auth/me", data.path("accessToken").asText());
        assertEquals(HttpStatus.OK, me.getStatusCode());
        assertEquals(account.email(), me.getBody().path("data").path("email").asText());
    }

    @Test
    void currentUserRequiresValidToken() {
        assertEquals(40101, get("/api/v1/auth/me", null).getBody().path("code").asInt());
        assertEquals(40101, get("/api/v1/auth/me", "not-a-token").getBody().path("code").asInt());
    }

    @Test
    void expiredAccessTokenIsRejected() throws Exception {
        Account account = seed(uniqueEmail());

        String expired = expiredToken(account);

        ResponseEntity<JsonNode> res = get("/api/v1/auth/me", expired);
        assertEquals(HttpStatus.UNAUTHORIZED, res.getStatusCode());
        assertEquals(40101, res.getBody().path("code").asInt());
    }

    @Test
    void unknownEmailAndWrongPasswordReturnSameCode() {
        Account account = seed(uniqueEmail());

        ResponseEntity<JsonNode> unknown = post("/api/v1/auth/login", loginBody(uniqueEmail(), PASSWORD), null);
        ResponseEntity<JsonNode> wrong = post("/api/v1/auth/login", loginBody(account.email(), "wrong"), null);

        assertEquals(40101, unknown.getBody().path("code").asInt());
        assertEquals(40101, wrong.getBody().path("code").asInt());
        assertEquals(unknown.getBody().path("message").asText(), wrong.getBody().path("message").asText());
    }

    @Test
    void fiveFailuresLockAccountForFifteenMinutes() {
        Account account = seed(uniqueEmail());

        for (int i = 1; i <= 4; i++) {
            ResponseEntity<JsonNode> res = post("/api/v1/auth/login", loginBody(account.email(), "wrong"), null);
            assertEquals(40101, res.getBody().path("code").asInt(), "第 " + i + " 次失败不应锁定");
        }
        ResponseEntity<JsonNode> fifth = post("/api/v1/auth/login", loginBody(account.email(), "wrong"), null);
        assertEquals(HttpStatus.UNAUTHORIZED, fifth.getStatusCode());
        assertEquals(40102, fifth.getBody().path("code").asInt());

        ResponseEntity<JsonNode> correctWhileLocked =
                post("/api/v1/auth/login", loginBody(account.email(), PASSWORD), null);
        assertEquals(40102, correctWhileLocked.getBody().path("code").asInt(), "锁定期间正确密码也应拒绝");

        Instant lockedUntil = jdbc.queryForObject("select locked_until from app_user where id = ?", Instant.class,
                account.userId());
        assertNotNull(lockedUntil);
        assertTrue(lockedUntil.isAfter(Instant.now()), "锁定时间应在当前时间之后");
        assertTrue(lockedUntil.isBefore(Instant.now().plusSeconds(15 * 60 + 60)), "锁定时长约 15 分钟");
    }

    @Test
    void accountUnlocksAfterLockExpires() {
        Account account = seed(uniqueEmail());
        for (int i = 0; i < 5; i++) {
            post("/api/v1/auth/login", loginBody(account.email(), "wrong"), null);
        }
        jdbc.update("update app_user set locked_until = now() - interval '1 second' where id = ?", account.userId());

        JsonNode data = loginOk(account);

        assertFalse(data.path("accessToken").asText().isBlank());
        Integer attempts = jdbc.queryForObject("select failed_attempts from app_user where id = ?", Integer.class,
                account.userId());
        Instant lockedUntil = jdbc.queryForObject("select locked_until from app_user where id = ?", Instant.class,
                account.userId());
        assertEquals(0, attempts);
        assertNull(lockedUntil, "登录成功后解除锁定");
    }

    @Test
    void successfulLoginResetsFailureCounter() {
        Account account = seed(uniqueEmail());
        post("/api/v1/auth/login", loginBody(account.email(), "wrong"), null);
        post("/api/v1/auth/login", loginBody(account.email(), "wrong"), null);

        loginOk(account);

        assertEquals(0, jdbc.queryForObject("select failed_attempts from app_user where id = ?", Integer.class,
                account.userId()));
    }

    @Test
    void refreshRotatesTokens() {
        Account account = seed(uniqueEmail());
        JsonNode login = loginOk(account);
        String oldRefresh = login.path("refreshToken").asText();
        String oldAccess = login.path("accessToken").asText();

        ResponseEntity<JsonNode> refreshed =
                post("/api/v1/auth/refresh", Map.of("refreshToken", oldRefresh), null);

        assertEquals(HttpStatus.OK, refreshed.getStatusCode(), String.valueOf(refreshed.getBody()));
        JsonNode data = refreshed.getBody().path("data");
        assertNotEquals(oldRefresh, data.path("refreshToken").asText(), "刷新令牌应轮换");
        assertEquals(account.email(), data.path("user").path("email").asText());
        assertEquals(HttpStatus.OK, get("/api/v1/auth/me", data.path("accessToken").asText()).getStatusCode());
        assertEquals(HttpStatus.OK, get("/api/v1/auth/me", oldAccess).getStatusCode(), "旧访问令牌在有效期内仍可用");

        ResponseEntity<JsonNode> reuse = post("/api/v1/auth/refresh", Map.of("refreshToken", oldRefresh), null);
        assertEquals(40101, reuse.getBody().path("code").asInt(), "旧刷新令牌已失效");
    }

    @Test
    void refreshWithUnknownTokenIsRejected() {
        ResponseEntity<JsonNode> res = post("/api/v1/auth/refresh", Map.of("refreshToken", "unknown-token"), null);

        assertEquals(HttpStatus.UNAUTHORIZED, res.getStatusCode());
        assertEquals(40101, res.getBody().path("code").asInt());
    }

    @Test
    void logoutRevokesRefreshToken() {
        Account account = seed(uniqueEmail());
        String refreshToken = loginOk(account).path("refreshToken").asText();

        ResponseEntity<JsonNode> logout = post("/api/v1/auth/logout", Map.of("refreshToken", refreshToken), null);

        assertEquals(HttpStatus.OK, logout.getStatusCode());
        assertEquals(0, logout.getBody().path("code").asInt());
        assertEquals(40101, post("/api/v1/auth/refresh", Map.of("refreshToken", refreshToken), null)
                .getBody().path("code").asInt());
    }

    @Test
    void loginValidatesRequestBody() {
        ResponseEntity<JsonNode> badEmail = post("/api/v1/auth/login", loginBody("not-an-email", PASSWORD), null);
        assertEquals(HttpStatus.BAD_REQUEST, badEmail.getStatusCode());
        assertEquals(40001, badEmail.getBody().path("code").asInt());
        assertEquals("email", badEmail.getBody().path("data").get(0).path("field").asText());

        ResponseEntity<JsonNode> noPassword = post("/api/v1/auth/login", loginBody(uniqueEmail(), ""), null);
        assertEquals(40001, noPassword.getBody().path("code").asInt());
        assertEquals("password", noPassword.getBody().path("data").get(0).path("field").asText());
    }

    @Test
    void sameEmailInTwoTenantsRequiresTenantId() {
        String email = uniqueEmail();
        Account first = seed(email);
        Account second = seed(email);

        ResponseEntity<JsonNode> ambiguous = post("/api/v1/auth/login", loginBody(email, PASSWORD), null);
        assertEquals(HttpStatus.BAD_REQUEST, ambiguous.getStatusCode());
        assertEquals(40001, ambiguous.getBody().path("code").asInt());
        assertEquals("tenantId", ambiguous.getBody().path("data").get(0).path("field").asText());

        Map<String, Object> body = loginBody(email, PASSWORD);
        body.put("tenantId", second.tenantId().toString());
        ResponseEntity<JsonNode> resolved = post("/api/v1/auth/login", body, null);

        assertEquals(HttpStatus.OK, resolved.getStatusCode(), String.valueOf(resolved.getBody()));
        assertEquals(second.tenantId().toString(), resolved.getBody().path("data").path("user").path("tenantId").asText());
        assertNotEquals(first.tenantId(), second.tenantId());
    }

    private static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    private String expiredToken(Account account) throws Exception {
        long now = Instant.now().toEpochMilli();
        JwtClaims claims = new JwtClaims();
        claims.setSubject(account.userId().toString());
        claims.setClaim("tid", account.tenantId().toString());
        claims.setClaim("email", account.email());
        claims.setIssuedAt(NumericDate.fromMilliseconds(now - 3_600_000));
        claims.setExpirationTime(NumericDate.fromMilliseconds(now - 60_000));
        JsonWebSignature jws = new JsonWebSignature();
        jws.setAlgorithmHeaderValue(AlgorithmIdentifiers.HMAC_SHA256);
        jws.setHeader("typ", "JWT");
        jws.setPayload(claims.toJson());
        jws.setKey(new HmacKey(jwtSecret.getBytes(StandardCharsets.UTF_8)));
        return jws.getCompactSerialization();
    }
}
