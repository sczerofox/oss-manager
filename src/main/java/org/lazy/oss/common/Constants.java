package org.lazy.oss.common;

/** 全局常量。账号由用户通过 HTTP / IPC 显式创建，不再内置固定测试账号或桶/项目。 */
public final class Constants {

    private Constants() {
    }

    /** 数据根下的六个必需目录。 */
    public static final String[] DATA_DIRECTORIES = {"config", "data", "log", "repository", "temp", "trash"};
}
