package org.lazy.oss.sdk;

import java.util.List;

/** Paged result returned by list APIs. */
public record OssPage<T>(
        List<T> records,
        long total,
        int page,
        int size,
        int totalPages,
        String sort,
        String search) {
}
