//go:build linux

package agent

import (
	"errors"
	"fmt"
	"time"

	"golang.org/x/sys/unix"
)

// collectSockDiagPlatform 通过 netlink NETLINK_INET_DIAG 转储指定协议族 TCP 连接。
func collectSockDiagPlatform(family, protocol uint8) ([]Conn, error) {
	fd, err := unix.Socket(unix.AF_NETLINK, unix.SOCK_RAW|unix.SOCK_CLOEXEC, unix.NETLINK_INET_DIAG)
	if err != nil {
		return nil, fmt.Errorf("netlink socket: %w", err)
	}
	defer func() { _ = unix.Close(fd) }()

	tv := unix.NsecToTimeval(int64(socketRecvTimeoutS * time.Second))
	if err := unix.SetsockoptTimeval(fd, unix.SOL_SOCKET, unix.SO_RCVTIMEO, &tv); err != nil {
		return nil, fmt.Errorf("set netlink timeout: %w", err)
	}
	if err := unix.Bind(fd, &unix.SockaddrNetlink{Family: unix.AF_NETLINK}); err != nil {
		return nil, fmt.Errorf("bind netlink: %w", err)
	}
	seq := uint32(time.Now().UnixNano() & 0x7fffffff)
	if seq == 0 {
		seq = 1
	}
	req := EncodeSockDiagRequest(family, protocol, inetDiagStatesAll, seq)
	if err := unix.Sendto(fd, req, 0, &unix.SockaddrNetlink{Family: unix.AF_NETLINK}); err != nil {
		return nil, fmt.Errorf("send inet_diag request: %w", err)
	}

	buf := make([]byte, 1<<16)
	var conns []Conn
	for i := 0; i < 10000; i++ {
		n, _, err := unix.Recvfrom(fd, buf, 0)
		if err != nil {
			if errors.Is(err, unix.EINTR) {
				continue
			}
			return conns, fmt.Errorf("recv inet_diag: %w", err)
		}
		if n == 0 {
			break
		}
		batch, done, err := DecodeSockDiagMessages(buf[:n], seq)
		if err != nil {
			return conns, err
		}
		conns = append(conns, batch...)
		if done {
			return conns, nil
		}
	}
	return conns, nil
}
