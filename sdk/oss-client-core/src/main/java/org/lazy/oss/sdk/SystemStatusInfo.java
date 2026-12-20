package org.lazy.oss.sdk;

import java.util.Map;

public record SystemStatusInfo(
        String host,
        int port,
        String baseUrl,
        String root,
        boolean ready,
        Map<String, Boolean> directories,
        Map<String, FileState> files,
        ConfigInfo config,
        UserInfo user) {
    public record FileState(boolean exists, Long size, String modifiedAt) {
    }
}
