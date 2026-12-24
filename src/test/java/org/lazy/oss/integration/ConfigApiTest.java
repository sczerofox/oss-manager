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
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 通用 config.json 修改接口：鉴权、部分更新、上下文、校验与原子性。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ConfigApiTest {

    private static final Path ROOT = createRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-config-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    @Order(1)
    void updateConfigPartiallyAndPersist() throws Exception {
        HttpResponse<String> noToken = send("PUT", "/api/config",
                "{\"max_upload_size\":\"10MB\"}", null);
        assertEquals(401, noToken.statusCode(), noToken.body());
        assertEquals("OSS-018", errorCode(noToken));

        String token = TestAuth.token(client, mapper, port);
        JsonNode initial = config(token);
        assertEquals("pet", initial.path("current_bucket").asString());
        assertEquals("images", initial.path("current_project").asString());
        assertEquals("lazy", initial.path("current_user").asString());

        HttpResponse<String> updated = send("PUT", "/api/config", """
                {
                  "max_upload_size": "10MB",
                  "max_large_upload_size": "1GB",
                  "upload_chunk_size": "4MB",
                  "upload_session_ttl_seconds": 7200,
                  "upload_max_active_per_user": 8,
                  "size_unit": "kb",
                  "language": "en-US",
                  "token_ttl_seconds": 3600
                }
                """, token);
        assertEquals(200, updated.statusCode(), updated.body());
        JsonNode data = json(updated).path("data");
        assertEquals(10_485_760L, data.path("max_upload_size").asLong());
        assertEquals(1_073_741_824L, data.path("max_large_upload_size").asLong());
        assertEquals(4_194_304L, data.path("upload_chunk_size").asLong());
        assertEquals(7200L, data.path("upload_session_ttl_seconds").asLong());
        assertEquals(8, data.path("upload_max_active_per_user").asInt());
        assertEquals("KB", data.path("size_unit").asString());
        assertEquals("en-US", data.path("language").asString());
        assertEquals(3600L, data.path("token_ttl_seconds").asLong());
        // 未提供的字段与只读字段保持不变
        assertEquals(1, data.path("version").asInt());
        assertEquals("lazy", data.path("current_user").asString());
        assertEquals("pet", data.path("current_bucket").asString());
        assertEquals("images", data.path("current_project").asString());

        // 落盘 SQLite config 表，与 GET /api/config 返回一致
        assertEquals(10_485_760L, TestDb.queryLong(ROOT, "SELECT max_upload_size FROM config WHERE id = 1"));
        assertEquals(1_073_741_824L, TestDb.queryLong(ROOT, "SELECT max_large_upload_size FROM config WHERE id = 1"));
        assertEquals(4_194_304L, TestDb.queryLong(ROOT, "SELECT upload_chunk_size FROM config WHERE id = 1"));
        assertEquals(7200L, TestDb.queryLong(ROOT, "SELECT upload_session_ttl_seconds FROM config WHERE id = 1"));
        assertEquals(8L, TestDb.queryLong(ROOT, "SELECT upload_max_active_per_user FROM config WHERE id = 1"));
        assertEquals("KB", TestDb.queryString(ROOT, "SELECT size_unit FROM config WHERE id = 1"));
        assertEquals("en-US", TestDb.queryString(ROOT, "SELECT language FROM config WHERE id = 1"));
        assertEquals(3600L, TestDb.queryLong(ROOT, "SELECT token_ttl_seconds FROM config WHERE id = 1"));

        // 纯字节数字也可修改；只读/未知字段被忽略
        HttpResponse<String> numeric = send("PUT", "/api/config", """
                {"version": 99, "current_user": "hacker", "upload_chunk_size": 1048576,
                 "max_upload_size": 20971520, "size_unit": "MB"}
                """, token);
        assertEquals(200, numeric.statusCode(), numeric.body());
        JsonNode numericData = json(numeric).path("data");
        assertEquals(1_048_576L, numericData.path("upload_chunk_size").asLong());
        assertEquals(20_971_520L, numericData.path("max_upload_size").asLong());
        assertEquals("MB", numericData.path("size_unit").asString());
        assertEquals(1, numericData.path("version").asInt());
        assertEquals("lazy", numericData.path("current_user").asString());

        // 恢复部分值，便于后续断言
        assertEquals(200, send("PUT", "/api/config",
                "{\"max_upload_size\":\"50MB\",\"max_large_upload_size\":\"8GB\",\"upload_chunk_size\":\"8MB\"}",
                token).statusCode());
    }

    @Test
    @Order(2)
    void contextFieldsCanBeUpdatedThroughGenericApi() throws Exception {
        String token = TestAuth.token(client, mapper, port);
        assertEquals(200, send("POST", "/api/project/add", "{\"name\":\"docs\"}", token).statusCode());

        HttpResponse<String> changed = send("PUT", "/api/config",
                "{\"current_project\":\"docs\"}", token);
        assertEquals(200, changed.statusCode(), changed.body());
        assertEquals("docs", json(changed).path("data").path("current_project").asString());
        assertEquals("pet", json(changed).path("data").path("current_bucket").asString());
        JsonNode user = json(send("GET", "/api/user", null, token)).path("data");
        assertEquals("docs", user.path("current_project").asString());
        assertEquals("docs", TestDb.queryString(ROOT, "SELECT current_project FROM user_account WHERE id = 1"));

        HttpResponse<String> cleared = send("PUT", "/api/config",
                "{\"current_project\":\"\"}", token);
        assertEquals(200, cleared.statusCode(), cleared.body());
        assertEquals("", json(cleared).path("data").path("current_project").asString());
        assertEquals("pet", json(cleared).path("data").path("current_bucket").asString());

        HttpResponse<String> restored = send("PUT", "/api/config",
                "{\"current_bucket\":\"pet\",\"current_project\":\"images\"}", token);
        assertEquals(200, restored.statusCode(), restored.body());
        assertEquals("pet", json(restored).path("data").path("current_bucket").asString());
        assertEquals("images", json(restored).path("data").path("current_project").asString());
        assertEquals("images", TestDb.queryString(ROOT, "SELECT current_project FROM user_account WHERE id = 1"));
    }

    @Test
    @Order(3)
    void invalidFieldsRejectWholeUpdateAtomically() throws Exception {
        String token = TestAuth.token(client, mapper, port);
        JsonNode before = config(token);

        String[] invalidBodies = {
                "{}",
                "{\"version\":1}",
                "{\"current_user\":\"hacker\"}",
                "{\"max_upload_size\":null}",
                "{\"max_upload_size\":\"1023\"}",
                "{\"max_upload_size\":\"101GB\"}",
                "{\"max_upload_size\":\"abc\"}",
                "{\"max_upload_size\":0}",
                "{\"max_large_upload_size\":-1}",
                "{\"max_large_upload_size\":\"1.5GB\"}",
                "{\"upload_chunk_size\":\"11MB\"}",
                "{\"upload_chunk_size\":512}",
                "{\"upload_chunk_size\":true}",
                "{\"upload_session_ttl_seconds\":0}",
                "{\"upload_session_ttl_seconds\":-10}",
                "{\"upload_max_active_per_user\":0}",
                "{\"upload_max_active_per_user\":-1}",
                "{\"size_unit\":\"TB\"}",
                "{\"size_unit\":\"\"}",
                "{\"language\":\"zh CN\"}",
                "{\"language\":\"\"}",
                "{\"token_ttl_seconds\":0}",
                "{\"max_upload_size\":\"30MB\",\"upload_chunk_size\":\"11MB\"}"
        };
        for (String body : invalidBodies) {
            HttpResponse<String> response = send("PUT", "/api/config", body, token);
            assertEquals(400, response.statusCode(), body + " -> " + response.body());
            assertEquals("OSS-001", errorCode(response), body + " -> " + response.body());
            assertEquals(before, config(token), "失败请求不能修改任何字段：" + body);
        }

        HttpResponse<String> missingBucket = send("PUT", "/api/config",
                "{\"current_bucket\":\"missing-bucket\"}", token);
        assertEquals(404, missingBucket.statusCode(), missingBucket.body());
        assertEquals("OSS-200", errorCode(missingBucket));
        HttpResponse<String> missingProject = send("PUT", "/api/config",
                "{\"current_project\":\"missing-project\"}", token);
        assertEquals(404, missingProject.statusCode(), missingProject.body());
        assertEquals("OSS-204", errorCode(missingProject));
        assertEquals(before, config(token));

        // 合法边界值：1KB、10MB 分片
        HttpResponse<String> boundary = send("PUT", "/api/config",
                "{\"max_upload_size\":\"1KB\",\"upload_chunk_size\":\"10MB\",\"upload_max_active_per_user\":1}",
                token);
        assertEquals(200, boundary.statusCode(), boundary.body());
        assertEquals(1024L, json(boundary).path("data").path("max_upload_size").asLong());
        assertEquals(10_485_760L, json(boundary).path("data").path("upload_chunk_size").asLong());
    }


    private JsonNode config(String token) throws Exception {
        HttpResponse<String> response = send("GET", "/api/config", null, token);
        assertEquals(200, response.statusCode(), response.body());
        return json(response).path("data");
    }

    private HttpResponse<String> send(String method, String path, String body, String token)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json");
        if (token != null) {
            builder.header("X-OSS-Token", token);
        }
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body,
                    StandardCharsets.UTF_8));
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private JsonNode json(HttpResponse<String> response) {
        return mapper.readTree(response.body());
    }

    private String errorCode(HttpResponse<String> response) {
        return json(response).path("error").path("code").asString();
    }
}
