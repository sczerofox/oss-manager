package org.lazy.oss.sdk;

import org.lazy.oss.sdk.internal.HttpTransport;
import org.lazy.oss.sdk.internal.Json;
import org.lazy.oss.sdk.internal.PipeTransport;
import org.lazy.oss.sdk.internal.Transport;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Thread-safe typed client for an oss-manager service.
 *
 * <p>The client speaks either the HTTP API or the Windows named pipe protocol.
 * It can log in lazily from configured credentials and retry once after a token
 * expiry. In HTTP mode a configured {@code bucket}/{@code project} is sent as
 * per-request context headers (never by calling {@code config.set_current});
 * pipe mode always uses the server's global current bucket/project. Methods that
 * return {@link OssResult} do not throw for remote errors; call
 * {@link OssResult#orThrow()} for exception-style handling.</p>
 */
public final class OssClient implements AutoCloseable {
    private static final long DEFAULT_CHUNK_SIZE = 8L * 1024 * 1024;
    private static final long MAX_CHUNK_SIZE = 10L * 1024 * 1024;

    private final OssClientConfig config;
    private final Transport transport;
    private final Object authLock = new Object();

    private volatile String token;
    private volatile String username;
    private volatile String password;

    public OssClient(OssClientConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        this.token = trimToNull(config.token());
        this.username = trimToNull(config.username());
        this.password = config.password();
        OssClientConfig.TransportMode mode = config.transport() == null
                ? OssClientConfig.TransportMode.HTTP : config.transport();
        if (mode == OssClientConfig.TransportMode.PIPE
                && (hasText(config.bucket()) || hasText(config.project()))) {
            throw new IllegalArgumentException(
                    "管道模式使用服务端全局当前桶/项目，不能配置 bucket/project；请改用 HTTP 模式或移除 bucket/project 配置");
        }
        this.transport = switch (mode) {
            case HTTP -> new HttpTransport(config);
            case PIPE -> new PipeTransport(config);
        };
    }

    public OssClientConfig config() {
        return config;
    }

    public String mode() {
        return transport.mode();
    }

    public String token() {
        return token;
    }

    public void setToken(String token) {
        this.token = trimToNull(token);
    }

    // ---------------------------------------------------------------- system

    public OssResult<String> ping() {
        return convert(transport.execute("system.ping", args(), null), String.class);
    }

    public OssResult<SystemStatusInfo> status() {
        return request("system.status", args(), SystemStatusInfo.class);
    }

    public OssResult<ConsistencyReportInfo> consistency() {
        return request("system.consistency", args(), ConsistencyReportInfo.class);
    }

    public OssResult<LinkConsistencyReportInfo> linkConsistency() {
        return request("system.link_consistency", args(), LinkConsistencyReportInfo.class);
    }

    /**
     * 校验当前账号口令后，把持久化链接（当前为头像）的访问前缀批量修正为当前监听地址。
     * 口令为空返回 OSS-001，口令错误返回 OSS-020。
     */
    public OssResult<LinkConsistencyRepairInfo> repairLinkConsistency(String password) {
        if (password == null || password.isEmpty()) {
            return OssResult.fail("OSS-001", "口令不能为空");
        }
        return convert(call("system.link_consistency.repair", args("password", password),
                true, false, false), LinkConsistencyRepairInfo.class);
    }

    // ------------------------------------------------------------------ user

    public OssResult<UserCheckInfo> checkUser() {
        return request("user.check", args(), UserCheckInfo.class);
    }

    public OssResult<UserInfo> createUser(String username, String password) {
        OssResult<UserInfo> result = convert(transport.execute("user.create",
                args("username", username, "password", password), null), UserInfo.class);
        if (result.isOk()) {
        }
        return result;
    }

    public OssResult<LoginInfo> login() {
        return login(username, password);
    }

    public OssResult<LoginInfo> login(String user, String pass) {
        String effectiveUser = trimToNull(user);
        if (effectiveUser == null || !hasText(pass)) {
            return OssResult.fail("OSS-001", "用户名和密码不能为空");
        }
        OssResult<LoginInfo> result = convert(transport.execute("user.login",
                args("username", effectiveUser, "password", pass), null), LoginInfo.class);
        if (result.isOk()) {
            LoginInfo info = result.data();
            if (!hasText(info.token())) {
                return OssResult.fail("OSS-800", "登录响应缺少 token");
            }
            token = info.token();
            username = hasText(info.username()) ? info.username() : effectiveUser;
            password = pass;
        }
        return result;
    }

    /**
     * 校验当前账号口令（用于批量上传等操作前的手动口令确认）；需要已登录/自动登录。
     * 口令为空返回 OSS-001，口令错误返回 OSS-020。
     */
    public OssResult<PasswordVerifyInfo> verifyPassword(String password) {
        if (password == null || password.isEmpty()) {
            return OssResult.fail("OSS-001", "口令不能为空");
        }
        return convert(call("user.verify_password", args("password", password), true, false, false),
                PasswordVerifyInfo.class);
    }

    public OssResult<UserInfo> currentUser() {
        return request("user.profile", args(), UserInfo.class);
    }

    public OssResult<UserPasswordChangeInfo> changePassword(String oldPassword, String newPassword) {
        return changePassword(username, oldPassword, newPassword);
    }

    public OssResult<UserPasswordChangeInfo> changePassword(String user, String oldPassword,
                                                             String newPassword) {
        String effectiveUser = trimToNull(user);
        if (effectiveUser == null) {
            return OssResult.fail("OSS-001", "用户名不能为空");
        }
        OssResult<UserPasswordChangeInfo> result = convert(guarded(false, false,
                () -> transport.execute("user.password", args("username", effectiveUser,
                        "old_password", oldPassword, "new_password", newPassword), token)),
                UserPasswordChangeInfo.class);
        if (result.isOk() && result.data().dataDeleted()) {
            token = null;
        }
        return result;
    }

    public OssResult<LoginInfo> renewToken() {
        String effectiveUser = trimToNull(username);
        if (effectiveUser == null || !hasText(password)) {
            return OssResult.fail("OSS-001", "用户名和密码不能为空");
        }
        OssResult<LoginInfo> result = convert(guarded(false, false,
                () -> transport.execute("user.token.renew",
                        args("username", effectiveUser, "password", password), token)),
                LoginInfo.class);
        if (result.isOk() && hasText(result.data().token())) {
            token = result.data().token();
        }
        return result;
    }

    public OssResult<UserResetInfo> resetUser() {
        OssResult<UserResetInfo> result = convert(transport.execute("user.reset", args(), null),
                UserResetInfo.class);
        if (result.isOk()) {
            token = null;
        }
        return result;
    }

    // ---------------------------------------------------------------- bucket

    public OssResult<OssPage<BucketInfo>> listBuckets() {
        return listBuckets(1, 10);
    }

    public OssResult<OssPage<BucketInfo>> listBuckets(int page, int size) {
        return page(requestRaw("bucket.list", args("page", page, "size", size), true, false, false),
                BucketInfo.class);
    }

    public OssResult<BucketCreateInfo> createBucket(String name) {
        return convert(call("bucket.create", args("name", name),
                true, false, false), BucketCreateInfo.class);
    }

    public OssResult<BucketInfo> getBucket(String name) {
        return convert(call("bucket.get", args("name", name), true, false, false), BucketInfo.class);
    }

    public OssResult<BucketInfo> useBucket(String name) {
        if (hasClientContext()) {
            return OssResult.fail("OSS-001",
                    "当前 OssClient 已配置 bucket，不能切换服务端全局当前桶；请通过 OssClientConfig 或新建客户端选择桶");
        }
        return convert(call("bucket.use", args("name", name),
                true, false, false), BucketInfo.class);
    }

    public OssResult<BucketDeleteInfo> deleteBucket(String name, boolean force) {
        return convert(call("bucket.delete",
                args("name", name, "force", force), true, false, false), BucketDeleteInfo.class);
    }

    // ---------------------------------------------------------------- project

    public OssResult<OssPage<ProjectInfo>> listProjects() {
        return listProjects(1, 10);
    }

    public OssResult<OssPage<ProjectInfo>> listProjects(int page, int size) {
        return page(requestRaw("project.list", args("page", page, "size", size), true, true, false),
                ProjectInfo.class);
    }

    public OssResult<ProjectInfo> createProject(String name) {
        return convert(call("project.create", args("name", name),
                true, true, false), ProjectInfo.class);
    }

    public OssResult<ProjectInfo> getProject(String name) {
        return convert(call("project.get", args("name", name), true, true, false), ProjectInfo.class);
    }

    public OssResult<ProjectInfo> useProject(String name) {
        if (hasClientContext()) {
            return OssResult.fail("OSS-001",
                    "当前 OssClient 已配置 bucket，不能切换服务端全局当前项目；请在具体函数传入 project 或新建客户端");
        }
        return convert(call("project.use", args("name", name),
                true, true, false), ProjectInfo.class);
    }

    public OssResult<ProjectDeleteInfo> deleteProject(String name, boolean force) {
        return convert(call("project.delete",
                args("name", name, "force", force), true, true, false), ProjectDeleteInfo.class);
    }

    // ------------------------------------------------------------------ files

    public OssResult<FileInfo> upload(Path path) {
        return upload(path, null, null);
    }

    public OssResult<FileInfo> upload(Path path, String name) {
        return upload(path, name, null);
    }

    /**
     * 上传本地文件到当前桶的指定项目；桶固定使用当前配置/当前上下文的桶，不能指定。
     *
     * @param name    远端文件名；为空则用本地文件名
     * @param project 目标 Project；为空则用当前 Project
     */
    public OssResult<FileInfo> upload(Path path, String name, String project) {
        if (path == null || !Files.isRegularFile(path)) {
            return OssResult.fail("OSS-001", "源文件不存在：" + path);
        }
        String fileName = path.getFileName().toString();
        return convert(guarded(true, true, () -> transport.uploadNormal(
                path.toAbsolutePath(), null, fileName, name, null, project, token)), FileInfo.class);
    }

    /** 上传本地文件到当前桶的指定项目（远端文件名沿用本地文件名）。 */
    public OssResult<FileInfo> uploadToProject(Path path, String project) {
        return upload(path, null, project);
    }

    public OssResult<FileInfo> upload(String fileName, byte[] data) {
        return upload(fileName, data, null, null);
    }

    public OssResult<FileInfo> upload(String fileName, byte[] data, String name) {
        return upload(fileName, data, name, null);
    }

    /**
     * 上传内存字节到当前桶的指定项目；桶固定使用当前配置/当前上下文的桶，不能指定。
     *
     * @param fileName 默认远端文件名
     * @param data     文件内容
     * @param name     显式远端文件名（优先于 fileName）；为空则用 fileName
     * @param project  目标 Project；为空则用当前 Project
     */
    public OssResult<FileInfo> upload(String fileName, byte[] data, String name, String project) {
        if (!hasText(fileName) || data == null) {
            return OssResult.fail("OSS-001", "文件名和内容不能为空");
        }
        return convert(guarded(true, true, () -> transport.uploadNormal(
                null, data, fileName, name, null, project, token)), FileInfo.class);
    }

    /** 上传内存字节到当前桶的指定项目（远端文件名用 fileName）。 */
    public OssResult<FileInfo> uploadToProject(String fileName, byte[] data, String project) {
        return upload(fileName, data, null, project);
    }

    public OssResult<FileInfo> uploadUrl(String url, String fileName) {
        return uploadUrl(url, fileName, null);
    }

    /** URL 上传；project 非空时仅本次请求覆盖默认 Project。 */
    public OssResult<FileInfo> uploadUrl(String url, String fileName, String project) {
        return convert(call("file.upload_url", args("url", url, "file_name", fileName),
                true, true, true, project), FileInfo.class);
    }

    public OssResult<FileInfo> uploadUrl(String url) {
        return uploadUrl(url, null);
    }

    public OssResult<OssPage<FileInfo>> listFiles() {
        return listFiles(1, 10, null, null);
    }

    public OssResult<OssPage<FileInfo>> listFiles(int page, int size) {
        return listFiles(page, size, null, null);
    }

    public OssResult<OssPage<FileInfo>> listFiles(int page, int size, String sort, String search) {
        return listFiles(page, size, sort, search, null);
    }

    /** 文件列表；project 非空时仅本次请求覆盖默认 Project。 */
    public OssResult<OssPage<FileInfo>> listFiles(int page, int size, String sort, String search,
                                                  String project) {
        return page(requestRaw("file.list", args("page", page, "size", size,
                "sort", sort, "search", search), true, true, true, project), FileInfo.class);
    }

    public OssResult<OssPage<FileInfo>> listBigFiles() {
        return listBigFiles(1, 10, null, null);
    }

    public OssResult<OssPage<FileInfo>> listBigFiles(int page, int size, String sort, String search) {
        return listBigFiles(page, size, sort, search, null);
    }

    /** 大文件列表；project 非空时仅本次请求覆盖默认 Project。 */
    public OssResult<OssPage<FileInfo>> listBigFiles(int page, int size, String sort, String search,
                                                     String project) {
        return page(requestRaw("file.list_big", args("page", page, "size", size,
                "sort", sort, "search", search), true, true, true, project), FileInfo.class);
    }

    public OssResult<FileInfo> getFile(String identifier) {
        return getFile(identifier, null);
    }

    /** 文件信息；project 非空时仅本次请求覆盖默认 Project。 */
    public OssResult<FileInfo> getFile(String identifier, String project) {
        return convert(call("file.get", args("identifier", identifier), true, true, true, project),
                FileInfo.class);
    }

    public OssResult<FileDeleteInfo> deleteFile(String identifier) {
        return deleteFile(identifier, null);
    }

    /** 删除文件；project 非空时仅本次请求覆盖默认 Project。 */
    public OssResult<FileDeleteInfo> deleteFile(String identifier, String project) {
        return convert(call("file.delete", args("identifier", identifier), true, true, true, project),
                FileDeleteInfo.class);
    }

    public OssResult<FileBatchDeleteInfo> deleteFiles(List<String> identifiers) {
        return deleteFiles(identifiers, null);
    }

    /** 批量删除；project 非空时仅本次请求覆盖默认 Project。 */
    public OssResult<FileBatchDeleteInfo> deleteFiles(List<String> identifiers, String project) {
        return convert(call("file.delete_batch", args("identifiers", identifiers), true, true, true, project),
                FileBatchDeleteInfo.class);
    }

    public OssResult<byte[]> preview(String identifier) {
        return preview(identifier, null);
    }

    /** 预览；project 非空时仅本次请求覆盖默认 Project。 */
    public OssResult<byte[]> preview(String identifier, String project) {
        return guarded(true, true, () -> transport.preview(identifier, token, project));
    }

    public OssResult<DownloadLocation> download(String identifier, Path target) {
        return download(identifier, target, null);
    }

    /** 下载；project 非空时仅本次请求覆盖默认 Project。 */
    public OssResult<DownloadLocation> download(String identifier, Path target, String project) {
        if (target == null) {
            return OssResult.fail("OSS-001", "下载目标路径不能为空");
        }
        return guarded(true, true, () -> transport.download(identifier, target, token, project));
    }

    public OssResult<FileInfo> importBigFile(Path path) {
        return importBigFile(path, null, null);
    }

    public OssResult<FileInfo> importBigFile(Path path, String name, String md5) {
        if (path == null || !Files.isRegularFile(path)) {
            return OssResult.fail("OSS-001", "源文件不存在：" + path);
        }
        return convert(guarded(true, true, () -> transport.uploadBigDirect(
                path.toAbsolutePath(), name, md5, token)), FileInfo.class);
    }

    // --------------------------------------------------------------- big file

    public OssResult<BigFileStatusInfo> initBigFile(String fileName, long size, String md5,
                                                    long chunkSize) {
        return initBigFile(fileName, size, md5, chunkSize, null);
    }

    /** 初始化大文件上传；project 非空时仅本次请求覆盖默认 Project。 */
    public OssResult<BigFileStatusInfo> initBigFile(String fileName, long size, String md5,
                                                    long chunkSize, String project) {
        long effectiveChunk = chunkSize <= 0 ? DEFAULT_CHUNK_SIZE : chunkSize;
        if (effectiveChunk > MAX_CHUNK_SIZE) {
            return OssResult.fail("OSS-001", "分片大小不能超过 10 MiB");
        }
        return convert(call("bigfile.init", args("file_name", fileName, "size", size,
                "md5", md5, "chunk_size", effectiveChunk), true, true, true, project),
                BigFileStatusInfo.class);
    }

    public OssResult<BigFileStatusInfo> bigFileStatus(String uploadId) {
        return convert(call("bigfile.status", args("upload_id", uploadId), true, true, true),
                BigFileStatusInfo.class);
    }

    public OssResult<Object> uploadBigChunk(String uploadId, int index, byte[] data) {
        return guarded(true, true, () -> transport.uploadChunk(uploadId, index, data, token));
    }

    public OssResult<BigFileCompleteInfo> completeBigFile(String uploadId) {
        return convert(call("bigfile.complete", args("upload_id", uploadId), true, true, true),
                BigFileCompleteInfo.class);
    }

    public OssResult<BigFileAbortInfo> abortBigFile(String uploadId, boolean force) {
        return convert(call("bigfile.abort", args("upload_id", uploadId, "force", force),
                true, true, true), BigFileAbortInfo.class);
    }

    public OssResult<BigFileCompleteInfo> uploadBig(Path path) {
        return uploadBig(path, null, DEFAULT_CHUNK_SIZE);
    }

    public OssResult<BigFileCompleteInfo> uploadBig(Path path, String name, long chunkSize) {
        return uploadBig(path, name, chunkSize, null);
    }

    /** 分片上传大文件；project 非空时仅本次初始化请求覆盖默认 Project。 */
    public OssResult<BigFileCompleteInfo> uploadBig(Path path, String name, long chunkSize, String project) {
        if (path == null || !Files.isRegularFile(path)) {
            return OssResult.fail("OSS-001", "源文件不存在：" + path);
        }
        long effectiveChunk = chunkSize <= 0 ? DEFAULT_CHUNK_SIZE : chunkSize;
        if (effectiveChunk > MAX_CHUNK_SIZE) {
            return OssResult.fail("OSS-001", "分片大小不能超过 10 MiB");
        }
        String fileName = hasText(name) ? name : path.getFileName().toString();
        long size;
        String md5;
        try {
            size = Files.size(path);
            md5 = md5(path);
        } catch (IOException | RuntimeException e) {
            return OssResult.fail("OSS-001", "读取源文件失败：" + e.getMessage());
        }
        OssResult<BigFileStatusInfo> init = initBigFile(fileName, size, md5, effectiveChunk, project);
        if (init.isFailure()) {
            return OssResult.fail(init.error());
        }
        BigFileStatusInfo status = init.data();
        String uploadId = status.uploadId();
        if (!hasText(uploadId)) {
            return OssResult.fail("OSS-800", "大文件初始化响应缺少 upload_id");
        }
        try (RandomAccessFile input = new RandomAccessFile(path.toFile(), "r")) {
            int total = status.totalChunks();
            for (int index = 0; index < total; index++) {
                long offset = (long) index * effectiveChunk;
                if (offset >= size) {
                    break;
                }
                int length = (int) Math.min(effectiveChunk, size - offset);
                byte[] data = new byte[length];
                input.seek(offset);
                input.readFully(data);
                final int chunkIndex = index;
                final byte[] chunkData = data;
                OssResult<Object> chunk = guarded(true, true,
                        () -> transport.uploadChunk(uploadId, chunkIndex, chunkData, token));
                if (chunk.isFailure()) {
                    return OssResult.fail(chunk.error());
                }
            }
        } catch (IOException e) {
            return OssResult.fail("OSS-001", "读取源文件失败：" + e.getMessage());
        }
        return convert(call("bigfile.complete", args("upload_id", uploadId), true, true, true),
                BigFileCompleteInfo.class);
    }

    public OssResult<OssPage<BigFileStatusInfo>> bigFileSessions() {
        return bigFileSessions(1, 10);
    }

    public OssResult<OssPage<BigFileStatusInfo>> bigFileSessions(int page, int size) {
        return page(requestRaw("bigfile.sessions", args("page", page, "size", size),
                true, true, true), BigFileStatusInfo.class);
    }

    // ------------------------------------------------------------------ trash

    public OssResult<OssPage<TrashInfo>> listTrash() {
        return listTrash(1, 10);
    }

    public OssResult<OssPage<TrashInfo>> listTrash(int page, int size) {
        return page(requestRaw("trash.list", args("page", page, "size", size),
                true, true, true), TrashInfo.class);
    }

    public OssResult<TrashInfo> getTrash(String trashId) {
        return convert(call("trash.get", args("trash_id", trashId), true, true, true), TrashInfo.class);
    }

    public OssResult<TrashRestoreInfo> restoreTrash(String trashId, boolean force) {
        return convert(call("trash.restore",
                args("trash_id", trashId, "force", force), true, true, true), TrashRestoreInfo.class);
    }

    public OssResult<TrashDeleteInfo> deleteTrash(String trashId, boolean force) {
        return convert(call("trash.delete", args("trash_id", trashId, "force", force),
                true, true, true), TrashDeleteInfo.class);
    }

    public OssResult<TrashEmptyInfo> emptyTrash(boolean force) {
        return convert(call("trash.empty", args("force", force), true, true, true),
                TrashEmptyInfo.class);
    }

    // ------------------------------------------------------------------ share

    public OssResult<ShareCreateInfo> createShare(String identifier, Integer expireDays,
                                                  Integer maxDownloads) {
        return createShare(identifier, expireDays, maxDownloads, null);
    }

    /** 创建分享；project 非空时仅本次请求覆盖默认 Project。 */
    public OssResult<ShareCreateInfo> createShare(String identifier, Integer expireDays,
                                                  Integer maxDownloads, String project) {
        if (!hasText(identifier)) {
            return OssResult.fail("OSS-001", "文件名或文件 ID 不能为空");
        }
        boolean isId = identifier.startsWith("oss-file-") || identifier.startsWith("oss-big-file-");
        Map<String, Object> args = args("expire_days", expireDays, "max_downloads", maxDownloads);
        args.put(isId ? "file_id" : "file_name", identifier);
        return convert(call("share.create", args, true, true, true, project), ShareCreateInfo.class);
    }

    public OssResult<ShareCreateInfo> createShareByFileId(String fileId, Integer expireDays,
                                                          Integer maxDownloads) {
        return createShareByFileId(fileId, expireDays, maxDownloads, null);
    }

    public OssResult<ShareCreateInfo> createShareByFileId(String fileId, Integer expireDays,
                                                          Integer maxDownloads, String project) {
        return convert(call("share.create", args("file_id", fileId, "expire_days", expireDays,
                "max_downloads", maxDownloads), true, true, true, project), ShareCreateInfo.class);
    }

    public OssResult<ShareCreateInfo> createShareByFileName(String fileName, Integer expireDays,
                                                            Integer maxDownloads) {
        return createShareByFileName(fileName, expireDays, maxDownloads, null);
    }

    public OssResult<ShareCreateInfo> createShareByFileName(String fileName, Integer expireDays,
                                                            Integer maxDownloads, String project) {
        return convert(call("share.create", args("file_name", fileName, "expire_days", expireDays,
                "max_downloads", maxDownloads), true, true, true, project), ShareCreateInfo.class);
    }

    public OssResult<OssPage<ShareInfo>> listShares() {
        return listShares(1, 10);
    }

    public OssResult<OssPage<ShareInfo>> listShares(int page, int size) {
        return page(requestRaw("share.list", args("page", page, "size", size),
                true, true, true), ShareInfo.class);
    }

    public OssResult<ShareInfo> getShare(String shareId) {
        return convert(call("share.get", args("share_id", shareId), true, true, true), ShareInfo.class);
    }

    public OssResult<ShareDeleteInfo> deleteShare(String shareId, boolean force) {
        return convert(call("share.delete", args("share_id", shareId, "force", force),
                true, true, true), ShareDeleteInfo.class);
    }

    public OssResult<DownloadLocation> downloadShare(String shareToken, Path target) {
        return transport.shareDownload(shareToken, target);
    }

    // ----------------------------------------------------------------- config

    public OssResult<ConfigInfo> getConfig() {
        return convert(call("config.get", args(), true, false, false), ConfigInfo.class);
    }

    public OssResult<ConfigInfo> setCurrent(String bucket, String project) {
        if (hasClientContext()) {
            return OssResult.fail("OSS-001",
                    "当前 OssClient 已配置 bucket，不能修改服务端全局当前上下文");
        }
        return convert(call("config.set_current",
                args("bucket", bucket, "project", project), true, false, false), ConfigInfo.class);
    }

    public OssResult<ConfigInfo> setTokenTtl(long seconds) {
        return convert(call("config.set_token_ttl", args("token_ttl_seconds", seconds),
                true, false, false), ConfigInfo.class);
    }

    public OssResult<ConfigInfo> setMaxUploadSize(long bytes) {
        return convert(call("config.set_max_upload_size", args("max_upload_size", bytes),
                true, false, false), ConfigInfo.class);
    }

    public OssResult<ConfigInfo> setMaxUploadSize(String size) {
        return convert(call("config.set_max_upload_size", args("max_upload_size", size),
                true, false, false), ConfigInfo.class);
    }

    public OssResult<ServerConfigInfo> getServerConfig() {
        return convert(call("config.server.get", args(), true, false, false), ServerConfigInfo.class);
    }

    public OssResult<ServerConfigInfo> updateServerConfig(Boolean enabled, String host, Integer port) {
        return convert(call("config.server.set", args("enabled", enabled, "host", host, "port", port),
                true, false, false), ServerConfigInfo.class);
    }

    @Override
    public void close() {
        transport.close();
    }

    // -------------------------------------------------------------- internals

    private <T> OssResult<T> request(String op, Map<String, Object> args, Class<T> type) {
        return request(op, args, type, null);
    }

    private <T> OssResult<T> request(String op, Map<String, Object> args, Class<T> type, String project) {
        return convert(call(op, args, true, false, false, project), type);
    }

    private OssResult<Object> requestRaw(String op, Map<String, Object> args, boolean auth,
                                         boolean useContext, boolean includeProject) {
        return requestRaw(op, args, auth, useContext, includeProject, null);
    }

    private OssResult<Object> requestRaw(String op, Map<String, Object> args, boolean auth,
                                         boolean useContext, boolean includeProject, String project) {
        return call(op, args, auth, useContext, includeProject, project);
    }

    private OssResult<Object> call(String op, Map<String, Object> args, boolean auth,
                                   boolean useContext, boolean includeProject) {
        return call(op, args, auth, useContext, includeProject, null);
    }

    private OssResult<Object> call(String op, Map<String, Object> args, boolean auth,
                                   boolean useContext, boolean includeProject, String project) {
        if (!auth) {
            return transport.execute(op, args, null, project);
        }
        return guarded(useContext, includeProject, () -> transport.execute(op, args, token, project));
    }

    private <T> OssResult<T> guarded(boolean useContext, boolean includeProject,
                                     Supplier<OssResult<T>> action) {
        OssResult<Void> ready = ensureAuthenticated();
        if (ready.isFailure()) {
            return OssResult.fail(ready.error());
        }
        OssResult<T> result = action.get();
        if (result.isFailure() && result.error() != null && result.error().isUnauthorized()
                && config.autoLogin() && hasText(username) && hasText(password)) {
            synchronized (authLock) {
                token = null;
                OssResult<Void> relogin = autoLoginLocked();
                if (relogin.isFailure()) {
                    return OssResult.fail(relogin.error());
                }
            }
            result = action.get();
        }
        return result;
    }

    private boolean hasClientContext() {
        return "http".equals(transport.mode()) && hasText(config.bucket());
    }

    private OssResult<Void> ensureAuthenticated() {
        if (hasText(token) || !config.autoLogin() || !hasText(username) || !hasText(password)) {
            return OssResult.ok(null);
        }
        synchronized (authLock) {
            if (hasText(token)) {
                return OssResult.ok(null);
            }
            return autoLoginLocked();
        }
    }

    private OssResult<Void> autoLoginLocked() {
        if (!hasText(username) || !hasText(password)) {
            return OssResult.fail("OSS-018", "未登录且未配置用户名和密码");
        }
        OssResult<Object> raw = transport.execute("user.login",
                args("username", username, "password", password), null);
        if (raw.isFailure()) {
            return OssResult.fail(raw.error());
        }
        try {
            LoginInfo info = Json.bean(raw.data(), LoginInfo.class);
            if (!hasText(info.token())) {
                return OssResult.fail("OSS-800", "登录响应缺少 token");
            }
            token = info.token();
            if (hasText(info.username())) {
                username = info.username();
            }
            return OssResult.ok(null);
        } catch (RuntimeException e) {
            return OssResult.fail("OSS-800", "登录响应解析失败：" + e.getMessage());
        }
    }

    private static <T> OssResult<T> convert(OssResult<Object> raw, Class<T> type) {
        if (raw.isFailure()) {
            return OssResult.fail(raw.error());
        }
        try {
            return OssResult.ok(Json.bean(raw.data(), type));
        } catch (RuntimeException e) {
            return OssResult.fail("OSS-800", "响应解析失败：" + e.getMessage());
        }
    }

    private static <T> OssResult<OssPage<T>> page(OssResult<Object> raw, Class<T> type) {
        if (raw.isFailure()) {
            return OssResult.fail(raw.error());
        }
        try {
            Map<String, Object> map = Json.map(raw.data());
            List<T> records = new ArrayList<>();
            for (Object record : Json.list(map.get("records"))) {
                records.add(Json.bean(record, type));
            }
            return OssResult.ok(new OssPage<>(
                    records,
                    number(map.get("total")),
                    (int) number(map.get("page")),
                    (int) number(map.get("size")),
                    (int) number(map.get("total_pages")),
                    Json.string(map.get("sort")),
                    Json.string(map.get("search"))));
        } catch (RuntimeException e) {
            return OssResult.fail("OSS-800", "分页响应解析失败：" + e.getMessage());
        }
    }

    private static Map<String, Object> args(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            Object value = pairs[i + 1];
            if (value != null) {
                result.put(String.valueOf(pairs[i]), value);
            }
        }
        return result;
    }

    private static long number(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String md5(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            try (var input = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    if (read > 0) {
                        digest.update(buffer, 0, read);
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("MD5 unavailable", e);
        }
    }
}
