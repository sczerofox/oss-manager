package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.data.dto.BigFileInitRequest;
import org.lazy.oss.data.vo.BigFileAbortVO;
import org.lazy.oss.data.vo.BigFileCompleteVO;
import org.lazy.oss.data.vo.BigFileStatusVO;
import org.lazy.oss.data.vo.FileVO;
import org.lazy.oss.data.vo.PageVO;
import org.lazy.oss.entity.BigFileSession;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.RepositoryScanner;
import org.lazy.oss.io.repository.BigFileSessionRepository;
import org.lazy.oss.service.BigFileService;
import org.lazy.oss.service.ConfigService;
import org.lazy.oss.service.FileService;
import org.lazy.oss.util.IdUtils;
import org.lazy.oss.util.NameUtils;
import org.lazy.oss.util.TimeUtils;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 大文件分片上传。
 *
 * <p>上传会话保存在 data/oss.db 的 big_file_sessions 表，分片在同目录的 chunks/；
 * 完成后的文件元数据写入 data/oss.db 的 big_files 表（与普通文件的 data/oss.db 的 files 表 分开），
 * file_id 使用 oss-big-file-YYYYMMDD-N。完成、取消或过期后删除会话目录，
 * 并删除已经变空的 temp/big-file/ 父目录。</p>
 */
@Service
public class BigFileServiceImpl implements BigFileService {

    private static final String CHUNKS_DIR = "chunks";
    private static final String MERGED_FILE = "merged.part";
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int MAX_CHUNKS = 100_000;

    private final DataRootPaths paths;
    private final RepositoryScanner scanner;
    private final ConfigService configService;
    private final FileService fileService;
    private final BigFileSessionRepository sessionRepository;

    /** 串行化完成/取消，避免同一个会话被并发合并。 */
    private final Object lock = new Object();

    public BigFileServiceImpl(DataRootPaths paths, RepositoryScanner scanner,
                              ConfigService configService, FileService fileService,
                              BigFileSessionRepository sessionRepository) {
        this.paths = paths;
        this.scanner = scanner;
        this.configService = configService;
        this.fileService = fileService;
        this.sessionRepository = sessionRepository;
    }

    @Override
    public BigFileStatusVO init(BigFileInitRequest request) {
        ConfigEntity config = configService.get();
        String bucket = resolveBucket(request.bucket(), config);
        String project = resolveProject(bucket, request.project(), config);
        String fileName = request.fileName() == null ? "" : request.fileName().trim();
        NameUtils.validateFileName(fileName);

        long size = request.size();
        if (size <= 0) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "文件大小必须大于 0");
        }
        long maxBytes = config.maxLargeUploadSize() > 0
                ? config.maxLargeUploadSize() : ConfigEntity.DEFAULT_MAX_LARGE_UPLOAD_SIZE;
        if (size > maxBytes) {
            throw new BizException(ErrorCode.SIZE_LIMIT_EXCEEDED,
                    "文件超过大文件上传上限（" + size + " > " + maxBytes + " 字节）");
        }

        long chunkSize = (request.chunkSize() != null && request.chunkSize() > 0)
                ? request.chunkSize() : config.uploadChunkSize();
        if (chunkSize <= 0) {
            chunkSize = ConfigEntity.DEFAULT_UPLOAD_CHUNK_SIZE;
        }
        if (chunkSize > ConfigEntity.MAX_UPLOAD_CHUNK_SIZE) {
            throw new BizException(ErrorCode.CHUNK_INVALID,
                    "分片大小不能超过 10MB（" + ConfigEntity.MAX_UPLOAD_CHUNK_SIZE + " 字节）");
        }
        long totalLong = (size + chunkSize - 1) / chunkSize;
        if (totalLong > MAX_CHUNKS) {
            throw new BizException(ErrorCode.CHUNK_INVALID,
                    "分片数量过多（" + totalLong + "），请增大 chunk_size");
        }
        int totalChunks = (int) totalLong;

        synchronized (lock) {
            cleanupExpired();
            int maxActive = config.uploadMaxActivePerUser() > 0
                    ? config.uploadMaxActivePerUser() : 4;
            if (sessionRepository.count() >= maxActive) {
                throw new BizException(ErrorCode.UPLOAD_TOO_MANY,
                        "同时进行的上传会话过多（上限 " + maxActive + "），请先完成或取消其他上传");
            }

            String uploadId = "big-" + IdUtils.token();
            long ttl = config.uploadSessionTtlSeconds() > 0
                    ? config.uploadSessionTtlSeconds() : ConfigEntity.DEFAULT_UPLOAD_SESSION_TTL;
            String now = TimeUtils.nowIso();
            String expireTime = TimeUtils.plusSecondsIso(ttl);

            Path dir = paths.bigFileSessionDir(uploadId);
            try {
                Files.createDirectories(dir.resolve(CHUNKS_DIR));
            } catch (IOException e) {
                throw new BizException(ErrorCode.DIRECTORY_CREATE_FAILED,
                        "创建上传会话目录失败：" + e.getMessage());
            }

            String md5 = request.md5() == null ? "" : request.md5().trim();
            BigFileSession session = new BigFileSession(1, uploadId, fileName, size, chunkSize,
                    totalChunks, md5, bucket, project, now, expireTime);
            try {
                sessionRepository.save(session);
            } catch (RuntimeException e) {
                deleteSessionDirQuietly(dir);
                throw e;
            }
            return describe(session);
        }
    }

    @Override
    public BigFileStatusVO uploadChunk(String uploadId, int index, InputStream input, long size) {
        BigFileSession session = load(uploadId);
        if (index < 0 || index >= session.totalChunks()) {
            throw new BizException(ErrorCode.CHUNK_INVALID,
                    "分片序号越界：" + index + "（有效范围 0～" + (session.totalChunks() - 1) + "）");
        }
        long expected = chunkSizeAt(session, index);
        if (size != expected) {
            throw new BizException(ErrorCode.CHUNK_INVALID,
                    "分片大小不匹配：第 " + index + " 片应为 " + expected + " 字节，实际 " + size);
        }

        Path chunks = chunksDir(session);
        Path target = chunks.resolve(index + ".part");
        Path temp = chunks.resolve(index + ".part-" + UUID.randomUUID() + ".tmp");
        try {
            Files.createDirectories(chunks);
            Files.copy(input, temp, StandardCopyOption.REPLACE_EXISTING);
            if (Files.size(temp) != expected) {
                throw new BizException(ErrorCode.CHUNK_INVALID,
                        "分片实际写入大小不匹配：第 " + index + " 片");
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (BizException e) {
            deleteQuietly(temp);
            throw e;
        } catch (IOException e) {
            deleteQuietly(temp);
            throw new BizException(ErrorCode.IO_ERROR, "保存分片失败：" + e.getMessage());
        }
        return describe(session);
    }

    @Override
    public BigFileStatusVO status(String uploadId) {
        return describe(load(uploadId));
    }

    @Override
    public BigFileCompleteVO complete(String uploadId) {
        synchronized (lock) {
            BigFileSession session = load(uploadId);
            Path chunks = chunksDir(session);
            List<Integer> missing = missingChunks(session);
            if (!missing.isEmpty()) {
                throw new BizException(ErrorCode.UPLOAD_INCOMPLETE,
                        "分片不完整，缺少：" + missing);
            }
            for (int index = 0; index < session.totalChunks(); index++) {
                long expected = chunkSizeAt(session, index);
                long actual = sizeOf(chunks.resolve(index + ".part"));
                if (actual != expected) {
                    throw new BizException(ErrorCode.CHUNK_INVALID,
                            "第 " + index + " 片大小不正确（应为 " + expected + "，实际 " + actual + "）");
                }
            }

            Path dir = paths.bigFileSessionDir(uploadId);
            Path merged = dir.resolve(MERGED_FILE);
            String md5 = merge(session, chunks, merged);
            if (session.md5() != null && !session.md5().isBlank()
                    && !md5.equalsIgnoreCase(session.md5())) {
                deleteQuietly(merged);
                throw new BizException(ErrorCode.UPLOAD_MD5_MISMATCH,
                        "文件 MD5 校验失败（期望 " + session.md5() + "，实际 " + md5 + "）");
            }

            FileVO file = fileService.importBigFile(merged, session.size(), session.fileName(),
                    session.bucket(), session.project(), md5);
            removeSession(uploadId);
            deleteSessionDir(dir);
            return new BigFileCompleteVO(file, session.totalChunks(), session.size(),
                    "大文件上传完成：" + session.fileName());
        }
    }

    @Override
    public BigFileAbortVO abort(String uploadId, boolean force) {
        if (!force) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "取消上传需要 force=true");
        }
        synchronized (lock) {
            load(uploadId);
            removeSession(uploadId);
            deleteSessionDir(paths.bigFileSessionDir(uploadId));
            return new BigFileAbortVO(uploadId, "已取消大文件上传：" + uploadId);
        }
    }

    @Override
    public PageVO<FileVO> list(int page, int size) {
        return list(page, size, "name", null);
    }

    @Override
    public PageVO<FileVO> list(int page, int size, String sort, String search) {
        return fileService.listBig(page, size, sort, search);
    }

    @Override
    public PageVO<BigFileStatusVO> sessions(int page, int size) {
        if (page < 1) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "page 必须从 1 开始");
        }
        if (size < 1 || size > 1000) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "size 必须在 1～1000 之间");
        }
        List<BigFileStatusVO> all;
        synchronized (lock) {
            cleanupExpired();
            all = sessionRepository.list().stream().map(this::describe).toList();
        }
        int total = all.size();
        int totalPages = total == 0 ? 0 : (total + size - 1) / size;
        int from = Math.min((page - 1) * size, total);
        int to = Math.min(from + size, total);
        return new PageVO<>(List.copyOf(all.subList(from, to)), total, page, size, totalPages);
    }

    private String merge(BigFileSession session, Path chunks, Path merged) {
        MessageDigest md5 = newMd5();
        long total = 0;
        try (OutputStream out = Files.newOutputStream(merged,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            for (int index = 0; index < session.totalChunks(); index++) {
                try (InputStream in = Files.newInputStream(chunks.resolve(index + ".part"))) {
                    int read;
                    while ((read = in.read(buffer)) >= 0) {
                        out.write(buffer, 0, read);
                        md5.update(buffer, 0, read);
                        total += read;
                    }
                }
            }
        } catch (IOException e) {
            deleteQuietly(merged);
            throw new BizException(ErrorCode.IO_ERROR, "合并分片失败：" + e.getMessage());
        }
        if (total != session.size()) {
            deleteQuietly(merged);
            throw new BizException(ErrorCode.UPLOAD_INCOMPLETE,
                    "合并后大小不正确（应为 " + session.size() + "，实际 " + total + "）");
        }
        return HexFormat.of().formatHex(md5.digest());
    }

    private BigFileStatusVO describe(BigFileSession session) {
        Path chunks = chunksDir(session);
        List<Integer> uploaded = uploadedChunks(session, chunks);
        Set<Integer> uploadedSet = new HashSet<>(uploaded);
        List<Integer> missing = new ArrayList<>();
        for (int index = 0; index < session.totalChunks(); index++) {
            if (!uploadedSet.contains(index)) {
                missing.add(index);
            }
        }
        long receivedBytes = 0;
        for (int index : uploaded) {
            receivedBytes += sizeOf(chunks.resolve(index + ".part"));
        }
        return new BigFileStatusVO(session.uploadId(), session.fileName(), session.size(),
                session.chunkSize(), session.totalChunks(), session.md5(), session.bucket(),
                session.project(), List.copyOf(uploaded), List.copyOf(missing),
                uploaded.size(), receivedBytes, session.createdAt(), session.expiresAt());
    }

    private List<Integer> uploadedChunks(BigFileSession session, Path chunks) {
        if (!Files.isDirectory(chunks)) {
            return List.of();
        }
        List<Integer> indexes = new ArrayList<>();
        try (Stream<Path> stream = Files.list(chunks)) {
            stream.filter(Files::isRegularFile)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.matches("\\d+\\.part"))
                    .map(name -> name.substring(0, name.length() - ".part".length()))
                    .forEach(name -> {
                        try {
                            int index = Integer.parseInt(name);
                            if (index >= 0 && index < session.totalChunks()) {
                                indexes.add(index);
                            }
                        } catch (NumberFormatException ignored) {
                            // 非法文件名忽略
                        }
                    });
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "读取分片目录失败：" + e.getMessage());
        }
        indexes.sort(Integer::compareTo);
        return indexes;
    }

    private List<Integer> missingChunks(BigFileSession session) {
        Set<Integer> present = new HashSet<>(uploadedChunks(session, chunksDir(session)));
        List<Integer> missing = new ArrayList<>();
        for (int index = 0; index < session.totalChunks(); index++) {
            if (!present.contains(index)) {
                missing.add(index);
            }
        }
        return missing;
    }

    private long chunkSizeAt(BigFileSession session, int index) {
        if (index == session.totalChunks() - 1) {
            return session.size() - session.chunkSize() * (session.totalChunks() - 1L);
        }
        return session.chunkSize();
    }

    private BigFileSession load(String uploadId) {
        BigFileSession session = sessionRepository.load(uploadId);
        if (isExpired(session)) {
            throw new BizException(ErrorCode.UPLOAD_EXPIRED,
                    "上传会话已过期：" + uploadId + "（过期时间 " + session.expiresAt() + "）");
        }
        return session;
    }

    private void removeSession(String uploadId) {
        sessionRepository.delete(uploadId);
    }

    private boolean isExpired(BigFileSession session) {
        try {
            return LocalDateTime.parse(session.expiresAt()).isBefore(LocalDateTime.now());
        } catch (DateTimeParseException | NullPointerException e) {
            return true;
        }
    }

    private void cleanupExpired() {
        for (BigFileSession session : sessionRepository.list()) {
            if (isExpired(session)) {
                try {
                    removeSession(session.uploadId());
                } catch (RuntimeException ignored) {
                    // 继续清理其他会话
                }
                deleteSessionDirQuietly(paths.bigFileSessionDir(session.uploadId()));
            }
        }
    }

    private static MessageDigest newMd5() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 MD5", e);
        }
    }

    private Path chunksDir(BigFileSession session) {
        return paths.bigFileSessionDir(session.uploadId()).resolve(CHUNKS_DIR);
    }

    private static long sizeOf(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return 0;
        }
    }

    private void deleteRecursively(Path dir) {
        try {
            deleteRecursivelyOrThrow(dir);
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "清理上传会话失败：" + e.getMessage());
        }
    }

    private void deleteRecursivelyQuietly(Path dir) {
        try {
            deleteRecursivelyOrThrow(dir);
        } catch (IOException ignored) {
            // 清理失败不覆盖原始错误
        }
    }

    /** 完成/取消后删除会话目录，并移除变空的 temp/big-file/ 父目录。 */
    private void deleteSessionDir(Path dir) {
        deleteRecursively(dir);
        deleteBigFileRootIfEmpty();
    }

    private void deleteSessionDirQuietly(Path dir) {
        deleteRecursivelyQuietly(dir);
        deleteBigFileRootIfEmpty();
    }

    private void deleteBigFileRootIfEmpty() {
        Path root = paths.bigFileDir();
        try (Stream<Path> children = Files.list(root)) {
            if (children.findAny().isEmpty()) {
                Files.deleteIfExists(root);
            }
        } catch (IOException ignored) {
            // 父目录已不存在，或仍被其他会话使用
        }
    }

    private static void deleteRecursivelyOrThrow(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // 临时文件清理失败不影响结果
        }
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
}
