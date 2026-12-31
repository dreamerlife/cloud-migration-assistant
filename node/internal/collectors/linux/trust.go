package linux

import (
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"

	"golang.org/x/crypto/ssh"
	"golang.org/x/crypto/ssh/knownhosts"

	"cma/node/internal/certkit"
	"cma/node/internal/executor"
)

var sshHostname = regexp.MustCompile(`^[a-zA-Z0-9][a-zA-Z0-9._-]*$`)

// TrustSSHHost 仅接受独立核实过的指纹，禁止通配符与自动换钥。
func TrustSSHHost(path, address, fingerprint, publicKeyFile string) error {
	addr := normalizeAddr(address)
	host, port, err := net.SplitHostPort(addr)
	n, portErr := strconv.Atoi(port)
	if err != nil || portErr != nil || n < 1 || n > 65535 || strconv.Itoa(n) != port ||
		len(host) > 253 || (!sshHostname.MatchString(host) && net.ParseIP(host) == nil) {
		return errors.New("请用 --host 指定单个 SSH 主机及可选端口")
	}
	digest, err := base64.RawStdEncoding.DecodeString(strings.TrimPrefix(fingerprint, "SHA256:"))
	if !strings.HasPrefix(fingerprint, "SHA256:") || err != nil || len(digest) != 32 {
		return errors.New("请用 --fingerprint 指定通过可信渠道核实的 SHA256 主机指纹")
	}
	key, err := sshHostPublicKey(addr, publicKeyFile)
	if err != nil {
		return err
	}
	if ssh.FingerprintSHA256(key) != fingerprint {
		return errors.New("SSH 主机指纹不匹配，未写入信任文件")
	}
	if _, ok := key.(*ssh.Certificate); ok {
		return errors.New("请使用 SSH 主机公钥")
	}

	path, err = filepath.EvalSymlinks(path)
	if err != nil {
		return err
	}
	// 串行化本机确认操作，避免两个进程同时确认不同公钥。
	lock, err := os.OpenFile(path+".lock", os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
	if err != nil {
		return fmt.Errorf("无法锁定 SSH 信任文件: %w", err)
	}
	defer func() {
		_ = lock.Close()
		_ = os.Remove(lock.Name())
	}()
	info, err := os.Stat(path)
	if err != nil {
		return err
	}
	if !info.Mode().IsRegular() || info.Size() > 16<<20 {
		return errors.New("SSH 信任文件必须为不超过 16 MiB 的普通文件")
	}
	check, err := knownhosts.New(path)
	if err != nil {
		return err
	}
	err = check(addr, &net.TCPAddr{IP: net.ParseIP(host), Port: n}, key)
	if err == nil {
		return nil
	}
	var mismatch *knownhosts.KeyError
	if !errors.As(err, &mismatch) {
		return err
	}
	if len(mismatch.Want) != 0 {
		return executor.ErrSSHHostChanged
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	if len(data) > 0 && data[len(data)-1] != '\n' {
		data = append(data, '\n')
	}
	data = append(data, knownhosts.Line([]string{addr}, key)+"\n"...)
	return certkit.WriteFileAtomic(path, data, 0o600)
}

func sshHostPublicKey(addr, file string) (ssh.PublicKey, error) {
	if file != "" {
		f, err := os.Open(file)
		if err != nil {
			return nil, err
		}
		defer func() { _ = f.Close() }()
		data, err := io.ReadAll(io.LimitReader(f, 16*1024+1))
		if err != nil {
			return nil, err
		}
		key, _, options, rest, err := ssh.ParseAuthorizedKey(data)
		if err != nil || len(data) > 16*1024 || len(options) != 0 || len(rest) != 0 {
			return nil, errors.New("请提供单个 OpenSSH 主机公钥")
		}
		return key, nil
	}
	conn, err := net.DialTimeout("tcp", addr, defaultDialTimeout)
	if err != nil {
		return nil, err
	}
	defer func() { _ = conn.Close() }()
	if err := conn.SetDeadline(time.Now().Add(defaultDialTimeout)); err != nil {
		return nil, err
	}
	// 在主机密钥回调终止握手，不提交用户名或认证凭据。
	stop := errors.New("received SSH host key")
	var received ssh.PublicKey
	_, _, _, err = ssh.NewClientConn(conn, addr, &ssh.ClientConfig{
		HostKeyCallback: func(_ string, _ net.Addr, key ssh.PublicKey) error {
			received = key
			return stop
		},
	})
	if !errors.Is(err, stop) {
		return nil, fmt.Errorf("读取 SSH 主机公钥失败: %w", err)
	}
	return received, nil
}
