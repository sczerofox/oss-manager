package org.lazy.oss.io;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * 只读扫描 repository/：Bucket 与 Project 都没有独立 ID，磁盘目录就是它们。
 * 名称比较不区分大小写，但返回值是磁盘上的实际拼写（FMT 的 canonical_name 口径）。
 */
@Component
public class RepositoryScanner {

    private final DataRootPaths paths;

    public RepositoryScanner(DataRootPaths paths) {
        this.paths = paths;
    }

    public List<String> buckets() {
        return children(paths.repositoryDir());
    }

    public List<String> projects(String bucket) {
        return children(paths.bucketDir(bucket));
    }

    public boolean bucketExists(String bucket) {
        return bucket != null && !bucket.isBlank() && Files.isDirectory(paths.bucketDir(bucket));
    }

    public boolean projectExists(String bucket, String project) {
        return bucketExists(bucket) && project != null && !project.isBlank()
                && Files.isDirectory(paths.projectDir(bucket, project));
    }

    public Optional<String> canonicalBucket(String name) {
        return canonical(paths.repositoryDir(), name);
    }

    public Optional<String> canonicalProject(String bucket, String name) {
        return canonical(paths.bucketDir(bucket), name);
    }

    private Optional<String> canonical(Path parent, String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return children(parent).stream()
                .filter(child -> child.equalsIgnoreCase(name))
                .findFirst();
    }

    private List<String> children(Path dir) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.filter(Files::isDirectory)
                    .map(path -> path.getFileName().toString())
                    .sorted(Comparator.comparing(String::toLowerCase))
                    .toList();
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "读取目录失败：" + dir + "，" + e.getMessage());
        }
    }
}
