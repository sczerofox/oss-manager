package org.lazy.oss.controller;

import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.data.dto.BigFileInitRequest;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.service.BigFileService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * 大文件分片上传，统一挂在 /api/big-file 下：
 *
 * <pre>
 * POST   /api/big-file/init                       初始化会话
 * POST   /api/big-file/chunk/{upload_id}/{index}  multipart，字段 file
 * GET    /api/big-file/status/{upload_id}
 * POST   /api/big-file/complete/{upload_id}
 * DELETE /api/big-file/abort/{upload_id}?force=true&amp;time=...
 * GET    /api/big-file/list?page=1&amp;size=10&amp;sort=name&amp;search=xxx   已完成的大文件
 * GET    /api/big-file/sessions?page=1&amp;size=10   进行中的会话
 * </pre>
 */
@RestController
@RequestMapping("/api/big-file")
public class BigFileController {

    private final BigFileService bigFileService;

    public BigFileController(BigFileService bigFileService) {
        this.bigFileService = bigFileService;
    }

    /** 初始化：body 中 fileName、size 必填；bucket/project 为空时用当前上下文。 */
    @PostMapping("/init")
    public ApiResponse init(@RequestBody BigFileInitRequest request) {
        return ApiResponse.ok(bigFileService.init(request));
    }

    /** 上传一个分片；index 从 0 开始，大小必须等于 init 返回的 chunk_size（最后一片除外）。 */
    @PostMapping(value = "/chunk/{uploadId}/{index}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse chunk(@PathVariable String uploadId,
                             @PathVariable int index,
                             @RequestPart("file") MultipartFile file) throws IOException {
        return ApiResponse.ok(bigFileService.uploadChunk(uploadId, index,
                file.getInputStream(), file.getSize()));
    }

    @GetMapping("/status/{uploadId}")
    public ApiResponse status(@PathVariable String uploadId) {
        return ApiResponse.ok(bigFileService.status(uploadId));
    }

    /** 合并全部分片、校验 MD5，然后写入 repository/ 与 big-file.json。 */
    @PostMapping("/complete/{uploadId}")
    public ApiResponse complete(@PathVariable String uploadId) {
        return ApiResponse.ok(bigFileService.complete(uploadId));
    }

    /** 取消并删除会话及已上传分片；必须 force=true，time 用于与删除接口保持一致。 */
    @DeleteMapping("/abort/{uploadId}")
    public ApiResponse abort(@PathVariable String uploadId,
                             @RequestParam(defaultValue = "false") boolean force,
                             @RequestParam String time) {
        if (!force) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "取消上传需要 force=true");
        }
        return ApiResponse.ok(bigFileService.abort(uploadId, true));
    }

    @GetMapping("/list")
    public ApiResponse list(@RequestParam(defaultValue = "1") int page,
                            @RequestParam(defaultValue = "10") int size,
                            @RequestParam(required = false) String sort,
                            @RequestParam(required = false) String search) {
        return ApiResponse.ok(bigFileService.list(page, size, sort, search));
    }

    @GetMapping("/sessions")
    public ApiResponse sessions(@RequestParam(defaultValue = "1") int page,
                                @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(bigFileService.sessions(page, size));
    }
}
