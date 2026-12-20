package org.lazy.oss.integration;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 账号创建、一次性口令修改与全量重置的 HTTP 行为。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class UserApiTest {

    private static final Path ROOT = createRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-user-api-");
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
    void createIsPublicRejectsFileDataAndOnlyOneAccountIsAllowed() throws Exception {
        // file.json 已有记录、user.json 为空：创建必须被拒绝。
        Files.writeString(ROOT.resolve("data/file.json"), """
                {"version":1,"last_id":"oss-file-20261215-1","files":[
                  {"file_id":"oss-file-20261215-1","file_name":"guard.txt",
                   "bucket":"pet","project":"images","size":1,"md5":"x"}
                ]}
                """, StandardCharsets.UTF_8);
        HttpResponse<String> blocked = post("/api/user/create",
                Map.of("username", "lazy", "password", "123456"), null);
        assertEquals(409, blocked.statusCode(), blocked.body());
        assertEquals("OSS-003", errorCode(blocked));
        assertFalse(userFileHasAccount(), "被拒绝时不能写入账号");

        // 清空 file.json 后允许公开创建。
        Files.writeString(ROOT.resolve("data/file.json"),
                "{\"version\":1,\"last_id\":\"\",\"files\":[]}", StandardCharsets.UTF_8);
        HttpResponse<String> created = post("/api/user/create",
                Map.of("username", "lazy", "password", "123456"), null);
        assertEquals(200, created.statusCode(), created.body());
        JsonNode data = json(created).path("data");
        assertEquals("lazy", data.path("username").asString());
        assertEquals("", data.path("current_bucket").asString());
        assertEquals("", data.path("current_project").asString());

        // 第二个账号、非法用户名都拒绝；创建接口本身不要求 token。
        HttpResponse<String> second = post("/api/user/create",
                Map.of("username", "other", "password", "123456"), null);
        assertEquals(409, second.statusCode(), second.body());
        assertEquals("OSS-003", errorCode(second));
        HttpResponse<String> invalid = post("/api/user/create",
                Map.of("username", "bad user", "password", "123456"), null);
        assertEquals(400, invalid.statusCode(), invalid.body());
        assertEquals("OSS-001", errorCode(invalid));

        HttpResponse<String> login = login("lazy", "123456");
        assertEquals(200, login.statusCode(), login.body());
        String token = json(login).path("data").path("token").asString();
        assertEquals(200, send("GET", "/api/user", null, token).statusCode());

        JsonNode config = json(send("GET", "/api/config", null, token)).path("data");
        assertEquals("lazy", config.path("current_user").asString());
        assertEquals("", config.path("current_bucket").asString());
        assertEquals("", config.path("current_project").asString());
    }

    @Test
    @Order(2)
    void passwordChangeVerifiesOldPasswordOnceThenDeletesAllData() throws Exception {
        HttpResponse<String> login = login("lazy", "123456");
        assertEquals(200, login.statusCode(), login.body());
        String token = json(login).path("data").path("token").asString();

        HttpResponse<String> missingToken = send("PUT", "/api/user/password",
                mapper.writeValueAsString(Map.of("username", "lazy",
                        "old_password", "123456", "new_password", "654321")), null);
        assertEquals(401, missingToken.statusCode(), missingToken.body());
        assertEquals("OSS-018", errorCode(missingToken));

        HttpResponse<String> wrongOld = send("PUT", "/api/user/password",
                mapper.writeValueAsString(Map.of("username", "lazy",
                        "old_password", "wrong", "new_password", "654321")), token);
        assertEquals(401, wrongOld.statusCode(), wrongOld.body());
        assertEquals("OSS-020", errorCode(wrongOld));

        HttpResponse<String> first = send("PUT", "/api/user/password",
                mapper.writeValueAsString(Map.of("username", "lazy",
                        "old_password", "123456", "new_password", "654321")), token);
        assertEquals(200, first.statusCode(), first.body());
        JsonNode firstData = json(first).path("data");
        assertTrue(firstData.path("password_changed").asBoolean());
        assertFalse(firstData.path("data_deleted").asBoolean());
        assertEquals(200, send("GET", "/api/user", null, token).statusCode(),
                "第一次改密后 token 仍有效");
        assertEquals(401, login("lazy", "123456").statusCode());
        assertEquals(200, login("lazy", "654321").statusCode());

        HttpResponse<String> second = send("PUT", "/api/user/password",
                mapper.writeValueAsString(Map.of("username", "lazy",
                        "old_password", "654321", "new_password", "999999")), token);
        assertEquals(200, second.statusCode(), second.body());
        JsonNode secondData = json(second).path("data");
        assertFalse(secondData.path("password_changed").asBoolean());
        assertTrue(secondData.path("data_deleted").asBoolean());
        assertTrue(secondData.path("message").asString().contains("删除用户成功"));
        assertEquals(401, send("GET", "/api/user", null, token).statusCode());
        assertEquals(401, login("lazy", "654321").statusCode());
        assertEquals(401, login("lazy", "999999").statusCode());

        // 数据已清空，现在可以再次公开创建账号。
        HttpResponse<String> recreated = post("/api/user/create",
                Map.of("username", "recreated", "password", "secret"), null);
        assertEquals(200, recreated.statusCode(), recreated.body());
        assertEquals(200, login("recreated", "secret").statusCode());
        assertEquals(200, send("GET", "/api/user", null,
                json(login("recreated", "secret")).path("data").path("token").asString()).statusCode());
    }

    private boolean userFileHasAccount() throws IOException {
        String content = Files.readString(ROOT.resolve("data/user.json"), StandardCharsets.UTF_8);
        return mapper.readTree(content).path("username").asString().length() > 0;
    }

    private HttpResponse<String> login(String username, String password) throws Exception {
        return post("/api/user/login",
                Map.of("username", username, "password", password), null);
    }

    private HttpResponse<String> post(String path, Map<String, ?> body, String token)
            throws Exception {
        return send("POST", path, mapper.writeValueAsString(body), token);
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

    private String errorCode(HttpResponse<String> response) {
        return json(response).path("error").path("code").asString();
    }
}
