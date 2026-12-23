package org.lazy.oss.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lazy.oss.entity.ServerEntity;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.JsonStorage;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 启动监听配置解析：server.json、显式端口与 OSS_PORT 的优先级。 */
class ServerStartupConfigTest {

    @TempDir
    Path root;

    @Test
    void missingFileUsesDefaults() {
        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(env());

        assertTrue(plan.enabled());
        assertEquals("localhost", plan.host());
        assertEquals(4122, plan.port());
        assertFalse(plan.portExplicit());
        assertEquals("0.0.0.0", plan.ipAddress());
        assertEquals("http://0.0.0.0:4122", plan.baseUrl());
        assertEquals(4122, plan.defaultProperties().get("server.port"));
        assertEquals("localhost", plan.defaultProperties().get("server.address"));
        assertEquals("0.0.0.0", plan.defaultProperties().get("oss.ip-address"));
        assertEquals("http://0.0.0.0:4122", plan.defaultProperties().get("oss.base-url"));
        assertFalse(plan.defaultProperties().containsKey("spring.main.web-application-type"));
    }

    @Test
    void readsEnabledHostAndPortFromJson() throws IOException {
        writeJson("{\"version\":1,\"enabled\":false,\"host\":\"127.0.0.1\",\"port\":18080}");

        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(env());

        assertFalse(plan.enabled());
        assertEquals("127.0.0.1", plan.host());
        assertEquals(18080, plan.port());
        assertEquals(18080, plan.defaultProperties().get("server.port"));
        assertEquals("none", plan.defaultProperties().get("spring.main.web-application-type"));
    }

    @Test
    void missingEnabledAndHostUseDefaults() throws IOException {
        writeJson("{\"version\":1,\"port\":4222}");

        ServerEntity server = ServerStartupConfig.load(root.resolve("config/server.json"));

        assertTrue(server.enabled());
        assertEquals("localhost", server.host());
        assertEquals(4222, server.port());
    }

    @Test
    void explicitServerPortWinsOverServerJsonAndOssPort() throws IOException {
        writeJson("{\"version\":1,\"enabled\":true,\"host\":\"127.0.0.1\",\"port\":18080}");
        MockEnvironment environment = env()
                .withProperty("server.port", "0")
                .withProperty("OSS_PORT", "19090");

        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(environment);

        assertTrue(plan.portExplicit());
        assertFalse(plan.defaultProperties().containsKey("server.port"));
        assertEquals("127.0.0.1", plan.defaultProperties().get("server.address"));
    }

    @Test
    void ossPortOverridesServerJson() throws IOException {
        writeJson("{\"version\":1,\"enabled\":true,\"host\":\"localhost\",\"port\":4122}");
        MockEnvironment environment = env().withProperty("OSS_PORT", "19090");

        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(environment);

        assertEquals(19090, plan.port());
    }

    @Test
    void readsIpAddressFromJsonAndMapsToProperty() throws IOException {
        writeJson("{\"version\":1,\"enabled\":true,\"host\":\"0.0.0.0\",\"port\":4122,"
                + "\"ip_address\":\" 172.20.10.10 \"}");

        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(env());

        assertEquals("172.20.10.10", plan.ipAddress());
        assertEquals("172.20.10.10", plan.defaultProperties().get("oss.ip-address"));
        assertEquals("http://172.20.10.10:4122", plan.baseUrl());
        assertEquals("http://172.20.10.10:4122", plan.defaultProperties().get("oss.base-url"));
    }

    @Test
    void blankIpAddressInJsonFallsBackToHost() throws IOException {
        writeJson("{\"version\":1,\"enabled\":true,\"host\":\"localhost\",\"port\":4122,"
                + "\"ip_address\":\"\"}");

        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(env());

        assertEquals("", plan.ipAddress());
        assertFalse(plan.defaultProperties().containsKey("oss.ip-address"));
        assertEquals("http://localhost:4122", plan.baseUrl());
    }

    @Test
    void invalidIpAddressInFileIsRejected() throws IOException {
        writeJson("{\"version\":1,\"enabled\":true,\"host\":\"localhost\",\"port\":4122,"
                + "\"ip_address\":\"http://bad\"}");

        BizException error = assertThrows(BizException.class, () -> ServerStartupConfig.resolve(env()));
        assertTrue(error.getMessage().contains("ip_address"));
    }

    @Test
    void staleBaseUrlInJsonIsRecomputedFromIpAddressAndPort() throws IOException {
        writeJson("{\"version\":1,\"enabled\":true,\"host\":\"0.0.0.0\",\"port\":4122,"
                + "\"ip_address\":\"172.20.10.10\",\"base_url\":\"http://old.example.com:1/\"}");

        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(env());

        assertEquals("http://172.20.10.10:4122", plan.baseUrl());
        assertEquals("http://172.20.10.10:4122", plan.defaultProperties().get("oss.base-url"));
    }

    @Test
    void derivedBaseUrlUsesEffectiveOssPort() throws IOException {
        writeJson("{\"version\":1,\"enabled\":true,\"host\":\"0.0.0.0\",\"port\":4122,"
                + "\"ip_address\":\"172.20.10.10\"}");
        MockEnvironment environment = env().withProperty("OSS_PORT", "19090");

        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(environment);

        assertEquals(19090, plan.port());
        assertEquals("http://172.20.10.10:19090", plan.baseUrl());
    }

    @Test
    void invalidStoredBaseUrlIsIgnoredBecauseItIsDerived() throws IOException {
        writeJson("{\"version\":1,\"enabled\":true,\"host\":\"localhost\",\"port\":4122,"
                + "\"ip_address\":\"\",\"base_url\":\"ftp://bad\"}");

        ServerStartupConfig.Plan plan = ServerStartupConfig.resolve(env());

        assertEquals("http://localhost:4122", plan.baseUrl());
    }

    @Test
    void invalidOssPortIsRejected() {
        MockEnvironment environment = env().withProperty("OSS_PORT", "70000");

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> ServerStartupConfig.resolve(environment));
        assertTrue(error.getMessage().contains("OSS_PORT"));
    }

    @Test
    void invalidHostInFileIsRejected() throws IOException {
        writeJson("{\"version\":1,\"enabled\":true,\"host\":\"http://bad\",\"port\":4122}");

        assertThrows(BizException.class,
                () -> ServerStartupConfig.resolve(env()));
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

    private void writeJson(String json) throws IOException {
        Path config = root.resolve("config");
        Files.createDirectories(config);
        Files.writeString(config.resolve("server.json"), json, StandardCharsets.UTF_8);
    }
}
