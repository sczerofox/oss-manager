package org.lazy.oss.util;

import org.lazy.oss.exception.BizException;
import org.lazy.oss.common.error.ErrorCode;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 名称校验（FMT 开发文档第 25、26 节）：Bucket 名与 Project 名共用同一套规则。
 * 名称会被直接当目录名使用，所以这里同时承担路径穿越的防线。
 */
public final class NameUtils {

    private static final int MAX_BYTES = 255;
    private static final Set<Integer> INVISIBLE = invisibleSet();
    private static final Set<String> RESERVED = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    private NameUtils() {
    }

    /** 只折叠 ASCII 大写字母，中文等非 ASCII 名称不受影响（FMT 第 28 节）。 */
    public static String foldAsciiLower(String input) {
        if (input == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            builder.append(ch >= 'A' && ch <= 'Z' ? (char) (ch + 32) : ch);
        }
        return builder.toString();
    }

    public static void validateBucket(String name) {
        validate(name, ErrorCode.BUCKET_NAME_INVALID, "Bucket 名称");
    }

    public static void validateProject(String name) {
        validate(name, ErrorCode.PROJECT_NAME_INVALID, "Project 名称");
    }

    /** 用户名规则：ASCII 字母/数字/下划线/点/连字符，最多 32 字节，不能是 . 或 ..。 */
    public static void validateUsername(String name) {
        if (name == null || name.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "用户名不能为空");
        }
        if (".".equals(name) || "..".equals(name)) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "用户名不能是 . 或 ..");
        }
        if (name.getBytes(StandardCharsets.UTF_8).length > 32) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "用户名不能超过 32 字节");
        }
        if (!name.matches("[A-Za-z0-9_.-]+")) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "用户名只能包含英文字母、数字、下划线、点和连字符");
        }
    }

    /** 文件名校验（FMT 第 25 节）：按原因返回 FMT-100～106 对应的错误码。 */
    public static void validateFileName(String name) {
        if (name == null || name.isBlank()) {
            throw new BizException(ErrorCode.FILE_NAME_EMPTY, "文件名不能为空");
        }
        if (name.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new BizException(ErrorCode.FILE_NAME_TOO_LONG,
                    "文件名过长（超过 " + MAX_BYTES + " 字节）");
        }
        if (".".equals(name) || "..".equals(name) || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) {
            throw new BizException(ErrorCode.FILE_NAME_SEPARATOR, "文件名不能包含路径分隔符");
        }
        for (int i = 0; i < name.length(); ) {
            int cp = name.codePointAt(i);
            if (cp < 0x20 || cp == 0x7F) {
                throw new BizException(ErrorCode.FILE_NAME_INVALID, "文件名包含控制字符");
            }
            if ("<>:\"|?*".indexOf(cp) >= 0) {
                throw new BizException(ErrorCode.FILE_NAME_INVALID,
                        "文件名包含非法字符：" + new String(Character.toChars(cp)));
            }
            i += Character.charCount(cp);
        }
        Set<String> invisible = invisibleCharacters(name);
        if (!invisible.isEmpty()) {
            throw new BizException(ErrorCode.FILE_NAME_INVALID,
                    "文件名里有不可见字符（" + String.join("、", invisible) + "），请把名字重敲一遍");
        }
        if (isWindowsReserved(name)) {
            throw new BizException(ErrorCode.FILE_NAME_RESERVED, "文件名是 Windows 保留设备名");
        }
        if (looksLikeFileId(name) || looksLikeBigFileId(name)) {
            throw new BizException(ErrorCode.FILE_NAME_LIKE_ID,
                    "文件名与文件标识同形（oss-file-YYYYMMDD-N / oss-big-file-YYYYMMDD-N），会与 file_id 混淆");
        }
        if (name.endsWith(".") || name.endsWith(" ")) {
            throw new BizException(ErrorCode.FILE_NAME_INVALID, "文件名不能以点或空格结尾");
        }
    }

    /** 是否与普通文件标识同形：oss-file-YYYYMMDD-N。 */
    public static boolean looksLikeFileId(String name) {
        return name != null && name.matches("(?i)^oss-file-\\d{8}-\\d+$");
    }

    /** 是否与大文件标识同形：oss-big-file-YYYYMMDD-N。 */
    public static boolean looksLikeBigFileId(String name) {
        return name != null && name.matches("(?i)^oss-big-file-\\d{8}-\\d+$");
    }

    public static boolean isWindowsReserved(String name) {
        int dot = name.indexOf('.');
        String base = (dot >= 0 ? name.substring(0, dot) : name).toUpperCase(Locale.ROOT).trim();
        return RESERVED.contains(base);
    }

    private static void validate(String name, ErrorCode errorCode, String label) {
        if (name == null || name.isBlank()) {
            throw new BizException(errorCode, label + "不能为空");
        }
        if (name.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new BizException(errorCode, label + "过长（超过 " + MAX_BYTES + " 字节）");
        }
        if (".".equals(name) || "..".equals(name)) {
            throw new BizException(errorCode, label + "不能是 . 或 ..");
        }
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) {
            throw new BizException(errorCode, label + "不能包含路径分隔符");
        }
        for (int i = 0; i < name.length(); ) {
            int cp = name.codePointAt(i);
            if (cp < 0x20 || cp == 0x7F) {
                throw new BizException(errorCode, label + "包含控制字符");
            }
            if ("<>:\"|?*".indexOf(cp) >= 0) {
                throw new BizException(errorCode, label + "包含非法字符：" + new String(Character.toChars(cp)));
            }
            i += Character.charCount(cp);
        }

        Set<String> invisible = invisibleCharacters(name);
        if (!invisible.isEmpty()) {
            throw new BizException(errorCode,
                    label + "里有不可见字符（" + String.join("、", invisible) + "），请把名字重敲一遍");
        }
        if (name.endsWith(".") || name.endsWith(" ")) {
            throw new BizException(errorCode, label + "不能以点或空格结尾");
        }
        if (isWindowsReserved(name)) {
            throw new BizException(errorCode, label + "是 Windows 保留设备名");
        }
    }

    /** 按出现顺序去重返回不可见格式字符的码位名，例如 ["U+202A", "U+202C"]。 */
    public static Set<String> invisibleCharacters(String text) {
        Set<String> found = new LinkedHashSet<>();
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (INVISIBLE.contains(cp)) {
                found.add(String.format("U+%04X", cp));
            }
            i += Character.charCount(cp);
        }
        return found;
    }

    private static Set<Integer> invisibleSet() {
        Set<Integer> set = new LinkedHashSet<>();
        int[] singles = {0x00A0, 0x00AD, 0xFEFF};
        for (int cp : singles) {
            set.add(cp);
        }
        addRange(set, 0x200B, 0x200F);
        addRange(set, 0x202A, 0x202E);
        addRange(set, 0x2060, 0x2064);
        addRange(set, 0x2066, 0x2069);
        return set;
    }

    private static void addRange(Set<Integer> set, int from, int to) {
        for (int cp = from; cp <= to; cp++) {
            set.add(cp);
        }
    }
}
