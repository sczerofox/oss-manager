package org.lazy.oss.integration;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 真起服务、真打 HTTP：初始化结果、固定账号、Bucket/Project 的读写都要在线上形状上成立。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ApiTest {

    private static final Path ROOT = createRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-api-");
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
    void statusShowsInitializedLayout() throws Exception {
        HttpResponse<String> response = get("/api/system/status");
        assertEquals(200, response.statusCode());

        JsonNode data = json(response).path("data");
        assertTrue(data.path("ready").asBoolean());
        assertEquals(ROOT.toAbsolutePath().normalize().toString(), data.path("root").asString());
        assertEquals("localhost", data.path("host").asString());
        assertEquals(port, data.path("port").asInt());
        assertEquals("http://localhost:" + port, data.path("base_url").asString());

        for (String dir : new String[]{"config", "data", "log", "repository", "temp", "trash"}) {
            assertTrue(data.path("directories").path(dir).asBoolean(), "缺少目录：" + dir);
        }
        assertTrue(data.path("files").path("data/user.json").path("exists").asBoolean());
        assertTrue(data.path("files").path("config/config.json").path("exists").asBoolean());

        assertEquals("lazy", data.path("config").path("current_user").asString());
        assertEquals("pet", data.path("config").path("current_bucket").asString());
        assertEquals("images", data.path("config").path("current_project").asString());
        assertEquals("lazy", data.path("user").path("username").asString());
    }

    @Test
    @Order(12)
    void removedBucketAliasReturns404() throws Exception {
        assertEquals(404, get("/api/bucket/pet").statusCode());
    }

    @Test
    @Order(11)
    void pingReturnsServiceOk() throws Exception {
        HttpResponse<String> response = get("/api/system/ping");
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("服务正常", json(response).path("data").asString());
    }

    @Test
    @Order(2)
    void loginWithFixedAccount() throws Exception {
        HttpResponse<String> ok = post("/api/user/login",
                "{\"username\":\"lazy\",\"password\":\"123456\"}");
        assertEquals(200, ok.statusCode());
        JsonNode profile = json(ok).path("data");
        assertEquals("lazy", profile.path("username").asString());
        assertFalse(profile.path("last_login_at").asString().isBlank());

        HttpResponse<String> bad = post("/api/user/login",
                "{\"username\":\"lazy\",\"password\":\"wrong\"}");
        assertEquals(401, bad.statusCode());
        assertEquals("OSS-020", json(bad).path("error").path("code").asString());
    }

    @Test
    @Order(3)
    void createAndUseBucket() throws Exception {
        HttpResponse<String> created = post("/api/bucket/add", "{\"name\":\"Work\"}");
        assertEquals(200, created.statusCode());
        JsonNode createdData = json(created).path("data");
        assertEquals("work", createdData.path("bucket").asString());
        assertTrue(createdData.path("renamed").asBoolean());
        assertTrue(Files.isDirectory(ROOT.resolve("repository/work")));

        HttpResponse<String> used = post("/api/bucket/use/work", "{}");
        assertEquals(200, used.statusCode());
        assertTrue(json(used).path("data").path("current").asBoolean());

        JsonNode list = json(get("/api/bucket/list?page=1&size=10")).path("data");
        assertTrue(list.path("total").asInt() >= 2);
        assertTrue(list.path("records").isArray());
        assertEquals("pet", json(get("/api/bucket/info/pet")).path("data").path("name").asString());

        JsonNode config = json(get("/api/config")).path("data");
        assertEquals("work", config.path("current_bucket").asString());
        assertEquals("", config.path("current_project").asString());
    }

    @Test
    @Order(4)
    void createAndUseProject() throws Exception {
        assertEquals(200, post("/api/bucket/use/pet", "{}").statusCode());
        HttpResponse<String> created = post("/api/project/add", "{\"name\":\"Banner\"}");
        assertEquals(200, created.statusCode());
        assertEquals("banner", json(created).path("data").path("name").asString());
        assertTrue(Files.isDirectory(ROOT.resolve("repository/pet/banner")));

        HttpResponse<String> used = post("/api/project/use/banner", "{}");
        assertEquals(200, used.statusCode());

        JsonNode list = json(get("/api/project/list?page=1&size=10")).path("data");
        assertTrue(list.path("total").asInt() >= 1);
        assertEquals("banner", json(get("/api/project/info/banner")).path("data").path("name").asString());

        JsonNode config = json(get("/api/config")).path("data");
        assertEquals("pet", config.path("current_bucket").asString());
        assertEquals("banner", config.path("current_project").asString());
    }

    @Test
    @Order(5)
    void rejectsUnsafeBucketName() throws Exception {
        HttpResponse<String> response = post("/api/bucket/add", "{\"name\":\"../etc\"}");
        assertEquals(400, response.statusCode());
        assertEquals("OSS-202", json(response).path("error").path("code").asString());
        assertFalse(Files.exists(ROOT.resolve("etc")));
    }

    @Test
    @Order(6)
    void currentContextRejectsMissingProject() throws Exception {
        HttpResponse<String> response = put("/api/config/current",
                "{\"bucket\":\"pet\",\"project\":\"nosuch\"}");
        assertEquals(404, response.statusCode());
        assertEquals("OSS-204", json(response).path("error").path("code").asString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send("GET", path, null);
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return send("POST", path, body);
    }

    private HttpResponse<String> put(String path, String body) throws Exception {
        return send("PUT", path, body);
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json");
        TestAuth.apply(builder, client, mapper, port);
        if ("GET".equals(method)) {
            builder.GET();
        } else if ("PUT".equals(method)) {
            builder.PUT(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            builder.POST(HttpRequest.BodyPublishers.ofString(body == null ? "{}" : body,
                    StandardCharsets.UTF_8));
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private JsonNode json(HttpResponse<String> response) {
        return mapper.readTree(response.body());
    }
}
