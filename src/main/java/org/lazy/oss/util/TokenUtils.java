package org.lazy.oss.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** 令牌比较等安全辅助。 */
public final class TokenUtils {

    private TokenUtils() {
    }

    /** 定长比较，避免按字符提前返回带来的时序差异。 */
    public static boolean matches(String stored, String presented) {
        if (stored == null || presented == null) {
            return false;
        }
        return MessageDigest.isEqual(
                stored.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }
}
