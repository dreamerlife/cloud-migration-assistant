//go:build !linux

package agent

import "errors"

func collectSockDiagPlatform(family, protocol uint8) ([]Conn, error) {
	return nil, errors.New("sock_diag is only supported on Linux")
}
