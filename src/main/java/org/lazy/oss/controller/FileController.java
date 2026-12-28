package org.lazy.oss.controller;

import jakarta.servlet.http.HttpServletResponse;
import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.config.RequestContext;
import org.lazy.oss.data.dto.DeleteFilesRequest;
import org.lazy.oss.data.dto.UploadUrlRequest;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.service.FileService;
import org.lazy.oss.util.FileTypeUtils;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * 文件接口，统一挂在 /api/file 下：
 *
 * <pre>
 * POST   /api/file/upload                     multipart，字段 file
 * POST   /api/file/upload-url                 JSON，服务端抓取 URL 后按普通文件入库
 * GET    /api/file/list?page=1&amp;size=10&amp;sort=name&amp;search=xxx
 * GET    /api/file/{file_id 或文件名}
 * GET    /api/file/preview/{file_id 或文件名}
 * GET    /api/file/download/{file_id 或文件名}
 * DELETE /api/file/delete/{file_id 或文件名}
 * POST   /api/file/delete-batch            JSON，批量软删除
 * </pre>
 */
@RestController
@RequestMapping("/api/file")
public class FileController {

    private final FileService fileService;

    public FileController(FileService fileService) {
        this.fileService = fileService;
    }

    /**
     * 基础上传：multipart/form-data，字段名 file；可选查询参数 project / name。
     * 目标 Bucket 固定为当前配置的 Bucket（请求里的 bucket 参数会被忽略）。
     */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse upload(@RequestPart("file") MultipartFile file,
                              @RequestParam(required = false) String project,
                              @RequestParam(required = false) String name) throws IOException {
        return ApiResponse.ok(fileService.upload(file.getInputStream(), file.getSize(),
                file.getOriginalFilename(), project, name));
    }

    /** URL 上传：JSON {url, file_name, extension}，目标固定为当前 Bucket + 当前 Project。 */
    @PostMapping("/upload-url")
    public ApiResponse uploadUrl(@RequestBody UploadUrlRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "请求体不能为空");
        }
        return ApiResponse.ok(fileService.uploadUrl(request.url(), request.fileName(),
                request.extension()));
    }

    /** 只列当前 Bucket + 当前 Project 下的文件；sort=name/size/id，search 匹配文件名或 file_id。 */
    @GetMapping("/list")
    public ApiResponse list(@RequestParam(defaultValue = "1") int page,
                            @RequestParam(defaultValue = "10") int size,
                            @RequestParam(required = false) String sort,
                            @RequestParam(required = false) String search) {
        return ApiResponse.ok(fileService.list(page, size, sort, search));
    }

    /**
     * 预览：图片/文本/PDF 直接内联；视频/音频支持 Range（206），浏览器可拖动进度条。
     */
    @GetMapping("/preview/{identifier}")
    public void preview(@PathVariable String identifier,
                        @RequestParam(required = false) String bucket,
                        @RequestParam(required = false) String project,
                        @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader,
                        HttpServletResponse response) throws IOException {
        applyQueryContext(bucket, project);
        FileService.Download download = fileService.download(identifier);
        String fileName = download.record().fileName();
        String mime = FileTypeUtils.mimeTypeOf(fileName);
        if (mime == null) {
            throw new BizException(ErrorCode.PREVIEW_UNSUPPORTED,
                    "该文件类型不支持预览：" + FileTypeUtils.extensionOf(fileName));
        }
        ContentDisposition disposition = ContentDisposition.inline()
                .filename(fileName, StandardCharsets.UTF_8)
                .build();
        long size = Files.size(download.path());
        response.setContentType(mime);
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, disposition.toString());
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");

        if (rangeHeader == null || rangeHeader.isBlank()) {
            response.setContentLengthLong(size);
            Files.copy(download.path(), response.getOutputStream());
            return;
        }

        long start;
        long end;
        try {
            List<HttpRange> ranges = HttpRange.parseRanges(rangeHeader);
            if (ranges.isEmpty()) {
                throw new IllegalArgumentException("empty range");
            }
            HttpRange range = ranges.get(0);
            start = range.getRangeStart(size);
            end = range.getRangeEnd(size);
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "Range 请求头无效：" + rangeHeader);
        }
        if (start >= size || start > end) {
            response.setStatus(HttpServletResponse.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
            response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + size);
            return;
        }

        long length = end - start + 1;
        response.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
        response.setHeader(HttpHeaders.CONTENT_RANGE,
                "bytes " + start + "-" + end + "/" + size);
        response.setContentLengthLong(length);
        copyRange(download.path(), start, length, response.getOutputStream());
    }

    private void copyRange(java.nio.file.Path path, long start, long length, OutputStream out)
            throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            file.seek(start);
            byte[] buffer = new byte[8192];
            long remaining = length;
            while (remaining > 0) {
                int read = file.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (read < 0) {
                    break;
                }
                out.write(buffer, 0, read);
                remaining -= read;
            }
        }
    }

    @GetMapping("/download/{identifier}")
    public ResponseEntity<Resource> download(@PathVariable String identifier,
                                             @RequestParam(required = false) String bucket,
                                             @RequestParam(required = false) String project) {
        applyQueryContext(bucket, project);
        FileService.Download download = fileService.download(identifier);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(download.record().fileName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(download.record().size())
                .body(new FileSystemResource(download.path()));
    }

    /** 软删除：文件移入 trash/.files/&lt;bucket&gt;/&lt;project&gt;/&lt;file_id&gt;/，记录置 is_trash。 */
    @DeleteMapping("/delete/{identifier}")
    public ApiResponse delete(@PathVariable String identifier) {
        return ApiResponse.ok(fileService.delete(identifier));
    }

    /** 批量软删除：body 中 identifiers 可同时使用 file_id 和文件名；逐项返回成功与失败。 */
    @PostMapping("/delete-batch")
    public ApiResponse deleteBatch(@RequestBody DeleteFilesRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "请求体不能为空");
        }
        return ApiResponse.ok(fileService.deleteBatch(request.identifiers()));
    }

    /** 文件信息。 */
    @GetMapping("/info/{identifier}")
    public ApiResponse info(@PathVariable String identifier) {
        return ApiResponse.ok(fileService.get(identifier));
    }

    /** 预览/下载链接上的可选 bucket/project 参数：覆盖请求上下文，便于脱离请求头直接打开链接。 */
    private static void applyQueryContext(String bucket, String project) {
        if (bucket != null && !bucket.isBlank()) {
            RequestContext.set(bucket.trim(), project == null ? "" : project.trim());
        } else if (project != null && !project.isBlank() && RequestContext.active()) {
            RequestContext.set(RequestContext.bucket(), project.trim());
        }
    }
}
