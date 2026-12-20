package org.lazy.oss.controller;

import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.service.TrashService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 回收站（桶级 / 项目级 / 文件级）：
 *
 * <pre>
 * GET    /api/trash/list?page=1&amp;size=10
 * GET    /api/trash/{identifier}
 * POST   /api/trash/restore/{identifier}?force=true
 * DELETE /api/trash/delete/{file_id}?force=true
 * DELETE /api/trash/empty?force=true
 * </pre>
 *
 * 恢复的解析优先级：桶 &gt; 项目 &gt; 文件；桶/项目必须 force=true。
 */
@RestController
@RequestMapping("/api/trash")
public class TrashController {

    private final TrashService trashService;

    public TrashController(TrashService trashService) {
        this.trashService = trashService;
    }

    @GetMapping("/list")
    public ApiResponse list(@RequestParam(defaultValue = "1") int page,
                            @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(trashService.list(page, size));
    }

    /** 回收站条目信息。 */
    @GetMapping("/info/{trashId}")
    public ApiResponse info(@PathVariable String trashId) {
        return ApiResponse.ok(trashService.get(trashId));
    }

    /** 恢复：桶/项目需要 force=true；文件不需要。目标已有的同名文件会被覆盖。 */
    @PostMapping("/restore/{identifier}")
    public ApiResponse restore(@PathVariable String identifier,
                               @RequestParam(defaultValue = "false") boolean force) {
        return ApiResponse.ok(trashService.restore(identifier, force));
    }

    /** 永久删除文件级条目；必须 force=true。 */
    @DeleteMapping("/delete/{fileId}")
    public ApiResponse delete(@PathVariable String fileId,
                              @RequestParam(defaultValue = "false") boolean force,
                              @RequestParam String time) {
        return ApiResponse.ok(trashService.delete(fileId, force));
    }

    /**
     * 清空回收站；必须 force=true。
     * DELETE 是规范方法；GET 作为浏览器/Postman 直连调试的别名，同样会执行清空。
     */
    @RequestMapping(value = "/empty", method = {RequestMethod.DELETE, RequestMethod.GET})
    public ApiResponse empty(@RequestParam(defaultValue = "false") boolean force,
                             @RequestParam String time) {
        return ApiResponse.ok(trashService.empty(force));
    }
}
