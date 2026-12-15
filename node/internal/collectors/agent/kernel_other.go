//go:build !linux

package agent

import "runtime"

func kernelReleasePlatform() string {
	return runtime.GOOS
}
