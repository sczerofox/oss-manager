package org.lazy.oss.sdk;

import java.util.List;

public record FileBatchDeleteInfo(
        int total,
        int deletedCount,
        int failedCount,
        List<FileDeleteInfo> deleted,
        List<Failure> failed) {
    public record Failure(String identifier, String code, String message) {
    }
}
