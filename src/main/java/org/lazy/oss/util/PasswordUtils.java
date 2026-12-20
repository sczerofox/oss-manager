package org.lazy.oss.util;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.KeySpec;
import java.util.HexFormat;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * 口令派生：PBKDF2-SHA256、10 万轮、32 字节摘要、16 字节盐（与 FMT 第 18 节一致）。
 * 明文口令只在内存里经过一次，不落盘、不进日志。
 */
public final class PasswordUtils {

    private static final int ITERATIONS = 100_000;
    private static final int KEY_LENGTH_BITS = 256;
    private static final int SALT_BYTES = 16;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordUtils() {
    }

    public static String newSaltHex() {
        return hex(randomBytes(SALT_BYTES));
    }

    public static String hashHex(String password, String saltHex) {
        try {
            KeySpec spec = new PBEKeySpec(password.toCharArray(), unhex(saltHex), ITERATIONS, KEY_LENGTH_BITS);
            byte[] hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return hex(hash);
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2 计算失败", e);
        }
    }

    public static boolean verify(String password, String saltHex, String expectedHashHex) {
        if (password == null || saltHex == null || expectedHashHex == null) {
            return false;
        }
        byte[] actual = unhex(hashHex(password, saltHex));
        byte[] expected = unhex(expectedHashHex);
        return MessageDigest.isEqual(actual, expected);
    }

    public static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    public static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    public static byte[] unhex(String hex) {
        return HexFormat.of().parseHex(hex);
    }
}
