//go:build !linux

package agent

import "errors"

func startEBPFPlatform() (ebpfSource, error) {
	return nil, errors.New("eBPF is only supported on Linux")
}
