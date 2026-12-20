package org.lazy.oss.sdk;

import java.util.List;

public record BucketInfo(String name, boolean current, String path, List<ProjectInfo> projects) {
}
