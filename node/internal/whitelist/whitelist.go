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
	"cat /etc/os-release", "uname -a", "hostname", "whoami", "df -PT", "lsblk -J -b",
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
}

// 禁止在整条命令中出现的 shell / PowerShell 元字符（引号内的字面量同样拒绝，避免绕过）。
const forbiddenChars = ";|&$`><\n\r"

var procCmdlinePattern = regexp.MustCompile(`^/proc/[0-9]+/cmdline$`)

// Check 校验命令是否被允许；不允许时返回包装了 ErrDenied 的错误。
func Check(osName, command string, useSudo bool) error {
	osName = strings.ToLower(strings.TrimSpace(osName))
	raw := strings.TrimSpace(command)
	if raw == "" {
		return fmt.Errorf("%w: empty command", ErrDenied)
	}
	if strings.ContainsAny(raw, forbiddenChars) {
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
