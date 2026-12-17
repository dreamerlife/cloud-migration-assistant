# Windows WinRM 开启与组策略批量配置（T2-05）

采集节点通过 WinRM（HTTP 5985 / HTTPS 5986，默认 NTLM 认证）对 Windows Server 2012 R2 / 2016 / 2019 / 2022 执行只读 PowerShell 白名单命令（PRD D-06、3.2.1）。本手册说明单机脚本与域内组策略批量开启方式。

## 1. 单机开启（脚本）

脚本位于 `deploy/scripts/enable-winrm.ps1`，以管理员身份在目标 Windows 主机上执行：

```powershell
# 仅开启 HTTP 5985（默认）
powershell -ExecutionPolicy Bypass -File .\enable-winrm.ps1

# 同时开启 HTTPS 5986（创建/复用本机自签证书）
powershell -ExecutionPolicy Bypass -File .\enable-winrm.ps1 -EnableHttps
```

脚本动作（幂等）：

1. `Enable-PSRemoting -Force -SkipNetworkProfileCheck` 启用 WinRM 服务与默认 HTTP 5985 监听器；
2. 将 `WinRM` 服务设为自动启动并启动；
3. 新增入站防火墙规则 `CMA-WinRM-HTTP-In-TCP`（TCP 5985，允许全部配置文件）；`-EnableHttps` 时另加 `CMA-WinRM-HTTPS-In-TCP`（TCP 5986）；
4. `-EnableHttps` 时在 `LocalMachine\My` 复用 `CN=<计算机名>` 证书或新建自签证书，并添加 HTTPS 监听器；
5. 打印监听器并执行 `Test-WSMan -ComputerName localhost` 校验。

脚本**不开启 Basic 认证，也不设置 `AllowUnencrypted`**，保留 WinRM 默认的 Negotiate/NTLM 认证。采集节点使用 NTLM 认证；如客户策略禁止 NTLM，可改用 HTTPS 5986 并由节点信任对应 CA（节点侧 `windows.Options.TLSConfig` 默认使用系统根证书）。

## 2. 域内组策略批量开启（GPO）

适用于 Windows Server 2012 R2 及以上域环境。以下策略位于：

`Computer Configuration → Policies → Administrative Templates → Windows Components → Windows Remote Management (WinRM)`

### 2.1 WinRM 服务

| 策略 | 设置 |
|---|---|
| WinRM Service → Allow remote server management through WinRM | Enabled；IPv4/IPv6 过滤器填 `*` 或限定采集节点网段（如 `10.0.0.0/24`） |
| WinRM Service → Disable WinRM Client | Not Configured（不影响服务端） |

### 2.2 防火墙

通过 `Computer Configuration → Policies → Windows Settings → Security Settings → Windows Firewall with Advanced Security → Inbound Rules` 新建规则（或组策略首选项推送 PowerShell 命令）：

| 规则 | 端口 | 协议 | 远程地址 |
|---|---|---|---|
| WinRM HTTP（5985） | TCP 5985 | 入站 | 采集节点 IP / 网段 |
| WinRM HTTPS（5986，如启用） | TCP 5986 | 入站 | 采集节点 IP / 网段 |

也可在 GPO 中配置 `Computer Configuration → Policies → Administrative Templates → Network → Network Connections → Windows Firewall → Domain Profile → Windows Firewall: Allow inbound remote administration exception`（仅用于受控内网，推荐使用显式端口规则）。

### 2.3 服务启动

`Computer Configuration → Policies → Windows Settings → Security Settings → System Services`：`Windows Remote Management (WS-Management)` 设为 **Automatic**。

### 2.4 HTTPS 监听器（可选）

GPO 不直接创建 WinRM HTTPS 监听器，可通过以下任一方式：

- 组策略启动脚本/配置管理工具分发证书后执行：
  ```powershell
  New-WSManInstance -ResourceURI winrm/config/Listener -SelectorSet @{ Address = "*"; Transport = "HTTPS" } `
    -ValueSet @{ Hostname = $env:COMPUTERNAME; CertificateThumbprint = "<指纹>" }
  ```
- 或统一使用 HTTP 5985，并将防火墙/安全组限制为仅采集节点网段可访问。

### 2.5 生效与验证

- 客户端执行 `gpupdate /force` 后重启 WinRM 服务（或重启主机）；
- 在采集节点或任意 Windows 主机执行：
  ```powershell
  Test-WSMan -ComputerName <目标IP>
  winrm enumerate winrm/config/Listener
  ```

## 3. 采集节点侧行为

- 默认先尝试 `5985 HTTP`，连接被拒绝/非 WinRM 响应时再尝试 `5986 HTTPS`；目标写成 `host:port` 时只尝试指定端口（5986 自动使用 HTTPS）。
- 连接失败归类：连接被拒绝/非 WinRM 响应 → `winrm_disabled`（PRD D-06「WinRM 未开启」）；认证失败 → `credential_invalid`；超时 → `connect_timeout`；其他网络错误 → `network_unreachable`。
- 采集只执行 `docs/delivery/whitelist.md` 中的只读 PowerShell 命令；每条命令执行前后经白名单校验并写入命令审计（`COLLECT_COMMAND`）。

## 4. 常见问题排查

- **端口可连但 HTTP 无响应**：`nc -vz <IP> 5985` 成功但 `curl -m 5 http://<IP>:5985/wsman` 超时（正常应快速返回 `405 Method Not Allowed`），说明 WinRM 服务异常或中间设备拦截 HTTP；在目标主机重启服务后复测：
  ```powershell
  Restart-Service WinRM
  Test-WSMan -ComputerName localhost
  ```
- **HTTP 401/403 或认证失败**：确认账号密码、WinRM 认证配置（默认 Negotiate/NTLM）与账号是否允许远程管理；采集器归类为 `credential_invalid`。
- **5986 不可用**：Windows 默认只监听 5985 HTTP；如需 HTTPS 请运行 `enable-winrm.ps1 -EnableHttps` 或按 2.4 节配置证书与监听器，并在采集节点信任对应 CA。
- **只开放 5986 且证书为自签**：采集节点默认按系统根证书校验 HTTPS；将自签 CA 导入节点信任库或改用受信任证书。

## 5. 安全建议

- 防火墙/云安全组仅允许采集节点 IP 访问 5985/5986，不向互联网暴露。
- 使用只读或受控权限账号；凭据通过控制台录入后仅在节点 vault 加密保存，控制台不保存明文。
- 优先使用 HTTPS 5986 并配置受信任证书；自签证书需将 CA 导入采集节点信任库。
- 生产环境不启用 `AllowUnencrypted` 与 Basic 认证。
