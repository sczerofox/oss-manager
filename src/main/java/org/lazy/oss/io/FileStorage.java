package org.lazy.oss.io;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * 文件内容层面的读写：接收上传到 temp/、边写边算 MD5、入库移动、清理临时文件。
 * 只负责“字节”，不认识 file.json 或业务规则。
 */
@Component
public class FileStorage {

    private static final int BUFFER_SIZE = 64 * 1024;

    private final DataRootPaths paths;

    public FileStorage(DataRootPaths paths) {
        this.paths = paths;
    }

    public record StoredFile(Path path, long size, String md5) {
    }

    /** 把输入流落到 temp/，超过 maxBytes 立即中止并删除临时文件。 */
    public StoredFile store(InputStream input, long maxBytes) {
        Path temp = paths.tempDir().resolve("upload-" + UUID.randomUUID() + ".part");
        MessageDigest md5 = newMd5();
        long total = 0;
        try {
            Files.createDirectories(paths.tempDir());
            try (OutputStream out = Files.newOutputStream(temp,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    total += read;
                    if (total > maxBytes) {
                        throw new BizException(ErrorCode.SIZE_LIMIT_EXCEEDED,
                                "文件超过上传上限（" + total + " > " + maxBytes + " 字节）");
                    }
                    out.write(buffer, 0, read);
                    md5.update(buffer, 0, read);
                }
            }
            return new StoredFile(temp, total, HexFormat.of().formatHex(md5.digest()));
        } catch (BizException e) {
            deleteQuietly(temp);
            throw e;
        } catch (IOException e) {
            deleteQuietly(temp);
            throw new BizException(ErrorCode.IO_ERROR, "保存上传临时文件失败：" + e.getMessage());
        }
    }

    /** 入库：目标已存在时失败（不覆盖）。 */
    public void move(Path source, Path target) {
        try {
            Files.createDirectories(target.getParent());
            try {
                Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(source, target);
            }
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "移动文件失败：" + target + "，" + e.getMessage());
        }
    }

    /** 内部删除：不存在也直接删（deleteIfExists），删除失败按磁盘 IO 错误抛出。 */
    public void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "删除文件失败：" + file + "，" + e.getMessage());
        }
    }

    public void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // 临时文件清不掉不影响结果
        }
    }

    public boolean exists(Path file) {
        return file != null && Files.isRegularFile(file);
    }

    private static MessageDigest newMd5() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("当前 JDK 不支持 MD5", e);
        }
    }
}
