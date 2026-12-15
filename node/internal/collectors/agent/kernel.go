package agent

import (
	"fmt"
	"runtime"
	"strconv"
	"strings"
)

// KernelVersion 内核版本（major.minor.patch）。
type KernelVersion struct {
	Major int
	Minor int
	Patch int
	Raw   string
}

// String 返回解析后的标准版本字符串。
func (k KernelVersion) String() string {
	if k.Raw != "" && k.Major == 0 && k.Minor == 0 && k.Patch == 0 {
		return k.Raw
	}
	return fmt.Sprintf("%d.%d.%d", k.Major, k.Minor, k.Patch)
}

// AtLeast 判断内核版本是否不低于 major.minor。
func (k KernelVersion) AtLeast(major, minor int) bool {
	if k.Major != major {
		return k.Major > major
	}
	return k.Minor >= minor
}

// ParseKernelRelease 解析内核 release 字符串，如：
// "6.10.11-linuxkit"、"4.18.0-513.5.1.el8_9.x86_64"、"3.10.0-1160.el7.x86_64"。
func ParseKernelRelease(release string) (KernelVersion, error) {
	raw := strings.TrimSpace(release)
	if raw == "" {
		return KernelVersion{}, fmt.Errorf("empty kernel release")
	}
	// 去掉可能的 "-" / "+" 后缀以及非数字开头。
	base := raw
	if i := strings.IndexAny(base, "-+~ "); i >= 0 {
		base = base[:i]
	}
	parts := strings.Split(base, ".")
	if len(parts) < 2 {
		return KernelVersion{}.withRaw(raw), fmt.Errorf("invalid kernel release %q", release)
	}
	major, err := strconv.Atoi(parts[0])
	if err != nil {
		return KernelVersion{}.withRaw(raw), fmt.Errorf("invalid kernel major in %q: %w", release, err)
	}
	minor, err := strconv.Atoi(parts[1])
	if err != nil {
		return KernelVersion{}.withRaw(raw), fmt.Errorf("invalid kernel minor in %q: %w", release, err)
	}
	patch := 0
	if len(parts) >= 3 {
		p, err := strconv.Atoi(parts[2])
		if err != nil {
			return KernelVersion{}.withRaw(raw), fmt.Errorf("invalid kernel patch in %q: %w", release, err)
		}
		patch = p
	}
	return KernelVersion{Major: major, Minor: minor, Patch: patch, Raw: raw}, nil
}

func (k KernelVersion) withRaw(raw string) KernelVersion {
	k.Raw = raw
	return k
}

// EBPFKernelEligible 判断内核是否满足 eBPF 补充的版本门槛（≥ 4.18）。
func EBPFKernelEligible(k KernelVersion) bool {
	return k.AtLeast(EBPFMinKernelMajor, EBPFMinKernelMinor)
}

// ArchName 返回架构名称（统一为 x86_64 / arm64 等）。
func ArchName() string {
	switch runtime.GOARCH {
	case "amd64":
		return "x86_64"
	case "arm64":
		return "arm64"
	default:
		return runtime.GOARCH
	}
}
