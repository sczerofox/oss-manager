package org.lazy.oss.data.vo;

/** 回收站永久删除的结果。 */
public record TrashDeleteVO(
        String trashId,
        String type,
        String name,
        boolean isDelete,
        String message) {
}
