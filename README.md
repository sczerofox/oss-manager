# oss-manager

`oss-manager` 的核心服务：Spring Boot 应用跑在 Linux 上，Windows 侧由一个命令行客户端
（`oss-manager-cli.exe`，尚未实现）通过**本地控制管道**或 **HTTPS** 操作它。

> 设计分析（通道选型、为什么命名管道跨不了 Linux/Windows、数据模型、里程碑）见
> [docs/architecture.md](docs/architecture.md)。
> 管道协议细节与「不用 CLI 也能测管道」的办法见
> [docs/control-channel.md](docs/control-channel.md)。

## 当前状态（M0：骨架跑通）

| 能力 | 状态 |
|---|---|
| 统一 JSON 信封、错误码契约（`OSS-NNN`） | ✅ |
| 本地控制通道：Windows 命名管道 / Linux Unix 域套接字 | ✅ |
| HTTP 入口：`/api/v1/ping`、`/api/v1/status`、`/api/v1/command` | ✅ |
| 命令：`ping` / `status` / `hello` / `echo`（同一份业务分发） | ✅ |
| Bucket / Project / File / Trash / Share | ⏳ M1 起 |
| `oss-manager-cli.exe` | ⏳ 未开始（先用手工客户端验证管道） |

## 构建与运行

```powershell
.\mvnw.cmd -DskipTests package
java -jar target\oss-manager-1.0.0.jar
```

JDK 24+ 在 Windows 上走 JNA 调 kernel32，会有 native access 警告，建议：

```powershell
java --enable-native-access=ALL-UNNAMED -jar target\oss-manager-1.0.0.jar
```

服务默认：HTTP `:8080`，Windows 管道 `\\.\pipe\oss-manager.control`，
Linux 套接字 `/run/oss-manager/control.sock`（无权限时回退到临时目录）。

常用环境变量：`OSS_PORT`、`OSS_ROOT`、`OSS_CONTROL_ENABLED`、`OSS_CONTROL_PIPE`。

## 不用 CLI，直接测两条入口

Windows（命名管道）：

```powershell
.\tools\pipe-test.ps1 -Op ping
.\tools\pipe-test.ps1 -Op echo -ArgsJson '{"name":"头像.png"}'
.\tools\pipe-test.ps1 -Op status
```

Linux（Unix 域套接字）：

```bash
python3 tools/pipe_test.py                       # 默认 /run/oss-manager/control.sock + ping
python3 tools/pipe_test.py /tmp/oss.sock status
```

HTTP（curl 也行）：

```bash
curl http://127.0.0.1:8080/api/v1/ping
curl -X POST http://127.0.0.1:8080/api/v1/command \
     -H "Content-Type: application/json" \
     -d '{"id":1,"op":"echo","args":{"name":"头像.png"}}'
```

## 源码结构

```text
src/main/java/org/lazy/ossmanager/
├── common/       信封、错误码契约、JSON 入口
├── config/       配置与契约 Bean
├── dispatch/     命令注册与分发（HTTP 与管道共用）
├── service/      服务自身信息
├── control/      本地控制通道（Unix 套接字 / Windows 命名管道）
└── http/         HTTP 入口与统一错误处理
src/main/resources/contract/errors.json   跨语言错误码契约
tools/                                     无 CLI 时的管道/HTTP 手工客户端
docs/                                      架构与协议文档
```

## 测试

```powershell
.\mvnw.cmd test
```

契约一致性（Java 枚举 ↔ `contract/errors.json`）、帧编解码、命令分发、HTTP 信封、
Unix 套接字端到端都在自动化测试里；Windows 命名管道由 `tools/pipe-test.ps1` 手工验证
（M1 起补成 CI 用例）。

## 版本

服务版本 `1.0.0`，协议版本 `1`（`ping` 里协商）。
