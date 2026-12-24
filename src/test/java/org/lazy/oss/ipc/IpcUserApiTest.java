package org.lazy.oss.ipc;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.lazy.oss.TestDb;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 通过命名管道验证账号创建、改密一次、第二次改密删除全部数据，以及公开重置。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "oss.ipc.enabled=true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class IpcUserApiTest {

    private static final String PIPE = "\\\\.\\pipe\\oss-manager-user-test-" + UUID.randomUUID();
    private static final Path ROOT = createRoot();
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final AtomicInteger REQUEST_ID = new AtomicInteger();
    private static final String DELETED_MESSAGE =
            "删除用户成功，使用user create <username> 或者http创建用户";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.ipc.pipe", () -> PIPE);
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-ipc-user-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @Order(1)
    void createThenChangePasswordOnceAndSecondChangeDeletesAllData() throws Exception {
        try (NamedPipeClient client = connect()) {
            JsonNode hello = data(client, null, "hello", Map.of());
            assertEquals(2, hello.path("protocol_version").asInt());
            assertTrue(contains(hello.path("public_ops"), "user.create"));
            assertTrue(contains(hello.path("public_ops"), "user.reset"));
            assertTrue(contains(hello.path("public_ops"), "user.check"));
        }

        Path source = Files.createTempFile("oss-ipc-user-", ".txt");
        Files.writeString(source, "ipc-user-" + UUID.randomUUID(), StandardCharsets.UTF_8);
        try (NamedPipeClient client = connect()) {
            JsonNode beforeCreate = data(client, null, "user.check", Map.of());
            assertFalse(beforeCreate.path("normal").asBoolean());
            assertEquals("用户信息是否正常: 异常，未创建用户",
                    beforeCreate.path("message").asString());

            JsonNode created = data(client, null, "user.create",
                    Map.of("username", "lazy", "password", "123456"));
            assertEquals("lazy", created.path("username").asString());

            JsonNode normal = data(client, null, "user.check", Map.of());
            assertTrue(normal.path("normal").asBoolean());
            assertEquals("lazy", normal.path("username").asString());
            assertEquals("用户信息是否正常: 正常，用户名: lazy",
                    normal.path("message").asString());

            JsonNode duplicate = send(client, null, "user.create",
                    Map.of("username", "another", "password", "123456"));
            assertFalse(duplicate.path("ok").asBoolean());
            assertEquals("OSS-003", duplicate.path("error").path("code").asString());

            JsonNode invalid = send(client, null, "user.create",
                    Map.of("username", "bad user", "password", "123456"));
            assertFalse(invalid.path("ok").asBoolean());
            assertEquals("OSS-001", invalid.path("error").path("code").asString());

            String token = login(client, "lazy", "123456");
            data(client, token, "bucket.create", Map.of("name", "pet"));
            data(client, token, "bucket.use", Map.of("name", "pet"));
            data(client, token, "project.create", Map.of("name", "images"));
            data(client, token, "project.use", Map.of("name", "images"));
            data(client, token, "file.upload",
                    Map.of("source", source.toString(), "name", "user-file.txt"));

            JsonNode wrongOld = send(client, token, "user.update",
                    Map.of("username", "lazy", "old_password", "wrong",
                            "new_password", "654321"));
            assertFalse(wrongOld.path("ok").asBoolean());
            assertEquals("OSS-020", wrongOld.path("error").path("code").asString());

            JsonNode first = data(client, token, "user.update",
                    Map.of("username", "lazy", "old_password", "123456",
                            "new_password", "654321"));
            assertTrue(first.path("password_changed").asBoolean());
            assertFalse(first.path("data_deleted").asBoolean());
            assertTrue(login(client, "lazy", "123456").isBlank());
            assertFalse(login(client, "lazy", "654321").isBlank());

            // 第一次改密后 token 仍有效；第二次改密（旧口令为 654321）会删号并清空数据。
            JsonNode second = data(client, token, "user.update",
                    Map.of("username", "lazy", "old_password", "654321",
                            "new_password", "999999"));
            assertFalse(second.path("password_changed").asBoolean());
            assertTrue(second.path("data_deleted").asBoolean());
            assertEquals(DELETED_MESSAGE, second.path("message").asString());
            assertTrue(login(client, "lazy", "654321").isBlank());
            assertTrue(login(client, "lazy", "999999").isBlank());
            JsonNode afterDelete = send(client, token, "config.get", Map.of());
            assertFalse(afterDelete.path("ok").asBoolean());
            assertEquals("OSS-018", afterDelete.path("error").path("code").asString());
            JsonNode afterDeleteCheck = data(client, null, "user.check", Map.of());
            assertFalse(afterDeleteCheck.path("normal").asBoolean());

            JsonNode recreated = data(client, null, "user.create",
                    Map.of("username", "fresh", "password", "secret"));
            assertEquals("fresh", recreated.path("username").asString());
        } finally {
            Files.deleteIfExists(source);
        }
    }

    @Test
    @Order(2)
    void resetIsPublicAndFileDataBlocksCreate() throws Exception {
        try (NamedPipeClient client = connect()) {
            // 上一条测试可能已失败退出，先尽力清理，保证本测试不依赖其成功。
            send(client, null, "user.reset", Map.of());
            JsonNode created = data(client, null, "user.create",
                    Map.of("username", "lazy", "password", "123456"));
            assertEquals("lazy", created.path("username").asString());

            JsonNode reset = data(client, null, "user.reset", Map.of());
            assertTrue(reset.path("deleted").asBoolean());
            assertEquals(DELETED_MESSAGE, reset.path("message").asString());
            assertTrue(login(client, "lazy", "123456").isBlank());
            assertFalse(data(client, null, "user.check", Map.of()).path("normal").asBoolean());

            // 公开重置可重复调用；无账号但 files 表有数据时禁止创建用户。
            TestDb.exec(ROOT, "INSERT INTO files (file_id, seq, user, bucket, project, file_name, "
                            + "extension, file_type, size, md5, is_trash, trash_reason, deleted_at) "
                            + "VALUES (?, 0, ?, ?, ?, ?, ?, ?, ?, ?, 0, '', '')",
                    "oss-file-20261215-1", "lazy", "pet", "images", "guard.txt", ".txt", "text", 1L, "x");
            JsonNode blocked = send(client, null, "user.create",
                    Map.of("username", "lazy", "password", "123456"));
            assertFalse(blocked.path("ok").asBoolean());
            assertEquals("OSS-003", blocked.path("error").path("code").asString());

            data(client, null, "user.reset", Map.of());
            JsonNode afterReset = data(client, null, "user.create",
                    Map.of("username", "again", "password", "123456"));
            assertEquals("again", afterReset.path("username").asString());
            assertEquals("again", data(client, null, "user.check", Map.of())
                    .path("username").asString());
        }
    }

    private static NamedPipeClient connect() throws Exception {
        return NamedPipeClient.connect(PIPE, 10000);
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
        return MAPPER.readTree(client.request(MAPPER.writeValueAsBytes(request)));
    }

    private JsonNode data(NamedPipeClient client, String token, String op,
                          Map<String, Object> args) throws Exception {
        JsonNode response = send(client, token, op, args);
        assertTrue(response.path("ok").asBoolean(), response.toString());
        return response.path("data");
    }

    private String login(NamedPipeClient client, String username, String password)
            throws Exception {
        JsonNode response = send(client, null, "user.login",
                Map.of("username", username, "password", password));
        if (!response.path("ok").asBoolean()) {
            return "";
        }
        return response.path("data").path("token").asString();
    }

    private static boolean contains(JsonNode array, String value) {
        for (JsonNode item : array) {
            if (value.equals(item.asText())) {
                return true;
            }
        }
        return false;
    }
}
