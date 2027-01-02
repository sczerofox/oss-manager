# oss-spring-boot-starter 接入指南

`oss-spring-boot-starter` 把 oss-manager 的 Java SDK 封装成 Spring Boot 自动配置：引入依赖并写好 `oss.*` 配置后，业务代码直接注入 `OssClient` 即可使用，不需要手工创建客户端、拼接 URL 或处理 token 头。

> 适用版本：SDK `org.lazy:oss-spring-boot-starter:3.1.0`（基于 Spring Boot 3.3.5 / Java 17 构建）。需要服务端 oss-manager 已启动并可访问（默认 `http://localhost:4122`）。

---

## 1. 环境与前置条件

- JDK 17 及以上
- Spring Boot 3.x 项目（starter 使用 Spring Boot 3.3.5 编译）
- 已启动的 oss-manager 服务（默认监听 `localhost:4122`）
- 一个可用的账号；以及已存在的 Bucket / Project（空数据根首次启动不会自动创建账号、桶、项目）

---

## 2. 引入依赖

### 2.1 先安装 SDK 到本地 Maven 仓库

在 oss-manager 仓库根目录执行：

```bash
# Windows
mvnw.cmd -f sdk\pom.xml clean install

# Linux / macOS
./mvnw -f sdk/pom.xml clean install
```

这会安装两个模块到本地仓库：

| 模块 | groupId:artifactId:version | 说明 |
|---|---|---|
| 核心客户端 | `org.lazy:oss-client-core:3.1.0` | HTTP / Windows 命名管道传输、模型、结果类型 |
| Spring Boot Starter | `org.lazy:oss-spring-boot-starter:3.1.0` | 自动配置、属性绑定、异常处理、健康检查 |

> 若公司使用私服，把 `sdk/pom.xml` 下的两个产物 `deploy` 到私服即可，业务项目依赖坐标不变。

### 2.2 在业务项目中添加依赖

Maven：

```xml
<dependency>
    <groupId>org.lazy</groupId>
    <artifactId>oss-spring-boot-starter</artifactId>
    <version>3.1.0</version>
</dependency>
```

Gradle：

```groovy
implementation 'org.lazy:oss-spring-boot-starter:3.1.0'
```

按需补充的依赖：

- 需要暴露 HTTP 接口：`spring-boot-starter-web`（注入 `OssClient` 本身不强制要求 Web）
- 需要健康检查：`spring-boot-starter-actuator`
- 管道模式所需的 `net.java.dev.jna:jna:5.17.0` 会通过 `oss-client-core` 自动传递引入，无需手工添加

如果不用 Maven/Gradle 而是手工拷 jar，需要同时放入：`oss-spring-boot-starter.jar`、`oss-client-core.jar`，以及管道模式用的 `jna-5.17.0.jar`。

---

## 3. 配置 `application.yml`

配置前缀为 `oss`。三种最常见接法：

### 3.1 HTTP 模式 + 自动登录（推荐）

```yaml
oss:
  transport: http
  host: 192.168.31.50      # 或用 base-url: http://192.168.31.50:4122
  port: 4122
  username: lazy
  password: 123456
  bucket: pet              # HTTP 模式：客户端固定桶，每请求通过 X-OSS-Bucket 发送
  project: images          # 可选默认项目，每请求通过 X-OSS-Project 发送
  auto-login: true         # 首次需要认证的调用自动登录
```

- 业务代码无需写登录逻辑，SDK 在第一次需要 token 的调用时用 `username/password` 登录，并在 token 失效收到 401 时自动重登一次。
- 3.0.0 起，HTTP 模式配置了 `bucket` 后，SDK 通过每个请求的 `X-OSS-Bucket` / `X-OSS-Project` 请求头携带上下文，**不会调用**全局 `config.set_current`，也不会修改服务端全局当前桶/项目；不同 `OssClient`（或不同应用实例）可以同时访问不同桶/项目。
- 只配置 `bucket` 不配置 `project` 时，需要 Project 的操作必须在具体函数里传 `project` 参数，否则返回 `OSS-306`。
- `auto-context` 为兼容保留；HTTP 模式配置 `bucket` 后不再做全局切换。
- 注意：服务端 v2+ 首次初始化会自动把 `server_config.host` 写成本机局域网 IPv4（如 `http://192.168.1.10:4122`），且只绑定该 IP，本机 `localhost:4122` 可能访问不到；此时把 `oss.base-url`/`oss.host` 改成服务端实际监听的地址即可（或先把服务端 `host` 改为 `localhost` / `0.0.0.0`）。

### 3.2 HTTP 模式 + 直接给 token

```yaml
oss:
  transport: http
  base-url: http://localhost:4122
  token: 0123456789abcdef0123456789abcdef
  bucket: pet
  project: images
```

token 优先于用户名密码。适合 token 由外部配置中心下发、不想在应用里保存口令的场景。

### 3.3 Windows 命名管道模式

```yaml
oss:
  transport: pipe
  pipe-name: oss-manager.control   # 短名会补全为 \\.\pipe\oss-manager.control
  username: lazy
  password: 123456
```

管道模式仅支持 **Windows 本机**（服务和客户端必须同机），不适用于跨机调用；Linux/CentOS 请使用 HTTP 模式。管道模式始终使用服务端全局当前桶/项目，**不能配置 `oss.bucket` / `oss.project`**（配置了会在创建客户端时报错）。需要多桶/项目并发时请使用 HTTP 模式。

### 3.4 属性一览

| 属性 | 默认值 | 说明 |
|---|---|---|
| `oss.enabled` | `true` | 是否启用自动配置；设为 `false` 不注册 `OssClient` |
| `oss.transport` | `http` | `http`（或 `network`）/ `pipe`（或 `named-pipe`） |
| `oss.base-url` | `http://localhost:4122` | HTTP 服务地址，末尾 `/` 自动去掉 |
| `oss.host` | 空 | HTTP 服务主机/IP；与 `oss.port` 配合，等价于 `base-url=http://host:port` |
| `oss.port` | 空（`host` 设置时默认 4122） | HTTP 服务端口，1~65535 |
| `oss.pipe-name` | `\\.\pipe\oss-manager.control` | 命名管道名 |
| `oss.token` | 空 | 访问令牌，优先级高于自动登录 |
| `oss.username` | 空 | 账号名（自动登录、续期、改密使用） |
| `oss.password` | 空 | 账号密码 |
| `oss.bucket` | 空 | HTTP 模式客户端固定桶（每请求通过 `X-OSS-Bucket` 发送）；管道模式禁止配置 |
| `oss.project` | 空 | HTTP 模式可选默认项目（每请求通过 `X-OSS-Project` 发送）；管道模式禁止配置 |
| `oss.connect-timeout` | `10s` | 连接超时 |
| `oss.request-timeout` | `30s` | 普通请求超时 |
| `oss.upload-timeout` | `30m` | 上传 / 大文件分片 / 导入超时 |
| `oss.download-timeout` | `30m` | 下载超时 |
| `oss.auto-login` | `true` | 无 token 且有账号密码时自动登录 |
| `oss.auto-context` | `true` | 兼容保留；HTTP 模式配置 `bucket` 后改为请求级上下文，不再调用 `config.set_current` |
| `oss.exception-advice` | `true` | Web 应用存在时注册 `OssException` 统一异常处理 |
| `oss.health-indicator` | `true` | Actuator 存在时注册 `ossHealthIndicator` |

补充说明：

- 时间字段支持 Spring Boot `Duration` 语法：`500ms`、`10s`、`30m`、`2h`。
- 不写 `oss.base-url` 等属性时，核心库仍会读取环境变量兜底：`OSS_BASE_URL`、`OSS_HOST`、`OSS_PORT`、`OSS_PIPE`、`OSS_TOKEN`、`OSS_USERNAME`、`OSS_PASSWORD`、`OSS_BUCKET`、`OSS_PROJECT`；YAML / 属性里的非空值优先。
- 传输方式请显式写 `oss.transport`，不要只靠环境变量 `OSS_PIPE` 猜测。

---

## 4. 首次准备：账号、Bucket 与 Project

oss-manager 启动时**不会**创建默认账号、Bucket 或 Project。新环境第一次接入，先准备这三样（任选其一）。

### 方式 A：应用启动时用 SDK 初始化（一次性代码）

```java
import org.lazy.oss.sdk.OssClient;
import org.lazy.oss.sdk.OssException;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class OssBootstrap implements ApplicationRunner {

    private final OssClient oss;

    public OssBootstrap(OssClient oss) {
        this.oss = oss;
    }

    @Override
    public void run(ApplicationArguments args) {
        createUserQuietly("lazy", "123456");

        // 账号已可通过配置自动登录；下面创建并切换到目标桶 / 项目
        runQuietly(() -> oss.createBucket("pet").orThrow());
        oss.useBucket("pet").orThrow();
        runQuietly(() -> oss.createProject("images").orThrow());
        oss.useProject("images").orThrow();
    }

    private void createUserQuietly(String username, String password) {
        try {
            oss.createUser(username, password).orThrow();
        } catch (OssException ignored) {
            // 已存在账号时会冲突，忽略即可
        }
    }

    private static void runQuietly(Runnable action) {
        try {
            action.run();
        } catch (OssException ignored) {
            // 资源已存在时忽略
        }
    }
}
```

> 初始化完成后建议删除或关闭这段代码，避免每次启动都尝试创建。更稳妥的做法是只用它建好账号 / 桶 / 项目，之后应用只负责业务调用。

### 方式 B：用 HTTP 接口手工准备

```bash
# 1) 创建账号（公开接口，无需 token）
curl -X POST http://localhost:4122/api/user/create \
  -H "Content-Type: application/json" \
  -d '{"username":"lazy","password":"123456"}'

# 2) 登录拿 token
TOKEN=$(curl -s -X POST http://localhost:4122/api/user/login \
  -H "Content-Type: application/json" \
  -d '{"username":"lazy","password":"123456"}' \
  | python -c "import sys,json;print(json.load(sys.stdin)['data']['token'])")

# 3) 创建并切换 Bucket
curl -X POST http://localhost:4122/api/bucket/add \
  -H "X-OSS-Token: $TOKEN" -H "Content-Type: application/json" \
  -d '{"name":"pet"}'
curl -X POST http://localhost:4122/api/bucket/use/pet -H "X-OSS-Token: $TOKEN"

# 4) 创建并切换 Project
curl -X POST http://localhost:4122/api/project/add \
  -H "X-OSS-Token: $TOKEN" -H "Content-Type: application/json" \
  -d '{"name":"images"}'
curl -X POST http://localhost:4122/api/project/use/images -H "X-OSS-Token: $TOKEN"
```

---

## 5. 注入并使用 `OssClient`

自动配置会注册一个线程安全的 `OssClient` 单例（`@ConditionalOnMissingBean`，你自定义了同类型 Bean 时会以你的为准）。直接构造器注入即可：

```java
import org.lazy.oss.sdk.FileInfo;
import org.lazy.oss.sdk.OssClient;
import org.springframework.stereotype.Service;

import java.nio.file.Path;

@Service
public class DocumentService {

    private final OssClient oss;

    public DocumentService(OssClient oss) {
        this.oss = oss;
    }

    /** 上传本地文件到当前桶 + 当前项目，返回入库后的 FileInfo（含 file_id、download_url 等） */
    public FileInfo uploadReport(Path localFile) {
        return oss.upload(localFile, "report.pdf").orThrow();
    }

    /** 上传到当前桶下的指定项目（project 必须是当前桶下已存在的项目；桶不能指定） */
    public FileInfo uploadReportToProject(Path localFile) {
        return oss.upload(localFile, "report.pdf", "archive").orThrow();
        // 或：oss.uploadToProject(localFile, "archive").orThrow();
    }

    /** 上传内存字节；第 4 个参数可指定目标项目，省略则用当前项目 */
    public FileInfo uploadBytes(byte[] bytes) {
        return oss.upload("note.txt", bytes).orThrow();
    }
}
```

### 5.1 常用操作速查

```java
// 连通性 / 服务状态 / 一致性检查
oss.ping().orThrow();
oss.status().orThrow();
oss.consistency().orThrow();
oss.linkConsistency().orThrow();                  // 只读检查持久化链接前缀
oss.repairLinkConsistency("123456").orThrow();    // 口令确认后批量修正为当前访问前缀

// 文件上传、指定项目上传、URL 上传、列表、详情
FileInfo file = oss.upload(localFile).orThrow();
FileInfo toArchive = oss.upload(localFile, null, "archive").orThrow(); // 上传到当前桶的 archive 项目
FileInfo fromUrl = oss.uploadUrl("https://example.com/a.txt", "改名.txt").orThrow();
OssPage<FileInfo> page = oss.listFiles(1, 20, "name", "report").orThrow();

// 批量上传等操作前校验当前账号口令（不影响 token）
PasswordVerifyInfo verified = oss.verifyPassword("123456").orThrow();
System.out.println(verified.valid() + " " + verified.message());

// 本地文件夹批量上传：由前端/调用方遍历本地目录，逐个调用上传（固定当前桶 + 当前项目）
for (Path photo : localPhotos) {
    try {
        oss.upload(photo).orThrow();
    } catch (OssException e) {
        System.out.println(photo.getFileName() + " 失败：" + e.error().message());
    }
}
FileInfo info = oss.getFile(file.fileId()).orThrow();

// 下载（HTTP 流式下载；管道模式从服务端本地路径复制）
oss.download(file.fileId(), Path.of("D:/tmp/report.pdf")).orThrow();

// 预览（仅 HTTP，返回 byte[]）
byte[] preview = oss.preview(file.fileId()).orThrow();

// 大文件分片上传（默认 8 MiB 分片；普通 upload 上限默认 50 MiB）
oss.uploadBig(localFile).orThrow();

// 分享与公开分享下载
var share = oss.createShare(file.fileId(), 7, 100).orThrow();
oss.downloadShare(share.token(), Path.of("D:/tmp/shared.pdf")).orThrow();

// 删除（软删除进回收站）、回收站恢复
oss.deleteFile(file.fileId()).orThrow();
var trash = oss.listTrash(1, 20).orThrow();
oss.restoreTrash(trash.records().get(0).trashId(), false).orThrow();
```

完整方法列表、参数和返回模型见 [oss-java.md](oss-java.md)；HTTP 接口细节见 [oss-manager-api.md](oss-manager-api.md)。

### 5.2 在 Controller 中直接使用

```java
@RestController
@RequestMapping("/files")
public class FileController {

    private final OssClient oss;

    public FileController(OssClient oss) {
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
}
```

使用 `.orThrow()` 时，失败会抛出 `OssException`；如果启用了默认的 `oss.exception-advice`，返回给前端的 JSON 与服务端信封一致：

```json
{"ok":false,"error":{"code":"OSS-002","message":"文件不存在"}}
```

HTTP 状态码取服务端返回的状态（本地参数错误等 `httpStatus=0` 时返回 500）。

---

## 6. 结果与错误处理

所有 SDK 方法都返回 `OssResult<T>`，两种使用风格任选：

```java
// 风格一：显式判断
OssResult<FileInfo> result = oss.getFile("missing.txt");
if (result.isFailure()) {
    OssError error = result.error();
    log.warn("code={}, message={}, httpStatus={}",
            error.code(), error.message(), error.httpStatus());
}

// 风格二：失败抛异常
try {
    FileInfo file = oss.getFile("missing.txt").orThrow();
} catch (OssException e) {
    log.warn("code={}, status={}, message={}",
            e.error().code(), e.httpStatus(), e.getMessage());
}
```

`OssError` 提供两个便捷判断：

- `isUnauthorized()`：`OSS-018` / `OSS-019`，未登录或 token 失效
- `isConfirmRequired()`：`OSS-016`，删除 / 恢复等操作需要 `force=true` 确认

常见错误码：`OSS-001` 参数非法、`OSS-002` 不存在、`OSS-018/019` 认证失败、`OSS-105` 同名冲突、`OSS-303` 超出大小上限、`OSS-304` 内容重复。

---

## 7. Actuator 健康检查

当 classpath 有 `spring-boot-starter-actuator` 且 `oss.health-indicator=true`（默认）时，会注册名为 `ossHealthIndicator` 的健康指示器，调用公开 `ping` 并带上当前传输模式：

```json
{
  "status": "UP",
  "details": {
    "mode": "http",
    "message": "服务正常"
  }
}
```

不需要时设置：

```yaml
oss:
  health-indicator: false
```

---

## 8. HTTP 与命名管道模式差异

| 能力 | HTTP | Windows 命名管道 |
|---|---|---|
| 跨机器访问 | 支持 | 不支持（仅本机） |
| 登录 / 创建账号 / 改密 / 续期 | 支持 | 支持 |
| `checkUser()` / `resetUser()` | 不支持（返回 `OSS-800`） | 支持 |
| 文件上传、URL 上传、列表、回收站、分享 | 支持 | 支持 |
| `preview()` | 支持 | 不支持（`OSS-800`） |
| `download()` | 流式下载到目标路径 | 服务端返回路径，SDK 复制到目标路径 |
| `importBigFile()` | 不支持 | 支持（服务端直接读本机路径） |
| 大文件分片上传 | multipart 分片 | 分片内容 base64 走管道 |

一般业务服务接入优先使用 HTTP 模式；只有 Windows 本机桌面/CLI 程序才建议使用管道模式。

---

## 9. 常见问题与注意事项

1. **启动报连接失败 / 超时**
   确认 `oss.base-url` 可访问、oss-manager 已启动；用 `curl http://localhost:4122/api/system/ping` 验证。
2. **自动登录报 `OSS-020` 账号或口令错误**
   新数据根没有默认账号，请先按第 4 节创建账号；检查 `oss.username` / `oss.password` 是否与创建时一致。
3. **上传报 `OSS-200` / `OSS-204` / `OSS-306` 或上下文错误**
   确认 `oss.bucket` / `oss.project` 已存在；`project` 必须属于 `oss.bucket`。3.0.0 起 HTTP 模式使用请求级上下文：只配置 `oss.bucket` 时，需要 Project 的方法要传 `project` 参数（如 `upload(..., project)`、`listFiles(..., project)`），否则返回 `OSS-306`；`bucket` 由 `oss.bucket` 固定，具体函数只能覆盖 `project`。
4. **并发多桶 / 多项目**
   3.0.0 起 HTTP 模式支持多上下文并发：不同 `OssClient` 配置不同 `bucket`/`project` 时，每个请求分别携带 `X-OSS-Bucket` / `X-OSS-Project`，不会互相覆盖，也不修改服务端全局当前上下文。管道模式仍是全局当前上下文，只能串行切换；需要并发请使用 HTTP。Spring 单例默认只注入一个 `OssClient`，如需多个上下文请自行创建多个 `OssClient` 实例（`OssClientConfig.builder().http().host(...).port(...).bucket(...).build()`）。
5. **URL 上传想指定扩展名**
   服务端 `POST /api/file/upload-url` 已支持可选 `extension` 字段；SDK 3.1.0 的 `uploadUrl(url, fileName)` 暂未单独暴露该字段，调用 SDK 时可直接把后缀写进 `fileName`（如 `"我的世界壁纸.webp"`），或改用 HTTP 接口传 `{"url": "...", "file_name": "我的世界壁纸", "extension": "webp"}`。
6. **本地文件夹批量上传**
   服务端没有“扫描客户端文件夹”的接口。前端选择本地文件夹后，先保持用户当前 Bucket / Project 并让其手动输入口令，调用 `POST /api/user/verify-password`（SDK：`oss.verifyPassword(password)`）校验；通过后对文件夹里的每个文件调用普通上传（SDK：`oss.upload(path)`，目标固定当前桶 + 当前项目，不保留子目录结构），逐项汇总 `OSS-105` / `OSS-304` 等失败原因。
7. **普通上传超过大小限制**
   默认单文件上限 50 MiB（服务端 `data/oss.db` 的 `config.max_upload_size` 可调）。更大文件用 `oss.uploadBig(path)` 分片上传。
8. **修改密码 / 重置用户会清数据**
   第二次修改密码以及 `resetUser()` 会清空业务数据，生产环境务必先备份并确认。
9. **不要把密码和 token 打进日志或返回给前端**
   `OssClient.token()` 可用于排查，但不要输出到日志或接口响应。
10. **Spring Boot 版本**
   Starter 针对 Spring Boot 3.x 编译；如业务项目是 Spring Boot 2.x 或尚未验证的更高大版本，建议直接使用 `oss-client-core` 手工创建 `OssClient` Bean（`OssClientConfig.builder()...build()`），或先在测试环境验证自动配置。

---

## 10. 最小接入检查清单

- [ ] 已执行 `mvn -f sdk/pom.xml install` 并添加 `org.lazy:oss-spring-boot-starter:3.1.0` 依赖
- [ ] `application.yml` 配置了 `oss.transport`、`oss.base-url`（或 `oss.host` + `oss.port`）、账号或 token；HTTP 模式按需配置 `oss.bucket`、`oss.project`
- [ ] 服务端为 3.0.0+（支持请求级上下文请求头）
- [ ] 服务端已有对应账号、Bucket、Project
- [ ] 业务代码注入 `OssClient`，调用使用 `OssResult` 或 `.orThrow()` 处理错误
- [ ] 启动后 `GET /actuator/health` 中 `ossHealthIndicator` 为 `UP`（如启用了 Actuator）
