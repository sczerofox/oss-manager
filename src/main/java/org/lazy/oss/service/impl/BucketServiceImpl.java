package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.config.ContextResolver;
import org.lazy.oss.config.RequestContext;
import org.lazy.oss.data.vo.BucketCreateVO;
import org.lazy.oss.data.vo.BucketDeleteVO;
import org.lazy.oss.data.vo.BucketVO;
import org.lazy.oss.data.vo.PageVO;
import org.lazy.oss.data.vo.ProjectVO;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.entity.FileRecord;
import org.lazy.oss.entity.TrashIndex;
import org.lazy.oss.entity.TrashRecord;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.FileStorage;
import org.lazy.oss.io.RepositoryScanner;
import org.lazy.oss.io.repository.FileCatalog;
import org.lazy.oss.io.repository.TrashRepository;
import org.lazy.oss.service.BucketService;
import org.lazy.oss.service.ConfigService;
import org.lazy.oss.util.IdUtils;
import org.lazy.oss.util.NameUtils;
import org.lazy.oss.util.TimeUtils;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Bucket：目录即实体，名称统一小写（FMT 第 27、28 节）。 */
@Service
public class BucketServiceImpl implements BucketService {

    private final DataRootPaths paths;
    private final RepositoryScanner scanner;
    private final ContextResolver contextResolver;
    private final ConfigService configService;
    private final FileCatalog fileCatalog;
    private final TrashRepository trashRepository;
    private final FileStorage storage;

    private final Object lock = new Object();

    public BucketServiceImpl(DataRootPaths paths, RepositoryScanner scanner,
                             ContextResolver contextResolver, ConfigService configService,
                             FileCatalog fileCatalog,
                             TrashRepository trashRepository,
                             FileStorage storage) {
        this.paths = paths;
        this.scanner = scanner;
        this.contextResolver = contextResolver;
        this.configService = configService;
        this.fileCatalog = fileCatalog;
        this.trashRepository = trashRepository;
        this.storage = storage;
    }

    @Override
    public PageVO<BucketVO> list(int page, int size) {
        ConfigEntity config = configService.get();
        String currentBucket = contextResolver.currentBucketOrGlobal(config);
        String currentProject = contextResolver.currentProjectOrGlobal(config);
        List<BucketVO> views = new ArrayList<>();
        for (String bucket : scanner.buckets()) {
            boolean current = bucket.equalsIgnoreCase(currentBucket);
            views.add(new BucketVO(bucket, current, paths.bucketDir(bucket).toString(),
                    projects(bucket, current ? currentProject : "")));
        }
        return page(views, page, size);
    }

    @Override
    public BucketCreateVO create(String name) {
        String requested = name == null ? "" : name.trim();
        String bucket = NameUtils.foldAsciiLower(requested);
        NameUtils.validateBucket(bucket);

        if (scanner.bucketExists(bucket)) {
            throw new BizException(ErrorCode.BUCKET_ALREADY_EXISTS, "Bucket 已存在：" + bucket);
        }
        Path dir = paths.bucketDir(bucket);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new BizException(ErrorCode.DIRECTORY_CREATE_FAILED,
                    "创建 Bucket 目录失败：" + dir + "，" + e.getMessage());
        }

        ConfigEntity config = configService.get();
        boolean becameCurrent = false;
        if (!RequestContext.active() && config.currentBucket().isBlank()) {
            configService.updateCurrent(bucket, "");
            becameCurrent = true;
        }

        boolean renamed = !bucket.equals(requested);
        String note = renamed ? "Bucket 名称统一使用小写：已把 " + requested + " 规范为 " + bucket : null;
        return new BucketCreateVO(bucket, renamed, note, becameCurrent);
    }

    @Override
    public BucketVO use(String name) {
        if (RequestContext.active()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "携带客户端上下文请求头时不能切换全局当前桶");
        }
        String bucket = scanner.canonicalBucket(name)
                .orElseThrow(() -> new BizException(ErrorCode.BUCKET_NOT_FOUND, "Bucket 不存在：" + name));

        configService.updateCurrent(bucket, "");
        return new BucketVO(bucket, true, paths.bucketDir(bucket).toString(), projects(bucket, ""));
    }

    @Override
    public BucketVO get(String name) {
        String bucket = scanner.canonicalBucket(name)
                .orElseThrow(() -> new BizException(ErrorCode.BUCKET_NOT_FOUND, "Bucket 不存在：" + name));
        ConfigEntity config = configService.get();
        String currentBucket = contextResolver.currentBucketOrGlobal(config);
        boolean current = bucket.equalsIgnoreCase(currentBucket);
        return new BucketVO(bucket, current, paths.bucketDir(bucket).toString(),
                projects(bucket, current ? contextResolver.currentProjectOrGlobal(config) : ""));
    }

    @Override
    public BucketDeleteVO delete(String name, boolean force) {
        synchronized (lock) {
            String bucket = scanner.canonicalBucket(name)
                    .orElseThrow(() -> new BizException(ErrorCode.BUCKET_NOT_FOUND, "Bucket 不存在：" + name));

            List<FileRecord> active = fileCatalog.all().stream()
                    .filter(record -> !record.isTrash())
                    .filter(record -> equalsIgnoreCase(record.bucket(), bucket))
                    .toList();
            long bytes = active.stream().mapToLong(FileRecord::size).sum();
            if (!active.isEmpty() && !force) {
                throw new BizException(ErrorCode.CONFIRM_REQUIRED,
                        "Bucket 非空（" + active.size() + " 个文件，" + bytes + " 字节），删除需要 force=true");
            }

            String trashedName = uniqueTrashedName(bucket);
            Path source = paths.bucketDir(bucket);
            Path target = paths.trashBucketDir(trashedName);

            storage.move(source, target);
            String trashId = null;
            try {
                trashId = appendTrashEntry(trashedName, bucket, active.size(), bytes);
                markRecords(bucket, "bucket");
                clearCurrent(bucket);
            } catch (RuntimeException e) {
                if (trashId != null) {
                    removeTrashEntry(trashId);
                }
                try {
                    storage.move(target, source);
                } catch (RuntimeException ignored) {
                    // 搬不回去时保留现场
                }
                throw e;
            }
            return new BucketDeleteVO(bucket, trashId, trashedName, active.size(), bytes,
                    "已删除：桶 --- " + bucket);
        }
    }

    private String appendTrashEntry(String trashedName, String bucket, int files, long bytes) {
        TrashIndex index = trashRepository.load();
        String trashId = IdUtils.nextTrashId(index);
        List<TrashRecord> entries = new ArrayList<>(index.trash());
        entries.add(new TrashRecord(trashId, "bucket", null, bucket, bucket, null, trashedName,
                bytes, files, null, null, null, "bucket", TimeUtils.nowIso(), false));
        trashRepository.save(new TrashIndex(1, trashId, entries));
        return trashId;
    }

    private void removeTrashEntry(String trashId) {
        TrashIndex index = trashRepository.load();
        List<TrashRecord> entries = new ArrayList<>(index.trash());
        entries.removeIf(entry -> entry.trashId().equals(trashId));
        trashRepository.save(new TrashIndex(1, index.lastId(), entries));
    }

    private void markRecords(String bucket, String reason) {
        fileCatalog.markTrash(record -> equalsIgnoreCase(record.bucket(), bucket),
                reason, TimeUtils.nowIso());
    }

    private void clearCurrent(String bucket) {
        ConfigEntity config = configService.get();
        if (bucket.equalsIgnoreCase(config.currentBucket())) {
            configService.updateCurrent("", "");
        }
    }

    private String uniqueTrashedName(String bucket) {
        String base = bucket + "_" + TimeUtils.nowCompact();
        String candidate = base;
        int seq = 2;
        while (Files.exists(paths.trashBucketDir(candidate))) {
            candidate = base + "_" + seq++;
        }
        return candidate;
    }

    private List<ProjectVO> projects(String bucket, String currentProject) {
        List<ProjectVO> views = new ArrayList<>();
        for (String project : scanner.projects(bucket)) {
            views.add(new ProjectVO(project,
                    project.equalsIgnoreCase(currentProject),
                    paths.projectDir(bucket, project).toString()));
        }
        return views;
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
