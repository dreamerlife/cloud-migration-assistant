// 轻量 Agent（PRD D-03）：CPU ≤ 2%、内存 ≤ 100 MB，10 秒性能采样，
// 短连接采集通过 /proc/net + sock_diag 1 秒轮询，内核 ≥ 4.18 启用 eBPF 补充；
// 支持 mTLS 上报到采集节点 TCP 8443（AgentService.Report）、有界缓冲与远程 stop/uninstall。
package main

import (
	"bufio"
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"net"
	"os"
	"os/signal"
	"path/filepath"
	"runtime/pprof"
	"strings"
	"sync"
	"syscall"
	"time"

	"cma/node/internal/collectors/agent"
	nodev1 "cma/node/internal/pb/nodev1"
)

type summary struct {
	StartedAt       string             `json:"started_at"`
	EndedAt         string             `json:"ended_at"`
	DurationSeconds float64            `json:"duration_seconds"`
	Collector       string             `json:"collector"`
	Config          agent.Config       `json:"config"`
	Capabilities    agent.Capabilities `json:"capabilities"`
	Stats           agent.Stats        `json:"stats"`
	EventsFile      string             `json:"events_file,omitempty"`
	EventsWritten   int                `json:"events_written"`
	RecordsRetained int                `json:"records_retained"`
	ReportsSent     uint64             `json:"reports_sent,omitempty"`
	ReportsDropped  uint64             `json:"reports_dropped,omitempty"`
}

func main() {
	collectorAddr := flag.String("collector", "", "采集节点地址 host:8443")
	hostIP := flag.String("host-ip", "", "本机上报标识 IP（空则自动探测本机非回环 IPv4/IPv6，无法探测时退回 hostname）")
	tlsEnabled := flag.Bool("tls", false, "启用 mTLS 连接采集节点")
	tlsCert := flag.String("tls-cert", "", "mTLS 客户端证书路径")
	tlsKey := flag.String("tls-key", "", "mTLS 客户端私钥路径")
	tlsCA := flag.String("tls-ca", "", "mTLS CA 证书路径")
	tlsServerName := flag.String("tls-server-name", "", "mTLS 服务端名称校验")
	maxQueue := flag.Int("max-queue", 512, "上报有界缓冲队列最大批次数（防 OOM）")
	workDir := flag.String("work-dir", "", "Agent 工作目录（证书与数据，远程 uninstall 清理）")
	configDir := flag.String("config-dir", "", "Agent 配置目录（证书/私钥/安装令牌，远程 uninstall 清理，可空）")
	tokenFile := flag.String("token-file", "", "安装令牌文件路径（T3-02 安装脚本写入，T3-03 用于换取 Agent 证书）")
	serviceUnit := flag.String("service-unit", "", "systemd 服务单元文件路径（远程 uninstall 清理，可空）")
	installService := flag.Bool("install-service", false, "注册为 Windows 服务 CmaAgent（仅 Windows，需管理员；其余参数一并写入服务启动命令）")
	uninstallService := flag.Bool("uninstall-service", false, "停止并删除 Windows 服务 CmaAgent（仅 Windows，需管理员）")
	configInterval := flag.Duration("config-interval", 5*time.Minute, "本机配置项（PRD 3.2.1）采集上报间隔，0 表示关闭")
	diskPath := flag.String("disk-path", "", "磁盘使用率采样位置（空则 Linux/darwin 为 /，Windows 为 C:\\）")
	interval := flag.Duration("interval", 10*time.Second, "性能采样间隔")
	pollInterval := flag.Duration("poll-interval", time.Second, "连接轮询间隔")
	enableEBPF := flag.Bool("enable-ebpf", true, "内核 >= 4.18 时尝试启用 eBPF 短连接补充（失败自动回退轮询）")
	disableSockDiag := flag.Bool("disable-sock-diag", false, "禁用 netlink sock_diag（仅用 /proc/net）")
	cpuLimit := flag.Float64("cpu-limit", 2.0, "CPU 自限百分比（100 = 1 核）")
	memLimitMB := flag.Int("memory-limit-mb", 100, "内存上限 MB（GOMEMLIMIT 软限制）")
	shortThreshold := flag.Duration("short-conn-threshold", 5*time.Second, "短连接判定阈值")
	dedupeWindow := flag.Duration("dedupe-window", 5*time.Second, "轮询与 eBPF 事件去重窗口")
	retention := flag.Duration("retention", 60*time.Second, "已关闭连接记录保留时长")
	procNetDir := flag.String("proc-net-dir", "/proc/net", "/proc/net 目录（实验/测试用）")
	capabilities := flag.Bool("capabilities", false, "仅探测并输出能力 JSON 后退出（自测用）")
	duration := flag.Duration("duration", 0, "最长运行时间，0 表示直到收到信号（自测/验证用）")
	eventsOut := flag.String("events-out", "", "采集事件 JSONL 输出路径（自测/验证用）")
	summaryOut := flag.String("summary-out", "", "退出时汇总 JSON 输出路径（自测/验证用）")
	cpuProfile := flag.String("cpuprofile", "", "CPU profile 输出路径（调试用）")
	flag.Parse()

	if *installService || *uninstallService {
		runServiceCommand(*installService)
		return
	}

	cfg := agent.DefaultConfig()
	cfg.PollInterval = *pollInterval
	cfg.SampleInterval = *interval
	cfg.ShortConnThreshold = *shortThreshold
	cfg.DedupeWindow = *dedupeWindow
	cfg.Retention = *retention
	cfg.ProcNetDir = *procNetDir
	cfg.DisableEBPF = !*enableEBPF
	cfg.DisableSockDiag = *disableSockDiag
	cfg.CPULimitPercent = *cpuLimit
	cfg.MemoryLimitMB = *memLimitMB

	c := agent.NewCollector(cfg)

	if *capabilities {
		caps := c.ProbeCapabilities()
		b, err := json.MarshalIndent(caps, "", "  ")
		if err != nil {
			log.Fatalf("marshal capabilities: %v", err)
		}
		fmt.Println(string(b))
		return
	}
	if *collectorAddr == "" && *eventsOut == "" && *summaryOut == "" {
		log.Fatal("--collector is required")
	}

	hostName, _ := os.Hostname()
	reportHost := strings.TrimSpace(*hostIP)
	if reportHost == "" {
		reportHost = detectHostIP()
		if reportHost == "" {
			log.Printf("agent: no non-loopback IP detected, falling back to hostname %q; pass --host-ip explicitly", hostName)
			reportHost = hostName
		}
	} else if net.ParseIP(reportHost) == nil {
		log.Printf("agent: --host-ip %q is not an IP literal; metrics and host matching require an IP", reportHost)
	}

	installToken := ""
	if *tokenFile != "" {
		data, err := os.ReadFile(*tokenFile)
		if err != nil {
			log.Fatalf("read token file: %v", err)
		}
		installToken = strings.TrimSpace(string(data))
		if installToken == "" {
			log.Fatalf("token file is empty: %s", *tokenFile)
		}
		log.Printf("agent: install token loaded from %s", *tokenFile)
	}

	var eventsFile *os.File
	var eventsBuf *bufio.Writer
	var eventsEnc *json.Encoder
	var eventsMu sync.Mutex
	eventsWritten := 0
	if *eventsOut != "" {
		f, err := os.Create(*eventsOut)
		if err != nil {
			log.Fatalf("create events file: %v", err)
		}
		eventsFile = f
		eventsBuf = bufio.NewWriterSize(f, 64*1024)
		eventsEnc = json.NewEncoder(eventsBuf)
		defer func() { _ = f.Close() }()
		c.SetEventSink(func(ev agent.Event) {
			eventsMu.Lock()
			defer eventsMu.Unlock()
			if err := eventsEnc.Encode(ev); err != nil {
				log.Printf("write event: %v", err)
				return
			}
			eventsWritten++
		})
	}

	if *cpuProfile != "" {
		f, err := os.Create(*cpuProfile)
		if err != nil {
			log.Fatalf("create cpuprofile: %v", err)
		}
		if err := pprof.StartCPUProfile(f); err != nil {
			log.Fatalf("start cpuprofile: %v", err)
		}
		defer func() {
			pprof.StopCPUProfile()
			_ = f.Close()
		}()
	}

	baseCtx, stopSignals := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stopSignals()
	ctx, cancel := context.WithCancel(baseCtx)
	defer cancel()
	if *duration > 0 {
		var cancelTimeout context.CancelFunc
		ctx, cancelTimeout = context.WithTimeout(ctx, *duration)
		defer cancelTimeout()
	}

	// Windows 服务模式：由 SCM 启动时通过 svc.Run 接收 Stop/Shutdown 并取消运行上下文。
	runningAsService := agent.IsWindowsService()
	if runningAsService {
		serviceDone := make(chan struct{})
		exited := make(chan struct{})
		defer func() { close(serviceDone); <-exited }()
		go func() {
			defer close(exited)
			if err := agent.RunAsWindowsService(agent.WindowsServiceName, cancel, serviceDone); err != nil {
				log.Printf("agent: run as windows service: %v", err)
				cancel()
			}
		}()
	}
	windowsService := ""
	binDir := ""
	if runningAsService {
		windowsService = agent.WindowsServiceName
		if exe, err := os.Executable(); err == nil {
			binDir = filepath.Dir(exe)
		} else {
			log.Printf("agent: resolve executable for program directory: %v", err)
		}
	}

	ctrl := &agent.ControlHandler{
		WorkDir:            *workDir,
		ConfigDir:          *configDir,
		BinDir:             binDir,
		ServiceUnit:        *serviceUnit,
		WindowsServiceName: windowsService,
		OnStop:             func() { cancel() },
	}

	// 本次安装的实例标识：随每份上报携带，控制指令按实例隔离；远程卸载删除工作目录中的
	// instance 文件，重新安装后生成新标识，旧指令不会误作用于新实例。
	instanceID := loadOrCreateInstanceID(*workDir)

	var reporter *agent.Reporter
	var reportSignal chan struct{}
	notify := func() {}
	if *collectorAddr != "" {
		reportSignal = make(chan struct{}, 1)
		notify = func() {
			select {
			case reportSignal <- struct{}{}:
			default:
			}
		}
		reporter = agent.NewReporter(agent.ReporterConfig{
			Addr:         *collectorAddr,
			HostIP:       reportHost,
			TLSEnabled:   *tlsEnabled,
			TLSCertFile:  *tlsCert,
			TLSKeyFile:   *tlsKey,
			TLSCAFile:    *tlsCA,
			ServerName:   *tlsServerName,
			MaxQueue:     *maxQueue,
			InstallToken: installToken,
			InstanceID:   instanceID,
		}, ctrl)
	}

	if err := agent.ApplyProcessBudget(c.Config()); err != nil {
		log.Fatalf("agent: apply resource budget: %v", err)
	}
	started := time.Now()
	runErrCh := make(chan error, 1)
	go func() { runErrCh <- c.Run(ctx) }()

	// 等待采集器完成能力探测（Run 在进入循环前写入 capabilities）。
	runReturned := false
	var runErr error
	for deadline := time.Now().Add(2 * time.Second); time.Now().Before(deadline); {
		if c.Capabilities().OS != "" {
			break
		}
		select {
		case runErr = <-runErrCh:
			runReturned = true
			deadline = time.Now()
		case <-ctx.Done():
			deadline = time.Now()
		case <-time.After(10 * time.Millisecond):
		}
	}
	caps := c.Capabilities()

	if *tlsEnabled {
		if *tlsCert == "" || *tlsKey == "" || *tlsCA == "" {
			log.Fatal("--tls requires --tls-cert, --tls-key and --tls-ca")
		}
		enrollCfg := agent.EnrollConfig{
			Addr:     *collectorAddr,
			CAFile:   *tlsCA,
			CertFile: *tlsCert,
			KeyFile:  *tlsKey,
			HostIP:   reportHost,
			Hostname: hostName,
			Token:    installToken,
			Now:      time.Now,
		}
		if err := waitForAgentCertificate(ctx, enrollCfg); err != nil && ctx.Err() == nil {
			log.Fatalf("agent: enroll certificate: %v", err)
		}
	}

	procRoot := filepath.Dir(cfg.ProcNetDir)
	platformSampler := agent.NewPlatformMetricSampler(cfg.ProcNetDir)
	connFilter := agent.NewConnectionFilter()
	sampleOnce := func() {
		now := time.Now()
		samples, err := platformSampler.Sample(now, *diskPath)
		if err != nil {
			log.Printf("agent: sample metrics: %v", err)
		}
		records := connFilter.Select(c.Records())
		conns := agent.ToProtoConnections(reportHost, records, procRoot)
		if reporter == nil || (len(samples) == 0 && len(conns) == 0) {
			return
		}
		reporter.Enqueue(&nodev1.AgentReport{
			HostIp:      reportHost,
			Metrics:     agent.ToProtoMetrics(reportHost, samples),
			Connections: conns,
			CollectedAt: now.Unix(),
		})
		notify()
	}

	var workers sync.WaitGroup
	if !runReturned && runErr == nil {
		workers.Go(func() {
			sampleOnce()
			ticker := time.NewTicker(cfg.SampleInterval)
			defer ticker.Stop()
			for {
				select {
				case <-ctx.Done():
					return
				case <-ticker.C:
					sampleOnce()
				}
			}
		})

		if reporter != nil && *configInterval > 0 {
			workers.Go(func() {
				collectConfig := func() {
					payload, err := c.CollectHostPayload(ctx, reportHost, time.Now().UTC(),
						agent.LocalCommandRunner{})
					if err != nil {
						if ctx.Err() == nil {
							log.Printf("agent: collect host config: %v", err)
						}
						return
					}
					reporter.Enqueue(&nodev1.AgentReport{
						HostIp:          reportHost,
						HostPayloadJson: payload,
						CollectedAt:     time.Now().Unix(),
					})
					notify()
				}
				// 单协程串行调度：上一轮配置采集（含 CPU 节流拉长的执行时间）结束后才进入下一轮，
				// 不与采样或下一轮配置重叠；首轮错峰启动，避免与首次建连/采样同时产生 CPU 峰值。
				interval := *configInterval
				initial := 5 * time.Second
				if initial > interval {
					initial = interval
				}
				timer := time.NewTimer(initial)
				defer timer.Stop()
				for {
					select {
					case <-ctx.Done():
						return
					case <-timer.C:
						started := time.Now()
						collectConfig()
						wait := interval - time.Since(started)
						if wait < 0 {
							wait = 0
						}
						timer.Reset(wait)
					}
				}
			})
		}

		if reporter != nil {
			workers.Go(func() {
				online := false
				backoff := time.Second
				for {
					if ctx.Err() != nil {
						return
					}
					if err := reporter.FlushOnce(ctx, caps); err != nil {
						if ctx.Err() != nil {
							return
						}
						log.Printf("agent: report failed: %v (retry in %s)", err, backoff)
						select {
						case <-ctx.Done():
							return
						case <-time.After(backoff):
						}
						backoff *= 2
						if backoff > 30*time.Second {
							backoff = 30 * time.Second
						}
						continue
					}
					if runningAsService && !online && ctx.Err() == nil && reporter.Sent() > 0 && *workDir != "" {
						if err := os.WriteFile(filepath.Join(*workDir, "online"), []byte(fmt.Sprint(os.Getpid())), 0600); err != nil {
							log.Printf("agent: write online marker: %v", err)
						} else {
							online = true
						}
					}
					backoff = time.Second
					select {
					case <-ctx.Done():
						return
					case <-reportSignal:
					case <-time.After(time.Second):
					}
				}
			})
		}
	}

	if !runReturned {
		runErr = <-runErrCh
	}
	unexpectedExit := runErr != nil && ctx.Err() == nil
	cancel()
	workers.Wait()
	ended := time.Now()

	if eventsFile != nil {
		eventsMu.Lock()
		if err := eventsBuf.Flush(); err != nil {
			log.Printf("flush events file: %v", err)
		}
		if err := eventsFile.Sync(); err != nil {
			log.Printf("sync events file: %v", err)
		}
		eventsMu.Unlock()
	}

	sum := summary{
		StartedAt:       started.UTC().Format(time.RFC3339Nano),
		EndedAt:         ended.UTC().Format(time.RFC3339Nano),
		DurationSeconds: ended.Sub(started).Seconds(),
		Collector:       *collectorAddr,
		Config:          c.Config(),
		Capabilities:    c.Capabilities(),
		Stats:           c.Stats(),
		EventsFile:      *eventsOut,
		EventsWritten:   eventsWritten,
		RecordsRetained: len(c.Records()),
	}
	if reporter != nil {
		sum.ReportsSent = reporter.Sent()
		sum.ReportsDropped = reporter.Dropped()
	}
	b, err := json.MarshalIndent(sum, "", "  ")
	if err != nil {
		log.Fatalf("marshal summary: %v", err)
	}
	if *summaryOut != "" {
		if err := os.WriteFile(*summaryOut, append(b, '\n'), 0o644); err != nil {
			log.Fatalf("write summary: %v", err)
		}
	} else {
		fmt.Println(string(b))
	}
	if unexpectedExit {
		log.Fatalf("collector run: %v", runErr)
	}
	log.Printf("agent collector stopped mode=%s events=%d stats.new=%d captured_records=%d reports_sent=%d",
		sum.Capabilities.Mode, eventsWritten, sum.Stats.NewConnections, sum.RecordsRetained, sum.ReportsSent)
}

// runServiceCommand 处理 --install-service / --uninstall-service（仅 Windows 支持，其他平台返回错误）。
func runServiceCommand(install bool) {
	if install {
		exe, err := os.Executable()
		if err != nil {
			log.Fatalf("resolve executable: %v", err)
		}
		if err := agent.InstallWindowsService(exe, stripServiceFlags(os.Args[1:])); err != nil {
			log.Fatalf("install windows service: %v", err)
		}
		fmt.Printf("service %s installed (start with: sc start %s)\n", agent.WindowsServiceName, agent.WindowsServiceName)
		return
	}
	if err := agent.UninstallWindowsService(); err != nil {
		log.Fatalf("uninstall windows service: %v", err)
	}
	fmt.Printf("service %s uninstalled\n", agent.WindowsServiceName)
}

// stripServiceFlags 从服务启动参数中剔除安装/卸载控制标志（原样保留其余参数）。
func stripServiceFlags(args []string) []string {
	out := make([]string, 0, len(args))
	for _, a := range args {
		name := a
		if i := strings.IndexByte(name, '='); i >= 0 {
			name = name[:i]
		}
		switch name {
		case "--install-service", "-install-service", "--uninstall-service", "-uninstall-service":
			continue
		}
		out = append(out, a)
	}
	return out
}

// detectHostIP 探测本机非回环地址（优先 IPv4，其次全局 IPv6）；探测不到返回空串。
// 仅使用处于 Up 状态且非 Loopback 的网卡；Windows 下额外跳过 Loopback / isatap / Teredo 等虚拟或隧道网卡。
func detectHostIP() string {
	ifaces, err := net.Interfaces()
	if err != nil {
		return ""
	}
	var ipv6 string
	for _, iface := range ifaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		if isVirtualInterfaceName(iface.Name) {
			continue
		}
		addrs, err := iface.Addrs()
		if err != nil {
			continue
		}
		for _, addr := range addrs {
			var ip net.IP
			switch v := addr.(type) {
			case *net.IPNet:
				ip = v.IP
			case *net.IPAddr:
				ip = v.IP
			default:
				continue
			}
			if ip == nil || ip.IsLoopback() || ip.IsUnspecified() || ip.IsLinkLocalUnicast() ||
				ip.IsLinkLocalMulticast() || ip.IsMulticast() {
				continue
			}
			if v4 := ip.To4(); v4 != nil {
				return v4.String()
			}
			if ipv6 == "" && ip.IsGlobalUnicast() {
				ipv6 = ip.String()
			}
		}
	}
	return ipv6
}

// isVirtualInterfaceName 判断 Windows 常见虚拟或隧道网卡名（Loopback / isatap / Teredo），不参与默认 IP 探测。
func isVirtualInterfaceName(name string) bool {
	n := strings.ToLower(name)
	return strings.Contains(n, "loopback") || strings.Contains(n, "isatap") ||
		strings.Contains(n, "teredo") || strings.Contains(n, "pseudo-interface")
}

// waitForAgentCertificate 用安装令牌向采集节点换取客户端证书（T3-03），失败按指数退避重试直到成功或上下文取消。
func waitForAgentCertificate(ctx context.Context, cfg agent.EnrollConfig) error {
	backoff := 5 * time.Second
	for {
		err := agent.EnsureCertificate(ctx, cfg)
		if err == nil {
			log.Printf("agent: client certificate ready (%s)", cfg.CertFile)
			return nil
		}
		if ctx.Err() != nil {
			return ctx.Err()
		}
		log.Printf("agent: enroll certificate failed: %v (retry in %s)", err, backoff)
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(backoff):
		}
		if backoff < 30*time.Second {
			backoff *= 2
			if backoff > 30*time.Second {
				backoff = 30 * time.Second
			}
		}
	}
}
