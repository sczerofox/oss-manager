package org.lazy.oss.integration;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.lazy.oss.TestDb;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 链接一致性：检查持久化链接前缀，口令确认后批量修正为当前监听地址。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LinkConsistencyApiTest {

    private static final Path ROOT = createRoot();
    private static final String OLD_PREFIX = "http://192.168.31.50:4122";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-link-consistency-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    private String baseUrl() {
        return "http://localhost:" + port;
    }

    @Test
    @Order(1)
    void noPersistedLinksIsConsistent() throws Exception {
        TestAuth.token(client, mapper, port);

        JsonNode report = report();
        assertTrue(report.path("consistent").asBoolean(), report.toString());
        assertEquals(0, report.path("total_links").asInt(), report.toString());
        assertEquals(0, report.path("mismatch_count").asInt(), report.toString());
        assertEquals(0, report.path("links").size(), report.toString());
        assertEquals(baseUrl(), report.path("base_url").asString(), report.toString());
        assertEquals("localhost", report.path("host").asString(), report.toString());
        assertEquals(port, report.path("port").asInt(), report.toString());
    }

    @Test
    @Order(2)
    void detectsStalePrefixAndRepairsOnlyAfterPasswordVerification() throws Exception {
        String oldAvatar = OLD_PREFIX + "/api/temp/preview/user_avatar.jpg";
        TestDb.exec(ROOT, "UPDATE user_account SET avatar = ? WHERE id = 1", oldAvatar);

        JsonNode report = report();
        assertFalse(report.path("consistent").asBoolean(), report.toString());
        assertEquals(1, report.path("total_links").asInt(), report.toString());
        assertEquals(1, report.path("mismatch_count").asInt(), report.toString());
        JsonNode item = report.path("links").get(0);
        assertEquals("avatar", item.path("type").asString());
        assertEquals("user_account.avatar", item.path("location").asString());
        assertEquals("用户头像", item.path("description").asString());
        assertEquals(oldAvatar, item.path("stored_url").asString());
        assertEquals(OLD_PREFIX, item.path("stored_prefix").asString());
        String expected = baseUrl() + "/api/temp/preview/user_avatar.jpg";
        assertEquals(expected, item.path("expected_url").asString());
        assertFalse(item.path("consistent").asBoolean());

        // 未带 token：401 OSS-018，数据库不变
        HttpResponse<String> noToken = repairPost("{\"password\":\"123456\"}", null);
        assertEquals(401, noToken.statusCode(), noToken.body());
        assertEquals("OSS-018", errorCode(noToken));
        assertEquals(oldAvatar, storedAvatar());

        // 口令错误：401 OSS-020，数据库不变
        HttpResponse<String> wrong = repairPost("{\"password\":\"wrong-password\"}",
                TestAuth.token(client, mapper, port));
        assertEquals(401, wrong.statusCode(), wrong.body());
        assertEquals("OSS-020", errorCode(wrong));
        assertEquals(oldAvatar, storedAvatar());

        // 口令为空 / 缺少请求体：400 OSS-001
        HttpResponse<String> empty = repairPost("{\"password\":\"\"}",
                TestAuth.token(client, mapper, port));
        assertEquals(400, empty.statusCode(), empty.body());
        assertEquals("OSS-001", errorCode(empty));
        HttpResponse<String> noBody = repairPost(null, TestAuth.token(client, mapper, port));
        assertEquals(400, noBody.statusCode(), noBody.body());
        assertEquals("OSS-001", errorCode(noBody));
        assertEquals(oldAvatar, storedAvatar());

        // 口令正确：批量修正前缀，并返回修正后的报告
        HttpResponse<String> repaired = repairPost("{\"password\":\"123456\"}",
                TestAuth.token(client, mapper, port));
        assertEquals(200, repaired.statusCode(), repaired.body());
        JsonNode data = json(repaired).path("data");
        assertEquals(1, data.path("updated_count").asInt(), data.toString());
        assertEquals(baseUrl(), data.path("base_url").asString(), data.toString());
        assertTrue(data.path("message").asString().contains("已修正 1 条链接前缀"), data.toString());
        assertTrue(data.path("report").path("consistent").asBoolean(), data.toString());
        assertEquals(0, data.path("report").path("mismatch_count").asInt(), data.toString());
        assertEquals(expected, storedAvatar());

        // /api/user 返回的头像链接同步变为当前前缀
        HttpResponse<String> profile = send("GET", "/api/user", null,
                TestAuth.token(client, mapper, port));
        assertEquals(200, profile.statusCode(), profile.body());
        assertEquals(expected, json(profile).path("data").path("avatar").asString());

        JsonNode after = report();
        assertTrue(after.path("consistent").asBoolean(), after.toString());
        assertEquals(0, after.path("mismatch_count").asInt(), after.toString());
    }

    @Test
    @Order(3)
    void repairWithConsistentLinksIsNoopAndPreservesQuery() throws Exception {
        String token = TestAuth.token(client, mapper, port);
        HttpResponse<String> noop = repairPost("{\"password\":\"123456\"}", token);
        assertEquals(200, noop.statusCode(), noop.body());
        assertEquals(0, json(noop).path("data").path("updated_count").asInt(), noop.body());
        assertEquals("所有链接前缀已一致，无需修改",
                json(noop).path("data").path("message").asString());

        // 带查询参数（如 ?v=时间戳）时只改前缀，路径与查询参数原样保留
        String withQuery = OLD_PREFIX + "/api/temp/preview/user_avatar.png?v=123";
        TestDb.exec(ROOT, "UPDATE user_account SET avatar = ? WHERE id = 1", withQuery);
        HttpResponse<String> repaired = repairPost("{\"password\":\"123456\"}", token);
        assertEquals(200, repaired.statusCode(), repaired.body());
        assertEquals(1, json(repaired).path("data").path("updated_count").asInt(), repaired.body());
        assertEquals(baseUrl() + "/api/temp/preview/user_avatar.png?v=123", storedAvatar());
    }

    private JsonNode report() throws Exception {
        HttpResponse<String> response = send("GET", "/api/system/link-consistency", null,
                TestAuth.token(client, mapper, port));
        assertEquals(200, response.statusCode(), response.body());
        return json(response).path("data");
    }

    private HttpResponse<String> repairPost(String body, String token) throws Exception {
        return send("POST", "/api/system/link-consistency/repair", body, token);
    }

    private HttpResponse<String> send(String method, String path, String body, String token)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json");
        if (token != null) {
            builder.header("X-OSS-Token", token);
        }
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body,
                    StandardCharsets.UTF_8));
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private JsonNode json(HttpResponse<String> response) {
        return mapper.readTree(response.body());
    }

    private static String errorCode(HttpResponse<String> response) {
        try {
            return JsonMapper.builder().build().readTree(response.body())
                    .path("error").path("code").asString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String storedAvatar() {
        return TestDb.queryString(ROOT, "SELECT avatar FROM user_account WHERE id = 1");
    }
}
