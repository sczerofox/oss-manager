package org.lazy.oss.integration;

import org.junit.jupiter.api.Test;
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

/** 口令校验接口：供本地文件夹批量上传等操作前手动确认；需要 token，口令错误/为空分别报错。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class VerifyPasswordApiTest {

    private static final Path ROOT = createRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void verifiesCurrentAccountPassword() throws Exception {
        String token = TestAuth.token(client, mapper, port);

        HttpResponse<String> noToken = post("{\"password\":\"123456\"}", null);
        assertEquals(401, noToken.statusCode(), noToken.body());
        assertEquals("OSS-018", json(noToken).path("error").path("code").asString());

        HttpResponse<String> ok = post("{\"password\":\"123456\"}", token);
        assertEquals(200, ok.statusCode(), ok.body());
        JsonNode data = json(ok).path("data");
        assertTrue(data.path("valid").asBoolean());
        assertEquals("口令验证通过", data.path("message").asString());

        HttpResponse<String> wrong = post("{\"password\":\"wrong-password\"}", token);
        assertEquals(401, wrong.statusCode(), wrong.body());
        assertEquals("OSS-020", json(wrong).path("error").path("code").asString());
        assertFalse(json(wrong).path("data").has("valid"));

        HttpResponse<String> empty = post("{}", token);
        assertEquals(400, empty.statusCode(), empty.body());
        assertEquals("OSS-001", json(empty).path("error").path("code").asString());

        HttpResponse<String> blank = post("{\"password\":\"\"}", token);
        assertEquals(400, blank.statusCode(), blank.body());
        assertEquals("OSS-001", json(blank).path("error").path("code").asString());

        HttpResponse<String> noBody = post(null, token);
        assertEquals(400, noBody.statusCode(), noBody.body());
        assertEquals("OSS-001", json(noBody).path("error").path("code").asString());

        // 校验口令不会改变登录令牌
        HttpResponse<String> profile = client.send(HttpRequest.newBuilder(uri("/api/user"))
                .header("X-OSS-Token", token).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, profile.statusCode(), profile.body());
    }

    private HttpResponse<String> post(String body, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri("/api/user/verify-password"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body,
                        StandardCharsets.UTF_8));
        if (token != null) {
            builder.header("X-OSS-Token", token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private JsonNode json(HttpResponse<String> response) {
        return mapper.readTree(response.body());
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-verify-password-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
