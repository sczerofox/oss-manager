package org.lazy.oss.sdk;

public record LinkConsistencyItemInfo(
        String type,
        String location,
        String description,
        String storedUrl,
        String storedPrefix,
        String expectedUrl,
        boolean consistent) {
}
