# oss‑1.0.0.jar CentOS7 部署总结（备份文档）

>
> 虚拟机IP：`172.20.10.10`
> 数据根目录：`/home/lazy/oss-manager`
> 服务端口：`4122`
> ⚠️全程禁止使用相对路径 `--oss.root=.`，一律使用绝对路径 `--oss.root=/home/lazy/oss-manager`

## 一、本次踩过的问题汇总

1. **使用 `--oss.root=.` 相对路径**：Springboot IO路径解析异常，日志打印创建目录，磁盘实际不生成文件夹。✅解决：全部使用绝对路径。
2. **SELinux安全机制拦截**：静默阻止目录创建，程序无报错。✅解决：永久设置为`permissive`宽容模式。
3. **/opt目录sudo创建的文件夹属主为root**，普通lazy用户无写权限，报日志文件找不到。✅解决：数据放在/home/lazy下，确认属主为lazy:lazy。
4. **修改config/server.json后服务不生效**：配置文件仅启动时读取，修改后**必须重启服务**。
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

### 3. 修改监听配置（允许外部访问，host=0.0.0.0）

```
cd /home/lazy/oss-manager
cat > config/server.json <<'EOF'
{
  "version": 1,
  "enabled": true,
  "host": "0.0.0.0",
  "port": 4122,
  "ip_address": "172.20.10.10",
  "base_url": "http://172.20.10.10:4122"
}
EOF
# 校验配置文件
cat config/server.json
```

> `host=0.0.0.0` 只负责监听所有网卡；对外下载/预览/分享链接使用 `ip_address` 拼成 `http://<ip_address>:<port>`（如 `172.20.10.10` → `http://172.20.10.10:4122`）。  
> `base_url` 是自动生成的字段（等于 `http://<ip_address>:<port>`，`ip_address` 为空时用 `host`），启动或修改配置后服务会自动重算写回；手工填写可留空或与实际一致，重启后会被自动同步。修改后必须重启服务生效。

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
java -jar oss-manager-1.0.0.jar --oss.root=/home/lazy/oss-manager
```

### 6. nohup后台临时运行（不推荐，重启虚拟机丢失，仅测试用）

```
cd /home/lazy/oss-manager
nohup java -jar oss-manager-1.0.0.jar --oss.root=/home/lazy/oss-manager > app.out 2>&1 &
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
ExecStart=/usr/bin/java -jar oss-manager-1.0.0.jar --oss.root=/home/lazy/oss-manager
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
# 重启服务（修改server.json后必须执行）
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
├── oss-manager‑1.0.0.jar    # 程序包
├── config/                  # 配置文件夹 server.json config.json
├── data/                    # 业务元数据json
├── repository/              # 真实文件存储
├── log/                     # 日志
├── temp/                    # 分片上传临时目录
└── trash/                   # 回收站物理文件
```

## 六、故障排查速查清单

1. 访问不通：`ss -tlnp | grep 4122`，确认0.0.0.0:4122监听；检查防火墙。
2. 修改配置不生效：`sudo systemctl restart oss-manager`。
3. 启动失败：`journalctl -u oss-manager -f`看报错日志。
4. 目录无法创建：确认SELinux状态`getenforce`，确认文件夹属主`lazy:lazy`。
5. IPC警告：忽略，Linux不需要命名管道。