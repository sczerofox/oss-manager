package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.config.BaseUrlProvider;
import org.lazy.oss.data.vo.AvatarVO;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.entity.UserEntity;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.FileStorage;
import org.lazy.oss.io.repository.UserRepository;
import org.lazy.oss.service.AvatarService;
import org.lazy.oss.service.ConfigService;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 头像存储：temp/ 根目录只保留一张图片，固定基名 user_avatar，扩展名由真实图片内容决定。
 *
 * <p>上传流程：先写隐藏临时文件并校验图片 → 调用内部删除方法清掉 temp/ 下已有图片 →
 * 移动为 user_avatar.&lt;ext&gt; → 把公开预览链接写入 user.json 的 avatar 字段。</p>
 */
@Service
public class AvatarServiceImpl implements AvatarService {

    private static final String BASE_NAME = "user_avatar";
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final Pattern PREVIEW_NAME =
            Pattern.compile("^user_avatar\\.(png|jpg|jpeg|gif|webp|bmp)$");
    private static final List<String> IMAGE_EXTENSIONS =
            List.of(".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp");

    private final DataRootPaths paths;
    private final FileStorage storage;
    private final ConfigService configService;
    private final UserRepository userRepository;
    private final BaseUrlProvider urls;
    private final Object lock = new Object();

    public AvatarServiceImpl(DataRootPaths paths, FileStorage storage, ConfigService configService,
                             UserRepository userRepository, BaseUrlProvider urls) {
        this.paths = paths;
        this.storage = storage;
        this.configService = configService;
        this.userRepository = userRepository;
        this.urls = urls;
    }

    @Override
    public AvatarVO uploadAvatar(InputStream input, long declaredSize) {
        if (input == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "头像文件不能为空");
        }
        if (declaredSize <= 0) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "头像文件不能为空");
        }
        ConfigEntity config = configService.get();
        long maxBytes = config.maxUploadSize() > 0
                ? config.maxUploadSize() : ConfigEntity.DEFAULT_MAX_UPLOAD_SIZE;
        if (declaredSize > maxBytes) {
            throw new BizException(ErrorCode.SIZE_LIMIT_EXCEEDED,
                    "头像超过上传上限（" + declaredSize + " > " + maxBytes + " 字节）");
        }

        Path staging = paths.tempDir().resolve(".avatar-upload-" + UUID.randomUUID() + ".tmp");
        synchronized (lock) {
            try {
                ensureTempDir();
                long total = copyLimited(input, staging, maxBytes);
                if (total <= 0) {
                    throw new BizException(ErrorCode.INVALID_ARGUMENT, "头像文件不能为空");
                }
                ImageKind kind = detectImage(staging);

                // 内部删除：清掉 temp/ 根目录下已有图片（不存在也直接尝试删除），保证只剩一张
                deleteExistingImages();
                Path target = paths.tempFile(BASE_NAME + kind.extension());
                moveReplacing(staging, target);

                String avatarUrl = urls.baseUrl() + "/api/temp/preview/" + target.getFileName();
                UserEntity user = userRepository.load();
                userRepository.save(user.withAvatar(avatarUrl));
                return new AvatarVO(avatarUrl, target.getFileName().toString(),
                        kind.mimeType(), total, "头像上传成功");
            } finally {
                storage.deleteQuietly(staging);
            }
        }
    }

    @Override
    public AvatarImage loadAvatar(String fileName) {
        if (fileName == null || !PREVIEW_NAME.matcher(fileName).matches()) {
            throw new BizException(ErrorCode.NOT_FOUND, "头像图片不存在：" + fileName);
        }
        Path file;
        try {
            file = paths.tempFile(fileName);
        } catch (SecurityException e) {
            throw new BizException(ErrorCode.NOT_FOUND, "头像图片不存在：" + fileName);
        }
        if (!storage.exists(file)) {
            throw new BizException(ErrorCode.NOT_FOUND, "头像图片不存在：" + fileName);
        }
        try {
            return new AvatarImage(file, fileName, contentTypeOf(fileName).mimeType(), Files.size(file));
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "读取头像图片失败：" + e.getMessage());
        }
    }

    private void ensureTempDir() {
        try {
            Files.createDirectories(paths.tempDir());
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "创建 temp 目录失败：" + e.getMessage());
        }
    }

    private long copyLimited(InputStream input, Path staging, long maxBytes) {
        long total = 0;
        try (OutputStream out = Files.newOutputStream(staging,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                total += read;
                if (total > maxBytes) {
                    throw new BizException(ErrorCode.SIZE_LIMIT_EXCEEDED,
                            "头像超过上传上限（超过 " + maxBytes + " 字节）");
                }
                out.write(buffer, 0, read);
            }
            return total;
        } catch (BizException e) {
            throw e;
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "保存头像临时文件失败：" + e.getMessage());
        }
    }

    /**
     * 只按文件头识别真实图片，不信任文件名与 Content-Type。
     * png/jpg/gif/bmp 再用 ImageIO 解码确认；webp 标准 JDK 无解码器，按 RIFF/WEBP 魔数确认。
     */
    private ImageKind detectImage(Path file) {
        byte[] header;
        try (InputStream in = Files.newInputStream(file)) {
            header = in.readNBytes(12);
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "读取头像文件失败：" + e.getMessage());
        }
        ImageKind kind = matchKind(header);
        if (kind == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "只能上传图片文件（支持 png、jpg、gif、webp、bmp）");
        }
        if (kind != ImageKind.WEBP) {
            try {
                if (ImageIO.read(file.toFile()) == null) {
                    throw new BizException(ErrorCode.INVALID_ARGUMENT, "头像文件不是有效的图片");
                }
            } catch (IOException e) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT, "头像文件不是有效的图片");
            }
        }
        return kind;
    }

    private void deleteExistingImages() {
        if (!Files.isDirectory(paths.tempDir())) {
            return;
        }
        List<Path> images;
        try (Stream<Path> stream = Files.list(paths.tempDir())) {
            images = stream.filter(Files::isRegularFile)
                    .filter(path -> isImageFileName(path.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "读取 temp 目录失败：" + e.getMessage());
        }
        for (Path image : images) {
            storage.delete(image);
        }
        // 旧头像文件可能已被手动删除；仍对固定基名的候选路径执行一次“无论存在与否都删”
        for (String extension : IMAGE_EXTENSIONS) {
            storage.delete(paths.tempFile(BASE_NAME + extension));
        }
    }

    private static boolean isImageFileName(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.startsWith(BASE_NAME + ".")) {
            return true;
        }
        for (String extension : IMAGE_EXTENSIONS) {
            if (lower.endsWith(extension)) {
                return true;
            }
        }
        return false;
    }

    private void moveReplacing(Path source, Path target) {
        try {
            Files.createDirectories(target.getParent());
            try {
                Files.move(source, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "保存头像文件失败：" + target + "，" + e.getMessage());
        }
    }

    private static ImageKind matchKind(byte[] header) {
        if (header == null) {
            return null;
        }
        if (header.length >= 8
                && (header[0] & 0xFF) == 0x89 && header[1] == 0x50 && header[2] == 0x4E && header[3] == 0x47
                && header[4] == 0x0D && header[5] == 0x0A && header[6] == 0x1A && header[7] == 0x0A) {
            return ImageKind.PNG;
        }
        if (header.length >= 3
                && (header[0] & 0xFF) == 0xFF && (header[1] & 0xFF) == 0xD8 && (header[2] & 0xFF) == 0xFF) {
            return ImageKind.JPEG;
        }
        if (header.length >= 6 && header[0] == 'G' && header[1] == 'I' && header[2] == 'F'
                && header[3] == '8' && (header[4] == '7' || header[4] == '9') && header[5] == 'a') {
            return ImageKind.GIF;
        }
        if (header.length >= 12 && header[0] == 'R' && header[1] == 'I' && header[2] == 'F' && header[3] == 'F'
                && header[8] == 'W' && header[9] == 'E' && header[10] == 'B' && header[11] == 'P') {
            return ImageKind.WEBP;
        }
        if (header.length >= 2 && header[0] == 'B' && header[1] == 'M') {
            return ImageKind.BMP;
        }
        return null;
    }

    private static ImageKind contentTypeOf(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) {
            return ImageKind.PNG;
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return ImageKind.JPEG;
        }
        if (lower.endsWith(".gif")) {
            return ImageKind.GIF;
        }
        if (lower.endsWith(".webp")) {
            return ImageKind.WEBP;
        }
        return ImageKind.BMP;
    }

    private enum ImageKind {
        PNG(".png", "image/png"),
        JPEG(".jpg", "image/jpeg"),
        GIF(".gif", "image/gif"),
        WEBP(".webp", "image/webp"),
        BMP(".bmp", "image/bmp");

        private final String extension;
        private final String mimeType;

        ImageKind(String extension, String mimeType) {
            this.extension = extension;
            this.mimeType = mimeType;
        }

        public String extension() {
            return extension;
        }

        public String mimeType() {
            return mimeType;
        }
    }
}
