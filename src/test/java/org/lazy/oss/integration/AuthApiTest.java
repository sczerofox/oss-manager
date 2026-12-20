package org.lazy.oss.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 令牌认证：公开路径、登录签发、X-OSS-Token 校验、过期与续期、TTL 配置。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuthApiTest {

    private static final Path ROOT = createRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-auth-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @BeforeEach
    void ensureAccount() throws Exception {
        HttpResponse<String> created = send("POST", "/api/user/create",
                mapper.writeValueAsString(Map.of("username", "lazy", "password", "123456")),
                null);
        assertTrue(created.statusCode() == 200 || created.statusCode() == 409, created.body());
    }

    @Test
    void pingAndPublicShareAreReachableWithoutToken() throws Exception {
        HttpResponse<String> ping = send("GET", "/api/system/ping", null, null);
        assertEquals(200, ping.statusCode(), ping.body());
        assertEquals("服务正常", json(ping).path("data").asString());

        HttpResponse<String> share = send("GET", "/api/share/s/not-a-share", null, null);
        assertEquals(404, share.statusCode(), share.body());
        assertEquals("OSS-500", json(share).path("error").path("code").asString());
    }

    @Test
    void protectedEndpointsRequireValidToken() throws Exception {
        HttpResponse<String> missing = send("GET", "/api/system/status", null, null);
        assertEquals(401, missing.statusCode(), missing.body());
        assertEquals("OSS-018", json(missing).path("error").path("code").asString());

        HttpResponse<String> invalid = send("GET", "/api/user", null, "not-a-token");
        assertEquals(401, invalid.statusCode(), invalid.body());
        assertEquals("OSS-018", json(invalid).path("error").path("code").asString());

        HttpResponse<String> pathParameterBypass =
                send("GET", "/api;x/system/status", null, null);
        assertEquals(401, pathParameterBypass.statusCode(), pathParameterBypass.body());
        assertEquals("OSS-018",
                json(pathParameterBypass).path("error").path("code").asString());

        HttpResponse<String> renewWithoutToken = send("POST", "/api/user/token/renew",
                mapper.writeValueAsString(Map.of("username", "lazy", "password", "123456")),
                null);
        assertEquals(401, renewWithoutToken.statusCode(), renewWithoutToken.body());
        assertEquals("OSS-018", json(renewWithoutToken).path("error").path("code").asString());
    }

    @Test
    void loginReturnsTokenAndOnlyXOssTokenHeaderIsAccepted() throws Exception {
        HttpResponse<String> login = login("lazy", "123456");
        assertEquals(200, login.statusCode(), login.body());
        JsonNode data = json(login).path("data");
        String token = data.path("token").asString();
        assertTrue(token.matches("[0-9a-f]{32}"), token);
        assertFalse(data.path("token_issued_at").asString().isBlank());
        assertFalse(data.path("token_expires_at").asString().isBlank());
        assertFalse(data.path("last_login_at").asString().isBlank());

        assertEquals(200, send("GET", "/api/user", null, token).statusCode());
        HttpRequest request = HttpRequest.newBuilder(uri("/api/user"))
                .header("X-OSS-Token", token)
                .GET().build();
        assertEquals(200, client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());

        HttpRequest bearerRequest = HttpRequest.newBuilder(uri("/api/user"))
                .header("Authorization", "Bearer " + token)
                .GET().build();
        HttpResponse<String> bearer = client.send(bearerRequest,
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, bearer.statusCode(), bearer.body());
        assertEquals("OSS-018", mapper.readTree(bearer.body()).path("error").path("code").asString());

        HttpRequest fmtRequest = HttpRequest.newBuilder(uri("/api/user"))
                .header("X-FMT-Token", token)
                .GET().build();
        HttpResponse<String> fmt = client.send(fmtRequest,
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, fmt.statusCode(), fmt.body());
        assertEquals("OSS-018", mapper.readTree(fmt.body()).path("error").path("code").asString());

        HttpResponse<String> bad = login("lazy", "wrong");
        assertEquals(401, bad.statusCode());
        assertEquals("OSS-020", json(bad).path("error").path("code").asString());
    }

    @Test
    void expiryRequiresLoginAndRenewRotatesToken() throws Exception {
        HttpResponse<String> login = login("lazy", "123456");
        JsonNode data = json(login).path("data");
        String token = data.path("token").asString();

        HttpResponse<String> renewed = send("POST", "/api/user/token/renew",
                mapper.writeValueAsString(Map.of("username", "lazy", "password", "123456")),
                token);
        assertEquals(200, renewed.statusCode(), renewed.body());
        String rotatedToken = json(renewed).path("data").path("token").asString();
        assertTrue(rotatedToken.matches("[0-9a-f]{32}"), rotatedToken);
        assertNotEquals(token, rotatedToken);
        assertEquals(401, send("GET", "/api/user", null, token).statusCode());
        assertEquals(200, send("GET", "/api/user", null, rotatedToken).statusCode());

        Path userFile = ROOT.resolve("data/user.json");
        String content = Files.readString(userFile, StandardCharsets.UTF_8);
        content = content.replaceFirst("\"token_expires_at\"\\s*:\\s*\"[^\"]*\"",
                "\"token_expires_at\": \"2000-01-01T00:00:00\"");
        Files.writeString(userFile, content, StandardCharsets.UTF_8);

        HttpResponse<String> expired = send("GET", "/api/user", null, rotatedToken);
        assertEquals(401, expired.statusCode(), expired.body());
        assertEquals("OSS-019", json(expired).path("error").path("code").asString());

        HttpResponse<String> renewExpired = send("POST", "/api/user/token/renew",
                mapper.writeValueAsString(Map.of("username", "lazy", "password", "123456")),
                rotatedToken);
        assertEquals(401, renewExpired.statusCode(), renewExpired.body());
        assertEquals("OSS-019", json(renewExpired).path("error").path("code").asString());

        HttpResponse<String> relogin = login("lazy", "123456");
        assertEquals(200, relogin.statusCode(), relogin.body());
        JsonNode newData = json(relogin).path("data");
        String newToken = newData.path("token").asString();
        assertTrue(newToken.matches("[0-9a-f]{32}"), newToken);
        assertNotEquals(rotatedToken, newToken);
        assertTrue(newData.path("token_expires_at").asString()
                .compareTo("2000-01-01T00:00:00") > 0);

        assertEquals(401, send("GET", "/api/user", null, rotatedToken).statusCode());
        assertEquals(200, send("GET", "/api/user", null, newToken).statusCode());
    }

    @Test
    void tokenTtlIsConfigurable() throws Exception {
        String token = json(login("lazy", "123456"))
                .path("data").path("token").asString();
        HttpResponse<String> updated = send("PUT", "/api/config/token-ttl",
                "{\"token_ttl_seconds\":3600}", token);
        assertEquals(200, updated.statusCode(), updated.body());
        assertEquals(3600, json(updated).path("data").path("token_ttl_seconds").asInt());

        HttpResponse<String> invalid = send("PUT", "/api/config/token-ttl",
                "{\"token_ttl_seconds\":0}", token);
        assertEquals(400, invalid.statusCode(), invalid.body());
        assertEquals("OSS-001", json(invalid).path("error").path("code").asString());
    }

    private HttpResponse<String> login(String username, String password) throws Exception {
        return send("POST", "/api/user/login",
                mapper.writeValueAsString(Map.of("username", username, "password", password)),
                null);
    }

    private HttpResponse<String> send(String method, String path, String body,
                                       String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json");
        if (token != null) {
            builder.header("X-OSS-Token", token);
        }
        if ("GET".equals(method)) {
            builder.GET();
        } else if ("PUT".equals(method)) {
            builder.PUT(HttpRequest.BodyPublishers.ofString(body == null ? "" : body,
                    StandardCharsets.UTF_8));
        } else {
            builder.POST(HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body,
                    StandardCharsets.UTF_8));
        }
        return client.send(builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private JsonNode json(HttpResponse<String> response) {
        return mapper.readTree(response.body());
    }
}
