package org.lazy.oss.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * IPC 命名管道配置。
 *
 * <p>默认管道 {@code \\.\pipe\oss-manager.control}；{@code oss.ipc.pipe} 属性优先，
 * 未配置时读取环境变量 {@code OSS_PIPE}。IPC 仅供本机 CLI 使用。</p>
 */
@ConfigurationProperties(prefix = "oss.ipc")
public record IpcProperties(Boolean enabled, String pipe, Integer maxFrameBytes) {

    public static final String DEFAULT_PIPE = "\\\\.\\pipe\\oss-manager.control";
    public static final int DEFAULT_MAX_FRAME_BYTES = 64 * 1024 * 1024;
    public static final String PIPE_ENV = "OSS_PIPE";

    public IpcProperties {
        enabled = enabled == null ? Boolean.TRUE : enabled;
        if (pipe == null || pipe.isBlank()) {
            String env = System.getenv(PIPE_ENV);
            pipe = (env == null || env.isBlank()) ? DEFAULT_PIPE : env.trim();
        } else {
            pipe = pipe.trim();
        }
        if (!pipe.startsWith("\\\\.\\pipe\\") || pipe.length() <= "\\\\.\\pipe\\".length()) {
            throw new IllegalArgumentException(
                    "oss.ipc.pipe 必须以 \\\\.\\pipe\\ 开头：" + pipe);
        }
        maxFrameBytes = (maxFrameBytes == null || maxFrameBytes <= 0)
                ? DEFAULT_MAX_FRAME_BYTES : maxFrameBytes;
    }

    public boolean isEnabled() {
        return Boolean.TRUE.equals(enabled);
    }
}
