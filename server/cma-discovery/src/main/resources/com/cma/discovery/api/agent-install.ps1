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

# 已存在的目录必须由安装器创建。拒绝根路径、相对路径和重解析点。
function Initialize-AgentDirectory([string]$Path, [string]$Kind) {
    if ($Path -notmatch '^[a-zA-Z]:\\.' -or [IO.Path]::GetFullPath($Path) -ne $Path -or $Path.EndsWith('\')) {
        Fail '请使用本地磁盘上的 Agent 专属绝对路径'
    }
    $current = $Path
    while ($current) {
        if ([IO.Directory]::Exists($current) -and ([IO.File]::GetAttributes($current) -band [IO.FileAttributes]::ReparsePoint)) {
            Fail 'Agent 目录不能包含链接或重解析点'
        }
        $current = [IO.Path]::GetDirectoryName($current)
    }
    $marker = Join-Path $Path '.cma-agent'
    if (Test-Path -LiteralPath $Path) {
        if (-not [IO.File]::Exists($marker) -or ([IO.File]::ReadAllText($marker).Trim() -ne $Kind)) {
            Fail '已有目录不属于此 Agent'
        }
        $owner = (Get-Acl -LiteralPath $Path).GetOwner([Security.Principal.SecurityIdentifier]).Value
        if ($owner -notin @('S-1-5-18','S-1-5-32-544')) { Fail 'Agent 目录属主无效' }
        if (Get-ChildItem -LiteralPath $Path -Force | Where-Object { $_.Attributes -band [IO.FileAttributes]::ReparsePoint }) {
            Fail 'Agent 目录包含重解析点'
        }
    } else {
        New-Item -ItemType Directory -Path $Path | Out-Null
    }

    # 使用完整受保护的 DACL 替换旧授权，避免保留其他显式 ACE。
    $acl = New-Object Security.AccessControl.DirectorySecurity
    $acl.SetSecurityDescriptorSddlForm('O:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)')
    Set-Acl -LiteralPath $Path -AclObject $acl
    & icacls.exe $Path /verify | Out-Null
    if ($LASTEXITCODE -ne 0) { Fail 'Agent 目录权限校验失败' }
    $actual = Get-Acl -LiteralPath $Path
    $rules = $actual.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])
    if (-not $actual.AreAccessRulesProtected -or $rules.Count -ne 2 -or
        (($rules | ForEach-Object { $_.IdentityReference.Value } | Sort-Object) -join ',') -ne 'S-1-5-18,S-1-5-32-544') {
        Fail 'Agent 目录存在额外授权'
    }
    [IO.File]::WriteAllText($marker, $Kind)
}

function Stop-AgentService {
    $svc = Get-Service -Name $ServiceName -ErrorAction SilentlyContinue
    if ($svc -and $svc.Status -ne 'Stopped') {
        $svc.Stop()
        $svc.WaitForStatus('Stopped', [TimeSpan]::FromSeconds(20))
    }
}

function Wait-AgentOnline([string]$Path) {
    $watch = New-Object IO.FileSystemWatcher($WorkDir, 'online')
    $limit = [DateTime]::UtcNow.AddSeconds(45)
    try {
        do {
            $svc = Get-CimInstance Win32_Service -Filter "Name='CmaAgent'"
            if (-not $svc -or $svc.State -ne 'Running') { Fail 'Agent 服务启动失败' }
            if ([IO.File]::Exists($Path) -and [IO.File]::ReadAllText($Path) -eq [string]$svc.ProcessId) { return }
            $null = $watch.WaitForChanged([IO.WatcherChangeTypes]::All, 1000)
        } while ([DateTime]::UtcNow -lt $limit)
        Fail '未收到采集节点确认，请检查接入地址、令牌和证书'
    } finally {
        $watch.Dispose()
    }
}

[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
if ($Insecure) { Fail '请先将控制台证书加入受信任的证书链' }
if (-not $Token) { Fail '缺少 -Token（安装令牌）' }
if (-not $Server) { Fail '缺少 -Server（采集节点地址 host:8443）' }
if (-not $Console) { Fail '缺少 -Console（控制台地址）' }
if ($Token -notmatch '^[A-Za-z0-9._-]+$') { Fail '-Token 格式无效' }
if ($Server -notmatch '^[A-Za-z0-9.:_-]+$') { Fail '-Server 格式无效' }
if ($Console -notmatch '^https://[A-Za-z0-9.:_-]+(/[A-Za-z0-9._-]*)*$') { Fail '需要可信的 HTTPS 控制台地址' }

$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    Fail '需要管理员权限：请以管理员身份运行 PowerShell 或命令提示符'
}
if (-not [Environment]::Is64BitOperatingSystem) { Fail '仅支持 64 位 Windows（x64）' }
if ($env:PROCESSOR_ARCHITECTURE -ne 'AMD64') { Fail '请使用 x64 PowerShell' }
$osVersion = [version](Get-CimInstance Win32_OperatingSystem).Version
if ($osVersion.Major -lt 6 -or ($osVersion.Major -eq 6 -and $osVersion.Minor -lt 3)) {
    Fail '仅支持 Windows Server 2012 R2 及以上版本'
}

if (-not $ConfigDir) { $ConfigDir = Join-Path $env:ProgramData 'CmaAgent' }
if (-not $WorkDir) { $WorkDir = Join-Path $ConfigDir 'work' }
if ($WorkDir -eq $ConfigDir) { Fail '配置目录与工作目录不能相同' }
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

$Base = $Console.TrimEnd('/') + '/api/v1/public/agents'
$BinUrl = $Base + '/bin/cma-agent-windows-amd64.exe'
$CaUrl = $Base + '/ca.crt'
$AgentBin = Join-Path $InstallDir 'cma-agent.exe'
$TokenFile = Join-Path $ConfigDir 'token'
$CaFile = Join-Path $ConfigDir 'ca.crt'
$CertFile = Join-Path $ConfigDir 'agent.crt'
$KeyFile = Join-Path $ConfigDir 'agent.key'
$OnlineFile = Join-Path $WorkDir 'online'
$previous = Get-CimInstance Win32_Service -Filter "Name='CmaAgent'"
if ($previous -and (-not $previous.PathName.StartsWith('"' + $AgentBin + '" ') -or
    -not $previous.PathName.Contains($ConfigDir) -or -not $previous.PathName.Contains($WorkDir))) {
    Fail '现有服务的安装路径与当前配置不一致'
}
Initialize-AgentDirectory $ConfigDir 'config'
Initialize-AgentDirectory $WorkDir 'work'
Initialize-AgentDirectory $InstallDir 'bin'

# 与 Agent 卸载使用相同的两层文件清单。未知文件和重解析点均保留。
function Clear-InstallerFiles([string]$Path, [string[]]$Names) {
    if (-not [IO.Directory]::Exists($Path)) { return }
    if ([IO.File]::GetAttributes($Path) -band [IO.FileAttributes]::ReparsePoint) { return }
    foreach ($name in $Names) {
        $file = Join-Path $Path $name
        if ([IO.File]::Exists($file) -and -not ([IO.File]::GetAttributes($file) -band [IO.FileAttributes]::ReparsePoint)) {
            [IO.File]::Delete($file)
        }
    }
    if (-not [IO.Directory]::GetFileSystemEntries($Path).Length) { [IO.Directory]::Delete($Path) }
}
foreach ($oldDir in (Get-ChildItem -LiteralPath $ConfigDir -Directory -Force)) {
    if ($oldDir.Name -notmatch '^install-[0-9a-f]{32}$' -or ($oldDir.Attributes -band [IO.FileAttributes]::ReparsePoint)) { continue }
    Clear-InstallerFiles (Join-Path $oldDir.FullName 'previous') @('agent.crt','agent.key','ca.crt','token','cma-agent.exe')
    Clear-InstallerFiles $oldDir.FullName @('ca.crt','cma-agent.exe')
}
$TmpDir = Join-Path $ConfigDir ('install-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $TmpDir | Out-Null
$changed = $false
$keepBackup = $false
try {
    $common = @{ UseBasicParsing = $true; MaximumRedirection = 0; TimeoutSec = 30; ErrorAction = 'Stop' }
    if ($Proxy) { $common['Proxy'] = $Proxy }
    $agentTmp = Join-Path $TmpDir 'cma-agent.exe'
    Invoke-WebRequest @common -Uri $BinUrl -OutFile $agentTmp
    $shaText = (Invoke-WebRequest @common -Uri ($BinUrl + '.sha256')).Content
    if ($shaText -is [byte[]]) { $shaText = [Text.Encoding]::ASCII.GetString($shaText) }
    $expected = ($shaText.Trim() -split '\s+')[0]
    if ($expected -notmatch '^[0-9a-f]{64}$' -or (Get-FileHash -Algorithm SHA256 -LiteralPath $agentTmp).Hash -ne $expected) {
        Fail 'Agent 程序校验失败'
    }
    $caTmp = Join-Path $TmpDir 'ca.crt'
    $caResponse = Invoke-WebRequest @common -Uri $CaUrl
    [IO.File]::WriteAllBytes($caTmp, $caResponse.RawContentStream.ToArray())
    if ((Get-FileHash -Algorithm SHA256 -LiteralPath $caTmp).Hash -ne $caResponse.Headers['X-Content-SHA256']) {
        Fail 'CA 证书校验失败'
    }
    $ca = New-Object Security.Cryptography.X509Certificates.X509Certificate2($caTmp)
    if (-not ($ca.Extensions | Where-Object { $_.Oid.Value -eq '2.5.29.19' -and $_.CertificateAuthority })) {
        Fail '下载的证书不是 CA 证书'
    }

    # 先验证目标系统能运行新版本，再停止已有服务。
    $capLines = & $agentTmp --capabilities
    if ($LASTEXITCODE -ne 0) { Fail '当前系统无法运行此版本的 Agent' }
    $cap = ($capLines | Out-String) | ConvertFrom-Json
    if ($cap.os -ne 'windows' -or $cap.arch -ne 'x86_64' -or $cap.mode -ne 'poll' -or
        $cap.fallback -ne $true -or $cap.fallback_reason -ne 'windows_no_ebpf' -or $cap.ebpf.active) {
        Fail 'Agent 能力探测结果无效'
    }
    $backup = Join-Path $TmpDir 'previous'
    New-Item -ItemType Directory -Path $backup | Out-Null
    $files = @($AgentBin, $CaFile, $TokenFile, $CertFile, $KeyFile)
    foreach ($file in $files) {
        if ([IO.File]::Exists($file)) { Copy-Item -LiteralPath $file -Destination $backup }
    }
    Stop-AgentService
    $changed = $true
    [IO.File]::Delete($OnlineFile)
    foreach ($file in $files) { [IO.File]::Delete($file) }
    Copy-Item -LiteralPath $agentTmp -Destination $AgentBin
    Copy-Item -LiteralPath $caTmp -Destination $CaFile
    [IO.File]::WriteAllText($TokenFile, $Token, (New-Object System.Text.UTF8Encoding($false)))
    $serviceArgs = @(
        '--install-service', '--collector', $Server, '--tls',
        '--tls-ca', $CaFile, '--tls-cert', $CertFile, '--tls-key', $KeyFile,
        '--host-ip', $HostIP, '--token-file', $TokenFile,
        '--work-dir', $WorkDir, '--config-dir', $ConfigDir
    )
    & $AgentBin @serviceArgs
    if ($LASTEXITCODE -ne 0) { Fail '注册 Windows 服务失败' }
    Start-Service -Name $ServiceName
    Wait-AgentOnline $OnlineFile
    Write-Host 'Agent 已上线'
} catch {
    if ($changed) {
        $keepBackup = $true
        Stop-AgentService
        if (-not $previous -and (Get-Service -Name $ServiceName -ErrorAction SilentlyContinue)) {
            & $AgentBin --uninstall-service
            if ($LASTEXITCODE -ne 0) { Fail '服务回滚失败' }
        }
        foreach ($file in $files) {
            [IO.File]::Delete($file)
            $old = Join-Path $backup ([IO.Path]::GetFileName($file))
            if ([IO.File]::Exists($old)) { Copy-Item -LiteralPath $old -Destination $file }
        }
        if ($previous) {
            $current = Get-CimInstance Win32_Service -Filter "Name='CmaAgent'"
            $mode = if ($previous.StartMode -eq 'Auto') { 'Automatic' } else { $previous.StartMode }
            $restored = Invoke-CimMethod -InputObject $current -MethodName Change -Arguments @{PathName=$previous.PathName; StartMode=$mode}
            if ($restored.ReturnValue -ne 0) { Fail '恢复原服务配置失败' }
            if ($previous.State -eq 'Running') { Start-Service -Name $ServiceName }
        }
        $keepBackup = $false
    }
    throw
} finally {
    if (-not $keepBackup) { Remove-Item -LiteralPath $TmpDir -Recurse -Force }
}
