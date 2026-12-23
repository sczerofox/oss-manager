package org.lazy.oss.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lazy.oss.config.OssProperties;
import org.lazy.oss.data.vo.InitReportVO;
import org.lazy.oss.entity.TrashIndex;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.JsonStorage;
import org.lazy.oss.io.repository.BigFileRepository;
import org.lazy.oss.io.repository.ConfigRepository;
import org.lazy.oss.io.repository.FileIndexRepository;
import org.lazy.oss.io.repository.ServerConfigRepository;
import org.lazy.oss.io.repository.ShareRepository;
import org.lazy.oss.io.repository.TrashRepository;
import org.lazy.oss.io.repository.UserRepository;
import org.lazy.oss.service.impl.DataRootServiceImpl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataRootServiceTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @TempDir
    Path root;

    @Test
    void createsLayoutWithoutSeedData() {
        InitReportVO report = service().initialize();

        assertTrue(report.ready());
        for (String dir : DataRootPaths.DIRECTORIES) {
            assertTrue(Files.isDirectory(root.resolve(dir)), "缺少目录：" + dir);
        }
        for (String file : List.of("config/config.json", "config/server.json", "data/user.json",
                "data/file.json", "data/share.json", "data/trash.json", "data/big-file.json",
                "log/oss.log", "log/error.log")) {
            assertTrue(Files.isRegularFile(root.resolve(file)), "缺少文件：" + file);
        }
        assertFalse(Files.exists(root.resolve("repository/pet")), "不应创建固定测试 Bucket");

        JsonNode config = readJson("config/config.json");
        assertEquals("", config.path("current_user").asString());
        assertEquals("", config.path("current_bucket").asString());
        assertEquals("", config.path("current_project").asString());
        assertEquals(52_428_800L, config.path("max_upload_size").asLong());

        JsonNode user = readJson("data/user.json");
        assertEquals(1, user.path("version").asInt());
        assertFalse(user.has("username"), "不应创建固定测试账号");

        assertEquals(0, readJson("data/file.json").path("files").size());
        assertTrue(readJson("data/file.json").has("last_id"));
        assertEquals(0, readJson("data/share.json").path("shares").size());
        assertTrue(readJson("data/share.json").has("last_id"));
        assertEquals(0, readJson("data/trash.json").path("trash").size());
        assertTrue(readJson("data/trash.json").has("last_id"));
        assertEquals(0, readJson("data/big-file.json").path("files").size());
        assertTrue(readJson("data/big-file.json").has("last_id"));
        assertTrue(readJson("config/server.json").path("enabled").asBoolean());
        assertEquals("0.0.0.0", readJson("config/server.json").path("ip_address").asString());
        assertEquals("http://0.0.0.0:4122", readJson("config/server.json").path("base_url").asString());
    }

    @Test
    void backfillsLastIdForLegacyIndexes() throws IOException {
        Files.createDirectories(root.resolve("data"));
        Files.writeString(root.resolve("data/file.json"),
                "{\"version\":1,\"files\":[]}", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("data/trash.json"),
                "{\"version\":1,\"trash\":[]}", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("data/big-file.json"),
                "{\"version\":1,\"last_id\":\"big-abc\",\"sessions\":[]}", StandardCharsets.UTF_8);

        service().initialize();

        JsonNode file = readJson("data/file.json");
        assertTrue(file.has("last_id"), "file.json 应补齐 last_id");
        assertEquals("", file.path("last_id").asString());
        JsonNode trash = readJson("data/trash.json");
        assertTrue(trash.has("last_id"), "trash.json 应补齐 last_id");
        assertEquals("", trash.path("last_id").asString());
        JsonNode bigFile = readJson("data/big-file.json");
        assertTrue(bigFile.has("last_id"), "big-file.json 应补齐 last_id");
        assertEquals("", bigFile.path("last_id").asString());
        assertTrue(bigFile.has("files"), "big-file.json 应补齐 files");
    }

    @Test
    void legacyTrashEntryWithoutIsDeleteLoadsAsFalse() throws IOException {
        Files.createDirectories(root.resolve("data"));
        Files.writeString(root.resolve("data/trash.json"), """
                {"version":1,"last_id":"oss-trash-20261212-1","trash":[
                  {"trash_id":"oss-trash-20261212-1","type":"file",
                   "file_id":"oss-file-20261212-1","name":"a.txt",
                   "bucket":"pet","project":"images","trashed_name":null,
                   "size":1,"files":1,"md5":"x","extension":".txt",
                   "file_type":"text","trash_reason":"file",
                   "deleted_at":"2026-12-12T00:00:00"}
                ]}
                """, StandardCharsets.UTF_8);

        service().initialize();

        DataRootPaths paths = new DataRootPaths(new OssProperties(root));
        TrashIndex index = new TrashRepository(new JsonStorage(), paths).load();
        assertFalse(index.trash().get(0).isDelete());
    }

    @Test
    void secondRunIsIdempotent() throws IOException {
        DataRootService service = service();
        service.initialize();
        Map<String, Object[]> before = snapshot();

        service.initialize();
        Map<String, Object[]> after = snapshot();

        assertEquals(before.keySet(), after.keySet());
        for (String key : before.keySet()) {
            assertEquals(new String((byte[]) before.get(key)[0], StandardCharsets.UTF_8),
                    new String((byte[]) after.get(key)[0], StandardCharsets.UTF_8), key);
            assertEquals(before.get(key)[1], after.get(key)[1], key + " 的修改时间不该变化");
        }
        assertEquals(List.of(), tempFiles());
    }

    private DataRootService service() {
        DataRootPaths paths = new DataRootPaths(new OssProperties(root));
        JsonStorage storage = new JsonStorage();
        return new DataRootServiceImpl(paths, storage,
                new ConfigRepository(storage, paths),
                new ServerConfigRepository(storage, paths),
                new UserRepository(storage, paths),
                new FileIndexRepository(storage, paths),
                new ShareRepository(storage, paths),
                new TrashRepository(storage, paths),
                new BigFileRepository(storage, paths));
    }

    private Map<String, Object[]> snapshot() throws IOException {
        Map<String, Object[]> snapshot = new LinkedHashMap<>();
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path file : stream.filter(Files::isRegularFile).toList()) {
                snapshot.put(root.relativize(file).toString(),
                        new Object[]{Files.readAllBytes(file), Files.getLastModifiedTime(file).toMillis()});
            }
        }
        return snapshot;
    }

    private List<String> tempFiles() throws IOException {
        try (Stream<Path> stream = Files.walk(root)) {
            return stream.filter(path -> path.getFileName().toString().endsWith(".tmp"))
                    .map(path -> root.relativize(path).toString())
                    .toList();
        }
    }

    private JsonNode readJson(String relative) {
        return mapper.readTree(read(relative));
    }

    private String read(String relative) {
        try {
            return Files.readString(root.resolve(relative), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
