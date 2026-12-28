# oss-manager HTTP API（前端接入指南）

面向前端 / Web 调用方：覆盖登录鉴权、上下文切换、Bucket / Project、普通文件、大文件分片、回收站、分享、配置与系统状态等全部 HTTP 接口。

> 默认地址：`http://localhost:4122`（实际 host/port 以运行目录 `data/oss.db` 的 `server_config` 表 为准，可被 `--server.port` / 环境变量覆盖）。
> 所有接口路径以 `/` 开头，没有额外的 context-path。本文示例默认 `API_BASE = http://localhost:4122`。

## 0. 先看这 7 条

1. **除 5 类公开接口外，全部需要请求头 `X-OSS-Token: <token>`**。公开接口只有：`POST /api/user/login`、`POST /api/user/create`（别名 `/add`）、`GET /api/system/ping`、`GET /api/share/s/{token}`、`GET /api/temp/preview/{file_name}`。
2. **JSON 字段统一 snake_case**（如 `file_id`、`file_name`、`total_pages`），请求体和响应体都是。请求请用 `Content-Type: application/json`。
3. **统一响应信封**：成功 `{"ok":true,"data":...}`；失败 `{"ok":false,"error":{"code":"OSS-xxx","message":"..."}}`，且 HTTP 状态码与错误类型对应。判断成功看 `ok`，不要只看 HTTP 200。
4. **服务端没有配置 CORS**。浏览器跨域直接访问会被预检拦截。开发期请用 Vite / Webpack / Nginx 反向代理 `/api`，生产环境由同源网关转发（见 [第 13 节](#13-前端接入注意事项)）。
5. **文件 `preview_url` / `download_url` 同样需要 `X-OSS-Token`**。不能直接塞进 `<img src>` / `<a href>` / `<video src>`；需 `fetch` 带 header 取 `Blob` 后转 `URL.createObjectURL`，或走公开分享链接。**头像预览是例外**：`/api/temp/preview/user_avatar.<ext>` 无需 token，可直接给 `<img src>`。
6. **本服务是单账号模型**：一个数据根只有一个账号；登录时若旧令牌仍有效会复用同一令牌。
7. **用户头像**存放在 `temp/user_avatar.<ext>`（只能有一张图片），上传后预览链接会写入 `data/oss.db` 的 `user_account` 表 `avatar` 字段，详见 [第 10 节](#10-用户头像)。host / port 变更后可用 [第 9.4 节](#94-链接一致性检查与修正) 的链接一致性接口检查并修正旧前缀。
8. **多 Bucket / Project 并发**：HTTP 请求可带可选头 `X-OSS-Bucket` / `X-OSS-Project` 指定本次请求的客户端上下文，互不影响；不带头的请求仍使用服务端全局当前上下文（CLI 管道也仍使用全局当前上下文）。详见 [第 1.7 节](#17-请求级上下文多-bucket--project-并发)。

## 1. 通用约定

### 1.1 响应信封

```json
{
  "ok": true,
  "data": {}
}
```

```json
{
  "ok": false,
  "error": {
    "code": "OSS-105",
    "message": "文件名重复（内容不同）：hello.txt，请修改文件名"
  }
}
```

- 成功时没有 `error` 字段，失败时没有 `data` 字段。
- 时间字段为本地时间 ISO 字符串，**不带时区**，例如 `"2026-12-20T22:40:18"`。
- 空字符串通常表示“无 / 永久 / 未设置”，如分享的 `expire_time`。

### 1.2 路径参数 `identifier`

`/api/file/info`、`/api/file/preview`、`/api/file/download`、`/api/file/delete` 的路径参数 `identifier` 既可以是 `file_id`（如 `oss-file-20261218-1`、`oss-big-file-20261218-3`），也可以是**当前 Bucket + 当前 Project 内**的文件名（“当前”可以是请求级上下文或全局上下文，见 1.4 / 1.7）；查找时大小写不敏感（ASCII）。大文件也走这组接口，`/api/big-file/` 下的路径参数则是 `upload_id` 或分片 `index`。

- 含中文、空格、`#`、`?` 等的文件名必须 `encodeURIComponent`。
- 推荐统一用 `file_id` 拼 URL，避免编码问题：

```js
const url = `${API_BASE}/api/file/info/${encodeURIComponent(fileId)}`;
```

### 1.3 分页

| 参数 | 默认 | 约束 |
|---|---|---|
| `page` | `1` | 从 1 开始，`< 1` 返回 `OSS-001` |
| `size` | `10` | `1 ~ 1000`，超出返回 `OSS-001` |

分页响应（`PageVO`）：

```json
{
  "ok": true,
  "data": {
    "records": [],
    "total": 196,
    "page": 1,
    "size": 10,
    "total_pages": 20
  }
}
```

- 页码越界返回空 `records`，仍保留 `total` / `total_pages`。
- 只有文件列表与大文件列表会多返回 `sort`（始终有）与 `search`（有搜索词时才有）；其他分页接口没有这两个字段。

### 1.4 当前上下文（current bucket / project）

绝大多数接口依赖“当前 Bucket + 当前 Project”：

- 默认上下文保存在 `data/oss.db` 的 `config` 表，是全局唯一的当前桶/项目；用 `PUT /api/config/current` 或 `POST /api/bucket/use/{name}` / `POST /api/project/use/{name}` 切换。CLI 管道始终使用这个全局当前上下文。
- HTTP 请求可额外通过 `X-OSS-Bucket` / `X-OSS-Project` 请求头携带**请求级上下文**，仅对该请求生效、不会修改全局当前上下文；不带头的请求继续使用全局当前上下文。详见 [1.7](#17-请求级上下文多-bucket--project-并发)。
- 上传普通文件（`POST /api/file/upload`）时可以用查询参数 `project` 临时指定目标 Project；目标 Bucket 取请求上下文的 Bucket（无请求上下文时取全局当前桶），请求里的 `bucket` **查询参数**仍不支持、会被忽略；其他接口（列表、删除、分享、回收站、下载等）按请求上下文或全局当前上下文解析。
- 没有当前 Bucket → `OSS-305`；没有当前 Project → `OSS-306`；指定的项目不存在 → `OSS-204`（当前桶不存在时 → `OSS-200`）。
- 删除当前桶/项目后会清空对应当前上下文。

### 1.5 `force` 与 `time` 确认参数

危险操作需要显式确认：

- `force=true` 用于：删除非空 Bucket / Project、恢复桶或项目回收站条目、永久删除回收站条目、清空回收站、删除分享、取消大文件上传会话。缺省为 `false`，会返回 `OSS-016`（或 `OSS-001`，见具体接口）。
- `time` 是部分删除/取消接口的**必传查询参数**（服务端目前只要求存在，不校验格式，前端一般传 `Date.now()` 或 `YYYYMMDDHHmmss`）：

| 接口 | 是否必须 `time` |
|---|---|
| `DELETE /api/bucket/delete/{name}` | 必须 |
| `DELETE /api/project/delete/{name}` | 必须 |
| `DELETE /api/share/delete/{share_id}` | 必须 |
| `DELETE /api/trash/delete/{trash_id}` | 必须 |
| `GET\|DELETE /api/trash/empty` | 必须 |
| `DELETE /api/big-file/abort/{upload_id}` | 必须 |
| `DELETE /api/file/delete/{identifier}` | 不需要（也没有 `force`） |
| `POST /api/file/delete-batch` | 不需要 |

缺少 `time`、`force` 等必传查询参数会返回 `400` + `OSS-001`（例如 `缺少请求参数：time`）。

### 1.6 接口速查

| 方法 | 路径 | 认证 | 说明 |
|---|---|---|---|
| POST | `/api/user/create`（别名 `/api/user/add`） | 公开 | 创建唯一账号 |
| POST | `/api/user/login` | 公开 | 登录获取 token |
| GET | `/api/user` | 需要 | 当前账号资料 |
| POST/PUT | `/api/user/password`（别名 `/api/user/update`） | 需要 | 修改口令（第二次会清空全部业务数据） |
| POST | `/api/user/token/renew` | 需要 | 用账号口令轮换 token |
| POST | `/api/user/verify-password` | 需要 | 校验当前账号口令（批量/危险操作前确认） |
| POST | `/api/temp/upload` | 需要 | 上传用户头像（仅图片，multipart，字段 `file`） |
| GET | `/api/temp/preview/{file_name}` | 公开 | 公开预览头像图片（无需 token） |
| GET | `/api/config` | 需要 | 读取 data/oss.db 的 config 表 与当前上下文 |
| PUT | `/api/config` | 需要 | 通用部分修改 data/oss.db 的 config 表（所有可配置字段，原子校验） |
| PUT | `/api/config/current` | 需要 | 设置当前 Bucket / Project |
| PUT | `/api/config/token-ttl` | 需要 | 修改 token 有效期 |
| PUT | `/api/config/max-upload-size` | 需要 | 修改普通上传大小上限 |
| GET | `/api/config/server` | 需要 | 读取监听配置 |
| PUT | `/api/config/server` | 需要 | 修改监听配置（需重启生效） |
| GET | `/api/bucket/list` | 需要 | Bucket 分页列表 |
| POST | `/api/bucket/add` | 需要 | 创建 Bucket |
| GET | `/api/bucket/info/{name}` | 需要 | Bucket 详情 |
| POST | `/api/bucket/use/{name}` | 需要 | 切换当前 Bucket |
| DELETE | `/api/bucket/delete/{name}` | 需要 | 删除 Bucket 到回收站 |
| GET | `/api/project/list` | 需要 | 当前 Bucket 下项目分页列表 |
| POST | `/api/project/add` | 需要 | 创建 Project |
| GET | `/api/project/info/{name}` | 需要 | Project 详情 |
| POST | `/api/project/use/{name}` | 需要 | 切换当前 Project |
| DELETE | `/api/project/delete/{name}` | 需要 | 删除 Project 到回收站 |
| POST | `/api/file/upload` | 需要 | 普通文件上传（multipart） |
| POST | `/api/file/upload-url` | 需要 | URL 拉取上传 |
| GET | `/api/file/list` | 需要 | 普通文件分页列表 |
| GET | `/api/file/info/{identifier}` | 需要 | 文件信息 |
| GET | `/api/file/preview/{identifier}` | 需要 | 内联预览（支持 Range） |
| GET | `/api/file/download/{identifier}` | 需要 | 下载（attachment） |
| DELETE | `/api/file/delete/{identifier}` | 需要 | 删除文件到回收站 |
| POST | `/api/file/delete-batch` | 需要 | 批量删除到回收站 |
| POST | `/api/big-file/init` | 需要 | 初始化大文件上传会话 |
| POST | `/api/big-file/chunk/{upload_id}/{index}` | 需要 | 上传分片（multipart） |
| GET | `/api/big-file/status/{upload_id}` | 需要 | 查询会话进度 / 缺失分片 |
| POST | `/api/big-file/complete/{upload_id}` | 需要 | 合并分片并入库 |
| DELETE | `/api/big-file/abort/{upload_id}` | 需要 | 取消上传会话 |
| GET | `/api/big-file/list` | 需要 | 已完成大文件分页列表 |
| GET | `/api/big-file/sessions` | 需要 | 进行中的上传会话分页 |
| GET | `/api/trash/list` | 需要 | 回收站分页列表 |
| GET | `/api/trash/info/{trash_id}` | 需要 | 回收站条目详情 |
| POST | `/api/trash/restore/{trash_id}` | 需要 | 恢复 |
| DELETE | `/api/trash/delete/{trash_id}` | 需要 | 永久删除单条 |
| GET/DELETE | `/api/trash/empty` | 需要 | 清空回收站 |
| POST | `/api/share/add` | 需要 | 创建分享 |
| GET | `/api/share/list` | 需要 | 有效分享分页列表 |
| GET | `/api/share/info/{share_id}` | 需要 | 分享详情 |
| DELETE | `/api/share/delete/{share_id}` | 需要 | 删除（失效）分享 |
| GET | `/api/share/s/{token}` | 公开 | 公开分享下载 |
| GET | `/api/system/ping` | 公开 | 存活探测 |
| GET | `/api/system/status` | 需要 | 服务与数据根状态 |
| GET | `/api/system/consistency` | 需要 | 只读一致性检查报告 |
| GET | `/api/system/link-consistency` | 需要 | 只读链接一致性检查（持久化链接前缀 vs 当前访问前缀） |
| POST | `/api/system/link-consistency/repair` | 需要 | 口令确认后批量修正持久化链接的访问前缀 |

### 1.7 请求级上下文（多 Bucket / Project 并发）

同一个 HTTP 服务可以同时服务多个 Bucket / Project 上下文（例如 Project01 使用 `pet/images`、Project02 使用 `qing-ling-music/audio`）。客户端在每个 HTTP 请求上携带可选请求头：

```http
X-OSS-Bucket: pet
X-OSS-Project: images
```

- 请求头值按 UTF-8 URL 编码（Bucket/Project 名称可能含中文）；`X-OSS-Project` 只能与 `X-OSS-Bucket` 一起使用，只带 Project 头返回 `400 OSS-001`。
- 解析优先级：**接口显式参数**（如上传 `project`、大文件 init 的 `project`） > **请求头上下文** > **全局当前上下文**。
- 带了 `X-OSS-Bucket` 但未带 `X-OSS-Project`：该请求的 Project 为空，**不会回退到全局当前 Project**；需要 Project 的操作必须由接口参数补充，否则返回 `400 OSS-306`（例如只配置桶的客户端上传时需传 `?project=...`、列表需带 Project 头或客户端默认 Project）。
- 不带任何上下文头：完全沿用全局 `config.current_bucket/current_project`，与旧客户端、浏览器前端、CLI 管道行为一致。
- 带上下文头的请求不会修改全局当前上下文：
  - `PUT /api/config/current`、`PUT /api/config`（修改 `current_bucket/current_project` 字段）、`POST /api/bucket/use/{name}`、`POST /api/project/use/{name}` 在带上下文头时返回 `400 OSS-001`；
  - `POST /api/project/add`、`POST /api/bucket/add` 的请求上下文是当前桶时，按上下文桶/项目操作，不会顺带修改全局当前上下文。
- 上下文 Bucket 不存在返回 `404 OSS-200`，Project 不存在返回 `404 OSS-204`。
- 文件接口（上传、URL 上传、列表、大文件 init/list/sessions、信息、预览、下载、删除、批量删除、分享创建）以及 Project 列表/创建/查询/删除均支持请求级上下文；`GET /api/config`、账号、系统诊断、分享列表/下载、头像等仍按全局数据工作。
- 带上下文头调用文件相关接口时，返回的 `preview_url` / `download_url` 会附加 `?bucket=...&project=...` 查询参数；因此即使全局上下文后续切换，持有该链接仍可访问原文件（仍需 `X-OSS-Token`）。`GET /api/file/preview/...`、`GET /api/file/download/...` 也支持直接传这两个可选查询参数，未传时使用请求头上下文或全局上下文。
- 管道（IPC）协议不携带请求级上下文，CLI 与管道模式 SDK 始终使用全局当前桶/项目。

## 2. 认证与账号

请求头**只认** `X-OSS-Token`；`Authorization: Bearer ...` 等不会被识别。未带/无效令牌返回 HTTP `401` + `OSS-018`，过期返回 HTTP `401` + `OSS-019`。

### 2.1 创建账号（公开）

```http
POST /api/user/create
Content-Type: application/json

{"username": "lazy", "password": "123456"}
```

- 仅在**没有账号且 `data/oss.db` 的 `files` 表中没有文件记录**时成功；已有账号返回 `409 OSS-003`。
- 用户名规则：ASCII 字母、数字、`_`、`.`、`-`，最长 32 字节，不能是 `.` 或 `..`。口令不能为空。
- 成功响应（`UserVO`，**不含 token**，创建后需再调用登录）：

```json
{
  "ok": true,
  "data": {
    "username": "lazy",
    "user_id": "u-1369ef27",
    "current_bucket": "",
    "current_project": "",
    "created_at": "2026-12-16T14:24:37",
    "updated_at": "2026-12-16T14:24:37",
    "last_login_at": "",
    "password_set": true,
    "avatar": ""
  }
}
```

- 别名：`POST /api/user/add`。
- `avatar` 为头像预览链接，未设置时是空字符串 `""`。

### 2.2 登录（公开）

```http
POST /api/user/login
Content-Type: application/json

{"username": "lazy", "password": "123456"}
```

成功响应（`LoginVO`）：

```json
{
  "ok": true,
  "data": {
    "username": "lazy",
    "user_id": "u-1369ef27",
    "token": "0123456789abcdef0123456789abcdef",
    "token_issued_at": "2026-12-16T14:24:37",
    "token_expires_at": "2026-12-23T14:24:37",
    "current_bucket": "pet",
    "current_project": "images",
    "created_at": "2026-12-16T14:24:37",
    "updated_at": "2026-12-20T22:40:18",
    "last_login_at": "2026-12-20T22:40:18",
    "password_set": true,
    "avatar": ""
  }
}
```

- 账号不存在、用户名或口令错误 → `401 OSS-020`；用户名或口令留空 → `400 OSS-001`。
- token 是 32 位小写十六进制字符串，默认有效期 7 天（`data/oss.db` 的 `config` 表 `token_ttl_seconds`）。
- **当前 token 仍然有效时重复登录会复用同一个 token**（不会把其他标签页挤下线）。
- 登录错误码 `OSS-020` 与 `OSS-018/019` 同为 HTTP 401，需要前端按 `error.code` 区分“凭证错误”与“未登录/过期”。

### 2.3 当前账号资料

```http
GET /api/user
X-OSS-Token: <token>
```

返回 `UserVO`（字段同 2.1，含 `avatar`），不包含 token 或口令哈希。

### 2.4 修改口令

```http
POST /api/user/password
X-OSS-Token: <token>
Content-Type: application/json

{"username": "lazy", "old_password": "123456", "new_password": "newpass"}
```

也支持 `PUT /api/user/password`、`POST/PUT /api/user/update`。

成功响应：

```json
{
  "ok": true,
  "data": {
    "username": "lazy",
    "password_changed": true,
    "data_deleted": false,
    "message": "口令修改成功，再次修改将删除全部数据"
  }
}
```

**重要语义**：

- 旧口令错误 → `OSS-020`；新口令为空 → `OSS-001`。
- 第一次修改只更换口令，token 和当前上下文保留。
- **第二次**（账号已被标记为修改过口令）再调用并校验旧口令通过，会直接删除账号与全部业务数据（`data/ repository/ temp/ trash/`，`log/` 保留），响应 `password_changed=false`、`data_deleted=true`，旧 token 立即失效，需要重新创建账号。前端必须做二次确认。

### 2.5 轮换 token

```http
POST /api/user/token/renew
X-OSS-Token: <当前有效 token>
Content-Type: application/json

{"username": "lazy", "password": "123456"}
```

- **必须携带当前有效 token**；令牌过期后不能续期，只能重新登录。
- 成功后总是生成新 token，**旧 token 立即失效**，前端需立即替换本地保存的 token。
- 响应结构与登录相同（`LoginVO`）。

### 2.6 校验当前账号口令（执行前确认）

供**本地文件夹批量上传**等操作在执行前做手动口令确认（不改变 token、不产生新 token）。

```http
POST /api/user/verify-password
X-OSS-Token: <token>
Content-Type: application/json

{"password": "<当前账号口令>"}
```

- **需要有效 token**；口令为空/未传/请求体为空 → `400 OSS-001`；口令不正确 → `401 OSS-020`（“口令不正确”）；token 无效/过期 → `401 OSS-018` / `OSS-019`。
- 成功响应：

```json
{"ok": true, "data": {"valid": true, "message": "口令验证通过"}}
```

- 只校验当前账号口令，不会轮换/失效现有 token；适合前端在批量上传前弹窗展示“当前 Bucket / Project + 输入口令”，验证通过后再开始批量调用 `POST /api/file/upload`。

## 3. 配置与上下文

### 3.1 读取配置

```http
GET /api/config
X-OSS-Token: <token>
```

响应 `ConfigEntity`：

```json
{
  "ok": true,
  "data": {
    "version": 1,
    "current_user": "lazy",
    "current_bucket": "pet",
    "current_project": "images",
    "max_upload_size": 52428800,
    "max_large_upload_size": 8589934592,
    "upload_chunk_size": 8388608,
    "upload_session_ttl_seconds": 86400,
    "upload_max_active_per_user": 4,
    "size_unit": "MB",
    "language": "zh-CN",
    "token_ttl_seconds": 604800
  }
}
```

| 字段 | 默认 | 说明 |
|---|---|---|
| `max_upload_size` | 52428800（50 MiB） | 普通上传 / URL 上传的单文件上限 |
| `max_large_upload_size` | 8589934592（8 GiB） | 大文件分片上传上限 |
| `upload_chunk_size` | 8388608（8 MiB） | 大文件默认分片大小，最大 10 MiB |
| `upload_session_ttl_seconds` | 86400（24 小时） | 大文件会话有效期 |
| `upload_max_active_per_user` | 4 | 同时活跃的大文件会话上限 |
| `size_unit` | `MB` | 前端展示大小用的单位提示，`B` / `KB` / `MB` / `GB` |
| `language` | `zh-CN` | 语言标签（1～32 位字母、数字、`_`、`-`） |
| `token_ttl_seconds` | 604800（7 天） | token 默认有效期 |
| `current_user` | 空 / 当前账号 | 当前账号名，**只读** |
| `current_bucket` | 空 | 当前 Bucket，可通过 `PUT /api/config` 或 `/api/config/current` 修改 |
| `current_project` | 空 | 当前 Project，同样可修改（`""` 表示清空） |
| `version` | `1` | 数据结构版本，**只读** |

### 3.2 设置当前上下文

```http
PUT /api/config/current
X-OSS-Token: <token>
Content-Type: application/json

{"bucket": "pet", "project": "images"}
```

- `bucket` 为 `null`/省略：保持当前桶不变；非空则必须是已存在的桶。
- `project` 为 `null`/省略：保持当前项目不变；传 `""` 表示清空当前项目；非空则必须是该桶下已存在的项目。
- 目标不存在返回 `404 OSS-200` / `OSS-204`。
- 响应为更新后的完整 `ConfigEntity`。

### 3.3 修改 token 有效期

```http
PUT /api/config/token-ttl
X-OSS-Token: <token>
Content-Type: application/json

{"token_ttl_seconds": 3600}
```

- 必须大于 0，否则 `OSS-001`；只影响之后签发的 token。响应为 `ConfigEntity`。

### 3.4 修改普通上传上限

```http
PUT /api/config/max-upload-size
X-OSS-Token: <token>
Content-Type: application/json

{"max_upload_size": "10MB"}
```

- 值可以是整数字节（`10485760`）或字符串（`"10MB"`），支持 `KB` / `MB` / `GB`，范围 1 KB ~ 100 GB（`1024 ~ 107374182400` 字节）。
- 修改后下一次普通 / URL 上传立即生效，无需重启；不影响大文件上传配置。响应为 `ConfigEntity`。

### 3.5 修改 data/oss.db 的 config 表（通用接口）

```http
PUT /api/config
X-OSS-Token: <token>
Content-Type: application/json

{
  "max_upload_size": "10MB",
  "max_large_upload_size": "2GB",
  "upload_chunk_size": "4MB",
  "upload_session_ttl_seconds": 7200,
  "upload_max_active_per_user": 8,
  "size_unit": "MB",
  "language": "zh-CN",
  "token_ttl_seconds": 3600,
  "current_bucket": "pet",
  "current_project": "images"
}
```

按字段**部分更新** `data/oss.db` 的 `config` 表：只更新请求里给出的字段，其余保持不变；响应为更新后的完整 `ConfigEntity`（字段同 3.1）。所有字段都可省略，但**至少要提供一个可修改字段**，否则返回 `400 OSS-001`。

| 请求字段 | 类型 / 格式 | 校验与范围 | 生效时机 |
|---|---|---|---|
| `max_upload_size` | 整数字节或带单位字符串，如 `10485760` / `"10MB"` | `1KB ~ 100GB`（`1024 ~ 107374182400`） | 立即作用于普通上传、URL 上传、头像上传 |
| `max_large_upload_size` | 整数字节或字符串，如 `"8GB"` | `1KB ~ 100GB` | 新的大文件 `init` / 导入按新上限校验 |
| `upload_chunk_size` | 整数字节或字符串，如 `"8MB"` | `1KB ~ 10MB`（`1024 ~ 10485760`） | 新大文件会话的默认分片大小；已有会话保留各自 `chunk_size` |
| `upload_session_ttl_seconds` | 整数（秒） | `> 0` | 新大文件会话的有效期 |
| `upload_max_active_per_user` | 整数 | `> 0` | 之后新初始化大文件会话时的活跃会话上限 |
| `size_unit` | 字符串 | 仅 `B` / `KB` / `MB` / `GB`（忽略大小写，保存为大写） | 元数据，供前端展示大小使用 |
| `language` | 字符串 | 1～32 位，仅字母、数字、`_`、`-`（如 `zh-CN`、`en-US`） | 元数据，供前端选择语言包 |
| `token_ttl_seconds` | 整数（秒） | `> 0` | 只影响之后新签发的 token，已签发 token 不变 |
| `current_bucket` | 字符串 | 必须是已存在的 Bucket；省略 / `null` / 空白表示不变 | 立即生效；不存在的桶返回 `404 OSS-200` |
| `current_project` | 字符串 | 省略 / `null` 表示不变；`""` 表示清空当前项目；非空必须是目标桶下已存在的 Project | 立即生效；不存在返回 `404 OSS-204` |

规则说明：

- **单位格式**：大小字段既支持 JSON 整数（字节），也支持字符串 `"10MB"` / `"1GB"` / `"512KB"` / `"2048"`（不区分 `KB/MB/GB` 大小写，不支持小数）。
- **原子性**：先完整校验所有字段，全部通过才写盘；任意字段非法返回 `400 OSS-001`，不存在的桶/项目返回 `404 OSS-200` / `OSS-204`，本次请求不会修改任何字段。
- **只读 / 未知字段**：`version`、`current_user` 以及未识别字段会被忽略；如果请求里只有这些字段（没有任何可修改字段），返回 `400 OSS-001`。
- **上下文快照**：通过本接口修改 `current_bucket` / `current_project` 时，会同步更新 `data/oss.db` 的 `user_account` 表里的 `current_bucket` / `current_project` 快照，与 `/api/config/current` 一致。
- 专用接口 `PUT /api/config/current`、`/token-ttl`、`/max-upload-size` 仍然保留、行为不变；它们和 `PUT /api/config` 写的是同一份 `data/oss.db` 的 `config` 表。

成功响应示例（节选，实际返回完整 `ConfigEntity`）：

```json
{
  "ok": true,
  "data": {
    "version": 1,
    "current_user": "lazy",
    "current_bucket": "pet",
    "current_project": "images",
    "max_upload_size": 10485760,
    "max_large_upload_size": 2147483648,
    "upload_chunk_size": 4194304,
    "upload_session_ttl_seconds": 7200,
    "upload_max_active_per_user": 8,
    "size_unit": "MB",
    "language": "zh-CN",
    "token_ttl_seconds": 3600
  }
}
```

### 3.6 读取 / 修改监听配置（server_config）

```http
GET /api/config/server
X-OSS-Token: <token>
```

```json
{
  "ok": true,
  "data": {"enabled": true, "host": "localhost", "port": 4122, "restart_required": false}
}
```

```http
PUT /api/config/server
X-OSS-Token: <token>
Content-Type: application/json

{"enabled": true, "host": "0.0.0.0", "port": 4122}
```

- 部分更新 `data/oss.db` 的 `server_config` 表；`enabled` / `host` / `port` 至少提供一个，空对象返回 `400 OSS-001`。
- `enabled`：布尔值，是否启用 HTTP 服务；`enabled=false` 时下次启动不创建 Web 容器、进程直接退出。
- `host`：监听地址（首尾空白会被去掉），支持 `localhost`、主机名、IPv4、IPv6（可带方括号，保存时去掉方括号）；不支持协议前缀、路径、端口等；非法返回 `400 OSS-001`。
  - **首次初始化默认值**：数据根首次启动（`data/oss.db` 不存在或没有 `server_config` 记录）时，服务会自动探测本机默认路由出口的局域网 IPv4（失败回退网卡枚举的站点本地 IPv4，再失败回退 `localhost`）作为 `host`，首次启动即按该地址监听并写入 `server_config.host`；示例里的 `"host": "localhost"` 仅表示已配置成 localhost 的情况。
  - 自动探测的 `host` 是具体网卡 IP：服务只绑定该 IP，本机 `localhost` 将无法访问，请使用该 IP；若需要本机回环或监听全部网卡，手动把 `host` 改为 `localhost` / `0.0.0.0`。已有 `server_config` 记录不会被自动覆盖。
- `port`：整数，范围 `1 ~ 65535`；非法返回 `400 OSS-001`。
- 新配置写入 `data/oss.db` 的 `server_config` 表后**需要重启服务**才生效；响应 `ServerConfigVO`：

```json
{
  "ok": true,
  "data": {"enabled": true, "host": "0.0.0.0", "port": 4122, "restart_required": true}
}
```

- `restart_required=true` 表示磁盘上的 `data/oss.db` 的 `server_config` 表 与当前运行中的监听配置不一致，重启后生效；重启前 `GET /api/system/status` 仍返回当前实际监听信息。
- 该接口改的是 `data/oss.db` 的 `server_config` 表；`data/oss.db` 的 `config` 表 的运行参数请用 3.5 的 `PUT /api/config`。

## 4. Bucket 与 Project

Bucket 是 `repository/` 下的顶层目录，Project 是 Bucket 下的目录，名称会被规范化为 ASCII 小写（`Pet` → `pet`），中文等非 ASCII 字符保持不变。名称规则：不能为空、UTF-8 不超过 255 字节、不能包含路径分隔符 / 控制字符 / `<>:"|?*` / 不可见字符，不能以 `.` 或空格结尾，不能是 Windows 保留设备名（CON、NUL、COM1、LPT1 等），不能是 `.` 或 `..`。

### 4.1 Bucket

| 接口 | 说明 |
|---|---|
| `GET /api/bucket/list?page=1&size=10` | 分页返回 `records: BucketVO[]` |
| `POST /api/bucket/add` | 请求 `{"name":"work"}`；响应 `BucketCreateVO` |
| `GET /api/bucket/info/{name}` | 响应 `BucketVO` |
| `POST /api/bucket/use/{name}` | 切换当前桶；**会清空当前 Project**；响应 `BucketVO` |
| `DELETE /api/bucket/delete/{name}?force=false&time=<必传>` | 删除到回收站；响应 `BucketDeleteVO` |

`BucketVO`：

```json
{
  "name": "pet",
  "current": true,
  "path": "D:\\Data\\Temp\\CPPLangProjectTest\\oss\\repository\\pet",
  "projects": [
    {"name": "images", "current": true, "path": "D:\\...\\repository\\pet\\images"}
  ]
}
```

`BucketCreateVO`：

```json
{
  "bucket": "work",
  "renamed": false,
  "note": null,
  "current": false
}
```

- 若请求名含大写，会创建小写桶并返回 `renamed=true`、`note` 提示。
- 如果当前还没有任何 Bucket，创建后会把它设为当前桶（`current=true`）。
- 桶已存在 → `409 OSS-201`；名称非法 → `400 OSS-202`；不存在 → `404 OSS-200`。

`BucketDeleteVO`：

```json
{
  "bucket": "work",
  "trash_id": "oss-trash-20261220-1",
  "trashed_name": "work_20261220224018",
  "files": 2,
  "bytes": 1024,
  "message": "已删除：桶 --- work"
}
```

- **非空桶必须 `force=true`**，否则 `400 OSS-016`。
- 删除会进入回收站；如果删除的是当前桶，当前桶和当前项目会被清空。
- 请求 `DELETE` 时不要漏掉 `time`。

### 4.2 Project

Project 操作作用于**当前 Bucket**；没有当前 Bucket 时统一返回 `400 OSS-305`。

| 接口 | 说明 |
|---|---|
| `GET /api/project/list?page=1&size=10` | 分页返回 `records: ProjectVO[]` |
| `POST /api/project/add` | 请求 `{"name":"banner"}`；响应 `ProjectVO` |
| `GET /api/project/info/{name}` | 响应 `ProjectVO` |
| `POST /api/project/use/{name}` | 切换当前项目；响应 `ProjectVO` |
| `DELETE /api/project/delete/{name}?force=false&time=<必传>` | 删除到回收站；响应 `ProjectDeleteVO` |

`ProjectVO`：

```json
{"name": "images", "current": true, "path": "D:\\...\\repository\\pet\\images"}
```

- 已存在 → `409 OSS-206`；名称非法 → `400 OSS-205`；不存在 → `404 OSS-204`。
- 创建时如果当前没有 Project，会自动设为当前项目（`current=true`）。
- 非空 Project 删除需要 `force=true`，否则 `400 OSS-016`；删除当前项目会清空当前项目。

`ProjectDeleteVO`：

```json
{
  "bucket": "pet",
  "project": "banner",
  "trash_id": "oss-trash-20261220-2",
  "trashed_name": "banner_20261220224018",
  "files": 3,
  "bytes": 2048,
  "message": "已删除：项目 --- banner"
}
```

## 5. 普通文件

普通文件记录在 `data/oss.db` 的 `files` 表，`file_id` 形如 `oss-file-20261218-1`。所有接口作用域为当前 Bucket + 当前 Project。

### 5.1 文件对象 `FileVO`

```json
{
  "file_id": "oss-file-20261220-1",
  "file_name": "01384077b59c.png",
  "bucket": "pet",
  "project": "images",
  "size": 72908,
  "md5": "915d97d73bd3806f9667e2a083243430",
  "extension": ".png",
  "file_type": "image",
  "preview_url": "http://localhost:4122/api/file/preview/01384077b59c.png",
  "download_url": "http://localhost:4122/api/file/download/01384077b59c.png"
}
```

- `file_type` 为粗分类：`image` / `text` / `video` / `audio` / `archive` / `pdf` / `office` / `file`。
- `preview_url`、`download_url` 使用配置的监听 host + 实际端口，路径直接使用原始文件名（未 URL 编码）。跨机/代理场景建议前端改用相对路径 + `file_id` 自行拼接，不要依赖返回的绝对地址。
- 当请求携带 `X-OSS-Bucket` / `X-OSS-Project` 上下文头时，这两个链接会追加 `?bucket=<b>&project=<p>` 查询参数（值按 UTF-8 URL 编码），脱离请求头也能定位到该请求上下文；不带上下文头时链接格式与旧版完全一致。

### 5.2 上传文件（multipart）

```http
POST /api/file/upload?project=images&name=report.pdf
X-OSS-Token: <token>
Content-Type: multipart/form-data; boundary=----...

表单字段 file: <二进制文件>
```

- **表单字段名必须是 `file`**。
- **目标 Bucket 取请求上下文中的 Bucket**（`X-OSS-Bucket`），未带上下文头时固定为全局当前配置的 Bucket（`config.current_bucket`）；本接口不接受 `bucket` 查询参数，即使请求里带了 `?bucket=xxx` 也会被忽略。
- 查询参数可选：
  - `project`：目标 Project，优先级高于请求上下文与当前 Project，必须存在于目标 Bucket 下；不传或为空时使用请求上下文 Project（仅带 `X-OSS-Bucket` 未带 `X-OSS-Project` 时为空，报 `OSS-306`）或全局当前 Project。指定 `project` **不会改变**服务端任何上下文，只影响本次上传的落点和判重范围；响应 `FileVO` 的 `bucket` / `project` 是本次实际落点。
  - `name`：远端文件名，优先于 multipart 中的原始文件名。
- 不要把 `Content-Type` 手动设成 `multipart/form-data` 而不带 boundary；用浏览器 `FormData` 时不要设置请求头，让浏览器自动生成。
- 大小上限为 `config.max_upload_size`（默认 50 MiB），超限 `413 OSS-303`。
- 成功返回 `FileVO`。

```js
const form = new FormData();
form.append('file', fileInput.files[0]);

// 可选参数都是查询参数，不是表单字段：
// project: 上传到当前桶下的指定项目（不传用当前项目）
// name:    远端文件名（不传用上传文件的原始文件名）
const query = new URLSearchParams();
query.set('project', 'images');
query.set('name', '新名字.txt');
const res = await api.post('/api/file/upload?' + query.toString(), form);
```

判重规则（同一个 Project 内）：

| 情况 | 结果 |
|---|---|
| 已有文件内容相同（MD5 相同，不论文件名） | `409 OSS-304` “文件已存在（内容相同）” |
| 内容不同但文件名相同（不区分 ASCII 大小写） | `409 OSS-105` “文件名重复（内容不同），请修改文件名” |
| 磁盘上存在同名孤儿文件 | `409 OSS-105` |
| 文件名为空 / 含非法字符 / 路径分隔符 / 保留名 / 与 `oss-file-YYYYMMDD-N` 同形等 | `400 OSS-100 ~ OSS-106` |
| 超出上限 | `413 OSS-303` |
| 无当前桶 / 项目（未传 `project` 时） | `400 OSS-305` / `OSS-306` |
| 当前桶不存在 / 指定的 `project` 不存在 | `404 OSS-200` / `OSS-204` |

> 注意：上传不会覆盖同名文件，冲突时由用户改名后重试。`name`、`project` 都应作为 URL 查询参数传（如 `?project=images&name=foo.txt`），不是 multipart 字段。

### 5.2.1 本地文件夹批量上传（前端选择本地目录）

服务端**不会**去扫描客户端电脑上的目录；本地文件夹由浏览器/客户端选择后，逐个文件调用普通上传接口。当前前端（文件管理页「上传文件夹」）的流程是：

1. 浏览器 `<input type="file" webkitdirectory multiple>` 选择本地文件夹，得到文件列表（递归包含子文件夹里的文件；上传时**不保留子目录结构**，每个文件按原文件名上传）。
2. 弹窗展示当前目标 **Bucket / Project**（`GET /api/config` 的 `current_bucket` / `current_project`，或页面当前上下文），要求用户**手动输入当前账号口令**。
3. 先调用 `POST /api/user/verify-password` 校验口令；口令错误/为空直接提示，不会上传任何文件。
4. 校验通过后，对每个文件依次/并发调用 `POST /api/file/upload`（不带 `project`，目标固定为当前桶 + 当前项目；`name` 不传则用文件原名），并汇总每个文件的成功/失败原因（如 `OSS-105` 同名冲突、`OSS-304` 内容重复、`OSS-303` 超限）。
5. 全部结束后刷新文件列表；重复文件或同名文件会留在失败列表中提示，不会覆盖已有文件。

单个文件请求等价于普通上传（见 5.2）；批量只是客户端循环调用，没有额外的服务端“扫描目录”接口。若用脚本/SDK 模拟，需要自己遍历本地目录并对每个文件调用上传接口（SDK：`oss.upload(Path)` / `oss.upload(path, name)`）。

```js
// 前端口令确认 + 批量上传核心逻辑（示意）
const { current_bucket, current_project } = (await request('/api/config')).data;
const password = await promptPassword(`将上传到 ${current_bucket} / ${current_project}，请输入账号口令确认`);
await request('/api/user/verify-password', { method: 'POST', body: { password } }); // 失败则中止

const files = Array.from(folderInput.files); // webkitdirectory 选出的文件
const results = [];
for (const file of files) {
  try {
    const form = new FormData();
    form.append('file', file);
    await request('/api/file/upload', { method: 'POST', body: form }); // 当前桶 + 当前项目
    results.push({ file: file.webkitRelativePath || file.name, ok: true });
  } catch (e) {
    results.push({
      file: file.webkitRelativePath || file.name,
      ok: false,
      reason: e?.error?.message || e?.response?.data?.error?.message || '上传失败'
    });
  }
}
```

### 5.3 URL 上传

```http
POST /api/file/upload-url
X-OSS-Token: <token>
Content-Type: application/json

{
  "url": "https://ts1.tc.mm.bing.net/th/id/OIP-C.MIPwBmCqRPpf1g1g73OzWgHaEo?r=0&rs=1&pid=ImgDetMain&o=7&rm=3",
  "file_name": "我的世界壁纸001",
  "extension": "webp"
}
```

- 服务端下载 `http/https` 来源并按普通文件入库，响应 `FileVO`。
- 目标固定为**当前 Bucket + 当前 Project**，请求中的 `bucket` / `project` 字段会被忽略（即使传了）。
- `file_name` 优先；为空时取 URL 路径最后一段（先做百分号解码）。
- `extension`：**可选的文件扩展名**，可带或不带前导点，如 `"webp"` / `".webp"` / `"jpg"`（不区分大小写，只允许 1～16 位字母或数字；非法值返回 `400 OSS-001`）。
  - **仅当 `file_name` 有值时生效**：`file_name` 本身不带扩展名时，拼成 `file_name + "." + extension`（如 `file_name="我的世界壁纸001"`、`extension="webp"` → `我的世界壁纸001.webp`）；`file_name` 已带后缀时以 `file_name` 为准，不再拼接。
  - `file_name` 为空或空白时，`extension` **完全不使用**（也不会校验），文件名取 URL 路径最后一段，再按下方自动补全规则处理（URL 无后缀时按文件头识别）。
  - 与 `file_name` 一起参与同名冲突（`OSS-105`）与内容判重（`OSS-304`）。
- `file_name` 有值但没写扩展名、也没有传 `extension` 时，服务端按以下顺序自动补全：先沿用 URL 路径最后一段的后缀；URL 无后缀（如 Bing 这类 hash/ID 路径）时按下载内容的文件头识别（如 JPEG → `.jpg`、PNG → `.png`、GIF → `.gif`、WEBP → `.webp`、PDF → `.pdf`、MP4 → `.mp4`、MP3 → `.mp3`、ZIP → `.zip` 等）；都识别不出时保持原名；已带扩展名时原样保留。
- 例：`https://ts1.tc.mm.bing.net/th/id/OIP-C.MIPwBmCqRPpf1g1g73OzWgHaEo?r=0&rs=1&pid=ImgDetMain&o=7&rm=3` 路径末段 `OIP-C.MIPwBmCqRPpf1g1g73OzWgHaEo` 没有后缀，响应头 `Content-Type: image/webp`、文件头为 `RIFF....WEBP`，实际是 WebP 图片；不传 `extension` 会自动识别为 `.webp`，传 `"extension": "webp"` 则明确按 `.webp` 拼接。
- 跟随重定向，但文件名仍取自请求中的 `url`。
- 下载过程中按 `max_upload_size` 边写边校验，超限 `413 OSS-303`。
- 错误：URL 非法 / 协议不支持 / 带用户名密码 → `400 OSS-300`；来源 HTTP 非 200、连接失败、长度不符、压缩编码非 identity → `502 OSS-301`；超时 → `504 OSS-302`。
- 与普通上传共用判重规则（`OSS-304` / `OSS-105`）。

### 5.4 文件列表

```http
GET /api/file/list?page=1&size=20&sort=name&search=hello
X-OSS-Token: <token>
```

| 参数 | 默认 | 说明 |
|---|---|---|
| `page` | 1 | 页码 |
| `size` | 10 | 每页条数，1~1000 |
| `sort` | `name` | 仅支持 `name`、`size`、`id`（区分大小写，`NAME` 会返回 `OSS-001`） |
| `search` | 无 | 按文件名或 `file_id` 做不区分 ASCII 大小写的子串匹配 |

- 只返回当前 Bucket + 当前 Project 下的**普通文件**（不含大文件、不含回收站条目）。
- 排序：`name` 按文件名 ASCII 折叠后 A→Z（同名按 `file_id`）；`size` 大的在前；`id` 按日期前缀 + 当天序号自然排序（`-2` 在 `-10` 前）。
- 响应 `PageVO<FileVO>`，额外回显 `sort`，有搜索时回显 `search`。

```json
{
  "ok": true,
  "data": {
    "records": [ { "file_id": "oss-file-20261220-1", "file_name": "hello.txt", "...": "..." } ],
    "total": 196,
    "page": 1,
    "size": 10,
    "total_pages": 20,
    "sort": "name"
  }
}
```

### 5.5 文件信息

```http
GET /api/file/info/{identifier}
X-OSS-Token: <token>
```

- `identifier` 可为 `file_id` 或文件名（**普通文件和大文件都支持**）。
- 成功返回 `FileVO`；不存在 / 已删除 → `404 OSS-002`。

### 5.6 预览

```http
GET /api/file/preview/{identifier}?bucket=pet&project=images   （查询参数可选）
X-OSS-Token: <token>
Range: bytes=0-1023            （可选）
```

- `bucket` / `project` 可选查询参数用于脱离请求头直接打开带上下文的预览链接；也支持请求头 `X-OSS-Bucket` / `X-OSS-Project`，未提供时按全局当前上下文解析（优先级：查询参数 > 请求头上下文 > 全局当前上下文）。
- 成功直接返回文件字节流（不是 JSON 信封），`Content-Type` 为对应 MIME，`Content-Disposition: inline`，带 `Accept-Ranges: bytes`。
- 支持的扩展名（不区分大小写）：
  - 图片：`.png .jpg .jpeg .gif .bmp .webp .svg`
  - 文本/代码：`.txt .md .log .properties .yml .yaml`（`text/plain`）、`.json`、`.xml`、`.html .htm`、`.css`、`.js`
  - 文档：`.pdf`
  - 视频：`.mp4 .m4v .webm .mov .mkv .avi .ogv .3gp .flv .wmv`
  - 音频：`.mp3 .wav .flac .aac .m4a .m4b .ogg .oga .opus .weba .wma .ape .aiff .aif .mid .midi .amr`
- 其它类型 → `415 OSS-701` “该文件类型不支持预览”。
- 带 `Range` 头时返回 `206 Partial Content` 与 `Content-Range`；范围非法 → `400 OSS-001`；起点超出文件大小 → `416`（`Content-Range: bytes */<size>`）。视频/音频可拖进度条。
- **需要 token**：浏览器 `<img>` / `<video>` 标签无法附加请求头，直接填 URL 会 401。前端用法见 13.3。

### 5.7 下载

```http
GET /api/file/download/{identifier}?bucket=pet&project=images   （查询参数可选）
X-OSS-Token: <token>
```

- 成功返回二进制流，`Content-Type: application/octet-stream`，`Content-Disposition: attachment; filename*=UTF-8''<encoded>`，`Content-Length` 为文件大小。
- 同样需要 `X-OSS-Token`；不存在 → `404 OSS-002`。

### 5.8 删除到回收站

```http
DELETE /api/file/delete/{identifier}
X-OSS-Token: <token>
```

- 软删除：文件移动到 `trash/.files/...`，记录置 `is_trash=true`，并在回收站生成 `trash_id`。
- 不需要 `force` 和 `time`。
- 成功响应 `FileDeleteVO`：

```json
{
  "file_id": "oss-file-20261218-1",
  "file_name": "hello.txt",
  "bucket": "pet",
  "project": "images",
  "size": 27,
  "md5": "ea429b153ae29804e...",
  "extension": ".txt",
  "file_type": "text",
  "trash_id": "oss-trash-20261218-1",
  "message": "已删除：文件 --- hello.txt"
}
```

- 把返回的 `trash_id` 传给 `POST /api/trash/restore/{trash_id}` 即可恢复。
- 文件不存在 → `404 OSS-002`。

### 5.9 批量删除

```http
POST /api/file/delete-batch
X-OSS-Token: <token>
Content-Type: application/json

{"identifiers": ["oss-file-20261218-1", "a.txt"]}
```

- `identifiers` 可混用 `file_id` 和文件名；一次最多 **100** 个。
- 空列表、空项、忽略大小写后重复的标识 → 整批返回 `400 OSS-001`。
- 逐项执行，单项失败不影响其它项：

```json
{
  "ok": true,
  "data": {
    "total": 3,
    "deleted_count": 2,
    "failed_count": 1,
    "deleted": [ { "file_id": "oss-file-20261218-1", "trash_id": "oss-trash-...", "...": "..." } ],
    "failed": [
      { "identifier": "missing.txt", "code": "OSS-002", "message": "文件不存在：missing.txt" }
    ]
  }
}
```

## 6. 大文件分片上传

流程：`init` → 分批/并发上传分片 `chunk`（可乱序、可断点续传）→ `status` 查缺片 → `complete` 合并入库。完成后写入 `data/oss.db` 的 `big_files` 表，`file_id` 形如 `oss-big-file-YYYYMMDD-N`；之后与普通文件共用查询、下载、删除、分享、回收站接口（但 `/api/file/list` 不包含大文件，需用 `/api/big-file/list`）。

### 6.1 初始化会话

```http
POST /api/big-file/init
X-OSS-Token: <token>
Content-Type: application/json

{
  "file_name": "movie.mp4",
  "size": 1073741824,
  "md5": "可选，整文件 MD5",
  "bucket": "pet",
  "project": "images",
  "chunk_size": 8388608
}
```

- `file_name`、`size`（必须 > 0）必填；`bucket` / `project` 为空时使用当前上下文。
- `chunk_size` 可省略（使用服务端配置 `upload_chunk_size`，默认 8 MiB），最大 **10 MiB（10485760）**，超过或分片总数 > 100000 → `400 OSS-602`。
- 单文件上限 `max_large_upload_size`（默认 8 GiB）→ 超限 `413 OSS-303`。
- 同时活跃会话上限 4（`upload_max_active_per_user`）→ 超出 `429 OSS-604`。
- `file_name` 规则同普通文件；`md5` 可留空，若填写会在 `complete` 时校验。
- 响应 `BigFileStatusVO`：

```json
{
  "upload_id": "big-5f3c1a...",
  "file_name": "movie.mp4",
  "size": 1073741824,
  "chunk_size": 8388608,
  "total_chunks": 128,
  "md5": "",
  "bucket": "pet",
  "project": "images",
  "uploaded": [],
  "missing": [0, 1, 2, "..."],
  "received_chunks": 0,
  "received_bytes": 0,
  "created_at": "2026-12-20T22:40:18",
  "expire_time": "2026-12-21T22:40:18"
}
```

- 总片数 `total_chunks = ceil(size / chunk_size)`，分片序号从 **0** 开始；最后一片大小为 `size - chunk_size * (total_chunks - 1)`，其余分片必须严格等于 `chunk_size`。
- 会话默认 24 小时过期（过期后返回 `410 OSS-601`）。

### 6.2 上传分片

```http
POST /api/big-file/chunk/{upload_id}/{index}
X-OSS-Token: <token>
Content-Type: multipart/form-data; boundary=----...

表单字段 file: <该分片的二进制内容>
```

- 分片大小必须**严格等于**应有大小（最后一片除外），否则 `400 OSS-602`。
- 分片可并发、可乱序，重复上传同一 `index` 会覆盖旧分片。
- 成功返回最新的 `BigFileStatusVO`（含 `uploaded` / `missing` / `received_chunks` / `received_bytes`）。
- 会话不存在 → `404 OSS-600`；已过期 → `410 OSS-601`。

### 6.3 查询会话进度

```http
GET /api/big-file/status/{upload_id}
X-OSS-Token: <token>
```

返回 `BigFileStatusVO`。可用于断点续传：只补传 `missing` 中的分片。

### 6.4 完成合并

```http
POST /api/big-file/complete/{upload_id}
X-OSS-Token: <token>
```

- 先校验所有分片到齐且大小正确（缺片 `400 OSS-603`、大小不符 `OSS-602`），再合并并计算 MD5；若 init 时传了 `md5` 且不一致 → `400 OSS-605`。
- 然后按普通文件的同 Project 判重规则入库：内容重复 `409 OSS-304`，同名不同内容 `409 OSS-105`。失败时会话仍保留，可改文件名重新 init 或取消。
- 成功后删除会话与临时分片，响应 `BigFileCompleteVO`：

```json
{
  "file": {
    "file_id": "oss-big-file-20261220-1",
    "file_name": "movie.mp4",
    "bucket": "pet",
    "project": "images",
    "size": 1073741824,
    "md5": "...",
    "extension": ".mp4",
    "file_type": "video",
    "preview_url": "http://localhost:4122/api/file/preview/movie.mp4",
    "download_url": "http://localhost:4122/api/file/download/movie.mp4"
  },
  "chunks": 128,
  "size": 1073741824,
  "message": "大文件上传完成：movie.mp4"
}
```

### 6.5 取消会话

```http
DELETE /api/big-file/abort/{upload_id}?force=true&time=1734700000000
X-OSS-Token: <token>
```

- **`force=true` 与 `time` 都必须传**；缺 `force` 返回 `400 OSS-001`“取消上传需要 force=true”，缺 `time` 返回缺少请求参数。
- 只删除临时会话和分片，不影响已入库的大文件。响应：

```json
{"upload_id": "big-5f3c1a...", "message": "已取消大文件上传：big-5f3c1a..."}
```

### 6.6 已完成大文件列表 / 进行中会话

```http
GET /api/big-file/list?page=1&size=10&sort=name&search=movie
X-OSS-Token: <token>
```

- 只返回当前 Bucket + 当前 Project 下已完成的大文件，响应 `PageVO<FileVO>`；分页、排序、搜索规则与 `/api/file/list` 完全一致。

```http
GET /api/big-file/sessions?page=1&size=10
X-OSS-Token: <token>
```

- 返回当前账号进行中的上传会话，响应 `PageVO<BigFileStatusVO>`。

### 6.7 前端分片上传示例

```js
async function uploadBigFile(file, bucket, project, onProgress) {
  const init = await api.post('/api/big-file/init', {
    file_name: file.name,
    size: file.size,
    bucket,
    project,
  });
  const { upload_id, chunk_size, total_chunks } = init;

  for (let index = 0; index < total_chunks; index++) {
    const start = index * chunk_size;
    const blob = file.slice(start, Math.min(start + chunk_size, file.size));
    const form = new FormData();
    form.append('file', blob, `${index}.part`);
    await api.post(`/api/big-file/chunk/${upload_id}/${index}`, form);
    onProgress?.(Math.round(((index + 1) / total_chunks) * 100));
  }

  return api.post(`/api/big-file/complete/${upload_id}`);
}
```

> 大文件不要使用普通 `upload` 接口。普通上传上限默认 50 MiB，且 SDK 内部会整文件读入内存。

## 7. 回收站

回收站条目有三种类型：`bucket` / `project` / `file`，`trash_id` 形如 `oss-trash-YYYYMMDD-N`。**恢复和永久删除接口的路径参数是 `trash_id`，不是 `file_id`**（控制器参数名有历史遗留，但语义按 `trash_id` 解析）。

### 7.1 条目对象 `TrashVO`

```json
{
  "trash_id": "oss-trash-20261218-1",
  "type": "file",
  "file_id": "oss-file-20261218-1",
  "name": "hello.txt",
  "bucket": "pet",
  "project": "images",
  "size": 27,
  "files": 1,
  "md5": "ea429b153ae29804e...",
  "extension": ".txt",
  "file_type": "text",
  "trash_reason": "file",
  "deleted_at": "2026-12-18T00:35:46",
  "is_delete": false,
  "present": true
}
```

- `type` 为 `bucket` 时 `file_id`/`project`/`md5` 等为 `null`；`files` 为该桶/项目内文件数。
- `present=false` 表示磁盘数据已缺失。
- 列表只返回 `is_delete=false` 的条目；永久删除后 `is_delete=true` 不再出现在列表中。

### 7.2 列表

```http
GET /api/trash/list?page=1&size=10
X-OSS-Token: <token>
```

- 返回 `PageVO<TrashVO>`，排序固定为 **桶 > 项目 > 文件**，同类型未删除优先、再按删除时间倒序。

### 7.3 详情

```http
GET /api/trash/info/{trash_id}
X-OSS-Token: <token>
```

返回 `TrashVO`；不存在 → `404 OSS-400`。

### 7.4 恢复

```http
POST /api/trash/restore/{trash_id}?force=false
X-OSS-Token: <token>
```

- **桶 / 项目必须 `force=true`**，否则 `400 OSS-016`；文件恢复不需要 `force`。
- 恢复桶 / 项目：目标目录已存在时合并恢复，同名文件**直接覆盖**，其他文件保留。
- 恢复文件：目标存在同名文件时不覆盖、不改名，返回 `409 OSS-401`。
- 恢复项目：原 Bucket 已不存在时无法恢复，返回 `409 OSS-402`。
- 恢复桶：桶目录不存在则直接移回 `repository/<bucket>/`；目标已存在则合并并覆盖同名文件。
- 成功响应 `TrashRestoreVO`：

```json
{
  "type": "file",
  "name": "hello.txt",
  "bucket": "pet",
  "project": "images",
  "file_id": "oss-file-20261218-1",
  "files": 1,
  "bytes": 27,
  "message": "已恢复：文件 --- hello.txt"
}
```

> 桶/项目恢复时 `file_id` 为 `null`、`files`/`bytes` 为条目统计值。

### 7.5 永久删除单条

```http
DELETE /api/trash/delete/{trash_id}?force=true&time=1734700000000
X-OSS-Token: <token>
```

- 必须 `force=true`（否则 `400 OSS-016`），必须带 `time`。
- 删除物理数据及对应元数据记录；桶/项目/文件三种条目都支持。
- 响应 `TrashDeleteVO`：

```json
{"trash_id": "oss-trash-20261218-1", "type": "file", "name": "hello.txt", "is_delete": true, "message": "已删除：文件 --- hello.txt"}
```

### 7.6 清空回收站

```http
DELETE /api/trash/empty?force=true&time=1734700000000
X-OSS-Token: <token>
```

- 同时支持 `GET`（浏览器 / Postman 调试别名），同样会真正清空；业务代码请用 `DELETE`。
- 必须 `force=true`（否则 `400 OSS-016`），必须带 `time`。
- 清空所有条目（含已 `is_delete=true` 的历史记录），不可撤销。响应 `TrashEmptyVO`：

```json
{"files": 12, "bytes": 34567, "message": "已清空回收站：12 个文件，34567 字节"}
```

- 空回收站也返回成功，`files=0`、`bytes=0`，`message` 为“回收站已经是空的”。

## 8. 分享

分享链接用于无需登录的公开下载。`share_id` 形如 `oss-share-YYYYMMDD-N`，`token` 为随机串。

### 8.1 创建分享

```http
POST /api/share/add
X-OSS-Token: <token>
Content-Type: application/json

{
  "file_id": "oss-file-20261218-1",
  "expire_days": 7,
  "max_downloads": 0
}
```

- `file_id` 与 `file_name` 二选一，都填时 `file_id` 优先；都为空 → `400 OSS-001`。
- `expire_days` 可省略（默认 7），范围 `0 ~ 3650`，`0` 表示永久。
- `max_downloads` 可省略（默认 0），不能为负，`0` 表示不限次数。
- 文件不存在 → `404 OSS-002`。
- 成功响应 `ShareCreateVO`：

```json
{
  "share_id": "oss-share-20261218-1",
  "token": "a1b2c3d4e5f60718293a4b5c6d7e8f90",
  "share_url": "http://localhost:4122/api/share/s/a1b2c3d4e5f60718293a4b5c6d7e8f90",
  "file_id": "oss-file-20261218-1",
  "file_name": "hello.txt",
  "expire_time": "2026-12-25T00:35:46",
  "max_download_count": 0,
  "message": "分享链接已创建：hello.txt"
}
```

### 8.2 分享列表

```http
GET /api/share/list?page=1&size=10
X-OSS-Token: <token>
```

- 只返回**有效**（`is_valid=true`）的分享，按创建时间倒序；返回 `PageVO<ShareVO>`。
- `ShareVO` 比创建响应多出：`bucket`、`project`、`size`、`download_count`、`is_valid`、`created_at`、`last_download_at`。

```json
{
  "share_id": "oss-share-20261218-2",
  "token": "f0e1d2c3b4a5968778695a4b3c2d1e0f",
  "share_url": "http://localhost:4122/api/share/s/f0e1d2c3b4a5968778695a4b3c2d1e0f",
  "file_id": "oss-file-20261218-2",
  "file_name": "hello.txt",
  "bucket": "pet",
  "project": "images",
  "size": 27,
  "expire_time": "2026-12-25T00:36:25",
  "max_download_count": 0,
  "download_count": 1,
  "is_valid": true,
  "created_at": "2026-12-18T00:36:25",
  "last_download_at": "2026-12-18T00:36:25"
}
```

### 8.3 分享详情

```http
GET /api/share/info/{share_id}
X-OSS-Token: <token>
```

返回 `ShareVO`（已失效的分享也能查到详情）；不存在 → `404 OSS-500`。

### 8.4 删除（失效）分享

```http
DELETE /api/share/delete/{share_id}?force=true&time=1734700000000
X-OSS-Token: <token>
```

- 必须 `force=true`（否则 `400 OSS-016`），必须带 `time`。
- 只把 `is_valid` 置为 `false`，公开链接立即失效，但记录仍保留在 `data/oss.db` 的 `share_records` 表。
- 响应 `ShareDeleteVO`：

```json
{"share_id": "oss-share-20261218-1", "file_name": "hello.txt", "is_valid": false, "message": "已删除：分享 --- hello.txt"}
```

### 8.5 公开分享下载（无需登录）

```http
GET /api/share/s/{token}
```

- 可直接作为 `<a href>` / 浏览器地址 / `window.open` 使用，无需任何请求头。
- 成功返回二进制文件流，`Content-Disposition: attachment`，`Content-Type` 按扩展名推断。
- 每次成功下载 `download_count + 1`，并更新 `last_download_at`。
- 失败返回统一 JSON 错误信封：

| 情况 | 错误码 | HTTP |
|---|---|---|
| token 不存在 / 分享已失效 | `OSS-500` | 404 |
| 分享已过期 | `OSS-501` | 410 |
| 下载次数用完 | `OSS-502` | 410 |
| 对应文件记录不存在（可能已被永久删除） | `OSS-002` | 404 |

## 9. 系统

### 9.1 存活探测（公开）

```http
GET /api/system/ping
```

```json
{"ok": true, "data": "服务正常"}
```

不读数据根，可用于探活 / 登录页判断服务是否可用。

### 9.2 服务状态

```http
GET /api/system/status
X-OSS-Token: <token>
```

响应 `SystemStatusVO`：

```json
{
  "host": "localhost",
  "port": 4122,
  "base_url": "http://localhost:4122",
  "root": "D:\\Data\\Temp\\CPPLangProjectTest\\oss",
  "ready": true,
  "directories": {"data": true, "log": true, "repository": true, "temp": true, "trash": true},
  "files": {
    "data/oss.db": {"exists": true, "size": 122880, "modified_at": "2026-12-24T17:20:00"}
  },
  "config": { "current_bucket": "pet", "current_project": "images", "...": "..." },
  "user": { "username": "lazy", "...": "..." }
}
```

- 字段集合以实际返回为准；`config` 为完整配置，`user` 为 `UserVO`（账号不存在时可能为 `null`）。`files` 地图的键为相对数据根的路径（当前为 `data/oss.db`，v2 起配置与数据均在该 SQLite 文件内），`modified_at` 是 UTC 的 ISO Instant 字符串。

### 9.3 数据一致性检查（只读）

```http
GET /api/system/consistency
X-OSS-Token: <token>
```

- 只读扫描：元数据 ↔ `repository/` 实际文件、磁盘孤儿文件、大小/MD5 不一致、当前 Bucket/Project 目录缺失、回收站条目与文件、分享快照等。**不会自动修复、删除或修改任何文件**。
- 响应 `ConsistencyReportVO`：

```json
{
  "checked_at": "2026-12-20T22:40:18",
  "consistent": true,
  "issue_count": 0,
  "issue_counts": {},
  "checked_normal_files": 196,
  "checked_big_files": 0,
  "checked_repository_files": 196,
  "checked_trash_entries": 3,
  "checked_shares": 2,
  "issues": []
}
```

- 每个 issue 可能包含：`type`、`category`、`message`、`file_id`、`bucket`、`project`、`file_name`、`share_id`、`trash_id`、`path`、`expected_size`、`actual_size`、`expected_md5`、`actual_md5`。
- 数据量大时耗时较长，不要在前端主流程里频繁轮询。

### 9.4 链接一致性检查与修正

文件的 `preview_url` / `download_url` 与分享的 `share_url` 都是**响应时按当前监听地址实时生成**的，不写入数据库：修改 `host` / `port` 并重启后，新返回的链接自动使用新前缀，文件本身不受影响。但此前已分发出去的旧链接（例如 `http://192.168.31.50:4122/...`）只有在旧地址仍指向本服务并可达时才能访问；改成 `localhost` 或另一个 IP 后，旧链接无法由服务端改写复活。

当前唯一会持久化完整链接的字段是 `data/oss.db` 的 `user_account.avatar`（头像预览地址）。如果 host / port 变更后不处理，接口返回与页面展示的 `avatar` 仍是旧前缀。下面两个接口用于检查并批量修正这类持久化链接：

```http
GET /api/system/link-consistency
X-OSS-Token: <token>
```

只读检查，响应 `LinkConsistencyReportVO`：

```json
{
  "checked_at": "2026-12-25T00:45:00",
  "consistent": false,
  "host": "localhost",
  "port": 4122,
  "base_url": "http://localhost:4122",
  "total_links": 1,
  "mismatch_count": 1,
  "links": [
    {
      "type": "avatar",
      "location": "user_account.avatar",
      "description": "用户头像",
      "stored_url": "http://192.168.31.50:4122/api/temp/preview/user_avatar.jpg",
      "stored_prefix": "http://192.168.31.50:4122",
      "expected_url": "http://localhost:4122/api/temp/preview/user_avatar.jpg",
      "consistent": false
    }
  ]
}
```

- `consistent=true` 表示所有持久化链接前缀均与当前 `base_url` 一致；未设置头像时 `total_links=0`、`links=[]`、`consistent=true`。
- 比较的是完整链接：`stored_url` 的协议、host、port 或路径与当前前缀推导出的 `expected_url` 不一致都会标记为 `consistent=false`；`stored_prefix` 是提取出的旧访问前缀。

```http
POST /api/system/link-consistency/repair
X-OSS-Token: <token>
Content-Type: application/json

{"password":"123456"}
```

- 先校验当前账号口令（与 `POST /api/user/verify-password` 相同规则：为空 `400 OSS-001`，错误 `401 OSS-020`，缺少请求体 `400 OSS-001`）；校验失败不修改任何数据。
- 校验通过后，把所有持久化链接的访问前缀替换为当前 `base_url`，保留路径与查询参数（如 `?v=123`），并返回修正后的报告：

```json
{
  "updated_count": 1,
  "base_url": "http://localhost:4122",
  "message": "已修正 1 条链接前缀，当前访问前缀：http://localhost:4122",
  "report": { "consistent": true, "mismatch_count": 0, "links": [ "..."] }
}
```

- 没有需要修正的链接时返回 `200`、`updated_count=0`、`message="所有链接前缀已一致，无需修改"`。
- 修正只影响服务端持久化的链接；浏览器已保存的旧链接、第三方文档里的旧地址不会因此改变，需要改用新地址访问。头像上传本身也会使用当前 `base_url` 重新写入 `avatar`。
- 修正后前端应重新拉取 `GET /api/user`（或 `GET /api/system/status`）刷新本地保存的 `avatar`。

## 10. 用户头像

头像存储规则：整个数据根只保留一张头像，固定存放在 `temp/` 根目录，文件名为 `user_avatar.<ext>`（扩展名由真实图片内容决定）；`data/oss.db` 的 `user_account` 表 `avatar` 字段保存公开预览的完整 URL。`GET /api/user`、登录与续期响应中的 `avatar` 字段同步返回该链接，未设置时为空字符串 `""`。

### 10.1 上传头像

```http
POST /api/temp/upload
X-OSS-Token: <token>
Content-Type: multipart/form-data; boundary=----...

表单字段 file: <头像图片>
```

- **需要 token**（`X-OSS-Token`）；未带/失效返回 `401 OSS-018` / `OSS-019`。
- 表单字段名必须是 `file`；请求的文件名不参与存储，存储名固定为 `user_avatar.<ext>`。例如上传 PNG（文件名 `user_avatar.png`）→ 保存到 `temp/user_avatar.png`，预览地址 `http://localhost:4122/api/temp/preview/user_avatar.png`。
- **只接受真实图片**：按文件头识别（不信任文件名 / Content-Type），支持 `png`、`jpeg`（存为 `.jpg`）、`gif`、`webp`、`bmp`；PNG/JPG/GIF/BMP 还会做解码校验。非图片、伪装扩展名、损坏文件返回 `400 OSS-001`。
- 大小上限沿用配置 `max_upload_size`（默认 50 MiB），超限 `413 OSS-303`；空文件 `400 OSS-001`。
- 上传成功流程：先写隐藏临时文件并完成校验 → **调用内部删除方法清空 `temp/` 根目录下已有图片（无论旧文件是否存在都执行删除）** → 写入新文件 `user_avatar.<ext>` → 把公开预览链接写入 `data/oss.db` 的 `user_account` 表 `avatar` 字段。校验失败不会删除旧头像。
- `/temp/` 根目录只会保留这一张头像图片；`temp/big-file/` 会话目录、`upload-*.part` 等非图片临时内容不受影响。
- 成功响应（`AvatarVO`）：

```json
{
  "ok": true,
  "data": {
    "avatar": "http://localhost:4122/api/temp/preview/user_avatar.png",
    "file_name": "user_avatar.png",
    "content_type": "image/png",
    "size": 12345,
    "message": "头像上传成功"
  }
}
```

- 再次上传会覆盖旧头像：例如旧的是 `user_avatar.png`、新上传 JPEG，则 `user_avatar.png` 被删除，生成 `user_avatar.jpg`，`data/oss.db` 的 `user_account` 表 `avatar` 与接口响应同时变为 `.../api/temp/preview/user_avatar.jpg`；旧预览地址立即 404。
- 头像预览响应带 `Cache-Control: no-cache, no-store, must-revalidate`；如前端仍遇到浏览器缓存，可在 URL 后追加 `?v=<时间戳>`（服务端忽略查询参数）。

### 10.2 公开预览头像（无需 token）

```http
GET /api/temp/preview/{file_name}
```

- **公开接口，无需 `X-OSS-Token`**，可直接用于 `<img src="http://localhost:4122/api/temp/preview/user_avatar.png">`。
- `{file_name}` 只接受 `user_avatar.(png|jpg|jpeg|gif|webp|bmp)`；其他文件名或文件不存在统一返回 `404` + `OSS-002` JSON 信封（不会暴露 `temp/` 下其他文件）。
- 成功直接返回图片字节流（不是 JSON 信封），响应头包含 `Content-Type`、`Content-Length`、`Content-Disposition: inline`、`Cache-Control: no-cache, no-store, must-revalidate`、`X-Content-Type-Options: nosniff`。不支持 `Range`，头像按整图返回。

### 10.3 `data/oss.db` 的 `user_account` 表中的头像字段

```json
{
  "version": 1,
  "username": "lazy",
  "avatar": "http://localhost:4122/api/temp/preview/user_avatar.png",
  "...": "其余账号字段保持不变"
}
```

- 字段名：`avatar`（snake_case 下同名）；值为预览绝对地址，未设置时 `""`。
- 旧数据根中的 `data/oss.db` 的 `user_account` 表 没有 `avatar` 字段时按 `""` 读取，不报错；后续保存账号信息（登录、修改上下文等）会自动补上 `avatar`。
- 修改口令（第一次）、切换 Bucket / Project、续期等操作都会保留 `avatar`；第二次修改口令或 IPC `user.reset` 清空数据根后头像文件与 `avatar` 字段一并清空。

## 11. 错误码表

错误响应格式统一为：

```json
{"ok": false, "error": {"code": "OSS-xxx", "message": "可展示给用户的中文说明"}}
```

| 错误码 | HTTP | 默认含义 |
|---|---|---|
| `OSS-001` | 400 | 参数错误（含缺少必传查询参数、分页/排序非法、口令为空等） |
| `OSS-002` | 404 | 对象不存在（文件不存在等） |
| `OSS-003` | 409 | 对象已存在（创建用户时已有账号或数据非空） |
| `OSS-005` | 500 | 磁盘 IO 错误 |
| `OSS-006` | 400 | JSON 格式错误（请求体无法解析） |
| `OSS-008` | 500 | 配置错误 |
| `OSS-011` | 400 | JSON 数据版本不受支持 |
| `OSS-013` | 500 | 目录创建失败 |
| `OSS-016` | 400 | 该操作需要显式确认（`force=true`） |
| `OSS-018` | 401 | 未认证（缺少或无效的 `X-OSS-Token`） |
| `OSS-019` | 401 | 登录令牌已过期（需重新登录） |
| `OSS-020` | 401 | 账号或口令不正确 |
| `OSS-100` | 400 | 文件名为空 |
| `OSS-101` | 400 | 文件名包含非法字符 |
| `OSS-102` | 400 | 文件名包含路径分隔符 |
| `OSS-103` | 400 | 文件名是 Windows 保留设备名 |
| `OSS-104` | 400 | 文件名过长（> 255 字节） |
| `OSS-105` | 409 | 文件名重复（内容不同），请修改文件名 |
| `OSS-106` | 400 | 文件名与文件标识同形（`oss-file-YYYYMMDD-N` 等） |
| `OSS-200` | 404 | Bucket 不存在 |
| `OSS-201` | 409 | Bucket 已存在 |
| `OSS-202` | 400 | Bucket 名称非法 |
| `OSS-204` | 404 | Project 不存在 |
| `OSS-205` | 400 | Project 名称非法 |
| `OSS-206` | 409 | Project 已存在 |
| `OSS-300` | 400 | 上传来源 URL 无效 / 协议不支持 |
| `OSS-301` | 502 | 下载上传来源失败 |
| `OSS-302` | 504 | 下载上传来源超时 |
| `OSS-303` | 413 | 超过上传上限 |
| `OSS-304` | 409 | 文件已存在（内容相同） |
| `OSS-305` | 400 | 未设置当前 Bucket |
| `OSS-306` | 400 | 未设置当前 Project |
| `OSS-400` | 404 | 回收站条目不存在（或已物理删除） |
| `OSS-401` | 409 | 恢复目标已存在（不覆盖、不改名） |
| `OSS-402` | 409 | 原 Bucket 或 Project 已不存在，无法恢复 |
| `OSS-500` | 404 | 分享链接不存在或已失效 |
| `OSS-501` | 410 | 分享链接已过期 |
| `OSS-502` | 410 | 分享下载次数已用完 |
| `OSS-600` | 404 | 上传会话不存在 |
| `OSS-601` | 410 | 上传会话已过期 |
| `OSS-602` | 400 | 分片无效或大小不匹配 |
| `OSS-603` | 400 | 分片不完整 |
| `OSS-604` | 429 | 同时进行的上传会话过多 |
| `OSS-605` | 400 | 文件 MD5 校验失败 |
| `OSS-701` | 415 | 该文件类型不支持预览 |
| `OSS-800` | 500 | 服务内部错误 |

> 未匹配到路由的请求返回 `404` + `OSS-002`（`接口不存在：<path>`）。`message` 文案可能随版本微调，前端判断逻辑请以 `code` 为准。

## 12. 前端请求封装示例

```js
const API_BASE = import.meta.env.VITE_API_BASE || ''; // 开发期走 Vite 代理可留空 ''；直连填 http://localhost:4122

export class ApiError extends Error {
  constructor(error, httpStatus) {
    super(error.message);
    this.code = error.code;
    this.httpStatus = httpStatus;
  }
}

export async function request(path, { method = 'GET', body, headers = {}, raw = false } = {}) {
  const token = localStorage.getItem('oss_token');
  const init = { method, headers: { ...headers } };
  if (token) init.headers['X-OSS-Token'] = token;

  if (body instanceof FormData) {
    init.body = body; // 不要手动设置 Content-Type
  } else if (body !== undefined) {
    init.headers['Content-Type'] = 'application/json';
    init.body = JSON.stringify(body);
  }

  const res = await fetch(API_BASE + path, init);

  // 文件流接口（preview/download）
  if (raw && res.ok) return res;

  let payload;
  try {
    payload = await res.json();
  } catch {
    throw new ApiError({ code: 'CLIENT_PARSE', message: `响应解析失败（HTTP ${res.status}）` }, res.status);
  }
  if (!payload.ok) {
    if (payload.error?.code === 'OSS-018' || payload.error?.code === 'OSS-019') {
      localStorage.removeItem('oss_token');
      // 跳转登录页，或重新登录
    }
    throw new ApiError(payload.error, res.status);
  }
  return payload.data;
}
```

业务调用：

```js
const login = await request('/api/user/login', {
  method: 'POST',
  body: { username: 'lazy', password: '123456' },
});
localStorage.setItem('oss_token', login.token);

const page = await request('/api/file/list?page=1&size=20&sort=name');
console.log(page.total, page.records);

const form = new FormData();
form.append('file', file);
const uploaded = await request('/api/file/upload', { method: 'POST', body: form });
```

## 13. 前端接入注意事项

### 13.1 CORS 与开发代理

服务端**没有返回任何 `Access-Control-Allow-*` 头**，也不处理 `OPTIONS` 预检。前端与 API 不同源时必须通过代理转发，否则带 `X-OSS-Token` 的请求会被浏览器拦截。

Vite 示例（`vite.config.js`）：

```js
export default defineConfig({
  server: {
    proxy: {
      '/api': {
        target: 'http://localhost:4122',
        changeOrigin: true,
      },
    },
  },
});
```

开发时 `request()` 的 `API_BASE` 留空即可；生产环境由 Nginx 等同源网关把 `/api` 转发到 oss-manager（`proxy_pass` + 保留 `X-OSS-Token` 请求头）。

### 13.2 Token 管理

- 存 `localStorage` / `sessionStorage`，每次请求带 `X-OSS-Token`；不要放 URL 查询参数或日志里。
- 收到 `OSS-018` / `OSS-019` 时清掉本地 token 并回登录页；`OSS-020` 是凭证错误，不要误当成掉线。
- 登录接口返回的 token 可能与本地旧 token 相同（复用）；调用 `/api/user/token/renew` 后旧 token 立刻失效，必须替换为新 token。
- 单账号模型：另一个浏览器/标签页登录不会使当前 token 失效（只要未过期），但改密第二次会清空一切数据。

### 13.3 预览、下载与 token 冲突

`preview_url` / `download_url` 也要 `X-OSS-Token`，所以下面这些写法**会 401**：

```html
<!-- 错误：<img> cannot send X-OSS-Token -->
<img src="http://localhost:4122/api/file/preview/a.png" />
<video src="http://localhost:4122/api/file/preview/movie.mp4" controls></video>
<a href="http://localhost:4122/api/file/download/a.png">下载</a>
```

正确做法：

```js
// 图片 / 小文件预览
async function previewBlobUrl(fileId) {
  const res = await fetch(
    `${API_BASE}/api/file/preview/${encodeURIComponent(fileId)}`,
    { headers: { 'X-OSS-Token': localStorage.getItem('oss_token') } }
  );
  if (!res.ok) throw new Error('预览失败：' + res.status);
  const blob = await res.blob();
  return URL.createObjectURL(blob);
}

// 下载：fetch -> blob -> a[download]
async function downloadFile(fileId, fileName) {
  const res = await fetch(
    `${API_BASE}/api/file/download/${encodeURIComponent(fileId)}`,
    { headers: { 'X-OSS-Token': localStorage.getItem('oss_token') } }
  );
  if (!res.ok) throw new Error('下载失败：' + res.status);
  const blob = await res.blob();
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
```

- 记得用完 `URL.revokeObjectURL` 释放内存；大视频不建议整文件 blob，可在支持的环境用 `fetch` 带 `Range` + `X-OSS-Token` 分片读取，或让网关在转发时注入 token 后直接把 URL 交给 `<video>`。
- 分享链接 `share_url` 是公开的，可以直接 `<a href={share.share_url}>` 或 `window.open`，不受 token 限制。
- **头像预览也是公开的**：`user.avatar`（即 `/api/temp/preview/user_avatar.<ext>`）可直接作为 `<img src>` 使用，无需 fetch + blob；上传仍需要 `X-OSS-Token`。重新上传后若浏览器仍显示旧图，可拼接 `?v=<时间戳>` 刷新缓存。
- 返回的 `preview_url` / `download_url` 是绝对地址（带服务端配置的 host + 实际端口）；带请求上下文时还会附带 `?bucket=...&project=...`，建议原样使用或改用相对路径 `/api/file/preview/${encodeURIComponent(file.file_id)}?bucket=...&project=...`（需要 token，见 13.3）。

### 13.4 其他易踩点

- **删除接口的 `time`**：桶 / 项目 / 分享 / 回收站永久删除 / 清空回收站 / 大文件 abort 都要求查询参数 `time`，漏传是 `400 OSS-001 缺少请求参数：time`；普通文件删除和批量删除不需要。
- **`name` / `project` 是查询参数**：`/api/file/upload?project=images&name=xxx`，不是 multipart 字段；`name` 不传时用上传文件原本的文件名，`project` 不传时使用请求上下文 Project 或全局当前 Project。`bucket` 查询参数不予支持（传了也会被忽略）；如需指定目标桶，使用请求头 `X-OSS-Bucket` / `X-OSS-Project`（见 1.7）。
- **上传判重**：同 Project 内内容相同返回 `OSS-304`（哪怕文件名不同）；同名不同内容返回 `OSS-105`。前端应给出“已存在相同文件”或“请修改文件名”的提示，而不是盲目自动重试。
- **大文件是两条独立列表**：`/api/file/list` 只有普通文件，大文件用 `/api/big-file/list`；但 `/api/file/info|preview|download|delete` 对两者都可用，`share/add` 和回收站也统一处理。
- **删除默认进回收站**：`DELETE /api/file/delete/...` 不是永久删除；永久删除只能通过回收站的 `trash/delete` / `trash/empty`（均需 `force=true`）。
- **恢复冲突**：桶/项目恢复可以合并覆盖，文件恢复遇到同名目标返回 `OSS-401`（不覆盖、不改名），前端需提示用户先处理同名文件。
- **修改口令的第二次确认**：第二次改密会删除账号和全部数据，必须做强确认弹窗。
- **请求体 JSON 字段**：全部 snake_case；注意区分 `file_id` / `file_name`、`expire_days` / `max_downloads`、`old_password` / `new_password`、`token_ttl_seconds`、`max_upload_size`、`chunk_size`、`upload_id`。
- **改配置选接口**：`PUT /api/config` 是 `data/oss.db` 的 `config` 表 的通用部分更新（大小字段支持 `"10MB"` 或整数字节，校验失败整次不生效）；`PUT /api/config/server` 修改 `data/oss.db 的 server_config 表`（需重启生效，响应里看 `restart_required`）。只读字段 `version`、`current_user` 不能通过配置接口修改。
- **状态展示**：`GET /api/system/status` 返回数据根、目录与 `data/oss.db` 状态，适合做“系统自检”页；`consistency` 适合诊断页，不要在主列表轮询。
- **host/port 变更后**：新生成的文件 / 分享链接自动使用新前缀；旧链接只有旧地址仍可达时才能访问。系统内持久化的旧链接（当前为头像 `avatar`）可在系统状态页的“链接一致性”中检查，输入当前账号口令后批量修正为当前前缀；已发给别人的旧地址无法由服务端改写。
- **头像上传**：请求字段是 `file`；只认真实图片内容，不认文件名后缀；上传成功会删除 `temp/` 旧头像并更新 `data/oss.db` 的 `user_account` 表 `avatar`，前端拿到响应后应刷新 `user.avatar`（或直接使用响应里的 `avatar`）。头像上传需要 token，预览不需要。

## 14. 相关文档

- Java SDK 接入：[oss-java.md](oss-java.md)
- Spring Boot 自动配置：[oss-springboot.md](oss-springboot.md)
- 项目说明与部署：[../README.md](../README.md)
