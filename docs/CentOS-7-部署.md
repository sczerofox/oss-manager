# oss‑manager‑3.1.0 CentOS7(Vagrant)部署命令汇总
> 虚拟机桥接IP：`192.168.31.100`
> 程序目录：`/home/lazy/oss-manager`
> 端口：`4122`
> 发布包（oss-manager-3.1.0.zip）内容：`oss-manager-3.1.0.jar`、`oss-manager-cli.exe`、`oss-repair.sh`（放同一目录）
> ⚠️jar文件名使用普通英文短横，禁止复制文档里的长破折号；修改sqlite配置后**必须重启服务**

## 1. 前置准备（SELinux宽容模式，防止目录无法创建）
```bash
#永久修改配置文件
sudo sed -i 's/^SELINUX=enforcing/SELINUX=permissive/' /etc/selinux/config
#立即生效
sudo setenforce 0
#查看状态
getenforce
```

## 2. 目录权限修复
```bash
cd /home/lazy/oss-manager
sudo chown -R lazy:lazy /home/lazy/oss-manager
chmod 755 /home/lazy/oss-manager
ls -l
```

## 3. 前台测试启动（必须先测试，确认能正常跑）
```bash
cd /home/lazy/oss-manager
java -jar oss-manager-3.1.0.jar --oss.root=/home/lazy/oss-manager
# Ctrl+C 终止前台程序
```

## 4. 写入systemd开机自启服务单元
```bash
sudo tee /etc/systemd/system/oss-manager.service <<'EOF'
[Unit]
Description=oss-manager file service
After=network.target

[Service]
User=lazy
Group=lazy
WorkingDirectory=/home/lazy/oss-manager
ExecStart=/usr/bin/java -jar oss-manager-3.1.0.jar --oss.root=/home/lazy/oss-manager
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
EOF
```

## 5. systemd加载、开机自启、启动服务
```bash
sudo systemctl daemon-reload
sudo systemctl enable oss-manager
sudo systemctl start oss-manager
sudo systemctl status oss-manager
```

## 6. 防火墙放行4122端口
```bash
sudo firewall-cmd --add-port=4122/tcp --permanent
sudo firewall-cmd --reload
sudo firewall-cmd --list-ports
```

## 7. 修改SQLite数据库监听IP（关键，修复自动探测为NAT内网10.0.2.15问题）
```bash
cd /home/lazy/oss-manager
#查看当前配置
sqlite3 data/oss.db "SELECT enabled,host,port FROM server_config;"
#更新为桥接局域网IP
sqlite3 data/oss.db "UPDATE server_config SET host='192.168.31.100',port=4122 WHERE id=1;"
#确认修改
sqlite3 data/oss.db "SELECT enabled,host,port FROM server_config;"
#修改配置后重启服务生效
sudo systemctl restart oss-manager
```
也可以使用交互式运维修复脚本（与 jar 同目录，默认读 `/home/lazy/oss-manager/data/oss.db`，自动停/启 `oss-manager` 服务）：
```bash
cd /home/lazy/oss-manager
sudo bash oss-repair.sh    # 菜单 1 修复 → 1 修改监听地址 host
```

## 8. 查看端口监听，确认绑定IP
```bash
ss -tlnp | grep 4122
```

## 9. 创建管理员账号（仅执行一次）
```bash
curl -X POST http://192.168.31.100:4122/api/user/create \
-H "Content-Type:application/json" \
-d '{"username":"lazy","password":"123456"}'
```

## 10. 测试存活接口
浏览器访问：
```
http://192.168.31.100:4122/api/system/ping
```

# 日常维护命令集
```bash
#实时跟踪服务日志
journalctl -u oss-manager -f

#重启服务（修改数据库监听配置后必执行）
sudo systemctl restart oss-manager

#停止服务
sudo systemctl stop oss-manager

#取消开机自启
sudo systemctl disable oss-manager

#查询数据库监听配置
sqlite3 /home/lazy/oss-manager/data/oss.db "SELECT enabled,host,port FROM server_config;"

#交互式运维修复（修改监听地址 / 备份恢复 / 查看配置）
sudo bash /home/lazy/oss-manager/oss-repair.sh
```

# 排错关键点
1. 不要使用相对路径 `--oss.root=.`，强制绝对路径
2. host不要设置为`0.0.0.0`，会造成分享链接异常
3. IPC命名管道警告直接忽略，Linux不影响HTTP接口
4. ip a查看网卡：eth0=NAT(10.0.2.15)，eth1=桥接WiFi`192.168.31.100`