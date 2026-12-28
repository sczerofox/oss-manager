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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** HTTP 请求级上下文：客户端各自携带 bucket/project，不修改全局当前上下文；无请求头时保持旧行为。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MultiContextApiTest {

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
    void multipleContextsAreIsolatedAndFallbackToGlobal() throws Exception {
        String token = TestAuth.token(client, mapper, port);

        // 准备第二个桶 qing-ling-music / audio，以及 pet 下的 other
        assertEquals(200, send("POST", "/api/bucket/add", "{\"name\":\"qing-ling-music\"}",
                token, Map.of()).statusCode());
        assertEquals(200, send("POST", "/api/bucket/use/qing-ling-music", null, token,
                Map.of()).statusCode());
        assertEquals(200, send("POST", "/api/project/add", "{\"name\":\"audio\"}",
                token, Map.of()).statusCode());
        assertEquals(200, send("POST", "/api/bucket/use/pet", null, token, Map.of()).statusCode());
        assertEquals(200, send("POST", "/api/project/add", "{\"name\":\"other\"}",
                token, Map.of()).statusCode());
        assertEquals(200, send("POST", "/api/project/use/images", null, token, Map.of()).statusCode());

        Map<String, String> petImages = context("pet", "images");
        Map<String, String> musicAudio = context("qing-ling-music", "audio");
        Map<String, String> petOther = context("pet", "other");

        // 两个上下文分别上传
        HttpResponse<String> petUpload = upload("pet-file.txt", "pet content", null, petImages, token);
        assertEquals(200, petUpload.statusCode(), petUpload.body());
        JsonNode petData = json(petUpload).path("data");
        assertEquals("pet", petData.path("bucket").asString());
        assertEquals("images", petData.path("project").asString());
        String petPreviewUrl = petData.path("preview_url").asString();
        assertTrue(petPreviewUrl.contains("bucket=pet&project=images"), petPreviewUrl);

        HttpResponse<String> musicUpload = upload("music-file.txt", "music content", null,
                musicAudio, token);
        assertEquals(200, musicUpload.statusCode(), musicUpload.body());
        assertEquals("qing-ling-music", json(musicUpload).path("data").path("bucket").asString());
        assertEquals("audio", json(musicUpload).path("data").path("project").asString());

        // 全局当前上下文仍是 pet/images，未被带请求头的客户端改变
        assertEquals("pet", configCurrent(token).path("current_bucket").asString());
        assertEquals("images", configCurrent(token).path("current_project").asString());

        // 列表按各自上下文隔离
        assertTrue(listNames(petImages, token).contains("pet-file.txt"));
        assertFalse(listNames(petImages, token).contains("music-file.txt"));
        assertTrue(listNames(musicAudio, token).contains("music-file.txt"));
        assertFalse(listNames(musicAudio, token).contains("pet-file.txt"));
        // 无上下文头走全局当前 pet/images
        assertTrue(listNames(Map.of(), token).contains("pet-file.txt"));
        assertFalse(listNames(Map.of(), token).contains("music-file.txt"));

        // 只带 bucket 不带 project：需要 project 的操作报 OSS-306，不会回退全局 project
        Map<String, String> petOnly = Map.of("X-OSS-Bucket", "pet");
        HttpResponse<String> noProject = send("GET", "/api/file/list", null, token, petOnly);
        assertEquals(400, noProject.statusCode(), noProject.body());
        assertEquals("OSS-306", errorCode(noProject));
        // 函数级显式 project 参数可补充
        HttpResponse<String> explicitProjectUpload = upload("pet-other.txt", "other content",
                "project=other", petOnly, token);
        assertEquals(200, explicitProjectUpload.statusCode(), explicitProjectUpload.body());
        assertEquals("other", json(explicitProjectUpload).path("data").path("project").asString());
        assertTrue(listNames(petOther, token).contains("pet-other.txt"));
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/other/pet-other.txt")));
        // 只带 bucket 时 project 列表仍可用
        HttpResponse<String> projectList = send("GET", "/api/project/list?page=1&size=20",
                null, token, petOnly);
        assertEquals(200, projectList.statusCode(), projectList.body());
        assertTrue(projectList.body().contains("images"));

        // X-OSS-Project 单次覆盖：pet 桶的请求临时访问 other 项目
        HttpResponse<String> overrideUpload = upload("override.txt", "override content",
                null, petOther, token);
        assertEquals(200, overrideUpload.statusCode(), overrideUpload.body());
        assertTrue(listNames(petOther, token).contains("override.txt"));
        assertFalse(listNames(petImages, token).contains("override.txt"));

        // 请求头值支持 UTF-8 URL 编码
        HttpResponse<String> encoded = send("GET", "/api/file/list?page=1&size=20", null,
                token, Map.of("X-OSS-Bucket", "%70et", "X-OSS-Project", "%69mages"));
        assertEquals(200, encoded.statusCode(), encoded.body());
        assertTrue(encoded.body().contains("pet-file.txt"));

        // 非法上下文：无 bucket 只有 project -> 400 OSS-001；bucket/project 不存在 -> 404
        HttpResponse<String> projectOnlyHeader = send("GET", "/api/file/list", null, token,
                Map.of("X-OSS-Project", "images"));
        assertEquals(400, projectOnlyHeader.statusCode(), projectOnlyHeader.body());
        assertEquals("OSS-001", errorCode(projectOnlyHeader));
        HttpResponse<String> missingBucket = send("GET", "/api/file/list", null, token,
                context("not-exist", "images"));
        assertEquals(404, missingBucket.statusCode(), missingBucket.body());
        assertEquals("OSS-200", errorCode(missingBucket));
        HttpResponse<String> missingProject = send("GET", "/api/file/list", null, token,
                context("pet", "not-exist"));
        assertEquals(404, missingProject.statusCode(), missingProject.body());
        assertEquals("OSS-204", errorCode(missingProject));

        // 切走全局上下文后，带上下文参数的预览链接仍可访问原文件
        assertEquals(200, send("PUT", "/api/config/current",
                "{\"bucket\":\"qing-ling-music\",\"project\":\"audio\"}", token,
                Map.of()).statusCode());
        URI previewUri = URI.create(petPreviewUrl);
        String previewPath = previewUri.getRawPath() + "?" + previewUri.getRawQuery();
        HttpResponse<byte[]> preview = client.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + previewPath))
                .header("X-OSS-Token", token).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, preview.statusCode());
        assertEquals("pet content", new String(preview.body(), StandardCharsets.UTF_8));
        // 同一个文件不带上下文参数（按全局 audio 解析）会 404
        HttpResponse<String> wrongContext = send("GET", "/api/file/preview/pet-file.txt",
                null, token, Map.of());
        assertEquals(404, wrongContext.statusCode(), wrongContext.body());
        assertEquals(200, send("PUT", "/api/config/current",
                "{\"bucket\":\"pet\",\"project\":\"images\"}", token, Map.of()).statusCode());

        // 并发上传：两个上下文互不串数据
        CompletableFuture<Void> petTask = CompletableFuture.runAsync(() -> {
            for (int i = 0; i < 4; i++) {
                try {
                    HttpResponse<String> response = upload("pet-" + i + ".txt", "pet-" + i,
                            null, petImages, token);
                    assertEquals(200, response.statusCode(), response.body());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        });
        CompletableFuture<Void> musicTask = CompletableFuture.runAsync(() -> {
            for (int i = 0; i < 4; i++) {
                try {
                    HttpResponse<String> response = upload("music-" + i + ".txt", "music-" + i,
                            null, musicAudio, token);
                    assertEquals(200, response.statusCode(), response.body());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        });
        CompletableFuture.allOf(petTask, musicTask).get();
        List<String> petNames = listNames(petImages, token);
        List<String> musicNames = listNames(musicAudio, token);
        for (int i = 0; i < 4; i++) {
            assertTrue(petNames.contains("pet-" + i + ".txt"));
            assertFalse(petNames.contains("music-" + i + ".txt"));
            assertTrue(musicNames.contains("music-" + i + ".txt"));
            assertFalse(musicNames.contains("pet-" + i + ".txt"));
        }
        // 全局当前上下文依然没有被修改
        assertEquals("images", configCurrent(token).path("current_project").asString());
    }

    private JsonNode configCurrent(String token) throws Exception {
        return json(send("GET", "/api/config", null, token, Map.of())).path("data");
    }

    private List<String> listNames(Map<String, String> headers, String token) throws Exception {
        HttpResponse<String> response = send("GET", "/api/file/list?page=1&size=100",
                null, token, headers);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode records = json(response).path("data").path("records");
        java.util.ArrayList<String> names = new java.util.ArrayList<>();
        for (JsonNode record : records) {
            names.add(record.path("file_name").asString());
        }
        return names;
    }

    private HttpResponse<String> upload(String fileName, String content, String query,
                                        Map<String, String> headers, String token)
            throws Exception {
        String boundary = "----ossCtx" + System.nanoTime();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        write(body, "--" + boundary + "\r\n");
        write(body, "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n");
        write(body, "Content-Type: application/octet-stream\r\n\r\n");
        body.write(content.getBytes(StandardCharsets.UTF_8));
        write(body, "\r\n--" + boundary + "--\r\n");

        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(
                        "/api/file/upload" + (query == null ? "" : "?" + query)))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("X-OSS-Token", token);
        headers.forEach(builder::header);
        builder.POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> send(String method, String path, String body, String token,
                                      Map<String, String> headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("X-OSS-Token", token);
        headers.forEach(builder::header);
        if ("GET".equals(method)) {
            builder.GET();
        } else if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static Map<String, String> context(String bucket, String project) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-OSS-Bucket", encode(bucket));
        if (project != null) {
            headers.put("X-OSS-Project", encode(project));
        }
        return headers;
    }

    private static String encode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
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

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-multi-context-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
