package org.lazy.oss.sdk;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OssClientConfigTest {
    @Test
    void suppliesDefaultsAndNormalizesLocations() {
        OssClientConfig config = OssClientConfig.builder().build();
        assertEquals(OssClientConfig.TransportMode.HTTP, config.transport());
        assertEquals("http://localhost:4122", config.resolvedBaseUrl());
        assertEquals("\\\\.\\pipe\\oss-manager.control", config.resolvedPipeName());
        assertEquals("\\\\.\\pipe\\custom",
                OssClientConfig.builder().pipeName("custom").build().resolvedPipeName());
        assertTrue(config.autoLogin());
        assertTrue(config.autoContext());
    }

    @Test
    void supportsHostAndPortConvenience() {
        OssClientConfig config = OssClientConfig.builder()
                .http().host("192.168.31.50").port(4123).build();
        assertEquals("http://192.168.31.50:4123", config.resolvedBaseUrl());

        OssClientConfig defaultPort = OssClientConfig.builder()
                .http().host("localhost").build();
        assertEquals("http://localhost:4122", defaultPort.resolvedBaseUrl());
    }

    @Test
    void acceptsBuilderOverrides() {
        OssClientConfig config = OssClientConfig.builder()
                .pipe().pipeName("\\\\.\\pipe\\x")
                .credentials("lazy", "123456")
                .bucket("pet").project("images")
                .connectTimeout(Duration.ofSeconds(2))
                .requestTimeout(Duration.ofSeconds(4))
                .uploadTimeout(Duration.ofMinutes(4))
                .downloadTimeout(Duration.ofMinutes(4))
                .autoLogin(false).autoContext(false)
                .build();
        assertEquals(OssClientConfig.TransportMode.PIPE, config.transport());
        assertEquals("\\\\.\\pipe\\x", config.resolvedPipeName());
        assertEquals("lazy", config.username());
        assertFalse(config.autoLogin());
        assertFalse(config.autoContext());
    }
}
