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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 普通上传指定 project：桶固定为当前配置的桶（bucket 参数被忽略），目标项目可指定且不改变当前上下文。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UploadProjectApiTest {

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
    void uploadWithProjectAndIgnoredBucketStaysInCurrentBucket() throws Exception {
        String token = TestAuth.token(client, mapper, port);
        HttpResponse<String> created = send("POST", "/api/project/add",
                mapper.writeValueAsString(Map.of("name", "other")), token);
        assertEquals(200, created.statusCode(), created.body());

        String customName = "指定项目.txt";
        byte[] content = "upload to explicit project".getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> response = upload(customName, content,
                "project=other&name=" + encode("指定项目-改.txt"), token);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode data = json(response).path("data");
        assertEquals("pet", data.path("bucket").asString(), "桶必须是当前配置的 pet");
        assertEquals("other", data.path("project").asString());
        assertEquals("指定项目-改.txt", data.path("file_name").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/other/指定项目-改.txt")));
        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/指定项目-改.txt")));

        // 当前上下文没有被上传请求改变：列表仍然看当前的 images（看不到刚上传到 other 的文件）
        assertEquals("images", json(send("GET", "/api/config", null, token))
                .path("data").path("current_project").asString());
        JsonNode list = json(send("GET", "/api/file/list?page=1&size=20", null, token)).path("data");
        for (JsonNode record : list.path("records")) {
            assertFalse("指定项目-改.txt".equals(record.path("file_name").asString()));
        }

        // bucket 查询参数不被接受：即使传了一个不存在的 bucket 也按当前桶 pet 处理
        byte[] second = "bucket query must be ignored".getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> ignoredBucket = upload("b-ignore.txt", second,
                "bucket=not-exist&project=other", token);
        assertEquals(200, ignoredBucket.statusCode(), ignoredBucket.body());
        JsonNode ignoredData = json(ignoredBucket).path("data");
        assertEquals("pet", ignoredData.path("bucket").asString());
        assertEquals("other", ignoredData.path("project").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/other/b-ignore.txt")));
        assertFalse(Files.exists(ROOT.resolve("repository/not-exist")));

        // 不传 project 时使用当前 Project（images）
        byte[] third = "default current project".getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> current = upload("c-current.txt", third, null, token);
        assertEquals(200, current.statusCode(), current.body());
        assertEquals("images", json(current).path("data").path("project").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/c-current.txt")));

        // 指定不存在的 project → 404 OSS-204
        HttpResponse<String> missing = upload("d-missing.txt",
                "missing project content".getBytes(StandardCharsets.UTF_8), "project=missing", token);
        assertEquals(404, missing.statusCode(), missing.body());
        assertEquals("OSS-204", json(missing).path("error").path("code").asString());
        assertFalse(Files.exists(ROOT.resolve("repository/pet/missing")));
        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/d-missing.txt")));
    }

    private HttpResponse<String> upload(String fileName, byte[] bytes, String query, String token)
            throws Exception {
        String boundary = "----ossProject" + System.nanoTime();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        write(body, "--" + boundary + "\r\n");
        write(body, "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n");
        write(body, "Content-Type: application/octet-stream\r\n\r\n");
        body.write(bytes);
        write(body, "\r\n--" + boundary + "--\r\n");

        String path = "/api/file/upload" + (query == null ? "" : "?" + query);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("X-OSS-Token", token)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()));
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> send(String method, String path, String body, String token)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path)).header("X-OSS-Token", token);
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body,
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

    private static String encode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-upload-project-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
