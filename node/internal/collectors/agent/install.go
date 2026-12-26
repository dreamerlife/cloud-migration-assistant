package agent

import (
	"encoding/json"
	"fmt"
	"regexp"
	"strconv"
	"strings"
)

const (
	// WindowsNoEBPFReason 是 Windows 安装探测和上报共用的回退原因。
	WindowsNoEBPFReason = "windows_no_ebpf"

	// InstallActionInstall 执行 Agent 安装。
	InstallActionInstall = "install"
	// InstallActionSkipAgentless 3.2.2 不支持的系统，跳过安装并自动改用无代理采集。
	InstallActionSkipAgentless = "skip_agentless"

	// FlagIncompleteDependency 主机标记：依赖不完整（无 eBPF 回退轮询等）。
	FlagIncompleteDependency = "依赖不完整"
)

// OSSupportResult 描述 PRD 3.2.2 操作系统与架构支持判定结果。
type OSSupportResult struct {
	Supported bool   `json:"supported"`
	Reason    string `json:"reason,omitempty"`
}

// InstallDecision 描述单台主机的安装前探测与决策。
type InstallDecision struct {
	Action         string `json:"action"`
	Supported      bool   `json:"supported"`
	Reason         string `json:"reason,omitempty"`
	Mode           string `json:"mode,omitempty"`
	Fallback       bool   `json:"fallback"`
	FallbackReason string `json:"fallback_reason,omitempty"`
	Flag           string `json:"flag,omitempty"`
}

var (
	majorVersionRE = regexp.MustCompile(`\d+`)
	arch32BitSet   = map[string]bool{
		"i386": true, "i486": true, "i586": true, "i686": true,
		"x86": true, "32": true, "32-bit": true, "32bit": true,
		"ia32": true, "arm": true, "armv6": true, "armv7": true, "armv7l": true,
	}
)

// CheckOSSupport 按 PRD 3.2.2 判定目标主机是否支持安装轻量 Agent。
// 不支持：CentOS 6 及更早、RHEL 6 及更早、Windows Server 2008 R2 及更早、所有 32 位系统。
func CheckOSSupport(osName, osVersion, arch string) OSSupportResult {
	normArch := strings.ToLower(strings.TrimSpace(arch))
	if arch32BitSet[normArch] {
		return OSSupportResult{Supported: false, Reason: fmt.Sprintf("不支持 32 位系统架构：%s", arch)}
	}

	normName := strings.ToLower(strings.TrimSpace(osName))
	normVer := strings.ToLower(strings.TrimSpace(osVersion))
	combined := strings.TrimSpace(normName + " " + normVer)

	if strings.Contains(combined, "centos") {
		if major, ok := parseMajor(normVer); ok && major <= 6 {
			return OSSupportResult{Supported: false, Reason: fmt.Sprintf("不支持在 %s %s 上安装 Agent", osName, osVersion)}
		}
		if major, ok := parseMajorAfter(combined, "centos"); ok && major <= 6 {
			return OSSupportResult{Supported: false, Reason: fmt.Sprintf("不支持在 %s %s 上安装 Agent", osName, osVersion)}
		}
	}

	if strings.Contains(combined, "rhel") || strings.Contains(combined, "red hat") {
		if major, ok := parseMajor(normVer); ok && major <= 6 {
			return OSSupportResult{Supported: false, Reason: fmt.Sprintf("不支持在 %s %s 上安装 Agent", osName, osVersion)}
		}
		if strings.Contains(combined, "rhel") {
			if major, ok := parseMajorAfter(combined, "rhel"); ok && major <= 6 {
				return OSSupportResult{Supported: false, Reason: fmt.Sprintf("不支持在 %s %s 上安装 Agent", osName, osVersion)}
			}
		}
		if strings.Contains(combined, "red hat") {
			if major, ok := parseMajorAfter(combined, "red hat"); ok && major <= 6 {
				return OSSupportResult{Supported: false, Reason: fmt.Sprintf("不支持在 %s %s 上安装 Agent", osName, osVersion)}
			}
		}
	}

	if strings.Contains(combined, "windows") {
		if normArch != "x86_64" && normArch != "amd64" || normVer == "6.2" || strings.HasPrefix(normVer, "6.2.") {
			return OSSupportResult{Reason: "系统版本或架构不支持安装 Agent"}
		}
		if year, ok := parseWindowsServerYear(combined); ok && year <= 2008 {
			return OSSupportResult{Supported: false, Reason: fmt.Sprintf("不支持在 %s %s 上安装 Agent", osName, osVersion)}
		}
	}

	return OSSupportResult{Supported: true}
}

// ParseCapabilitiesJSON 解析 `cma-agent --capabilities` 的 JSON 输出。
func ParseCapabilitiesJSON(raw []byte) (Capabilities, error) {
	var caps Capabilities
	if err := json.Unmarshal(raw, &caps); err != nil {
		return Capabilities{}, fmt.Errorf("agent: parse capabilities json: %w", err)
	}
	if caps.Mode != ModePoll && caps.Mode != ModeEBPFPoll {
		return Capabilities{}, fmt.Errorf("未获得有效的 Agent 采集模式")
	}
	return caps, nil
}

// PlanInstall 综合 3.2.2 系统支持检查与安装前能力探测结果，产出安装与标记决策。
func PlanInstall(osName, osVersion, arch string, caps *Capabilities) InstallDecision {
	support := CheckOSSupport(osName, osVersion, arch)
	if !support.Supported {
		return InstallDecision{
			Action:    InstallActionSkipAgentless,
			Supported: false,
			Reason:    support.Reason,
		}
	}
	decision := InstallDecision{
		Action:    InstallActionInstall,
		Supported: true,
		Mode:      ModeEBPFPoll,
	}
	if caps != nil {
		decision.Mode = caps.Mode
		if caps.Fallback || caps.Mode == ModePoll {
			decision.Mode = ModePoll
			decision.Fallback = true
			decision.FallbackReason = caps.FallbackReason
			decision.Flag = FlagIncompleteDependency
		}
	}
	return decision
}

func parseMajor(s string) (int, bool) {
	m := majorVersionRE.FindString(s)
	if m == "" {
		return 0, false
	}
	v, err := strconv.Atoi(m)
	if err != nil {
		return 0, false
	}
	return v, true
}

func parseMajorAfter(s, marker string) (int, bool) {
	idx := strings.Index(s, marker)
	if idx < 0 {
		return 0, false
	}
	return parseMajor(s[idx+len(marker):])
}

func parseWindowsServerYear(s string) (int, bool) {
	idx := strings.Index(s, "server")
	if idx >= 0 {
		if y, ok := parseMajor(s[idx+len("server"):]); ok && y >= 1990 && y <= 2100 {
			return y, true
		}
	}
	return parseMajor(s)
}
