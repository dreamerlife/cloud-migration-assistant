<#
.SYNOPSIS
  云迁移助手（CMA）Windows 轻量 Agent 一键安装脚本。
.DESCRIPTION
  由控制台 GET /api/v1/public/agents/install.ps1 下发：下载 cma-agent-windows-amd64.exe 并校验 SHA-256，
  写入安装令牌（ACL 仅 SYSTEM 与 Administrators 可读写）与控制台 CA，探测能力后注册并启动 Windows 服务 CmaAgent。
  仅支持 Windows Server 2012 R2 / 2016 / 2019 / 2022 x64。
#>
param(
    [string]$Token = "",
    [string]$Server = "",
    [string]$Console = "",
    [string]$HostIP = "",
    [string]$WorkDir = "",
    [string]$ConfigDir = "",
    [string]$Proxy = "",
    [switch]$Insecure
)

$ErrorActionPreference = 'Stop'
$ServiceName = 'CmaAgent'

function Fail([string]$Message) {
    Write-Host $Message -ForegroundColor Red
    throw $Message
}

try {
    [System.Net.ServicePointManager]::SecurityProtocol = [System.Net.SecurityProtocolType]::Tls12
} catch {
    # 低版本 .NET 不支持显式设置时沿用系统默认协议
}

if (-not $Token) { Fail '缺少 -Token（安装令牌）' }
if (-not $Server) { Fail '缺少 -Server（采集节点地址 host:8443）' }
if (-not $Console) { Fail '缺少 -Console（控制台地址）' }
if ($Token -notmatch '^[A-Za-z0-9._-]+$') { Fail '-Token 格式无效' }
if ($Server -notmatch '^[A-Za-z0-9.:_-]+$') { Fail '-Server 格式无效' }
if ($Console -notmatch '^https?://') { $Console = 'https://' + $Console }

$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Fail '需要管理员权限：请以管理员身份运行 PowerShell 或命令提示符'
}
if (-not [Environment]::Is64BitOperatingSystem) { Fail '仅支持 64 位 Windows（x64）' }
$osVersion = [Environment]::OSVersion.Version
if ($osVersion.Major -lt 6 -or ($osVersion.Major -eq 6 -and $osVersion.Minor -lt 3)) {
    Fail '仅支持 Windows Server 2012 R2 及以上版本'
}

if (-not $WorkDir) { $WorkDir = Join-Path $env:ProgramData 'CmaAgent\work' }
if (-not $ConfigDir) { $ConfigDir = Join-Path $env:ProgramData 'CmaAgent' }
if ($env:ProgramFiles) {
    $InstallDir = Join-Path $env:ProgramFiles 'CmaAgent'
} else {
    $InstallDir = 'C:\Program Files\CmaAgent'
}

if (-not $HostIP) {
    $HostIP = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' } |
        Select-Object -First 1 -ExpandProperty IPAddress
    if (-not $HostIP) { $HostIP = '' }
}
if (-not $HostIP) { Fail '无法自动探测本机 IP，请使用 -HostIP 指定主机的可达 IP' }
if ($HostIP -notmatch '^[0-9A-Fa-f:.]+$') { Fail '-HostIP 格式无效' }

if ($Insecure) {
    Write-Host '警告：已跳过控制台证书校验，仅用于自签证书的私有化部署' -ForegroundColor Yellow
    [System.Net.ServicePointManager]::ServerCertificateValidationCallback = { 1 -eq 1 }
}

$Base = $Console.TrimEnd('/') + '/api/v1/public/agents'
$BinUrl = $Base + '/bin/cma-agent-windows-amd64.exe'
$CaUrl = $Base + '/ca.crt'
$TmpDir = Join-Path ([System.IO.Path]::GetTempPath()) ('cma-agent-install-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $TmpDir -Force | Out-Null
try {
    $common = @{ UseBasicParsing = $true; ErrorAction = 'Stop' }
    if ($Proxy) { $common['Proxy'] = $Proxy }
    $agentTmp = Join-Path $TmpDir 'cma-agent.exe'
    Write-Host ('下载 Agent 程序：' + $BinUrl)
    Invoke-WebRequest @common -Uri $BinUrl -OutFile $agentTmp
    $shaText = (Invoke-WebRequest @common -Uri ($BinUrl + '.sha256')).Content
    if ($shaText -is [byte[]]) { $shaText = [System.Text.Encoding]::ASCII.GetString($shaText) }
    $expected = (($shaText.Trim()) -split '\s+')[0].ToLowerInvariant()
    if ($expected -notmatch '^[0-9a-f]{64}$') { Fail '校验和格式无效' }
    $actual = (Get-FileHash -Algorithm SHA256 -Path $agentTmp).Hash.ToLowerInvariant()
    if ($actual -ne $expected) { Fail 'Agent 程序校验失败（SHA-256 不匹配）' }
    $caTmp = Join-Path $TmpDir 'ca.crt'
    Invoke-WebRequest @common -Uri $CaUrl -OutFile $caTmp
    if (-not (Select-String -Path $caTmp -Pattern 'BEGIN CERTIFICATE' -Quiet)) { Fail 'CA 证书格式无效' }

    New-Item -ItemType Directory -Path $InstallDir -Force | Out-Null
    New-Item -ItemType Directory -Path $ConfigDir -Force | Out-Null
    New-Item -ItemType Directory -Path $WorkDir -Force | Out-Null
    $AgentBin = Join-Path $InstallDir 'cma-agent.exe'
    Copy-Item -Path $agentTmp -Destination $AgentBin -Force
    $CaFile = Join-Path $ConfigDir 'ca.crt'
    Copy-Item -Path $caTmp -Destination $CaFile -Force
    $TokenFile = Join-Path $ConfigDir 'token'
    [System.IO.File]::WriteAllText($TokenFile, $Token + [Environment]::NewLine, (New-Object System.Text.UTF8Encoding($false)))

    # 配置目录与令牌仅 SYSTEM / Administrators 可读写（使用 SID，避免中文系统本地化名称差异）
    & icacls.exe $ConfigDir /inheritance:r /grant:r '*S-1-5-18:(OI)(CI)F' '*S-1-5-32-544:(OI)(CI)F' | Out-Null
    if ($LASTEXITCODE -ne 0) { Fail '设置配置目录权限失败（icacls）' }
    & icacls.exe $TokenFile /inheritance:r /grant:r '*S-1-5-18:F' '*S-1-5-32-544:F' | Out-Null
    if ($LASTEXITCODE -ne 0) { Fail '设置令牌文件权限失败（icacls）' }
    & icacls.exe $CaFile /inheritance:r /grant:r '*S-1-5-18:F' '*S-1-5-32-544:F' | Out-Null
    if ($LASTEXITCODE -ne 0) { Fail '设置 CA 证书权限失败（icacls）' }

    Write-Host '探测 Agent 能力...'
    $capLines = & $AgentBin --capabilities 2>&1
    if ($LASTEXITCODE -ne 0) { Fail ('Agent 能力探测失败：' + (($capLines | Out-String).Trim())) }
    try {
        $cap = ($capLines | Out-String) | ConvertFrom-Json
        Write-Host ('能力探测：mode=' + $cap.mode + ' fallback=' + $cap.fallback + ' reason=' + $cap.fallback_reason)
    } catch {
        Write-Host '能力探测输出无法解析，继续安装' -ForegroundColor Yellow
    }

    $CertFile = Join-Path $ConfigDir 'agent.crt'
    $KeyFile = Join-Path $ConfigDir 'agent.key'
    $serviceArgs = @(
        '--install-service',
        '--collector', $Server,
        '--tls',
        '--tls-ca', $CaFile,
        '--tls-cert', $CertFile,
        '--tls-key', $KeyFile,
        '--host-ip', $HostIP,
        '--token-file', $TokenFile,
        '--work-dir', $WorkDir,
        '--config-dir', $ConfigDir
    )
    & $AgentBin @serviceArgs
    if ($LASTEXITCODE -ne 0) { Fail '注册 Windows 服务 CmaAgent 失败' }
    try { Stop-Service -Name $ServiceName -ErrorAction SilentlyContinue } catch { }
    Start-Service -Name $ServiceName
    $status = (Get-Service -Name $ServiceName).Status
    Write-Host ('已安装并启动 Windows 服务 ' + $ServiceName + '（状态：' + $status + '）')
} finally {
    Remove-Item -Path $TmpDir -Recurse -Force -ErrorAction SilentlyContinue
}