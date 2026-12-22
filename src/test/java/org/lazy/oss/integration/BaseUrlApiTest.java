package org.lazy.oss.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 配置 base_url 后，文件预览/下载、分享链接与系统状态都使用对外基地址，而不是监听地址 0.0.0.0。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BaseUrlApiTest {

    private static final Path ROOT = createRoot();
    private static final String PUBLIC_BASE = "http://172.20.10.10:4122";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
        registry.add("oss.base-url", () -> PUBLIC_BASE + "/");
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-base-url-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void fileShareAndStatusLinksUseConfiguredBaseUrl() throws Exception {
        String token = TestAuth.token(client, mapper, port);

        JsonNode status = json(send("GET", "/api/system/status", null, token)).path("data");
        assertEquals(PUBLIC_BASE, status.path("base_url").asString());
        assertEquals("localhost", status.path("host").asString());
        assertEquals(port, status.path("port").asInt());

        HttpResponse<String> uploaded = upload("base.txt", "base url body".getBytes(StandardCharsets.UTF_8),
                token);
        assertEquals(200, uploaded.statusCode(), uploaded.body());
        JsonNode file = json(uploaded).path("data");
        assertEquals(PUBLIC_BASE + "/api/file/preview/base.txt", file.path("preview_url").asString());
        assertEquals(PUBLIC_BASE + "/api/file/download/base.txt", file.path("download_url").asString());

        HttpResponse<String> info = send("GET", "/api/file/info/base.txt", null, token);
        assertEquals(PUBLIC_BASE + "/api/file/download/base.txt",
                json(info).path("data").path("download_url").asString());

        HttpResponse<String> shared = send("POST", "/api/share/add",
                mapper.writeValueAsString(Map.of("file_id", file.path("file_id").asString(),
                        "expire_days", 7, "max_downloads", 0)), token);
        assertEquals(200, shared.statusCode(), shared.body());
        JsonNode share = json(shared).path("data");
        String shareUrl = share.path("share_url").asString();
        assertTrue(shareUrl.startsWith(PUBLIC_BASE + "/api/share/s/"), shareUrl);
        assertEquals(PUBLIC_BASE + "/api/share/s/" + share.path("token").asString(), shareUrl);

        JsonNode shares = json(send("GET", "/api/share/list?page=1&size=10", null, token)).path("data");
        assertEquals(shareUrl, shares.path("records").get(0).path("share_url").asString());
    }

    private HttpResponse<String> upload(String fileName, byte[] bytes, String token) throws Exception {
        String boundary = "----ossBaseUrl" + System.nanoTime();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        write(body, "--" + boundary + "\r\n");
        write(body, "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n");
        write(body, "Content-Type: application/octet-stream\r\n\r\n");
        body.write(bytes);
        write(body, "\r\n--" + boundary + "--\r\n");
        HttpRequest request = HttpRequest.newBuilder(uri("/api/file/upload"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("X-OSS-Token", token)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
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

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }
}
