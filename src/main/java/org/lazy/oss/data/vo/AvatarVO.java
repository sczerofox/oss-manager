package org.lazy.oss.data.vo;

/** 头像上传结果；avatar 即写入 user.json 的公开预览链接。 */
public record AvatarVO(
        String avatar,
        String fileName,
        String contentType,
        long size,
        String message) {
}
