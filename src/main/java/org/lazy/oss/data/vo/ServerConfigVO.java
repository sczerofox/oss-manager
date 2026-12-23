package org.lazy.oss.data.vo;

/** 监听配置及其是否与当前进程启动时不同（需要重启才能生效）。 */
public record ServerConfigVO(boolean enabled, String host, int port, boolean restartRequired) {
}
