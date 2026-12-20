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

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 用户头像：公开预览、上传鉴权、只接受图片、单文件覆盖旧头像、写入 user.json。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AvatarApiTest {

    private static final Path ROOT = createRoot();
    private static final List<String> IMAGE_EXTENSIONS =
            List.of(".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp");
    private static byte[] pngBytes;
    private static byte[] jpgBytes;
    private static String token;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-avatar-api-");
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
    void uploadRequiresTokenAndPreviewIsPublic() throws Exception {
        pngBytes = imageBytes("png", 16, 16, Color.RED);
        jpgBytes = imageBytes("jpg", 24, 24, Color.BLUE);

        HttpResponse<String> noToken = uploadMultipart("user_avatar.png", pngBytes, null);
        assertEquals(401, noToken.statusCode(), noToken.body());
        assertEquals("OSS-018", errorCode(noToken));
        assertFalse(Files.exists(ROOT.resolve("temp/user_avatar.png")));

        // 没有头像时，公开预览直接 404（不需要 token，也不能是 401）。
        HttpResponse<String> missing = preview("user_avatar.png", false);
        assertEquals(404, missing.statusCode(), missing.body());
        assertEquals("OSS-002", json(missing).path("error").path("code").asString());
    }

    @Test
    @Order(2)
    void nonImageIsRejectedAndNothingWritten() throws Exception {
        token = TestAuth.token(client, mapper, port);
        JsonNode profile = json(get("/api/user")).path("data");
        assertEquals("", profile.path("avatar").asString());
        JsonNode login = json(postJson("/api/user/login",
                mapper.writeValueAsString(java.util.Map.of("username", "lazy", "password", "123456")), null))
                .path("data");
        assertEquals("", login.path("avatar").asString());

        HttpResponse<String> bad = uploadMultipart("user_avatar.png",
                "this is not an image".getBytes(StandardCharsets.UTF_8), token);
        assertEquals(400, bad.statusCode(), bad.body());
        assertEquals("OSS-001", errorCode(bad));
        assertFalse(Files.exists(ROOT.resolve("temp/user_avatar.png")));
        assertEquals("", json(get("/api/user")).path("data").path("avatar").asString());
    }

    @Test
    @Order(3)
    void uploadPngStoresTempFileAndPublicPreviewWorks() throws Exception {
        HttpResponse<String> created = uploadMultipart("user_avatar.png", pngBytes, token);
        assertEquals(200, created.statusCode(), created.body());
        String expectedUrl = "http://localhost:" + port + "/api/temp/preview/user_avatar.png";
        JsonNode data = json(created).path("data");
        assertEquals(expectedUrl, data.path("avatar").asString());
        assertEquals("user_avatar.png", data.path("file_name").asString());
        assertEquals("image/png", data.path("content_type").asString());
        assertEquals(pngBytes.length, data.path("size").asInt());

        Path stored = ROOT.resolve("temp/user_avatar.png");
        assertTrue(Files.isRegularFile(stored));
        assertArrayEquals(pngBytes, Files.readAllBytes(stored));
        assertEquals(List.of("user_avatar.png"), tempImages());

        // 写入 user.json 的 avatar 字段
        JsonNode userJson = readUserJson();
        assertEquals(expectedUrl, userJson.path("avatar").asString());
        assertEquals(expectedUrl, json(get("/api/user")).path("data").path("avatar").asString());

        // 公开预览：不带 token 也能拿到原图字节
        HttpResponse<byte[]> preview = previewBytes("user_avatar.png", false);
        assertEquals(200, preview.statusCode());
        assertArrayEquals(pngBytes, preview.body());
        assertEquals("image/png", preview.headers().firstValue("Content-Type").orElse(""));
        assertTrue(preview.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        assertTrue(preview.headers().firstValue("Content-Disposition").orElse("").startsWith("inline"));
    }

    @Test
    @Order(4)
    void secondUploadDeletesOldImageAndUpdatesUserJson() throws Exception {
        // 上传一张伪装的 jpg（文件名仍叫 user_avatar.png，内容实际是 JPEG）
        HttpResponse<String> replaced = uploadMultipart("user_avatar.png", jpgBytes, token);
        assertEquals(200, replaced.statusCode(), replaced.body());
        String expectedUrl = "http://localhost:" + port + "/api/temp/preview/user_avatar.jpg";
        JsonNode data = json(replaced).path("data");
        assertEquals(expectedUrl, data.path("avatar").asString());
        assertEquals("user_avatar.jpg", data.path("file_name").asString());
        assertEquals("image/jpeg", data.path("content_type").asString());

        assertFalse(Files.exists(ROOT.resolve("temp/user_avatar.png")), "旧头像必须被删除");
        assertTrue(Files.isRegularFile(ROOT.resolve("temp/user_avatar.jpg")));
        assertArrayEquals(jpgBytes, Files.readAllBytes(ROOT.resolve("temp/user_avatar.jpg")));
        assertEquals(List.of("user_avatar.jpg"), tempImages(), "temp/ 只能保留一张头像图片");

        assertEquals(expectedUrl, readUserJson().path("avatar").asString());
        assertEquals(expectedUrl, json(get("/api/user")).path("data").path("avatar").asString());

        // 旧预览地址已失效；新地址公开可访问
        assertEquals(404, preview("user_avatar.png", false).statusCode());
        HttpResponse<byte[]> preview = previewBytes("user_avatar.jpg", false);
        assertEquals(200, preview.statusCode());
        assertArrayEquals(jpgBytes, preview.body());
        assertEquals("image/jpeg", preview.headers().firstValue("Content-Type").orElse(""));
    }

    @Test
    @Order(5)
    void failedUploadKeepsPreviousAvatarAndPreviewRejectsOtherNames() throws Exception {
        String before = readUserJson().path("avatar").asString();
        HttpResponse<String> bad = uploadMultipart("user_avatar.png",
                new byte[]{1, 2, 3, 4}, token);
        assertEquals(400, bad.statusCode(), bad.body());
        assertEquals("OSS-001", errorCode(bad));
        assertEquals(before, readUserJson().path("avatar").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("temp/user_avatar.jpg")));
        assertEquals(List.of("user_avatar.jpg"), tempImages());

        // 非头像文件名、路径穿越都不允许公开预览
        assertEquals(404, preview("other.png", false).statusCode());
        assertEquals(404, preview("session.json", false).statusCode());
        assertTrue(previewBytes("user_avatar.jpg", true).statusCode() == 200);
    }

    private List<String> tempImages() throws IOException {
        try (var stream = Files.list(ROOT.resolve("temp"))) {
            return stream.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString().toLowerCase(Locale.ROOT))
                    .filter(name -> name.startsWith("user_avatar.") || IMAGE_EXTENSIONS.stream().anyMatch(name::endsWith))
                    .sorted()
                    .toList();
        }
    }

    private JsonNode readUserJson() throws IOException {
        return mapper.readTree(Files.readString(ROOT.resolve("data/user.json"), StandardCharsets.UTF_8));
    }

    private static byte[] imageBytes(String format, int width, int height, Color color) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(color);
            graphics.fillRect(0, 0, width, height);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, format, out), "无法生成测试图片：" + format);
        return out.toByteArray();
    }

    private HttpResponse<String> uploadMultipart(String fileName, byte[] bytes, String tokenValue)
            throws Exception {
        String boundary = "----ossAvatar" + System.nanoTime();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        write(body, "--" + boundary + "\r\n");
        write(body, "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n");
        write(body, "Content-Type: application/octet-stream\r\n\r\n");
        body.write(bytes);
        write(body, "\r\n--" + boundary + "--\r\n");

        HttpRequest.Builder builder = HttpRequest.newBuilder(uri("/api/temp/upload"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()));
        if (tokenValue != null) {
            builder.header("X-OSS-Token", tokenValue);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> preview(String fileName, boolean withToken) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri("/api/temp/preview/" + fileName)).GET();
        if (withToken) {
            builder.header("X-OSS-Token", token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<byte[]> previewBytes(String fileName, boolean withToken) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri("/api/temp/preview/" + fileName)).GET();
        if (withToken) {
            builder.header("X-OSS-Token", token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path)).GET()
                .header("X-OSS-Token", token);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> postJson(String path, String body, String tokenValue) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (tokenValue != null) {
            builder.header("X-OSS-Token", tokenValue);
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

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }
}
