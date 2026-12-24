package org.lazy.oss.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** 自动探测本机 IPv4：返回合法主机/IP，或回退 localhost。 */
class NetworkUtilsTest {

    @Test
    void returnsValidHostOrLocalhostFallback() {
        String host = NetworkUtils.detectLanIpv4();
        assertFalse(host == null || host.isBlank());
        assertDoesNotThrow(() -> HostUtils.validateHost(host));
        assertFalse(host.startsWith("127."), "不应返回回环地址：" + host);
        assertFalse(host.startsWith("169.254."), "不应返回链路本地地址：" + host);
    }
}
