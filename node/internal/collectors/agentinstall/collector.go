// Package agentinstall 实现经 SSH/WinRM 批量安装轻量 Agent（T3-02、B-06，D-03、ADR-10）：
//  1. 通过已建立的目标连接探测操作系统与架构，按 PRD 3.2.2 判定是否支持 Agent；
//  2. 不支持的系统（CentOS/RHEL 6 及更早、Windows Server 2008 R2 及更早、32 位）跳过安装并上报 skipped_agentless；
//  3. 支持的系统在目标主机执行控制台下发的一键安装脚本（Linux: install.sh；Windows: install.ps1），
//     安装令牌经 mTLS 流下发，不落节点磁盘/日志；
//  4. 安装后执行 `cma-agent --capabilities` 探测能力，回退轮询时上报能力差异供控制台标记「依赖不完整」。
package agentinstall

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"net"
	"regexp"
	"strings"
	"time"

	"cma/node/internal/collectors/agent"
	"cma/node/internal/collectors/linux"
	"cma/node/internal/collectors/windows"
	"cma/node/internal/executor"
	nodev1 "cma/node/internal/pb/nodev1"
)

const (
	// InstallActionInstalled 已安装并完成能力探测。
	InstallActionInstalled = "installed"
	// InstallActionSkippedAgentless 目标系统不支持 Agent，跳过安装并改用无代理采集。
	InstallActionSkippedAgentless = "skipped_agentless"

	defaultAgentPath = "/usr/local/bin/cma-agent"
	// defaultWindowsAgentPath Windows 目标主机默认安装路径（与 install.ps1 的 InstallDir 一致）。
	defaultWindowsAgentPath = `C:\Program Files\CmaAgent\cma-agent.exe`

	windowsOSCommand = `Get-CimInstance Win32_OperatingSystem | Select-Object Caption,Version,BuildNumber,OSArchitecture,CSName | ConvertTo-Json -Compress`
)

var (
	tokenPattern          = regexp.MustCompile(`^[A-Za-z0-9._-]{16,128}$`)
	serverPattern         = regexp.MustCompile(`^[A-Za-z0-9.:_-]+$`)
	pathPattern           = regexp.MustCompile(`^[A-Za-z0-9/._-]+$`)
	windowsConsolePattern = regexp.MustCompile("^https://[A-Za-z0-9.:_-]+(/[A-Za-z0-9._-]*)*$")
	windowsPathPattern    = regexp.MustCompile(`^[A-Za-z]:\\[A-Za-z0-9. _\\-]+$`)
)

// Credential 节点 vault 解密后的目标主机凭据（仅在内存中使用）。
type Credential struct {
	Type       string
	Username   string
	Secret     []byte
	Passphrase string
}

// CredentialProvider 按别名读取节点 vault 中的凭据。
type CredentialProvider interface {
	Lookup(alias string) (Credential, error)
}

// Options 安装器参数。
type Options struct {
	Credentials CredentialProvider
	// ConsoleURL 目标主机可达的控制台地址（用于下载一键安装脚本与 cma-agent）。
	ConsoleURL string
	// ServerAddr 目标主机可达的采集节点地址 host:8443（写入 Agent 启动参数）。
	ServerAddr string
	// Insecure 仅 Linux 下载时跳过控制台证书校验（仅自签证书私有化部署）。
	Insecure bool
	// AgentPath 目标主机上安装后的 cma-agent 路径，默认 /usr/local/bin/cma-agent。
	AgentPath string
	// SSH 主机密钥校验配置（与无代理采集共用，安全默认拒绝未知主机密钥）。
	SSHKnownHostsPath        string
	SSHInsecureIgnoreHostKey bool
	Now                      func() time.Time
	Logf                     func(format string, args ...any)
	// OpenSession 测试可注入的连接建立实现；为空时按凭据类型选择 SSH 或 WinRM 采集器。
	OpenSession func(ctx context.Context, req executor.Request) (executor.Session, error)
}

func (o Options) normalized() Options {
	if o.AgentPath == "" {
		o.AgentPath = defaultAgentPath
	}
	if o.Now == nil {
		o.Now = time.Now
	}
	if o.Logf == nil {
		o.Logf = log.Printf
	}
	return o
}

// Collector 实现 executor.Collector（method = "agent"）。
type Collector struct {
	opts Options
}

// New 创建 Agent 安装采集器。
func New(opts Options) *Collector {
	return &Collector{opts: opts.normalized()}
}

// Open 按 vault 凭据类型建立目标连接：winrm_password 走 WinRM，其余走 SSH（支持跳板机）。
func (c *Collector) Open(ctx context.Context, req executor.Request) (executor.Session, error) {
	if c.opts.OpenSession != nil {
		return c.opts.OpenSession(ctx, req)
	}
	if c.opts.ServerAddr == "" {
		return nil, executor.ErrAgentAddressMissing
	}
	if c.opts.Credentials == nil {
		return nil, errors.New("agentinstall: credential provider not configured")
	}
	cred, err := c.opts.Credentials.Lookup(req.CredentialAlias)
	if err != nil {
		return nil, fmt.Errorf("agentinstall: lookup credential: %w", err)
	}
	if cred.Type == "winrm_password" {
		wc := windows.New(windows.Options{
			Credentials: windowsCredentialProvider{provider: c.opts.Credentials},
			// WinRM Receive 默认等待 60 秒。安装可跨一次等待，HTTP 响应头超时应长于该窗口。
			DialTimeout: 70 * time.Second,
			Logf:        c.opts.Logf,
		})
		return wc.Open(ctx, req)
	}
	lc := linux.New(linux.Options{
		Credentials:           linuxCredentialProvider{provider: c.opts.Credentials},
		KnownHostsPath:        c.opts.SSHKnownHostsPath,
		InsecureIgnoreHostKey: c.opts.SSHInsecureIgnoreHostKey,
		Logf:                  c.opts.Logf,
	})
	return lc.Open(ctx, req)
}

// Collect 探测目标系统并执行安装与能力探测；不支持的系统的结果写入 AgentInstalls（action=skipped_agentless）。
func (c *Collector) Collect(ctx context.Context, req executor.Request, session executor.Session,
	exec executor.CommandRunner) (executor.CollectResult, error) {
	if exec == nil {
		return executor.CollectResult{}, errors.New("agentinstall: command runner required")
	}
	if session == nil {
		return executor.CollectResult{}, errors.New("agentinstall: session required")
	}
	if strings.EqualFold(session.OS(), "windows") {
		return c.collectWindows(ctx, req, session, exec)
	}
	return c.collectLinux(ctx, req, session, exec)
}

func (c *Collector) collectLinux(ctx context.Context, req executor.Request, session executor.Session,
	exec executor.CommandRunner) (executor.CollectResult, error) {
	unameRes, err := exec.Run(ctx, "uname -a", false)
	if err != nil {
		return executor.CollectResult{}, err
	}
	if unameRes.ExitCode != 0 {
		return executor.CollectResult{}, fmt.Errorf("agentinstall: uname failed: %s",
			strings.TrimSpace(string(unameRes.Stderr)))
	}
	_, arch := parseUnameOutput(string(unameRes.Stdout))
	osName, osVersion := probeLinuxOS(ctx, exec)
	support := agent.CheckOSSupport(osName, osVersion, arch)
	if !support.Supported {
		return executor.CollectResult{AgentInstalls: []executor.AgentInstallReport{{
			TaskID:    req.TaskID,
			Target:    req.Target,
			Action:    InstallActionSkippedAgentless,
			Reason:    support.Reason,
			OSName:    osName,
			OSVersion: osVersion,
			Arch:      arch,
		}}}, nil
	}
	if !tokenPattern.MatchString(req.InstallToken) {
		return executor.CollectResult{}, errors.New("agentinstall: invalid or missing install token")
	}
	installCmd, err := c.buildInstallCommand(req.InstallToken, req.Target)
	if err != nil {
		return executor.CollectResult{}, err
	}
	now := c.opts.Now()
	audit := make([]*nodev1.AuditEntry, 0, 2)
	installRes, err := session.Exec(ctx, installCmd, false)
	audit = append(audit, auditEntry(req, maskToken(installCmd, req.InstallToken), installRes, err, now))
	if err != nil || installRes.ExitCode != 0 {
		return executor.CollectResult{Audits: audit}, commandFailure("Agent 安装", installRes, err)
	}
	capCmd := c.agentPath() + " --capabilities"
	capRes, err := session.Exec(ctx, capCmd, false)
	audit = append(audit, auditEntry(req, capCmd, capRes, err, now))
	if err != nil || capRes.ExitCode != 0 {
		return executor.CollectResult{Audits: audit}, commandFailure("探测 Agent 能力", capRes, err)
	}
	caps, err := agent.ParseCapabilitiesJSON(capRes.Stdout)
	if err != nil {
		return executor.CollectResult{Audits: audit}, err
	}
	decision := agent.PlanInstall(osName, osVersion, arch, &caps)
	return executor.CollectResult{
		AgentInstalls: []executor.AgentInstallReport{{
			TaskID:         req.TaskID,
			Target:         req.Target,
			Action:         InstallActionInstalled,
			OSName:         osName,
			OSVersion:      osVersion,
			Arch:           arch,
			Mode:           decision.Mode,
			Fallback:       decision.Fallback,
			FallbackReason: decision.FallbackReason,
		}},
		Audits: audit,
	}, nil
}

func (c *Collector) collectWindows(ctx context.Context, req executor.Request, session executor.Session,
	exec executor.CommandRunner) (executor.CollectResult, error) {
	res, err := exec.Run(ctx, windowsOSCommand, false)
	if err != nil {
		return executor.CollectResult{}, err
	}
	if res.ExitCode != 0 {
		return executor.CollectResult{}, fmt.Errorf("agentinstall: windows os probe failed: %s",
			strings.TrimSpace(string(res.Stderr)))
	}
	var info struct {
		Caption        string `json:"Caption"`
		Version        string `json:"Version"`
		BuildNumber    string `json:"BuildNumber"`
		OSArchitecture string `json:"OSArchitecture"`
	}
	if err := json.Unmarshal(res.Stdout, &info); err != nil {
		return executor.CollectResult{}, fmt.Errorf("agentinstall: parse windows os info: %w", err)
	}
	arch := windowsArch(info.OSArchitecture)
	support := agent.CheckOSSupport(info.Caption, info.Version, arch)
	if !support.Supported {
		// Windows Server 2008 R2 及更早、32 位系统：跳过安装并回退无代理采集。
		return executor.CollectResult{AgentInstalls: []executor.AgentInstallReport{{
			TaskID:    req.TaskID,
			Target:    req.Target,
			Action:    InstallActionSkippedAgentless,
			Reason:    support.Reason,
			OSName:    info.Caption,
			OSVersion: info.Version,
			Arch:      arch,
		}}}, nil
	}
	if !tokenPattern.MatchString(req.InstallToken) {
		return executor.CollectResult{}, errors.New("agentinstall: invalid or missing install token")
	}
	installCmd, err := c.buildWindowsInstallCommand(req.InstallToken, req.Target)
	if err != nil {
		return executor.CollectResult{}, err
	}
	now := c.opts.Now()
	audit := make([]*nodev1.AuditEntry, 0, 2)
	winrm, ok := session.(interface {
		ExecWithInput(context.Context, string, string) (executor.CommandResult, error)
	})
	if !ok {
		return executor.CollectResult{}, errors.New("WinRM 连接不支持安全输入")
	}
	installRes, execErr := winrm.ExecWithInput(ctx, installCmd, req.InstallToken+"\n")
	audit = append(audit, auditEntry(req, maskToken(installCmd, req.InstallToken), installRes, execErr, now))
	if execErr != nil || installRes.ExitCode != 0 {
		return executor.CollectResult{Audits: audit}, commandFailure("Agent 安装", installRes, execErr)
	}
	capCmd := "& '" + c.windowsAgentPath() + "' --capabilities"
	capRes, capErr := session.Exec(ctx, capCmd, false)
	audit = append(audit, auditEntry(req, capCmd, capRes, capErr, now))
	if capErr != nil || capRes.ExitCode != 0 {
		return executor.CollectResult{Audits: audit}, commandFailure("探测 Agent 能力", capRes, capErr)
	}
	caps, err := agent.ParseCapabilitiesJSON(capRes.Stdout)
	if err != nil || caps.OS != "windows" || caps.Arch != arch || caps.Mode != agent.ModePoll || !caps.Fallback || caps.FallbackReason != agent.WindowsNoEBPFReason || caps.EBPF.Active {
		audit[len(audit)-1].Result = executor.AuditResultError
		return executor.CollectResult{Audits: audit}, errors.New("无法确认 Windows Agent 采集能力")
	}
	decision := agent.PlanInstall(info.Caption, info.Version, arch, &caps)
	return executor.CollectResult{
		AgentInstalls: []executor.AgentInstallReport{{
			TaskID:         req.TaskID,
			Target:         req.Target,
			Action:         InstallActionInstalled,
			OSName:         info.Caption,
			OSVersion:      info.Version,
			Arch:           arch,
			Mode:           decision.Mode,
			Fallback:       decision.Fallback,
			FallbackReason: decision.FallbackReason,
		}},
		Audits: audit,
	}, nil
}

// buildWindowsInstallCommand 按固定模板构造 Windows 安装命令：经 PowerShell 下载 install.ps1 并带参数执行。
// 参数（token/server/console/host-ip）均经正则校验或以单引号包裹且拒绝引号/换行，不接受任意命令拼接。
// 摘要校验使用临时文件 + Get-FileHash -LiteralPath，兼容 Windows Server 2012 R2 的 PowerShell 4.0
// （不使用 Get-FileHash -InputStream），并取响应头数组第一个值与 Java 生成的一键命令保持一致。
func (c *Collector) buildWindowsInstallCommand(token, target string) (string, error) {
	console := strings.TrimRight(strings.TrimSpace(c.opts.ConsoleURL), "/")
	if !windowsConsolePattern.MatchString(console) || !tokenPattern.MatchString(token) {
		return "", errors.New("安装 Windows Agent 需要有效令牌和可信的 HTTPS 控制台地址")
	}
	server := strings.TrimSpace(c.opts.ServerAddr)
	if !serverPattern.MatchString(server) {
		return "", fmt.Errorf("agentinstall: invalid server address %q", c.opts.ServerAddr)
	}
	scriptURL := console + "/api/v1/public/agents/install.ps1"
	var b strings.Builder
	b.WriteString("$ErrorActionPreference='Stop';$ProgressPreference='SilentlyContinue';")
	b.WriteString("[System.Net.ServicePointManager]::SecurityProtocol=[System.Net.SecurityProtocolType]::Tls12;")
	b.WriteString("$r=Invoke-WebRequest -UseBasicParsing -MaximumRedirection 0 -TimeoutSec 30 -Uri '")
	b.WriteString(scriptURL)
	b.WriteString("';$h=$r.Headers['X-Content-SHA256'];if($h -is [array]){$h=$h[0]};")
	b.WriteString("$b=$r.RawContentStream.ToArray();$f=[IO.Path]::GetTempFileName();")
	b.WriteString("try{[IO.File]::WriteAllBytes($f,$b);")
	b.WriteString("if((Get-FileHash -Algorithm SHA256 -LiteralPath $f).Hash -ne $h){throw 'Invalid installer digest'};")
	b.WriteString("& ([scriptblock]::Create([Text.Encoding]::UTF8.GetString($b))) -Token ([Console]::ReadLine()) -Server '")
	b.WriteString(server)
	b.WriteString("' -Console '")
	b.WriteString(console)
	b.WriteString("'")
	if ip := net.ParseIP(strings.TrimSpace(target)); ip != nil {
		b.WriteString(" -HostIP '")
		b.WriteString(ip.String())
		b.WriteString("'")
	}
	b.WriteString(" }finally{Remove-Item -LiteralPath $f -Force -ErrorAction SilentlyContinue}")
	return b.String(), nil
}

// windowsAgentPath 返回 Windows 目标主机上安装后的 cma-agent 路径（默认 C:\\Program Files\\CmaAgent\\cma-agent.exe）。
func (c *Collector) windowsAgentPath() string {
	p := strings.TrimSpace(c.opts.AgentPath)
	if p == "" || p == defaultAgentPath || !windowsPathPattern.MatchString(p) {
		return defaultWindowsAgentPath
	}
	return p
}

func (c *Collector) buildInstallCommand(token, target string) (string, error) {
	console := strings.TrimRight(strings.TrimSpace(c.opts.ConsoleURL), "/")
	if !strings.HasPrefix(console, "http://") && !strings.HasPrefix(console, "https://") {
		return "", fmt.Errorf("agentinstall: invalid console url %q", c.opts.ConsoleURL)
	}
	server := strings.TrimSpace(c.opts.ServerAddr)
	if !serverPattern.MatchString(server) {
		return "", fmt.Errorf("agentinstall: invalid server address %q", c.opts.ServerAddr)
	}
	scriptURL := console + "/api/v1/public/agents/install.sh"
	curlFlags := "-fsSL"
	if c.opts.Insecure {
		curlFlags += " -k"
	}
	cmd := "curl " + curlFlags + " " + shellQuote(scriptURL) + " | bash -s -- --token " + shellQuote(token) +
		" --server " + shellQuote(server) + " --console " + shellQuote(console)
	if ip := net.ParseIP(strings.TrimSpace(target)); ip != nil {
		cmd += " --host-ip " + shellQuote(ip.String())
	}
	if c.opts.Insecure {
		cmd += " --insecure"
	}
	return cmd, nil
}

func (c *Collector) agentPath() string {
	if !pathPattern.MatchString(c.opts.AgentPath) {
		return defaultAgentPath
	}
	return c.opts.AgentPath
}

func shellQuote(s string) string {
	return "'" + strings.ReplaceAll(s, "'", `'\''`) + "'"
}

func maskToken(command, token string) string {
	if token == "" {
		return command
	}
	return strings.ReplaceAll(command, token, "***")
}

func auditEntry(req executor.Request, command string, res executor.CommandResult, err error,
	now time.Time) *nodev1.AuditEntry {
	result := executor.AuditResultOK
	if err != nil || res.ExitCode != 0 {
		result = executor.AuditResultError
	}
	return &nodev1.AuditEntry{
		Host:     req.Target,
		Command:  command,
		Operator: req.Operator,
		Ts:       now.Unix(),
		Result:   result,
	}
}

// 远程输出和传输异常可能回显整条安装命令。只传递固定动作、退出码和结构化原因。
func commandFailure(action string, res executor.CommandResult, err error) error {
	if err != nil {
		return executor.NewFailure(executor.DefaultClassifier{}.Classify(err), errors.New(action+"失败，远程执行异常"))
	}
	return fmt.Errorf("%s失败，退出码 %d", action, res.ExitCode)
}

func probeLinuxOS(ctx context.Context, exec executor.CommandRunner) (string, string) {
	if res, err := exec.Run(ctx, "cat /etc/os-release", false); err == nil && res.ExitCode == 0 {
		if name, version := parseOSRelease(string(res.Stdout)); name != "" {
			return name, version
		}
	}
	if res, err := exec.Run(ctx, "cat /etc/redhat-release", false); err == nil && res.ExitCode == 0 {
		if name, version := parseRedHatRelease(string(res.Stdout)); name != "" {
			return name, version
		}
	}
	return "", ""
}

func parseUnameOutput(output string) (kernel, arch string) {
	fields := strings.Fields(strings.TrimSpace(output))
	if len(fields) >= 3 {
		kernel = fields[2]
	}
	if len(fields) >= 2 {
		arch = fields[len(fields)-2]
	}
	return kernel, arch
}

func parseOSRelease(output string) (string, string) {
	values := map[string]string{}
	for _, line := range strings.Split(output, "\n") {
		key, value, ok := strings.Cut(strings.TrimSpace(line), "=")
		if !ok {
			continue
		}
		values[strings.TrimSpace(key)] = strings.Trim(strings.TrimSpace(value), `"'`)
	}
	name := firstNonEmpty(values["NAME"], values["ID"])
	version := firstNonEmpty(values["VERSION_ID"], values["VERSION"])
	return name, version
}

var redhatReleaseRE = regexp.MustCompile(`(?i)^(.*?)\s+release\s+([0-9][0-9.]*)`)

func parseRedHatRelease(output string) (string, string) {
	line := strings.TrimSpace(output)
	if line == "" {
		return "", ""
	}
	if m := redhatReleaseRE.FindStringSubmatch(line); len(m) == 3 {
		return strings.TrimSpace(m[1]), strings.TrimSpace(m[2])
	}
	fields := strings.Fields(line)
	if len(fields) >= 2 {
		return fields[0], ""
	}
	return line, ""
}

func windowsArch(raw string) string {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "64-bit", "64bit", "64 位", "64位", "x64", "amd64", "x86_64":
		return "x86_64"
	case "32-bit", "32bit", "32 位", "32位", "x86":
		return "i686"
	default:
		return raw
	}
}

func firstNonEmpty(values ...string) string {
	for _, v := range values {
		if strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
	}
	return ""
}

// linuxCredentialProvider 把 vault 凭据适配给 Linux SSH 采集器。
type linuxCredentialProvider struct {
	provider CredentialProvider
}

func (p linuxCredentialProvider) Lookup(alias string) (linux.Credential, error) {
	cred, err := p.provider.Lookup(alias)
	if err != nil {
		return linux.Credential{}, err
	}
	return linux.Credential{
		Type:       cred.Type,
		Username:   cred.Username,
		Secret:     cred.Secret,
		Passphrase: cred.Passphrase,
	}, nil
}

// windowsCredentialProvider 把 vault 凭据适配给 Windows WinRM 采集器。
type windowsCredentialProvider struct {
	provider CredentialProvider
}

func (p windowsCredentialProvider) Lookup(alias string) (windows.Credential, error) {
	cred, err := p.provider.Lookup(alias)
	if err != nil {
		return windows.Credential{}, err
	}
	return windows.Credential{Type: cred.Type, Username: cred.Username, Secret: cred.Secret}, nil
}
