package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.config.ContextResolver;
import org.lazy.oss.config.RequestContext;
import org.lazy.oss.data.vo.PageVO;
import org.lazy.oss.data.vo.ProjectDeleteVO;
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
import org.lazy.oss.service.ConfigService;
import org.lazy.oss.service.ProjectService;
import org.lazy.oss.util.IdUtils;
import org.lazy.oss.util.NameUtils;
import org.lazy.oss.util.TimeUtils;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Project：当前 Bucket 内的项目模块，目录即实体。
 *
 * <p>所有操作都从 config.current_bucket 取当前桶；没有当前桶时抛 OSS-305。</p>
 */
@Service
public class ProjectServiceImpl implements ProjectService {

    private final DataRootPaths paths;
    private final RepositoryScanner scanner;
    private final ContextResolver contextResolver;
    private final ConfigService configService;
    private final FileCatalog fileCatalog;
    private final TrashRepository trashRepository;
    private final FileStorage storage;

    private final Object lock = new Object();

    public ProjectServiceImpl(DataRootPaths paths, RepositoryScanner scanner,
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
    public PageVO<ProjectVO> list(int page, int size) {
        String bucket = currentBucket();
        ConfigEntity config = configService.get();
        List<ProjectVO> views = new ArrayList<>();
        for (String project : scanner.projects(bucket)) {
            views.add(new ProjectVO(project,
                    project.equalsIgnoreCase(contextResolver.currentProjectOrGlobal(config)),
                    paths.projectDir(bucket, project).toString()));
        }
        return page(views, page, size);
    }

    @Override
    public ProjectVO create(String projectName) {
        String bucket = currentBucket();
        String requested = projectName == null ? "" : projectName.trim();
        String project = NameUtils.foldAsciiLower(requested);
        NameUtils.validateProject(project);

        if (scanner.projectExists(bucket, project)) {
            throw new BizException(ErrorCode.PROJECT_ALREADY_EXISTS, "Project 已存在：" + project);
        }
        Path dir = paths.projectDir(bucket, project);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new BizException(ErrorCode.DIRECTORY_CREATE_FAILED,
                    "创建 Project 目录失败：" + dir + "，" + e.getMessage());
        }

        ConfigEntity config = configService.get();
        boolean becameCurrent = false;
        if (!RequestContext.active() && config.currentProject().isBlank()) {
            configService.updateCurrent(bucket, project);
            becameCurrent = true;
        }
        return new ProjectVO(project, becameCurrent, dir.toString());
    }

    @Override
    public ProjectVO use(String projectName) {
        if (RequestContext.active()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "携带客户端上下文请求头时不能切换全局当前项目");
        }
        String bucket = currentBucket();
        String project = requireProject(bucket, projectName);
        configService.updateCurrent(bucket, project);
        return new ProjectVO(project, true, paths.projectDir(bucket, project).toString());
    }

    @Override
    public ProjectVO get(String projectName) {
        String bucket = currentBucket();
        String project = requireProject(bucket, projectName);
        ConfigEntity config = configService.get();
        return new ProjectVO(project, project.equalsIgnoreCase(
                contextResolver.currentProjectOrGlobal(config)),
                paths.projectDir(bucket, project).toString());
    }

    @Override
    public ProjectDeleteVO delete(String projectName, boolean force) {
        synchronized (lock) {
            String bucket = currentBucket();
            String project = requireProject(bucket, projectName);

            List<FileRecord> active = fileCatalog.all().stream()
                    .filter(record -> !record.isTrash())
                    .filter(record -> equalsIgnoreCase(record.bucket(), bucket))
                    .filter(record -> equalsIgnoreCase(record.project(), project))
                    .toList();
            long bytes = active.stream().mapToLong(FileRecord::size).sum();
            if (!active.isEmpty() && !force) {
                throw new BizException(ErrorCode.CONFIRM_REQUIRED,
                        "Project 非空（" + active.size() + " 个文件，" + bytes + " 字节），删除需要 force=true");
            }

            String trashedName = uniqueTrashedName(project);
            Path source = paths.projectDir(bucket, project);
            Path target = paths.trashProjectDir(trashedName);

            storage.move(source, target);
            String trashId = null;
            try {
                trashId = appendTrashEntry(trashedName, project, bucket, active.size(), bytes);
                markRecords(bucket, project);
                clearCurrent(bucket, project);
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
            return new ProjectDeleteVO(bucket, project, trashId, trashedName, active.size(), bytes,
                    "已删除：项目 --- " + project);
        }
    }

    private String appendTrashEntry(String trashedName, String project, String bucket,
                                    int files, long bytes) {
        TrashIndex index = trashRepository.load();
        String trashId = IdUtils.nextTrashId(index);
        List<TrashRecord> entries = new ArrayList<>(index.trash());
        entries.add(new TrashRecord(trashId, "project", null, project, bucket, project, trashedName,
                bytes, files, null, null, null, "project", TimeUtils.nowIso(), false));
        trashRepository.save(new TrashIndex(1, trashId, entries));
        return trashId;
    }

    private void removeTrashEntry(String trashId) {
        TrashIndex index = trashRepository.load();
        List<TrashRecord> entries = new ArrayList<>(index.trash());
        entries.removeIf(entry -> entry.trashId().equals(trashId));
        trashRepository.save(new TrashIndex(1, index.lastId(), entries));
    }

    private void markRecords(String bucket, String project) {
        fileCatalog.markTrash(record -> equalsIgnoreCase(record.bucket(), bucket)
                && equalsIgnoreCase(record.project(), project), "project", TimeUtils.nowIso());
    }

    private void clearCurrent(String bucket, String project) {
        ConfigEntity config = configService.get();
        if (bucket.equalsIgnoreCase(config.currentBucket())
                && project.equalsIgnoreCase(config.currentProject())) {
            configService.updateCurrent(bucket, "");
        }
    }

    private String uniqueTrashedName(String project) {
        String base = project + "_" + TimeUtils.nowCompact();
        String candidate = base;
        int seq = 2;
        while (Files.exists(paths.trashProjectDir(candidate))) {
            candidate = base + "_" + seq++;
        }
        return candidate;
    }

    private String currentBucket() {
        return contextResolver.resolveBucket(null, configService.get());
    }

    private String requireProject(String bucket, String projectName) {
        return scanner.canonicalProject(bucket, projectName)
                .orElseThrow(() -> new BizException(ErrorCode.PROJECT_NOT_FOUND,
                        "Project 不存在：" + projectName));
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
