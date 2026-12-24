# oss-manager‑2.0.0.jar CentOS7 部署总结（备份文档）

>
> 虚拟机IP：`172.20.10.10`
> 数据根目录：`/home/lazy/oss-manager`
> 服务端口：`4122`
> ⚠️全程禁止使用相对路径 `--oss.root=.`，一律使用绝对路径 `--oss.root=/home/lazy/oss-manager`

## 一、本次踩过的问题汇总

1. **使用 `--oss.root=.` 相对路径**：Springboot IO路径解析异常，日志打印创建目录，磁盘实际不生成文件夹。✅解决：全部使用绝对路径。
2. **SELinux安全机制拦截**：静默阻止目录创建，程序无报错。✅解决：永久设置为`permissive`宽容模式。
3. **/opt目录sudo创建的文件夹属主为root**，普通lazy用户无写权限，报日志文件找不到。✅解决：数据放在/home/lazy下，确认属主为lazy:lazy。
4. **修改监听配置后服务不生效**：`data/oss.db` 的 `server_config` 表只在启动前读取，通过接口或 sqlite 修改后**必须重启服务**。
5. **nohup重定向输出问题**：`> app.out 2>&1`日志输出到app.out，不是默认nohup.out。
6. **IPC命名管道警告**：IPC仅Windows可用，Linux出现警告属于正常，不影响HTTP接口。

## 二、关键操作命令备份

### 1. SELinux永久设置宽容模式（重启依旧生效）

```
sudo sed -i 's/^SELINUX=enforcing/SELINUX=permissive/' /etc/selinux/config
# 临时立即生效（本次会话，重启失效）
sudo setenforce 0
# 查询状态
getenforce
```

### 2. 目录权限校验

```
ls -la /home/lazy/oss-manager
# 修复归属权限
sudo chown -R lazy:lazy /home/lazy/oss-manager
chmod 755 /home/lazy/oss-manager
```

### 3. 监听配置（首次初始化会自动写入本机局域网 IP）

v2 起监听配置保存在 `data/oss.db` 的 `server_config` 表（不再有 `config/server.json`）：

- **首次启动（全新数据根）** 会自动探测本机默认路由出口网卡的 IPv4（如 `172.20.10.10`；探测不到回退 `localhost`），首次启动即按该地址监听，并写入 `server_config.host`；
- 启动后查看/确认：

```
sqlite3 data/oss.db "SELECT enabled,host,port FROM server_config;" 2>/dev/null || \
  python3 -c "import sqlite3;print(sqlite3.connect('data/oss.db').execute('SELECT enabled,host,port FROM server_config').fetchone())"
```

- 如果探测结果不是你想要对外访问的 IP（多网卡/多网段/离线初始化），再手动修改（二选一后重启生效）：

```
# 方式一：启动后通过该 IP 的 HTTP 接口修改（把下面的 172.20.10.10 换成当前 server_config.host）
TOKEN=$(curl -s -X POST http://172.20.10.10:4122/api/user/login \
  -H "Content-Type: application/json" \
  -d '{"username":"你的账号","password":"你的密码"}' \
  | python3 -c "import sys,json;print(json.load(sys.stdin)['data']['token'])")
curl -s -X PUT http://172.20.10.10:4122/api/config/server \
  -H "X-OSS-Token: $TOKEN" -H "Content-Type: application/json" \
  -d '{"enabled":true,"host":"172.20.10.10","port":4122}'

# 方式二：本机有 sqlite3 时直接改数据库（node/其它工具亦可）
# sqlite3 data/oss.db "UPDATE server_config SET host='172.20.10.10', port=4122 WHERE id=1;"

# 修改后重启服务生效
```

> `host` 同时用于监听地址与下载/预览/分享链接拼接（`http://<host>:<port>`）。  
> 首次自动写入的是具体网卡 IP，所以服务只绑定该 IP：**本机 `localhost:4122` 无法访问**，请用该 IP 访问；机器 IP 变化后需要同步修改 `server_config.host` 并重启，否则启动会绑定失败。  
> 若写 `0.0.0.0` 监听所有网卡，生成的链接也会是 `http://0.0.0.0:4122`，浏览器无法直接访问；写 `localhost` 则只允许本机回环访问。已有 `server_config` 记录不会被自动覆盖。  
> 数据与配置统一存放在 `data/oss.db`（SQLite）；旧版 `config/*.json`、`data/*.json` 不再读取、不自动迁移，升级 v2 请清空旧数据根重新初始化。

### 4. 防火墙放行4122端口

```
sudo firewall-cmd --add-port=4122/tcp --permanent
sudo firewall-cmd --reload
# 查看放行端口
sudo firewall-cmd --list-ports
```

### 5. 前台测试启动（用于排错，不要生产常驻）

```
cd /home/lazy/oss-manager
java -jar oss-manager-2.0.0.jar --oss.root=/home/lazy/oss-manager
```

### 6. nohup后台临时运行（不推荐，重启虚拟机丢失，仅测试用）

```
cd /home/lazy/oss-manager
nohup java -jar oss-manager-2.0.0.jar --oss.root=/home/lazy/oss-manager > app.out 2>&1 &
# 查看进程
ps -ef | grep oss-manager
# 查看日志
tail -f app.out
# 停止进程（替换PID）
kill -15 <PID>
```

## 三、Systemd开机自启脚本（生产使用）

>
> 部署前先停止nohup旧进程 `kill -15 <PID>`

```
sudo tee /etc/systemd/system/oss-manager.service <<'EOF'
[Unit]
Description=oss-manager file service
After=network.target

[Service]
User=lazy
Group=lazy
WorkingDirectory=/home/lazy/oss-manager
ExecStart=/usr/bin/java -jar oss-manager-2.0.0.jar --oss.root=/home/lazy/oss-manager
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
EOF
```

#### systemd管理命令集

```
# 重载配置
sudo systemctl daemon-reload
# 设置开机自启
sudo systemctl enable oss-manager
# 启动服务
sudo systemctl start oss-manager
# 查看状态
sudo systemctl status oss-manager
# 重启服务（修改监听配置后必须执行）
sudo systemctl restart oss-manager
# 停止服务
sudo systemctl stop oss-manager
# 取消开机自启
sudo systemctl disable oss-manager
# 实时查看服务日志
journalctl -u oss-manager -f
```

## 四、Windows侧PowerShell接口示例

### 1. 创建账号（只允许创建1个账号）

```
Invoke-RestMethod -Method Post http://172.20.10.10:4122/api/user/create `
-ContentType 'application/json' -Body '{"username":"lazy","password":"123456"}'
```

### 2. 登录获取Token

```
$login = Invoke-RestMethod -Method Post http://172.20.10.10:4122/api/user/login `
-ContentType 'application/json' -Body '{"username":"lazy","password":"123456"}'
$headers = @{ 'X-OSS-Token' = $login.data.token }
Invoke-RestMethod http://172.20.10.10:4122/api/system/status -Headers $headers
```

### 3. 存活探测（浏览器直接访问）

```
http://172.20.10.10:4122/api/system/ping
```

## 五、目录说明

```
/home/lazy/oss-manager
├── oss-manager‑2.0.0.jar    # 程序包
├── data/                    # SQLite：oss.db（config/server_config/user_account/files/big_files/share_records/trash_records/big_file_sessions）
├── repository/              # 真实文件存储
├── log/                     # 日志
├── temp/                    # 分片上传临时目录
└── trash/                   # 回收站物理文件
```

## 六、故障排查速查清单

1. 访问不通：`ss -tlnp | grep 4122`，确认监听地址（`server_config.host`）；检查防火墙与 `config/server` 配置。
2. 修改配置不生效：`sudo systemctl restart oss-manager`。
3. 启动失败：`journalctl -u oss-manager -f`看报错日志。
4. 目录无法创建：确认SELinux状态`getenforce`，确认文件夹属主`lazy:lazy`。
5. IPC警告：忽略，Linux不需要命名管道。