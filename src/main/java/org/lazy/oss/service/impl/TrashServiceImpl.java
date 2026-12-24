package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.common.log.Log;
import org.lazy.oss.data.vo.PageVO;
import org.lazy.oss.data.vo.TrashDeleteVO;
import org.lazy.oss.data.vo.TrashEmptyVO;
import org.lazy.oss.data.vo.TrashRestoreVO;
import org.lazy.oss.data.vo.TrashVO;
import org.lazy.oss.entity.FileRecord;
import org.lazy.oss.entity.TrashIndex;
import org.lazy.oss.entity.TrashRecord;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.FileStorage;
import org.lazy.oss.io.repository.FileCatalog;
import org.lazy.oss.io.repository.TrashRepository;
import org.lazy.oss.service.TrashService;
import org.lazy.oss.util.TimeUtils;
import org.slf4j.Logger;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 回收站实现：data/oss.db 的 trash_records 表 是桶 / 项目 / 文件三种条目的唯一索引。
 *
 * <p>恢复优先级（列表排序）：桶 &gt; 项目 &gt; 文件；恢复按 trash_id 定位，
 * 桶/项目必须 force=true，目标同名文件覆盖；文件恢复不覆盖、不改名。</p>
 */
@Service
public class TrashServiceImpl implements TrashService {

    private static final Logger log = Log.get(TrashServiceImpl.class);

    private final DataRootPaths paths;
    private final FileCatalog fileCatalog;
    private final TrashRepository trashRepository;
    private final FileStorage storage;

    private final Object lock = new Object();

    public TrashServiceImpl(DataRootPaths paths, FileCatalog fileCatalog,
                            TrashRepository trashRepository, FileStorage storage) {
        this.paths = paths;
        this.fileCatalog = fileCatalog;
        this.trashRepository = trashRepository;
        this.storage = storage;
    }

    @Override
    public PageVO<TrashVO> list(int page, int size) {
        List<TrashVO> all = trashRepository.load().trash().stream()
                .filter(entry -> !entry.isDelete())
                .map(this::toVO)
                .sorted(Comparator.comparingInt((TrashVO entry) -> typeRank(entry.type()))
                        .thenComparing(TrashVO::isDelete)
                        .thenComparing(TrashVO::deletedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
        return page(all, page, size);
    }

    @Override
    public TrashVO get(String trashId) {
        return toVO(requireEntry(trashId));
    }

    @Override
    public TrashRestoreVO restore(String trashId, boolean force) {
        TrashRecord entry = requireEntry(trashId);
        if (entry.isDelete()) {
            throw new BizException(ErrorCode.TRASH_ENTRY_NOT_FOUND,
                    "该条目已物理删除，无法恢复：" + trashId);
        }
        return switch (entry.type()) {
            case "bucket" -> {
                requireForce(force, "恢复 Bucket");
                yield restoreBucket(entry);
            }
            case "project" -> {
                requireForce(force, "恢复 Project");
                yield restoreProject(entry);
            }
            default -> restoreFile(entry);
        };
    }

    @Override
    public TrashDeleteVO delete(String trashId, boolean force) {
        if (!force) {
            throw new BizException(ErrorCode.CONFIRM_REQUIRED,
                    "永久删除不可撤销，需要确认（force=true）");
        }
        synchronized (lock) {
            TrashRecord entry = requireEntry(trashId);
            if (entry.isDelete()) {
                return new TrashDeleteVO(entry.trashId(), entry.type(), entry.name(), true,
                        "已删除：" + typeLabel(entry.type()) + " --- " + entry.name());
            }
            switch (entry.type()) {
                case "bucket" -> {
                    deleteTree(paths.trashBucketDir(entry.trashedName()));
                    fileCatalog.remove(record -> record.bucket() != null
                            && record.bucket().equalsIgnoreCase(entry.name())
                            && record.isTrash() && "bucket".equals(record.trashReason()));
                }
                case "project" -> {
                    deleteTree(paths.trashProjectDir(entry.trashedName()));
                    fileCatalog.remove(record -> equalsIgnoreCase(record.bucket(), entry.bucket())
                            && equalsIgnoreCase(record.project(), entry.name())
                            && record.isTrash() && "project".equals(record.trashReason()));
                }
                default -> {
                    deleteFile(paths.trashFile(entry.bucket(), entry.project(),
                            entry.fileId(), entry.name()));
                    fileCatalog.remove(record -> record.fileId().equals(entry.fileId()));
                }
            }
            markDeleted(entry);
            pruneEmptyTrashDirectories();
            TrashRecord updated = requireEntry(trashId);
            return new TrashDeleteVO(updated.trashId(), updated.type(), updated.name(),
                    updated.isDelete(), "已删除：" + typeLabel(updated.type()) + " --- " + updated.name());
        }
    }

    @Override
    public TrashEmptyVO empty(boolean force) {
        synchronized (lock) {
            TrashIndex index = trashRepository.load();
            List<TrashRecord> entries = index.trash().stream()
                    .filter(entry -> !entry.isDelete())
                    .toList();
            if (entries.isEmpty()) {
                return new TrashEmptyVO(0, 0, "回收站已经是空的");
            }
            if (!force) {
                throw new BizException(ErrorCode.CONFIRM_REQUIRED,
                        "清空回收站不可撤销，需要确认（force=true）");
            }

            int files = entries.stream().mapToInt(TrashRecord::files).sum();
            long bytes = entries.stream().mapToLong(TrashRecord::size).sum();

            for (TrashRecord entry : entries) {
                switch (entry.type()) {
                    case "bucket" -> {
                        deleteTree(paths.trashBucketDir(entry.trashedName()));
                        fileCatalog.remove(record -> record.bucket() != null
                                && record.bucket().equalsIgnoreCase(entry.name())
                                && record.isTrash() && "bucket".equals(record.trashReason()));
                    }
                    case "project" -> {
                        deleteTree(paths.trashProjectDir(entry.trashedName()));
                        fileCatalog.remove(record -> equalsIgnoreCase(record.bucket(), entry.bucket())
                                && equalsIgnoreCase(record.project(), entry.name())
                                && record.isTrash() && "project".equals(record.trashReason()));
                    }
                    default -> {
                        deleteFile(paths.trashFile(entry.bucket(), entry.project(),
                                entry.fileId(), entry.name()));
                        String fileId = entry.fileId();
                        fileCatalog.remove(record -> record.fileId().equals(fileId));
                    }
                }
            }
            trashRepository.save(new TrashIndex(1, index.lastId(), List.of()));
            pruneEmptyTrashDirectories();
            return new TrashEmptyVO(files, bytes, "已清空回收站：" + files + " 个文件，" + bytes + " 字节");
        }
    }

    private TrashRestoreVO restoreFile(TrashRecord entry) {
        synchronized (lock) {
            FileRecord record = findRecord(entry.fileId());
            Path source = paths.trashFile(entry.bucket(), entry.project(), entry.fileId(), entry.name());
            Path target = paths.file(entry.bucket(), entry.project(), entry.name());
            if (!storage.exists(source)) {
                throw new BizException(ErrorCode.TRASH_ENTRY_NOT_FOUND,
                        "回收站里的文件数据缺失：" + entry.name());
            }
            if (storage.exists(target)) {
                throw new BizException(ErrorCode.RESTORE_CONFLICT,
                        "恢复目标已存在（不覆盖、不改名）：" + entry.name());
            }

            storage.move(source, target);
            try {
                fileCatalog.update(active(record));
                removeEntry(entry.trashId());
            } catch (RuntimeException e) {
                storage.move(target, source);
                throw e;
            }
            pruneEmptyTrashDirectories();
            return new TrashRestoreVO("file", entry.name(), entry.bucket(), entry.project(),
                    entry.fileId(), 1, entry.size(), "已恢复：文件 --- " + entry.name());
        }
    }

    private TrashRestoreVO restoreBucket(TrashRecord entry) {
        synchronized (lock) {
            Path source = paths.trashBucketDir(entry.trashedName());
            if (!Files.isDirectory(source)) {
                throw new BizException(ErrorCode.TRASH_ENTRY_NOT_FOUND,
                        "回收站里的 Bucket 数据缺失：" + entry.name());
            }
            Path target = paths.repositoryDir().resolve(entry.name());
            boolean merged = Files.isDirectory(target);

            if (merged) {
                for (Path file : listFiles(source)) {
                    Path relative = source.relativize(file);
                    String project = relative.getName(0).toString();
                    String fileName = file.getFileName().toString();
                    fileCatalog.remove(record -> !record.isTrash()
                            && equalsIgnoreCase(record.bucket(), entry.name())
                            && equalsIgnoreCase(record.project(), project)
                            && equalsIgnoreCase(record.fileName(), fileName));
                    Path dest = target.resolve(relative);
                    createParents(dest);
                    moveReplacing(file, dest);
                }
                deleteTree(source);
            } else {
                storage.move(source, target);
            }

            fileCatalog.activate(record -> record.isTrash()
                    && equalsIgnoreCase(record.bucket(), entry.name())
                    && "bucket".equals(record.trashReason()));
            removeEntry(entry.trashId());
            pruneEmptyTrashDirectories();

            String message = "已恢复：桶 --- " + entry.name() + (merged ? "（已覆盖同名文件）" : "");
            return new TrashRestoreVO("bucket", entry.name(), null, null, null,
                    entry.files(), entry.size(), message);
        }
    }

    private TrashRestoreVO restoreProject(TrashRecord entry) {
        synchronized (lock) {
            if (!Files.isDirectory(paths.bucketDir(entry.bucket()))) {
                throw new BizException(ErrorCode.RESTORE_TARGET_MISSING,
                        "原 Bucket 已不存在，无法恢复：" + entry.bucket());
            }
            Path source = paths.trashProjectDir(entry.trashedName());
            if (!Files.isDirectory(source)) {
                throw new BizException(ErrorCode.TRASH_ENTRY_NOT_FOUND,
                        "回收站里的 Project 数据缺失：" + entry.name());
            }
            Path target = paths.projectDir(entry.bucket(), entry.name());
            boolean merged = Files.isDirectory(target);

            if (merged) {
                for (Path file : listFiles(source)) {
                    Path relative = source.relativize(file);
                    String fileName = file.getFileName().toString();
                    fileCatalog.remove(record -> !record.isTrash()
                            && equalsIgnoreCase(record.bucket(), entry.bucket())
                            && equalsIgnoreCase(record.project(), entry.name())
                            && equalsIgnoreCase(record.fileName(), fileName));
                    Path dest = target.resolve(relative);
                    createParents(dest);
                    moveReplacing(file, dest);
                }
                deleteTree(source);
            } else {
                storage.move(source, target);
            }

            fileCatalog.activate(record -> record.isTrash()
                    && equalsIgnoreCase(record.bucket(), entry.bucket())
                    && equalsIgnoreCase(record.project(), entry.name())
                    && "project".equals(record.trashReason()));
            removeEntry(entry.trashId());
            pruneEmptyTrashDirectories();

            String message = "已恢复：项目 --- " + entry.name() + (merged ? "（已覆盖同名文件）" : "");
            return new TrashRestoreVO("project", entry.name(), entry.bucket(), entry.name(), null,
                    entry.files(), entry.size(), message);
        }
    }

    private TrashRecord requireEntry(String trashId) {
        if (trashId == null || trashId.isBlank()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "trash_id 不能为空");
        }
        return trashRepository.load().trash().stream()
                .filter(entry -> equalsIgnoreCase(entry.trashId(), trashId))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.TRASH_ENTRY_NOT_FOUND,
                        "回收站条目不存在：" + trashId));
    }

    private FileRecord findRecord(String fileId) {
        return fileCatalog.findById(fileId)
                .orElseThrow(() -> new BizException(ErrorCode.TRASH_ENTRY_NOT_FOUND,
                        "文件索引里找不到记录：" + fileId));
    }

    private FileRecord active(FileRecord record) {
        return new FileRecord(record.fileId(), record.user(), record.bucket(), record.project(),
                record.fileName(), record.extension(), record.fileType(), record.size(),
                record.md5(), false, "", "");
    }

    private void removeEntry(String trashId) {
        TrashIndex index = trashRepository.load();
        List<TrashRecord> entries = new ArrayList<>(index.trash());
        entries.removeIf(entry -> entry.trashId().equals(trashId));
        trashRepository.save(new TrashIndex(1, index.lastId(), entries));
    }

    private void requireForce(boolean force, String action) {
        if (!force) {
            throw new BizException(ErrorCode.CONFIRM_REQUIRED, action + " 需要确认（force=true）");
        }
    }

    /** 删除/恢复后把 trash/ 下所有空目录清掉，只保留 trash/ 本身。 */
    private void pruneEmptyTrashDirectories() {
        Path trash = paths.trashDir();
        if (!Files.isDirectory(trash)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(trash)) {
            List<Path> directories = stream.filter(Files::isDirectory)
                    .filter(dir -> !dir.equals(trash))
                    .sorted(Comparator.reverseOrder())
                    .toList();
            for (Path dir : directories) {
                try (Stream<Path> entries = Files.list(dir)) {
                    if (entries.findAny().isEmpty()) {
                        Files.deleteIfExists(dir);
                    }
                }
            }
        } catch (IOException e) {
            log.warn("清理回收站空目录失败：{}", e.getMessage());
        }
    }

    private void deleteFile(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "删除回收站文件失败：" + file + "，" + e.getMessage());
        }
    }

    private void deleteTree(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "清理回收站目录失败：" + root + "，" + e.getMessage());
        }
    }

    private List<Path> listFiles(Path root) {
        try (Stream<Path> stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile).toList();
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "读取回收站目录失败：" + root + "，" + e.getMessage());
        }
    }

    private void createParents(Path file) {
        try {
            Files.createDirectories(file.getParent());
        } catch (IOException e) {
            throw new BizException(ErrorCode.DIRECTORY_CREATE_FAILED,
                    "创建目录失败：" + file.getParent() + "，" + e.getMessage());
        }
    }

    private void moveReplacing(Path source, Path target) {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "覆盖恢复文件失败：" + target + "，" + e.getMessage());
        }
    }

    private TrashVO toVO(TrashRecord entry) {
        boolean present = !entry.isDelete() && switch (entry.type()) {
            case "bucket" -> Files.isDirectory(paths.trashBucketDir(entry.trashedName()));
            case "project" -> Files.isDirectory(paths.trashProjectDir(entry.trashedName()));
            default -> storage.exists(paths.trashFile(entry.bucket(), entry.project(),
                    entry.fileId(), entry.name()));
        };
        return new TrashVO(entry.trashId(), entry.type(), entry.fileId(), entry.name(),
                entry.bucket(), entry.project(), entry.size(), entry.files(), entry.md5(),
                entry.extension(), entry.fileType(), entry.trashReason(), entry.deletedAt(),
                entry.isDelete(), present);
    }

    private TrashRecord markedDeleted(TrashRecord entry) {
        return new TrashRecord(entry.trashId(), entry.type(), entry.fileId(), entry.name(),
                entry.bucket(), entry.project(), entry.trashedName(), entry.size(), entry.files(),
                entry.md5(), entry.extension(), entry.fileType(), entry.trashReason(),
                entry.deletedAt(), true);
    }

    private void markDeleted(TrashRecord entry) {
        TrashIndex index = trashRepository.load();
        List<TrashRecord> entries = new ArrayList<>(index.trash());
        entries.replaceAll(item -> item.trashId().equals(entry.trashId()) ? markedDeleted(item) : item);
        trashRepository.save(new TrashIndex(1, index.lastId(), entries));
    }

    private int typeRank(String type) {
        return switch (type) {
            case "bucket" -> 0;
            case "project" -> 1;
            default -> 2;
        };
    }

    private static String typeLabel(String type) {
        return switch (type) {
            case "bucket" -> "桶";
            case "project" -> "项目";
            default -> "文件";
        };
    }

    private <T> PageVO<T> page(List<T> all, int page, int size) {
        if (page < 1) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "page 必须从 1 开始");
        }
        if (size < 1 || size > 1000) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "size 必须在 1～1000 之间");
        }
        int total = all.size();
        int totalPages = total == 0 ? 0 : (total + size - 1) / size;
        int from = Math.min((page - 1) * size, total);
        int to = Math.min(from + size, total);
        return new PageVO<>(List.copyOf(all.subList(from, to)), total, page, size, totalPages);
    }

    private static boolean equalsIgnoreCase(String left, String right) {
        return left != null && left.equalsIgnoreCase(right);
    }
}
