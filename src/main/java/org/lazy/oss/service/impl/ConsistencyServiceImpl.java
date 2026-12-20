package org.lazy.oss.service.impl;

import org.lazy.oss.common.log.Log;
import org.lazy.oss.data.vo.ConsistencyIssueVO;
import org.lazy.oss.data.vo.ConsistencyReportVO;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.entity.FileRecord;
import org.lazy.oss.entity.ShareRecord;
import org.lazy.oss.entity.TrashRecord;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.repository.FileCatalog;
import org.lazy.oss.io.repository.ShareRepository;
import org.lazy.oss.io.repository.TrashRepository;
import org.lazy.oss.service.ConfigService;
import org.lazy.oss.service.ConsistencyService;
import org.lazy.oss.util.NameUtils;
import org.lazy.oss.util.TimeUtils;
import org.slf4j.Logger;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 数据一致性检查：只读比对文件元数据、磁盘文件、桶/项目、回收站和分享快照。
 *
 * <p>发现异常只报告，不删除文件、不覆盖或重建元数据（FMT 第 62～64 节）。</p>
 */
@Service
public class ConsistencyServiceImpl implements ConsistencyService {

    private static final Logger log = Log.get(ConsistencyServiceImpl.class);
    private static final int BUFFER_SIZE = 64 * 1024;

    private final DataRootPaths paths;
    private final FileCatalog fileCatalog;
    private final TrashRepository trashRepository;
    private final ShareRepository shareRepository;
    private final ConfigService configService;

    public ConsistencyServiceImpl(DataRootPaths paths, FileCatalog fileCatalog,
                                  TrashRepository trashRepository, ShareRepository shareRepository,
                                  ConfigService configService) {
        this.paths = paths;
        this.fileCatalog = fileCatalog;
        this.trashRepository = trashRepository;
        this.shareRepository = shareRepository;
        this.configService = configService;
    }

    @Override
    public ConsistencyReportVO check() {
        List<FileRecord> normal = fileCatalog.normal();
        List<FileRecord> big = fileCatalog.big();
        List<TrashRecord> trash = trashRepository.load().trash();
        List<ShareRecord> shares = shareRepository.load().shares();
        ConfigEntity config = configService.get();

        List<Issue> issues = new ArrayList<>();
        Map<String, Path> repositoryFiles = indexFiles(paths.repositoryDir(), "file", "repository", issues);
        Set<String> activeRepositoryKeys = new LinkedHashSet<>();
        Map<String, FileRecord> recordsById = new LinkedHashMap<>();

        checkRecords(normal, repositoryFiles, activeRepositoryKeys, recordsById, trash, issues);
        checkRecords(big, repositoryFiles, activeRepositoryKeys, recordsById, trash, issues);
        checkOrphanRepositoryFiles(repositoryFiles, activeRepositoryKeys, issues);
        checkCurrentContext(config, issues);

        Set<String> expectedTrashFiles = new LinkedHashSet<>();
        List<Path> expectedTrashRoots = new ArrayList<>();
        checkTrashEntries(trash, recordsById, expectedTrashFiles, expectedTrashRoots, issues);
        checkOrphanTrashFiles(expectedTrashFiles, expectedTrashRoots, issues);
        checkShares(shares, recordsById, issues);

        Map<String, Integer> issueCounts = new LinkedHashMap<>();
        for (Issue issue : issues) {
            issueCounts.merge(issue.category, 1, Integer::sum);
        }
        if (issues.isEmpty()) {
            log.info("数据一致性检查通过");
        } else {
            log.error("数据一致性检查发现 {} 个异常，分类：{}", issues.size(), issueCounts);
        }
        return new ConsistencyReportVO(TimeUtils.nowIso(), issues.isEmpty(), issues.size(),
                issueCounts, normal.size(), big.size(), repositoryFiles.size(), trash.size(),
                shares.size(), issues.stream().map(Issue::toVO).toList());
    }

    private void checkRecords(List<FileRecord> records, Map<String, Path> repositoryFiles,
                              Set<String> activeRepositoryKeys, Map<String, FileRecord> recordsById,
                              List<TrashRecord> trash, List<Issue> issues) {
        for (FileRecord record : records) {
            if (record == null) {
                continue;
            }
            if (!isBlank(record.fileId())) {
                recordsById.putIfAbsent(fold(record.fileId()), record);
            }
            if (record.isTrash()) {
                checkTrashedRecord(record, trash, issues);
                continue;
            }

            Path expected;
            try {
                NameUtils.validateBucket(record.bucket());
                NameUtils.validateProject(record.project());
                NameUtils.validateFileName(record.fileName());
                expected = paths.file(record.bucket(), record.project(), record.fileName());
            } catch (RuntimeException e) {
                Issue issue = fileIssue("metadata_path_invalid", "file",
                        "文件元数据的路径无效：" + e.getMessage(), record);
                issues.add(issue);
                continue;
            }

            String key = key(expected);
            activeRepositoryKeys.add(key);
            Path actual = repositoryFiles.get(key);
            if (actual == null) {
                Issue issue = fileIssue("metadata_file_missing", "file",
                        "文件元数据存在，但磁盘文件缺失", record);
                issue.path = relative(expected);
                issues.add(issue);
                continue;
            }
            compareMetadataFile(record, actual, "file", issues);
        }
    }

    private void checkTrashedRecord(FileRecord record, List<TrashRecord> trash, List<Issue> issues) {
        String reason = record.trashReason() == null ? "" : record.trashReason();
        switch (reason) {
            case "file" -> {
                boolean found = trash.stream()
                        .filter(entry -> !entry.isDelete() && "file".equals(entry.type()))
                        .anyMatch(entry -> equalsIgnoreCase(entry.fileId(), record.fileId()));
                if (!found) {
                    issues.add(fileIssue("metadata_trash_entry_missing", "file",
                            "文件元数据标记为回收站文件，但 trash.json 中没有对应条目", record));
                }
            }
            case "bucket" -> checkTrashedByContainer(record, trash, true, issues);
            case "project" -> checkTrashedByContainer(record, trash, false, issues);
            default -> issues.add(fileIssue("metadata_trash_reason_invalid", "file",
                    "文件元数据标记为回收站，但 trash_reason 无效：" + reason, record));
        }
    }

    private void checkTrashedByContainer(FileRecord record, List<TrashRecord> trash,
                                         boolean bucketReason, List<Issue> issues) {
        List<TrashRecord> candidates = trash.stream()
                .filter(entry -> !entry.isDelete())
                .filter(entry -> bucketReason ? "bucket".equals(entry.type()) : "project".equals(entry.type()))
                .filter(entry -> equalsIgnoreCase(entry.name(), bucketReason ? record.bucket() : record.project()))
                .filter(entry -> bucketReason || equalsIgnoreCase(entry.bucket(), record.bucket()))
                .toList();
        if (candidates.isEmpty()) {
            issues.add(fileIssue("metadata_trash_entry_missing", "file",
                    "文件元数据标记为随" + (bucketReason ? "桶" : "项目") + "删除，但没有对应的回收站条目",
                    record));
            return;
        }

        try {
            NameUtils.validateProject(record.project());
            NameUtils.validateFileName(record.fileName());
        } catch (RuntimeException e) {
            issues.add(fileIssue("metadata_path_invalid", "file",
                    "回收站文件元数据的路径无效：" + e.getMessage(), record));
            return;
        }

        Path actual = null;
        for (TrashRecord entry : candidates) {
            try {
                if (isBlank(entry.trashedName())) {
                    continue;
                }
                Path candidate = bucketReason
                        ? paths.trashBucketDir(entry.trashedName())
                        .resolve(record.project()).resolve(record.fileName())
                        : paths.trashProjectDir(entry.trashedName()).resolve(record.fileName());
                if (Files.isRegularFile(candidate)) {
                    actual = candidate;
                    break;
                }
            } catch (RuntimeException ignored) {
                // 无效的回收站目录名不参与定位，继续尝试其他同名条目
            }
        }
        if (actual == null) {
            Issue issue = fileIssue("metadata_trash_file_missing", "file",
                    "文件元数据存在，但回收站中的磁盘文件缺失", record);
            issue.path = trashExpectedPath(record, bucketReason, candidates);
            issues.add(issue);
            return;
        }
        compareMetadataFile(record, actual, "file", issues);
    }

    private String trashExpectedPath(FileRecord record, boolean bucketReason, List<TrashRecord> candidates) {
        for (TrashRecord entry : candidates) {
            try {
                if (isBlank(entry.trashedName())) {
                    continue;
                }
                Path path = bucketReason
                        ? paths.trashBucketDir(entry.trashedName())
                        .resolve(record.project()).resolve(record.fileName())
                        : paths.trashProjectDir(entry.trashedName()).resolve(record.fileName());
                return relative(path);
            } catch (RuntimeException ignored) {
                // 尝试下一个候选
            }
        }
        return null;
    }

    private void compareMetadataFile(FileRecord record, Path actual, String category, List<Issue> issues) {
        FileFacts facts = inspect(actual);
        if (facts.error() != null) {
            Issue issue = fileIssue("file_unreadable", category,
                    "读取磁盘文件失败：" + facts.error(), record);
            issue.path = relative(actual);
            issues.add(issue);
            return;
        }
        if (facts.size() != record.size()) {
            Issue issue = fileIssue("file_size_mismatch", category, "文件大小不一致", record);
            issue.path = relative(actual);
            issue.expectedSize = record.size();
            issue.actualSize = facts.size();
            issues.add(issue);
        }
        if (!equalsIgnoreCase(record.md5(), facts.md5())) {
            Issue issue = fileIssue("file_md5_mismatch", category, "文件 MD5 不一致", record);
            issue.path = relative(actual);
            issue.expectedMd5 = record.md5();
            issue.actualMd5 = facts.md5();
            issues.add(issue);
        }
    }

    private void checkOrphanRepositoryFiles(Map<String, Path> repositoryFiles,
                                            Set<String> activeRepositoryKeys, List<Issue> issues) {
        for (Map.Entry<String, Path> entry : repositoryFiles.entrySet()) {
            if (activeRepositoryKeys.contains(entry.getKey())) {
                continue;
            }
            Path file = entry.getValue();
            Issue issue = new Issue("file_metadata_missing", "file",
                    "磁盘文件存在，但没有对应的文件元数据");
            issue.path = relative(file);
            Path relative = paths.repositoryDir().relativize(file);
            if (relative.getNameCount() >= 3) {
                issue.bucket = relative.getName(0).toString();
                issue.project = relative.getName(1).toString();
                issue.fileName = relative.getFileName().toString();
            }
            FileFacts facts = inspect(file);
            if (facts.error() == null) {
                issue.actualSize = facts.size();
                issue.actualMd5 = facts.md5();
            }
            issues.add(issue);
        }
    }

    private void checkCurrentContext(ConfigEntity config, List<Issue> issues) {
        if (isBlank(config.currentBucket())) {
            return;
        }
        Path bucketDir;
        try {
            NameUtils.validateBucket(config.currentBucket());
            bucketDir = paths.bucketDir(config.currentBucket());
        } catch (RuntimeException e) {
            Issue issue = new Issue("bucket_missing", "bucket", "当前 Bucket 不存在或名称无效");
            issue.bucket = config.currentBucket();
            issues.add(issue);
            return;
        }
        if (!Files.isDirectory(bucketDir)) {
            Issue issue = new Issue("bucket_missing", "bucket", "当前 Bucket 目录不存在");
            issue.bucket = config.currentBucket();
            issues.add(issue);
            return;
        }
        if (isBlank(config.currentProject())) {
            return;
        }
        try {
            NameUtils.validateProject(config.currentProject());
            if (!Files.isDirectory(paths.projectDir(config.currentBucket(), config.currentProject()))) {
                Issue issue = new Issue("project_missing", "project", "当前 Project 目录不存在");
                issue.bucket = config.currentBucket();
                issue.project = config.currentProject();
                issues.add(issue);
            }
        } catch (RuntimeException e) {
            Issue issue = new Issue("project_missing", "project", "当前 Project 不存在或名称无效");
            issue.bucket = config.currentBucket();
            issue.project = config.currentProject();
            issues.add(issue);
        }
    }

    private void checkTrashEntries(List<TrashRecord> trash, Map<String, FileRecord> recordsById,
                                   Set<String> expectedTrashFiles, List<Path> expectedTrashRoots,
                                   List<Issue> issues) {
        for (TrashRecord entry : trash) {
            if (entry == null || entry.isDelete()) {
                continue;
            }
            String type = entry.type() == null ? "" : entry.type();
            switch (type) {
                case "bucket" -> checkTrashContainer(entry, true, expectedTrashRoots, issues);
                case "project" -> checkTrashContainer(entry, false, expectedTrashRoots, issues);
                case "file" -> checkTrashFileEntry(entry, recordsById, expectedTrashFiles, issues);
                default -> issues.add(trashIssue("trash_entry_invalid", entry,
                        "回收站条目的 type 无效：" + type));
            }
        }
    }

    private void checkTrashContainer(TrashRecord entry, boolean bucket, List<Path> expectedTrashRoots,
                                     List<Issue> issues) {
        if (isBlank(entry.trashedName())) {
            issues.add(trashIssue("trash_entry_invalid", entry,
                    "回收站" + (bucket ? "桶" : "项目") + "条目缺少 trashed_name"));
            return;
        }
        Path root;
        try {
            root = bucket ? paths.trashBucketDir(entry.trashedName())
                    : paths.trashProjectDir(entry.trashedName());
        } catch (RuntimeException e) {
            issues.add(trashIssue("trash_entry_invalid", entry,
                    "回收站目录名无效：" + e.getMessage()));
            return;
        }
        if (!Files.isDirectory(root)) {
            Issue issue = trashIssue("trash_entry_data_missing", entry,
                    "回收站" + (bucket ? "桶" : "项目") + "目录缺失");
            issue.path = relative(root);
            issues.add(issue);
            return;
        }
        expectedTrashRoots.add(root);
    }

    private void checkTrashFileEntry(TrashRecord entry, Map<String, FileRecord> recordsById,
                                     Set<String> expectedTrashFiles, List<Issue> issues) {
        Path file;
        try {
            NameUtils.validateBucket(entry.bucket());
            NameUtils.validateProject(entry.project());
            NameUtils.validateFileName(entry.name());
            if (isBlank(entry.fileId())) {
                throw new IllegalArgumentException("file_id 为空");
            }
            file = paths.trashFile(entry.bucket(), entry.project(), entry.fileId(), entry.name());
        } catch (RuntimeException e) {
            issues.add(trashIssue("trash_entry_invalid", entry,
                    "回收站文件条目的路径无效：" + e.getMessage()));
            return;
        }

        expectedTrashFiles.add(key(file));
        if (!Files.isRegularFile(file)) {
            Issue issue = trashIssue("trash_entry_data_missing", entry,
                    "回收站文件条目存在，但磁盘文件缺失");
            issue.path = relative(file);
            issues.add(issue);
        } else {
            FileFacts facts = inspect(file);
            if (facts.error() != null) {
                Issue issue = trashIssue("file_unreadable", entry,
                        "读取回收站文件失败：" + facts.error());
                issue.path = relative(file);
                issues.add(issue);
            } else {
                if (facts.size() != entry.size()) {
                    Issue issue = trashIssue("trash_size_mismatch", entry,
                            "回收站文件大小与条目记录不一致");
                    issue.path = relative(file);
                    issue.expectedSize = entry.size();
                    issue.actualSize = facts.size();
                    issues.add(issue);
                }
                if (!equalsIgnoreCase(entry.md5(), facts.md5())) {
                    Issue issue = trashIssue("trash_md5_mismatch", entry,
                            "回收站文件 MD5 与条目记录不一致");
                    issue.path = relative(file);
                    issue.expectedMd5 = entry.md5();
                    issue.actualMd5 = facts.md5();
                    issues.add(issue);
                }
            }
        }

        FileRecord record = recordsById.get(fold(entry.fileId()));
        if (record == null || !record.isTrash() || !"file".equals(record.trashReason())) {
            Issue issue = trashIssue("trash_entry_file_record_missing", entry,
                    "回收站文件条目存在，但没有对应的已删除文件元数据");
            issue.fileId = entry.fileId();
            issues.add(issue);
        }
    }

    private void checkOrphanTrashFiles(Set<String> expectedTrashFiles, List<Path> expectedTrashRoots,
                                       List<Issue> issues) {
        List<Path> trashFiles = listFiles(paths.trashDir(), "trash", "trash", issues);
        Path original = paths.trashOriginalFile();
        for (Path file : trashFiles) {
            if (key(file).equals(key(original)) || expectedTrashFiles.contains(key(file))) {
                continue;
            }
            boolean underExpectedRoot = false;
            for (Path root : expectedTrashRoots) {
                if (file.startsWith(root)) {
                    underExpectedRoot = true;
                    break;
                }
            }
            if (underExpectedRoot) {
                continue;
            }
            Issue issue = new Issue("orphan_trash_file", "trash",
                    "回收站里有磁盘文件，但没有对应的回收站条目");
            issue.path = relative(file);
            FileFacts facts = inspect(file);
            if (facts.error() == null) {
                issue.actualSize = facts.size();
                issue.actualMd5 = facts.md5();
            }
            issues.add(issue);
        }
    }

    private void checkShares(List<ShareRecord> shares, Map<String, FileRecord> recordsById,
                             List<Issue> issues) {
        for (ShareRecord share : shares) {
            if (share == null) {
                continue;
            }
            if (isBlank(share.shareId()) || isBlank(share.token()) || isBlank(share.fileId())) {
                Issue issue = shareIssue("share_metadata_invalid", share,
                        "分享记录缺少必要的标识字段");
                issues.add(issue);
                continue;
            }
            FileRecord record = recordsById.get(fold(share.fileId()));
            if (record == null) {
                // 文件已永久删除时分享记录仍可保留，分享会正常变为不可下载，不算数据不一致
                continue;
            }
            List<String> mismatched = new ArrayList<>();
            if (!equalsIgnoreCase(share.bucket(), record.bucket())) {
                mismatched.add("bucket");
            }
            if (!equalsIgnoreCase(share.project(), record.project())) {
                mismatched.add("project");
            }
            if (!equalsIgnoreCase(share.fileName(), record.fileName())) {
                mismatched.add("file_name");
            }
            if (share.size() != record.size()) {
                mismatched.add("size");
            }
            if (!equalsIgnoreCase(share.md5(), record.md5())) {
                mismatched.add("md5");
            }
            if (!Objects.equals(share.extension(), record.extension())) {
                mismatched.add("extension");
            }
            if (!Objects.equals(share.fileType(), record.fileType())) {
                mismatched.add("file_type");
            }
            if (!mismatched.isEmpty()) {
                Issue issue = shareIssue("share_metadata_mismatch", share,
                        "分享保存的文件信息与文件元数据不一致：" + String.join("、", mismatched));
                issue.expectedSize = record.size();
                issue.actualSize = share.size();
                issue.expectedMd5 = record.md5();
                issue.actualMd5 = share.md5();
                issues.add(issue);
            }
        }
    }

    private Map<String, Path> indexFiles(Path root, String category, String label, List<Issue> issues) {
        Map<String, Path> result = new LinkedHashMap<>();
        for (Path file : listFiles(root, category, label, issues)) {
            result.put(key(file), file);
        }
        return result;
    }

    private List<Path> listFiles(Path root, String category, String label, List<Issue> issues) {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile).sorted().toList();
        } catch (IOException e) {
            Issue issue = new Issue("scan_error", category, "读取 " + label + " 目录失败：" + e.getMessage());
            issue.path = relative(root);
            issues.add(issue);
            return List.of();
        }
    }

    private FileFacts inspect(Path file) {
        try {
            long size = Files.size(file);
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            try (InputStream input = Files.newInputStream(file)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    md5.update(buffer, 0, read);
                }
            }
            return new FileFacts(size, HexFormat.of().formatHex(md5.digest()), null);
        } catch (IOException e) {
            return new FileFacts(null, null, e.getMessage());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 MD5", e);
        }
    }

    private static Issue fileIssue(String type, String category, String message, FileRecord record) {
        Issue issue = new Issue(type, category, message);
        issue.fileId = record.fileId();
        issue.bucket = record.bucket();
        issue.project = record.project();
        issue.fileName = record.fileName();
        return issue;
    }

    private static Issue trashIssue(String type, TrashRecord entry, String message) {
        Issue issue = new Issue(type, "trash", message);
        issue.trashId = entry.trashId();
        issue.fileId = entry.fileId();
        if ("bucket".equals(entry.type())) {
            issue.bucket = entry.name();
        } else {
            issue.bucket = entry.bucket();
            issue.project = entry.project();
            if ("project".equals(entry.type())) {
                issue.project = entry.name();
            } else {
                issue.fileName = entry.name();
            }
        }
        return issue;
    }

    private static Issue shareIssue(String type, ShareRecord share, String message) {
        Issue issue = new Issue(type, "share", message);
        issue.shareId = share.shareId();
        issue.fileId = share.fileId();
        issue.bucket = share.bucket();
        issue.project = share.project();
        issue.fileName = share.fileName();
        return issue;
    }

    private String relative(Path file) {
        Path normalized = file.toAbsolutePath().normalize();
        if (!normalized.startsWith(paths.root())) {
            return normalized.toString().replace('\\', '/');
        }
        return paths.root().relativize(normalized).toString().replace('\\', '/');
    }

    private static String key(Path file) {
        return NameUtils.foldAsciiLower(file.toAbsolutePath().normalize().toString());
    }

    private static String fold(String value) {
        return NameUtils.foldAsciiLower(value == null ? "" : value);
    }

    private static boolean equalsIgnoreCase(String left, String right) {
        return left != null && right != null && left.equalsIgnoreCase(right);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record FileFacts(Long size, String md5, String error) {
    }

    private static final class Issue {
        private final String type;
        private final String category;
        private final String message;
        private String fileId;
        private String bucket;
        private String project;
        private String fileName;
        private String shareId;
        private String trashId;
        private String path;
        private Long expectedSize;
        private Long actualSize;
        private String expectedMd5;
        private String actualMd5;

        private Issue(String type, String category, String message) {
            this.type = type;
            this.category = category;
            this.message = message;
        }

        private ConsistencyIssueVO toVO() {
            return new ConsistencyIssueVO(type, category, message, fileId, bucket, project, fileName,
                    shareId, trashId, path, expectedSize, actualSize, expectedMd5, actualMd5);
        }
    }
}
