<#
.SYNOPSIS
    开启 Windows 主机的 WinRM（5985 HTTP；可选 5986 HTTPS），供云迁移助手采集节点进行无代理只读采集（T2-05、PRD D-06）。

.DESCRIPTION
    以管理员身份在 Windows PowerShell 中运行。脚本幂等：
    - 启用 PSRemoting 与 WinRM 服务（自动启动）；
    - 放行入站防火墙 5985（可选 5986）；
    - 可选 -EnableHttps：创建自签证书并添加 HTTPS 监听器（5986）；
    - 不改动认证配置（保留默认 Negotiate/NTLM，不开启 Basic 与 AllowUnencrypted）。

.PARAMETER EnableHttps
    同时创建 HTTPS 监听器（5986），使用本机自签证书（CN = 计算机名）。

.PARAMETER CertificateThumbprint
    与 -EnableHttps 一起使用：使用指定证书指纹（LocalMachine\My），不新建自签证书。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\enable-winrm.ps1
    powershell -ExecutionPolicy Bypass -File .\enable-winrm.ps1 -EnableHttps
#>
[CmdletBinding()]
param(
    [switch]$EnableHttps,
    [string]$CertificateThumbprint = ""
)

$ErrorActionPreference = "Stop"

$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = New-Object Security.Principal.WindowsPrincipal($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw "请以管理员身份运行本脚本。"
}

Write-Host "1/5 启用 PowerShell Remoting（WinRM 服务与默认 HTTP 5985 监听器）..."
Enable-PSRemoting -Force -SkipNetworkProfileCheck

Write-Host "2/5 设置 WinRM 服务自动启动..."
Set-Service -Name WinRM -StartupType Automatic
Start-Service -Name WinRM

Write-Host "3/5 配置入站防火墙规则..."
if (-not (Get-NetFirewallRule -Name "CMA-WinRM-HTTP-In-TCP" -ErrorAction SilentlyContinue)) {
    New-NetFirewallRule -Name "CMA-WinRM-HTTP-In-TCP" -DisplayName "CMA WinRM HTTP (5985)" `
        -Direction Inbound -Protocol TCP -LocalPort 5985 -Action Allow -Profile Any | Out-Null
}

if ($EnableHttps) {
    Write-Host "4/5 配置 HTTPS 监听器（5986）..."
    $thumbprint = $CertificateThumbprint.Trim()
    if ([string]::IsNullOrEmpty($thumbprint)) {
        $existing = Get-ChildItem Cert:\LocalMachine\My |
            Where-Object { $_.Subject -eq "CN=$env:COMPUTERNAME" -and $_.HasPrivateKey } |
            Sort-Object NotAfter -Descending | Select-Object -First 1
        if ($null -eq $existing) {
            $existing = New-SelfSignedCertificate -DnsName $env:COMPUTERNAME, $env:COMPUTERNAME `
                -CertStoreLocation Cert:\LocalMachine\My -KeyAlgorithm RSA -KeyLength 2048 `
                -KeyExportPolicy NonExportable -NotAfter (Get-Date).AddYears(5)
        }
        $thumbprint = $existing.Thumbprint
    }
    $httpsListener = Get-WSManInstance -ResourceURI winrm/config/Listener -Enumerate |
        Where-Object { $_.Transport -eq "HTTPS" }
    if ($null -eq $httpsListener) {
        New-WSManInstance -ResourceURI winrm/config/Listener -SelectorSet @{ Address = "*"; Transport = "HTTPS" } `
            -ValueSet @{ Hostname = $env:COMPUTERNAME; CertificateThumbprint = $thumbprint } | Out-Null
    }
    if (-not (Get-NetFirewallRule -Name "CMA-WinRM-HTTPS-In-TCP" -ErrorAction SilentlyContinue)) {
        New-NetFirewallRule -Name "CMA-WinRM-HTTPS-In-TCP" -DisplayName "CMA WinRM HTTPS (5986)" `
            -Direction Inbound -Protocol TCP -LocalPort 5986 -Action Allow -Profile Any | Out-Null
    }
    Write-Host "    HTTPS 证书指纹：$thumbprint"
    Write-Host "    注意：自签证书需采集节点信任其 CA 后才能校验 5986 服务端证书（否则请使用 5985 或替换为受信任证书）。"
} else {
    Write-Host "4/5 未启用 HTTPS（-EnableHttps 未指定，仅 5985 HTTP）。"
}

Write-Host "5/5 校验..."
$listeners = Get-WSManInstance -ResourceURI winrm/config/Listener -Enumerate |
    Select-Object Transport, Address, Port, CertificateThumbprint
$listeners | Format-Table -AutoSize | Out-String | Write-Host
Test-WSMan -ComputerName localhost | Out-String | Write-Host
Write-Host "完成：WinRM 已开启。建议在防火墙/安全组中仅允许采集节点 IP 访问 5985（或 5986）。"
