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
| `cat /etc/redhat-release` | 老系统（CentOS 6 / RHEL 6）系统版本回退（T3-02） |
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

`cat /proc/stat`、`cat /proc/meminfo`、`cat /proc/diskstats`、`cat /proc/net/dev`、`df -PT` 同时用于无代理 SSH 60 秒性能采样（A-01）：每轮仅执行这 5 条只读命令，逐条经白名单精确校验并生成审计条目（`AuditEntry.sampling_id` 关联采样作业），不新增写操作或 shell 命令。

## Agent 安装动作（T3-02）

Agent 批量安装（`CollectTask.method = agent`）除上述只读探测命令（`uname -a`、`cat /etc/os-release`、`cat /etc/redhat-release`，Windows 为 `Win32_OperatingSystem` 查询）外，还需在目标主机执行受控动作（Linux 经 SSH；Windows 经 WinRM PowerShell，B-06）：

| 动作 | 命令模板 | 说明 |
|---|---|---|
| 安装 Agent（Linux） | `curl -fsSL '<console>/api/v1/public/agents/install.sh' \| bash -s -- --token '<token>' --server '<host:8443>' --console '<console>' [--host-ip '<ip>'] [--insecure]` | 仅由节点安装器按固定模板构造；`console` 必须为 `http(s)://` 地址，`server` 仅允许 `[A-Za-z0-9.:_-]`，`token` 仅允许 `[A-Za-z0-9._-]{16,128}`（防命令注入），目标为 IP 时追加 `--host-ip`；安装令牌来自 `CollectTask.install_token`（仅内存），不落节点磁盘/日志 |
| 能力探测（Linux） | `/usr/local/bin/cma-agent --capabilities` | 解析内核/BTF/权限与回退原因，结果经 `AgentInstallBatch` 上报 |
| 安装 Agent（Windows） | 以 TLS 1.2 从 `https://<console>/api/v1/public/agents/install.ps1` 下载，禁止重定向。核对响应头 `X-Content-SHA256` 后，按 `-Token ([Console]::ReadLine()) -Server '<host:8443>' -Console '<console>' [-HostIP '<ip>']` 调用 | 固定模板，主机、令牌与地址受限。令牌经 WinRM 标准输入传递，不进入进程命令行。拒绝 HTTP 和证书校验绕过。 |
| 能力探测（Windows） | `& 'C:\Program Files\CmaAgent\cma-agent.exe' --capabilities` | 解析能力与回退原因（Windows 固定 `mode=poll`、`fallback_reason=windows_no_ebpf`），结果经 `AgentInstallBatch` 上报 |

- 上述动作由节点安装器按固定模板构造（服务端参数正则校验，不接受用户输入的任意命令或 shell 参数拼接），属于统一只读白名单之外的受控安装动作例外，不经 `whitelist.Check` 匹配；每条命令执行后生成一条 `AuditEntry`（命令中令牌以 `***` 脱敏，`result = ok|error`）随 `AuditBatch` 上报。
- 安装脚本在目标主机内完成二进制下载、SHA-256 校验；Linux 写入 systemd 服务单元并启动，Windows 先设置并验证专属目录 ACL，校验 CA，执行能力预检，再停止旧服务、更新文件与注册服务。首次上报确认失败时回滚。只读采集阶段不修改客户审计策略，读取已有安全事件 5156 仅使用 Windows Event Log API。

## Linux sudo（PRD 3.2.3，仅此四条）

| 命令 | 用途 |
|---|---|
| `ss -tunap` | 读取连接对应的进程 |
| `netstat -tunap` | 同上（未安装 ss 的系统） |
| `lsof -i -n -P` | 同上（补充） |
| `cat /proc/*/cmdline` | 读取其他用户进程的启动参数 |

控制台受权下载接口：`GET /api/v1/projects/{projectId}/hosts/sudoers`（权限 `VIEW`，返回 `cma-readonly.sudoers`，仅含上述 4 条命令，不含 shell 与写操作）。

## Windows（PowerShell，只读，精确整条匹配）

本机 Agent 批量采集在执行前逐条检查同一白名单。系统版本、产品名、主机名、可见物理内存和逻辑处理器数优先用只读 Win32 接口与 CurrentVersion 的 ProductName 读取。进程通过 Toolhelp 快照及只读进程句柄查询，TCP/UDP 端点通过 IPv4/IPv6 的 GetExtendedTcpTable、GetExtendedUdpTable 查询。原生读取失败的项目交给表中的同一条白名单命令。WinRM 仍按表中命令执行。

Windows 命令按整条只读 PowerShell 精确匹配（允许管道与 `$` 变量语法，但任何未列入清单的脚本、写操作或前缀/后缀扩展一律拒绝）。采集器实际执行的命令（T2-05）与保留的只读命令：

| 命令 | 用途 |
|---|---|
| `Get-CimInstance Win32_OperatingSystem \| Select-Object Caption,Version,BuildNumber,OSArchitecture,CSName \| ConvertTo-Json -Compress` | 系统信息 |
| `Get-CimInstance Win32_ComputerSystem \| Select-Object Name,TotalPhysicalMemory,NumberOfLogicalProcessors \| ConvertTo-Json -Compress` | 主机名、内存、逻辑 CPU |
| `Get-CimInstance Win32_Processor \| Select-Object Name,NumberOfCores,NumberOfLogicalProcessors \| ConvertTo-Json -Compress` | CPU |
| `Get-TimeZone \| Select-Object Id,DisplayName \| ConvertTo-Json -Compress` | 时区 |
| `Get-CimInstance Win32_TimeZone \| Select-Object Caption,StandardName \| ConvertTo-Json -Compress` | 时区回退（Windows Server 2012 R2 无 `Get-TimeZone`） |
| `Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Services\W32Time\Parameters' \| Select-Object NtpServer,Type \| ConvertTo-Json -Compress` | NTP 服务器 |
| `Get-Service w32time \| Select-Object Name,Status \| ConvertTo-Json -Compress` | 时间服务状态 |
| `Get-CimInstance Win32_DiskDrive \| Select-Object Index,Model,Size,MediaType \| ConvertTo-Json -Compress` | 磁盘设备 |
| `Get-CimInstance Win32_LogicalDisk -Filter "DriveType=3" \| Select-Object DeviceID,VolumeName,FileSystem,Size,FreeSpace \| ConvertTo-Json -Compress` | 卷与容量 |
| `Get-Volume \| Select-Object DriveLetter,FileSystemLabel,FileSystem,Size,SizeRemaining,DriveType \| ConvertTo-Json -Compress` | 卷回退 |
| `Get-NetIPAddress \| Select-Object InterfaceAlias,InterfaceIndex,IPAddress,AddressFamily,PrefixLength \| ConvertTo-Json -Compress` | 网卡与 IP |
| `Get-NetRoute -AddressFamily IPv4 \| Select-Object DestinationPrefix,NextHop,InterfaceIndex,RouteMetric \| ConvertTo-Json -Compress` | 路由与网关 |
| `Get-CimInstance Win32_NetworkAdapterConfiguration -Filter "IPEnabled=True" \| Select-Object Description,MACAddress,IPAddress,DefaultIPGateway,DNSServerSearchOrder \| ConvertTo-Json -Compress -Depth 4` | 网卡 MAC、DNS、网关 |
| `Get-NetTCPConnection \| Select-Object LocalAddress,LocalPort,RemoteAddress,RemotePort,State,OwningProcess \| ConvertTo-Json -Compress` | 监听端口与连接 |
| `Get-NetUDPEndpoint \| Select-Object LocalAddress,LocalPort,OwningProcess \| ConvertTo-Json -Compress` | UDP 监听端口 |
| `$owners=@{}; try { Get-Process -IncludeUserName -ErrorAction SilentlyContinue \| ForEach-Object { $owners[$_.Id]=$_.UserName } } catch { $owners=@{} }; Get-CimInstance Win32_Process \| Select-Object ProcessId,Name,CommandLine,@{Name='User';Expression={$owners[[int]$_.ProcessId]}} \| ConvertTo-Json -Compress` | 进程、所属用户与命令行（无权限标记缺失） |
| `Get-CimInstance Win32_Service \| Select-Object Name,DisplayName,State,StartMode,PathName \| ConvertTo-Json -Compress` | 系统服务与开机自启 |
| `Get-ScheduledTask \| Select-Object TaskName,TaskPath,State \| ConvertTo-Json -Compress` | 计划任务 |
| `Get-ItemProperty 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*' \| Select-Object DisplayName,DisplayVersion,Publisher,InstallDate \| Where-Object { $_.DisplayName } \| ConvertTo-Json -Compress` | 已安装软件（64 位注册表） |
| `Get-ItemProperty 'HKLM:\Software\Wow6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*' \| Select-Object DisplayName,DisplayVersion,Publisher,InstallDate \| Where-Object { $_.DisplayName } \| ConvertTo-Json -Compress` | 已安装软件（32 位注册表） |
| `Get-SmbMapping \| Select-Object LocalPath,RemotePath,Status \| ConvertTo-Json -Compress` | SMB 挂载 |
| `Import-Module WebAdministration; Get-ChildItem IIS:\SslBindings \| Select-Object Host,Port,Thumbprint,Store \| ConvertTo-Json -Compress` | IIS SSL 绑定 |
| `Import-Module WebAdministration; Get-Website \| Select-Object Name,State,PhysicalPath \| ConvertTo-Json -Compress` | IIS 站点 |
| `Get-ChildItem Cert:\LocalMachine\My \| Select-Object Subject,Thumbprint,NotAfter,DnsNameList \| ConvertTo-Json -Compress -Depth 4` | 本机证书（匹配 IIS 绑定域名与到期时间） |
| `Get-CimInstance Win32_OperatingSystem`、`Get-CimInstance Win32_Processor`、`Get-Counter '\Processor(_Total)\% Processor Time'`、`Get-Volume`、`Get-NetIPAddress`、`Get-NetTCPConnection`、`Get-Process`、`Get-Service`、`Get-ScheduledTask`、`Get-ItemProperty HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*` | 保留的只读基础命令 |

### Windows 性能采样命令（A-02）

无代理 WinRM 60 秒性能采样使用单次受控 PowerShell 调用返回全部原始计数（单行 JSON），已加入 `windowsCommands` 白名单并精确匹配：

```powershell
[pscustomobject]@{ cpu = @(Get-CimInstance Win32_PerfRawData_PerfOS_Processor -ErrorAction SilentlyContinue | Select-Object Name,PercentIdleTime,Timestamp_Sys100NS); mem = @(Get-CimInstance Win32_OperatingSystem -ErrorAction SilentlyContinue | Select-Object TotalVisibleMemorySize,FreePhysicalMemory); disk = @(Get-CimInstance Win32_PerfRawData_PerfDisk_PhysicalDisk -ErrorAction SilentlyContinue | Select-Object Name,DiskReadsPerSec,DiskWritesPerSec,DiskReadBytesPerSec,DiskWriteBytesPerSec); net = @(Get-CimInstance Win32_PerfRawData_Tcpip_NetworkInterface -ErrorAction SilentlyContinue | Select-Object Name,BytesReceivedPerSec,BytesSentPerSec); volumes = @(Get-CimInstance Win32_LogicalDisk -Filter "DriveType=3" -ErrorAction SilentlyContinue | Select-Object DeviceID,Size,FreeSpace) } | ConvertTo-Json -Compress -Depth 4
```

- 仅查询 `Win32_PerfRawData_PerfOS_Processor`、`Win32_OperatingSystem`、`Win32_PerfRawData_PerfDisk_PhysicalDisk`、`Win32_PerfRawData_Tcpip_NetworkInterface`、`Win32_LogicalDisk` 的英文类名/属性名数值字段，避免中文系统 PDH 计数器名称本地化；不写目标磁盘、不修改配置。
- 每轮仅执行这一条命令，经白名单精确校验并生成审计条目（`AuditEntry.sampling_id` 关联采样作业）；命令带额外参数、分号追加命令或换行均拒绝。

## 审计

每条命令（含被拒绝的命令）生成 `AuditEntry(host, command, operator, ts, result)`，经 `AuditBatch` 上报控制台写入审计日志（动作 `COLLECT_COMMAND`）：

| `result` | 含义 |
|---|---|
| `ok` | 命令在白名单内且执行成功（退出码 0） |
| `denied` | 不在白名单或包含被禁止的元字符，未执行 |
| `error` | 命令执行失败（传输错误或非 0 退出码） |
| `timeout` | 单主机 30 秒超时或任务取消导致命令中断 |
