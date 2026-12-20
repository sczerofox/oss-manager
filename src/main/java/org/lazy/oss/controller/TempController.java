package org.lazy.oss.controller;

import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.service.AvatarService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 用户头像：
 *
 * <pre>
 * POST /api/temp/upload              需要令牌，multipart 字段 file，只接受图片；存到 temp/user_avatar.&lt;ext&gt;，覆盖旧头像
 * GET  /api/temp/preview/{fileName}  公开，无需令牌；内联预览 temp/ 下的头像图片
 * </pre>
 */
@RestController
@RequestMapping("/api/temp")
public class TempController {

    private final AvatarService avatarService;

    public TempController(AvatarService avatarService) {
        this.avatarService = avatarService;
    }

    /** 上传头像：只能传图片，替换 temp/ 中的旧图片，并把预览链接写入 user.json 的 avatar 字段。 */
    @PostMapping("/upload")
    public ApiResponse upload(@RequestParam(value = "file", required = false) MultipartFile file)
            throws IOException {
        if (file == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "缺少上传文件字段：file");
        }
        return ApiResponse.ok(avatarService.uploadAvatar(file.getInputStream(), file.getSize()));
    }

    /** 公开头像预览：直接返回图片字节流，不校验令牌。 */
    @GetMapping("/preview/{fileName}")
    public ResponseEntity<Resource> preview(@PathVariable String fileName) {
        AvatarService.AvatarImage image = avatarService.loadAvatar(fileName);
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(image.fileName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate")
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(image.contentType()))
                .contentLength(image.size())
                .body(new FileSystemResource(image.path()));
    }
}
