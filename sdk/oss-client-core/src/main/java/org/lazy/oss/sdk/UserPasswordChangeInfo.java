package org.lazy.oss.sdk;

public record UserPasswordChangeInfo(
        String username,
        boolean passwordChanged,
        boolean dataDeleted,
        String message) {
}
