# oss-client-core 使用说明（普通 Java）

`oss-client-core.jar` 是 oss-manager 的轻量 Java SDK，不依赖 Spring，JDK 17 即可使用。它同时支持：

- **HTTP 模式**：调用 oss-manager 的 REST API，适合远程/跨进程访问。
- **Windows 命名管道模式**：直接连接本机的 `\\.\pipe\oss-manager.control`，不经过 HTTP 端口。

用法类似 JDBC 驱动：引入 jar，创建 `OssClient`，调用方法即可。所有远程调用都返回 `OssResult<T>`，也可以使用 `.orThrow()` 切换到异常风格。

## 1. 获取 jar

在 oss-manager 仓库构建：

```powershell
D:\apache-maven-3.8.4\bin\mvn.cmd -f sdk\pom.xml clean package
```

产物：

| 文件                                                               | 说明                       |
| ---------------------------------------------------------------- | ------------------------ |
| `sdk/oss-client-core/target/oss-client-core.jar`                 | 普通 Java 客户端，零必选第三方依赖     |
| `sdk/oss-spring-boot-starter/target/oss-spring-boot-starter.jar` | Spring Boot 自动配置 starter |


SDK 的 Maven 坐标为：

```xml
<dependency>
    <groupId>org.lazy</groupId>
    <artifactId>oss-client-core</artifactId>
    <version>3.0.0</version>
</dependency>
```

也可以先执行 `mvn -f sdk\pom.xml install` 把两个 jar 安装到本地仓库，再在项目中引用。

### 直接使用 jar 时的依赖

- HTTP 模式：只需要 `oss-client-core.jar` 和 JDK 17+。
- 命名管道模式：还需要 `net.java.dev.jna:jna:5.17.0`（Maven/Gradle 会通过传递依赖自动带入；手工拷贝 jar 时请把 JNA 一起放进 classpath）。
- 管道模式只支持 Windows；其他系统请使用 HTTP 模式。

## 2. 快速开始

### 2.1 HTTP + 账号密码

```java
import org.lazy.oss.sdk.Oss;
import org.lazy.oss.sdk.OssClient;
import org.lazy.oss.sdk.FileInfo;

try (OssClient oss = Oss.login(
        "http://localhost:4122", "lazy", "123456", "pet", "images")) {
    FileInfo file = oss.upload(java.nio.file.Path.of("D:/data/report.pdf"), "report.pdf").orThrow();
    System.out.println(file.fileId());
}
```

`Oss.login(...)` 会立即登录并设置 HttpClient 的连接超时、默认请求超时。更推荐的做法是用 builder 配置，以便控制超时、自动登录与自动上下文。

### 2.2 HTTP + 已有 token

```java
try (OssClient oss = Oss.http("http://localhost:4122", "你的访问令牌")) {
    var page = oss.listFiles(1, 20).orThrow();
    System.out.println(page.total());
}
```

### 2.3 命名管道

```java
import org.lazy.oss.sdk.Oss;
import org.lazy.oss.sdk.OssClient;

try (OssClient oss = Oss.pipe("oss-manager.control")) {
    oss.login("lazy", "123456").orThrow();
    oss.setCurrent("pet", "images").orThrow();
    var list = oss.listFiles(1, 10).orThrow();
    System.out.println(list.records());
}
```

管道名称可以写短名称，也可以写全名 `\\.\pipe\oss-manager.control`。服务端的管道必须与这里一致（服务端默认值就是 `oss-manager.control`）。

### 2.4 懒加载全局客户端（JDBC 风格）

```java
import org.lazy.oss.sdk.Oss;
import org.lazy.oss.sdk.OssClient;
import org.lazy.oss.sdk.OssClientConfig;

Oss.configure(OssClientConfig.builder()
        .http()
        .baseUrl("http://localhost:4122")
        .credentials("lazy", "123456")
        .bucket("pet").project("images")
        .build());

OssClient oss = Oss.get();      // 进程级默认客户端
try {
    var files = oss.listFiles(1, 20).orThrow();
} finally {
    oss.close();                // 应用关闭时清理
    Oss.shutdown();
}
```

`Oss.get()` 如果尚未配置，会按 `OSS_*` 环境变量懒创建一个默认客户端（默认 HTTP）。`Oss.configure(...)` 替换默认客户端时会关闭旧的默认客户端。多租户或多连接应用建议直接管理自己的 `OssClient` 实例，不要使用全局静态对象。

## 3. 配置

### 3.1 Builder

```java
import org.lazy.oss.sdk.OssClientConfig;
import org.lazy.oss.sdk.OssClient;
import java.time.Duration;

OssClientConfig config = OssClientConfig.builder()
        .http()                                  // 或 .pipe()
        .host("localhost").port(4122)            // 等价于 .baseUrl("http://localhost:4122")
        .pipeName("oss-manager.control")         // 仅管道模式使用
        .token("已有令牌")                        // 可选
        .credentials("lazy", "123456")           // 自动登录使用
        .bucket("pet")                           // HTTP 模式：客户端固定桶，随每次请求发送
        .project("images")                       // 可选默认项目，具体函数可覆盖
        .connectTimeout(Duration.ofSeconds(10))
        .requestTimeout(Duration.ofSeconds(30))
        .uploadTimeout(Duration.ofMinutes(30))
        .downloadTimeout(Duration.ofMinutes(30))
        .autoLogin(true)
        .build();

OssClient oss = new OssClient(config);           // 或 Oss.connect(config)
```

字段与默认值：

| 配置 | 默认值 | 说明 |
|---|---|---|
| `transport` | `HTTP` | `.http()` / `.pipe()` 或 `.transport(...)` |
| `baseUrl` | `http://localhost:4122` | HTTP 服务地址，末尾 `/` 自动去掉 |
| `host` / `port` | 无 / 4122 | HTTP 便捷配置；`host` 设置后等价于 `baseUrl=http://host:port` |
| `pipeName` | `\\.\pipe\oss-manager.control` | 短名称自动补全为全管道路径 |
| `token` | 无 | 已有 token |
| `username` / `password` | 无 | 自动登录、续期、改密使用 |
| `bucket` / `project` | 无 | HTTP 模式：客户端级固定桶与可选默认项目；每次请求通过 `X-OSS-Bucket` / `X-OSS-Project` 发送，**不会**调用全局 `config.set_current`。管道模式禁止配置（只能使用服务端全局当前桶/项目） |
| `connectTimeout` | 10s | HTTP 连接超时；管道连接重试窗口 |
| `requestTimeout` | 30s | 普通请求超时 |
| `uploadTimeout` | 30m | 上传、分片、导入超时 |
| `downloadTimeout` | 30m | 下载超时 |
| `autoLogin` | `true` | 首次需要认证且没有 token 时自动登录 |
| `autoContext` | `true` | 兼容保留；HTTP 模式配置了 `bucket` 后不再调用 `config.set_current` |

如果 HTTP 模式未显式设置 `baseUrl`/`host`，使用默认 `http://localhost:4122`。所有超时必须为正数。

### 3.2 环境变量

`OssClientConfig.builder()` 会读取以下环境变量作为兜底；显式 builder 设置优先：

| 环境变量 | 对应配置 |
|---|---|
| `OSS_BASE_URL` | `baseUrl` |
| `OSS_HOST` | `host` |
| `OSS_PORT` | `port` |
| `OSS_PIPE` | `pipeName` |
| `OSS_TOKEN` | `token` |
| `OSS_USERNAME` | `username` |
| `OSS_PASSWORD` | `password` |
| `OSS_BUCKET` | `bucket` |
| `OSS_PROJECT` | `project` |

注意：环境变量中没有 `OSS_TRANSPORT`，默认始终是 HTTP。如果希望仅用环境变量连接管道，代码中仍需调用 `.pipe()`，例如：

```java
OssClient oss = new OssClient(OssClientConfig.builder().pipe().build());
```

### 3.3 认证与上下文（3.0.0 起）

- 没有 token、`autoLogin=true` 且配置了用户名密码时，第一次调用需要认证的方法会自动执行 `user.login`。
- 服务端返回 `OSS-018/019`（未登录/token 失效）且配置了用户名密码时，SDK 会重新登录并重试一次。

**HTTP 模式的上下文**：

- 配置了 `bucket` 时，每个 HTTP 请求自动携带 `X-OSS-Bucket`（和配置的 `X-OSS-Project`，若有），请求级上下文互不影响；**不会**调用全局 `config.set_current`，也不会改变服务端全局当前上下文。
- 未配置 `bucket` 时，不发送上下文请求头，完全使用服务端全局当前桶/项目（兼容旧行为，仍可用 `useBucket`/`useProject`/`setCurrent` 修改全局上下文）。
- 只配置 `bucket` 不配置 `project` 时，只发送 `X-OSS-Bucket`；需要 Project 的操作必须在具体函数里补 `project` 参数，否则服务端返回 `OSS-306`；不会回退到全局 Project。
- 具体函数传入的 `project` 只覆盖本次请求，不改变客户端默认 `project`，也不影响其他线程。
- 配置了 `bucket` 的 HTTP 客户端调用 `useBucket`/`useProject`/`setCurrent` 会直接返回 `OSS-001`（禁止修改服务端全局上下文）。

**管道模式的上下文**：

- 管道模式始终使用服务端全局当前桶/项目，协议不携带请求级上下文。
- 管道模式下配置 `bucket`/`project` 会在创建 `OssClient` 时抛出 `IllegalArgumentException`。
- 多 Bucket / Project 并发访问请使用 HTTP 模式，为每个上下文创建一个 `OssClient`。

```java
// 两个独立上下文（类似 JDBC 多连接/多数据库），可并发使用
OssClient project01 = new OssClient(OssClientConfig.builder()
        .http().host("192.168.31.50").port(4122)
        .credentials("lazy", "123456")
        .bucket("pet").project("images")
        .build());
OssClient project02 = new OssClient(OssClientConfig.builder()
        .http().host("192.168.31.50").port(4122)
        .credentials("lazy", "123456")
        .bucket("qing-ling-music").project("audio")
        .build());

// 具体函数临时选择项目，只影响本次请求
project01.listFiles(1, 20, "name", null, "banner").orThrow();
project02.getFile("song.mp3", "audio").orThrow();
```

服务端是**单账号**模型：`createUser` 只在没有账号且文件库为空时成功；如果已经存在账号，请直接登录。服务端也不再默认创建 `lazy/123456` 和 `pet/images`。

## 4. 结果与错误

```java
OssResult<FileInfo> result = oss.getFile("missing.txt");
if (result.isFailure()) {
    OssError error = result.error();
    System.out.println(error.code() + " / " + error.message() + " / " + error.httpStatus());
    if (error.isUnauthorized()) {
        // OSS-018 或 OSS-019
    }
    if (error.isConfirmRequired()) {
        // OSS-016，需要 force=true 或用户确认
    }
}
FileInfo file = result.orThrow();   // 失败时抛出 OssException
```

`OssResult<T>` 常用方法：

| 方法 | 说明 |
|---|---|
| `isOk()` / `isFailure()` | 判断成功/失败 |
| `data()` / `value()` | 成功数据 |
| `error()` | 失败提供 `OssError(code, message, httpStatus)` |
| `orElse(T)` | 失败时返回兜底值 |
| `orThrow()` | 失败时抛出 `OssException` |
| `map(Function)` | 转换成功数据 |

`OssError` 的 `httpStatus` 在远程 HTTP 错误时是服务端 HTTP 状态码；本地校验错误为 `0`。`OssException` 提供 `code()`、`httpStatus()`、`error()`。

SDK 不打印日志，也不捕获业务异常；请按项目需要处理返回的 `OssResult` 或捕获 `OssException`。

## 5. API 总览

以下方法全部在 `OssClient` 上（`Oss` 只是静态创建/全局客户端门面）。

### 5.1 系统

| 方法 | 说明 |
|---|---|
| `ping()` | 公开健康检查，返回服务端消息字符串 |
| `status()` | `SystemStatusInfo`：主机、端口、数据目录、配置、当前用户 |
| `consistency()` | `ConsistencyReportInfo`：只读数据一致性报告 |
| `linkConsistency()` | `LinkConsistencyReportInfo`：只读链接一致性检查（持久化链接前缀 vs 当前访问前缀） |
| `repairLinkConsistency(password)` | 口令确认后批量修正持久化链接前缀，返回 `LinkConsistencyRepairInfo(updatedCount, baseUrl, message, report)`；空口令 `OSS-001`，错口令 `OSS-020` |

### 5.2 用户

| 方法 | 说明 |
|---|---|
| `createUser(username, password)` | 创建唯一账号，公开接口，无需 token |
| `login()` / `login(username, password)` | 登录并把 token 保存在客户端内 |
| `currentUser()` | 当前登录用户信息 |
| `checkUser()` | 是否存在可用账号，**仅管道模式**；HTTP 返回 `OSS-800` |
| `changePassword(old, new)` / `changePassword(user, old, new)` | 修改密码；旧密码必须正确 |
| `renewToken()` | 用配置的用户名密码换取新 token |
| `resetUser()` | 删除账号与全部业务数据，**仅管道模式**；HTTP 返回 `OSS-800` |

`changePassword` 的重要语义：第一次修改只更新密码；第二次修改会删除全部业务数据（保留日志）并移除账号。第二次修改返回 `dataDeleted=true` 时 SDK 会清空内存中的 token，需要重新创建账号。详见服务端 `docs/ipc-protocol.md`。

```java
OssClient oss = new OssClient(OssClientConfig.builder()
        .pipe().credentials("lazy", "oldpass").build());

oss.login("lazy", "oldpass").orThrow();
oss.changePassword("oldpass", "newpass").orThrow();
// 第二次修改会清空数据；调用前请确认
var changed = oss.changePassword("newpass", "another").orThrow();
System.out.println(changed.dataDeleted());
```

### 5.3 桶与项目上下文

| 方法 | 说明 |
|---|---|
| `listBuckets()` / `listBuckets(page, size)` | 桶分页 |
| `createBucket(name)` | 创建桶；返回 `BucketCreateInfo(bucket, renamed, note, current)` |
| `getBucket(name)` | 桶详情 |
| `useBucket(name)` | 切换当前桶（服务端会清空当前项目） |
| `deleteBucket(name, force)` | 删除桶；非空必须 `force=true` |
| `listProjects()` / `listProjects(page, size)` | 客户端上下文桶（未配置 bucket 时为服务端全局当前桶）的项目分页 |
| `createProject(name)` | 在当前上下文的桶下创建项目 |
| `getProject(name)` | 项目详情 |
| `useProject(name)` | 切换服务端全局当前项目（配置了客户端 bucket 的 HTTP 客户端不可用，返回 `OSS-001`） |
| `deleteProject(name, force)` | 删除项目；非空必须 `force=true` |
| `setCurrent(bucket, project)` | 设置服务端全局当前上下文（配置了客户端 bucket 的 HTTP 客户端不可用） |

HTTP 模式配置了 `bucket` 时，桶/项目操作使用该客户端上下文，不依赖服务端全局当前上下文；未配置 `bucket` 的 HTTP 客户端与管道模式仍使用全局当前上下文，`useBucket`/`useProject`/`setCurrent` 可正常切换。

### 5.4 普通文件

| 方法 | 说明 |
|---|---|
| `upload(Path)` / `upload(Path, name)` | 上传本地文件到客户端上下文的桶 + 默认项目（无客户端上下文时用全局当前上下文） |
| `upload(Path, name, project)` / `uploadToProject(Path, project)` | 上传本地文件到客户端桶的指定项目（只覆盖本次请求的 project，桶不能按次指定） |
| `upload(fileName, byte[])` / `upload(fileName, byte[], name)` | 上传内存字节到客户端上下文的桶 + 默认项目 |
| `upload(fileName, byte[], name, project)` / `uploadToProject(fileName, byte[], project)` | 上传内存字节到客户端桶的指定项目（只覆盖本次请求的 project） |
| `uploadUrl(url)` / `uploadUrl(url, fileName)` / `uploadUrl(url, fileName, project)` | 服务端按 URL 拉取并保存文件；`project` 可覆盖本次请求项目 |
| `verifyPassword(password)` | 校验当前账号口令（批量上传/危险操作前确认；返回值 `PasswordVerifyInfo(valid, message)`）；空口令 `OSS-001`，错口令 `OSS-020` |
| `listFiles()` / `listFiles(page, size)` / `listFiles(page, size, sort, search)` | 普通文件分页；`sort` 支持 `name/size/id` |
| `listFiles(page, size, sort, search, project)` | 指定本次请求的项目（仅覆盖本次） |
| `listBigFiles()` / `listBigFiles(page, size, sort, search)` / `listBigFiles(..., project)` | 只列出大文件记录；支持本次请求 project 覆盖 |
| `getFile(identifier)` / `getFile(identifier, project)` | 文件 ID 或文件名（在客户端上下文的桶/项目内查找） |
| `deleteFile(identifier)` / `deleteFile(identifier, project)` | 删除到回收站 |
| `deleteFiles(List<String> identifiers)` / `deleteFiles(identifiers, project)` | 批量删除，最多 100 项，返回部分成功结果 |
| `preview(identifier)` / `preview(identifier, project)` | 读取预览字节，**仅 HTTP**；管道返回 `OSS-800` |
| `download(identifier, Path target)` / `download(identifier, target, project)` | 下载到本地文件并覆盖已存在目标 |
| `importBigFile(Path)` / `importBigFile(Path, name, md5)` | 直接把服务端本机文件登记为大文件，**仅管道**；HTTP 返回 `OSS-800` |

`identifier` 既可以是 `oss-file-...` / `oss-big-file-...` 文件 ID，也可以是文件名。文件名只在目标桶和项目内解析：HTTP 配置了 `bucket` 时由请求上下文决定；未配置 `bucket` 或管道模式则依赖服务端全局当前上下文。

```java
// 上传到客户端配置的桶 + 默认项目
FileInfo saved = oss.upload(Path.of("D:/data/a.txt"), "a.txt").orThrow();

// 上传到客户端桶下的指定项目（project 覆盖本次请求；桶由 OssClientConfig.bucket 固定）
FileInfo toOther = oss.upload(Path.of("D:/data/a.txt"), "a.txt", "other").orThrow();
FileInfo bytesToOther = oss.upload("note.txt", bytes, null, "other").orThrow();
// project 必须已存在于客户端桶下；不存在的项目返回 OSS-204；
// 指定 project 只影响本次请求的落点与判重范围，不会改变客户端默认配置或服务端全局上下文。
```

// 批量/危险操作前校验当前账号口令（例如本地文件夹批量上传前的确认；不影响当前 token）
PasswordVerifyInfo verified = oss.verifyPassword("123456").orThrow();
System.out.println(verified.valid() + " " + verified.message());

// 本地文件夹批量上传：SDK 不提供服务端目录扫描；自行遍历本地目录并逐个 upload
try (var paths = java.nio.file.Files.list(Path.of("D:/photos"))) {
    for (Path photo : paths.filter(java.nio.file.Files::isRegularFile).toList()) {
        try {
            oss.upload(photo).orThrow(); // 当前桶 + 当前项目；同名/同内容会返回 OSS-105 / OSS-304
        } catch (org.lazy.oss.sdk.OssException e) {
            System.out.println(photo.getFileName() + " 上传失败：" + e.error().message());
        }
    }
}

// 列出并查找
OssPage<FileInfo> page = oss.listFiles(1, 20, "name", "a").orThrow();
FileInfo found = oss.getFile("a.txt").orThrow();

// 下载（目标父目录会自动创建，存在则覆盖）
DownloadLocation location = oss.download(found.fileId(), Path.of("D:/tmp/a.txt")).orThrow();
System.out.println(location.path());

// 删除
FileDeleteInfo deleted = oss.deleteFile(found.fileId()).orThrow();
```

### 5.5 大文件

| 方法 | 说明 |
|---|---|
| `uploadBig(Path)` / `uploadBig(Path, name, chunkSize)` / `uploadBig(Path, name, chunkSize, project)` | 计算 MD5、初始化会话、按分片上传、完成；返回 `BigFileCompleteInfo`；`project` 只覆盖初始化请求的目标项目 |
| `initBigFile(fileName, size, md5, chunkSize)` / `initBigFile(..., project)` | 初始化大文件上传会话；`project` 仅覆盖本次请求 |
| `bigFileStatus(uploadId)` | 会话状态（已上传/缺失分片） |
| `uploadBigChunk(uploadId, index, byte[] data)` | 上传一个分片；HTTP 为 multipart，管道为 base64 请求 |
| `completeBigFile(uploadId)` | 合并分片并生成大文件记录 |
| `abortBigFile(uploadId, force)` | 取消会话；`force=true` 可直接取消 |
| `bigFileSessions()` / `bigFileSessions(page, size)` | 当前账号的大文件会话分页 |

默认分片大小是 8 MiB，最大 10 MiB。服务端默认大文件上限 8 GiB、会话 24 小时、每账号最多 4 个活跃会话；这些默认值可通过服务端配置文件调整。

`uploadBig` 是“一条龙”同步方法，会顺序上传所有分片；大文件上传应使用较长超时（默认 30 分钟）并在业务线程之外执行。`CompleteInfo.file()` 是普通 `FileInfo`，大文件 ID 形如 `oss-big-file-YYYYMMDD-N`。

```java
BigFileCompleteInfo complete = oss.uploadBig(Path.of("D:/data/movie.mp4"), null, 8 * 1024 * 1024).orThrow();
FileInfo big = complete.file();
```

### 5.6 回收站

| 方法 | 说明 |
|---|---|
| `listTrash()` / `listTrash(page, size)` | 回收站分页 |
| `getTrash(trashId)` | 回收站条目详情 |
| `restoreTrash(trashId, force)` | 恢复；失败冲突时可带 `force` |
| `deleteTrash(trashId, force)` | 永久删除一条回收站记录 |
| `emptyTrash(force)` | 清空回收站；必须 `force=true` |

`trashId` 是形如 `oss-trash-...` 的回收站条目 ID，**不是**文件名。普通文件的删除和恢复都经过回收站。

### 5.7 分享

| 方法 | 说明 |
|---|---|
| `createShare(identifier, expireDays, maxDownloads)` / `createShare(..., project)` | 按文件 ID 或文件名创建分享；`project` 仅覆盖本次请求 |
| `createShareByFileId(fileId, expireDays, maxDownloads[, project])` | 明确按文件 ID |
| `createShareByFileName(fileName, expireDays, maxDownloads[, project])` | 明确按文件名 |
| `listShares()` / `listShares(page, size)` | 有效分享分页 |
| `getShare(shareId)` | 分享详情 |
| `deleteShare(shareId, force)` | 删除分享；必须传 `force=true` |
| `downloadShare(shareToken, Path target)` | 公开分享下载到本地 |

`expireDays` 与 `maxDownloads` 省略时使用服务端默认值。`ShareCreateInfo.shareUrl` 是可直接给浏览器/HTTP 客户端使用的公开链接：`http://host:port/api/share/s/<token>`。

```java
ShareCreateInfo share = oss.createShare("a.txt", 7, 100).orThrow();
System.out.println(share.shareUrl());
oss.downloadShare(share.token(), Path.of("D:/tmp/shared-a.txt")).orThrow();
oss.deleteShare(share.shareId(), true).orThrow();
```

### 5.8 配置

| 方法 | 说明 |
|---|---|
| `getConfig()` | 完整配置，包括当前用户/桶/项目、上传上限、token TTL 等 |
| `setCurrent(bucket, project)` | 设置当前桶/项目 |
| `setTokenTtl(seconds)` | 修改 token 有效期（秒） |
| `setMaxUploadSize(long bytes)` / `setMaxUploadSize(String size)` | 修改普通上传上限，如 `"10MB"` |
| `getServerConfig()` | 监听地址配置 `ServerConfigInfo` |
| `updateServerConfig(enabled, host, port)` | 修改监听配置，可返回 `restartRequired=true` |

上传大小字符串支持纯字节数或 `KB/MB/GB`（例如 `10MB`、`1GB`），范围 1 KB 到 100 GB；服务端会校验范围。普通文件上传与大文件上限是两套独立配置。

### 5.9 客户端属性

| 方法 | 说明 |
|---|---|
| `config()` | 不可变配置 |
| `mode()` | `"http"` 或 `"pipe"` |
| `token()` / `setToken(token)` | 读写当前 token（例如持久化 token 后恢复） |
| `close()` | 释放客户端资源；线程安全、可重复调用 |

`OssClient` 内部按需登录、按 token 保护并发；可在多个线程间共享同一个实例。不要把用户名密码或 token 写入应用日志。

## 6. 两种模式的差异

| 能力 | HTTP | Windows 命名管道 |
|---|---|---|
| 登录、创建用户、改密码、续期、配置、桶、项目、普通文件、普通 URL 上传、回收站、分享 | 支持 | 支持 |
| `checkUser()` | `OSS-800` | 支持 |
| `resetUser()` | `OSS-800` | 支持 |
| `preview()` | 支持 | `OSS-800` |
| `download()` | 流式下载到目标路径 | 服务端返回路径后由 SDK 复制 |
| `importBigFile()` | `OSS-800` | 支持 |
| `uploadBig()` 分片 | multipart 上传 | base64 JSON 帧上传 |
| 传输方式 | `http://host[:port]` | `\\.\pipe\oss-manager.control` |

管道是 Windows 本机 IPC，客户端和服务需要同机；使用 `importBigFile` 或 `download` 时涉及服务端本机路径，因此同机是必要前提。

## 7. 常见问题

- **`OSS-018`**：未登录或 token 无效。先 `login()`，或在配置里提供用户名密码并打开 `autoLogin`。
- **`OSS-019`**：token 过期。SDK 在配置了用户名密码时会自动重新登录并只重试一次。
- **`OSS-016`**：目标非空/需要确认。删除非空桶/项目、删除分享、清空回收站都要传 `force=true`。
- **`OSS-003`**：创建用户时账号已存在或数据非空。
- **`OSS-020`**：修改密码时旧密码错误。
- **HTTP 401**：HTTP 模式认证失败，服务端只接受 `X-OSS-Token`；SDK 已自动处理响应头。
- **管道连接失败**：确认服务正在运行、管道名称一致、操作系统为 Windows，并检查 `OSS_PIPE` 或服务端 `--oss.ipc.pipe`。
- **特殊字符文件名**：SDK 的 HTTP 传输会对 URL 路径段编码；服务端对文件名 URL 也会容错解码。服务端记录里的展示用 URL 仍按项目既有约定生成（原始文件名，不保证浏览器直接可点）。
- **`autoContext` 没生效**：HTTP 模式配置 `bucket` 后不再调用 `config.set_current`，而是每次请求带 `X-OSS-Bucket`/`X-OSS-Project` 请求头；请确认服务端为 3.0.0+（旧服务端会忽略这些请求头）。管道模式始终使用服务端全局当前上下文。

## 8. 完整示例

```java
import org.lazy.oss.sdk.*;
import java.nio.file.Path;
import java.time.Duration;

public class OssDemo {
    public static void main(String[] args) {
        try (OssClient oss = new OssClient(OssClientConfig.builder()
                .http()
                .baseUrl("http://localhost:4122")
                .credentials("lazy", "123456")
                .bucket("pet")
                .project("images")
                .requestTimeout(Duration.ofSeconds(30))
                .build())) {

            oss.login().orThrow();                    // 显式登录
            FileInfo file = oss.upload(Path.of("D:/data/hello.txt"), "hello.txt").orThrow();
            System.out.println("fileId=" + file.fileId());

            OssPage<FileInfo> page = oss.listFiles(1, 20, "name", "hello").orThrow();
            System.out.println("total=" + page.total());

            oss.download(file.fileId(), Path.of("D:/tmp/hello.txt")).orThrow();
            ShareCreateInfo share = oss.createShare(file.fileId(), 7, 0).orThrow();
            System.out.println("share=" + share.shareUrl());
            oss.downloadShare(share.token(), Path.of("D:/tmp/shared-hello.txt")).orThrow();

            oss.deleteFile(file.fileId()).orThrow();
            var trash = oss.listTrash(1, 20).orThrow();
            if (!trash.records().isEmpty()) {
                oss.restoreTrash(trash.records().get(0).trashId(), false).orThrow();
            }
        }
    }
}
```

## 9. 相关文档

- Spring Boot 接入：[oss-springboot.md](oss-springboot.md)
- 服务端 HTTP/IPC 契约：[ipc-protocol.md](ipc-protocol.md)
- 项目说明：[../README.md](../README.md)
