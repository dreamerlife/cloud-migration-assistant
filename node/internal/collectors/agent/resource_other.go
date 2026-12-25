//go:build !linux && !darwin && !windows

package agent

import "time"

func processCPUTime() (time.Duration, error) {
	return 0, nil
}
