package org.lazy.oss.util;

import org.junit.jupiter.api.Test;
import org.lazy.oss.exception.BizException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** base_url 写法规范化：完整 URL、裸主机、裸主机端口与非法值。 */
class BaseUrlUtilsTest {

    @Test
    void normalizesSupportedForms() {
        assertEquals("", BaseUrlUtils.normalize(null, 4122));
        assertEquals("", BaseUrlUtils.normalize("   ", 4122));
        assertEquals("http://172.20.10.10:4122", BaseUrlUtils.normalize("172.20.10.10", 4122));
        assertEquals("http://172.20.10.10:9000", BaseUrlUtils.normalize("172.20.10.10:9000", 4122));
        assertEquals("http://172.20.10.10:4122", BaseUrlUtils.normalize(" http://172.20.10.10:4122/ ", 9999));
        assertEquals("https://files.example.com", BaseUrlUtils.normalize("HTTPS://files.example.com/", 4122));
        assertEquals("https://files.example.com/oss", BaseUrlUtils.normalize("https://files.example.com/oss//", 4122));
        assertEquals("http://[::1]:4122", BaseUrlUtils.normalize("[::1]", 4122));
    }

    @Test
    void rejectsInvalidValues() {
        String[] invalid = {
                "ftp://172.20.10.10",
                "http://user:pass@172.20.10.10:4122",
                "http://172.20.10.10:4122/path?x=1",
                "http://172.20.10.10:4122/#frag",
                "172.20.10.10/demo",
                "http://bad host:4122",
                "http://172.20.10.10:70000",
                "http://",
                "172.20.10.10:abc"
        };
        for (String raw : invalid) {
            BizException error = assertThrows(BizException.class, () -> BaseUrlUtils.normalize(raw, 4122), raw);
            assertTrue(error.getMessage().contains("base_url"), raw);
            assertEquals("OSS-001", error.code().code(), raw);
        }
    }
}
