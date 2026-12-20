package org.lazy.oss.controller;

import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.data.dto.CreateProjectRequest;
import org.lazy.oss.service.ProjectService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Project：当前 Bucket 内的项目。
 *
 * <pre>
 * GET    /api/project/list?page=1&amp;size=10
 * POST   /api/project/add             {"name":"banner"}
 * GET    /api/project/{name}
 * POST   /api/project/use/{name}
 * DELETE /api/project/delete/{name}?force=true
 * </pre>
 *
 * 没有当前 Bucket 时统一返回 OSS-305。
 */
@RestController
@RequestMapping("/api/project")
public class ProjectController {

    private final ProjectService projectService;

    public ProjectController(ProjectService projectService) {
        this.projectService = projectService;
    }

    @GetMapping("/list")
    public ApiResponse list(@RequestParam(defaultValue = "1") int page,
                            @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.ok(projectService.list(page, size));
    }

    @PostMapping("/add")
    public ApiResponse add(@RequestBody CreateProjectRequest request) {
        return ApiResponse.ok(projectService.create(request.name()));
    }

    /** 项目信息。 */
    @GetMapping("/info/{name}")
    public ApiResponse info(@PathVariable String name) {
        return ApiResponse.ok(projectService.get(name));
    }

    @PostMapping("/use/{name}")
    public ApiResponse use(@PathVariable String name) {
        return ApiResponse.ok(projectService.use(name));
    }

    /** 删除到回收站；非空项目需要 force=true。 */
    @DeleteMapping("/delete/{name}")
    public ApiResponse delete(@PathVariable String name,
                              @RequestParam(defaultValue = "false") boolean force,
                              @RequestParam String time) {
        return ApiResponse.ok(projectService.delete(name, force));
    }
}
