package org.lazy.oss.controller;

import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.data.dto.CreateBucketRequest;
import org.lazy.oss.service.BucketService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Bucket：默认库（repository/）下的顶层桶。
 *
 * <pre>
 * GET    /api/bucket/list?page=1&amp;size=10
 * POST   /api/bucket/add              {"name":"work"}
 * GET    /api/bucket/{name}
 * POST   /api/bucket/use/{name}
 * DELETE /api/bucket/delete/{name}?force=true
 * </pre>
 */
@RestController
@RequestMapping("/api/bucket")
public class BucketController {

    private final BucketService bucketService;

    public BucketController(BucketService bucketService) {
        this.bucketService = bucketService;
    }

    @GetMapping("/list")
    public ApiResponse list(@RequestParam(defaultValue = "1") int page,
                            @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(bucketService.list(page, size));
    }

    @PostMapping("/add")
    public ApiResponse add(@RequestBody CreateBucketRequest request) {
        return ApiResponse.ok(bucketService.create(request.name()));
    }

    /** 桶信息。 */
    @GetMapping("/info/{name}")
    public ApiResponse info(@PathVariable String name) {
        return ApiResponse.ok(bucketService.get(name));
    }

    @PostMapping("/use/{name}")
    public ApiResponse use(@PathVariable String name) {
        return ApiResponse.ok(bucketService.use(name));
    }

    /** 删除到回收站；非空桶需要 force=true。 */
    @DeleteMapping("/delete/{name}")
    public ApiResponse delete(@PathVariable String name,
                              @RequestParam(defaultValue = "false") boolean force,
                              @RequestParam String time) {
        return ApiResponse.ok(bucketService.delete(name, force));
    }
}
