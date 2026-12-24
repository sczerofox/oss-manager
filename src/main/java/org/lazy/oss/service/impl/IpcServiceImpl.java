package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.common.log.Log;
import org.lazy.oss.config.IpcProperties;
import org.lazy.oss.data.dto.BigFileInitRequest;
import org.lazy.oss.data.dto.CreateShareRequest;
import org.lazy.oss.data.vo.IpcDownloadVO;
import org.lazy.oss.data.vo.IpcHelloVO;
import org.lazy.oss.data.vo.IpcResponse;
import org.lazy.oss.data.vo.IpcShareDownloadVO;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.entity.FileRecord;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.RepositoryScanner;
import org.lazy.oss.service.BigFileService;
import org.lazy.oss.service.BucketService;
import org.lazy.oss.service.ConfigService;
import org.lazy.oss.service.ConsistencyService;
import org.lazy.oss.service.FileService;
import org.lazy.oss.service.IpcService;
import org.lazy.oss.service.LinkConsistencyService;
import org.lazy.oss.service.ProjectService;
import org.lazy.oss.service.ServerConfigService;
import org.lazy.oss.service.ShareService;
import org.lazy.oss.service.SystemService;
import org.lazy.oss.service.TrashService;
import org.lazy.oss.service.UserService;
import org.lazy.oss.util.FileTypeUtils;
import org.lazy.oss.util.SizeUtils;
import org.slf4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * IPC 协议分派：解析 JSON 一帧，调用现有业务服务，返回统一响应帧。
 *
 * <p>IPC 仅面向本机管道；除 hello、system.ping、user.check、user.login、user.create、user.reset、
 * user.delete、share.download 外，
 * 请求必须在顶层携带有效 token；HTTP 接口仍由 AuthFilter 校验 X-OSS-Token。
 * 参数与响应统一使用 snake_case，与文件 JSON 的字段风格一致。</p>
 */
@Service
public class IpcServiceImpl implements IpcService {

    private static final Logger log = Log.get(IpcServiceImpl.class);

    /** 不要求 IPC token 的公开操作。 */
    private static final List<String> PUBLIC_OPS = List.of(
            "hello", "system.ping", "user.check", "user.login", "user.create",
            "user.reset", "user.delete", "share.download");

    private final JsonMapper mapper = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();

    private final UserService userService;
    private final BucketService bucketService;
    private final ProjectService projectService;
    private final FileService fileService;
    private final BigFileService bigFileService;
    private final TrashService trashService;
    private final ShareService shareService;
    private final ConfigService configService;
    private final ServerConfigService serverConfigService;
    private final SystemService systemService;
    private final ConsistencyService consistencyService;
    private final LinkConsistencyService linkConsistencyService;
    private final RepositoryScanner scanner;
    private final DataRootPaths paths;
    private final IpcProperties ipcProperties;
    private final String serviceVersion;

    public IpcServiceImpl(UserService userService,
                          BucketService bucketService,
                          ProjectService projectService,
                          FileService fileService,
                          BigFileService bigFileService,
                          TrashService trashService,
                          ShareService shareService,
                          ConfigService configService,
                          ServerConfigService serverConfigService,
                          SystemService systemService,
                          ConsistencyService consistencyService,
                          LinkConsistencyService linkConsistencyService,
                          RepositoryScanner scanner,
                          DataRootPaths paths,
                          IpcProperties ipcProperties,
                          @Value("${oss-manager.version:2.0.0}") String serviceVersion) {
        this.userService = userService;
        this.bucketService = bucketService;
        this.projectService = projectService;
        this.fileService = fileService;
        this.bigFileService = bigFileService;
        this.trashService = trashService;
        this.shareService = shareService;
        this.configService = configService;
        this.serverConfigService = serverConfigService;
        this.systemService = systemService;
        this.consistencyService = consistencyService;
        this.linkConsistencyService = linkConsistencyService;
        this.scanner = scanner;
        this.paths = paths;
        this.ipcProperties = ipcProperties;
        this.serviceVersion = serviceVersion;
    }

    @Override
    public byte[] handle(byte[] requestPayload) {
        long id = 0L;
        try {
            JsonNode root;
            try {
                root = mapper.readTree(requestPayload);
            } catch (Exception e) {
                throw new BizException(ErrorCode.JSON_PARSE_ERROR,
                        "IPC 请求 JSON 解析失败：" + e.getMessage());
            }
            if (root == null || !root.isObject()) {
                throw new BizException(ErrorCode.JSON_PARSE_ERROR,
                        "IPC 请求根节点必须是 JSON 对象");
            }
            JsonNode idNode = root.get("id");
            if (idNode != null && idNode.isIntegralNumber()) {
                id = idNode.asLong();
            }
            JsonNode opNode = root.get("op");
            if (opNode == null || !opNode.isString() || opNode.asText().isBlank()) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT, "op 不能为空");
            }
            String op = opNode.asText().trim();
            if (!PUBLIC_OPS.contains(op)) {
                JsonNode tokenNode = root.get("token");
                String token = tokenNode != null && tokenNode.isString() ? tokenNode.asText() : null;
                userService.authenticate(token);
            }
            JsonNode argsNode = root.get("args");
            if (argsNode == null || argsNode.isNull()) {
                argsNode = mapper.createObjectNode();
            }
            if (!argsNode.isObject()) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT, "args 必须是 JSON 对象");
            }

            Object data = dispatch(op, argsNode);
            return serialize(IpcResponse.success(id, data));
        } catch (BizException e) {
            return serialize(IpcResponse.failure(id, e.code().code(), e.getMessage()));
        } catch (Exception e) {
            log.error("IPC 请求处理失败（id={}）", id, e);
            return serialize(IpcResponse.failure(id, ErrorCode.INTERNAL_ERROR.code(),
                    ErrorCode.INTERNAL_ERROR.message()));
        }
    }

    private Object dispatch(String op, JsonNode args) {
        return switch (op) {
            case "hello" -> hello();
            case "system.ping" -> "服务正常";
            case "system.status" -> systemService.status();
            case "system.consistency" -> consistencyService.check();
            case "system.link_consistency" -> linkConsistencyService.check();
            case "system.link_consistency.repair" ->
                    linkConsistencyService.repair(requiredText(args, "password"));

            case "user.login" ->
                    userService.login(requiredText(args, "username"), requiredText(args, "password"));
            case "user.verify_password" -> {
                userService.verifyPassword(requiredText(args, "password"));
                yield new org.lazy.oss.data.vo.PasswordVerifyVO(true, "口令验证通过");
            }
            case "user.check" -> userService.check();
            case "user.profile" -> userService.profile();
            case "user.create" ->
                    userService.create(requiredText(args, "username"), requiredText(args, "password"));
            case "user.update", "user.password" -> userService.changePassword(
                    requiredText(args, "username"),
                    requiredText(args, "old_password"),
                    requiredText(args, "new_password"));
            case "user.reset", "user.delete" -> userService.reset();
            case "user.token.renew" ->
                    userService.renew(requiredText(args, "username"), requiredText(args, "password"));

            case "bucket.list" -> bucketService.list(page(args), size(args));
            case "bucket.create", "bucket.add" -> bucketService.create(requiredText(args, "name"));
            case "bucket.get", "bucket.info" -> bucketService.get(requiredText(args, "name"));
            case "bucket.use" -> bucketService.use(requiredText(args, "name"));
            case "bucket.delete" ->
                    bucketService.delete(requiredText(args, "name"), bool(args, "force", false));

            case "project.list" -> projectService.list(page(args), size(args));
            case "project.create", "project.add" -> projectService.create(requiredText(args, "name"));
            case "project.get", "project.info" -> projectService.get(requiredText(args, "name"));
            case "project.use" -> projectService.use(requiredText(args, "name"));
            case "project.delete" ->
                    projectService.delete(requiredText(args, "name"), bool(args, "force", false));

            case "file.upload" -> uploadFile(args);
            case "file.upload_url" -> fileService.uploadUrl(requiredText(args, "url"), optionalName(args));
            case "file.upload_big" -> uploadBigFile(args);
            case "file.list" -> fileService.list(page(args), size(args),
                    optionalText(args, "sort"), optionalText(args, "search"));
            case "file.list_big" -> fileService.listBig(page(args), size(args),
                    optionalText(args, "sort"), optionalText(args, "search"));
            case "file.get" -> fileService.get(identifier(args));
            case "file.download" -> fileDownload(args);
            case "file.delete" -> fileService.delete(identifier(args));
            case "file.delete_batch" -> fileService.deleteBatch(identifiers(args));

            case "trash.list" -> trashService.list(page(args), size(args));
            case "trash.get" -> trashService.get(requiredText(args, "trash_id"));
            case "trash.restore" ->
                    trashService.restore(requiredText(args, "trash_id"), bool(args, "force", false));
            case "trash.delete" ->
                    trashService.delete(requiredText(args, "trash_id"), bool(args, "force", false));
            case "trash.empty" -> trashService.empty(bool(args, "force", false));

            case "share.create", "share.add" -> shareService.create(new CreateShareRequest(
                    optionalText(args, "file_id"),
                    optionalText(args, "file_name"),
                    optionalInt(args, "expire_days"),
                    optionalInt(args, "max_downloads")));
            case "share.list" -> shareService.list(page(args), size(args));
            case "share.get", "share.info" -> shareService.info(requiredText(args, "share_id"));
            case "share.delete" ->
                    shareService.delete(requiredText(args, "share_id"), bool(args, "force", false));
            case "share.download" -> shareDownload(args);

            case "bigfile.init" -> bigFileInit(args);
            case "bigfile.upload_chunk" -> bigFileChunk(args);
            case "bigfile.status" -> bigFileService.status(requiredText(args, "upload_id"));
            case "bigfile.complete" -> bigFileService.complete(requiredText(args, "upload_id"));
            case "bigfile.abort" ->
                    bigFileService.abort(requiredText(args, "upload_id"), bool(args, "force", false));
            case "bigfile.list" -> bigFileService.list(page(args), size(args),
                    optionalText(args, "sort"), optionalText(args, "search"));
            case "bigfile.sessions" -> bigFileService.sessions(page(args), size(args));

            case "config.get", "config.list" -> configService.get();
            case "config.set_current" -> setCurrent(args);
            case "config.set_token_ttl" ->
                    configService.updateTokenTtl(requiredLong(args, "token_ttl_seconds"));
            case "config.set_max_upload_size" -> setMaxUploadSize(args);
            case "config.server.get" -> serverConfigService.get();
            case "config.server.set" -> updateServer(args);

            default -> throw new BizException(ErrorCode.NOT_FOUND, "未知操作：" + op);
        };
    }

    private IpcHelloVO hello() {
        return new IpcHelloVO(2, "oss-manager", serviceVersion,
                paths.root().toString(), ipcProperties.pipe(), ProcessHandle.current().pid(),
                true, PUBLIC_OPS, false, false);
    }

    private Object uploadFile(JsonNode args) {
        String source = requiredText(args, "source");
        String name = optionalName(args);
        String lower = source.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return fileService.uploadUrl(source, name);
        }
        Path file = localSource(source);
        String fileName = (name == null || name.isBlank()) ? file.getFileName().toString() : name;
        // 可选 project（桶固定使用当前 Bucket）；旧客户端不传时沿用当前 Project
        String project = optionalText(args, "project");
        long size;
        try {
            size = Files.size(file);
            try (InputStream input = Files.newInputStream(file)) {
                return fileService.upload(input, size, file.getFileName().toString(),
                        project, fileName);
            }
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "读取源文件失败：" + file + "，" + e.getMessage());
        }
    }

    private Object uploadBigFile(JsonNode args) {
        Path source = localSource(requiredText(args, "source"));
        String name = optionalName(args);
        String fileName = (name == null || name.isBlank())
                ? source.getFileName().toString() : name;
        Path temp = null;
        try {
            Files.createDirectories(paths.tempDir());
            temp = Files.createTempFile(paths.tempDir(), "ipc-big-", ".part");
            Files.copy(source, temp, StandardCopyOption.REPLACE_EXISTING);
            return fileService.importBigFile(temp, Files.size(temp), fileName,
                    null, null, optionalText(args, "md5"));
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "准备大文件导入失败：" + e.getMessage());
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // 导入成功时临时文件已经移走；失败时残留也无害
                }
            }
        }
    }

    private IpcDownloadVO fileDownload(JsonNode args) {
        FileService.Download download = fileService.download(identifier(args));
        FileRecord record = download.record();
        return new IpcDownloadVO(record.fileId(), record.fileName(), record.bucket(),
                record.project(), record.size(), record.md5(),
                mimeOrDefault(record.fileName()), download.path().toString());
    }

    private IpcShareDownloadVO shareDownload(JsonNode args) {
        String token = args.hasNonNull("token") ? requiredText(args, "token")
                : requiredText(args, "share_token");
        ShareService.Download download = shareService.download(token);
        return new IpcShareDownloadVO(download.fileName(),
                download.mimeType() == null ? "application/octet-stream" : download.mimeType(),
                download.size(), download.path().toString());
    }

    private Object bigFileInit(JsonNode args) {
        Long chunkSize = optionalLong(args, "chunk_size");
        return bigFileService.init(new BigFileInitRequest(
                requiredText(args, "file_name"),
                requiredLong(args, "size"),
                optionalText(args, "md5"),
                null, null, chunkSize));
    }

    private Object bigFileChunk(JsonNode args) {
        String uploadId = requiredText(args, "upload_id");
        int index = requiredInt(args, "index");
        String encoded = requiredText(args, "data_base64");
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.CHUNK_INVALID, "data_base64 不是合法的 Base64");
        }
        return bigFileService.uploadChunk(uploadId, index,
                new ByteArrayInputStream(bytes), bytes.length);
    }

    private ConfigEntity setCurrent(JsonNode args) {
        String bucket = optionalText(args, "bucket");
        if (bucket != null && bucket.isBlank()) {
            bucket = null;
        }
        final String requestedBucket = bucket;
        String project = optionalText(args, "project");
        if (project != null && project.isBlank()) {
            project = "";
        }
        final String requestedProject = project;

        String targetBucket = null;
        if (requestedBucket != null) {
            targetBucket = scanner.canonicalBucket(requestedBucket).orElseThrow(() ->
                    new BizException(ErrorCode.BUCKET_NOT_FOUND,
                            "Bucket 不存在：" + requestedBucket));
        }
        String targetProject = null;
        if (requestedProject != null && !requestedProject.isEmpty()) {
            String probeBucket = targetBucket != null
                    ? targetBucket : configService.get().currentBucket();
            targetProject = scanner.canonicalProject(probeBucket, requestedProject).orElseThrow(() ->
                    new BizException(ErrorCode.PROJECT_NOT_FOUND,
                            "Project 不存在：" + requestedProject));
        } else if (requestedProject != null) {
            targetProject = "";
        }
        return configService.updateCurrent(targetBucket, targetProject);
    }

    private ConfigEntity setMaxUploadSize(JsonNode args) {
        long bytes = SizeUtils.parseUploadSize(args.get("max_upload_size"));
        return configService.updateMaxUploadSize(bytes);
    }

    private Object updateServer(JsonNode args) {
        return serverConfigService.update(optionalBoolean(args, "enabled"),
                optionalText(args, "host"), optionalInt(args, "port"));
    }

    private Path localSource(String source) {
        Path path;
        try {
            path = Path.of(source).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "源文件路径非法：" + source);
        }
        if (!Files.isRegularFile(path)) {
            throw new BizException(ErrorCode.NOT_FOUND, "源文件不存在或不是普通文件：" + path);
        }
        return path;
    }

    private String mimeOrDefault(String fileName) {
        String mime = FileTypeUtils.mimeTypeOf(fileName);
        return mime == null ? "application/octet-stream" : mime;
    }

    private byte[] serialize(IpcResponse response) {
        try {
            return mapper.writeValueAsBytes(response);
        } catch (Exception e) {
            log.error("IPC 响应序列化失败", e);
            return "{\"id\":0,\"ok\":false,\"error\":{\"code\":\"OSS-800\",\"message\":\"服务内部错误\"}}"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static int page(JsonNode args) {
        return intValue(args, "page", 1);
    }

    private static int size(JsonNode args) {
        if (args.hasNonNull("size")) {
            return intValue(args, "size", 10);
        }
        return intValue(args, "page_size", 10);
    }

    private static String identifier(JsonNode args) {
        for (String key : List.of("identifier", "file_id", "name", "file_name")) {
            if (args.hasNonNull(key)) {
                return requiredText(args, key);
            }
        }
        throw new BizException(ErrorCode.INVALID_ARGUMENT, "identifier 不能为空");
    }

    private static String optionalName(JsonNode args) {
        if (args.hasNonNull("name")) {
            return optionalText(args, "name");
        }
        return optionalText(args, "file_name");
    }

    private static List<String> identifiers(JsonNode args) {
        JsonNode node = args.get("identifiers");
        if (node == null || !node.isArray()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "identifiers 必须是字符串数组");
        }
        List<String> values = new ArrayList<>();
        for (JsonNode item : node) {
            if (!item.isString()) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT,
                        "identifiers 的每一项都必须是字符串");
            }
            values.add(item.asText());
        }
        return values;
    }

    private static String requiredText(JsonNode args, String name) {
        String value = optionalText(args, name);
        if (value == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, name + " 不能为空");
        }
        return value;
    }

    private static String optionalText(JsonNode args, String name) {
        JsonNode node = args.get(name);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isString()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, name + " 必须是字符串");
        }
        return node.asText();
    }

    private static boolean bool(JsonNode args, String name, boolean defaultValue) {
        Boolean value = optionalBoolean(args, name);
        return value == null ? defaultValue : value;
    }

    private static Boolean optionalBoolean(JsonNode args, String name) {
        JsonNode node = args.get(name);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isBoolean()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, name + " 必须是布尔值");
        }
        return node.asBoolean();
    }

    private static long requiredLong(JsonNode args, String name) {
        JsonNode node = args.get(name);
        if (node == null || node.isNull()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, name + " 不能为空");
        }
        if (!node.isIntegralNumber()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, name + " 必须是整数");
        }
        return node.asLong();
    }

    private static Long optionalLong(JsonNode args, String name) {
        JsonNode node = args.get(name);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, name + " 必须是整数");
        }
        return node.asLong();
    }

    private static int requiredInt(JsonNode args, String name) {
        JsonNode node = args.get(name);
        if (node == null || node.isNull()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, name + " 不能为空");
        }
        return asInt(node, name);
    }

    private static Integer optionalInt(JsonNode args, String name) {
        JsonNode node = args.get(name);
        if (node == null || node.isNull()) {
            return null;
        }
        return asInt(node, name);
    }

    private static int intValue(JsonNode args, String name, int defaultValue) {
        JsonNode node = args.get(name);
        if (node == null || node.isNull()) {
            return defaultValue;
        }
        return asInt(node, name);
    }

    private static int asInt(JsonNode node, String name) {
        if (!node.isIntegralNumber()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, name + " 必须是整数");
        }
        long value = node.asLong();
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, name + " 超出整数范围");
        }
        return (int) value;
    }
}
