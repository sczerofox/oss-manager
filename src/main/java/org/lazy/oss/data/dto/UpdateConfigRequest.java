package org.lazy.oss.data.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import tools.jackson.databind.JsonNode;

/**
 * 修改 config.json 的请求体：所有字段可选，只更新提供的字段；至少提供一个可修改字段。
 * 大小字段接受整数字节或带 KB/MB/GB 单位的字符串；version / current_user 不可通过本接口修改。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record UpdateConfigRequest(
        String currentBucket,
        String currentProject,
        JsonNode maxUploadSize,
        JsonNode maxLargeUploadSize,
        JsonNode uploadChunkSize,
        Long uploadSessionTtlSeconds,
        Integer uploadMaxActivePerUser,
        String sizeUnit,
        String language,
        Long tokenTtlSeconds) {
}
