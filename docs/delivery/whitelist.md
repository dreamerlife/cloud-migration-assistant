# 命令白名单（D-11、PRD 3.2.3）

节点执行任何命令前按操作系统与权限精确比对白名单；不在白名单或包含 shell 元字符的命令一律拒绝，并记录审计（`result = denied`）。白名单随节点版本发布，T2-03 / T2-05 按采集项补充命令时同步更新本文档。

## 匹配规则

- **整条命令精确比对**：命令按空白拆分为 argv（支持成对单/双引号，引号内按字面量），必须与白名单条目的 argv 完全一致（参数个数与取值都相同）；禁止前缀匹配、额外参数与任意 shell（`sh -c`、`bash -c`、`powershell -Command` 等均不在白名单）。
- **禁止元字符**：命令中出现 `;`、`|`、`&`、`$`、反引号、`>`、`<`、换行或回车一律拒绝（引号内同样拒绝）。
- **按操作系统匹配**：`linux` 只匹配 Linux 清单；`windows` 只匹配 Windows 清单；未知系统全部拒绝。
- **sudo 仅 PRD 3.2.3 四条**：仅 Linux 允许 `useSudo=true`，且只匹配 sudo 清单；sudo 清单之外的命令即使普通白名单允许也拒绝。
- **通配仅限三处**：`cat /proc/*/cmdline` 的 `*` 只匹配纯数字 PID（`/proc/1234/cmdline`）；Windows 注册表 `...\Uninstall\*` 的 `*` 匹配非空子键名；`openssl x509 -in /* -noout ...` 的 `/*` 只匹配以 `/` 开头的证书文件路径（含 `..` 的路径一律拒绝）。其余条目全部字面量比对。

## Linux（非 sudo）

| 命令 | 用途 |
|---|---|
| `cat /proc/meminfo` | 内存 |
| `cat /proc/stat` | CPU 时间 |
| `cat /proc/cpuinfo` | CPU 信息 |
| `cat /proc/diskstats` | 磁盘 IO |
| `cat /proc/net/dev` | 网卡流量 |
| `cat /etc/os-release` | 系统版本 |
| `uname -a` | 内核与架构 |
| `hostname` | 主机名 |
| `whoami` | 当前登录用户（计划任务归属） |
| `df -PT` | 文件系统与容量 |
| `lsblk -J -b` | 磁盘设备（优先 JSON） |
| `lsblk -b -o NAME,TYPE,SIZE,MODEL,ROTA,MOUNTPOINT` | 磁盘设备文本回退（老系统无 `-J`） |
| `ip -j addr` | 网卡与 IP（优先 JSON） |
| `ip addr` | 网卡与 IP 文本回退 |
| `ip -j route` | 路由与网关（优先 JSON） |
| `ip route` | 路由与网关文本回退 |
| `cat /etc/resolv.conf` | DNS |
| `ss -tunap` | 端口与连接（含进程映射） |
| `ss -tuln` | 监听端口（`ss -tunap` 不可用时回退） |
| `ps -eo pid,user,comm,args` | 进程与启动参数 |
| `systemctl list-units --type=service --no-pager` | 系统服务 |
| `systemctl list-unit-files --type=service --no-pager` | 开机自启项 |
| `crontab -l` | 计划任务 |
| `cat /etc/crontab` | 系统计划任务 |
| `mount` | 网络挂载点（NFS / SMB / CIFS） |
| `timedatectl` | 时区与时间 |
| `chronyc sources` | NTP |
| `cat /etc/chrony.conf` | NTP 配置回退 |
| `cat /etc/ntp.conf` | NTP 配置回退 |
| `rpm -qa` | RPM 软件包 |
| `dpkg -l` | DEB 软件包 |
| `nginx -T` | Nginx 配置（vhost、监听、证书路径，T2-03） |
| `httpd -S` | Apache 配置（vhost、监听、证书路径，T2-03） |
| `openssl x509 -in /* -noout -subject -enddate -ext subjectAltName` | 读取证书主题、到期时间与 SAN（T2-03） |
| `openssl x509 -in /* -noout -subject -enddate` | 老系统 openssl 不支持 `-ext` 时回退（T2-03） |

## Linux sudo（PRD 3.2.3，仅此四条）

| 命令 | 用途 |
|---|---|
| `ss -tunap` | 读取连接对应的进程 |
| `netstat -tunap` | 同上（未安装 ss 的系统） |
| `lsof -i -n -P` | 同上（补充） |
| `cat /proc/*/cmdline` | 读取其他用户进程的启动参数 |

## Windows（PowerShell，只读）

| 命令 | 用途 |
|---|---|
| `Get-CimInstance Win32_OperatingSystem` | 系统信息 |
| `Get-CimInstance Win32_Processor` | CPU |
| `Get-Counter '\Processor(_Total)\% Processor Time'` | CPU 使用率 |
| `Get-Volume` | 卷与容量 |
| `Get-NetIPAddress` | 网卡与 IP |
| `Get-NetTCPConnection` | 端口与连接 |
| `Get-Process` | 进程 |
| `Get-Service` | 服务 |
| `Get-ScheduledTask` | 计划任务 |
| `Get-ItemProperty HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*` | 已安装软件 |

## 审计

每条命令（含被拒绝的命令）生成 `AuditEntry(host, command, operator, ts, result)`，经 `AuditBatch` 上报控制台写入审计日志（动作 `COLLECT_COMMAND`）：

| `result` | 含义 |
|---|---|
| `ok` | 命令在白名单内且执行成功（退出码 0） |
| `denied` | 不在白名单或包含被禁止的元字符，未执行 |
| `error` | 命令执行失败（传输错误或非 0 退出码） |
| `timeout` | 单主机 30 秒超时或任务取消导致命令中断 |
