package org.lazy.oss.util;

import org.junit.jupiter.api.Test;
import org.lazy.oss.exception.BizException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 监听地址与 URL host 格式化。 */
class HostUtilsTest {

    @Test
    void acceptsLocalhostIpv4Ipv6AndHostNames() {
        assertEquals("localhost", HostUtils.validateHost("  localhost  "));
        assertEquals("0.0.0.0", HostUtils.validateHost("0.0.0.0"));
        assertEquals("127.0.0.1", HostUtils.validateHost("127.0.0.1"));
        assertEquals("192.168.1.20", HostUtils.validateHost("192.168.1.20"));
        assertEquals("my-host.local", HostUtils.validateHost("my-host.local"));
        assertEquals("::1", HostUtils.validateHost("[::1]"));
        assertEquals("::", HostUtils.validateHost("::"));
        assertEquals("[::1]", HostUtils.urlHost("::1"));
        assertEquals("[::1]", HostUtils.urlHost("[::1]"));
        assertEquals("localhost", HostUtils.urlHost("localhost"));
    }

    @Test
    void rejectsInvalidAddresses() {
        for (String invalid : new String[]{
                "", "  ", "localhost:4122", "http://localhost", "bad host",
                "../config", "bad_host", "-bad", "bad-", "a..b", "999.999.999.999",
                "1:2", "localhost.", "::1%lo", "[localhost]"}) {
            assertThrows(BizException.class, () -> HostUtils.validateHost(invalid), invalid);
        }
    }
}
