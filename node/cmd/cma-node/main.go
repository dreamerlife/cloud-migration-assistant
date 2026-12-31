// 采集节点 / 迁移执行节点（架构 4.3、4.4）
package main

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"flag"
	"fmt"
	"log"
	"net"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"

	"syscall"
	"time"

	"cma/node/internal/aggregator"
	"cma/node/internal/buffer"
	"cma/node/internal/collectors/agent"
	"cma/node/internal/collectors/agentinstall"
	"cma/node/internal/collectors/cloud"
	"cma/node/internal/collectors/cloud/aliyun"
	"cma/node/internal/collectors/cloud/ctyun"
	"cma/node/internal/collectors/cloud/huawei"
	"cma/node/internal/collectors/cloud/tencent"
	"cma/node/internal/collectors/linux"
	"cma/node/internal/collectors/windows"
	"cma/node/internal/config"
	"cma/node/internal/credentials"
	"cma/node/internal/executor"
	nodev1 "cma/node/internal/pb/nodev1"
	"cma/node/internal/perfsampler"
	"cma/node/internal/register"
	"cma/node/internal/session"
	"cma/node/internal/vault"
)

func main() {
	if len(os.Args) > 1 && os.Args[1] == "register" {
		os.Exit(runRegister(os.Args[2:]))
	}
	if len(os.Args) > 1 && os.Args[1] == "trust-ssh" {
		if err := runTrustSSH(os.Args[2:]); err != nil {
			log.Fatal(err)
		}
		return
	}
	runSession(os.Args[1:])
}

// runSession 启动与控制台的长连接（默认命令），并把本地上报队列接入会话（T1-10）。
func runSession(args []string) {
	fs := flag.NewFlagSet("cma-node", flag.ExitOnError)
	mode := fs.String("mode", "collect", "collect | migrate")
	cfgPath := fs.String("config", "/etc/cma/node.yaml", "配置文件")
	_ = fs.Parse(args)

	if *mode != "collect" && *mode != "migrate" {
		log.Fatalf("unknown mode: %s", *mode)
	}
	cfg, err := config.Load(*cfgPath)
	if err != nil {
		log.Fatalf("load config: %v", err)
	}

	if *mode == "collect" {
		if cfg.SSHKnownHosts == config.DefaultKnownHosts(*cfgPath) {
			if err := config.EnsureKnownHosts(cfg.SSHKnownHosts); err != nil {
				log.Printf("无法初始化 SSH 主机信任文件: %v", err)
			}
		}
		cfg.PrepareAgentAddress(context.Background())
		if cfg.AgentAdvertiseAddr == "" && cfg.AgentListen != "" && !strings.EqualFold(cfg.AgentListen, "off") {
			log.Print("无法确定 Agent 接入地址，请配置 agent_advertise_addr")
		}
	} else {
		cfg.AgentAdvertiseAddr = ""
	}

	// drainWake 唤醒上报队列续传协程：握手成功与业务入队（任务结果上报）都会触发，
	// 保证在线期间新产生的 TaskEvent / HostBatch 等立即发送，而不是等到下一次重连（T2-07）。
	drainWake := make(chan struct{}, 1)
	wakeDrain := func() {
		select {
		case drainWake <- struct{}{}:
		default:
		}
	}
	queue, err := buffer.Open(cfg.DataDir, buffer.Options{
		Logf:      log.Printf,
		OnEnqueue: func(uint64) { wakeDrain() },
	})
	if err != nil {
		log.Fatalf("open upload queue: %v", err)
	}
	defer func() { _ = queue.Close() }()
	// 启动即丢弃超过保留时长的消息，断连期间过期的数据不等到重连才清理。
	if _, err := queue.PurgeExpired(); err != nil {
		log.Printf("upload queue: purge expired: %v", err)
	}
	if stats, err := queue.Stats(); err == nil {
		log.Printf("upload queue: %d pending, last seq %d, %d dropped",
			stats.Pending, stats.LastSeq, stats.DroppedTotal)
	}

	credentialStore, err := vault.OpenStore(filepath.Join(cfg.DataDir, "vault"))
	if err != nil {
		log.Fatalf("open credential vault: %v", err)
	}
	credentialService := credentials.NewService(credentialStore)

	// 采集器路由：ssh 由 Linux 采集器处理（T2-03），winrm 由 T2-05 注册；结果经 queue 入队上报
	collectorRouter := executor.NewRouter()
	collectorRouter.Register("ssh", linux.New(linux.Options{
		Credentials:           linuxCredentialProvider{service: credentialService},
		KnownHostsPath:        cfg.SSHKnownHosts,
		InsecureIgnoreHostKey: cfg.SSHInsecureIgnoreHostKey,
		Logf:                  log.Printf,
	}))
	collectorRouter.Register("winrm", windows.New(windows.Options{
		Credentials: windowsCredentialProvider{service: credentialService},
		Logf:        log.Printf,
	}))
	// Agent 批量安装（T3-02）：按凭据类型经 SSH/WinRM 探测目标系统并执行一键安装脚本与能力探测
	collectorRouter.Register("agent", agentinstall.New(agentInstallOptions(cfg, credentialService)))
	// 云 API 同步（T3-04）：复用 T0-10 aliyun.Provider（T3-05~T3-07 可继续注册 huawei/tencent/ctyun）
	collectorRouter.Register("cloud_api", cloud.NewSyncCollector(cloud.SyncOptions{
		Credentials: cloudCredentialProvider{service: credentialService},
		Factories: map[cloud.ProviderKind]cloud.ProviderFactory{
			cloud.ProviderCtyun: func(creds cloud.Credentials, opts cloud.Options) (cloud.Provider, error) {
				return ctyun.New(creds, opts)
			},
			cloud.ProviderTencent: func(creds cloud.Credentials, opts cloud.Options) (cloud.Provider, error) {
				return tencent.New(creds, opts)
			},
			cloud.ProviderHuawei: func(creds cloud.Credentials, opts cloud.Options) (cloud.Provider, error) {
				return huawei.New(creds, opts)
			},
			cloud.ProviderAliyun: func(creds cloud.Credentials, opts cloud.Options) (cloud.Provider, error) {
				return aliyun.New(creds, opts)
			},
		},
		Logf: log.Printf,
	}))
	taskExecutor := executor.New(collectorRouter, queue, executor.Options{Checkpoints: queue, Logf: log.Printf})
	taskManager := executor.NewManager(taskExecutor)

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	// 指标预聚合（T3-11、A-03）：mode=collect 顶层共享实例，不依赖 Agent 8443 服务是否启用；
	// 10s/60s 原始样本聚合成 1 分钟 avg/max，按 ≤5000 点经 queue 上报。
	var metricAgg *aggregator.Aggregator
	var aggDone chan struct{}
	if *mode == "collect" {
		metricAgg = aggregator.New(aggregator.Options{
			Enqueuer: queue,
			Store:    queueAggregatorStore{queue: queue},
			Logf:     log.Printf,
		})
		aggDone = make(chan struct{})
		go func() {
			defer close(aggDone)
			metricAgg.Run(ctx)
		}()
	}

	// 无代理 60 秒持续采样调度（A-03）：复用节点 upload.db 持久化作业，经共享聚合器上报指标。
	var perfScheduler *perfsampler.Scheduler
	var perfDone chan struct{}
	if *mode == "collect" {
		var metricsSink perfsampler.MetricSink
		if metricAgg != nil {
			metricsSink = metricAgg
		}
		scheduler, perfErr := perfsampler.New(perfsampler.Options{
			Store:       queuePerfJobStore{queue: queue},
			Opener:      collectorRouter,
			Credentials: credentialVersionChecker{service: credentialService},
			Metrics:     metricsSink,
			Enqueuer:    queue,
			Logf:        log.Printf,
		})
		if perfErr != nil {
			log.Fatalf("perfsampler: %v", perfErr)
		}
		perfScheduler = scheduler
	}

	// 单一续传协程：握手成功或业务消息入队时唤醒，仅在会话已连接时续传；
	// 发送失败（连接断开）立即返回，等待下次 OnReady 唤醒，避免并发续传与重复发送。
	var sessionReady atomic.Bool
	enroller := newAgentEnroller()
	var agentSrv *agent.AgentServer
	var s *session.Session
	s = session.NewWithOptions(cfg, *mode, session.Options{
		SeqSource:        queue,
		SupportsSampling: *mode == "collect",
		OnMessage: func(msg *nodev1.ConsoleMessage) {
			enroller.HandleMessage(msg)
			if resp := credentialService.Handle(msg); resp != nil {
				if err := s.SendControl(resp); err != nil {
					log.Printf("credentials: send response: %v", err)
				}
			}
			if control := msg.GetAgentControlRequest(); control != nil {
				handleAgentControlRequest(queue, agentSrv, control)
			}
			if body, ok := msg.GetBody().(*nodev1.ConsoleMessage_CollectTask); ok {
				task := executor.FromProto(body.CollectTask)
				if !taskManager.Start(task) {
					log.Printf("executor: task %q rejected (empty id or already running)", task.TaskID)
				}
			}
			if control := msg.GetTaskControl(); control != nil {
				switch control.GetAction() {
				case "cancel":
					if !taskManager.Cancel(control.GetTaskId()) {
						log.Printf("executor: cancel task %s: not running", control.GetTaskId())
					}
				case "start_sampling":
					if perfScheduler != nil {
						perfScheduler.HandleStart(control.GetSampling(), control.GetTaskId())
					}
				case "stop_sampling":
					if perfScheduler != nil && control.GetSampling() != nil {
						perfScheduler.HandleStop(control.GetSampling().GetSamplingId(),
							control.GetSampling().GetRevision(), control.GetSampling().GetStopReason())
					}
				}
			}
		},
		OnReady: func(protocol string) {
			log.Printf("session: connected to %s (protocol %s)", cfg.ConsoleAddr, protocol)
			sessionReady.Store(true)
			wakeDrain()
		},
		OnDisconnect: func(err error) {
			sessionReady.Store(false)
		},
		OnAck: func(seq uint64) {
			if _, err := queue.Ack(seq); err != nil {
				log.Printf("upload queue: acknowledge %d: %v", seq, err)
			}
		},
	})
	enroller.setSession(s)
	if perfScheduler != nil {
		perfDone = make(chan struct{})
		go func() {
			defer close(perfDone)
			perfScheduler.Run(ctx)
		}()
	}
	go func() {
		for {
			select {
			case <-ctx.Done():
				return
			case <-drainWake:
				if !sessionReady.Load() {
					continue
				}
				sent, err := queue.Drain(ctx, s)
				switch {
				case errors.Is(err, context.Canceled):
				case err != nil:
					log.Printf("upload queue: drain stopped after %d message(s): %v", sent, err)
				case sent > 0:
					log.Printf("upload queue: drained %d message(s)", sent)
				}
			}
		}
	}()
	var agentGRPCStop func()
	if *mode == "collect" && strings.TrimSpace(cfg.AgentListen) != "" && strings.ToLower(strings.TrimSpace(cfg.AgentListen)) != "off" {
		certFile := firstNonEmpty(cfg.AgentTLSCert, cfg.CertFile)
		keyFile := firstNonEmpty(cfg.AgentTLSKey, cfg.KeyFile)
		caFile := firstNonEmpty(cfg.AgentTLSCA, cfg.CAFile)
		if strings.TrimSpace(certFile) != "" && strings.TrimSpace(keyFile) != "" && strings.TrimSpace(caFile) != "" {
			agentTLS, err := agent.BuildAgentServerTLSConfig(certFile, keyFile, caFile)
			if err != nil {
				log.Printf("agent server: tls disabled (%v)", err)
			} else {
				gs, srv, lis, err := agent.StartAgentGRPCServer(cfg.AgentListen, agentTLS, agent.AgentServerOptions{
					Reporter:              queue,
					MetricSink:            metricAgg,
					MetricSinkOwnsEnqueue: true,
					Enroller:              enroller,
					Logf:                  log.Printf,
				})
				if err != nil {
					log.Printf("agent server: listen %s failed: %v", cfg.AgentListen, err)
				} else {
					agentSrv = srv
					log.Printf("agent server: listening on %s (mTLS)", lis.Addr())
					go func() {
						if err := gs.Serve(lis); err != nil {
							log.Printf("agent server: stopped: %v", err)
						}
					}()
					agentGRPCStop = gs.GracefulStop
				}
			}
		} else {
			log.Printf("agent server: skipped (cert/key/ca not configured for mTLS on %s)", cfg.AgentListen)
		}
	}
	go s.Run()

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGINT, syscall.SIGTERM)
	<-sig
	// 停机顺序：先停止采样新调度并收束在途工作，再停止 Agent 服务、取消上下文触发聚合 FlushAll，
	// 最后等待任务管理器与会话退出（队列在函数返回后关闭，保证 FlushAll 入队成功）。
	if perfScheduler != nil {
		perfScheduler.Close()
	}
	if agentGRPCStop != nil {
		agentGRPCStop()
	}
	cancel()
	if perfDone != nil {
		<-perfDone
	}
	if aggDone != nil {
		<-aggDone
	}
	taskManager.Close()
	s.Close()
	s.Wait()
}

// queuePerfJobStore 把 upload.db 的 perf_sampler_job 表适配为 perfsampler.JobStore。
type queuePerfJobStore struct {
	queue *buffer.Queue
}

func (s queuePerfJobStore) LoadJobs() ([]perfsampler.StoredJob, error) {
	records, err := s.queue.LoadPerfSamplerJobs()
	if err != nil {
		return nil, err
	}
	out := make([]perfsampler.StoredJob, 0, len(records))
	for _, record := range records {
		out = append(out, perfsampler.StoredJob{
			SamplingID: record.SamplingID, Payload: record.Payload, UpdatedAt: record.UpdatedAt,
		})
	}
	return out, nil
}

func (s queuePerfJobStore) SaveJob(job perfsampler.StoredJob) error {
	return s.queue.SavePerfSamplerJob(job.SamplingID, job.Payload, job.UpdatedAt)
}

func (s queuePerfJobStore) DeleteJob(samplingID string) error {
	return s.queue.DeletePerfSamplerJob(samplingID)
}

// credentialVersionChecker 校验采样作业绑定的凭据版本与节点 vault 当前版本一致。
type credentialVersionChecker struct {
	service *credentials.Service
}

func (c credentialVersionChecker) Version(alias string) (string, error) {
	cred, err := c.service.Lookup(alias)
	if err != nil {
		return "", err
	}
	return cred.Version, nil
}

// linuxCredentialProvider 把节点 vault 中的凭据适配给 Linux SSH 采集器（T2-03）。
type linuxCredentialProvider struct {
	service *credentials.Service
}

func (p linuxCredentialProvider) Lookup(alias string) (linux.Credential, error) {
	cred, err := p.service.Lookup(alias)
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

// windowsCredentialProvider 把节点 vault 中的凭据适配给 Windows WinRM 采集器（T2-05）。
type windowsCredentialProvider struct {
	service *credentials.Service
}

func (p windowsCredentialProvider) Lookup(alias string) (windows.Credential, error) {
	cred, err := p.service.Lookup(alias)
	if err != nil {
		return windows.Credential{}, err
	}
	return windows.Credential{Type: cred.Type, Username: cred.Username, Secret: cred.Secret}, nil
}

// agentInstallCredentialProvider 把节点 vault 中的凭据适配给 Agent 安装采集器（T3-02）。
type agentInstallCredentialProvider struct {
	service *credentials.Service
}

func (p agentInstallCredentialProvider) Lookup(alias string) (agentinstall.Credential, error) {
	cred, err := p.service.Lookup(alias)
	if err != nil {
		return agentinstall.Credential{}, err
	}
	return agentinstall.Credential{
		Type:       cred.Type,
		Username:   cred.Username,
		Secret:     cred.Secret,
		Passphrase: cred.Passphrase,
	}, nil
}

// handleAgentControlRequest 入队远程控制指令；被拒时直接向控制台回传 ok=false 的显式结果，
// 避免静默拒单被控制台误判为“已过期，未确认”。
func handleAgentControlRequest(queue *buffer.Queue, agentSrv *agent.AgentServer, control *nodev1.AgentControlRequest) {
	accepted, reason := false, "当前采集节点未启用 Agent 服务"
	if agentSrv != nil {
		accepted, reason = agentSrv.QueueControlWithReason(control.GetHostIp(), control.GetAction(),
			control.GetControlId(), control.GetIssuedAt(), control.GetExpiresAt())
	}
	if accepted {
		log.Printf("agent server: queued control %q (id=%s) for %s", control.GetAction(), control.GetControlId(), control.GetHostIp())
		return
	}
	log.Printf("agent server: control %q (id=%s) for %s rejected: %s",
		control.GetAction(), control.GetControlId(), control.GetHostIp(), reason)
	msg := agent.ControlRejectionMessage(control, reason, time.Now())
	if msg == nil {
		return
	}
	if _, err := queue.Enqueue(msg); err != nil {
		log.Printf("agent server: enqueue control rejection: %v", err)
	}
}

// agentInstallConsoleURL 目标主机可达的控制台地址（配置显式指定优先；否则取 console 主机 + https 默认 443，
// 不沿用 gRPC 端口，避免生成 https://<host>:9090 这类不可访问地址）。
func agentInstallConsoleURL(cfg *config.Config) string {
	if strings.TrimSpace(cfg.AgentInstallConsole) != "" {
		return strings.TrimRight(strings.TrimSpace(cfg.AgentInstallConsole), "/")
	}
	addr := strings.TrimSpace(cfg.ConsoleAddr)
	if addr == "" {
		return ""
	}
	host := addr
	if h, _, err := net.SplitHostPort(addr); err == nil {
		host = h
	}
	if host == "" {
		return ""
	}
	if strings.Contains(host, ":") && !strings.HasPrefix(host, "[") {
		host = "[" + host + "]"
	}
	return "https://" + host
}

func agentInstallOptions(cfg *config.Config, credentialService *credentials.Service) agentinstall.Options {
	return agentinstall.Options{
		Credentials:              agentInstallCredentialProvider{service: credentialService},
		ConsoleURL:               agentInstallConsoleURL(cfg),
		ServerAddr:               cfg.AgentAdvertiseAddr,
		Insecure:                 cfg.AgentInstallInsecure,
		SSHKnownHostsPath:        cfg.SSHKnownHosts,
		SSHInsecureIgnoreHostKey: cfg.SSHInsecureIgnoreHostKey,
		Logf:                     log.Printf,
	}
}

// agentEnroller 把 Agent 的安装令牌换证请求经节点 mTLS 长连接转发控制台并等待响应（T3-03）。
// 令牌只存在于内存与 mTLS 流，不写节点磁盘与日志。
type agentEnroller struct {
	mu      sync.Mutex
	session *session.Session
	pending map[string]chan *nodev1.AgentEnrollResponse
	timeout time.Duration
}

func newAgentEnroller() *agentEnroller {
	return &agentEnroller{
		pending: make(map[string]chan *nodev1.AgentEnrollResponse),
		timeout: 15 * time.Second,
	}
}

func (e *agentEnroller) setSession(s *session.Session) {
	e.mu.Lock()
	e.session = s
	e.mu.Unlock()
}

// Enroll 实现 agent.Enroller：分配 request_id，发送 AgentEnrollRequest（seq=0）并等待控制台响应。
func (e *agentEnroller) Enroll(ctx context.Context, req *nodev1.AgentEnrollRequest) (*nodev1.AgentEnrollResponse, error) {
	if req == nil {
		return nil, errors.New("agent enroll request is required")
	}
	requestID := newEnrollRequestID()
	ch := make(chan *nodev1.AgentEnrollResponse, 1)
	e.mu.Lock()
	s := e.session
	e.pending[requestID] = ch
	e.mu.Unlock()
	defer func() {
		e.mu.Lock()
		delete(e.pending, requestID)
		e.mu.Unlock()
	}()
	if s == nil {
		return nil, errors.New("console session is not initialized")
	}
	forward := &nodev1.AgentEnrollRequest{
		RequestId: requestID,
		Token:     req.GetToken(),
		CsrPem:    req.GetCsrPem(),
		HostIp:    req.GetHostIp(),
		Hostname:  req.GetHostname(),
	}
	if err := s.SendControl(&nodev1.NodeMessage{
		Body: &nodev1.NodeMessage_AgentEnrollRequest{AgentEnrollRequest: forward},
	}); err != nil {
		return nil, err
	}
	select {
	case resp := <-ch:
		return resp, nil
	case <-ctx.Done():
		return nil, ctx.Err()
	case <-time.After(e.timeout):
		return nil, errors.New("agent enroll request timed out")
	}
}

// HandleMessage 处理控制台返回的 AgentEnrollResponse。
func (e *agentEnroller) HandleMessage(msg *nodev1.ConsoleMessage) {
	if msg == nil {
		return
	}
	resp := msg.GetAgentEnrollResponse()
	if resp == nil {
		return
	}
	e.mu.Lock()
	ch := e.pending[resp.GetRequestId()]
	e.mu.Unlock()
	if ch != nil {
		select {
		case ch <- resp:
		default:
		}
	}
}

func newEnrollRequestID() string {
	buf := make([]byte, 12)
	if _, err := rand.Read(buf); err != nil {
		return fmt.Sprintf("req-%d", time.Now().UnixNano())
	}
	return hex.EncodeToString(buf)
}

func firstNonEmpty(values ...string) string {
	for _, v := range values {
		if strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
	}
	return ""
}

func runTrustSSH(args []string) error {
	fs := flag.NewFlagSet("cma-node trust-ssh", flag.ContinueOnError)
	cfgPath := fs.String("config", "/etc/cma/node.yaml", "节点配置文件路径")
	host := fs.String("host", "", "SSH 主机 host[:port]")
	fingerprint := fs.String("fingerprint", "", "通过可信渠道核实的 SHA256:... 主机指纹")
	publicKey := fs.String("public-key", "", "可选，无法直连时提供目标主机的 OpenSSH 公钥文件")
	if err := fs.Parse(args); err != nil {
		return err
	}
	cfg, err := config.Load(*cfgPath)
	if err != nil {
		return err
	}
	if cfg.SSHInsecureIgnoreHostKey {
		return errors.New("请先启用 SSH 主机密钥校验")
	}
	if err := linux.TrustSSHHost(cfg.SSHKnownHosts, *host, *fingerprint, *publicKey); err != nil {
		return err
	}
	log.Printf("已确认 SSH 主机 %s 指纹 %s，下次连接生效", *host, *fingerprint)
	return nil
}

// runRegister 用注册令牌换取 mTLS 证书并写入节点配置（T1-09，架构 7.3）。
// 私钥在节点本地生成，不经过控制台。
func runRegister(args []string) int {
	fs := flag.NewFlagSet("cma-node register", flag.ExitOnError)
	token := fs.String("token", "", "注册令牌（控制台「采集节点」页生成，24 小时有效、单次使用）")
	console := fs.String("console", "", "控制台地址，如 console.example.com:443")
	grpcAddr := fs.String("grpc-addr", "", "gRPC 握手地址 host:port；留空时由 --console 推导（REST 与 gRPC 端口不同时须指定）")
	name := fs.String("name", "", "节点名称（最长 64 字符）")
	mode := fs.String("mode", "", "注册模式 collect | migrate")
	agentInstallInsecure := fs.Bool("agent-install-insecure", false, "仅 Linux 批量安装时跳过下载证书校验")
	agentAdvertiseAddr := fs.String("agent-advertise-addr", "", "Agent 接入地址 host:port（留空自动探测，跨网段或 NAT 请指定）")
	cfgPath := fs.String("config", "/etc/cma/node.yaml", "节点配置文件路径")
	dataDir := fs.String("data-dir", "/var/lib/cma", "证书与数据目录")
	proxy := fs.String("proxy", "", "出网 HTTP CONNECT 代理，如 http://user:pass@host:port")
	bootstrapCA := fs.String("bootstrap-ca", "", "校验控制台服务端证书的 CA（PEM）；留空使用系统根证书")
	insecure := fs.Bool("insecure", false, "跳过控制台服务端证书校验（仅限自签证书的私有化部署）")
	timeout := fs.Duration("timeout", register.DefaultTimeout, "注册请求超时")
	_ = fs.Parse(args)

	if *insecure {
		log.Print("警告：已跳过控制台服务端证书校验，私有化自签证书场景外的部署不应使用 --insecure")
	}

	ctx, cancel := context.WithTimeout(context.Background(), *timeout+5*time.Second)
	defer cancel()

	result, err := register.Run(ctx, register.Options{
		Console:              *console,
		GRPCAddr:             *grpcAddr,
		Token:                *token,
		Name:                 *name,
		Mode:                 *mode,
		AgentInstallInsecure: *agentInstallInsecure,
		AgentAdvertiseAddr:   *agentAdvertiseAddr,
		ConfigPath:           *cfgPath,
		DataDir:              *dataDir,
		Proxy:                *proxy,
		BootstrapCA:          *bootstrapCA,
		Insecure:             *insecure,
		Timeout:              *timeout,
	})
	if err != nil {
		fmt.Fprintf(os.Stderr, "注册失败：%v\n", err)
		return 1
	}

	fmt.Printf("注册成功\n")
	fmt.Printf("  节点标识：%s\n", result.NodeID)
	fmt.Printf("  节点模式：%s\n", result.Mode)
	if result.AgentAdvertiseAddr != "" {
		fmt.Printf("  Agent 接入地址：%s\n", result.AgentAdvertiseAddr)
	}
	fmt.Printf("  证书到期：%s\n", result.ExpiresAt.Local().Format(time.RFC3339))
	fmt.Printf("  配置文件：%s\n", result.Config)
	fmt.Printf("请立即备份 %s 所在的数据目录，并启动节点：\n  cma-node --mode %s --config %s\n",
		*dataDir, result.Mode, result.Config)
	return 0
}

// cloudCredentialProvider 把节点 vault 中的凭据适配给云 API 同步执行器（T3-04）。
type cloudCredentialProvider struct {
	service *credentials.Service
}

func (p cloudCredentialProvider) Lookup(alias string) (cloud.Credential, error) {
	cred, err := p.service.Lookup(alias)
	if err != nil {
		return cloud.Credential{}, err
	}
	return cloud.Credential{
		Type:      cred.Type,
		AccessKey: cred.Username,
		SecretKey: string(cred.Secret),
	}, nil
}
