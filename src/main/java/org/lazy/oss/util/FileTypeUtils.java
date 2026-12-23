package org.lazy.oss.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** 按扩展名给出一个粗略的文件类型，写进 file.json 的 file_type；也支持按文件头推断扩展名。 */
public final class FileTypeUtils {

    private FileTypeUtils() {
    }

    public static String extensionOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot).toLowerCase(Locale.ROOT);
    }

    /** 预览用的 MIME；null 表示不支持预览。 */
    public static String mimeTypeOf(String fileName) {
        return switch (extensionOf(fileName)) {
            case ".png" -> "image/png";
            case ".jpg", ".jpeg" -> "image/jpeg";
            case ".gif" -> "image/gif";
            case ".bmp" -> "image/bmp";
            case ".webp" -> "image/webp";
            case ".svg" -> "image/svg+xml";
            case ".txt", ".md", ".log", ".properties", ".yml", ".yaml" -> "text/plain";
            case ".json" -> "application/json";
            case ".xml" -> "application/xml";
            case ".html", ".htm" -> "text/html";
            case ".css" -> "text/css";
            case ".js" -> "text/javascript";
            case ".pdf" -> "application/pdf";
            case ".mp4", ".m4v" -> "video/mp4";
            case ".webm" -> "video/webm";
            case ".mov" -> "video/quicktime";
            case ".mkv" -> "video/x-matroska";
            case ".avi" -> "video/x-msvideo";
            case ".ogv" -> "video/ogg";
            case ".3gp" -> "video/3gpp";
            case ".flv" -> "video/x-flv";
            case ".wmv" -> "video/x-ms-wmv";
            case ".mp3" -> "audio/mpeg";
            case ".wav" -> "audio/wav";
            case ".flac" -> "audio/flac";
            case ".aac" -> "audio/aac";
            case ".m4a", ".m4b" -> "audio/mp4";
            case ".ogg", ".oga", ".opus" -> "audio/ogg";
            case ".weba" -> "audio/webm";
            case ".wma" -> "audio/x-ms-wma";
            case ".ape" -> "audio/x-ape";
            case ".aiff", ".aif" -> "audio/aiff";
            case ".mid", ".midi" -> "audio/midi";
            case ".amr" -> "audio/amr";
            default -> null;
        };
    }

    /**
     * 按文件头魔数推断扩展名（小写、带点，如 .jpg）；无法识别时返回空字符串。
     * 只读取文件前 16 字节，适合大文件。
     */
    public static String sniffExtension(Path file) {
        if (file == null) {
            return "";
        }
        byte[] head = new byte[16];
        int read;
        try (InputStream input = Files.newInputStream(file)) {
            read = input.readNBytes(head, 0, head.length);
        } catch (IOException e) {
            return "";
        }
        if (read >= 3 && u8(head[0]) == 0xFF && u8(head[1]) == 0xD8 && u8(head[2]) == 0xFF) {
            return ".jpg";
        }
        if (read >= 8 && u8(head[0]) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G'
                && u8(head[4]) == 0x0D && u8(head[5]) == 0x0A && u8(head[6]) == 0x1A && u8(head[7]) == 0x0A) {
            return ".png";
        }
        if (read >= 6 && matches(head, 0, "GIF87a") || read >= 6 && matches(head, 0, "GIF89a")) {
            return ".gif";
        }
        if (read >= 2 && head[0] == 'B' && head[1] == 'M') {
            return ".bmp";
        }
        if (read >= 12 && matches(head, 0, "RIFF") && matches(head, 8, "WEBP")) {
            return ".webp";
        }
        if (read >= 12 && matches(head, 0, "RIFF") && matches(head, 8, "WAVE")) {
            return ".wav";
        }
        if (read >= 5 && matches(head, 0, "%PDF-")) {
            return ".pdf";
        }
        if (read >= 4 && head[0] == 'P' && head[1] == 'K' && u8(head[2]) == 0x03 && u8(head[3]) == 0x04) {
            return ".zip";
        }
        if (read >= 2 && u8(head[0]) == 0x1F && u8(head[1]) == 0x8B) {
            return ".gz";
        }
        if (read >= 4 && matches(head, 0, "Rar!")) {
            return ".rar";
        }
        if (read >= 6 && u8(head[0]) == 0x37 && u8(head[1]) == 0x7A && u8(head[2]) == 0xBC
                && u8(head[3]) == 0xAF && head[4] == 0x27 && u8(head[5]) == 0x1C) {
            return ".7z";
        }
        if (read >= 12 && matches(head, 4, "ftyp")) {
            return ".mp4";
        }
        if (read >= 3 && matches(head, 0, "ID3")
                || read >= 2 && u8(head[0]) == 0xFF && (u8(head[1]) & 0xE0) == 0xE0) {
            return ".mp3";
        }
        if (read >= 4 && matches(head, 0, "OggS")) {
            return ".ogg";
        }
        if (read >= 4 && matches(head, 0, "fLaC")) {
            return ".flac";
        }
        return "";
    }

    private static int u8(byte value) {
        return value & 0xFF;
    }

    private static boolean matches(byte[] data, int offset, String ascii) {
        if (data.length < offset + ascii.length()) {
            return false;
        }
        for (int i = 0; i < ascii.length(); i++) {
            if (data[offset + i] != (byte) ascii.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    public static String fileTypeOf(String fileName) {
        return switch (extensionOf(fileName)) {
            case ".png", ".jpg", ".jpeg", ".gif", ".bmp", ".webp", ".svg", ".ico" -> "image";
            case ".txt", ".md", ".log", ".json", ".xml", ".yml", ".yaml", ".properties",
                 ".java", ".js", ".ts", ".css", ".html", ".sql", ".bat", ".cmd", ".sh" -> "text";
            case ".mp4", ".avi", ".mkv", ".mov", ".wmv", ".flv", ".webm",
                 ".m4v", ".3gp", ".ogv" -> "video";
            case ".mp3", ".wav", ".flac", ".aac", ".ogg", ".m4a", ".m4b",
                 ".oga", ".opus", ".weba", ".wma", ".ape", ".aiff", ".aif",
                 ".mid", ".midi", ".amr" -> "audio";
            case ".zip", ".rar", ".7z", ".tar", ".gz", ".bz2", ".xz" -> "archive";
            case ".pdf" -> "pdf";
            case ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx" -> "office";
            default -> "file";
        };
    }
}
