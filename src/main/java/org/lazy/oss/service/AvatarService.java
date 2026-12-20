package org.lazy.oss.service;

import org.lazy.oss.data.vo.AvatarVO;

import java.io.InputStream;
import java.nio.file.Path;

/** 用户头像：唯一文件存放于 temp/user_avatar.<ext>，公开预览，头像链接写入 user.json 的 avatar 字段。 */
public interface AvatarService {

    /** 上传头像：只接受真实图片，替换 temp/ 中旧图片，并把预览链接写入 user.json。 */
    AvatarVO uploadAvatar(InputStream input, long declaredSize);

    /** 读取公开预览的头像文件。 */
    AvatarImage loadAvatar(String fileName);

    record AvatarImage(Path path, String fileName, String contentType, long size) {
    }
}
