package org.lazy.oss.sdk;

public record UserCheckInfo(
        boolean normal,
        String username,
        String message,
        boolean passwordChanged) {
}
