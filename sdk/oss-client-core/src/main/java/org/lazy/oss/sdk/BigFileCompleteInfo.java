package org.lazy.oss.sdk;

public record BigFileCompleteInfo(FileInfo file, int chunks, long size, String message) {
}
