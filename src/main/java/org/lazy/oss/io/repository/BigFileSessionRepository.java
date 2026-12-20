package org.lazy.oss.io.repository;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.common.log.Log;
import org.lazy.oss.entity.BigFileSession;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.JsonStorage;
import org.slf4j.Logger;
import org.springframework.stereotype.Repository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 上传会话的读写：temp/big-file/&lt;upload_id&gt;/session.json。
 *
 * <p>会话只活在临时目录里，不进入 data/big-file.json；服务重启后仍可通过目录扫描恢复。</p>
 */
@Repository
public class BigFileSessionRepository {

    private static final Logger log = Log.get(BigFileSessionRepository.class);
    private static final Pattern UPLOAD_ID = Pattern.compile("big-[0-9a-f]{32}");

    private final JsonStorage storage;
    private final DataRootPaths paths;

    public BigFileSessionRepository(JsonStorage storage, DataRootPaths paths) {
        this.storage = storage;
        this.paths = paths;
    }

    public BigFileSession load(String uploadId) {
        if (uploadId == null || !UPLOAD_ID.matcher(uploadId).matches()) {
            throw new BizException(ErrorCode.UPLOAD_NOT_FOUND, "上传会话不存在：" + uploadId);
        }
        Path file = paths.bigFileSessionFile(uploadId);
        if (!Files.exists(file)) {
            throw new BizException(ErrorCode.UPLOAD_NOT_FOUND, "上传会话不存在：" + uploadId);
        }
        return storage.read(file, BigFileSession.class);
    }

    public void save(BigFileSession session) {
        storage.write(paths.bigFileSessionFile(session.uploadId()), session);
    }

    public void delete(String uploadId) {
        try {
            Files.deleteIfExists(paths.bigFileSessionFile(uploadId));
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "删除上传会话失败：" + e.getMessage());
        }
    }

    /** 扫描 temp/big-file/ 下的全部会话；损坏的会话跳过并记日志。 */
    public List<BigFileSession> list() {
        Path root = paths.bigFileDir();
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        List<BigFileSession> sessions = new ArrayList<>();
        try (Stream<Path> stream = Files.list(root)) {
            List<Path> dirs = stream.filter(Files::isDirectory).toList();
            for (Path dir : dirs) {
                String uploadId = dir.getFileName().toString();
                if (!UPLOAD_ID.matcher(uploadId).matches()
                        || !Files.isRegularFile(paths.bigFileSessionFile(uploadId))) {
                    continue;
                }
                try {
                    sessions.add(storage.read(paths.bigFileSessionFile(uploadId), BigFileSession.class));
                } catch (RuntimeException e) {
                    log.warn("跳过损坏的上传会话：{}，{}", uploadId, e.getMessage());
                }
            }
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "读取上传会话目录失败：" + e.getMessage());
        }
        sessions.sort(Comparator.comparing(BigFileSession::createdAt,
                Comparator.nullsLast(Comparator.reverseOrder())));
        return sessions;
    }

    public int count() {
        return list().size();
    }
}
