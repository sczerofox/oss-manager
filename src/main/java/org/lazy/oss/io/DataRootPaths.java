package org.lazy.oss.io;

import org.lazy.oss.config.OssProperties;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;

/**
 * 数据根内所有路径的唯一来源（FMT 第 19～21 节：禁止用用户输入直接拼路径）。
 *
 * <pre>
 * &lt;root&gt;/
 * ├── config/  config.json, server.json
 * ├── data/    user.json, file.json, share.json, trash.json, big-file.json
 * ├── log/
 * ├── repository/&lt;bucket&gt;/&lt;project&gt;/
 * ├── temp/
 * └── trash/
 * </pre>
 */
@Component
public class DataRootPaths {

    public static final List<String> DIRECTORIES =
            List.of("config", "data", "log", "repository", "temp", "trash");

    private final Path root;

    public DataRootPaths(OssProperties properties) {
        this.root = properties.root().toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    public Path configDir() {
        return root.resolve("config");
    }

    public Path dataDir() {
        return root.resolve("data");
    }

    public Path logDir() {
        return root.resolve("log");
    }

    public Path repositoryDir() {
        return root.resolve("repository");
    }

    public Path tempDir() {
        return root.resolve("temp");
    }

    /** temp/ 根目录下的直接子文件（只允许单层文件名，禁止路径穿越）。 */
    public Path tempFile(String fileName) {
        Path dir = tempDir().toAbsolutePath().normalize();
        Path file = dir.resolve(fileName).normalize();
        if (file.getParent() == null || !file.getParent().equals(dir)) {
            throw new SecurityException("路径越界：" + file);
        }
        return file;
    }

    /** 大文件分片临时目录：temp/big-file/。 */
    public Path bigFileDir() {
        return tempDir().resolve("big-file");
    }

    public Path bigFileSessionDir(String uploadId) {
        Path dir = bigFileDir().resolve(uploadId).normalize();
        if (!dir.startsWith(bigFileDir())) {
            throw new SecurityException("路径越界：" + dir);
        }
        return dir;
    }

    /** 单个上传会话的状态文件：temp/big-file/&lt;upload_id&gt;/session.json。 */
    public Path bigFileSessionFile(String uploadId) {
        return bigFileSessionDir(uploadId).resolve("session.json");
    }

    public Path trashDir() {
        return root.resolve("trash");
    }

    public Path configFile() {
        return configDir().resolve("config.json");
    }

    public Path serverFile() {
        return configDir().resolve("server.json");
    }

    public Path userFile() {
        return dataDir().resolve("user.json");
    }

    public Path fileIndexFile() {
        return dataDir().resolve("file.json");
    }

    public Path shareIndexFile() {
        return dataDir().resolve("share.json");
    }

    public Path trashIndexFile() {
        return dataDir().resolve("trash.json");
    }

    /** 已完成的大文件索引：data/big-file.json（与 file.json 分离）。 */
    public Path bigFileIndexFile() {
        return dataDir().resolve("big-file.json");
    }

    /** 桶级条目索引：trash/.original。 */
    public Path trashOriginalFile() {
        return trashDir().resolve(".original");
    }

    /** 项目级条目的落点：trash/.projects/。 */
    public Path trashProjectsDir() {
        return trashDir().resolve(".projects");
    }

    public Path trashBucketDir(String trashedName) {
        Path dir = trashDir().resolve(trashedName).normalize();
        if (!dir.startsWith(trashDir())) {
            throw new SecurityException("路径越界：" + dir);
        }
        return dir;
    }

    public Path trashProjectDir(String trashedName) {
        Path dir = trashProjectsDir().resolve(trashedName).normalize();
        if (!dir.startsWith(trashDir())) {
            throw new SecurityException("路径越界：" + dir);
        }
        return dir;
    }

    public Path bucketDir(String bucket) {
        return requireInsideRepository(repositoryDir().resolve(bucket).normalize());
    }

    public Path projectDir(String bucket, String project) {
        return requireInsideRepository(repositoryDir().resolve(bucket).resolve(project).normalize());
    }

    /** 文件在 repository/ 下的最终落点。 */
    public Path file(String bucket, String project, String fileName) {
        return requireInsideRepository(projectDir(bucket, project).resolve(fileName).normalize());
    }

    /** 文件级回收站目录：trash/.files/<bucket>/<project>/。 */
    public Path trashFileDir(String bucket, String project) {
        Path dir = trashDir().resolve(".files").resolve(bucket).resolve(project).normalize();
        if (!dir.startsWith(trashDir())) {
            throw new SecurityException("路径越界：" + dir);
        }
        return dir;
    }

    /**
     * 文件级回收站里的落点：trash/.files/&lt;bucket&gt;/&lt;project&gt;/&lt;fileId&gt;/&lt;fileName&gt;。
     * 带上 fileId 是为了让「删除 → 同名重新上传 → 再删除」不会撞到上一次的回收站文件。
     */
    public Path trashFile(String bucket, String project, String fileId, String fileName) {
        Path file = trashFileDir(bucket, project).resolve(fileId).resolve(fileName).normalize();
        if (!file.startsWith(trashDir())) {
            throw new SecurityException("路径越界：" + file);
        }
        return file;
    }

    private Path requireInsideRepository(Path dir) {
        if (!dir.startsWith(repositoryDir())) {
            throw new SecurityException("路径越界：" + dir);
        }
        return dir;
    }
}
