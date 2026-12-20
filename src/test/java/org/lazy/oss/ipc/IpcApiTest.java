package org.lazy.oss.ipc;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 通过真正的 Windows 命名管道调用 IPC 协议，验证分派、错误和主要业务。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "oss.ipc.enabled=true")
class IpcApiTest {

    private static final String PIPE = "\\\\.\\pipe\\oss-manager-test-" + UUID.randomUUID();
    private static final Path ROOT = createRoot();
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final AtomicInteger REQUEST_ID = new AtomicInteger();

    @DynamicPropertySource
    static void ipcProperties(DynamicPropertyRegistry registry) {
        registry.add("oss.ipc.pipe", () -> PIPE);
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-ipc-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void helloPingAndProtocolErrors() throws Exception {
        try (NamedPipeClient client = connect()) {
            JsonNode hello = data(client, "hello", Map.of());
            assertEquals(2, hello.path("protocol_version").asInt());
            assertEquals("oss-manager", hello.path("service").asText());
            assertEquals(PIPE, hello.path("pipe").asText());
            assertTrue(hello.path("pid").asLong() > 0);
            assertTrue(hello.path("token_required").asBoolean());
            List<String> publicOps = new ArrayList<>();
            for (JsonNode op : hello.path("public_ops")) {
                publicOps.add(op.asText());
            }
            assertEquals(List.of("hello", "system.ping", "user.check", "user.login", "user.create",
                    "user.reset", "user.delete", "share.download"), publicOps);
            assertFalse(hello.path("root_switching_supported").asBoolean());
            assertEquals("服务正常", data(client, "system.ping", Map.of()).asText());

            JsonNode malformed = sendRaw(client, "{not-json".getBytes(StandardCharsets.UTF_8));
            assertFalse(malformed.path("ok").asBoolean());
            assertEquals("OSS-006", malformed.path("error").path("code").asText());

            String token = login(client);
            JsonNode unknown = send(client, token, "no.such.op", Map.of());
            assertFalse(unknown.path("ok").asBoolean());
            assertEquals("OSS-002", unknown.path("error").path("code").asText());

            JsonNode badArgs = send(client, token, "bucket.get", Map.of("name", 123));
            assertFalse(badArgs.path("ok").asBoolean());
            assertEquals("OSS-001", badArgs.path("error").path("code").asText());

            assertEquals("服务正常", data(client, "system.ping", Map.of()).asText());
        }
    }

    @Test
    void protectedOperationsRequireToken() throws Exception {
        try (NamedPipeClient client = connect()) {
            JsonNode missing = send(client, "config.get", Map.of());
            assertFalse(missing.path("ok").asBoolean());
            assertEquals("OSS-018", missing.path("error").path("code").asText());

            JsonNode argToken = send(client, "config.get",
                    Map.of("token", "00000000000000000000000000000000"));
            assertFalse(argToken.path("ok").asBoolean());
            assertEquals("OSS-018", argToken.path("error").path("code").asText());

            JsonNode invalid = send(client, "bad-token", "config.get", Map.of());
            assertFalse(invalid.path("ok").asBoolean());
            assertEquals("OSS-018", invalid.path("error").path("code").asText());

            JsonNode renewWithoutToken = send(client, "user.token.renew",
                    Map.of("username", "lazy", "password", "123456"));
            assertFalse(renewWithoutToken.path("ok").asBoolean());
            assertEquals("OSS-018", renewWithoutToken.path("error").path("code").asText());

            String token = login(client);
            assertTrue(data(client, token, "config.get", Map.of()).isObject());

            JsonNode renewed = data(client, token, "user.token.renew",
                    Map.of("username", "lazy", "password", "123456"));
            String newToken = renewed.path("token").asText();
            assertFalse(newToken.isBlank());
            assertNotEquals(token, newToken);

            JsonNode oldToken = send(client, token, "config.get", Map.of());
            assertFalse(oldToken.path("ok").asBoolean());
            assertEquals("OSS-018", oldToken.path("error").path("code").asText());
            assertTrue(data(client, newToken, "config.get", Map.of()).isObject());
        }
    }

    @Test
    void bucketAndProjectUseCurrentContext() throws Exception {
        String suffix = suffix();
        String bucket = "ipc-b-" + suffix;
        String project = "ipc-p-" + suffix;
        try (NamedPipeClient client = connect()) {
            String token = login(client);
            data(client, token, "config.set_current", Map.of("bucket", "pet", "project", "images"));
            data(client, token, "bucket.create", Map.of("name", bucket));
            data(client, token, "bucket.use", Map.of("name", bucket));
            JsonNode createdProject = data(client, token, "project.create", Map.of("name", project));
            assertEquals(project, createdProject.path("name").asText());
            JsonNode config = data(client, token, "config.get", Map.of());
            assertEquals(bucket, config.path("current_bucket").asText());
            assertEquals(project, config.path("current_project").asText());
            assertTrue(data(client, token, "bucket.get", Map.of("name", bucket))
                    .path("projects").isArray());
            data(client, token, "config.set_current", Map.of("bucket", "pet", "project", "images"));
        } finally {
            try (NamedPipeClient client = connect()) {
                try {
                    String token = login(client);
                    data(client, token, "config.set_current", Map.of("bucket", bucket));
                    data(client, token, "project.delete", Map.of("name", project, "force", true));
                } catch (Exception | AssertionError ignored) {
                    // 测试失败时尽量恢复当前上下文
                }
                try {
                    String token = login(client);
                    data(client, token, "config.set_current", Map.of("bucket", "pet", "project", "images"));
                    data(client, token, "bucket.delete", Map.of("name", bucket, "force", true));
                } catch (Exception | AssertionError ignored) {
                    // 清理失败不影响主断言
                }
            }
        }
    }

    @Test
    void fileUploadListDownloadAndDelete() throws Exception {
        String suffix = suffix();
        String name = "ipc-file-" + suffix + ".txt";
        byte[] content = ("ipc-file-content-" + suffix).getBytes(StandardCharsets.UTF_8);
        Path source = Files.createTempFile("oss-ipc-upload-", ".txt");
        Files.write(source, content);
        String fileId = null;
        try (NamedPipeClient client = connect()) {
            String token = login(client);
            data(client, token, "config.set_current", Map.of("bucket", "pet", "project", "images"));
            JsonNode uploaded = data(client, token, "file.upload",
                    Map.of("source", source.toString(), "name", name));
            fileId = uploaded.path("file_id").asText();
            assertTrue(fileId.matches("oss-file-\\d{8}-\\d+"));
            assertEquals(name, uploaded.path("file_name").asText());
            assertEquals("pet", uploaded.path("bucket").asText());
            assertEquals("images", uploaded.path("project").asText());

            JsonNode page = data(client, token, "file.list",
                    Map.of("page", 1, "size", 50, "search", name));
            assertTrue(containsRecord(page.path("records"), "file_id", fileId));
            assertEquals(name, data(client, token, "file.get", Map.of("file_id", fileId))
                    .path("file_name").asText());

            JsonNode download = data(client, token, "file.download", Map.of("file_id", fileId));
            Path downloaded = Path.of(download.path("path").asText());
            assertArrayEquals(content, Files.readAllBytes(downloaded));

            data(client, token, "file.delete", Map.of("file_id", fileId));
            fileId = null;
        } finally {
            Files.deleteIfExists(source);
            if (fileId != null) {
                try (NamedPipeClient client = connect()) {
                    String token = login(client);
                    data(client, token, "file.delete", Map.of("file_id", fileId));
                } catch (Exception ignored) {
                    // 清理失败不影响主断言
                }
            }
        }
    }

    @Test
    void trashGetAndRestore() throws Exception {
        String suffix = suffix();
        String name = "ipc-trash-" + suffix + ".txt";
        Path source = Files.createTempFile("oss-ipc-trash-", ".txt");
        Files.writeString(source, "ipc-trash-content-" + suffix, StandardCharsets.UTF_8);
        try (NamedPipeClient client = connect()) {
            String token = login(client);
            data(client, token, "config.set_current", Map.of("bucket", "pet", "project", "images"));
            JsonNode uploaded = data(client, token, "file.upload",
                    Map.of("source", source.toString(), "name", name));
            String fileId = uploaded.path("file_id").asText();
            JsonNode deleted = data(client, token, "file.delete", Map.of("file_id", fileId));
            String trashId = deleted.path("trash_id").asText();
            assertTrue(trashId.matches("oss-trash-\\d{8}-\\d+"));

            JsonNode trash = data(client, token, "trash.get", Map.of("trash_id", trashId));
            assertEquals("file", trash.path("type").asText());
            assertEquals(fileId, trash.path("file_id").asText());

            data(client, token, "trash.restore", Map.of("trash_id", trashId, "force", true));
            assertEquals(name, data(client, token, "file.get", Map.of("file_id", fileId))
                    .path("file_name").asText());
            data(client, token, "file.delete", Map.of("file_id", fileId));
        } finally {
            Files.deleteIfExists(source);
        }
    }

    @Test
    void shareCreateGetDownloadAndDelete() throws Exception {
        String suffix = suffix();
        String name = "ipc-share-" + suffix + ".txt";
        byte[] content = ("ipc-share-content-" + suffix).getBytes(StandardCharsets.UTF_8);
        Path source = Files.createTempFile("oss-ipc-share-", ".txt");
        Files.write(source, content);
        try (NamedPipeClient client = connect()) {
            String accessToken = login(client);
            data(client, accessToken, "config.set_current", Map.of("bucket", "pet", "project", "images"));
            String fileId = data(client, accessToken, "file.upload",
                    Map.of("source", source.toString(), "name", name)).path("file_id").asText();
            JsonNode created = data(client, accessToken, "share.create",
                    Map.of("file_id", fileId, "expire_days", 1, "max_downloads", 2));
            String shareId = created.path("share_id").asText();
            String shareToken = created.path("token").asText();
            assertFalse(shareId.isBlank());
            assertFalse(shareToken.isBlank());

            assertEquals(fileId, data(client, accessToken, "share.get", Map.of("share_id", shareId))
                    .path("file_id").asText());
            JsonNode download = data(client, "share.download", Map.of("token", shareToken));
            assertEquals(name, download.path("file_name").asText());
            assertArrayEquals(content, Files.readAllBytes(Path.of(download.path("path").asText())));
            assertTrue(data(client, accessToken, "share.list", Map.of("page", 1, "size", 50))
                    .path("records").isArray());

            data(client, accessToken, "share.delete", Map.of("share_id", shareId, "force", true));
            data(client, accessToken, "file.delete", Map.of("file_id", fileId));
        } finally {
            Files.deleteIfExists(source);
        }
    }

    @Test
    void bigFileOneShotAndSession() throws Exception {
        String suffix = suffix();
        Path source = Files.createTempFile("oss-ipc-big-", ".bin");
        Files.writeString(source, "ipc-big-content-" + suffix, StandardCharsets.UTF_8);
        try {
            try (NamedPipeClient client = connect()) {
                String token = login(client);
                data(client, token, "config.set_current", Map.of("bucket", "pet", "project", "images"));
                String name = "ipc-big-" + suffix + ".bin";
                JsonNode imported = data(client, token, "file.upload_big",
                        Map.of("source", source.toString(), "name", name));
                String bigId = imported.path("file_id").asText();
                assertTrue(bigId.startsWith("oss-big-file-"), bigId);
                assertTrue(containsRecord(data(client, token, "file.list_big",
                        Map.of("page", 1, "size", 50, "search", name)).path("records"),
                        "file_id", bigId));
                data(client, token, "file.delete", Map.of("file_id", bigId));
            }
            try (NamedPipeClient client = connect()) {
                String token = login(client);
                String sessionName = "ipc-session-" + suffix + ".txt";
                String sessionContent = "s" + suffix.substring(0, 4);
                JsonNode init = data(client, token, "bigfile.init",
                        Map.of("file_name", sessionName, "size", 5, "chunk_size", 5));
                String uploadId = init.path("upload_id").asText();
                JsonNode status = data(client, token, "bigfile.status", Map.of("upload_id", uploadId));
                assertEquals(1, status.path("total_chunks").asInt());
                data(client, token, "bigfile.upload_chunk",
                        Map.of("upload_id", uploadId, "index", 0, "data_base64",
                                Base64.getEncoder().encodeToString(
                                        sessionContent.getBytes(StandardCharsets.UTF_8))));
                JsonNode after = data(client, token, "bigfile.status", Map.of("upload_id", uploadId));
                assertEquals(1, after.path("received_chunks").asInt());
                JsonNode complete = data(client, token, "bigfile.complete",
                        Map.of("upload_id", uploadId));
                String fileId = complete.path("file").path("file_id").asText();
                assertTrue(fileId.startsWith("oss-big-file-"), fileId);
                data(client, token, "file.delete", Map.of("file_id", fileId));
            }
        } finally {
            Files.deleteIfExists(source);
        }
    }

    private static NamedPipeClient connect() throws Exception {
        return NamedPipeClient.connect(PIPE, 10000);
    }

    private JsonNode send(NamedPipeClient client, String op, Map<String, Object> args)
            throws Exception {
        return send(client, null, op, args);
    }

    private JsonNode send(NamedPipeClient client, String token, String op,
                          Map<String, Object> args) throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("id", REQUEST_ID.incrementAndGet());
        request.put("op", op);
        if (token != null) {
            request.put("token", token);
        }
        request.put("args", args);
        return sendRaw(client, MAPPER.writeValueAsBytes(request));
    }

    private JsonNode sendRaw(NamedPipeClient client, byte[] request) throws Exception {
        byte[] response = client.request(request);
        return MAPPER.readTree(response);
    }

    private JsonNode data(NamedPipeClient client, String op, Map<String, Object> args)
            throws Exception {
        return data(client, null, op, args);
    }

    private JsonNode data(NamedPipeClient client, String token, String op,
                          Map<String, Object> args) throws Exception {
        JsonNode response = send(client, token, op, args);
        assertTrue(response.path("ok").asBoolean(), response.toString());
        return response.path("data");
    }

    private String login(NamedPipeClient client) throws Exception {
        JsonNode response = send(client, "user.login",
                Map.of("username", "lazy", "password", "123456"));
        if (!response.path("ok").asBoolean()) {
            JsonNode created = send(client, "user.create",
                    Map.of("username", "lazy", "password", "123456"));
            assertTrue(created.path("ok").asBoolean(), created.toString());
            response = send(client, "user.login",
                    Map.of("username", "lazy", "password", "123456"));
        }
        assertTrue(response.path("ok").asBoolean(), response.toString());
        String token = response.path("data").path("token").asText();
        assertFalse(token.isBlank(), "登录未返回 token");
        JsonNode bucket = send(client, token, "bucket.create", Map.of("name", "pet"));
        if (!bucket.path("ok").asBoolean()
                && !"OSS-201".equals(bucket.path("error").path("code").asText())) {
            throw new AssertionError(bucket.toString());
        }
        data(client, token, "bucket.use", Map.of("name", "pet"));
        JsonNode project = send(client, token, "project.create", Map.of("name", "images"));
        if (!project.path("ok").asBoolean()
                && !"OSS-206".equals(project.path("error").path("code").asText())) {
            throw new AssertionError(project.toString());
        }
        data(client, token, "project.use", Map.of("name", "images"));
        return token;
    }

    private static boolean containsRecord(JsonNode records, String field, String value) {
        if (!records.isArray()) {
            return false;
        }
        List<String> values = new ArrayList<>();
        for (JsonNode record : records) {
            values.add(record.path(field).asText());
        }
        return values.contains(value);
    }

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
