package config

import (
	"bufio"
	"errors"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"strings"

	"cma/node/internal/certkit"
)

// Config 节点配置。文件格式为 key: value 每行一项。
type Config struct {
	NodeID      string // 节点标识，与控制台会话握手时上报
	ConsoleAddr string // 控制台地址 host:443
	CertFile    string
	KeyFile     string
	CAFile      string
	DataDir     string // SQLite 缓存、凭据保险箱
	Concurrency int
	HTTPSProxy  string
	AgentListen string // 默认 :8443
	// SSHKnownHosts 目标主机与跳板机的主机密钥校验文件（OpenSSH known_hosts 格式，T2-04）
	SSHKnownHosts string
	// SSHInsecureIgnoreHostKey 显式跳过主机密钥校验（仅测试/临时环境；默认 false 拒绝未知主机密钥）
	SSHInsecureIgnoreHostKey bool
	// AgentAdvertiseAddr 是批量安装与握手上报共用的 Agent 接入地址。
	AgentAdvertiseAddr string
	// AgentInstallConsole 目标主机可达的控制台地址（Agent 一键安装脚本与二进制下载，T3-02）；空则取 https://<console>
	AgentInstallConsole string
	// AgentInstallInsecure 目标主机下载 Agent 时跳过控制台证书校验（仅自签证书私有化部署，T3-02）
	AgentInstallInsecure bool
	// AgentTLSCert / AgentTLSKey / AgentTLSCA：AgentService（8443）服务端证书与校验 Agent 客户端证书的 CA；
	// 留空时沿用节点自身的 cert / key / ca（T3-03）。
	AgentTLSCert string
	AgentTLSKey  string
	AgentTLSCA   string
}

func DefaultKnownHosts(path string) string {
	return filepath.Join(filepath.Dir(path), "known_hosts")
}

// EnsureKnownHosts 初始化空的信任文件，保留已有条目。
func EnsureKnownHosts(path string) error {
	f, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
	if errors.Is(err, os.ErrExist) {
		info, err := os.Stat(path)
		if err != nil {
			return err
		}
		if !info.Mode().IsRegular() {
			return fmt.Errorf("%s 不是普通文件", path)
		}
		return nil
	}
	if err != nil {
		return err
	}
	return f.Close()
}

func Load(path string) (*Config, error) {
	c := &Config{DataDir: "/var/lib/cma", Concurrency: 50, AgentListen: ":8443"}
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer func() { _ = f.Close() }() // 只读文件，关闭失败不影响结果
	if info, err := f.Stat(); err != nil {
		return nil, err
	} else if info.Size() > 1<<20 {
		return nil, errors.New("节点配置文件超过 1 MiB")
	}
	var legacy string
	var migrate bool
	var preserved strings.Builder
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		k, v, ok := strings.Cut(sc.Text(), ":")
		k = strings.TrimSpace(k)
		if !ok || (k != "agent_server_addr" && k != "agent_advertise_addr") {
			preserved.WriteString(sc.Text())
			preserved.WriteByte('\n')
		}
		if !ok || strings.HasPrefix(k, "#") {
			continue
		}
		v = strings.TrimSpace(v)
		switch k {
		case "node_id":
			c.NodeID = v
		case "console":
			c.ConsoleAddr = v
		case "cert":
			c.CertFile = v
		case "key":
			c.KeyFile = v
		case "ca":
			c.CAFile = v
		case "data_dir":
			c.DataDir = v
		case "https_proxy":
			c.HTTPSProxy = v
		case "agent_listen":
			c.AgentListen = v
		case "ssh_known_hosts":
			c.SSHKnownHosts = v
		case "ssh_insecure_ignore_host_key":
			c.SSHInsecureIgnoreHostKey = v == "true" || v == "1" || strings.EqualFold(v, "yes")
		case "agent_server_addr", "agent_advertise_addr":
			addr := &c.AgentAdvertiseAddr
			if k == "agent_server_addr" {
				migrate = true
				addr = &legacy
			}
			if v != "" {
				if !ValidAgentAdvertiseAddr(v) || (*addr != "" && *addr != v) {
					return nil, fmt.Errorf("%s 地址无效或重复冲突，请确认唯一的 host:port", k)
				}
				*addr = v
			}
		case "agent_install_console":
			c.AgentInstallConsole = v
		case "agent_install_insecure":
			c.AgentInstallInsecure = v == "true" || v == "1" || strings.EqualFold(v, "yes")
		case "agent_tls_cert":
			c.AgentTLSCert = v
		case "agent_tls_key":
			c.AgentTLSKey = v
		case "agent_tls_ca":
			c.AgentTLSCA = v
		}
	}
	if err := sc.Err(); err != nil {
		return nil, err
	}
	if c.AgentAdvertiseAddr == "" {
		c.AgentAdvertiseAddr = strings.TrimSpace(os.Getenv("CMA_NODE_AGENT_ADVERTISE_ADDR"))
		if c.AgentAdvertiseAddr != "" && !ValidAgentAdvertiseAddr(c.AgentAdvertiseAddr) {
			return nil, errors.New("CMA_NODE_AGENT_ADVERTISE_ADDR 必须为 host:port")
		}
	}
	if migrate {
		if legacy != "" && c.AgentAdvertiseAddr != "" && legacy != c.AgentAdvertiseAddr {
			return nil, errors.New("agent_server_addr 与 agent_advertise_addr 或其环境变量冲突，请核对后仅保留 agent_advertise_addr")
		}
		if legacy != "" {
			c.AgentAdvertiseAddr = legacy
		}
		if c.AgentAdvertiseAddr != "" {
			fmt.Fprintf(&preserved, "agent_advertise_addr: %s\n", c.AgentAdvertiseAddr)
		}
		// 只读挂载仍可使用已合并的内存配置；避免原子替换符号链接本身。
		target, err := filepath.EvalSymlinks(path)
		if err == nil {
			err = certkit.WriteFileAtomic(target, []byte(preserved.String()), 0o600)
		}
		if err != nil {
			log.Printf("Agent 地址已合并，无法写回节点配置：%v", err)
		}
	}
	if c.SSHKnownHosts == "" {
		c.SSHKnownHosts = DefaultKnownHosts(path)
	}
	return c, nil
}
