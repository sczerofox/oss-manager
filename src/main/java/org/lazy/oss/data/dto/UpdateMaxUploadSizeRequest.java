package org.lazy.oss.data.dto;

import tools.jackson.databind.JsonNode;

/** 修改普通文件 / URL 上传的大小上限；值可以是整数字节或 "10MB" 这类字符串。 */
public record UpdateMaxUploadSizeRequest(JsonNode maxUploadSize) {
}
