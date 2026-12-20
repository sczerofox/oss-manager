package org.lazy.oss.controller;

import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.service.ConsistencyService;
import org.lazy.oss.service.SystemService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 服务与数据根状态：给 start.bat 之后的首次自检用。 */
@RestController
@RequestMapping("/api/system")
public class SystemController {

    private final SystemService systemService;
    private final ConsistencyService consistencyService;

    public SystemController(SystemService systemService, ConsistencyService consistencyService) {
        this.systemService = systemService;
        this.consistencyService = consistencyService;
    }

    /** 存活探测：只回固定文案，不读数据根。 */
    @GetMapping("/ping")
    public ApiResponse ping() {
        return ApiResponse.ok("服务正常");
    }

    @GetMapping("/status")
    public ApiResponse status() {
        return ApiResponse.ok(systemService.status());
    }

    /** 只读数据一致性检查；发现异常也只报告，不删除文件、不修改 JSON。 */
    @GetMapping("/consistency")
    public ApiResponse consistency() {
        return ApiResponse.ok(consistencyService.check());
    }
}
