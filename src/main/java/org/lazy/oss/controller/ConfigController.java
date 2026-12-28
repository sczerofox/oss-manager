package org.lazy.oss.controller;

import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.config.RequestContext;
import org.lazy.oss.data.dto.UpdateConfigRequest;
import org.lazy.oss.data.dto.UpdateCurrentRequest;
import org.lazy.oss.data.dto.UpdateMaxUploadSizeRequest;
import org.lazy.oss.data.dto.UpdateServerConfigRequest;
import org.lazy.oss.data.dto.UpdateTokenTtlRequest;
import org.lazy.oss.data.vo.ServerConfigVO;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.RepositoryScanner;
import org.lazy.oss.service.ConfigService;
import org.lazy.oss.service.ServerConfigService;
import org.lazy.oss.util.SizeUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 配置读取与「当前上下文」切换（写 config.json + 同步 user.json 快照）。 */
@RestController
@RequestMapping("/api/config")
public class ConfigController {

    private final ConfigService configService;
    private final ServerConfigService serverConfigService;
    private final RepositoryScanner scanner;

    public ConfigController(ConfigService configService,
                            ServerConfigService serverConfigService,
                            RepositoryScanner scanner) {
        this.configService = configService;
        this.serverConfigService = serverConfigService;
        this.scanner = scanner;
    }

    @GetMapping
    public ApiResponse get() {
        return ApiResponse.ok(configService.get());
    }

    /** 通用修改 config.json：部分更新，至少提供一个可修改字段；未提供的字段保持不变。 */
    @PutMapping
    public ApiResponse update(@RequestBody(required = false) UpdateConfigRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "请求体不能为空");
        }
        if (RequestContext.active() && (request.currentBucket() != null || request.currentProject() != null)) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "携带客户端上下文请求头时不能修改全局当前 Bucket / Project");
        }
        String bucket = null;
        if (request.currentBucket() != null && !request.currentBucket().isBlank()) {
            bucket = scanner.canonicalBucket(request.currentBucket()).orElseThrow(() ->
                    new BizException(ErrorCode.BUCKET_NOT_FOUND, "Bucket 不存在：" + request.currentBucket()));
        }
        String project = null;
        if (request.currentProject() != null) {
            if (request.currentProject().isBlank()) {
                project = "";
            } else {
                String probeBucket = bucket != null ? bucket : configService.get().currentBucket();
                project = scanner.canonicalProject(probeBucket, request.currentProject()).orElseThrow(() ->
                        new BizException(ErrorCode.PROJECT_NOT_FOUND,
                                "Project 不存在：" + request.currentProject()));
            }
        }
        return ApiResponse.ok(configService.update(request, bucket, project));
    }

    @PutMapping("/current")
    public ApiResponse updateCurrent(@RequestBody UpdateCurrentRequest request) {
        if (RequestContext.active()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "携带客户端上下文请求头时不能修改全局当前 Bucket / Project");
        }
        String bucket = null;
        if (request.bucket() != null && !request.bucket().isBlank()) {
            bucket = scanner.canonicalBucket(request.bucket()).orElseThrow(() ->
                    new BizException(ErrorCode.BUCKET_NOT_FOUND, "Bucket 不存在：" + request.bucket()));
        }

        String project = null;
        if (request.project() != null) {
            if (request.project().isBlank()) {
                project = "";
            } else {
                String probeBucket = bucket != null ? bucket : configService.get().currentBucket();
                project = scanner.canonicalProject(probeBucket, request.project()).orElseThrow(() ->
                        new BizException(ErrorCode.PROJECT_NOT_FOUND, "Project 不存在：" + request.project()));
            }
        }

        ConfigEntity updated = configService.updateCurrent(bucket, project);
        return ApiResponse.ok(updated);
    }

    @PutMapping("/token-ttl")
    public ApiResponse updateTokenTtl(@RequestBody UpdateTokenTtlRequest request) {
        if (request == null || request.tokenTtlSeconds() == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "token_ttl_seconds 不能为空");
        }
        return ApiResponse.ok(configService.updateTokenTtl(request.tokenTtlSeconds()));
    }

    @PutMapping("/max-upload-size")
    public ApiResponse updateMaxUploadSize(@RequestBody UpdateMaxUploadSizeRequest request) {
        long bytes = SizeUtils.parseUploadSize(request == null ? null : request.maxUploadSize());
        return ApiResponse.ok(configService.updateMaxUploadSize(bytes));
    }

    @GetMapping("/server")
    public ApiResponse getServer() {
        return ApiResponse.ok(serverConfigService.get());
    }

    @PutMapping("/server")
    public ApiResponse updateServer(@RequestBody(required = false) UpdateServerConfigRequest request) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "enabled、host、port 至少提供一个");
        }
        ServerConfigVO updated = serverConfigService.update(
                request.enabled(), request.host(), request.port());
        return ApiResponse.ok(updated);
    }
}
