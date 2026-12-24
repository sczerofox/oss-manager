package org.lazy.oss.controller;

import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.data.dto.VerifyPasswordRequest;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.service.ConsistencyService;
import org.lazy.oss.service.LinkConsistencyService;
import org.lazy.oss.service.SystemService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 服务与数据根状态：给 start.bat 之后的首次自检用。 */
@RestController
@RequestMapping("/api/system")
public class SystemController {

    private final SystemService systemService;
    private final ConsistencyService consistencyService;
    private final LinkConsistencyService linkConsistencyService;

    public SystemController(SystemService systemService, ConsistencyService consistencyService,
                            LinkConsistencyService linkConsistencyService) {
        this.systemService = systemService;
        this.consistencyService = consistencyService;
        this.linkConsistencyService = linkConsistencyService;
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

    /** 只读链接一致性检查：比对持久化链接（当前为头像）与当前访问前缀。 */
    @GetMapping("/link-consistency")
    public ApiResponse linkConsistency() {
        return ApiResponse.ok(linkConsistencyService.check());
    }

    /** 口令确认后，把持久化链接的访问前缀批量改为当前监听地址对应的 base_url。 */
    @PostMapping("/link-consistency/repair")
    public ApiResponse repairLinkConsistency(@RequestBody(required = false) VerifyPasswordRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "请求体不能为空");
        }
        return ApiResponse.ok(linkConsistencyService.repair(request.password()));
    }
}
