package org.lazy.oss.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 生成链接使用生效的监听 host 与实际端口。 */
class BaseUrlProviderTest {

    @Test
    void usesConfiguredHostAndPort() {
        BaseUrlProvider urls = new BaseUrlProvider(new MockEnvironment()
                .withProperty("server.address", "0.0.0.0")
                .withProperty("server.port", "4222"));

        assertEquals("0.0.0.0", urls.host());
        assertEquals("http://0.0.0.0:4222", urls.baseUrl());
        assertEquals("http://0.0.0.0:4222/api/file/preview/a b.txt",
                urls.filePreviewUrl("a b.txt"));
    }

    @Test
    void bracketsIpv6Host() {
        BaseUrlProvider urls = new BaseUrlProvider(new MockEnvironment()
                .withProperty("server.address", "::1")
                .withProperty("server.port", "4122"));

        assertEquals("http://[::1]:4122", urls.baseUrl());
    }

    @Test
    void defaultsToLocalhostAndPrefersLocalServerPort() {
        BaseUrlProvider urls = new BaseUrlProvider(new MockEnvironment()
                .withProperty("local.server.port", "5000")
                .withProperty("server.port", "4222"));

        assertEquals("localhost", urls.host());
        assertEquals("http://localhost:5000", urls.baseUrl());
    }
}
