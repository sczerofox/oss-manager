package org.lazy.oss.controller;

import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.data.dto.CreateShareRequest;
import org.lazy.oss.service.ShareService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 分享链接：
 *
 * <pre>
 * POST   /api/share/add              {"file_id":"...","expire_days":7,"max_downloads":10}
 * GET    /api/share/list?page=1&amp;size=10
 * GET    /api/share/info/{share_id}
 * DELETE /api/share/delete/{share_id}?force=true&amp;time=...
 * GET    /api/share/s/{token}        公开下载
 * </pre>
 */
@RestController
public class ShareController {

    private final ShareService shareService;

    public ShareController(ShareService shareService) {
        this.shareService = shareService;
    }

    @PostMapping("/api/share/add")
    public ApiResponse add(@RequestBody CreateShareRequest request) {
        return ApiResponse.ok(shareService.create(request));
    }

    @GetMapping("/api/share/list")
    public ApiResponse list(@RequestParam(defaultValue = "1") int page,
                            @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(shareService.list(page, size));
    }

    @GetMapping("/api/share/info/{shareId}")
    public ApiResponse info(@PathVariable String shareId) {
        return ApiResponse.ok(shareService.info(shareId));
    }

    @DeleteMapping("/api/share/delete/{shareId}")
    public ApiResponse delete(@PathVariable String shareId,
                              @RequestParam(defaultValue = "false") boolean force,
                              @RequestParam String time) {
        return ApiResponse.ok(shareService.delete(shareId, force));
    }

    /** 公开下载：不校验登录，只校验 token、有效期和下载次数。 */
    @GetMapping("/api/share/s/{token}")
    public ResponseEntity<Resource> download(@PathVariable String token) {
        ShareService.Download download = shareService.download(token);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(download.fileName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.parseMediaType(download.mimeType()))
                .contentLength(download.size())
                .body(new FileSystemResource(download.path()));
    }
}
