# oss-spring-boot-starter 使用说明

面向 Spring Boot 3 应用，把 oss-manager 的文件能力封装成一个自动配置的 `OssClient` Bean。支持两种连接方式：

- **HTTP 网络模式**：通过 `http://localhost:4122` 访问 oss-manager 的 REST API。
- **Windows 命名管道模式**：通过 `\\.\pipe\oss-manager.control` 访问服务，适合本机 CLI/桌面程序使用。

本项目默认使用 Spring Boot 3.3.5 / Java 17 构建，已经通过 SDK 单元测试以及 HTTP、命名管道的真实服务冒烟测试。

## 1. 产物与依赖

先在本仓库构建：

```powershell
D:\apache-maven-3.8.4\bin\mvn.cmd -f sdk\pom.xml clean package
```

生成：

| 文件 | 位置 |
|---|---|
| `oss-client-core.jar` | `sdk/oss-client-core/target/oss-client-core.jar` |
| `oss-spring-boot-starter.jar` | `sdk/oss-spring-boot-starter/target/oss-spring-boot-starter.jar` |

如果使用 Maven 本地仓库方式，先在仓库根目录执行：

```powershell
D:\apache-maven-3.8.4\bin\mvn.cmd -f sdk\pom.xml install
```

然后在业务 Spring Boot 项目中引入：

```xml
<dependency>
    <groupId>org.lazy</groupId>
    <artifactId>oss-spring-boot-starter</artifactId>
    <version>3.0.0</version>
</dependency>
```

Gradle：

```groovy
implementation 'org.lazy:oss-spring-boot-starter:3.0.0'
```

Spring Boot 应用通常已经有 Web 依赖；如果要使用自带的 Actuator 健康检查，还需要 `spring-boot-starter-actuator`。`oss-client-core` 通过传递依赖引入 `net.java.dev.jna:jna:5.17.0`；管道模式依赖它，使用 Maven/Gradle 时不需要手工加。

如果直接拷贝 jar 使用，除了两个 SDK jar，还需要把 `jna-5.17.0.jar` 放进 classpath（只有管道模式才会真正加载 JNA）。

## 2. 配置属性

自动配置前缀为 `oss`，完整属性如下：

| 属性 | 默认值 | 说明 |
|---|---|---|
| `oss.enabled` | `true` | 是否启用 SDK 自动配置 |
| `oss.transport` | `http` | `http`（也接受 `network`）或 `pipe`（也接受 `named-pipe`） |
| `oss.base-url` | `http://localhost:4122` | HTTP 服务地址；末尾斜杠会自动去掉 |
| `oss.host` | 无 | HTTP 服务主机/IP；与 `oss.port` 配合，等价于 `base-url=http://host:port` |
| `oss.port` | 无 | HTTP 服务端口（1~65535）；设置 `host` 时默认 4122 |
| `oss.pipe-name` | `\\.\pipe\oss-manager.control` | 命名管道名；短名称会补全为 `\\.\pipe\<name>` |
| `oss.token` | 无 | 已有访问令牌，优先级高于自动登录 |
| `oss.username` | 无 | 自动登录、令牌续期、修改密码时使用的用户名 |
| `oss.password` | 无 | 对应密码 |
| `oss.bucket` | 无 | HTTP 模式客户端固定桶（每请求通过 `X-OSS-Bucket` 发送）；管道模式禁止配置 |
| `oss.project` | 无 | HTTP 模式可选默认项目（每请求通过 `X-OSS-Project` 发送）；管道模式禁止配置 |
| `oss.connect-timeout` | `10s` | HTTP 连接超时，也用于管道连接重试窗口 |
| `oss.request-timeout` | `30s` | 普通请求超时 |
| `oss.upload-timeout` | `30m` | 文件上传/大文件分片/导入超时 |
| `oss.download-timeout` | `30m` | 下载超时 |
| `oss.auto-login` | `true` | 没有 token 且有用户名密码时，首次需要认证的调用自动登录 |
| `oss.auto-context` | `true` | 兼容保留；HTTP 模式配置 `bucket` 后改为请求级上下文（请求头），不再调用全局 `config.set_current` |
| `oss.exception-advice` | `true` | Web 应用存在时注册 `OssException` 的统一异常处理 |
| `oss.health-indicator` | `true` | Actuator 存在时注册 `ossHealthIndicator` |

时间格式使用 Spring Boot 支持的 `Duration` 语法，例如 `10s`、`500ms`、`30m`。

> 环境变量兜底仅来自 `oss-client-core` 的构建器：`OSS_BASE_URL`、`OSS_HOST`、`OSS_PORT`、`OSS_PIPE`、`OSS_TOKEN`、`OSS_USERNAME`、`OSS_PASSWORD`、`OSS_BUCKET`、`OSS_PROJECT`。YAML/属性中的非空值优先。传输方式请显式写 `oss.transport=pipe`，不要只依赖 `OSS_PIPE` 自动切换。
> HTTP 模式配置 `bucket` 后，不同 `OssClient` 可并发访问不同桶/项目；管道模式只能使用服务端全局当前上下文，配置 `bucket`/`project` 会报错。

### 2.1 HTTP + 自动登录

```yaml
oss:
  transport: http
  base-url: http://localhost:4122
  username: lazy
  password: 123456
  bucket: pet
  project: images
  auto-login: true
  request-timeout: 30s
  upload-timeout: 30m
```

### 2.2 HTTP + 已有 token

```yaml
oss:
  transport: http
  base-url: http://localhost:4122
  token: 0123456789abcdef0123456789abcdef
  bucket: pet
  project: images
```

### 2.3 命名管道（Windows 服务/CLI）

```yaml
oss:
  transport: pipe
  pipe-name: oss-manager.control
  username: lazy
  password: 123456
  bucket: pet
  project: images
```

管道名称必须与 oss-manager 服务端一致。服务端默认管道为 `\\.\pipe\oss-manager.control`；服务端可以用 `OSS_PIPE` 或 `--oss.ipc.pipe=...` 改变它。管道是 Windows 本机机制，不能跨机器使用；服务和客户端需要运行在同一台 Windows 机器上。

## 3. 注入和使用

自动配置会提供一个 `OssClient` 单例。业务代码直接注入即可：

```java
import org.lazy.oss.sdk.OssClient;
import org.lazy.oss.sdk.FileInfo;
import org.springframework.stereotype.Service;

import java.nio.file.Path;

@Service
public class DocumentService {
    private final OssClient oss;

    public DocumentService(OssClient oss) {
        this.oss = oss;
    }

    public FileInfo save(Path localFile) {
        // orThrow() 会把 OSS 错误转换成 OssException
        return oss.upload(localFile, "report.pdf").orThrow();
    }
}
```

`OssClient` 是线程安全的；可以把它当普通单例 Bean 使用。它实现了 `AutoCloseable`，容器关闭时会进行资源清理；如果自己创建客户端，请使用 `try-with-resources`。也可以额外在自己的 `@PreDestroy` 中调用 `close()`（重复关闭是安全的）。

### 3.1 常用方法

```java
OssResult<String> ping = oss.ping();
OssResult<OssPage<FileInfo>> files = oss.listFiles(1, 20, "name", "report");
FileInfo file = oss.getFile("report.pdf").orThrow();
byte[] preview = oss.preview(file.fileId()).orThrow();          // 仅 HTTP
OssResult<DownloadLocation> downloaded =
        oss.download(file.fileId(), Path.of("D:/tmp/report.pdf"));
ShareCreateInfo share = oss.createShare(file.fileId(), 7, 100).orThrow();
Path shared = Path.of("D:/tmp/shared.pdf");
oss.downloadShare(share.token(), shared).orThrow();             // 公开分享下载
oss.deleteFile(file.fileId()).orThrow();

// 上传到当前桶下的指定项目（project 可选，桶固定为当前配置的桶）
FileInfo archived = oss.upload(Path.of("D:/data/report.pdf"), "report.pdf", "archive").orThrow();

// 批量/危险操作前校验当前账号口令
PasswordVerifyInfo verified = oss.verifyPassword("123456").orThrow();
System.out.println(verified.valid() + " " + verified.message());
```

完整 API 与结果模型见 [oss-java.md](oss-java.md)。

### 3.2 首次创建账号

服务端不再内置固定的 `lazy/123456` 账号。首次使用某个空数据目录时，需要先创建账号：

```java
// user.create 是公开接口，不需要 token；HTTP 和管道模式都可用
oss.createUser("lazy", "123456").orThrow();
```

之后配置中的 `username/password` 才能自动登录。若账号已经存在，创建操作会返回冲突（`OSS-003`）。HTTP 模式没有 `checkUser`，管道模式可先调用 `oss.checkUser()` 判断是否已有账号。

## 4. 两种模式的差异

SDK 统一了大部分方法，但服务端两种协议的能力并不完全相同：

| 能力 | HTTP | 命名管道 |
|---|---|---|
| 用户登录/创建/改密码/续期 | 支持 | 支持 |
| `checkUser()` / `resetUser()` | 不支持（返回 `OSS-800`） | 支持 |
| 普通上传、URL 上传、列文件、删除、回收站、分享 | 支持 | 支持 |
| `preview()` | 支持 | 不支持（`OSS-800`），建议 HTTP 或 `download()` |
| `download()` | 流式下载到本地目标 | 服务端返回本地路径，SDK 从该路径复制 |
| `uploadBig()` 分片上传 | multipart 分片 | 分片内容 base64 走 IPC |
| `importBigFile()` 直接导入 | 不支持（`OSS-800`） | 支持，source 路径由服务端读取 |
| 文件上传数据来源 | SDK 上传字节流 | 本地路径由服务端读取；字节数组由 SDK 写入临时文件 |

命名管道模式要求服务和客户端同机运行，因此 `download()`/`importBigFile()` 涉及的服务端路径对客户端可用。HTTP 模式下客户端上传路径中的文件时，SDK 读取文件后发送字节，不要求服务端能访问该路径。

## 5. 错误处理

所有远程调用返回 `OssResult<T>`：

```java
OssResult<FileInfo> result = oss.getFile("not-found.txt");
if (result.isFailure()) {
    OssError error = result.error();
    log.warn("code={}, message={}, httpStatus={}", error.code(), error.message(), error.httpStatus());
}
```

或者使用异常风格：

```java
try {
    FileInfo file = oss.getFile("not-found.txt").orThrow();
} catch (OssException e) {
    log.warn("code={}, status={}, message={}", e.code(), e.httpStatus(), e.getMessage());
}
```

启用 `oss.exception-advice=true` 时，Spring MVC 会把从 Controller 抛出的 `OssException` 转成与服务端一致的信封：

```json
{"ok":false,"error":{"code":"OSS-002","message":"文件不存在"}}
```

HTTP 状态码优先使用服务端返回的状态；本地校验错误（`httpStatus=0`）返回 HTTP 500。通用异常、参数校验等不在本 SDK 的处理范围内。`OssError.isUnauthorized()` 可判断 `OSS-018/019`，`isConfirmRequired()` 可判断 `OSS-016`。

## 6. Actuator 健康检查

当 classpath 存在 Actuator 且 `oss.health-indicator=true` 时，会注册名为 `ossHealthIndicator` 的 `HealthIndicator`。它调用公开 ping 并输出当前传输模式：

```json
{
  "status": "UP",
  "details": {
    "mode": "http",
    "message": "服务正常"
  }
}
```

不需要健康检查时设置 `oss.health-indicator: false`。

## 7. 完整示例：配置 + Controller

```yaml
oss:
  transport: pipe
  pipe-name: oss-manager.control
  username: lazy
  password: 123456
  exception-advice: true
```

```java
@RestController
@RequestMapping("/documents")
public class DocumentController {
    private final OssClient oss;

    public DocumentController(OssClient oss) {
        this.oss = oss;
    }

    @PostMapping
    public FileInfo upload(@RequestParam MultipartFile file) throws Exception {
        return oss.upload(file.getOriginalFilename(), file.getBytes()).orThrow();
    }

    @GetMapping
    public OssPage<FileInfo> list(@RequestParam(defaultValue = "1") int page,
                                  @RequestParam(defaultValue = "20") int size) {
        return oss.listFiles(page, size).orThrow();
    }

    @GetMapping("/{id}/download")
    public DownloadLocation download(@PathVariable String id) {
        return oss.download(id, Path.of("D:/data/download", id)).orThrow();
    }
}
```

## 8. 注意事项

1. 修改密码的第二次修改以及重置用户会**删除业务数据**，生产环境请先备份并确认调用意图。
2. `config.server.set` 修改监听地址/端口后返回 `restartRequired=true`，需要重启服务端。
3. 大文件自动分片默认 8 MiB，最大 10 MiB；服务端默认大文件上限 8 GiB。详见 [oss-java.md](oss-java.md)。
4. 若服务端启用了认证，不要把 token、密码写进日志或前端响应。
5. 本 SDK 构建依赖 `org.lazy:oss-client-core:3.0.0`；单独发布 starter 时也要同时发布 core 和它依赖的 JNA。
