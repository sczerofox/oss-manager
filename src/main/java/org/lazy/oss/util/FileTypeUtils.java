package org.lazy.oss.util;

import java.util.Locale;

/** 按扩展名给出一个粗略的文件类型，写进 file.json 的 file_type。 */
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
