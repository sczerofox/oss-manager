package org.lazy.oss.sdk;

public record ServerConfigInfo(boolean enabled, String host, int port, boolean restartRequired) {
}
