// Package whitelist 命令白名单（PRD D-11、3.2.3）。白名单随节点版本签名发布，执行前逐条比对。
package whitelist

import "strings"

var linux = []string{
	"cat /proc/meminfo", "cat /proc/stat", "cat /proc/cpuinfo", "cat /proc/diskstats", "cat /proc/net/dev",
	"cat /etc/os-release", "uname -a", "hostname", "df -PT", "lsblk -J -b", "ip -j addr", "ip -j route",
	"cat /etc/resolv.conf", "ss -tunap", "ss -tuln", "ps -eo pid,user,comm,args", "systemctl list-units --type=service --no-pager",
	"crontab -l", "cat /etc/crontab", "mount", "timedatectl", "chronyc sources", "rpm -qa", "dpkg -l",
}

// sudo 只允许以下命令（PRD 3.2.3）
var sudo = []string{"ss -tunap", "netstat -tunap", "lsof -i -n -P", "cat /proc/*/cmdline"}

var windows = []string{
	"Get-CimInstance Win32_OperatingSystem", "Get-CimInstance Win32_Processor", "Get-Counter '\\Processor(_Total)\\% Processor Time'",
	"Get-Volume", "Get-NetIPAddress", "Get-NetTCPConnection", "Get-Process", "Get-Service", "Get-ScheduledTask",
	"Get-ItemProperty HKLM:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\*",
}

func Allowed(os, cmd string, useSudo bool) bool {
	cmd = strings.TrimSpace(cmd)
	list := linux
	switch {
	case useSudo:
		list = sudo
	case os == "windows":
		list = windows
	}
	for _, c := range list {
		if c == cmd {
			return true
		}
	}
	return false
}
