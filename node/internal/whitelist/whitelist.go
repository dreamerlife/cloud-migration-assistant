// Package whitelist 命令白名单（PRD D-11、3.2.3）。白名单随节点版本发布，执行前按操作系统精确比对：
// 只允许整条命令的 argv 与白名单完全一致（禁止前缀匹配、任意 shell、管道/重定向等元字符与写操作），
// sudo 只允许 PRD 3.2.3 的四条命令。
package whitelist

import (
	"errors"
	"fmt"
	"regexp"
	"strings"
)

// ErrDenied 表示命令不在白名单中（或包含被禁止的 shell 元字符）。
var ErrDenied = errors.New("whitelist: command not allowed")

const (
	OSLinux   = "linux"
	OSWindows = "windows"
)

var linuxCommands = []string{
	"cat /proc/meminfo", "cat /proc/stat", "cat /proc/cpuinfo", "cat /proc/diskstats", "cat /proc/net/dev",
	"cat /etc/os-release", "cat /etc/redhat-release", "uname -a", "hostname", "whoami", "df -PT", "lsblk -J -b",
	"lsblk -b -o NAME,TYPE,SIZE,MODEL,ROTA,MOUNTPOINT", "ip -j addr", "ip -j route", "ip addr", "ip route",
	"cat /etc/resolv.conf", "ss -tunap", "ss -tuln", "ps -eo pid,user,comm,args",
	"systemctl list-units --type=service --no-pager", "systemctl list-unit-files --type=service --no-pager",
	"crontab -l", "cat /etc/crontab", "mount", "timedatectl", "chronyc sources",
	"cat /etc/chrony.conf", "cat /etc/ntp.conf", "rpm -qa", "dpkg -l",
	"nginx -T", "httpd -S",
	"openssl x509 -in /* -noout -subject -enddate -ext subjectAltName",
	"openssl x509 -in /* -noout -subject -enddate",
}

// sudoCommands 只允许 PRD 3.2.3 的四条命令（仅 Linux）
var sudoCommands = []string{"ss -tunap", "netstat -tunap", "lsof -i -n -P", "cat /proc/*/cmdline"}

var windowsCommands = []string{
	"Get-CimInstance Win32_OperatingSystem",
	"Get-CimInstance Win32_Processor",
	`Get-Counter '\Processor(_Total)\% Processor Time'`,
	"Get-Volume", "Get-NetIPAddress", "Get-NetTCPConnection", "Get-Process", "Get-Service",
	"Get-ScheduledTask",
	`Get-ItemProperty HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*`,
	// T2-05 Windows 采集器使用的只读 PowerShell（与 node/internal/collectors/windows/commands.go 保持一致）
	`Get-CimInstance Win32_OperatingSystem | Select-Object Caption,Version,BuildNumber,OSArchitecture,CSName | ConvertTo-Json -Compress`,
	`Get-CimInstance Win32_ComputerSystem | Select-Object Name,TotalPhysicalMemory,NumberOfLogicalProcessors | ConvertTo-Json -Compress`,
	`Get-CimInstance Win32_Processor | Select-Object Name,NumberOfCores,NumberOfLogicalProcessors | ConvertTo-Json -Compress`,
	`Get-TimeZone | Select-Object Id,DisplayName | ConvertTo-Json -Compress`,
	`Get-CimInstance Win32_TimeZone | Select-Object Caption,StandardName | ConvertTo-Json -Compress`,
	`Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Services\W32Time\Parameters' | Select-Object NtpServer,Type | ConvertTo-Json -Compress`,
	`Get-Service w32time | Select-Object Name,Status | ConvertTo-Json -Compress`,
	`Get-CimInstance Win32_DiskDrive | Select-Object Index,Model,Size,MediaType | ConvertTo-Json -Compress`,
	`Get-CimInstance Win32_LogicalDisk -Filter "DriveType=3" | Select-Object DeviceID,VolumeName,FileSystem,Size,FreeSpace | ConvertTo-Json -Compress`,
	`Get-Volume | Select-Object DriveLetter,FileSystemLabel,FileSystem,Size,SizeRemaining,DriveType | ConvertTo-Json -Compress`,
	`Get-NetIPAddress | Select-Object InterfaceAlias,InterfaceIndex,IPAddress,AddressFamily,PrefixLength | ConvertTo-Json -Compress`,
	`Get-NetRoute -AddressFamily IPv4 | Select-Object DestinationPrefix,NextHop,InterfaceIndex,RouteMetric | ConvertTo-Json -Compress`,
	`Get-NetTCPConnection | Select-Object LocalAddress,LocalPort,RemoteAddress,RemotePort,State,OwningProcess | ConvertTo-Json -Compress`,
	`Get-NetUDPEndpoint | Select-Object LocalAddress,LocalPort,OwningProcess | ConvertTo-Json -Compress`,
	`Get-CimInstance Win32_NetworkAdapterConfiguration -Filter "IPEnabled=True" | Select-Object Description,MACAddress,IPAddress,DefaultIPGateway,DNSServerSearchOrder | ConvertTo-Json -Compress -Depth 4`,
	`$owners=@{}; try { Get-Process -IncludeUserName -ErrorAction SilentlyContinue | ForEach-Object { $owners[$_.Id]=$_.UserName } } catch { $owners=@{} }; Get-CimInstance Win32_Process | Select-Object ProcessId,Name,CommandLine,@{Name='User';Expression={$owners[[int]$_.ProcessId]}} | ConvertTo-Json -Compress`,
	`Get-CimInstance Win32_Service | Select-Object Name,DisplayName,State,StartMode,PathName | ConvertTo-Json -Compress`,
	`Get-ScheduledTask | Select-Object TaskName,TaskPath,State | ConvertTo-Json -Compress`,
	`Get-ItemProperty 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*' | Select-Object DisplayName,DisplayVersion,Publisher,InstallDate | Where-Object { $_.DisplayName } | ConvertTo-Json -Compress`,
	`Get-ItemProperty 'HKLM:\Software\Wow6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*' | Select-Object DisplayName,DisplayVersion,Publisher,InstallDate | Where-Object { $_.DisplayName } | ConvertTo-Json -Compress`,
	`Get-SmbMapping | Select-Object LocalPath,RemotePath,Status | ConvertTo-Json -Compress`,
	`Import-Module WebAdministration; Get-ChildItem IIS:\SslBindings | Select-Object Host,Port,Thumbprint,Store | ConvertTo-Json -Compress`,
	`Import-Module WebAdministration; Get-Website | Select-Object Name,State,PhysicalPath | ConvertTo-Json -Compress`,
	`Get-ChildItem Cert:\LocalMachine\My | Select-Object Subject,Thumbprint,NotAfter,DnsNameList | ConvertTo-Json -Compress -Depth 4`,
	// A-02 Windows 60 秒性能采样：单次受控 PowerShell 调用返回全部原始计数（与 windows.CmdPerfSample 保持一致）
	`[pscustomobject]@{ cpu = @(Get-CimInstance Win32_PerfRawData_PerfOS_Processor -ErrorAction SilentlyContinue | Select-Object Name,PercentIdleTime,Timestamp_Sys100NS); mem = @(Get-CimInstance Win32_OperatingSystem -ErrorAction SilentlyContinue | Select-Object TotalVisibleMemorySize,FreePhysicalMemory); disk = @(Get-CimInstance Win32_PerfRawData_PerfDisk_PhysicalDisk -ErrorAction SilentlyContinue | Select-Object Name,DiskReadsPerSec,DiskWritesPerSec,DiskReadBytesPerSec,DiskWriteBytesPerSec); net = @(Get-CimInstance Win32_PerfRawData_Tcpip_NetworkInterface -ErrorAction SilentlyContinue | Select-Object Name,BytesReceivedPerSec,BytesSentPerSec); volumes = @(Get-CimInstance Win32_LogicalDisk -Filter "DriveType=3" -ErrorAction SilentlyContinue | Select-Object DeviceID,Size,FreeSpace) } | ConvertTo-Json -Compress -Depth 4`,
}

// 禁止在 Linux/sudo 命令中出现的 shell 元字符（引号内的字面量同样拒绝，避免绕过）；
// Windows 白名单是完整只读 PowerShell 命令（精确匹配，允许管道与变量语法），仅禁止换行。
const forbiddenChars = ";|&$`><"

var procCmdlinePattern = regexp.MustCompile(`^/proc/[0-9]+/cmdline$`)

// Check 校验命令是否被允许；不允许时返回包装了 ErrDenied 的错误。
func Check(osName, command string, useSudo bool) error {
	osName = strings.ToLower(strings.TrimSpace(osName))
	raw := strings.TrimSpace(command)
	if raw == "" {
		return fmt.Errorf("%w: empty command", ErrDenied)
	}
	if strings.ContainsAny(raw, "\n\r") {
		return fmt.Errorf("%w: control characters are not allowed", ErrDenied)
	}
	if osName != OSWindows && strings.ContainsAny(raw, forbiddenChars) {
		return fmt.Errorf("%w: shell metacharacters are not allowed", ErrDenied)
	}
	tokens, err := tokenize(raw)
	if err != nil {
		return fmt.Errorf("%w: %v", ErrDenied, err)
	}
	if len(tokens) == 0 {
		return fmt.Errorf("%w: empty command", ErrDenied)
	}
	for _, token := range tokens {
		if strings.Contains(token, "..") {
			return fmt.Errorf("%w: path traversal is not allowed", ErrDenied)
		}
	}

	var list []string
	if useSudo {
		if osName != OSLinux {
			return fmt.Errorf("%w: sudo is only supported on linux", ErrDenied)
		}
		list = sudoCommands
	} else {
		switch osName {
		case OSLinux:
			list = linuxCommands
		case OSWindows:
			list = windowsCommands
		default:
			return fmt.Errorf("%w: unsupported os %q", ErrDenied, osName)
		}
	}
	for _, pattern := range list {
		patternTokens, err := tokenize(pattern)
		if err != nil {
			continue
		}
		if matchTokens(patternTokens, tokens) {
			return nil
		}
	}
	return fmt.Errorf("%w: %s", ErrDenied, raw)
}

// Allowed 是 Check 的布尔包装。
func Allowed(osName, command string, useSudo bool) bool {
	return Check(osName, command, useSudo) == nil
}

func matchTokens(pattern, actual []string) bool {
	if len(pattern) != len(actual) {
		return false
	}
	for i := range pattern {
		if !matchToken(pattern[i], actual[i]) {
			return false
		}
	}
	return true
}

func matchToken(pattern, token string) bool {
	if pattern == token {
		return true
	}
	if !strings.Contains(pattern, "*") {
		return false
	}
	if pattern == "/proc/*/cmdline" {
		return procCmdlinePattern.MatchString(token)
	}
	parts := strings.Split(pattern, "*")
	var b strings.Builder
	b.WriteString("^")
	for i, part := range parts {
		if i > 0 {
			b.WriteString(".+")
		}
		b.WriteString(regexp.QuoteMeta(part))
	}
	b.WriteString("$")
	re, err := regexp.Compile(b.String())
	return err == nil && re.MatchString(token)
}

// tokenize 按空白拆分命令并去除成对的单/双引号；反斜杠按字面量保留（Windows 路径）。
func tokenize(input string) ([]string, error) {
	var (
		tokens []string
		cur    strings.Builder
		quote  rune
		inTok  bool
	)
	flush := func() {
		if inTok {
			tokens = append(tokens, cur.String())
			cur.Reset()
			inTok = false
		}
	}
	for _, r := range input {
		switch {
		case quote != 0:
			if r == quote {
				quote = 0
				continue
			}
			cur.WriteRune(r)
			inTok = true
		case r == '\'' || r == '"':
			quote = r
			inTok = true
		case r == ' ' || r == '\t':
			flush()
		default:
			cur.WriteRune(r)
			inTok = true
		}
	}
	if quote != 0 {
		return nil, errors.New("unterminated quote")
	}
	flush()
	return tokens, nil
}
