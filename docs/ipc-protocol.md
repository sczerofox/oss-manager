# oss-manager-cli.exe 命令与 IPC 协议开发参考（v2）

本文档是独立开发的 `oss-manager-cli.exe` 的通讯与命令参考，合并了：

- CLI 命令语义、参数、确认与输出约定；
- 服务端（`oss-manager`，Windows 本机）通过命名管道提供的 IPC 协议。

CLI 只通过 Windows 命名管道调用服务，**不经过 HTTP**。HTTP API 和认证规则仍然存在，但服务于浏览器、curl、Postman 等其他调用方。本文档中的命令和协议以当前 `oss-manager` 服务端实现为准；与 FMT 不同的地方在第 8 节集中列出。

> 服务端版本：3.1.0；协议版本：2。  
> 默认没有账号、Bucket 或 Project；首次使用先执行 `user create`（或 HTTP `POST /api/user/create`），
> 创建后再 `user login`。当前数据上下文由 `data/oss.db` 的 `config` 表 保存。
> 默认管道：`\\.\pipe\oss-manager.control`。默认 HTTP 端口：`4122`。  
> 管道（IPC）不携带请求级上下文，始终使用服务端全局当前桶/项目；HTTP 请求可用 `X-OSS-Bucket` / `X-OSS-Project` 请求头携带客户端上下文，不影响管道与 CLI。

## 1. 职责与边界

### 1.1 服务端

- 核心服务是 Java/Spring Boot 的 `oss-manager`。
- 服务启动时读取固定数据根（`--oss.root=` 或 `start.bat` 脚本目录），之后**不会通过 IPC 切换数据根**。
- 服务通过本机 IPC 命名管道暴露第 5 节定义的操作；这些操作与 HTTP 共用同一组业务服务、同一个数据根和同一个当前上下文。
- IPC 只监听本机管道。公开 op 为 `hello`、`system.ping`、`user.check`、`user.login`、`user.create`、`user.reset`、`user.delete`、`share.download`；其余 op 必须在请求顶层携带有效访问令牌；令牌与 HTTP 的 `X-OSS-Token` 是同一个访问令牌。
- 协议不负责 HTTP 服务的启停；`config.server.set` 只修改 `data/oss.db` 的 `server_config` 表并返回 `restart_required`。

### 1.2 CLI 项目

CLI 项目负责：

- 解析命令行、进入交互式 shell、提示输入、决定退出码；
- 连接管道、按帧读写、匹配请求 `id`、展示错误；
- 在本地实现 `help`、`version`、`exit`、`service`、`log` 等不需要业务数据的命令；
- 如果 CLI 负责携带或启动 Java 服务进程，则由 CLI 自己决定如何启动、停止、嵌入或随附服务，并在启动后等待管道可用。协议只定义“服务已经运行”之后的通讯。

CLI 没有独立的 `login`/`logout` 门禁命令，但除公开 op 对应的命令外，发送业务请求时必须带上访问令牌。CLI 启动或首次使用时可先调用公开的 `user check` 判断是否有可用账号；没有账号时用 `user create` 创建。CLI 负责取得并缓存令牌：执行 `user login` 或使用 `--token`/`OSS_TOKEN`；收到 `OSS-018`/`OSS-019` 时重新登录。`user login` 返回的令牌同时可用于 HTTP 的 `X-OSS-Token`。

`user reset` 不校验令牌；CLI 必须在发送前询问 `y/N`，再用 8 位随机数做二次确认。服务端只执行删除，随机数由 CLI 生成和校验。

### 1.3 不在本协议范围

- CLI 的编译、打包、图标、命令历史等工程细节；
- Java 服务进程的安装、卸载、服务注册、日志清理；
- HTTP 路由的内部实现；
- 多用户、角色权限、远程跨机调用。

## 2. CLI 通用约定

### 2.1 调用形式

```text
oss-manager-cli.exe [全局选项] <命令组> <子命令> [参数] [选项]
oss-manager-cli.exe                          # 进入交互式命令行
```

交互式提示符建议为 `oss>`。支持 `help`、`help <命令组>`、`exit`/`quit`。

### 2.2 全局选项

| 选项 | 说明 |
|---|---|
| `--pipe <name>` | 指定命名管道，优先级最高；未指定时读环境变量 `OSS_PIPE`，否则用默认管道 |
| `--token <token>` | 指定 IPC 访问令牌，优先于本地缓存；也可用环境变量 `OSS_TOKEN`。未提供且无缓存时，交互式模式提示执行 `user login` |
| `--json` | 把服务端响应信封以 JSON 输出到 stdout；提示、进度等辅助信息写 stderr |
| `--yes` | 跳过交互确认；服务端仍会按 `force` 规则独立校验 |
| `--no-color` | 关闭彩色输出 |
| `--help` | 显示帮助 |
| `--version` | 显示 CLI 版本 |

`--json` 的输出建议就是服务端返回的完整响应对象，例如：

```json
{"id":3,"ok":true,"data":{"records":[],"total":0,"page":1,"size":10,"total_pages":0}}
```

失败时也要输出失败信封，并保留第 6 节建议的退出码。

### 2.3 交互式与一次性模式

- 交互式模式：逐条执行命令，业务状态由服务端保存；CLI 在内存或仅当前用户可读的本地缓存中保存访问令牌。
- 一次性模式：执行一条命令后退出，退出码反映成功/失败。
- 需要口令的命令（`user create`、`user login`、`user token renew`、`user update password`）应隐藏输入，不把口令写入历史或日志。
- `user login` 成功后，CLI 可以把返回的 token 写入本地缓存，供后续一次性命令使用；收到 `OSS-018`/`OSS-019` 时清除缓存并提示重新登录。不要把 token 写进普通日志。
- 当前命令被 Ctrl+C 中断时，只取消当前命令，不要直接删除服务端已创建的大文件上传会话。

### 2.4 确认规则

`--yes` 只表示“用户已确认”。CLI 在发送请求前仍应展示操作对象。服务端是否要求 `force=true` 见下表：

| 操作 | IPC op | 服务端确认要求 |
|---|---|---|
| 删除空 Bucket / Project | `bucket.delete` / `project.delete` | 不强制 `force`；非空时必须 `force=true` |
| 删除非空 Bucket / Project | 同上 | 必须 `force=true` |
| 删除文件 | `file.delete` | **没有 force 参数**，服务端不强制；CLI 自行确认 |
| 批量删除文件 | `file.delete_batch` | 同上 |
| 恢复文件 | `trash.restore` | 不要求 force；同名目标存在会返回 `OSS-401` |
| 恢复 Bucket / Project | `trash.restore` | 必须 `force=true`；目标存在时合并并覆盖同名文件 |
| 永久删除回收站条目 | `trash.delete` | 必须 `force=true` |
| 清空回收站 | `trash.empty` | 必须 `force=true` |
| 删除分享 | `share.delete` | 必须 `force=true` |
| 取消大文件会话 | `bigfile.abort` | 必须 `force=true` |
| 修改口令 | `user.update` / `user.password` | 需要有效令牌并验证旧口令；第一次改密后令牌仍有效，第二次改密会删除账号和全部数据 |
| 重置账号 | `user.reset` / `user.delete` | 不校验 token；服务端不校验随机数，CLI 必须做 `y/N` 与 8 位随机数二次确认 |

交互式模式下，除 `--yes` 外的命令也应询问一次；一次性模式如果没有 `--yes`，建议直接拒绝发送并要求用户加 `--yes`。不要因为服务端对空 Bucket/Project 或文件删除不强制 force 就跳过本地提示。

### 2.5 数据与输出约定

- JSON 字段统一 `snake_case`；CLI 展示层可以转为中文标签或表格，但 `--json` 不做字段改名。
- 时间字段是服务器本地时间字符串（常见格式 `yyyy-MM-dd'T'HH:mm:ss`）；无过期时间的字段为空字符串或省略。
- 分页响应 `PageVO` 的字段：`records`、`total`、`page`、`size`、`total_pages`；文件列表还可能带 `sort`、`search`，未设置时省略。
- 路径字段（如 `file.download` 的 `path`）是**服务端本地路径**。CLI 必须把它当作服务端文件路径处理，不能假设 CLI 自己的当前目录就是数据根。
- 文件链接（`preview_url`、`download_url`）由服务端生成，文件名不进行 URL 编码；CLI 原样展示即可。是否需要编码由 HTTP 客户端自己处理。
- 分享链接由服务端按当前 HTTP 配置生成；HTTP 服务关闭时链接仍会显示，但实际访问需要服务开启。

## 3. 命令总览

| 命令组 | 子命令 | 对应 IPC op |
|---|---|---|
| `user` | `check`、`create`、`get`、`update password`、`login`、`token renew`、`reset` | `user.check`、`user.create`、`user.profile`、`user.update`/`user.password`、`user.login`、`user.token.renew`、`user.verify_password`、`user.reset`/`user.delete` |
| `bucket` | `list`、`create`、`get`、`use`、`delete` | `bucket.list`、`bucket.create`、`bucket.get`、`bucket.use`、`bucket.delete` |
| `project` | `list`、`create`、`get`、`use`、`delete` | `project.list`、`project.create`、`project.get`、`project.use`、`project.delete` |
| `file` | `upload`、`upload-url`、`upload-big`、`list`、`get`、`download`、`delete`、`delete-batch` | `file.upload`、`file.upload_url`、`file.upload_big`、`file.list`/`file.list_big`、`file.get`、`file.download`、`file.delete`、`file.delete_batch` |
| `upload` | `start`、`status`、`resume`、`cancel`、`list`、`wait` | `bigfile.init`、`bigfile.status`、`bigfile.upload_chunk`、`bigfile.complete`、`bigfile.abort`、`bigfile.sessions` |
| `trash` | `list`、`get`、`restore`、`delete`、`empty` | `trash.list`、`trash.get`、`trash.restore`、`trash.delete`、`trash.empty` |
| `share` | `create`、`list`、`get`、`delete`、`download` | `share.create`、`share.list`、`share.get`、`share.delete`、`share.download` |
| `config` | `list`、`set` | `config.get`/`config.list`、`config.set_max_upload_size`、`config.set_token_ttl`、`config.server.set` |
| `system` | `ping`、`status`、`consistency`、`link-consistency` | `system.ping`、`system.status`、`system.consistency`、`system.link_consistency`、`system.link_consistency.repair` |
| 本地命令 | `help`、`version`、`exit`、`service`、`log` | 无 IPC op |

不提供：`login`/`logout` 登录门禁、多用户与权限管理、旧版 `upload pause`、`service install/uninstall` 等 FMT 专属命令。`service` 和 `log` 可以由 CLI 项目按自己的部署方式实现，本协议不定义它们的 IPC 操作。

除 `user check`、`user create`、`user reset`、`user login`、`system ping`、`share download` 外，下面所有命令都需要 IPC 访问令牌；`hello` 是连接握手操作，不是命令行命令。CLI 在发送受保护 op 时，把当前 token 放入请求顶层 `token` 字段，而不是 `args`。

## 4. 命令详解

本节命令除 `user check`、`user create`、`user reset`、`user login`、`system ping`、`share download` 外，均对应需要顶层 token 的 IPC op；CLI 负责把当前 token 放入请求信封。

### 4.1 user

| 命令 | IPC 参数 | 说明 |
|---|---|---|
| `user check` | 无 | 未认证；检测用户信息，返回 `{normal, username, message}`；正常消息为 `用户信息是否正常: 正常，用户名: <username>` |
| `user create <username>` | `username`、`password` | 未认证；创建唯一账号。已有账号或 `data/oss.db` 的 `files` 表有记录时返回 `OSS-003`；创建后清空当前 Bucket/Project |
| `user get` | 无 | 当前用户信息（不含口令摘要和 token） |
| `user update password [username]` | `username`、`old_password`、`new_password` | 修改口令；必须验证旧口令。第一次成功后旧口令失效；第二次修改会删除账号和全部业务数据 |
| `user login [username]` | `username`、`password` | 登录并取得访问 token；用户名省略时交互式询问，口令始终隐藏输入 |
| `user token renew [username]` | `username`、`password` | 轮换访问 token；旧 token 立即失效 |
| `user reset` | 无 | 未认证；删除账号并清空全部业务数据（保留日志），重建空骨架；不需要用户名 |

服务端账号规则：

- 系统默认无账号；`user create` 只在 `data/oss.db` 的 `user_account` 表 没有账号且 `data/oss.db` 的 `files` 表 没有文件记录时成功；
- `user.check` 不需要 token；返回 `{normal, username, message, password_changed}`；无账号时返回 `normal=false`、`message=用户信息是否正常: 异常，未创建用户`，信息不完整或读取失败时 `normal=false` 并返回对应提示；
- 创建成功后 `data/oss.db` 的 `user_account` 表有一个账号，`data/oss.db` 的 `config` 表 `current_user` 为该账号，当前 Bucket/Project 为空；
- 用户名使用 ASCII 字母、数字、`_`、`.`、`-`，最长 32 字节；口令不能为空；
- 登录成功会更新最后登录时间。
- 当前 token 未过期时再次登录可复用当前 token；token 缺失或已过期时签发新 token。
- `user.token.renew` 总是轮换 token。
- 令牌有效期来自 `data/oss.db` 的 `config` 表 `token_ttl_seconds`（默认 7 天）。
- `user.update`（别名 `user.password`）需要有效令牌，并校验 `username` + 旧口令；第二次改密会在验证旧口令后删除 `data/ repository/ temp/ trash/` 并重建空骨架，`log/` 保留。
- `user.update` 返回 `{username,password_changed,data_deleted,message}`：第一次 `password_changed=true`，第二次 `data_deleted=true`；
- `user.reset`（别名 `user.delete`）不需要 token，返回 `{username,deleted,message}`；成功消息为 `删除用户成功，使用user create <username> 或者http创建用户`。

这些 token 同时用于 IPC 受保护操作和 HTTP 的 `X-OSS-Token`。`user.check`、`user.create`、`user.reset`、`user.delete`、`user.login` 是公开 op；`user.profile`、`user.update`/`user.password`、`user.token.renew`、`user.verify_password` 需要有效顶层 token。`user get` 不会返回 token。

### 4.2 bucket / project

```text
bucket list [--page N] [--page-size M]
bucket create <name>
bucket get <name>
bucket use <name>
bucket delete <name> [--yes]

project list [--page N] [--page-size M]
project create <name>
project get <name>
project use <name>
project delete <name> [--yes]
```

规则：

- Bucket 和 Project 名称在服务端统一转为小写；名称校验错误时返回 `OSS-202` / `OSS-205`。
- 第一个 Bucket / Project 创建后自动成为当前项。
- `bucket use <name>` 会切换当前 Bucket，并**清空当前 Project**。切换后需要重新 `project use`。
- Project 操作始终基于**当前 Bucket**；未设置当前 Bucket 时返回 `OSS-305`。
- 删除 Bucket / Project 会把数据移入回收站；非空时需要 `--yes`（服务端 `force=true`），空对象服务端不强制确认。
- 列表默认 `page=1`、`size=10`。

### 4.3 file

```text
file upload <source> [name]
file upload-url <url> [name]
file upload-big <local-path> [name] [--md5 <hex>]
file list [--big] [--sort name|size|id] [--search <text>]
          [--page N] [--page-size M]
file get <identifier>
file download <identifier> [--to <local-path>]
file delete <identifier> [--yes]
file delete-batch <identifier>... [--yes]
```

#### 4.3.1 上传

- `file upload <source> [name]`：
  - `source` 是本机路径时发送 `file.upload`；是 `http://` 或 `https://` 时发送 `file.upload_url`。
  - 本机路径由**服务端**读取；客户端和服务端在同一台机器上是前提。
  - `name` 省略时，本机文件使用源文件名；URL 上传由服务端从 URL 推断文件名。
  - 目标 Bucket 和 Project 固定取服务端当前上下文；不能通过命令参数或 IPC 字段覆盖。
  - 大小上限取 `data/oss.db` 的 `config` 表 `max_upload_size`（默认 50 MB）；URL 上传同样受此限制。
- `file upload-url <url> [name]`：显式走 URL 上传，参数映射为 `url`、`name`。
- `file upload-big <local-path> [name] [--md5 <hex>]`：
  - 映射 `file.upload_big`，服务端读取本地文件并按大文件上限（默认 8 GB）直接导入。
  - 完成后文件名生成 `oss-big-file-YYYYMMDD-N`，记录写入 `data/oss.db` 的 `big_files` 表。
  - 这是**单次服务端导入**，没有进度、分片和续传；大文件需要进度或可恢复时应使用 `upload start`。
- 去重规则（当前 Bucket + Project 内）：
  - 内容相同（不论名字是否相同）：`OSS-304`。
  - 内容不同但名字相同：`OSS-105`。
  - 不同 Project 的同名或同内容文件互不影响。
- 上传成功返回 `FileVO`，含 `file_id`、`file_name`、`bucket`、`project`、`size`、`md5`、`extension`、`file_type`、`preview_url`、`download_url`。

#### 4.3.2 列表、查询、下载

- `file list`：
  - 默认查普通文件（`file.list`）；`--big` 查已完成的大文件（`file.list_big`）。
  - 只查当前 Bucket + Project；`file.list` 不返回 `data/oss.db` 的 `big_files` 表中的大文件，反之亦然。
  - `--sort name|size|id`，默认 `name`：name 按 ASCII 不区分大小写升序；size 降序；id 按日期前缀及序号比较。
  - `--search <text>`：对文件名和 `file_id` 做 ASCII 不区分大小写子串匹配。
  - `--page` 从 1 开始；`--page-size` 默认 10、最大 1000；执行顺序为过滤 → 排序 → 分页，超出末页返回空页。
  - 服务端在返回的 `PageVO` 中回显 `sort` 和 `search`。
- `file get <identifier>`/`file download`/`file delete`：
  - `<identifier>` 可以是 `file_id` 或文件名，按当前 Bucket + Project 的**活动文件**查找，普通文件和大文件都在同一查找范围内。
  - 先匹配 `file_id`（不区分大小写），再匹配文件名；仅在当前上下文查找，找不到返回 `OSS-002`。
  - 服务端还会兼容 URL 编码过的标识（对参数做一次 URL 解码后重试）。
  - `file get` 返回 `FileVO`；其中 `preview_url`/`download_url` 是 HTTP 链接。
- `file download <identifier> [--to <local-path>]`：
  - 映射 `file.download`，响应包含 `file_id`、`file_name`、`bucket`、`project`、`size`、`md5`、`mime_type`、`path`。
  - `path` 是服务端本地文件路径；CLI 负责把该路径对应的文件复制到 `--to` 指定的位置，或提示用户服务端路径。省略 `--to` 时建议复制到当前目录并使用原文件名，已存在时先确认覆盖。
- `file delete <identifier>`：软删除到回收站；返回 `file_delete` 结果，含 `trash_id`。服务端不接收 force 参数，由 CLI 做本地确认。
- `file delete-batch <identifier>...`：
  - 最多 100 项；空项、重复项会在开始前返回参数错误。
  - 逐项处理，一个失败不影响其它项。
  - 返回 `total`、`deleted_count`、`failed_count`、`deleted`（成功项数组）、`failed`（`{identifier, code, message}` 数组）。
  - CLI 有任一项失败时建议退出码非 0，但仍要展示成功项和失败原因。

> 文件预览只能通过 HTTP 的 `preview_url` 使用；IPC 不返回二进制预览流。下载通过 `file.download` 返回的服务端路径完成。

### 4.4 upload（大文件分片）

```text
upload start <local-file> [name] [--chunk-size <size>] [--md5 <hex>] [--wait]
upload status <upload_id>
upload resume <upload_id> --source <local-file>
upload cancel <upload_id> [--yes]
upload list [--page N] [--page-size M]
upload wait <upload_id>
```

`upload` 组由 CLI 组合底层的 `bigfile.*` 操作，服务端不提供“后台自动上传”：

1. `upload start`：
   - 本地文件不超过 `max_upload_size` 时，建议直接走 `file upload`（单请求）；超过时创建分片会话。
   - 调用 `bigfile.init`，参数：`file_name`、`size`、可选 `chunk_size`、可选 `md5`。
   - 服务端返回 `BigFileStatusVO`，含 `upload_id`、`chunk_size`、`total_chunks`、`missing` 等。
   - CLI 依次读取 `missing` 中的分片，用 `bigfile.upload_chunk` 发送；`index` 从 0 开始，`data_base64` 为标准 Base64。
   - 所有分片上传完成后调用 `bigfile.complete`，成功返回 `BigFileCompleteVO`；完成后的文件记录在 `data/oss.db` 的 `big_files` 表，`file_id` 为 `oss-big-file-YYYYMMDD-N`。
   - `--wait` 表示前台等待并显示进度，仍然由同一进程负责发送分片和完成；不是服务端后台任务。
2. `upload status`：调用 `bigfile.status`，显示已收分片、缺失分片、字节数、过期时间等。
3. `upload resume`：
   - 先调用 `bigfile.status` 读取 `missing`，从本地 `--source` 文件重新读取对应偏移的分片并发送。
   - 缺失分片补齐后调用 `bigfile.complete`。
   - 会话保存在 `temp/big-file/<upload_id>/`，所以服务重启后仍可按 `upload_id` 续传，前提是会话未过期且本地源文件仍在。
4. `upload cancel`：确认后调用 `bigfile.abort`，必须传 `force=true`；删除会话和临时分片。
5. `upload list`：调用 `bigfile.sessions`，列**进行中**的会话；已完成的大文件用 `file list --big`。
6. `upload wait`：适用于另一个进程/连接正在上传分片的场景；轮询 `bigfile.status`，当 `missing` 为空且会话尚未完成时调用 `bigfile.complete`。如果没有任何上传者，等待不会自行补片。

限制与注意：

- 默认分片大小取 `upload_chunk_size`（默认 8 MiB），可用 `--chunk-size` 覆盖；服务端允许的最大分片为 10 MiB，超过返回 `OSS-602`。
- 单文件大小上限取 `max_large_upload_size`（默认 8 GB）。
- 会话 24 小时过期（`upload_session_ttl_seconds`）；同一用户最多 4 个活动会话（`upload_max_active_per_user`）。
- 协议 **没有 pause/resume 状态 op**；暂停可通过停止发送实现，之后用 `upload status` + 补发缺失分片继续。CLI 可以在本地实现“暂停显示”，但不应假设服务端有暂停状态。
- 分片传输通过 `data_base64` 嵌入 JSON 帧，单帧上限 64 MiB；10 MiB 分片编码后约 13.98 MiB，仍在上限内。
- `bigfile.init` 的目标始终是当前 Bucket + Project；不自动创建 Project，也不接受 args 指定目标。
- 上传完成后会话记录从 `data/oss.db` 的 `big_files` 表 之外的临时目录清理；`data/oss.db` 的 `big_files` 表只保存已完成大文件索引，不保存进行中的会话。

### 4.5 trash

```text
trash list [--page N] [--page-size M]
trash get <trash_id>
trash restore <trash_id> [--yes]
trash delete <trash_id> [--yes]
trash empty [--yes]
```

- `trash list`：列出未物理删除的条目，排序为 Bucket 级、Project 级、文件级，再按删除时间；默认分页。
- `trash get <trash_id>`：查看单条回收站记录。
- `trash restore`：
  - 文件级恢复不覆盖目标；目标同名文件已存在时返回 `OSS-401`。
  - Bucket / Project 级恢复必须 `force=true`。目标已存在时执行合并：冲突同名文件会被覆盖，成功后记录删除回收站条目。
  - 原 Bucket 或 Project 已不存在时可能返回 `OSS-402`。
- `trash delete`：永久删除，必须 `force=true`，不可恢复。
- `trash empty`：清空整个回收站，必须 `force=true`；空回收站可能直接成功，但 CLI 仍可提示确认。
- 标识为 `oss-trash-YYYYMMDD-N`。

### 4.6 share

```text
share create <file_id|file_name> [--expire-days N] [--max-downloads N]
share list [--page N] [--page-size M]
share get <share_id>
share delete <share_id> [--yes]
share download <token> [--to <local-path>]
```

- `share create`：
  - `<file_id|file_name>` 必须对应当前上下文中的活动文件。CLI 按标识形式选择 IPC 的 `file_id` 或 `file_name` 字段；服务端都按文件定位规则解析。
  - `--expire-days` 默认 7，允许 0～3650；`0` 表示永久。`--max-downloads` 默认 0，表示不限次数。
  - 返回 `share_id`、`token`、`share_url`、文件信息、`expire_time`、`max_download_count`。
  - 分享链接格式：`http://<host>:<port>/api/share/s/<token>`；由服务端当前 HTTP 监听配置计算。
- `share list`：只返回未被撤销的记录（`is_valid=true`）；已过期或次数用尽的记录仍可能在列表中，CLI 应根据 `expire_time`、`max_download_count`、`download_count` 显示实际状态。协议不提供按文件过滤的参数。
- `share get <share_id>`：返回包含 `is_valid` 的完整记录；即使已撤销也可以查看。
- `share delete <share_id>`：撤销分享；必须 `force=true`，删除后链接立即失效，记录仍保留用于查询。
- `share download <token>`：通过 IPC 读取分享文件并返回 `{file_name, mime_type, size, path}`；**每次成功调用都会使下载次数 +1**。CLI 从服务端 `path` 复制文件。该 op 是公开 op，不需要访问令牌；其余 share 命令需要令牌。失败：
  - `OSS-500`：分享不存在、已撤销或不可用；
  - `OSS-501`：已过期；
  - `OSS-502`：下载次数用完；
  - `OSS-002` / 文件数据缺失：文件不可用。

### 4.7 config

```text
config list
config set max_upload_size <size>
config set token_ttl <duration>
config set server_enabled <true|false>
config set server_host <host>
config set server_port <port>
```

- `config list`：先调用 `config.get`，再调用 `config.server.get`，分两段展示。
  - `data/oss.db` 的 `config` 表字段：`version`、`current_user`、`current_bucket`、`current_project`、`max_upload_size`、`max_large_upload_size`、`upload_chunk_size`、`upload_session_ttl_seconds`、`upload_max_active_per_user`、`size_unit`、`language`、`token_ttl_seconds`。
  - 默认值：普通上传上限 50 MB、大文件上限 8 GB、分片 8 MB、会话 24 小时、最多 4 个活动会话、token 7 天。
  - `data/oss.db` 的 `server_config` 表字段：`enabled`、`host`、`port`、`restart_required`。
- `config set max_upload_size <size>`：接受纯字节整数或 `KB`/`MB`/`GB` 字符串（1 KB = 1024 字节，忽略大小写和空格），范围 1 KB～100 GB；立即影响普通上传和 URL 上传。
- `config set token_ttl <duration>`：CLI 接受 `7d`、`12h`、`3600` 等写法并转换为**秒**发送；服务端要求大于 0。只影响后续签发，不会使已签发 token 立即过期。
- `config set server_enabled|server_host|server_port <value>`：调用 `config.server.set`，至少一个字段；服务端校验 host 和端口（1～65535）。实际监听配置在服务启动时读取，因此响应中的 `restart_required=true` 表示需要重启服务。
- 下列字段目前只能直接编辑 `data/oss.db` 的 `config` 表，协议没有对应设置 op：`max_large_upload_size`、`upload_chunk_size`、`upload_session_ttl_seconds`、`upload_max_active_per_user`。
- 协议还提供 `config.set_current`（`bucket`、`project` 可选）和 `config.set_token_ttl` 等操作，供客户端直接调用；CLI 的日常切换建议使用 `bucket use` / `project use`。
- `config.get` 不返回账号 token；token 只能通过 `user.login` / `user.token.renew` 获取。

### 4.8 system

```text
system ping
system status
system consistency
system link-consistency
system link-consistency repair <password>
```

- `system ping`：健康检查，返回字符串 `"服务正常"`。
- `system status`：与 HTTP `/api/system/status` 相同的数据（服务状态、当前上下文、配置等）。
- `system consistency`：只读数据一致性检查。报告中的 `consistent=false` 表示发现异常；**服务端不会自动删除、覆盖或修复数据**。CLI 可根据报告设置退出码 6，但不改变服务端数据。
- `system link-consistency`：只读链接一致性检查，对应 op `system.link_consistency`；检查持久化链接（当前为 `user_account.avatar`）前缀是否与当前访问前缀一致。
- `system link-consistency repair <password>`：对应 op `system.link_consistency.repair`；校验当前账号口令（为空 `OSS-001`、错误 `OSS-020`）后，把持久化链接前缀批量改为当前 `base_url`（保留路径与查询参数）。已分发出去的旧地址无法由服务端改写。

### 4.9 本地命令与 service

以下命令由 CLI 项目自行实现，**不映射 IPC**：

- `help [命令组]`
- `version`
- `exit` / `quit`
- `service status|start|stop|restart`（如果 CLI 负责服务进程生命周期）
- `log tail` / `log path`（如果 CLI 需要展示服务日志）

如果 CLI 随附 Java 服务或负责启动它：

1. 确定数据根和服务 jar 位置；
2. 启动服务并等待 `hello` 成功且 `root` 与预期数据根一致；
3. 再处理业务命令；
4. 服务停止期间 IPC 命令应返回清晰的“服务未运行”错误，而不是伪装成业务错误。

服务端默认日志位置：`<数据根>/log/oss.log`、`web.log`、`error.log`。其中 `oss.log`、`web.log` 超过 3 MB 只保留最新 20 行；`error.log` 只收 ERROR，单个文件 10 MB 轮转、保留 7 天。

## 5. IPC 命名管道协议

### 5.1 连接

- 管道名默认 `\\.\pipe\oss-manager.control`。
- 管道名优先级（服务端）：`oss.ipc.pipe` > 环境变量 `OSS_PIPE` > 默认值。
- 关闭 IPC：`oss.ipc.enabled=false` 或 `OSS_IPC_ENABLED=false`。
- 仅支持 Windows；非 Windows 自动跳过并记录警告。Windows 上启用 IPC 但管道创建失败时，服务启动失败，不会静默降级。
- 同一管道名只允许一个 `oss-manager` 进程作为服务端；客户端遇到 `ERROR_FILE_NOT_FOUND` 或 `ERROR_PIPE_BUSY` 时建议重试，连接等待建议 5 秒。
- 服务端启动时创建管道实例，每次接受连接后立即准备下一个实例；可同时服务多个连接，每个连接内按请求顺序逐帧处理，可以连续发送多帧。
- 客户端建议超时：普通命令 30 秒；大文件导入/合并类命令 30 分钟。服务端本身不额外设置请求超时。

### 5.2 帧格式

管道使用字节模式，每一帧：

```text
+----------------------+----------------------------------+
| 4 字节长度（小端）    | UTF-8 JSON 载荷                  |
+----------------------+----------------------------------+
```

- 长度只计算 JSON 载荷，不包含 4 字节头。
- 长度必须大于 0，且不超过最大帧长度；默认 **64 MiB**（`oss.ipc.max-frame-bytes` 可配置）。
- 读写都必须循环直到完成所需字节数；管道写入可能部分完成。
- 非法长度：服务端尽量返回一帧 `OSS-006` 后断开该连接。
- JSON 解析失败或请求根节点不是对象：返回 `OSS-006`，连接保持。
- `args` 不是 JSON 对象：返回 `OSS-001`，连接保持。

### 5.3 请求与响应信封

请求：

```json
{
  "id": 7,
  "op": "file.list",
  "token": "<token>",
  "args": {"page": 1, "size": 10},
  "root": "D:\\Data\\Temp\\CPPLangProjectTest\\oss",
  "pid": 1234
}
```

- `id`：整数，建议每连接递增；服务端原样回传。非整数按 `0` 处理。
- `op`：必填操作名；缺失或空返回 `OSS-001`。
- `token`：受保护 op 必填，必须是请求顶层的 JSON 字符串（`<token>` 为占位符）；写在 `args` 中无效。公开 op 可以不带 token。
- `args`：可选，必须是 JSON 对象；缺省为 `{}`。
- `root`、`pid`：可选。`root` 仅是请求信息，实际数据根固定为服务启动时的值，**不支持切换**。
- 字段统一 `snake_case`。

成功响应：

```json
{"id": 7, "ok": true, "data": {}}
```

失败响应：

```json
{"id": 7, "ok": false, "error": {"code": "OSS-001", "message": "page 必须从 1 开始"}}
```

- 成功只有 `data`，失败只有 `error`；不存在的字段不会输出为 `null`。
- `error.code` 使用服务端 `OSS-*` 错误码，`message` 为可直接展示的中文说明。
- 公开 op 只有 `hello`、`system.ping`、`user.check`、`user.login`、`user.create`、`user.reset`、`user.delete`、`share.download`；其余 op 未携带 `token`、`token` 非字符串或不匹配时返回 `OSS-018`，token 已过期时返回 `OSS-019`。
- 认证在 op 解析后、`args` 解析前执行，因此未知 op 不带 token 时返回 `OSS-018`，带有效 token 时才返回 `OSS-002`。
- `user.login` 返回的 token 与 HTTP 的 `X-OSS-Token` 相同；`user.token.renew` 会轮换它。`hello` 会返回 `token_required` 和 `public_ops`，协议版本为 2。

### 5.4 操作表

所有分页参数支持 `page`（默认 1）和 `size`/`page_size`（默认 10）。

#### 5.4.1 系统与用户

| op | args | data |
|---|---|---|
| `hello` | 无 | 服务信息，见 5.5 |
| `system.ping` | 无 | `"服务正常"` |
| `system.status` | 无 | 与 HTTP 状态对象相同 |
| `system.consistency` | 无 | 只读一致性报告 |
| `system.link_consistency` | 无 | 链接一致性检查报告（持久化链接前缀 vs 当前访问前缀） |
| `system.link_consistency.repair` | `password` | 口令确认后批量修正持久化链接前缀，返回 `{updated_count, base_url, message, report}`；口令为空 `OSS-001`，错误 `OSS-020` |
| `user.check` | 无 | `{normal, username, message, password_changed}`；公开；检测账号是否存在且信息完整 |
| `user.create` | `username`、`password` | `UserVO`；公开；仅当无账号且 `data/oss.db` 的 `files` 表无记录时成功 |
| `user.login` | `username`、`password` | `LoginVO`，含 `token`、`token_issued_at`、`token_expires_at` |
| `user.profile` | 无 | 当前用户信息（不含口令摘要和 token） |
| `user.update` / `user.password` | `username`、`old_password`、`new_password` | `{username,password_changed,data_deleted,message}`；第二次改密删除全部数据 |
| `user.token.renew` | `username`、`password` | 新 `LoginVO`；旧 token 立即失效 |
| `user.verify_password` | `password` | `{valid, message}`；校验当前账号口令（批量上传等操作前确认），不改 token；口令为空 `OSS-001`，错误 `OSS-020` |
| `user.reset` / `user.delete` | 无 | `{username,deleted,message}`；公开；删除账号与全部业务数据并重建空骨架 |

注：`hello`、`system.ping`、`user.check`、`user.create`、`user.login`、`user.reset`、`user.delete` 不需要 token；`system.status`、`system.consistency`、`system.link_consistency`、`system.link_consistency.repair`、`user.profile`、`user.update`、`user.password`、`user.token.renew` 需要 token。

#### 5.4.2 Bucket / Project

| op | args | data |
|---|---|---|
| `bucket.list` | `page`?、`size`? | `PageVO<BucketVO>` |
| `bucket.create` / `bucket.add` | `name` | `BucketCreateVO` |
| `bucket.get` / `bucket.info` | `name` | `BucketVO` |
| `bucket.use` | `name` | `BucketVO`；切换当前桶并清空当前 Project |
| `bucket.delete` | `name`、`force`? | 删除结果；非空桶需 `force=true` |
| `project.list` | `page`?、`size`? | `PageVO<ProjectVO>`，基于当前桶 |
| `project.create` / `project.add` | `name` | `ProjectVO`，创建于当前桶 |
| `project.get` / `project.info` | `name` | `ProjectVO`，基于当前桶 |
| `project.use` | `name` | `ProjectVO`，切换当前 Project |
| `project.delete` | `name`、`force`? | 删除结果；非空项目需 `force=true` |

#### 5.4.3 文件

| op | args | data |
|---|---|---|
| `file.upload` | `source`、`name`? / `file_name`? | `FileVO`；`source` 为本地路径或 http(s) URL，目标固定当前上下文 |
| `file.upload_url` | `url`、`name`? / `file_name`? | `FileVO`；目标固定当前上下文 |
| `file.upload_big` | 本地 `source`、`name`? / `file_name`?、`md5`? | `FileVO`；直接导入大文件，ID 为 `oss-big-file-YYYYMMDD-N` |
| `file.list` | `page`?、`size`?、`sort`?、`search`? | `PageVO<FileVO>`，仅普通文件 |
| `file.list_big` | `page`?、`size`?、`sort`?、`search`? | `PageVO<FileVO>`，仅已完成大文件 |
| `file.get` | `identifier` / `file_id` / `name` / `file_name` 之一 | `FileVO` |
| `file.download` | 同上 | `{file_id,file_name,bucket,project,size,md5,mime_type,path}` |
| `file.delete` | 同上 | 软删除结果，含 `trash_id` |
| `file.delete_batch` | `identifiers`（字符串数组，最多 100 项） | 批量删除结果，逐项包含成功/失败 |

说明：

- `file.upload`、`file.upload_url`、`file.upload_big` 的 `name`/`file_name` 为可选目标文件名；省略时按源文件/URL 推断。
- 目标 Bucket/Project 不能通过 args 指定；始终使用当前上下文。
- `file.upload` 的 URL 分支等价于 `file.upload_url`。普通上传的上限为 `max_upload_size`；`file.upload_big` 的上限为 `max_large_upload_size`。
- `file.upload_big` 会先把本地源复制到临时目录再导入；`md5` 可选；失败时清理临时文件。
- `file.get`/`file.download`/`file.delete`/`file.delete_batch` 的标识解析规则：当前 Bucket + Project 的活动文件，先 `file_id` 后文件名；兼容 URLDecoder 一次解码。
- `file.list_big` 与 `bigfile.list` 返回相同的大文件列表；CLI 推荐用 `file.list --big`。
- 排序：`name`（默认，ASCII 不区分大小写升序）、`size`（降序）、`id`（按日期前缀和序号比较）；其他值 `OSS-001`。搜索为文件名/`file_id` 的 ASCII 不区分大小写子串匹配。

#### 5.4.4 回收站与分享

| op | args | data |
|---|---|---|
| `trash.list` | `page`?、`size`? | `PageVO<TrashVO>` |
| `trash.get` | `trash_id` | `TrashVO` |
| `trash.restore` | `trash_id`、`force`? | 恢复结果；Bucket/Project 必须 `force=true` |
| `trash.delete` | `trash_id`、`force`? | 永久删除结果；必须 `force=true` |
| `trash.empty` | `force`（必须 `true`） | 清空结果 |
| `share.create` / `share.add` | `file_id` 或 `file_name`、`expire_days`?、`max_downloads`? | `ShareCreateVO` |
| `share.list` | `page`?、`size`? | `PageVO<ShareVO>`，只含 `is_valid=true` 的记录 |
| `share.get` / `share.info` | `share_id` | `ShareVO` |
| `share.delete` | `share_id`、`force`? | 撤销结果；必须 `force=true` |
| `share.download` | `token` 或 `share_token` | `{file_name,mime_type,size,path}`，调用成功会消耗一次下载额度 |

注：`share.download` 是公开 op，不需要 IPC 访问令牌；`share.create`/`share.list`/`share.get`/`share.delete` 必须带 token。

- 回收站文件恢复不覆盖；Bucket/Project 恢复时合并并覆盖同名文件。
- 分享默认 `expire_days=7`、`max_downloads=0`（不限）；过期/次数用完/已撤销的分享下载分别按 `OSS-501`、`OSS-502`、`OSS-500` 返回。
- `share.download` 的 `path` 是服务端文件路径；CLI 自行复制读取。

#### 5.4.5 大文件会话

| op | args | data |
|---|---|---|
| `bigfile.init` | `file_name`、`size`、`chunk_size`?、`md5`? | `BigFileStatusVO`，含 `upload_id` |
| `bigfile.upload_chunk` | `upload_id`、`index`、`data_base64` | 最新 `BigFileStatusVO` |
| `bigfile.status` | `upload_id` | `BigFileStatusVO` |
| `bigfile.complete` | `upload_id` | `BigFileCompleteVO`（`file` 为 `FileVO`，另有 `chunks`、`size`、`message`） |
| `bigfile.abort` | `upload_id`、`force`（必须 `true`） | 取消结果 |
| `bigfile.list` | `page`?、`size`?、`sort`?、`search`? | `PageVO<FileVO>`，已完成大文件 |
| `bigfile.sessions` | `page`?、`size`? | `PageVO<BigFileStatusVO>`，进行中的会话 |

- `bigfile.init` 的目标固定为当前上下文；`chunk_size` 省略时取服务端默认 8 MiB，最大 10 MiB。
- `index` 从 0 开始；分片大小必须等于会话的 `chunk_size`（最后一片除外）。
- `data_base64` 为标准 Base64；解码后字节数不匹配返回 `OSS-602`。
- 会话和分片保存在 `temp/big-file/<upload_id>/`；完成/取消/过期后清理。完成后的文件记录写入 `data/oss.db` 的 `big_files` 表。
- `bigfile.complete` 校验完整性并生成大文件 ID；CLI 必须在所有分片到齐后显式调用。
- `bigfile.abort` 必须 `force=true`。
- 没有 pause/resume op；暂停后继续上传本质上是重发 `missing` 分片。

#### 5.4.6 配置

| op | args | data |
|---|---|---|
| `config.get` / `config.list` | 无 | `ConfigEntity` 对应 JSON |
| `config.set_current` | `bucket`?、`project`? | 更新后的配置；`project` 可传空字符串清空当前项目 |
| `config.set_token_ttl` | `token_ttl_seconds` | 更新后的配置 |
| `config.set_max_upload_size` | `max_upload_size`（整数字节或 `"10MB"` 等字符串） | 更新后的配置；立即生效 |
| `config.server.get` | 无 | 监听配置，含 `enabled`、`host`、`port`、`restart_required` |
| `config.server.set` | `enabled`?、`host`?、`port`?（至少一个） | 监听配置与 `restart_required` |

`config.set_current` 不传某字段表示保持原值；传空字符串 `project` 清空当前项目；`bucket` 和 `project` 都会被校验存在。传 `bucket` 时 `project` 按更新后的 Bucket 校验。

### 5.5 hello 示例

```json
{
  "id": 1,
  "ok": true,
  "data": {
    "protocol_version": 2,
    "service": "oss-manager",
    "service_version": "3.1.0",
    "root": "D:\\Data\\Temp\\CPPLangProjectTest\\oss",
    "pipe": "\\\\.\\pipe\\oss-manager.control",
    "pid": 1234,
    "token_required": true,
    "public_ops": ["hello", "system.ping", "user.check", "user.login", "user.create", "user.reset", "user.delete", "share.download"],
    "root_switching_supported": false,
    "switched": false
  }
}
```

### 5.6 最小客户端流程

```text
1. 连接管道（遇到 file-not-found / pipe-busy 按 5 秒退避重试）
2. 发送 hello，确认 protocol_version == 2、token_required == true、root 与本地配置一致
3. 先调用公开 `user.check`；`normal=false` 时按提示调用 `user.create` 创建唯一账号（口令隐藏输入）
4. 取得 token：优先 --token / OSS_TOKEN / 本地缓存；没有则调用 user.login（口令隐藏输入）并保存返回的 token
5. 发送业务请求，每连接 id 递增；受保护 op 在顶层携带 token，公开 op 可不带
6. 读一帧响应，按 id 匹配；ok=false 展示 error.code / error.message
7. 收到 OSS-018 / OSS-019 时清除缓存并重新 user.login；脚本使用 --token 时替换为新的 token
8. 同一连接可继续发送；大文件操作由客户端按需设置更长超时
9. CLI 退出时关闭管道句柄
```

常用方式：

- 启动时用 `config.get` 读取当前 Bucket / Project / 上传上限。
- 切换上下文使用 `bucket.use` / `project.use`，或直接调用 `config.set_current`。
- 返回的 `path` 都位于服务端数据根内；CLI 不应假设数据根等于自己的当前目录。

## 6. 错误码与退出码

### 6.1 OSS 错误码

协议成功/失败由 `ok` 表示；失败时读取 `error.code`。

| 家族 | 错误码 |
|---|---|
| 通用 | `OSS-001` 参数错误、`OSS-002` 对象不存在、`OSS-003` 对象已存在、`OSS-005` 磁盘 IO、`OSS-006` JSON 格式、`OSS-008` 配置错误、`OSS-011` 数据版本不支持、`OSS-013` 目录创建失败、`OSS-016` 需要确认、`OSS-018` 未认证、`OSS-019` 令牌过期、`OSS-020` 账号或口令错误 |
| 文件名 | `OSS-100` 空文件名、`OSS-101` 非法字符、`OSS-102` 路径分隔符、`OSS-103` 保留设备名、`OSS-104` 文件名过长、`OSS-105` 同名不同内容、`OSS-106` 与 file_id 同形 |
| Bucket / Project / 上下文 | `OSS-200`/`OSS-204` 不存在、`OSS-201`/`OSS-206` 已存在、`OSS-202`/`OSS-205` 名称非法、`OSS-305` 无当前 Bucket、`OSS-306` 无当前 Project |
| 上传 | `OSS-300` URL 无效、`OSS-301` 下载来源失败、`OSS-302` 下载来源超时、`OSS-303` 超过上传上限、`OSS-304` 内容相同已存在 |
| 回收站 | `OSS-400` 回收站条目不存在、`OSS-401` 恢复冲突、`OSS-402` 恢复目标缺失 |
| 分享 | `OSS-500` 分享不存在/失效、`OSS-501` 分享过期、`OSS-502` 下载次数已用完 |
| 大文件 | `OSS-600` 上传会话不存在、`OSS-601` 会话过期、`OSS-602` 分片无效/大小不匹配、`OSS-603` 分片不完整、`OSS-604` 上传会话过多、`OSS-605` 文件 MD5 校验失败 |
| 其他 | `OSS-701` 不支持预览、`OSS-800` 服务内部错误 |

> 已知重叠：`OSS-604` 在服务端同时用于“未设置当前用户”和“上传会话过多”。CLI 展示错误时应结合 `op` 和 `message`，不要只凭 `OSS-604` 判断类别。

### 6.2 建议退出码

协议本身只保证响应信封里的 `ok` 和 `error.code`；退出码由 CLI 统一映射。建议：

| 退出码 | 含义 | 典型情况 |
|---|---|---|
| `0` | 成功 | `ok=true`；一致性检查无异常 |
| `1` | 通用错误 | 未分类错误、IO、内部错误 |
| `2` | 参数/校验错误 | `OSS-001`、`OSS-006`、`OSS-100`～`106`、`OSS-202`、`OSS-205`、`OSS-300`、`OSS-303`、`OSS-602`、`OSS-605` |
| `3` | 对象不存在 | `OSS-002`、`OSS-200`、`OSS-204`、`OSS-400`、`OSS-500`、`OSS-600` |
| `4` | 冲突/确认/状态冲突 | `OSS-003`、`OSS-016`、`OSS-105`、`OSS-201`、`OSS-206`、`OSS-304`、`OSS-401`、`OSS-402`、`OSS-501`～`502`、`OSS-601`、`OSS-603`、`OSS-604`（上传） |
| `5` | 认证/权限 | `OSS-018`、`OSS-019`、`OSS-020` |
| `6` | 数据一致性异常 | `system.consistency` 返回 `consistent=false` |
| `7` | 配置错误 | `OSS-008`、`OSS-011` |
| `8` | 服务/IPC 错误 | 服务未启动、管道连接/读写失败、超时、`OSS-800` |

对 `file.delete_batch`，只要 `failed_count > 0` 就建议退出非 0（具体码可由 CLI 取第一个失败项的映射，或统一为 4）。

## 7. 数据根与数据模型

### 7.1 目录

```text
<数据根>/
├── oss-manager-x.x.x.jar       # 核心服务 jar（x.x.x 为版本号，由 CLI 扫描同目录发现）
├── start.bat
├── data/
│   ├── oss.db                 # SQLite：config / server_config / user_account / files /
│   │                          #   big_files / share_records / trash_records / big_file_sessions
│   └── ...（v2 不再使用 user.json / file.json 等 JSON 文件）
├── log/
│   ├── oss.log           全部日志
│   ├── web.log           网络访问日志
│   └── error.log         只收 ERROR
├── repository/
│   └── <bucket>/<project>/<filename>
├── temp/
│   └── big-file/<upload_id>/   进行中的大文件分片（会话元数据在 big_file_sessions 表）
└── trash/                回收站实际数据
```

- 数据根由 `--oss.root=` 指定；`start.bat` 传入脚本所在目录。首次启动创建目录与 `data/oss.db`（建表 + 默认配置），不创建账号、Bucket 或 Project。升级 v2 后旧 JSON 文件不再读取或迁移。
- 普通文件和大文件分开索引：`data/oss.db` 的 `files` 表与 `data/oss.db` 的 `big_files` 表；二者共用同一个 Bucket/Project 上下文。
- 回收站记录在 `data/oss.db` 的 `trash_records` 表，分享记录在 `data/oss.db` 的 `share_records` 表。
- `big_files` 表只保存已完成大文件；进行中的会话保存在 `big_file_sessions` 表，分片目录在 `temp/big-file/<upload_id>/chunks/`。
- `log/oss.log`、`log/web.log` 超过 3 MB 只保留最新 20 行；`log/error.log` 单个 10 MB 轮转、保留 7 天。
- 数据根变更必须重启服务并修改启动参数，不能通过 IPC 动态切换。

### 7.2 标识与状态

| 对象 | 格式 | 存放 |
|---|---|---|
| 用户 | `u-` + 8 位十六进制 | `data/oss.db` 的 `user_account` 表 |
| 普通文件 | `oss-file-YYYYMMDD-N` | `data/oss.db` 的 `files` 表 |
| 大文件 | `oss-big-file-YYYYMMDD-N` | `data/oss.db` 的 `big_files` 表 |
| 回收站条目 | `oss-trash-YYYYMMDD-N` | `data/oss.db` 的 `trash_records` 表 |
| 分享 | `oss-share-YYYYMMDD-N` | `data/oss.db` 的 `share_records` 表 |
| 上传会话 | `upload_id` | `temp/big-file/<upload_id>/` |

普通文件的列表只从 `data/oss.db` 的 `files` 表 读取，大文件列表只从 `data/oss.db` 的 `big_files` 表 读取；`file.get` / `file.download` / `file.delete` 在当前 Context 中同时解析两类活动文件。

## 8. 与 FMT 的差异（不要照搬 fmt-cmd.md）

| 主题 | FMT 命令文档 | oss-manager / CLI 参考 |
|---|---|---|
| 登录门禁 | 业务命令要先 `login`，窗口内登录态 | CLI 无独立 `login` 门禁命令；但 IPC 除公开 op 外都要求顶层 token。首次使用先 `user create`；`user login` 取得 token，`user token renew` 需要有效 token |
| IPC 令牌 | FMT 管道不校验 token，依赖本机管道访问 | 协议 v2 要求顶层 token；公开 op 为 `hello`、`system.ping`、`user.check`、`user.login`、`user.create`、`user.reset`、`user.delete`、`share.download`；令牌与 HTTP `X-OSS-Token` 相同 |
| 账号管理 | `user create`、`update password`、`delete` | 单账号；支持未认证 `user check` 检测、`user create` 创建、一次性改密 `user update password`、未认证 `user reset`/`user delete`（CLI 二次确认）；不提供多用户/角色/权限 |
| 可执行形态 | `fmt.exe` 同时是 CLI 和服务，支持 `service install` | Java 服务 jar + 独立 CLI；`service` 命令由 CLI 项目自行决定，IPC 不提供 service op |
| 传输入口 | CLI 通过 `fmt.control`，HTTP 另有路由 | CLI 只走 `oss-manager.control`；HTTP 对浏览器/curl 保留，CLI 不需要 HTTP |
| 数据文件 | `data/oss.db` 的 `files` 表、`data/oss.db` 的 `share_records` 表、旧 `data/oss.db` 的 `trash_records` 表 兼容 | `data/oss.db` 的 `files` 表与 `data/oss.db` 的 `big_files` 表 分开；`data/oss.db` 的 `trash_records` 表 为有效索引 |
| 文件 ID | `fmt-YYYYMMDD-N` | `oss-file-YYYYMMDD-N`；大文件 `oss-big-file-YYYYMMDD-N` |
| `file get` 范围 | 文件 ID 可全局查（含回收站中） | **只查当前 Bucket + Project 的活动文件**；先 file_id 后文件名 |
| `file list` | 支持按 project/bucket 显示 | 只列当前 Bucket + Project；默认普通文件，`--big` 列大文件 |
| 上传大小 | `file upload` 受 max_upload_size，超过转分片上传 | 相同边界；`file upload-big` 为直接大文件导入；分片由 `upload start` 驱动 |
| 大文件暂停/恢复 | `upload pause` / `resume` 是服务端状态操作 | **无 pause/resume op**；客户端停止发送，之后按 `missing` 重传分片 |
| 上传列表 | `upload list` 合并历史、可 `--all` | `upload list` 只列活动会话（`bigfile.sessions`）；已完成大文件看 `file list --big` |
| 分片会话 | `temp/upload-sessions/<id>/session.json`，完成后保留 session | `temp/big-file/<upload_id>/`，完成后 `data/oss.db` 的 `big_files` 表 记录，不共用一个数据文件 |
| 同名上传冲突 | 部分场景自动改名（如大文件上传） | 当前普通上传不自动改名：同内容 `OSS-304`，同名不同内容 `OSS-105` |
| 分享默认 | 20 次、7 天 | **0 次表示不限**、7 天；`--max-downloads 0` 为不限 |
| 分享链接 | `/api/share/download/<文件名>` 等 | `/api/share/s/<token>` |
| 分享列表过滤 | 可按文件过滤 | `share.list` 无文件过滤参数；只过滤已撤销记录 |
| HTTP 认证 | `X-FMT-Token` 或 `Authorization: Bearer` | 只认 `X-OSS-Token`；公开接口仅 `POST /api/user/login`、`POST /api/user/create`（别名 `/add`）、`GET /api/system/ping`、`GET /api/share/s/{token}`；创建账号未认证，修改口令需有效 token；`user.token.renew` 需有效 token |
| HTTP token 的 CLI 获取 | `config list --show-token` 或读 data/oss.db 的 user_account 表 | 通过 `user.login` / `user.token.renew` 返回；`config.get` 不返回 token；同一个 token 也用于 IPC |
| 服务配置修改 | `config set server_*` 自动重启服务 | `config.server.set` 只返回 `restart_required=true`；重启由 CLI/部署侧负责 |
| 可动态修改的配置 | 较多 | `max_upload_size`、`token_ttl_seconds`、server enabled/host/port；其余大文件参数只能编辑 data/oss.db 的 config 表 |
| 错误码 | `FMT-xxx` | `OSS-xxx`，见第 6 节 |
| 回收站恢复 | 桶/Project 合并/冲突列出 | 桶/Project 必须 force，合并覆盖同名文件；文件恢复不覆盖，冲突 `OSS-401` |
| 删除确认 | CLI 确认 + 服务端 force 独立校验 | 多数操作如此；**`file.delete` 在服务端没有 force 参数**，由 CLI 负责确认 |

FMT 文档中的构建、测试、HTTP 路由、服务安装、日志清理、FTP 类扩展等不适用于本 IPC 参考；账号创建、改密和重置使用本文档第 4.1 节规则。

## 9. 已知边界与暂不支持

- IPC 仅本机 Windows 命名管道；不提供远程 IP 或跨机访问。
- IPC 协议 v2 对除公开 op 外的所有 op 校验访问令牌；公开 op 为 `hello`、`system.ping`、`user.check`、`user.login`、`user.create`、`user.reset`、`user.delete`、`share.download`。令牌只有一个账号、没有角色区分；管道仍只监听本机。
- 协议版本 1 与 2 不兼容：v2 增加顶层 `token`、`protocol_version=2`、`token_required` 和 `public_ops`；旧客户端必须升级。
- IPC 固定数据根，不支持 `root` 动态切换。
- CLI 不经过 HTTP；HTTP 的预览、Range 下载等能力不通过 IPC 提供（`file.download` 给服务端路径）。
- 大文件分片没有 pause/resume 服务端状态；没有上传历史合并和自动过期清理命令（过期由服务端在访问/启动流程处理）。
- 大文件分片传输使用 Base64 JSON 帧，不是流式二进制管道；10 MiB 分片以上不可用（最大分片 10 MiB）。
- `service`、`log`、`help`、`version`、`exit` 不属于 IPC 协议；由 CLI 项目自行实现。
- 单账号模型不支持多用户、角色或权限；支持创建、一次性改密和重置，不提供 HTTP 重置接口。
- `max_large_upload_size`、`upload_chunk_size`、`upload_session_ttl_seconds`、`upload_max_active_per_user` 只能修改 `data/oss.db` 的 `config` 表。
- `file.delete` / `file.delete_batch` 的服务端实现不校验 force；如 CLI 跳过确认，服务端无法阻止。
- `OSS-604` 目前存在“无当前用户/上传会话过多”两个含义重叠。
- 文件链接由服务端按本机 HTTP 配置生成，文件名原样拼接、不做百分号编码；HTTP 客户端需自行处理 URL 编码。
- 仅当 CLI 自己随附/启动 Java 服务时，才由 CLI 负责数据根、服务进程和管道可用性；本协议不提供生命周期 op。

## 10. 最小示例

### 10.1 交互式

```text
> oss-manager-cli.exe
oss> user check
oss> user create lazy
oss> user login
oss> bucket list
oss> project use images
oss> file list --page 1 --page-size 20 --sort size --search report
oss> file upload D:\Data\report.txt
oss> file download oss-file-20261215-1 --to D:\Out\report.txt
oss> file list
oss> share create oss-file-20261215-1 --max-downloads 3
oss> upload start D:\Data\big.rar --chunk-size 8MB --wait
oss> upload status <upload_id>
oss> upload cancel <upload_id>
oss> exit
```

### 10.2 一次性命令

```powershell
# 首次创建唯一账号（无默认账号；无 token 即可执行）
oss-manager-cli.exe user create lazy

# 登录并取得 token（交互输入口令；CLI 可写入本地缓存）
oss-manager-cli.exe user login

# 连接默认管道，使用缓存 token 输出 JSON 信封
oss-manager-cli.exe --json file list --page 1 --page-size 10

# 显式传入 token（适合脚本）
oss-manager-cli.exe --token <token> --json file list --page 1 --page-size 10

# 指定管道和自动确认
oss-manager-cli.exe --pipe "\\.\pipe\oss-manager.control" --token <token> --yes trash empty

# 修改服务配置（重启后生效）
oss-manager-cli.exe --token <token> config set server_host 127.0.0.1
oss-manager-cli.exe --token <token> config set max_upload_size 100MB
```

重置账号（交互流程，服务端 `user.reset` 不校验 token，随机数由 CLI 生成并校验）：

```text
oss> user reset
是否要重置并删除所有数据 (y/N) y
随机数二次确认(80342331)：80342331
删除用户成功，使用user create <username> 或者http创建用户
```

### 10.3 帧示例

握手：

```json
{"id":1,"op":"hello"}
```

列表：

```json
{"id":2,"op":"file.list","token":"<token>","args":{"page":1,"size":10,"sort":"size","search":"report"}}
```

URL 上传：

```json
{"id":3,"op":"file.upload_url","token":"<token>","args":{"url":"https://example.com/a.txt","name":"报告.txt"}}
```

大文件分片：

```json
{"id":10,"op":"bigfile.init","token":"<token>","args":{"file_name":"big.rar","size":33500000,"chunk_size":8388608}}
{"id":11,"op":"bigfile.upload_chunk","token":"<token>","args":{"upload_id":"big-...","index":0,"data_base64":"..."}}
{"id":12,"op":"bigfile.status","token":"<token>","args":{"upload_id":"big-..."}}
{"id":13,"op":"bigfile.complete","token":"<token>","args":{"upload_id":"big-..."}}
```

配置：

```json
{"id":20,"op":"config.set_max_upload_size","token":"<token>","args":{"max_upload_size":"100MB"}}
```
