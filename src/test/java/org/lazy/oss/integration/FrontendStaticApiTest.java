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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 打包后的前端 dist 放在 classpath:/static：首页、静态资源与 History 路由回退可用，且不影响 /api/**。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FrontendStaticApiTest {

    private static final Path ROOT = createRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-frontend-static-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void indexAndAssetsAreServedWithoutToken() throws Exception {
        HttpResponse<String> index = get("/");
        assertEquals(200, index.statusCode(), index.body());
        assertTrue(index.headers().firstValue("Content-Type").orElse("").contains("text/html"));
        assertTrue(index.body().contains("<div id=\"app\"></div>"));
        assertTrue(index.body().contains("/assets/index-"));

        Matcher matcher = Pattern.compile("src=\"(/assets/index-[^\"]+\\.js)\"").matcher(index.body());
        assertTrue(matcher.find(), "index.html 应引用构建后的 JS 资源：" + index.body());
        String jsPath = matcher.group(1);
        HttpResponse<String> js = get(jsPath);
        assertEquals(200, js.statusCode());
        assertTrue(js.headers().firstValue("Content-Type").orElse("").contains("javascript"),
                js.headers().firstValue("Content-Type").orElse(""));
        assertTrue(js.body().length() > 1000);
    }

    @Test
    void historyRoutesFallBackToIndexHtml() throws Exception {
        for (String path : new String[]{"/login", "/file/manage", "/bucket/manage", "/config/manage",
                "/system/manage", "/user/avatar", "/user/renewToken"}) {
            HttpResponse<String> page = get(path);
            assertEquals(200, page.statusCode(), path + " -> " + page.body());
            assertTrue(page.headers().firstValue("Content-Type").orElse("").contains("text/html"), path);
            assertTrue(page.body().contains("<div id=\"app\"></div>"), path);
        }
    }

    @Test
    void apiRoutesAreNotSwallowedByFrontendFallback() throws Exception {
        HttpResponse<String> ping = get("/api/system/ping");
        assertEquals(200, ping.statusCode(), ping.body());
        assertTrue(ping.body().contains("\"ok\":true"));

        HttpResponse<String> unauthorized = get("/api/user");
        assertEquals(401, unauthorized.statusCode(), unauthorized.body());
        assertEquals("OSS-018", json(unauthorized).path("error").path("code").asString());

        String token = TestAuth.token(client, mapper, port);
        HttpRequest request = HttpRequest.newBuilder(uri("/api/not-exist"))
                .header("X-OSS-Token", token)
                .GET()
                .build();
        HttpResponse<String> missing = client.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(404, missing.statusCode(), missing.body());
        assertEquals("OSS-002", json(missing).path("error").path("code").asString());
        assertTrue(missing.body().contains("\"ok\":false"));
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri(path)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private JsonNode json(HttpResponse<String> response) {
        return mapper.readTree(response.body());
    }
}
