package org.lazy.oss.config;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.RepositoryScanner;
import org.springframework.stereotype.Component;

/**
 * 统一解析当前请求使用的 Bucket / Project：
 * 接口显式参数 &gt; HTTP 请求上下文（X-OSS-Bucket / X-OSS-Project）&gt; 全局当前上下文。
 *
 * <p>客户端请求带了 bucket 头但没有 project 头时，Project 为空，不回退到全局当前项目；
 * 需要 Project 的操作必须由接口参数补充，否则抛 OSS-306。</p>
 */
@Component
public class ContextResolver {

    private final RepositoryScanner scanner;

    public ContextResolver(RepositoryScanner scanner) {
        this.scanner = scanner;
    }

    public String resolveBucket(String explicitBucket, ConfigEntity config) {
        String value;
        if (explicitBucket != null && !explicitBucket.isBlank()) {
            value = explicitBucket;
        } else if (RequestContext.active()) {
            value = RequestContext.bucket();
        } else {
            value = config.currentBucket();
        }
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.NO_CURRENT_BUCKET);
        }
        return scanner.canonicalBucket(value)
                .orElseThrow(() -> new BizException(ErrorCode.BUCKET_NOT_FOUND, "Bucket 不存在：" + value));
    }

    public String resolveProject(String bucket, String explicitProject, ConfigEntity config) {
        String value;
        if (explicitProject != null && !explicitProject.isBlank()) {
            value = explicitProject;
        } else if (RequestContext.active()) {
            value = RequestContext.project();
        } else {
            value = config.currentProject();
        }
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.NO_CURRENT_PROJECT);
        }
        return scanner.canonicalProject(bucket, value)
                .orElseThrow(() -> new BizException(ErrorCode.PROJECT_NOT_FOUND, "Project 不存在：" + value));
    }

    /** 用于展示 current 标记：有请求上下文时取上下文，否则取全局当前值；不校验存在性。 */
    public String currentBucketOrGlobal(ConfigEntity config) {
        if (RequestContext.active()) {
            return RequestContext.bucket() == null ? "" : RequestContext.bucket();
        }
        return config.currentBucket() == null ? "" : config.currentBucket();
    }

    /** 同上，Project；请求上下文只有 bucket 没有 project 时返回空字符串。 */
    public String currentProjectOrGlobal(ConfigEntity config) {
        if (RequestContext.active()) {
            return RequestContext.project() == null ? "" : RequestContext.project();
        }
        return config.currentProject() == null ? "" : config.currentProject();
    }
}
