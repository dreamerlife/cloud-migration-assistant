//go:build linux

package agent

import (
	"os"
	"strings"
)

func kernelReleasePlatform() string {
	if b, err := os.ReadFile("/proc/sys/kernel/osrelease"); err == nil {
		return strings.TrimSpace(string(b))
	}
	return ""
}
