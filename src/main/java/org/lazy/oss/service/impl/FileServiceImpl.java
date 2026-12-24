package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.common.log.Log;
import org.lazy.oss.config.BaseUrlProvider;
import org.lazy.oss.data.vo.FileBatchDeleteVO;
import org.lazy.oss.data.vo.FileDeleteVO;
import org.lazy.oss.data.vo.FileScanSkippedVO;
import org.lazy.oss.data.vo.FileScanVO;
import org.lazy.oss.data.vo.FileVO;
import org.lazy.oss.data.vo.PageVO;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.entity.FileIndex;
import org.lazy.oss.entity.FileRecord;
import org.lazy.oss.entity.TrashIndex;
import org.lazy.oss.entity.TrashRecord;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.FileStorage;
import org.lazy.oss.io.RemoteFileDownloader;
import org.lazy.oss.io.RepositoryScanner;
import org.lazy.oss.io.repository.FileCatalog;
import org.lazy.oss.io.repository.FileIndexRepository;
import org.lazy.oss.io.repository.TrashRepository;
import org.lazy.oss.service.ConfigService;
import org.lazy.oss.service.FileService;
import org.lazy.oss.util.FileTypeUtils;
import org.lazy.oss.util.IdUtils;
import org.lazy.oss.util.NameUtils;
import org.lazy.oss.util.TimeUtils;
import org.lazy.oss.util.UrlUtils;
import org.slf4j.Logger;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 文件业务：上传入库、列表、查询、下载定位、软删除（移入 trash/.files/ 并写 trash.json）。
 *
 * <p>作用域是「当前 Bucket + 当前 Project」；判重规则照 FMT：
 * 同 Project 内内容相同 → OSS-304（文件已存在）；内容不同但同名 → OSS-105（请改名）。</p>
 */
@Service
public class FileServiceImpl implements FileService {

    private static final Logger log = Log.get(FileServiceImpl.class);
    private static final int MAX_BATCH_DELETE = 100;

    private final DataRootPaths paths;
    private final RepositoryScanner scanner;
    private final FileIndexRepository fileIndexRepository;
    private final FileCatalog fileCatalog;
    private final TrashRepository trashRepository;
    private final ConfigService configService;
    private final FileStorage storage;
    private final BaseUrlProvider urls;
    private final RemoteFileDownloader remoteFileDownloader;

    /** 串行化「读 file.json → 判重 → 分配 id → 写回」。 */
    private final Object lock = new Object();

    public FileServiceImpl(DataRootPaths paths, RepositoryScanner scanner,
                           FileIndexRepository fileIndexRepository,
                           FileCatalog fileCatalog,
                           TrashRepository trashRepository,
                           ConfigService configService, FileStorage storage, BaseUrlProvider urls,
                           RemoteFileDownloader remoteFileDownloader) {
        this.paths = paths;
        this.scanner = scanner;
        this.fileIndexRepository = fileIndexRepository;
        this.fileCatalog = fileCatalog;
        this.trashRepository = trashRepository;
        this.configService = configService;
        this.storage = storage;
        this.urls = urls;
        this.remoteFileDownloader = remoteFileDownloader;
    }

    @Override
    public FileVO upload(InputStream input, long declaredSize, String originalName,
                         String project, String name) {
        ConfigEntity config = configService.get();
        // 上传接口不允许指定 Bucket：固定使用当前配置的 Bucket，只允许指定 Project
        String targetBucket = resolveBucket(null, config);
        String targetProject = resolveProject(targetBucket, project, config);
        String targetName = (name != null && !name.isBlank()) ? name.trim()
                : (originalName == null ? "" : originalName.trim());
        NameUtils.validateFileName(targetName);

        long maxBytes = config.maxUploadSize() > 0 ? config.maxUploadSize() : 52_428_800L;
        if (declaredSize > maxBytes) {
            throw new BizException(ErrorCode.SIZE_LIMIT_EXCEEDED,
                    "文件超过上传上限（" + declaredSize + " > " + maxBytes + " 字节）");
        }

        FileStorage.StoredFile stored = storage.store(input, maxBytes);
        try {
            return commitNormal(stored.path(), stored.size(), stored.md5(),
                    targetBucket, targetProject, targetName, config.currentUser());
        } catch (RuntimeException e) {
            storage.deleteQuietly(stored.path());
            throw e;
        }
    }

    @Override
    public FileScanVO scanCurrentProject() {
        ConfigEntity config = configService.get();
        String targetBucket = resolveBucket(null, config);
        String targetProject = resolveProject(targetBucket, null, config);
        Path projectDir = paths.projectDir(targetBucket, targetProject);

        List<Path> entries;
        try (Stream<Path> stream = Files.list(projectDir)) {
            entries = stream.sorted(Comparator.comparing(
                    path -> NameUtils.foldAsciiLower(path.getFileName().toString()))).toList();
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR,
                    "读取项目目录失败：" + projectDir + "，" + e.getMessage());
        }

        synchronized (lock) {
            FileIndex index = fileIndexRepository.load();
            List<FileRecord> records = new ArrayList<>(index.files());
            Set<String> knownNames = new HashSet<>();
            Set<String> knownMd5 = new HashSet<>();
            // 普通文件与大文件共用同一个项目作用域判重（与上传规则保持一致）
            for (FileRecord existing : fileCatalog.activeIn(targetBucket, targetProject)) {
                knownNames.add(NameUtils.foldAsciiLower(existing.fileName()));
                if (existing.md5() != null && !existing.md5().isBlank()) {
                    knownMd5.add(existing.md5().toLowerCase(Locale.ROOT));
                }
            }

            String lastId = index.lastId();
            int imported = 0;
            List<FileScanSkippedVO> skipped = new ArrayList<>();
            for (Path entry : entries) {
                String fileName = entry.getFileName().toString();
                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    skipped.add(new FileScanSkippedVO(fileName,
                            "不是普通文件（子目录、符号链接等不导入）"));
                    continue;
                }
                try {
                    NameUtils.validateFileName(fileName);
                } catch (BizException e) {
                    skipped.add(new FileScanSkippedVO(fileName, e.getMessage()));
                    continue;
                }
                String foldedName = NameUtils.foldAsciiLower(fileName);
                if (knownNames.contains(foldedName)) {
                    skipped.add(new FileScanSkippedVO(fileName, "已有同名文件记录，跳过"));
                    continue;
                }
                long size;
                String md5;
                try {
                    md5 = md5Hex(entry);
                    size = Files.size(entry);
                } catch (IOException e) {
                    skipped.add(new FileScanSkippedVO(fileName, "读取文件失败：" + e.getMessage()));
                    continue;
                }
                String foldedMd5 = md5.toLowerCase(Locale.ROOT);
                if (knownMd5.contains(foldedMd5)) {
                    skipped.add(new FileScanSkippedVO(fileName,
                            "与已存在文件内容相同（MD5 重复），跳过"));
                    continue;
                }
                String fileId = IdUtils.nextFileId(new FileIndex(1, lastId, records));
                records.add(new FileRecord(fileId, config.currentUser(), targetBucket, targetProject,
                        fileName, FileTypeUtils.extensionOf(fileName),
                        FileTypeUtils.fileTypeOf(fileName), size, md5, false, "", ""));
                knownNames.add(foldedName);
                knownMd5.add(foldedMd5);
                lastId = fileId;
                imported++;
            }
            if (imported > 0) {
                fileIndexRepository.save(new FileIndex(1, lastId, records));
            }
            return new FileScanVO(targetBucket, targetProject, entries.size(), imported,
                    skipped.size(), List.copyOf(skipped));
        }
    }

    @Override
    public FileVO uploadUrl(String url, String fileName, String extension) {
        ConfigEntity config = configService.get();
        String targetBucket = resolveBucket(null, config);
        String targetProject = resolveProject(targetBucket, null, config);
        URI source = UrlUtils.parseHttpUrl(url);
        String urlName = UrlUtils.fileNameOf(source);
        String requestedName = fileName == null ? "" : fileName.trim();
        boolean hasExplicitName = !requestedName.isBlank();
        String targetName = hasExplicitName ? requestedName : urlName;
        NameUtils.validateFileName(targetName);
        // file_name 为空时扩展名参数不生效（直接忽略，不做校验）
        String explicitExtension = hasExplicitName ? normalizeExtension(extension) : "";

        long maxBytes = config.maxUploadSize() > 0
                ? config.maxUploadSize() : ConfigEntity.DEFAULT_MAX_UPLOAD_SIZE;
        FileStorage.StoredFile stored = remoteFileDownloader.download(source, maxBytes);
        try {
            String finalName = appendInferredExtension(targetName, urlName, stored.path(),
                    explicitExtension);
            return commitNormal(stored.path(), stored.size(), stored.md5(),
                    targetBucket, targetProject, finalName, config.currentUser());
        } catch (RuntimeException e) {
            storage.deleteQuietly(stored.path());
            throw e;
        }
    }

    /** 规范化显式扩展名：去首尾空白与前导点，只允许 1～16 位字母数字，返回小写带点形式（如 .jpg）。 */
    private static String normalizeExtension(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String value = raw.trim();
        while (value.startsWith(".")) {
            value = value.substring(1);
        }
        if (value.isEmpty() || value.length() > 16 || !value.matches("[A-Za-z0-9]+")) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "文件扩展名非法（只允许 1-16 位字母或数字，可带前导点）：" + raw);
        }
        return "." + value.toLowerCase(Locale.ROOT);
    }

    /**
     * 文件名未带扩展名时补全：优先使用请求显式指定的 extension；
     * 未指定时先沿用 URL 路径最后一段的后缀，URL 无后缀（如 hash 链接）时按下载内容的文件头魔数识别
     * （如 JPEG → .jpg、WEBP → .webp）；都识别不出时保持原名。已带扩展名时原样返回。
     */
    private static String appendInferredExtension(String targetName, String urlName, Path storedPath,
                                                  String explicitExtension) {
        if (!FileTypeUtils.extensionOf(targetName).isEmpty()) {
            return targetName;
        }
        String extension = explicitExtension == null ? "" : explicitExtension;
        if (extension.isEmpty()) {
            extension = FileTypeUtils.extensionOf(urlName);
        }
        if (extension.isEmpty()) {
            extension = FileTypeUtils.sniffExtension(storedPath);
        }
        if (extension.isEmpty()) {
            return targetName;
        }
        String resolved = targetName + extension;
        NameUtils.validateFileName(resolved);
        return resolved;
    }

    /** 普通文件入库的公共提交逻辑：判重、分配 ID、移动临时文件、写 file.json。 */
    private FileVO commitNormal(Path source, long size, String md5,
                                String targetBucket, String targetProject, String targetName,
                                String user) {
        synchronized (lock) {
            FileIndex index = fileIndexRepository.load();
            List<FileRecord> records = new ArrayList<>(index.files());

            for (FileRecord record : fileCatalog.activeIn(targetBucket, targetProject)) {
                if (equalsIgnoreCase(record.md5(), md5)) {
                    throw new BizException(ErrorCode.FILE_EXISTS_BY_CONTENT,
                            "文件已存在（内容相同）：" + record.fileName());
                }
                if (equalsIgnoreCase(record.fileName(), targetName)) {
                    throw new BizException(ErrorCode.FILE_NAME_CONFLICT,
                            "文件名重复（内容不同）：" + targetName + "，请修改文件名");
                }
            }

            Path target = paths.file(targetBucket, targetProject, targetName);
            if (storage.exists(target)) {
                throw new BizException(ErrorCode.FILE_NAME_CONFLICT,
                        "文件名重复（磁盘上已有同名文件）：" + targetName + "，请修改文件名");
            }

            String fileId = IdUtils.nextFileId(index);
            storage.move(source, target);

            FileRecord record = new FileRecord(fileId, user,
                    targetBucket, targetProject, targetName,
                    FileTypeUtils.extensionOf(targetName), FileTypeUtils.fileTypeOf(targetName),
                    size, md5, false, "", "");
            records.add(record);
            try {
                fileIndexRepository.save(new FileIndex(1, fileId, records));
            } catch (RuntimeException e) {
                storage.deleteQuietly(target);
                throw e;
            }
            return toVO(record);
        }
    }

    @Override
    public FileVO importFile(Path source, long size, String fileName,
                             String bucket, String project, String expectedMd5) {
        ConfigEntity config = configService.get();
        String targetBucket = resolveBucket(bucket, config);
        String targetProject = resolveProject(targetBucket, project, config);
        String targetName = fileName == null ? "" : fileName.trim();
        NameUtils.validateFileName(targetName);

        long maxBytes = config.maxLargeUploadSize() > 0
                ? config.maxLargeUploadSize() : ConfigEntity.DEFAULT_MAX_LARGE_UPLOAD_SIZE;
        if (size <= 0) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "文件大小必须大于 0");
        }
        if (size > maxBytes) {
            throw new BizException(ErrorCode.SIZE_LIMIT_EXCEEDED,
                    "文件超过大文件上传上限（" + size + " > " + maxBytes + " 字节）");
        }
        if (!Files.isRegularFile(source)) {
            throw new BizException(ErrorCode.NOT_FOUND, "待导入的临时文件不存在：" + source);
        }

        String md5 = md5Of(source);
        if (expectedMd5 != null && !expectedMd5.isBlank()
                && !md5.equalsIgnoreCase(expectedMd5.trim())) {
            throw new BizException(ErrorCode.UPLOAD_MD5_MISMATCH,
                    "文件 MD5 校验失败（期望 " + expectedMd5 + "，实际 " + md5 + "）");
        }

        synchronized (lock) {
            FileIndex index = fileIndexRepository.load();
            List<FileRecord> records = new ArrayList<>(index.files());

            for (FileRecord record : fileCatalog.activeIn(targetBucket, targetProject)) {
                if (equalsIgnoreCase(record.md5(), md5)) {
                    throw new BizException(ErrorCode.FILE_EXISTS_BY_CONTENT,
                            "文件已存在（内容相同）：" + record.fileName());
                }
                if (equalsIgnoreCase(record.fileName(), targetName)) {
                    throw new BizException(ErrorCode.FILE_NAME_CONFLICT,
                            "文件名重复（内容不同）：" + targetName + "，请修改文件名");
                }
            }

            Path target = paths.file(targetBucket, targetProject, targetName);
            if (storage.exists(target)) {
                throw new BizException(ErrorCode.FILE_NAME_CONFLICT,
                        "文件名重复（磁盘上已有同名文件）：" + targetName + "，请修改文件名");
            }

            String fileId = IdUtils.nextFileId(index);
            storage.move(source, target);

            FileRecord record = new FileRecord(fileId, config.currentUser(),
                    targetBucket, targetProject, targetName,
                    FileTypeUtils.extensionOf(targetName), FileTypeUtils.fileTypeOf(targetName),
                    size, md5, false, "", "");
            records.add(record);
            try {
                fileIndexRepository.save(new FileIndex(1, fileId, records));
            } catch (RuntimeException e) {
                storage.move(target, source);
                throw e;
            }
            return toVO(record);
        }
    }

    @Override
    public FileVO importBigFile(Path source, long size, String fileName,
                                String bucket, String project, String expectedMd5) {
        ConfigEntity config = configService.get();
        String targetBucket = resolveBucket(bucket, config);
        String targetProject = resolveProject(targetBucket, project, config);
        String targetName = fileName == null ? "" : fileName.trim();
        NameUtils.validateFileName(targetName);

        long maxBytes = config.maxLargeUploadSize() > 0
                ? config.maxLargeUploadSize() : ConfigEntity.DEFAULT_MAX_LARGE_UPLOAD_SIZE;
        if (size <= 0) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "文件大小必须大于 0");
        }
        if (size > maxBytes) {
            throw new BizException(ErrorCode.SIZE_LIMIT_EXCEEDED,
                    "文件超过大文件上传上限（" + size + " > " + maxBytes + " 字节）");
        }
        if (!Files.isRegularFile(source)) {
            throw new BizException(ErrorCode.NOT_FOUND, "待导入的临时文件不存在：" + source);
        }

        String md5 = md5Of(source);
        if (expectedMd5 != null && !expectedMd5.isBlank()
                && !md5.equalsIgnoreCase(expectedMd5.trim())) {
            throw new BizException(ErrorCode.UPLOAD_MD5_MISMATCH,
                    "文件 MD5 校验失败（期望 " + expectedMd5 + "，实际 " + md5 + "）");
        }

        synchronized (lock) {
            for (FileRecord record : fileCatalog.activeIn(targetBucket, targetProject)) {
                if (equalsIgnoreCase(record.md5(), md5)) {
                    throw new BizException(ErrorCode.FILE_EXISTS_BY_CONTENT,
                            "文件已存在（内容相同）：" + record.fileName());
                }
                if (equalsIgnoreCase(record.fileName(), targetName)) {
                    throw new BizException(ErrorCode.FILE_NAME_CONFLICT,
                            "文件名重复（内容不同）：" + targetName + "，请修改文件名");
                }
            }

            Path target = paths.file(targetBucket, targetProject, targetName);
            if (storage.exists(target)) {
                throw new BizException(ErrorCode.FILE_NAME_CONFLICT,
                        "文件名重复（磁盘上已有同名文件）：" + targetName + "，请修改文件名");
            }

            storage.move(source, target);
            FileRecord draft = new FileRecord("", config.currentUser(),
                    targetBucket, targetProject, targetName,
                    FileTypeUtils.extensionOf(targetName), FileTypeUtils.fileTypeOf(targetName),
                    size, md5, false, "", "");
            try {
                FileRecord record = fileCatalog.addBig(draft);
                return toVO(record);
            } catch (RuntimeException e) {
                storage.move(target, source);
                throw e;
            }
        }
    }

    @Override
    public PageVO<FileVO> list(int page, int size) {
        return list(page, size, "name", null);
    }

    @Override
    public PageVO<FileVO> list(int page, int size, String sort, String search) {
        validatePage(page, size);
        ConfigEntity config = configService.get();
        String targetBucket = resolveBucket(null, config);
        String targetProject = resolveProject(targetBucket, null, config);

        List<FileRecord> scoped = fileIndexRepository.load().files().stream()
                .filter(record -> !record.isTrash())
                .filter(record -> equalsIgnoreCase(record.bucket(), targetBucket))
                .filter(record -> equalsIgnoreCase(record.project(), targetProject))
                .toList();
        return paginate(scoped, page, size, sort, search);
    }

    @Override
    public PageVO<FileVO> listBig(int page, int size) {
        return listBig(page, size, "name", null);
    }

    @Override
    public PageVO<FileVO> listBig(int page, int size, String sort, String search) {
        validatePage(page, size);
        ConfigEntity config = configService.get();
        String targetBucket = resolveBucket(null, config);
        String targetProject = resolveProject(targetBucket, null, config);

        List<FileRecord> scoped = fileCatalog.big().stream()
                .filter(record -> !record.isTrash())
                .filter(record -> equalsIgnoreCase(record.bucket(), targetBucket))
                .filter(record -> equalsIgnoreCase(record.project(), targetProject))
                .toList();
        return paginate(scoped, page, size, sort, search);
    }

    private PageVO<FileVO> paginate(List<FileRecord> source, int page, int size,
                                    String sort, String search) {
        String sortValue = (sort == null || sort.isEmpty()) ? "name" : sort;
        Comparator<FileRecord> comparator = switch (sortValue) {
            case "name" -> Comparator
                    .comparing((FileRecord record) -> NameUtils.foldAsciiLower(record.fileName()))
                    .thenComparing(FileRecord::fileId, FileServiceImpl::compareFileId);
            case "size" -> Comparator
                    .<FileRecord>comparingLong(FileRecord::size).reversed()
                    .thenComparing(FileRecord::fileId, FileServiceImpl::compareFileId);
            case "id" -> Comparator.comparing(FileRecord::fileId, FileServiceImpl::compareFileId);
            default -> throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "sort 仅支持 name、size、id：" + sortValue);
        };
        String keyword = (search == null || search.isBlank()) ? null : search.trim();
        String needle = keyword == null ? null : NameUtils.foldAsciiLower(keyword);

        List<FileVO> filtered = source.stream()
                .filter(record -> needle == null
                        || containsIgnoreCase(record.fileName(), needle)
                        || containsIgnoreCase(record.fileId(), needle))
                .sorted(comparator)
                .map(this::toVO)
                .toList();

        int total = filtered.size();
        int totalPages = total == 0 ? 0 : (total + size - 1) / size;
        int from = Math.min((page - 1) * size, total);
        int to = Math.min(from + size, total);
        return new PageVO<>(List.copyOf(filtered.subList(from, to)),
                total, page, size, totalPages, sortValue, keyword);
    }

    private void validatePage(int page, int size) {
        if (page < 1) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "page 必须从 1 开始");
        }
        if (size < 1 || size > 1000) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "size 必须在 1～1000 之间");
        }
    }

    @Override
    public FileVO get(String identifier) {
        return toVO(locate(identifier));
    }

    @Override
    public FileRecord findRecord(String fileId) {
        return fileCatalog.findActiveById(fileId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                        "文件不存在或已被删除：" + fileId));
    }

    @Override
    public Download download(String identifier) {
        FileRecord record = locate(identifier);
        Path file = paths.file(record.bucket(), record.project(), record.fileName());
        if (!storage.exists(file)) {
            throw new BizException(ErrorCode.NOT_FOUND,
                    "文件记录存在但磁盘数据缺失：" + record.fileName());
        }
        return new Download(record, file);
    }

    @Override
    public FileDeleteVO delete(String identifier) {
        synchronized (lock) {
            FileRecord record = locate(identifier);
            Path source = paths.file(record.bucket(), record.project(), record.fileName());
            Path trash = paths.trashFile(record.bucket(), record.project(), record.fileId(), record.fileName());
            if (!storage.exists(source)) {
                throw new BizException(ErrorCode.NOT_FOUND,
                        "文件记录存在但磁盘数据缺失：" + record.fileName());
            }
            if (storage.exists(trash)) {
                throw new BizException(ErrorCode.ALREADY_EXISTS,
                        "回收站里已有同名文件：" + record.fileName());
            }

            storage.move(source, trash);

            String now = TimeUtils.nowIso();
            FileRecord trashed = new FileRecord(record.fileId(), record.user(), record.bucket(),
                    record.project(), record.fileName(), record.extension(), record.fileType(),
                    record.size(), record.md5(), true, "file", now);

            try {
                fileCatalog.update(trashed);
                String trashId = appendTrashEntry(record, now);
                return new FileDeleteVO(record.fileId(), record.fileName(), record.bucket(),
                        record.project(), record.size(), record.md5(), record.extension(),
                        record.fileType(), trashId, "已删除：文件 --- " + record.fileName());
            } catch (RuntimeException e) {
                storage.move(trash, source);
                throw e;
            }
        }
    }

    @Override
    public FileBatchDeleteVO deleteBatch(List<String> identifiers) {
        if (identifiers == null || identifiers.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "批量删除的 identifiers 不能为空");
        }
        if (identifiers.size() > MAX_BATCH_DELETE) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "一次最多批量删除 " + MAX_BATCH_DELETE + " 个文件");
        }
        Set<String> seen = new HashSet<>();
        for (String identifier : identifiers) {
            if (identifier == null || identifier.isBlank()) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT, "批量删除中存在空的文件标识");
            }
            if (!seen.add(NameUtils.foldAsciiLower(identifier))) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT,
                        "批量删除中存在重复标识：" + identifier);
            }
        }

        List<FileDeleteVO> deleted = new ArrayList<>();
        List<FileBatchDeleteVO.Failure> failed = new ArrayList<>();
        for (String identifier : identifiers) {
            try {
                deleted.add(delete(identifier));
            } catch (BizException e) {
                failed.add(new FileBatchDeleteVO.Failure(
                        identifier, e.code().code(), e.getMessage()));
            } catch (RuntimeException e) {
                log.error("批量删除文件失败：{}", identifier, e);
                failed.add(new FileBatchDeleteVO.Failure(
                        identifier, ErrorCode.INTERNAL_ERROR.code(), ErrorCode.INTERNAL_ERROR.message()));
            }
        }
        return new FileBatchDeleteVO(identifiers.size(), deleted.size(), failed.size(),
                List.copyOf(deleted), List.copyOf(failed));
    }

    private String appendTrashEntry(FileRecord record, String now) {
        TrashIndex index = trashRepository.load();
        String trashId = IdUtils.nextTrashId(index);
        List<TrashRecord> entries = new ArrayList<>(index.trash());
        entries.add(new TrashRecord(trashId, "file", record.fileId(), record.fileName(),
                record.bucket(), record.project(), null, record.size(), 1,
                record.md5(), record.extension(), record.fileType(), "file", now, false));
        trashRepository.save(new TrashIndex(1, trashId, entries));
        return trashId;
    }

    private FileRecord locate(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "文件标识不能为空");
        }
        try {
            return locateExact(identifier);
        } catch (BizException e) {
            String decoded;
            try {
                decoded = java.net.URLDecoder.decode(identifier, java.nio.charset.StandardCharsets.UTF_8);
            } catch (IllegalArgumentException invalidEscape) {
                throw e;
            }
            if (!decoded.equals(identifier)) {
                return locateExact(decoded);
            }
            throw e;
        }
    }

    private FileRecord locateExact(String identifier) {
        ConfigEntity config = configService.get();
        String bucket = resolveBucket(null, config);
        String project = resolveProject(bucket, null, config);

        List<FileRecord> active = fileCatalog.all().stream()
                .filter(record -> !record.isTrash())
                .filter(record -> equalsIgnoreCase(record.bucket(), bucket))
                .filter(record -> equalsIgnoreCase(record.project(), project))
                .toList();

        for (FileRecord record : active) {
            if (equalsIgnoreCase(record.fileId(), identifier)) {
                return record;
            }
        }
        for (FileRecord record : active) {
            if (equalsIgnoreCase(record.fileName(), identifier)) {
                return record;
            }
        }
        throw new BizException(ErrorCode.NOT_FOUND, "文件不存在：" + identifier);
    }

    private String resolveBucket(String bucket, ConfigEntity config) {
        String value = (bucket == null || bucket.isBlank()) ? config.currentBucket() : bucket;
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.NO_CURRENT_BUCKET);
        }
        return scanner.canonicalBucket(value)
                .orElseThrow(() -> new BizException(ErrorCode.BUCKET_NOT_FOUND, "Bucket 不存在：" + value));
    }

    private String resolveProject(String bucket, String project, ConfigEntity config) {
        String value = (project == null || project.isBlank()) ? config.currentProject() : project;
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.NO_CURRENT_PROJECT);
        }
        return scanner.canonicalProject(bucket, value)
                .orElseThrow(() -> new BizException(ErrorCode.PROJECT_NOT_FOUND, "Project 不存在：" + value));
    }

    private FileVO toVO(FileRecord record) {
        return new FileVO(record.fileId(), record.fileName(), record.bucket(), record.project(),
                record.size(), record.md5(), record.extension(), record.fileType(),
                urls.filePreviewUrl(record.fileName()), urls.fileDownloadUrl(record.fileName()));
    }

    private static String md5Of(Path source) {
        try {
            return md5Hex(source);
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "读取临时文件失败：" + e.getMessage());
        }
    }

    private static String md5Hex(Path source) throws IOException {
        try (InputStream input = Files.newInputStream(source)) {
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                md5.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(md5.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 MD5", e);
        }
    }

    private static boolean equalsIgnoreCase(String left, String right) {
        return left != null && left.equalsIgnoreCase(right);
    }

    private static boolean containsIgnoreCase(String value, String foldedNeedle) {
        return value != null && NameUtils.foldAsciiLower(value).contains(foldedNeedle);
    }

    /** 按「日期前缀 + 当天序号」比较；不依赖字符串的字典序（避免 -10 排在 -2 前面）。 */
    private static int compareFileId(String left, String right) {
        if (left == null) {
            return right == null ? 0 : 1;
        }
        if (right == null) {
            return -1;
        }
        String leftPrefix = idPrefix(left);
        String rightPrefix = idPrefix(right);
        int prefixCompare = leftPrefix.compareTo(rightPrefix);
        if (prefixCompare != 0) {
            return prefixCompare;
        }
        int sequenceCompare = Integer.compare(idSequence(left), idSequence(right));
        if (sequenceCompare != 0) {
            return sequenceCompare;
        }
        return left.compareTo(right);
    }

    private static String idPrefix(String fileId) {
        int separator = fileId.lastIndexOf('-');
        return separator < 0 ? fileId : fileId.substring(0, separator + 1);
    }

    private static int idSequence(String fileId) {
        int separator = fileId.lastIndexOf('-');
        if (separator < 0 || separator == fileId.length() - 1) {
            return 0;
        }
        try {
            return Integer.parseInt(fileId.substring(separator + 1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
