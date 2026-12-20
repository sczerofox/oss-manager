package org.lazy.oss.data.vo;

/** 口令修改结果；第二次修改会删除账号与数据。 */
public record UserPasswordChangeVO(
        String username,
        boolean passwordChanged,
        boolean dataDeleted,
        String message) {
}
