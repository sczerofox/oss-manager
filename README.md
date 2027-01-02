# oss-manager

一个用 **Spring Boot** 实现的文件管理系统核心服务，功能与 FMT 开发文档对齐，但用 Java 重写。
Windows 侧的 `oss-manager-cli.exe` 是独立项目，已通过本机 IPC 命名管道与本服务联调；
CLI 命令与管道协议合并见 [docs/ipc-protocol.md](docs/ipc-protocol.md)。
Java 接入 SDK 见 [docs/oss-java.md](docs/oss-java.md)（普通 Java）与
[docs/oss-springboot.md](docs/oss-springboot.md)（Spring Boot），源码位于 `sdk/`。

## 当前完成范围

| 能力 | 状态 |
|---|---|
| 标准 Spring Boot 分层结构（controller → service → io → entity） | ✅ |
| 运行目录自动初始化：`data/ log/ repository/ temp/ trash/`（无 config/ 目录） | ✅ |
| SQLite 数据库 `data/oss.db` 自动建表、默认配置写入与事务读写 | ✅ |
| 单账号：HTTP / IPC 创建（未认证，仅允许一个账号）、一次性改密、重置 | ✅ |
| Bucket / Project 的列表、创建、切换（目录即实体，名称统一小写） | ✅ |
| 账号登录（PBKDF2-SHA256，10 万轮）与令牌认证 | ✅ |
| `start.bat` 一键启动并自动生成目录与文件 | ✅ |
| 基础文件上传 / 列表 / 查询 / 下载 / 软删除 | ✅ |
| URL 上传（服务端抓取 http/https 来源） | ✅ |
| 回收站（桶 / 项目 / 文件）：列表 / 详情 / 恢复 / 永久删除 / 清空 | ✅ |
| 分享链接：创建 / 列表 / 详情 / 失效 / 公开下载 | ✅ |
| 大文件分片上传（`/api/big-file/`） | ✅ |
| 运行中动态修改普通文件 / URL 上传上限（`max_upload_size`） | ✅ |
| 数据一致性检查（只读检测与异常报告） | ✅ |
| HTTP 请求级上下文：`X-OSS-Bucket` / `X-OSS-Project` 多桶多项目并发（管道/CLI 仍用全局当前上下文） | ✅ |
| 本机 IPC 命名管道（供独立 `oss-manager-cli.exe` 调用，不经过 HTTP） | ✅ |
| Linux 交互式运维修复脚本 `scripts/oss-repair.sh`（修改监听地址 / 备份恢复 / 查看配置） | ✅ |

## 运行目录（jar 与 start.bat 放同一目录）

```text
<数据根>/
├── oss-manager-3.1.0.jar
├── start.bat
├── oss-repair.sh         Linux 交互式运维修复脚本（改 host / 备份恢复 / 查看配置）
├── data/
│   └── oss.db            SQLite 数据库（唯一存储：配置 + 全部业务索引）
│                         config / server_config / user_account / files / big_files /
│                         share_records / trash_records / big_file_sessions / id_counters
├── log/
│   ├── oss.log           全部日志（超过 3MB 只保留最新 20 行）
│   ├── web.log           每次网络访问（超过 3MB 只保留最新 20 行）
│   └── error.log         只收 ERROR（10MB 轮转，保留 7 天）
├── repository/
│   └── <bucket>/<project>/   Bucket / Project 目录即实体，名称统一小写
├── temp/                 临时文件（可随时清空）
└── trash/
```

`<数据根>` 由 `--oss.root=` 指定；`start.bat` 传的是**脚本所在目录**。

## 测试 / 部署目录（不要用开发目录）

约定在 `D:\Data\Temp\CPPLangProjectTest\oss` 下跑：

```powershell
# 构建
.\mvnw.cmd -DskipTests package

# 部署到测试目录
$dst = 'D:\Data\Temp\CPPLangProjectTest\oss'
copy target\oss-manager-3.1.0.jar $dst -Force
copy start.bat $dst -Force
copy scripts\oss-repair.sh $dst -Force

# 启动（首次启动自动建目录与 data/oss.db；不创建账号、Bucket 或 Project）
cd $dst
.\start.bat
```

默认端口 `4122`，可覆盖：`set OSS_PORT=18080`。

启动日志示例：

```text
数据根新建目录：data, log, repository, temp, trash
数据根新建文件：data/oss.db, log/oss.log, log/error.log, log/web.log
数据根初始化完成
```

开发目录保持干净：运行期目录已在 `.gitignore` 里；自动化测试的数据根也全部指向
`target/` 或系统临时目录，不会在工程根目录生成 `data/ repository/`。

## 账号与初始数据

服务启动**不会**创建任何默认账号、Bucket 或 Project；首次启动后数据根只有空骨架。

- 首次使用通过 `POST /api/user/create` 或 IPC `user.create` 创建唯一账号；
- 已有账号，或 `data/oss.db` 的 `files` 表中已存在文件记录时，创建返回 `OSS-003`；
- 创建成功后清空当前 Bucket / Project，并把 `data/oss.db` 的 `config` 表 `current_user` 设为该账号；
- 账号只允许一个；用户名使用 ASCII 字母、数字、`_`、`.`、`-`，最长 32 字节；
- 修改口令需携带有效令牌并验证旧口令，只能修改一次；第二次修改（旧口令校验通过）会删除账号及业务数据，保留 `log/`；
- 重置账号只提供 IPC 接口 `user.reset`（别名 `user.delete`），不需要令牌；
  CLI 侧必须先询问 `y/N`，再用 8 位随机数二次确认，服务端清除 `data/ repository/ temp/ trash/` 后重建空骨架。

## 监听地址配置

HTTP 监听开关、地址和端口保存在 `data/oss.db` 的 `server_config` 表（单行）：

| 字段 | 默认值 | 说明 |
|---|---|---|
| `enabled` | `true` | 是否启用 HTTP 服务；`false` 时不创建 Web 容器，只完成数据根初始化，随后进程以退出码 `0` 退出 |
| `host` | 首次初始化自动探测的本机局域网 IPv4（如 `172.20.10.10`；探测不到回退 `localhost`） | 监听地址，同时用于拼接下载/预览/分享链接；支持 IPv4、IPv6 和主机名，`0.0.0.0` 监听所有网卡、`localhost` 只监听回环 |
| `port` | `4122` | 监听端口，必须在 `1～65535` 之间 |

- **首次初始化**（`data/oss.db` 不存在或 `server_config` 无记录）时，服务会先探测本机默认路由出口网卡的 IPv4（UDP 连接外部地址，不发包；失败则遍历启用的网卡取站点本地 IPv4，跳过回环/169.254/常见虚拟网桥；都失败回退 `localhost`），**首次启动就以该地址监听**，并把该 IP 写入 `server_config.host`；已有记录不会被覆盖；
- 自动写入的 `host` 是具体网卡 IP，服务只绑定该 IP：**同一台机器上 `http://localhost:4122` 将无法访问**，请用探测到的 IP 访问；如需 `localhost` 或监听所有网卡（`0.0.0.0`），首启前/后通过 `PUT /api/config/server` 或 sqlite 修改并重启；IP 变化（DHCP/换网卡）后也需要改 `server_config.host`，否则启动会因无法绑定失败；
- 配置在**启动前读取**（`ServerStartupConfig` 直接读 `data/oss.db`），修改后必须重启服务才生效；运行中的 `port` / `host` 在重启前保持不变；
- 管理接口（HTTP API 不变）：
  - `GET /api/config/server` 读取当前保存的配置，返回 `enabled`、`host`、`port`、`restart_required`；
  - `PUT /api/config/server` 部分更新 `enabled` / `host` / `port`，至少传一个字段；保存后返回 `restart_required`；
  - IPC 也可用 `config.server.set` 修改；
- 端口优先级：显式 Spring `server.port`（例如 `--server.port=0`）> 环境变量 `OSS_PORT` > `data/oss.db` 的 `server_config.port`；
- 生成的 `preview_url` / `download_url` / 分享链接 / 头像预览链接 / `GET /api/system/status` 的 `base_url` 使用**生效的监听 host + 实际端口**；IPv6 地址会加方括号，默认是 `http://localhost:4122`；
- `start.bat` 只做端口占用检查与启动提示（默认 4122，可用 `OSS_PORT` 覆盖）；`stop.bat` 的端口优先级为：脚本参数 > `OSS_PORT` > `4122`。

## 认证与令牌规则

- 公开接口只有 `POST /api/user/login`、`POST /api/user/create`（别名 `/add`）、`GET /api/system/ping` 与公开分享链接 `GET /api/share/s/{token}`，其余 `/api/**` 请求都必须携带有效令牌；
- 创建账号未认证：已有用户或 `data/oss.db` 的 `files` 表 非空时返回 `OSS-003`；请求体 `{"username":"lazy","password":"..."}`；
- 修改口令需要令牌：`POST` 或 `PUT /api/user/password`（别名 `/update`），请求体 `{"username":"...","old_password":"...","new_password":"..."}`；第一次成功后旧口令失效，第二次（旧口令正确）会删除账号和全部业务数据；
- 令牌是 32 位小写十六进制字符串，保存在 `data/oss.db` 的 `user_account` 表，有效期由 `data/oss.db` 的 `config` 表 `token_ttl_seconds` 控制（默认 `604800` 秒，即 7 天）；
- 请求头**只接受** `X-OSS-Token: <token>`；`Authorization: Bearer`、`X-FMT-Token` 等其他写法都按无令牌处理；
- `POST /api/user/login` 返回账号信息与 `token`、`token_issued_at`、`token_expires_at`；当前令牌仍然有效时重复登录会复用同一令牌，避免把其它客户端的会话挤掉；
- `POST /api/user/token/renew` 需要携带当前有效令牌，用用户名和口令续期，**总是生成新令牌**，旧令牌立即失效；令牌过期后不能续期，请重新登录；
- 缺少或无效令牌返回 HTTP 401 + `OSS-018`；令牌过期返回 HTTP 401 + `OSS-019`；
- `GET /api/user` 只返回账号资料，不包含令牌或口令哈希；
- IPC `user.reset` / `user.delete` 不需要令牌；重置后旧令牌全部失效，需要重新创建账号；
- `PUT /api/config/token-ttl` 修改令牌有效期，请求体 `{"token_ttl_seconds":3600}`，必须大于 0；只影响之后签发的令牌。

```powershell
$login = Invoke-RestMethod -Method Post http://127.0.0.1:4122/api/user/login `
  -ContentType 'application/json' -Body '{"username":"lazy","password":"123456"}'
$headers = @{ 'X-OSS-Token' = $login.data.token }
Invoke-RestMethod http://127.0.0.1:4122/api/system/status -Headers $headers
```

## 文件上传规则（基础版）

- 上传：`POST /api/file/upload`，`multipart/form-data`，文件字段名 `file`；可选查询参数 `project`、`name`；目标桶取请求级上下文（`X-OSS-Bucket`，无上下文头时用全局当前 Bucket）；不支持 `bucket` 查询参数（传了会被忽略）；
- 本地文件夹批量上传：由前端选择本地文件夹后逐个调用普通上传接口（全局当前桶+当前项目；不保留子目录结构）；执行前用 `POST /api/user/verify-password`（JSON `{"password":"当前账号口令"}`，需要 token）校验口令，口令错误 `401 OSS-020`、为空 `400 OSS-001`；服务端不提供扫描客户端本地目录的接口；
- URL 上传：`POST /api/file/upload-url`，JSON 请求体：
  ```json
  {"url":"https://example.com/a.txt","file_name":"可选"}
  ```
  服务端下载 `http://` / `https://` 来源后按普通文件入库（写入 `data/oss.db` 的 `files` 表，ID 为 `oss-file-YYYYMMDD-N`）；
  目标为请求级上下文（`X-OSS-Bucket` / `X-OSS-Project`，无头时用全局当前 Bucket + Project），请求体里的 `bucket` / `project` 字段不参与解析；
  `file_name` 优先，留空时取请求 `url` 路径最后一段（先解码百分号，返回的 `preview_url` / `download_url` 仍保留原始文件名）；
  `file_name` 可不写扩展名：优先沿用 URL 路径最后一段的后缀，URL 无后缀（如 hash 链接）时按下载内容的文件头自动识别并补全（如 JPEG → `.jpg`、PNG → `.png`；支持 jpg/png/gif/bmp/webp/wav/pdf/zip/gz/rar/7z/mp4/mp3/ogg/flac），无法识别时保持原名；
  也可额外传 `extension`（如 `"webp"` / `".jpg"`）显式指定扩展名：仅当 `file_name` 有值且没带后缀时拼接到文件名末尾，`file_name` 为空时忽略该参数；
  跟随重定向，但文件名仍取自请求里的 `url`；下载大小边写边按 `max_upload_size` 判断，超限返回 `OSS-303`；
  来源非法 / 协议不支持 / 带用户名密码返回 `OSS-300`，HTTP 非 200、连接失败、下载长度不符或非 identity 压缩返回 `OSS-301`，超时返回 `OSS-302`；
  与普通上传共用内容判重（`OSS-304`）和同名冲突（`OSS-105`）规则；
- `name` 优先于 multipart 里的原始文件名；
- 作用域：范围是“当前 Bucket / Project”，可以是 HTTP 请求头上下文或全局当前上下文；`project` 参数可覆盖单次请求项目；
- 上限：`data/oss.db` 的 `config` 表 `max_upload_size`（默认 50MB），超过返回 `OSS-303`；
- 运行中可通过 `PUT /api/config/max-upload-size` 修改这个上限：请求体可以是
  `{"max_upload_size":"10MB"}` 或 `{"max_upload_size":10485760}`；支持纯字节以及
  `KB` / `MB` / `GB`，范围 1KB～100GB（非法格式或越界返回 `OSS-001`）；
  写入 `data/oss.db` 的 `config` 表后**下一次普通上传 / URL 上传立即按新上限校验，无需重启**；
  不影响大文件分片上传的 `max_large_upload_size`、分片大小等配置；
- 判重（同一个 Project 内）：
  - 内容相同 → `OSS-304 文件已存在`；
  - 内容不同但同名 → `OSS-105 文件名重复，请修改文件名`；
- 文件名校验：路径分隔符、控制字符、不可见字符、Windows 保留名、与 `oss-file-YYYYMMDD-N` / `oss-big-file-YYYYMMDD-N` 同形 → `OSS-100～106`；
- 普通文件 ID：`oss-file-YYYYMMDD-N`，写入 `data/oss.db` 的 `files` 表；大文件 ID：`oss-big-file-YYYYMMDD-N`，写入 `data/oss.db` 的 `big_files` 表；各自的 `last_id` 记录当天已分配的最大 ID，**初始为空字符串，首次分配后不再回退，永久删除后也不复用**；
- 删除是软删除：文件移到 `trash/.files/<bucket>/<project>/<file_id>/`（按 file_id 隔离，同名文件删多次不会互相覆盖），`data/oss.db` 的 `files` 表 记录置 `is_trash=true`；
- 预览：图片、文本/JSON/XML/PDF、视频/音频内联返回；视频/音频支持 HTTP Range（206），浏览器可拖动进度条；其余类型返回 `OSS-701`；
- `/api/file/list` 只返回**当前 Bucket + 当前 Project** 的普通文件；大文件用 `/api/big-file/list` 单独列出。两者共用同一套 Bucket / Project 上下文；
- `/api/file/list` 与 `/api/big-file/list` 支持 `search` 与 `sort` 查询参数，排序和搜索规则见下一节；
- 每条文件记录都带完整的 `preview_url` 与 `download_url`，形如 `http://localhost:4122/api/file/download/my file.txt`（配置的监听 host + 实际端口，默认 localhost；路径直接用**原始文件名**，不做百分号编码，客户端编码后 jar 内兼容解码）。
- `/api/file/info|preview|download|delete` 同时接受普通文件和大文件的 ID / 文件名；分享与回收站也按同一套 `file_id` 统一处理。

## 文件列表与批量删除规则

- `/api/file/list` 与 `/api/big-file/list` 都只返回当前 Bucket + 当前 Project 的记录，参数一致：
  `page` 从 1 开始（默认 1）；`size` 为 1～1000（默认 10）；`sort` 可选 `name`（默认）、`size`、`id`；`search` 可选，按文件名或 `file_id` 做不区分 ASCII 大小写的子串匹配；
- 处理顺序固定：作用域过滤 → `search` 过滤 → `sort` 排序 → 分页；越界页返回空 `records`，但保留 `total`、`total_pages` 和 `sort`；
- 排序规则：`name` 按文件名 ASCII 大小写折叠后 A→Z，同名再按 `file_id`；`size` 大的在前；`id` 按日期前缀和当天序号做自然排序，不按字符串字典序（避免 `-10` 排在 `-2` 前面）；
- `sort` 非法（包括大写的 `NAME`）返回 `OSS-001`；`sort` 为空或未传按 `name`；响应会回显 `sort`，有搜索时回显 `search`；其它分页接口响应不包含这两个字段；
- 批量删除：`POST /api/file/delete-batch`，body 为
  ```json
  {"identifiers":["oss-file-20261215-1","a.txt"]}
  ```
  每个标识同时接受 `file_id` 或文件名；一次最多 100 个；空列表、空标识、忽略大小写后的重复标识返回 `OSS-001`；整个批次只做参数前置校验，不存在的文件按项失败；
- 批量删除逐项执行，单项失败不阻断其它项，响应给出成功项与失败项：
  ```json
  {
    "total": 3,
    "deleted_count": 2,
    "failed_count": 1,
    "deleted": [ { "file_id": "...", "trash_id": "oss-trash-..." } ],
    "failed": [ { "identifier": "missing.txt", "code": "OSS-002", "message": "文件不存在：missing.txt" } ]
  }
  ```
  `deleted` 元素与单文件删除返回一致，包含 `trash_id`；失败项带错误码和错误信息。

## 大文件分片上传规则

- 前缀统一为 `/api/big-file/`；**上传会话只存在临时目录**，完成后的大文件元数据单独写入 `data/oss.db` 的 `big_files` 表，与普通文件的 `data/oss.db` 的 `files` 表 完全分开；`bucket` / `project` 与普通文件、分享共用同一套上下文；
- 会话文件：`data/oss.db` 的 `big_file_sessions` 表；分片：`temp/big-file/<upload_id>/chunks/<index>.part`；完成、取消或过期后删除整个会话目录；`temp/big-file/` 变空时一并删除，只保留 `temp/`；
- 流程：`init` → 逐片上传（可并发、可乱序）→ `status` 查询缺少的分片 → `complete` 合并入库；
- 初始化：`POST /api/big-file/init`
  ```json
  {
    "file_name": "big.mp4",
    "size": 1073741824,
    "md5": "可选，整文件 MD5",
    "bucket": "pet",
    "project": "images",
    "chunk_size": 8388608
  }
  ```
  `file_name`、`size` 必填；`bucket` / `project` 为空时用当前上下文；`chunk_size` 为空时用配置值，最大 `10MB`（`10485760` 字节），超过返回 `OSS-602`；
- 总片数 `ceil(size / chunk_size)`，序号从 **0** 开始；最后一片大小为 `size - chunk_size * (total_chunks - 1)`；
- 上传分片：`POST /api/big-file/chunk/{upload_id}/{index}`，`multipart/form-data`，字段名 `file`；单片大小必须严格等于该片应有大小，否则 `OSS-602`；
- 断点续传：`GET /api/big-file/status/{upload_id}` 返回 `uploaded`、`missing`、`received_chunks`、`received_bytes`、`expire_time`；
- 完成：`POST /api/big-file/complete/{upload_id}`；服务端校验所有分片、合并、计算 MD5（若 init 传了 `md5` 会比对），再按普通文件的同 Project 判重规则入库；成功后大文件记录写入 `data/oss.db` 的 `big_files` 表，ID 为 `oss-big-file-YYYYMMDD-N`，并删除临时会话目录；`temp/big-file/` 变空时删除该父目录；
- 取消：`DELETE /api/big-file/abort/{upload_id}?force=true&time=...`；`force=true` 与 `time` 必传；只删除临时会话和分片，不影响已完成的 `data/oss.db` 的 `big_files` 表；同样在 `temp/big-file/` 变空时删除父目录；
- 大文件完成后与普通文件共用 Bucket / Project / 回收站 / 分享；区别只在元数据文件与 `file_id` 前缀，`/api/file/list` 不会混入大文件；
- 默认上限：单文件 8GB、分片默认 8MB 且最大 10MB、会话有效期 24 小时、同时最多 4 个上传会话；分别对应 `data/oss.db` 的 `config` 表 `max_large_upload_size`、`upload_chunk_size`、`upload_session_ttl_seconds`、`upload_max_active_per_user`；
- 错误码：会话不存在 `OSS-600`、过期 `OSS-601`、分片无效/大小不符 `OSS-602`、分片不完整 `OSS-603`、会话过多 `OSS-604`、MD5 不符 `OSS-605`。

## 回收站规则（桶 / 项目 / 文件）

- 唯一索引是 `data/oss.db` 的 `trash_records` 表（结构类似 `data/oss.db` 的 `files` 表：`version`、`last_id`、`trash[]`）；
- 每条记录带 `trash_id`（`oss-trash-YYYYMMDD-N`）、`type`（bucket/project/file）、`name`、`bucket`、`project`、`size`、`files`、`deleted_at`、`is_delete`；
- 列表只返回 `is_delete=false` 的条目；`is_delete=true` 的记录保留在 `data/oss.db` 的 `trash_records` 表里（可按 `trash_id` 查详情），但不会再出现在回收站列表；
- `is_delete=false` 在回收站里可恢复；永久删除/清空后置 `is_delete=true`，`present=false`，该条目不能再恢复；
- 列表按 **桶 > 项目 > 文件** 排序；
- 恢复统一按 `trash_id`：`POST /api/trash/restore/{trash_id}?force=true`
  - 桶 / 项目 **必须 `force=true`**，文件恢复不需要；
  - 目标桶/项目已存在时合并恢复，**同名文件直接覆盖**，目标里其它文件保留；
  - 文件恢复仍是不覆盖、不改名（目标存在 → `OSS-401`），原桶/项目不存在 → `OSS-402`；
- 永久删除：`DELETE /api/trash/delete/{trash_id}?force=true`，桶/项目/文件都支持，会删除物理数据并移除对应 `data/oss.db` 的 `files` 表 记录；
- 清空：`GET/DELETE /api/trash/empty?force=true`，清空整个回收站（三种类型，包含 `is_delete=true` 的历史记录），必须 `force`；
- 删除非空桶/项目需要 `force=true`；删除后配置里的当前桶/项目会被清空。
- 永久删除 / 清空 / 恢复之后会自动递归清理 `trash/` 下的空目录，只保留 `trash/` 本身。
- 删除类响应统一带 `data.message`，格式为 `"已删除：<类型> --- <名字>"`（类型为 `文件` / `项目` / `桶`）；恢复为 `"已恢复：<类型> --- <名字>"`；文件删除还会返回 `trash_id`，可直接用于恢复。
- `log/web.log` 记录每次访问，格式：
  ```text
  ---> http://localhost:4122/api/trash/empty?force=true&time=20261212023536   force: true   time: 20261212023536
  <--- 200 OK
  ```

## 分享规则

- 索引是 `data/oss.db` 的 `share_records` 表：`version`、`last_id`、`shares[]`；
- 每条记录带 `share_id`（`oss-share-YYYYMMDD-N`）、随机 `token`、文件快照、`expire_time`、`max_download_count`、`download_count`、`is_valid`；
- `expire_days=0` 表示永久；`max_downloads=0` 表示不限次数；
- 公开链接 `http://localhost:4122/api/share/s/{token}` 不需要登录，下载一次 `download_count + 1`；
- 过期 → `OSS-501`，次数用完 → `OSS-502`，失效/不存在 → `OSS-500`；
- 删除分享只是置 `is_valid=false`，链接立即失效；列表只返回有效分享。

## 初始化规则（v2：SQLite 存储）

- 五个目录（`data/ log/ repository/ temp/ trash/`）缺则建，已存在**不删除、不覆盖、不改名**；不再创建 `config/` 目录；
- `data/oss.db` 不存在时自动创建并在同一事务里建表（`CREATE TABLE IF NOT EXISTS`），写入默认 `config` 与 `server_config` 单行；
- 数据库损坏或读取失败时**只报告、绝不重置**——启动直接失败并打出数据库路径；
- 所有写入通过 SQLite 事务（失败回滚），读写由单连接 + 锁串行保护；
- 重复启动幂等：第二次不会改写任何已有数据；
- **旧 JSON 文件（`config/*.json`、`data/*.json`）不再读取、不自动迁移**；升级 v2 请使用全新的数据根，或自行清空旧目录。

## 数据一致性检查

`GET /api/system/consistency` 需要认证令牌，执行一次**只读**一致性扫描并返回报告：

- 普通文件和大文件元数据 ↔ `repository/<bucket>/<project>/` 实际文件；
- 检测元数据缺失文件、磁盘孤儿文件、文件大小不一致、MD5 不一致；
- 检测当前 Bucket / Project 目录是否缺失；
- 检测回收站条目与实际回收站文件、回收站条目与文件元数据之间的对应关系；
- 检测分享记录保存的文件快照是否与当前文件元数据不一致；
- 扫描目录或读取文件失败时，也会以异常项写入报告。

报告字段包括 `checked_at`、`consistent`、`issue_count`、`issue_counts`、
`checked_normal_files`、`checked_big_files`、`checked_repository_files`、
`checked_trash_entries`、`checked_shares` 和 `issues`。
存在异常时 `consistent=false`，异常详情写入 `log/error.log`。

该接口**不会自动删除、覆盖或重建任何文件或元数据**；当前版本也不因发现异常而阻断其它写接口，
只负责检测、记录日志和返回报告。

## 链接一致性

文件的预览 / 下载链接与分享链接在响应时按当前 `host + port` 实时生成，不写入数据库；修改监听地址并重启后，新链接自动使用新前缀。系统内持久化的完整链接当前只有 `user_account.avatar`（头像预览地址），host / port 变更后旧前缀会失效：

- `GET /api/system/link-consistency`：只读检查持久化链接前缀是否与当前 `base_url` 一致，返回 `consistent`、`total_links`、`mismatch_count`、`links`；
- `POST /api/system/link-consistency/repair`：请求体 `{"password":"..."}`，先校验当前账号口令，再把持久化链接前缀批量改为当前 `base_url`（保留路径与查询参数）。

已分发出去的旧地址链接无法由服务端改写；旧地址不再指向本服务时只能使用新地址访问。前端“系统状态与诊断 → 链接一致性”页提供检查与口令确认修正入口。

## 运维修复脚本（Linux 交互菜单）

`scripts/oss-repair.sh` 是给 Linux 服务器用的交互式运维修复工具（发布包中与 jar、`oss-manager-cli.exe` 放在同一目录）。启动后先展示功能菜单，再按编号选择要执行的操作：

```bash
sudo bash oss-repair.sh
# 数据库或服务名不是默认值时可通过环境变量指定
sudo OSS_DB=/实际数据根/data/oss.db OSS_SERVICE=oss-manager bash oss-repair.sh
```

主菜单：

| 编号 | 功能 | 说明 |
|---|---|---|
| 1 | 修复 | 进入修复子菜单 |
| 2 | 查看当前配置 | 打印 `data/oss.db` 的 `server_config` 与 `config` 表关键字段 |
| 3 | 切换数据库路径 | 当场指定 `data/oss.db` 的实际路径并校验 |
| 0 | 退出 | |

修复子菜单：

| 编号 | 功能 | 说明 |
|---|---|---|
| 1 | 修改监听地址 host | 默认 `8.138.188.40`（可现场改），确认后依次：停服务 → 备份 → `UPDATE server_config SET host=... WHERE id=1` → 校验 → 重启 → 打印服务状态 / 端口监听 / 存活探测；重启失败会提示回滚原 host |
| 2 | 从备份恢复数据库 | 列出 `data/oss.db.bak.<时间戳>`（新 → 旧），确认后恢复；恢复前会再备份当前库，并用 `PRAGMA integrity_check` 校验 |

说明：

- 默认数据库 `/home/lazy/oss-manager/data/oss.db`，默认 systemd 服务 `oss-manager`；启动时若默认库不存在会提示输入实际路径；
- 环境变量：`OSS_DB`（数据库路径）、`OSS_SERVICE`（systemd 服务名）、`NEW_HOST`（修改 host 时的默认值）；
- 修改类操作前若服务正在运行会先停止，脚本退出（含异常退出）时自动拉起；每次写入前都会在数据库同目录生成 `oss.db.bak.<yyyyMMddHHmmss>` 备份；
- 扩展新功能：新增 `repair_<key>()` 函数，并把 `<key>` 追加到 `REPAIR_KEYS`、菜单标题追加到 `REPAIR_NAMES`，子菜单会自动出现并分发（示例见脚本头部注释）。

## IPC 命名管道（本机 CLI）

完整开发参考见 [docs/ipc-protocol.md](docs/ipc-protocol.md)：包含 CLI 命令、命令到 op 的映射、连接/帧格式、
请求/响应信封、全部 op 表、错误码、退出码，以及和 FMT 命令书的差异说明。

- 默认管道 `\\.\pipe\oss-manager.control`；可用 Spring 属性 `oss.ipc.pipe` 或环境变量 `OSS_PIPE` 覆盖；
  `oss.ipc.enabled=false`（环境变量 `OSS_IPC_ENABLED=false`）可关闭；
- 仅 Windows 使用；非 Windows 自动跳过并记录警告。Windows 上启用但管道创建失败时，服务启动失败；
- 管道为字节模式，每帧 = 4 字节小端长度 + UTF-8 JSON 载荷；默认最大帧 64MB，由
  `oss.ipc.max-frame-bytes` 调整；支持多客户端同时连接，每个连接可连续发多帧请求；
- 请求 `{"id":1,"op":"file.list","token":"<token>","args":{"page":1,"size":10}}`，成功响应 `{"id":1,"ok":true,"data":...}`，
  失败响应 `{"id":1,"ok":false,"error":{"code":"OSS-101","message":"..."}}`；错误码与 HTTP 共用；
- IPC 协议 v2：除 `hello`、`system.ping`、`user.check`、`user.login`、`user.create`、`user.reset`、`user.delete`、`share.download` 外的 op 必须在请求顶层携带
  用户访问 token（与 HTTP 的 `X-OSS-Token` 相同）；缺失或不匹配返回 `OSS-018`，过期返回 `OSS-019`；
  `hello` 返回 `protocol_version=2`、`token_required=true`、`public_ops`；IPC 请求不经过 Spring MVC 和 `AuthFilter`；
- `user.check`（公开）用于检测用户信息是否正常，返回
  `{"normal":true,"username":"lazy","message":"用户信息是否正常: 正常，用户名: lazy"}`；
  无账号或信息异常时 `normal=false`，并给出对应提示文本；
- 支持系统/用户（检测、创建、改密、重置）、Bucket/Project、普通文件上传/列表/查询/下载/删除、回收站、分享、大文件会话、
  配置与监听配置等操作；Bucket/Project 与普通文件操作默认使用当前上下文；固定使用启动时的数据根，
  不支持通过 IPC 切换 root（`hello` 返回 `root_switching_supported=false`）；
- IPC 在数据根初始化完成后启动；同一管道名同时只允许一个服务端进程；进程退出（包括
  `data/oss.db` 的 `server_config` 表中 `enabled=false`）后管道不可用；
- 配置项：
  - `oss.ipc.enabled`：默认 `true`；自动化测试在 `pom.xml` 的 surefire 中设为 `false`，仅 IPC 集成测试覆盖为 `true`；
  - `oss.ipc.pipe`：未设置时读取 `OSS_PIPE`，再回退到默认管道名；
  - `oss.ipc.max-frame-bytes`：默认 `67108864`（64MB）。

## HTTP 接口

下表除标注“公开”的接口外，都需要认证令牌（见上节）。

### HTTP 请求级上下文（多 Bucket / Project 并发）

同一个 HTTP 服务可同时服务多个 Bucket / Project（如 `pet/images` 与 `qing-ling-music/audio`）。HTTP 请求可携带可选请求头（值为 UTF-8 URL 编码）：

```http
X-OSS-Bucket: pet
X-OSS-Project: images
```

- 优先级：接口显式参数（如上传 `project`） > 请求头上下文 > 全局当前上下文（`data/oss.db` 的 `config` 表）。
- 带了 `X-OSS-Bucket` 但未带 `X-OSS-Project` 时，请求的 Project 为空、不会回退全局 Project；需要项目时由接口参数补充，否则 `OSS-306`。
- 不带任何上下文头的请求保持旧行为，使用全局当前桶/项目；`PUT /api/config/current`、`bucket/use`、`project/use` 等全局切换接口不受影响。
- 带上下文头时，禁止修改全局当前上下文（`config/current`、`config` 当前字段、`bucket/use`、`project/use` 返回 `OSS-001`）。
- 带上下文头返回的 `preview_url` / `download_url` 会附带 `?bucket=...&project=...`；`/api/file/preview|download` 也支持这两个可选查询参数（见 `docs/oss-manager-api.md` 第 1.7 节）。
- CLI 与 IPC 管道不携带请求级上下文，始终使用全局当前桶/项目。
- SDK：HTTP 模式每个 `OssClient` 配置自己的 `bucket`/`project` 后，在每次请求携带上述头，不再调用 `config.set_current`；未配置 `bucket` 的客户端回退全局当前上下文；管道模式始终使用全局当前上下文。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/system/ping` | 公开；存活探测，`data` 返回 `"服务正常"` |
| GET | `/api/system/status` | 数据根、目录/文件是否存在、当前配置与账号，含 `host` / `port` / `base_url` |
| GET | `/api/system/consistency` | 只读数据一致性检查；返回异常报告，不自动修复 |
| GET | `/api/system/link-consistency` | 只读链接一致性检查；检查持久化链接前缀是否与当前访问前缀一致 |
| POST | `/api/system/link-consistency/repair` | 口令确认后批量修正持久化链接前缀 `{"password":"..."}` |
| GET | `/api/config` | 读取 data/oss.db 的 config 表 |
| PUT | `/api/config/current` | 切换当前上下文 `{"bucket":"pet","project":"images"}` |
| PUT | `/api/config/token-ttl` | 修改令牌有效期 `{"token_ttl_seconds":604800}` |
| PUT | `/api/config/max-upload-size` | 修改普通文件 / URL 上传上限 `{"max_upload_size":"10MB"}` 或整数字节，1KB～100GB，立即生效 |
| GET | `/api/config/server` | 读取监听配置与 `restart_required` |
| PUT | `/api/config/server` | 部分修改监听配置 `{"enabled":true,"host":"localhost","port":4122}`，重启生效 |
| GET | `/api/bucket/list?page=1&size=10` | 桶分页列表（含各自 Project） |
| POST | `/api/bucket/add` | 在默认库下创建 `{"name":"work"}`（自动规范小写） |
| GET | `/api/bucket/info/{name}` | 单个 Bucket |
| POST | `/api/bucket/use/{name}` | 切换当前 Bucket（清空当前 Project） |
| DELETE | `/api/bucket/delete/{name}?force=true&time=20261213000001` | 删除桶到回收站（非空需要 force，time 必传） |
| GET | `/api/project/list?page=1&size=10` | 当前 Bucket 下的 Project 分页列表 |
| POST | `/api/project/add` | 在当前 Bucket 下创建 `{"name":"banner"}` |
| GET | `/api/project/info/{name}` | 当前 Bucket 下的单个 Project |
| POST | `/api/project/use/{name}` | 切换当前 Project |
| DELETE | `/api/project/delete/{name}?force=true&time=20261213000001` | 删除项目到回收站（非空需要 force，time 必传） |
| GET | `/api/user` | 当前账号信息（不含哈希/token） |
| POST | `/api/user/create` | 公开；创建唯一账号 `{"username":"...","password":"..."}`；已有账号或 data/oss.db 的 files 表 非空时拒绝 |
| POST / PUT | `/api/user/password` | 需要令牌；验证旧口令后修改一次；再次修改会删除账号和全部业务数据 |
| POST | `/api/user/login` | 公开；登录 `{"username":"lazy","password":"123456"}`，返回令牌 |
| POST | `/api/user/token/renew` | 需要令牌；口令续期并轮换令牌；过期请重新登录 |
| POST | `/api/user/verify-password` | 需要令牌；校验当前账号口令，用于本地文件夹批量上传等操作前确认 |
| POST | `/api/file/upload` | 基础上传（multipart，字段 `file`，可选查询参数 `project` / `name`；目标桶取请求上下文 `X-OSS-Bucket` 或全局当前桶，传 `bucket` 查询参数会被忽略） |
| POST | `/api/file/upload-url` | URL 上传（JSON：`url`、可选 `file_name`；目标取请求上下文或全局当前 Bucket + Project） |
| GET | `/api/file/list?page=1&size=10&sort=name&search=xxx` | 上下文 Bucket + Project 的文件分页列表；支持搜索、排序 |
| GET | `/api/file/info/{file_id或文件名}` | 文件信息 |
| GET | `/api/file/preview/{file_id或文件名}` | 预览（可选查询参数 `bucket`/`project`；图片/文本/PDF/视频/音频；音视频支持 Range 拖动） |
| GET | `/api/file/download/{file_id或文件名}` | 下载文件内容（attachment；可选查询参数 `bucket`/`project`） |
| DELETE | `/api/file/delete/{file_id或文件名}` | 软删除（移入 `trash/.files/<bucket>/<project>/<file_id>/`） |
| POST | `/api/file/delete-batch` | 批量软删除（JSON `identifiers`，最多 100 个，逐项返回成功/失败） |
| POST | `/api/big-file/init` | 初始化大文件上传会话 |
| POST | `/api/big-file/chunk/{upload_id}/{index}` | 上传一个分片（multipart，字段 `file`） |
| GET | `/api/big-file/status/{upload_id}` | 查询已上传/缺少的分片 |
| POST | `/api/big-file/complete/{upload_id}` | 合并分片并写入 `data/oss.db` 的 `big_files` 表 |
| DELETE | `/api/big-file/abort/{upload_id}?force=true&time=...` | 取消上传并清理临时会话/分片 |
| GET | `/api/big-file/list?page=1&size=10&sort=name&search=xxx` | 当前 Bucket + Project 已完成的大文件分页列表；支持搜索、排序 |
| GET | `/api/big-file/sessions?page=1&size=10` | 当前所有有效上传会话分页列表 |
| GET | `/api/trash/list?page=1&size=10` | data/oss.db 的 trash_records 表 分页列表（桶 / 项目 / 文件） |
| GET | `/api/trash/info/{trash_id}` | 回收站条目信息 |
| POST | `/api/trash/restore/{trash_id}?force=true` | 恢复；桶/项目必须 force，同名文件覆盖 |
| DELETE | `/api/trash/delete/{trash_id}?force=true&time=20261213000001` | 永久删除（桶 / 项目 / 文件，time 必传） |
| GET / DELETE | `/api/trash/empty?force=true&time=20261213000001` | 清空回收站；`DELETE` 为规范方法，`GET` 为浏览器直连别名，time 必传 |
| POST | `/api/share/add` | 创建分享 `{"file_id":"...","expire_days":7,"max_downloads":10}` |
| GET | `/api/share/list?page=1&size=10` | 有效分享分页列表 |
| GET | `/api/share/info/{share_id}` | 分享详情 |
| DELETE | `/api/share/delete/{share_id}?force=true&time=20261213000001` | 失效分享（force/time 必传） |
| GET | `/api/share/s/{token}` | 公开分享链接，校验过期与次数 |

响应统一信封：

```json
{"ok": true, "data": { }}
{"ok": false, "error": {"code": "OSS-202", "message": "Bucket 名称非法"}}
```

示例：

```powershell
$login = Invoke-RestMethod -Method Post http://127.0.0.1:4122/api/user/login `
  -ContentType 'application/json' -Body '{"username":"lazy","password":"123456"}'
$headers = @{ 'X-OSS-Token' = $login.data.token }
Invoke-RestMethod http://127.0.0.1:4122/api/system/status -Headers $headers
Invoke-RestMethod -Method Post http://127.0.0.1:4122/api/bucket/add `
  -ContentType 'application/json' -Body '{"name":"Work"}' -Headers $headers
```

Postman 集合在 `postman/`：先导入 `oss-manager.postman_environment.json`，运行
`oss-manager-auth.postman_collection.json` 里的登录请求会自动把 `token` 保存到环境变量；
其它集合的请求已带 `X-OSS-Token: {{token}}`。大文件流程用
`oss-manager-big-file.postman_collection.json`（先把 `bigFileName` / `bigFileSize` 改成真实值，
并让 `chunkFile` 指向真实分片文件；`init` 成功后会自动保存 `uploadId`）。URL 上传用
`oss-manager-url-upload.postman_collection.json`：登录请求把令牌写入集合自己的
`urlUploadToken`（不依赖环境里的 `token`），再改 `sourceUrl` / `fileName` 调
`POST /api/file/upload-url`；默认来源是本机公开的 `/api/system/ping`。
文件列表与批量删除用 `oss-manager-file-list.postman_collection.json`：可测试默认排序、
搜索、按大小/ID 排序以及部分成功的批量删除。配置上限用
`oss-manager-config.postman_collection.json`：读取当前配置、用字符串/整数字节修改
`max_upload_size`，并验证越界值返回 `OSS-001`。数据一致性检查用
`oss-manager-consistency.postman_collection.json`：先运行认证集合取得令牌，再调用
`GET /api/system/consistency` 查看当前报告。账号创建、登录与改密用
`oss-manager-user.postman_collection.json`：创建后可登录；修改口令需要旧口令和令牌。

## 源码结构（扁平分层）

```text
src/main/java/org/lazy/oss/
├── OssManagerApplication.java     入口：SpringApplication.setBanner(new StartBanner())
├── banner/     StartBanner                        启动图案
├── common/     ApiResponse、Constants             公共类（统一响应、常量）
│   ├── error/  ErrorCode                          错误码
│   └── log/    Log                                日志入口
├── config/     OssProperties、DataRootInitializer、ServerStartupConfig、BaseUrlProvider、AuthFilter、IpcProperties、IpcServerRunner  应用配置、启动初始化、令牌认证与 IPC 启动
├── controller/ System / Config / User / Bucket / Project / File / BigFile / Share  HTTP 接口
├── data/       数据传输（不落盘）
│   ├── dto/    CreateBucketRequest、CreateProjectRequest、LoginRequest…
│   └── vo/     BucketVO、ProjectVO、UserVO、LoginVO、SystemStatusVO…
├── entity/     ConfigEntity、UserEntity、FileIndex…         数据实体
├── exception/  BizException、GlobalExceptionHandler         jar 内异常处理
├── io/         文件读写
│   ├── DataRootPaths、SqliteDatabase、RepositoryScanner
│   └── repository/  ConfigRepository、UserRepository…（按实体读写 SQLite data/oss.db）
├── ipc/        NamedPipeApi、NamedPipeServer、NamedPipeClient（Windows 命名管道）
├── service/    业务逻辑接口（含 ConsistencyService、IpcService）
│   └── impl/   业务实现（*ServiceImpl）
└── util/       NameUtils、HostUtils、PasswordUtils、IdUtils、TimeUtils、TokenUtils

src/main/resources/application.properties
src/test/java/org/lazy/oss/   integration / io / service / util 对应测试
docs/ipc-protocol.md          CLI 命令 + 本机 IPC 协议开发参考（供独立 CLI 项目对接）
docs/oss-java.md              oss-client-core 普通 Java SDK 使用说明
docs/oss-springboot.md        oss-spring-boot-starter 接入说明
sdk/                          Maven 多模块 SDK（oss-client-core / oss-spring-boot-starter）
scripts/oss-repair.sh         Linux 交互式运维修复脚本（改 host / 备份恢复 / 查看配置）
```

分层职责：

| 层 | 职责 |
|---|---|
| banner | 启动 logo，只在真正启动时打印 |
| common | 公共类：统一响应、常量、错误码、日志入口 |
| config | jar 内部配置（OssProperties）与启动初始化 |
| controller | Web/HTTP 服务，只做参数接收与结果返回 |
| data | 数据传输：dto（请求）/ vo（响应），不落盘 |
| entity | 数据实体，对应 SQLite data/oss.db 中的表 / 记录 |
| exception | jar 内异常：错误码 + BizException + 全局异常处理 |
| io | 存储与文件读写：SQLite（SqliteDatabase）、路径、目录扫描、Repository |
| service | 业务逻辑（接口 + impl） |
| util | 工具类 |

调用方向：`controller → service(接口) → io.repository → io / entity`；
`data.dto / data.vo` 只在 controller 与 service 之间传递；`common`、`util` 不依赖业务层。


## 启动图案

`banner/StartBanner.java` 实现 Spring Boot 的 `Banner` 接口，在 `main` 里注册；
只在真正启动时打印（单元测试不会刷屏）。信息来自 `application.properties`：

| 配置 | 默认值 |
|---|---|
| `oss-manager.name` | `oss-manager` |
| `oss-manager.author` | `lazy` |
| `oss-manager.version` | `3.1.0` |

```text
     ████     ████
    ░██░██   ██░██                                       █████
    ...
    :: oss-manager  v3.1.0 ::
    作者 lazy    Spring Boot 4.2.0    Java 25
    监听 localhost:4122    数据根 D:\Data\Temp\CPPLangProjectTest\oss
```

## 配置项

| 配置 | 默认值 | 说明 |
|---|---|---|
| `oss.root` | `./` | 数据根；`start.bat` 传脚本目录 |
| `data/oss.db` 的 `server_config` 表 | `enabled=true`、`host=自动探测的本机局域网 IPv4（失败回退 localhost）`、`port=4122` | HTTP 监听开关/地址/端口；启动前读取，修改后重启生效；首次初始化自动写入探测 IP，已有记录不覆盖 |
| `data/oss.db` 的 `config` 表 `max_upload_size` | `52428800`（50 MB） | 普通文件 / URL 上传上限；通过 `PUT /api/config/max-upload-size` 修改后立即生效，范围 1KB～100GB |
| `server.port` | 由 `data/oss.db` 的 `server_config` 表 `port` 决定 | 显式设置时优先级最高；否则环境变量 `OSS_PORT` 可覆盖 `data/oss.db 的 server_config 表` 的端口 |
| `oss.ipc.enabled` | `true` | 是否启动本机 IPC 命名管道；仅 Windows；非 Windows 自动跳过；测试中默认关闭 |
| `oss.ipc.pipe` | `\\.\pipe\oss-manager.control` | 命名管道路径；未设置时读取 `OSS_PIPE`，再回退默认值 |
| `oss.ipc.max-frame-bytes` | `67108864`（64 MB） | IPC 单帧 JSON 载荷最大字节数 |
| 日志 | `log/oss.log`、`log/web.log`、`log/error.log` | 由 `logback-spring.xml` 按 `oss.root` 落盘；oss.log / web.log 超 3MB 只留最新 20 行，error.log 10MB 轮转 / 保留 7 天 |

## 测试

```powershell
.\mvnw.cmd test
```

当前全部测试通过：SQLite 建表/读写/事务、名称校验（路径穿越/保留名/不可见字符）、
初始化幂等（不创建固定账号/桶/项目）、单账号创建与文件数据保护、一次性改密与二次改密清空、公开重置、
令牌签发/校验/过期/续期/TTL、
监听地址解析与重启标记、上传大小单位解析与动态上限、文件列表搜索/排序/批量删除、
数据一致性检查（元数据/磁盘/大小/MD5/回收站/分享异常检测且不自动修复）、
IPC 命名管道多帧/多客户端/超长帧、IPC 令牌校验/公开 op/续期后旧 token 失效、IPC 业务分派（账号检测/创建/改密/重置、Bucket/Project/文件/回收站/分享/大文件/协议错误）、
HTTP 端到端（状态/登录/Bucket/Project/文件/URL 上传/回收站/分享/大文件分片/错误信封）。

## IDEA 导入（依赖全红时看这里）

如果 IDEA 里满屏 `Cannot resolve symbol 'springframework'…`，**不是 pom 缺依赖**，
而是 IDEA 的 Maven 导入器崩了。日志里通常是：

```text
com.google.inject.CreationException: Unable to create injector
1) [Guice/MissingImplementation]: No implementation for ArtifactHandlerManager was bound.
```

原因：Spring Initializr 生成的 Maven Wrapper 用了 **3.10.x**，IntelliJ IDEA 2025.1 的
`Maven3XServerEmbedder` 还不兼容它。本仓库已把 wrapper 固定在 **Maven 3.9.9**。

处理步骤：

1. IDEA 右侧 Maven 工具窗口 → **Reload All Maven Projects**（循环箭头）；
2. 仍报红：`Settings → Build, Execution, Deployment → Build Tools → Maven`
   - **Maven home path**：选 `Use Maven wrapper`（现在是 3.9.9）或 `Bundled (Maven 3)`；
   - **Local repository**：建议用默认 `~/.m2/repository`（与命令行构建一致）；
   - 应用后再次 Reload；
3. 还不行：`File → Invalidate Caches / Restart`；
4. 确认 `Project Structure → Project` 的 SDK 是 **17**、Language level 是 **17**。

验证是否只是 IDE 问题：命令行执行 `.\mvnw.cmd test`，能过就说明代码与依赖都正常。

## 后续维护

1. `oss-manager-cli.exe` 位于独立项目，已按 `docs/ipc-protocol.md` 的命令与管道通讯参考对接本服务，包含 `user create` / `user password` / `user reset` 的交互确认。
2. 修改 IPC 协议或操作参数时，需同步更新本仓库 `docs/ipc-protocol.md`、CLI 项目文档与两边测试。

字段命名、错误码与初始化规则均按 `FMT 开发文档.md`，便于与既有实现对照。
