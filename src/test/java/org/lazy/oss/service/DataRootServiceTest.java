package org.lazy.oss.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lazy.oss.config.OssProperties;
import org.lazy.oss.data.vo.InitReportVO;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.entity.ServerEntity;
import org.lazy.oss.entity.UserEntity;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.SqliteDatabase;
import org.lazy.oss.io.repository.BigFileRepository;
import org.lazy.oss.io.repository.ConfigRepository;
import org.lazy.oss.io.repository.FileIndexRepository;
import org.lazy.oss.io.repository.ServerConfigRepository;
import org.lazy.oss.io.repository.ShareRepository;
import org.lazy.oss.io.repository.TrashRepository;
import org.lazy.oss.io.repository.UserRepository;
import org.lazy.oss.service.impl.DataRootServiceImpl;
import org.lazy.oss.util.NetworkUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 数据根初始化（v2 布局：无 config/ 目录，配置与数据统一为 data/oss.db）。 */
class DataRootServiceTest {

    @TempDir
    Path root;

    private final List<SqliteDatabase> opened = new ArrayList<>();

    @AfterEach
    void closeDatabases() {
        for (SqliteDatabase database : opened) {
            database.close();
        }
    }

    @Test
    void createsDataDirectoryAndSqliteDatabaseWithoutSeedData() {
        InitReportVO report = service().initialize();

        assertTrue(report.ready());
        for (String dir : DataRootPaths.DIRECTORIES) {
            assertTrue(Files.isDirectory(root.resolve(dir)), "缺少目录：" + dir);
        }
        assertFalse(Files.exists(root.resolve("config")), "v2 不应再创建 config/ 目录");
        assertTrue(report.createdFiles().contains("data/oss.db"), "初始化报告应包含 data/oss.db");
        for (String file : List.of("data/oss.db", "log/oss.log", "log/error.log")) {
            assertTrue(Files.isRegularFile(root.resolve(file)), "缺少文件：" + file);
        }
        assertFalse(Files.exists(root.resolve("repository/pet")), "不应创建固定测试 Bucket");

        DataRootPaths paths = paths();
        SqliteDatabase db = database(paths);

        ConfigEntity config = new ConfigRepository(db).load();
        assertEquals("", config.currentUser());
        assertEquals("", config.currentBucket());
        assertEquals("", config.currentProject());
        assertEquals(52_428_800L, config.maxUploadSize());
        assertEquals("MB", config.sizeUnit());

        ServerEntity server = new ServerConfigRepository(db).load();
        assertTrue(server.enabled());
        assertEquals(NetworkUtils.detectLanIpv4(), server.host(),
                "首次初始化应自动写入探测到的本机 IPv4（或回退 localhost）");
        assertEquals(4122, server.port());

        UserEntity user = new UserRepository(db).load();
        assertFalse(user.hasAccount(), "不应创建固定测试账号");

        assertTrue(new FileIndexRepository(db).load().files().isEmpty());
        assertEquals("", new FileIndexRepository(db).load().lastId());
        assertTrue(new ShareRepository(db).load().shares().isEmpty());
        assertTrue(new TrashRepository(db).load().trash().isEmpty());
        assertTrue(new BigFileRepository(db).load().files().isEmpty());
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
    }

    @Test
    void legacyJsonFilesAreIgnoredAndNotMigrated() throws IOException {
        Files.createDirectories(root.resolve("config"));
        Files.createDirectories(root.resolve("data"));
        Files.writeString(root.resolve("config/server.json"),
                "{\"version\":1,\"enabled\":false,\"host\":\"10.0.0.1\",\"port\":9999}",
                StandardCharsets.UTF_8);
        Files.writeString(root.resolve("data/user.json"),
                "{\"version\":1,\"username\":\"legacy-user\"}", StandardCharsets.UTF_8);

        service().initialize();

        DataRootPaths paths = paths();
        SqliteDatabase db = database(paths);
        assertTrue(new ServerConfigRepository(db).load().enabled());
        assertEquals(NetworkUtils.detectLanIpv4(), new ServerConfigRepository(db).load().host());
        assertFalse(new UserRepository(db).load().hasAccount(), "旧 user.json 不应迁移");
        assertTrue(Files.isRegularFile(root.resolve("config/server.json")), "旧文件不应被自动删除");
        assertTrue(Files.isRegularFile(root.resolve("data/user.json")));
    }

    private DataRootPaths paths() {
        return new DataRootPaths(new OssProperties(root));
    }

    private SqliteDatabase database(DataRootPaths paths) {
        SqliteDatabase database = new SqliteDatabase(paths);
        opened.add(database);
        return database;
    }

    private DataRootService service() {
        DataRootPaths paths = paths();
        SqliteDatabase database = database(paths);
        return new DataRootServiceImpl(paths, database,
                new ConfigRepository(database), new ServerConfigRepository(database));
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
}
