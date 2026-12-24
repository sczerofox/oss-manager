package org.lazy.oss.data.dto;

/**
 * URL 上传请求：服务端下载 http/https 地址后按普通文件入库，目标固定为当前 Bucket + 当前 Project。
 *
 * <p>extension 为可选的文件扩展名：仅当 file_name 有值时生效，会拼接到文件名末尾
 * （可带或不带点，如 jpg / .jpg）；file_name 为空时该参数被忽略。</p>
 */
public record UploadUrlRequest(String url, String fileName, String extension) {
}
