package org.lazy.oss.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lazy.oss.entity.ServerEntity;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.SqliteDatabase;
import org.lazy.oss.io.repository.ServerConfigRepository;
import org.lazy.oss.util.NetworkUtils;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 启动监听配置解析：data/oss.db 的 server_config、显式端口与 OSS_PORT 的优先级。 */
class ServerStartupConfigTest {

    @TempDir
    Path root;

    @Test
    void missingDatabaseUsesDefaultsWithoutCreatingFile() {
        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(env());

        String expectedHost = NetworkUtils.detectLanIpv4();
        assertTrue(plan.enabled());
        assertEquals(expectedHost, plan.host());
        assertEquals(4122, plan.port());
        assertFalse(plan.portExplicit());
        assertEquals(4122, plan.defaultProperties().get("server.port"));
        assertEquals(expectedHost, plan.defaultProperties().get("server.address"));
        assertFalse(plan.defaultProperties().containsKey("spring.main.web-application-type"));
        assertFalse(Files.exists(root.resolve("data/oss.db")), "解析配置不应创建数据库文件");
    }

    @Test
    void readsEnabledHostAndPortFromDatabase() {
        writeServer(false, "127.0.0.1", 18080);

        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(env());

        assertFalse(plan.enabled());
        assertEquals("127.0.0.1", plan.host());
        assertEquals(18080, plan.port());
        assertEquals(18080, plan.defaultProperties().get("server.port"));
        assertEquals("none", plan.defaultProperties().get("spring.main.web-application-type"));
    }

    @Test
    void missingServerRowUsesDefaults() {
        DataRootPaths paths = new DataRootPaths(new OssProperties(root));
        SqliteDatabase database = new SqliteDatabase(paths);
        try {
            database.initialize();
        } finally {
            database.close();
        }

        ServerEntity server = ServerStartupConfig.load(root);

        assertTrue(server.enabled());
        assertEquals(NetworkUtils.detectLanIpv4(), server.host());
        assertEquals(4122, server.port());
    }

    @Test
    void explicitServerPortWinsOverDatabaseAndOssPort() {
        writeServer(true, "127.0.0.1", 18080);
        MockEnvironment environment = env()
                .withProperty("server.port", "0")
                .withProperty("OSS_PORT", "19090");

        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(environment);

        assertTrue(plan.portExplicit());
        assertFalse(plan.defaultProperties().containsKey("server.port"));
        assertEquals("127.0.0.1", plan.defaultProperties().get("server.address"));
    }

    @Test
    void ossPortOverridesDatabasePort() {
        writeServer(true, "localhost", 4122);
        MockEnvironment environment = env().withProperty("OSS_PORT", "19090");

        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(environment);

        assertEquals(19090, plan.port());
    }

    @Test
    void invalidOssPortIsRejected() {
        MockEnvironment environment = env().withProperty("OSS_PORT", "70000");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> ServerStartupConfig.resolve(environment));
        assertTrue(error.getMessage().contains("OSS_PORT"));
    }

    @Test
    void invalidHostInDatabaseIsRejected() {
        writeServer(true, "http://bad", 4122);

        assertThrows(BizException.class, () -> ServerStartupConfig.resolve(env()));
    }

    @Test
    void corruptedDatabaseIsRejected() throws IOException {
        Files.createDirectories(root.resolve("data"));
        Files.writeString(root.resolve("data/oss.db"), "this is not a sqlite database",
                StandardCharsets.UTF_8);

        assertThrows(BizException.class, () -> ServerStartupConfig.resolve(env()));
    }

    @Test
    void commandLineRootAndServerPortAreRead() {
        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(
                "--oss.root=" + root.toAbsolutePath(),
                "--server.port=0");

        assertEquals(root.toAbsolutePath().normalize(), plan.root());
        assertTrue(plan.portExplicit());
    }

    private MockEnvironment env() {
        return new MockEnvironment().withProperty("oss.root", root.toString());
    }

    private void writeServer(boolean enabled, String host, int port) {
        DataRootPaths paths = new DataRootPaths(new OssProperties(root));
        SqliteDatabase database = new SqliteDatabase(paths);
        try {
            database.initialize();
            new ServerConfigRepository(database).save(new ServerEntity(1, enabled, host, port));
        } finally {
            database.close();
        }
    }
}
