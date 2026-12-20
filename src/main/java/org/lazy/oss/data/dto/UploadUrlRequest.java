package org.lazy.oss.data.dto;

/** URL 上传请求：服务端下载 http/https 地址后按普通文件入库，目标固定为当前 Bucket + 当前 Project。 */
public record UploadUrlRequest(String url, String fileName) {
}
