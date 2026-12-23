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
    void configuredBaseUrlOverridesListenAddressForAllLinks() {
        BaseUrlProvider urls = new BaseUrlProvider(new MockEnvironment()
                .withProperty("server.address", "0.0.0.0")
                .withProperty("server.port", "4122")
                .withProperty("oss.base-url", "http://172.20.10.10:4122/"));

        assertEquals("http://172.20.10.10:4122", urls.baseUrl());
        assertEquals("http://172.20.10.10:4122/api/file/preview/我的世界壁纸.mp4",
                urls.filePreviewUrl("我的世界壁纸.mp4"));
        assertEquals("http://172.20.10.10:4122/api/file/download/我的世界壁纸.mp4",
                urls.fileDownloadUrl("我的世界壁纸.mp4"));
    }

    @Test
    void bareBaseUrlAppendsConfiguredPort() {
        BaseUrlProvider urls = new BaseUrlProvider(new MockEnvironment()
                .withProperty("server.address", "0.0.0.0")
                .withProperty("server.port", "4222")
                .withProperty("oss.base-url", "172.20.10.10"));

        assertEquals("http://172.20.10.10:4222", urls.baseUrl());
    }

    @Test
    void ipAddressTakesPrecedenceOverBaseUrlAndHost() {
        BaseUrlProvider urls = new BaseUrlProvider(new MockEnvironment()
                .withProperty("server.address", "0.0.0.0")
                .withProperty("server.port", "4122")
                .withProperty("oss.ip-address", "172.20.10.10")
                .withProperty("oss.base-url", "http://should-not-win:9999"));

        assertEquals("172.20.10.10", urls.ipAddress());
        assertEquals("http://172.20.10.10:4122", urls.baseUrl());
        assertEquals("http://172.20.10.10:4122/api/file/download/我的世界壁纸.mp4",
                urls.fileDownloadUrl("我的世界壁纸.mp4"));
    }

    @Test
    void wildcardOrBlankIpFallsBackToHost() {
        BaseUrlProvider wildcard = new BaseUrlProvider(new MockEnvironment()
                .withProperty("server.address", "localhost")
                .withProperty("server.port", "4122")
                .withProperty("oss.ip-address", "0.0.0.0"));
        BaseUrlProvider blank = new BaseUrlProvider(new MockEnvironment()
                .withProperty("server.address", "localhost")
                .withProperty("server.port", "4122")
                .withProperty("oss.ip-address", "  "));

        assertEquals("http://localhost:4122", wildcard.baseUrl());
        assertEquals("http://localhost:4122", blank.baseUrl());
    }

    @Test
    void ipv6IpAddressIsBracketed() {
        BaseUrlProvider urls = new BaseUrlProvider(new MockEnvironment()
                .withProperty("server.address", "0.0.0.0")
                .withProperty("server.port", "4122")
                .withProperty("oss.ip-address", "::1"));

        assertEquals("http://[::1]:4122", urls.baseUrl());
    }

    @Test
    void wildcardIpAndWildcardBaseUrlFallBackToNonWildcardHost() {
        BaseUrlProvider urls = new BaseUrlProvider(new MockEnvironment()
                .withProperty("server.address", "localhost")
                .withProperty("server.port", "4122")
                .withProperty("oss.ip-address", "0.0.0.0")
                .withProperty("oss.base-url", "http://0.0.0.0:4122"));

        assertEquals("http://localhost:4122", urls.baseUrl());
    }

    @Test
    void nonWildcardIpAddressBeatsWildcardHost() {
        BaseUrlProvider urls = new BaseUrlProvider(new MockEnvironment()
                .withProperty("server.address", "localhost")
                .withProperty("server.port", "4122")
                .withProperty("oss.ip-address", "172.20.10.10"));

        assertEquals("http://172.20.10.10:4122", urls.baseUrl());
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
