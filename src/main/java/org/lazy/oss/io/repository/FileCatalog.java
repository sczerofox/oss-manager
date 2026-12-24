package org.lazy.oss.io.repository;

import org.lazy.oss.entity.BigFileIndex;
import org.lazy.oss.entity.FileIndex;
import org.lazy.oss.entity.FileRecord;
import org.lazy.oss.util.IdUtils;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * 普通文件与大文件两个索引的统一视图。
 *
 * <p>普通文件只在 data/oss.db 的 files 表，大文件只在 data/oss.db 的 big_files 表；上传判重、查询、下载、
 * 软删除和桶/项目级标记需要同时看到两边，因此集中在这里处理，避免业务层各自漏掉一边。</p>
 */
@Component
public class FileCatalog {

    private final FileIndexRepository normalRepository;
    private final BigFileRepository bigFileRepository;

    private final Object lock = new Object();

    public FileCatalog(FileIndexRepository normalRepository, BigFileRepository bigFileRepository) {
        this.normalRepository = normalRepository;
        this.bigFileRepository = bigFileRepository;
    }

    public List<FileRecord> normal() {
        return normalRepository.load().files();
    }

    public List<FileRecord> big() {
        return bigFileRepository.load().files();
    }

    public List<FileRecord> all() {
        List<FileRecord> all = new ArrayList<>(normalRepository.load().files());
        all.addAll(bigFileRepository.load().files());
        return all;
    }

    public List<FileRecord> activeIn(String bucket, String project) {
        return all().stream()
                .filter(record -> !record.isTrash())
                .filter(record -> equalsIgnoreCase(record.bucket(), bucket))
                .filter(record -> equalsIgnoreCase(record.project(), project))
                .toList();
    }

    public Optional<FileRecord> findById(String fileId) {
        if (fileId == null || fileId.isBlank()) {
            return Optional.empty();
        }
        return all().stream()
                .filter(record -> record.fileId().equalsIgnoreCase(fileId))
                .findFirst();
    }

    public Optional<FileRecord> findActiveById(String fileId) {
        return findById(fileId).filter(record -> !record.isTrash());
    }

    /** 新建大文件记录；文件 ID 在锁内分配，避免并发完成两个上传时撞号。 */
    public FileRecord addBig(FileRecord draft) {
        synchronized (lock) {
            BigFileIndex index = bigFileRepository.load();
            String fileId = IdUtils.nextBigFileId(index);
            List<FileRecord> files = new ArrayList<>(index.files());
            FileRecord created = withId(draft, fileId);
            files.add(created);
            bigFileRepository.save(new BigFileIndex(1, fileId, files));
            return created;
        }
    }

    /** 按 file_id 在任一索引里替换记录。 */
    public void update(FileRecord updated) {
        synchronized (lock) {
            FileIndex normal = normalRepository.load();
            if (contains(normal.files(), updated.fileId())) {
                List<FileRecord> files = new ArrayList<>(normal.files());
                files.replaceAll(record -> sameId(record, updated.fileId()) ? updated : record);
                normalRepository.save(new FileIndex(1, normal.lastId(), files));
                return;
            }
            BigFileIndex big = bigFileRepository.load();
            if (contains(big.files(), updated.fileId())) {
                List<FileRecord> files = new ArrayList<>(big.files());
                files.replaceAll(record -> sameId(record, updated.fileId()) ? updated : record);
                bigFileRepository.save(new BigFileIndex(1, big.lastId(), files));
                return;
            }
            throw new IllegalStateException("文件索引里找不到记录：" + updated.fileId());
        }
    }

    /** 在两个索引里按条件标记为回收站。 */
    public void markTrash(Predicate<FileRecord> filter, String reason, String now) {
        synchronized (lock) {
            FileIndex normal = normalRepository.load();
            List<FileRecord> normalFiles = new ArrayList<>(normal.files());
            boolean normalChanged = mark(normalFiles, filter, reason, now);
            if (normalChanged) {
                normalRepository.save(new FileIndex(1, normal.lastId(), normalFiles));
            }

            BigFileIndex big = bigFileRepository.load();
            List<FileRecord> bigFiles = new ArrayList<>(big.files());
            boolean bigChanged = mark(bigFiles, filter, reason, now);
            if (bigChanged) {
                bigFileRepository.save(new BigFileIndex(1, big.lastId(), bigFiles));
            }
        }
    }

    /** 在两个索引里按条件恢复记录。 */
    public void activate(Predicate<FileRecord> filter) {
        synchronized (lock) {
            FileIndex normal = normalRepository.load();
            List<FileRecord> normalFiles = new ArrayList<>(normal.files());
            boolean normalChanged = activate(normalFiles, filter);
            if (normalChanged) {
                normalRepository.save(new FileIndex(1, normal.lastId(), normalFiles));
            }

            BigFileIndex big = bigFileRepository.load();
            List<FileRecord> bigFiles = new ArrayList<>(big.files());
            boolean bigChanged = activate(bigFiles, filter);
            if (bigChanged) {
                bigFileRepository.save(new BigFileIndex(1, big.lastId(), bigFiles));
            }
        }
    }

    /** 永久删除：从两个索引里移除命中的记录。 */
    public void remove(Predicate<FileRecord> filter) {
        synchronized (lock) {
            FileIndex normal = normalRepository.load();
            List<FileRecord> normalFiles = new ArrayList<>(normal.files());
            boolean normalChanged = normalFiles.removeIf(filter);
            if (normalChanged) {
                normalRepository.save(new FileIndex(1, normal.lastId(), normalFiles));
            }

            BigFileIndex big = bigFileRepository.load();
            List<FileRecord> bigFiles = new ArrayList<>(big.files());
            boolean bigChanged = bigFiles.removeIf(filter);
            if (bigChanged) {
                bigFileRepository.save(new BigFileIndex(1, big.lastId(), bigFiles));
            }
        }
    }

    public boolean isBigFile(String fileId) {
        return IdUtils.looksLikeBigFileId(fileId);
    }

    private static boolean mark(List<FileRecord> files, Predicate<FileRecord> filter,
                                String reason, String now) {
        boolean changed = false;
        for (int i = 0; i < files.size(); i++) {
            FileRecord record = files.get(i);
            if (!record.isTrash() && filter.test(record)) {
                files.set(i, new FileRecord(record.fileId(), record.user(), record.bucket(),
                        record.project(), record.fileName(), record.extension(), record.fileType(),
                        record.size(), record.md5(), true, reason, now));
                changed = true;
            }
        }
        return changed;
    }

    private static boolean activate(List<FileRecord> files, Predicate<FileRecord> filter) {
        boolean changed = false;
        for (int i = 0; i < files.size(); i++) {
            FileRecord record = files.get(i);
            if (record.isTrash() && filter.test(record)) {
                files.set(i, new FileRecord(record.fileId(), record.user(), record.bucket(),
                        record.project(), record.fileName(), record.extension(), record.fileType(),
                        record.size(), record.md5(), false, "", ""));
                changed = true;
            }
        }
        return changed;
    }

    private static FileRecord withId(FileRecord record, String fileId) {
        return new FileRecord(fileId, record.user(), record.bucket(), record.project(),
                record.fileName(), record.extension(), record.fileType(), record.size(),
                record.md5(), record.isTrash(), record.trashReason(), record.deletedAt());
    }

    private static boolean contains(List<FileRecord> records, String fileId) {
        return records.stream().anyMatch(record -> sameId(record, fileId));
    }

    private static boolean sameId(FileRecord record, String fileId) {
        return record.fileId() != null && record.fileId().equalsIgnoreCase(fileId);
    }

    private static boolean equalsIgnoreCase(String left, String right) {
        return left != null && left.equalsIgnoreCase(right);
    }
}
