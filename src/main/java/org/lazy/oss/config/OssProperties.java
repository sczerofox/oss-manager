package org.lazy.oss.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

/** 应用配置。数据根由 {@code --oss.root} 或 {@code OSS_ROOT} 指定。 */
@ConfigurationProperties(prefix = "oss")
public record OssProperties(Path root) {

    public OssProperties {
        root = (root == null) ? Path.of(".") : root;
    }
}
