package config

import (
	"bufio"
	"os"
	"strings"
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
	// AgentServerAddr 目标主机可达的采集节点地址 host:8443（Agent 安装后上报地址，T3-02）；空则取 console 主机 + :8443
	AgentServerAddr string
	// AgentAdvertiseAddr 供 Agent 接入的可达地址 host:port（内网 VIP / NAT / 公网 IP:8443），握手 Hello 上报给控制台；
	// 未配置时不上报（控制台保留空值）。配置文件优先，环境变量 CMA_NODE_AGENT_ADVERTISE_ADDR 作为兑底。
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

func Load(path string) (*Config, error) {
	c := &Config{DataDir: "/var/lib/cma", Concurrency: 50, AgentListen: ":8443"}
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer func() { _ = f.Close() }() // 只读文件，关闭失败不影响结果
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		k, v, ok := strings.Cut(sc.Text(), ":")
		if !ok || strings.HasPrefix(strings.TrimSpace(k), "#") {
			continue
		}
		v = strings.TrimSpace(v)
		switch strings.TrimSpace(k) {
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
		case "agent_server_addr":
			c.AgentServerAddr = v
		case "agent_advertise_addr":
			c.AgentAdvertiseAddr = v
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
	if strings.TrimSpace(c.AgentAdvertiseAddr) == "" {
		c.AgentAdvertiseAddr = strings.TrimSpace(os.Getenv("CMA_NODE_AGENT_ADVERTISE_ADDR"))
	}
	return c, sc.Err()
}
