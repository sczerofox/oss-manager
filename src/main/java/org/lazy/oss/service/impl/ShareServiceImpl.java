package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.config.BaseUrlProvider;
import org.lazy.oss.data.dto.CreateShareRequest;
import org.lazy.oss.data.vo.FileVO;
import org.lazy.oss.data.vo.PageVO;
import org.lazy.oss.data.vo.ShareCreateVO;
import org.lazy.oss.data.vo.ShareDeleteVO;
import org.lazy.oss.data.vo.ShareVO;
import org.lazy.oss.entity.FileRecord;
import org.lazy.oss.entity.ShareIndex;
import org.lazy.oss.entity.ShareRecord;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.repository.ShareRepository;
import org.lazy.oss.service.FileService;
import org.lazy.oss.service.ShareService;
import org.lazy.oss.util.FileTypeUtils;
import org.lazy.oss.util.IdUtils;
import org.lazy.oss.util.TimeUtils;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 分享链接：share.json 是唯一索引，公开下载走 /api/share/s/{token}。 */
@Service
public class ShareServiceImpl implements ShareService {

    private final ShareRepository shareRepository;
    private final FileService fileService;
    private final DataRootPaths paths;
    private final BaseUrlProvider urls;

    private final Object lock = new Object();

    public ShareServiceImpl(ShareRepository shareRepository, FileService fileService,
                            DataRootPaths paths, BaseUrlProvider urls) {
        this.shareRepository = shareRepository;
        this.fileService = fileService;
        this.paths = paths;
        this.urls = urls;
    }

    @Override
    public ShareCreateVO create(CreateShareRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "请求体不能为空");
        }
        String identifier = request.fileId() != null && !request.fileId().isBlank()
                ? request.fileId().trim()
                : (request.fileName() == null ? "" : request.fileName().trim());
        if (identifier.isBlank()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "file_id 和 file_name 至少要填一个");
        }

        int expireDays = request.expireDays() == null ? 7 : request.expireDays();
        if (expireDays < 0 || expireDays > 3650) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "expire_days 必须在 0～3650 之间（0 表示永久）");
        }
        int maxDownloads = request.maxDownloads() == null ? 0 : request.maxDownloads();
        if (maxDownloads < 0) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "max_downloads 不能为负数（0 表示不限次数）");
        }

        FileVO file = fileService.get(identifier);

        synchronized (lock) {
            ShareIndex index = shareRepository.load();
            List<ShareRecord> records = new ArrayList<>(index.shares());
            String shareId = IdUtils.nextShareId(index);
            String token = uniqueToken(records);
            String now = TimeUtils.nowIso();
            String expireTime = expireDays == 0 ? "" : TimeUtils.plusDaysIso(expireDays);

            ShareRecord record = new ShareRecord(shareId, token, file.fileId(), file.fileName(),
                    file.bucket(), file.project(), file.size(), file.md5(), file.extension(),
                    file.fileType(), maxDownloads, 0, expireTime, true, now, "");
            records.add(record);
            shareRepository.save(new ShareIndex(1, shareId, records));

            return new ShareCreateVO(shareId, token, shareUrl(token), file.fileId(), file.fileName(),
                    expireTime, maxDownloads, "分享链接已创建：" + file.fileName());
        }
    }

    @Override
    public PageVO<ShareVO> list(int page, int size) {
        List<ShareVO> all = shareRepository.load().shares().stream()
                .filter(ShareRecord::isValid)
                .sorted(Comparator.comparing(ShareRecord::createdAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(this::toVO)
                .toList();
        return page(all, page, size);
    }

    @Override
    public ShareVO info(String shareId) {
        return toVO(requireShare(shareId));
    }

    @Override
    public ShareDeleteVO delete(String shareId, boolean force) {
        if (!force) {
            throw new BizException(ErrorCode.CONFIRM_REQUIRED,
                    "删除分享不可撤销，需要确认（force=true）");
        }
        synchronized (lock) {
            ShareRecord record = requireShare(shareId);
            ShareIndex index = shareRepository.load();
            List<ShareRecord> records = new ArrayList<>(index.shares());
            ShareRecord disabled = new ShareRecord(record.shareId(), record.token(), record.fileId(),
                    record.fileName(), record.bucket(), record.project(), record.size(), record.md5(),
                    record.extension(), record.fileType(), record.maxDownloadCount(),
                    record.downloadCount(), record.expireTime(), false, record.createdAt(),
                    record.lastDownloadAt());
            records.replaceAll(item -> item.shareId().equals(record.shareId()) ? disabled : item);
            shareRepository.save(new ShareIndex(1, index.lastId(), records));
            return new ShareDeleteVO(record.shareId(), record.fileName(), false,
                    "已删除：分享 --- " + record.fileName());
        }
    }

    @Override
    public Download download(String token) {
        synchronized (lock) {
            ShareRecord record = shareRepository.load().shares().stream()
                    .filter(item -> item.token().equalsIgnoreCase(token))
                    .findFirst()
                    .orElseThrow(() -> new BizException(ErrorCode.SHARE_NOT_FOUND,
                            "分享链接不存在或已失效"));
            if (!record.isValid()) {
                throw new BizException(ErrorCode.SHARE_NOT_FOUND, "分享链接不存在或已失效");
            }
            if (expired(record.expireTime())) {
                throw new BizException(ErrorCode.SHARE_EXPIRED, "分享链接已过期");
            }
            if (record.maxDownloadCount() > 0
                    && record.downloadCount() >= record.maxDownloadCount()) {
                throw new BizException(ErrorCode.SHARE_LIMIT_EXCEEDED, "分享下载次数已用完");
            }

            FileRecord file = fileService.findRecord(record.fileId());
            Path path = paths.file(file.bucket(), file.project(), file.fileName());
            if (!Files.isRegularFile(path)) {
                throw new BizException(ErrorCode.NOT_FOUND,
                        "文件数据缺失：" + record.fileName());
            }

            ShareIndex index = shareRepository.load();
            List<ShareRecord> records = new ArrayList<>(index.shares());
            ShareRecord downloaded = new ShareRecord(record.shareId(), record.token(), record.fileId(),
                    record.fileName(), record.bucket(), record.project(), record.size(), record.md5(),
                    record.extension(), record.fileType(), record.maxDownloadCount(),
                    record.downloadCount() + 1, record.expireTime(), record.isValid(),
                    record.createdAt(), TimeUtils.nowIso());
            records.replaceAll(item -> item.shareId().equals(record.shareId()) ? downloaded : item);
            shareRepository.save(new ShareIndex(1, index.lastId(), records));

            String mime = FileTypeUtils.mimeTypeOf(record.fileName());
            return new Download(record.fileName(), path,
                    mime == null ? "application/octet-stream" : mime, file.size());
        }
    }

    private ShareRecord requireShare(String shareId) {
        if (shareId == null || shareId.isBlank()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "share_id 不能为空");
        }
        return shareRepository.load().shares().stream()
                .filter(item -> item.shareId().equalsIgnoreCase(shareId))
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.SHARE_NOT_FOUND,
                        "分享链接不存在或已失效：" + shareId));
    }

    private boolean expired(String expireTime) {
        if (expireTime == null || expireTime.isBlank()) {
            return false;
        }
        try {
            return LocalDateTime.parse(expireTime).isBefore(LocalDateTime.now());
        } catch (RuntimeException e) {
            return true;
        }
    }

    private String uniqueToken(List<ShareRecord> records) {
        while (true) {
            String token = IdUtils.token();
            boolean exists = records.stream().anyMatch(item -> item.token().equalsIgnoreCase(token));
            if (!exists) {
                return token;
            }
        }
    }

    private String shareUrl(String token) {
        return urls.baseUrl() + "/api/share/s/" + token;
    }

    private ShareVO toVO(ShareRecord record) {
        return new ShareVO(record.shareId(), record.token(), shareUrl(record.token()),
                record.fileId(), record.fileName(), record.bucket(), record.project(),
                record.size(), record.expireTime(), record.maxDownloadCount(),
                record.downloadCount(), record.isValid(), record.createdAt(),
                record.lastDownloadAt());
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
}
