package org.lazy.oss.common.error;

/**
 * 稳定错误码。规则与 FMT 一致：编号只追加、不复用、语义不改；错误消息可以改。
 * 只有本步需要的子集，后续按模块继续追加。
 */
public enum ErrorCode {

    INVALID_ARGUMENT("OSS-001", "InvalidArgument", 400, "参数错误"),
    NOT_FOUND("OSS-002", "NotFound", 404, "对象不存在"),
    ALREADY_EXISTS("OSS-003", "AlreadyExists", 409, "对象已存在"),
    IO_ERROR("OSS-005", "IoError", 500, "磁盘 IO 错误"),
    JSON_PARSE_ERROR("OSS-006", "JsonParseError", 400, "JSON 格式错误"),
    CONFIG_ERROR("OSS-008", "ConfigError", 500, "配置错误"),
    JSON_UNSUPPORTED_VERSION("OSS-011", "JsonUnsupportedVersion", 400, "JSON 数据版本不受支持"),
    DIRECTORY_CREATE_FAILED("OSS-013", "DirectoryCreateFailed", 500, "目录创建失败"),
    UNAUTHORIZED("OSS-018", "Unauthorized", 401, "未认证"),
    TOKEN_EXPIRED("OSS-019", "TokenExpired", 401, "登录令牌已过期"),
    LOGIN_FAILED("OSS-020", "LoginFailed", 401, "账号或口令不正确"),
    CONFIRM_REQUIRED("OSS-016", "ConfirmRequired", 400, "该操作需要显式确认（force）"),
    FILE_NAME_EMPTY("OSS-100", "FileNameEmpty", 400, "文件名为空"),
    FILE_NAME_INVALID("OSS-101", "FileNameInvalidChar", 400, "文件名包含非法字符"),
    FILE_NAME_SEPARATOR("OSS-102", "FileNameSeparator", 400, "文件名包含路径分隔符"),
    FILE_NAME_RESERVED("OSS-103", "FileNameReserved", 400, "文件名是 Windows 保留设备名"),
    FILE_NAME_TOO_LONG("OSS-104", "FileNameTooLong", 400, "文件名过长"),
    FILE_NAME_CONFLICT("OSS-105", "FileNameConflict", 409, "文件名重复（内容不同），请修改文件名"),
    FILE_NAME_LIKE_ID("OSS-106", "FileNameLikeFileId", 400, "文件名与文件标识同形（oss-file-YYYYMMDD-N）"),
    URL_INVALID("OSS-300", "UrlInvalid", 400, "上传来源 URL 无效"),
    DOWNLOAD_FAILED("OSS-301", "DownloadFailed", 502, "下载上传来源失败"),
    DOWNLOAD_TIMEOUT("OSS-302", "DownloadTimeout", 504, "下载上传来源超时"),
    BUCKET_NOT_FOUND("OSS-200", "BucketNotFound", 404, "Bucket 不存在"),
    BUCKET_ALREADY_EXISTS("OSS-201", "BucketAlreadyExists", 409, "Bucket 已存在"),
    BUCKET_NAME_INVALID("OSS-202", "BucketNameInvalid", 400, "Bucket 名称非法"),
    PROJECT_NOT_FOUND("OSS-204", "ProjectNotFound", 404, "Project 不存在"),
    PROJECT_NAME_INVALID("OSS-205", "ProjectNameInvalid", 400, "Project 名称非法"),
    PROJECT_ALREADY_EXISTS("OSS-206", "ProjectAlreadyExists", 409, "Project 已存在"),
    SIZE_LIMIT_EXCEEDED("OSS-303", "SizeLimitExceeded", 413, "超过上传上限"),
    FILE_EXISTS_BY_CONTENT("OSS-304", "FileExistsByContent", 409, "文件已存在（内容相同）"),
    TRASH_ENTRY_NOT_FOUND("OSS-400", "TrashEntryNotFound", 404, "回收站条目不存在"),
    RESTORE_CONFLICT("OSS-401", "RestoreConflict", 409, "恢复目标已存在（不覆盖、不改名）"),
    RESTORE_TARGET_MISSING("OSS-402", "RestoreTargetMissing", 409, "原 Bucket 或 Project 已不存在，无法恢复"),
    NO_CURRENT_BUCKET("OSS-305", "NoCurrentBucket", 400, "未设置当前 Bucket"),
    NO_CURRENT_PROJECT("OSS-306", "NoCurrentProject", 400, "未设置当前 Project"),
    NO_CURRENT_USER("OSS-604", "NoCurrentUser", 500, "未设置当前用户"),
    PREVIEW_UNSUPPORTED("OSS-701", "PreviewUnsupported", 415, "该文件类型不支持预览"),
    UPLOAD_NOT_FOUND("OSS-600", "UploadNotFound", 404, "上传会话不存在"),
    UPLOAD_EXPIRED("OSS-601", "UploadExpired", 410, "上传会话已过期"),
    CHUNK_INVALID("OSS-602", "ChunkInvalid", 400, "分片无效或大小不匹配"),
    UPLOAD_INCOMPLETE("OSS-603", "UploadIncomplete", 400, "分片不完整"),
    UPLOAD_TOO_MANY("OSS-604", "UploadTooMany", 429, "同时进行的上传会话过多"),
    UPLOAD_MD5_MISMATCH("OSS-605", "UploadMd5Mismatch", 400, "文件 MD5 校验失败"),
    SHARE_NOT_FOUND("OSS-500", "ShareNotFound", 404, "分享链接不存在或已失效"),
    SHARE_EXPIRED("OSS-501", "ShareExpired", 410, "分享链接已过期"),
    SHARE_LIMIT_EXCEEDED("OSS-502", "ShareLimitExceeded", 410, "分享下载次数已用完"),
    INTERNAL_ERROR("OSS-800", "InternalError", 500, "服务内部错误");

    private final String code;
    private final String label;
    private final int httpStatus;
    private final String message;

    ErrorCode(String code, String label, int httpStatus, String message) {
        this.code = code;
        this.label = label;
        this.httpStatus = httpStatus;
        this.message = message;
    }

    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String message() {
        return message;
    }
}
