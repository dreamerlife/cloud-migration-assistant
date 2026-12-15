// sessionverify 是 T0-06（ADR-09）的验证与压测工具：在 docker compose 验证环境中经
// HTTP CONNECT 代理、负载均衡与控制台建立 mTLS 长连接，按计划注入故障并统计恢复耗时。
package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"math"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"cma/node/internal/config"
	"cma/node/internal/session"
)

type cli struct {
	mode           string
	nodes          int
	cycles         int
	target         string
	proxyURL       string
	certFile       string
	keyFile        string
	caFile         string
	composeDir     string
	project        string
	toxiproxyAPI   string
	toxiproxyPort  string
	proxyUpstream  string
	out            string
	timeout        time.Duration
	idleFor        time.Duration
	idleTarget     string
	idleFastTarget string
	termTarget     string
	verbose        bool
}

func main() {
	var c cli
	flag.StringVar(&c.mode, "mode", "load", "load | probe | idle | termination")
	flag.IntVar(&c.nodes, "nodes", 10, "并发节点数（load 模式）")
	flag.IntVar(&c.cycles, "cycles", 10, "故障轮次组数（每组 10 轮，默认 10 组 × 10 节点 = 1000 次断线）")
	flag.StringVar(&c.target, "target", "console.cma.test:443", "控制台地址（经代理 CONNECT）")
	flag.StringVar(&c.proxyURL, "proxy", "http://127.0.0.1:18888", "节点 https_proxy 地址（toxiproxy 入口）")
	flag.StringVar(&c.certFile, "cert", "", "节点客户端证书（PEM）")
	flag.StringVar(&c.keyFile, "key", "", "节点客户端私钥（PEM）")
	flag.StringVar(&c.caFile, "ca", "", "CA 证书（PEM）")
	flag.StringVar(&c.composeDir, "compose-dir", "", "docker compose 验证环境目录")
	flag.StringVar(&c.project, "project", "cma-t006", "docker compose 项目名")
	flag.StringVar(&c.toxiproxyAPI, "toxiproxy-api", "http://127.0.0.1:8474", "toxiproxy API 地址")
	flag.StringVar(&c.toxiproxyPort, "toxiproxy-port", "18888", "toxiproxy 监听端口（容器内）")
	flag.StringVar(&c.proxyUpstream, "proxy-upstream", "proxy:8888", "toxiproxy 上游（HTTP CONNECT 代理）")
	flag.StringVar(&c.out, "out", "", "结果 JSON 输出路径")
	flag.DurationVar(&c.timeout, "timeout", 120*time.Second, "probe/实验等待超时")
	flag.DurationVar(&c.idleFor, "idle-seconds", 35*time.Second, "idle 实验观察时长")
	flag.StringVar(&c.idleTarget, "idle-target", "console-idle.cma.test:443", "空闲超时实验：默认心跳 30s 的目标")
	flag.StringVar(&c.idleFastTarget, "idle-fast-target", "console-idle.cma.test:8443", "空闲超时实验：心跳 5s 的目标")
	flag.StringVar(&c.termTarget, "term-target", "console-term.cma.test:443", "TLS 终止实验目标")
	flag.BoolVar(&c.verbose, "verbose", false, "输出节点会话日志")
	flag.Parse()

	if c.certFile == "" || c.keyFile == "" || c.caFile == "" {
		fatalf("必须指定 -cert、-key、-ca")
	}
	var err error
	switch c.mode {
	case "load":
		err = runLoad(&c)
	case "probe":
		err = runProbe(&c)
	case "idle":
		err = runIdle(&c)
	case "termination":
		err = runTermination(&c)
	default:
		err = fmt.Errorf("unknown mode %q", c.mode)
	}
	if err != nil {
		fatalf("%v", err)
	}
}

func (c *cli) nodeConfig(nodeID, target string) *config.Config {
	return &config.Config{
		NodeID:      nodeID,
		ConsoleAddr: target,
		CertFile:    c.certFile,
		KeyFile:     c.keyFile,
		CAFile:      c.caFile,
		HTTPSProxy:  c.proxyURL,
	}
}

func (c *cli) sessionOptions() session.Options {
	return session.Options{
		InitialBackoff:   time.Second,
		MaxBackoff:       30 * time.Second,
		DialTimeout:      5 * time.Second,
		HandshakeTimeout: 10 * time.Second,
		Logf: func(format string, args ...any) {
			if c.verbose {
				fmt.Fprintf(os.Stderr, format+"\n", args...)
			}
		},
	}
}

func fatalf(format string, args ...any) {
	fmt.Fprintf(os.Stderr, "sessionverify: "+format+"\n", args...)
	os.Exit(1)
}

func writeJSON(path string, v any) error {
	data, err := json.MarshalIndent(v, "", "  ")
	if err != nil {
		return err
	}
	data = append(data, '\n')
	if path == "" {
		_, err = os.Stdout.Write(data)
		return err
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	return os.WriteFile(path, data, 0o644)
}

// ensureToxiproxyRoute 确保 toxiproxy 中存在指向 HTTP CONNECT 代理的 TCP 路由。
func ensureToxiproxyRoute(c *cli) error {
	payload := map[string]any{
		"name":     "node-to-proxy",
		"listen":   "0.0.0.0:" + c.toxiproxyPort,
		"upstream": c.proxyUpstream,
		"enabled":  true,
	}
	body, _ := json.Marshal(payload)
	client := &http.Client{Timeout: 2 * time.Second}
	deadline := time.Now().Add(15 * time.Second)
	var lastErr error
	for time.Now().Before(deadline) {
		resp, err := client.Post(strings.TrimRight(c.toxiproxyAPI, "/")+"/proxies", "application/json", bytes.NewReader(body))
		if err == nil {
			_ = resp.Body.Close()
			if resp.StatusCode == http.StatusOK || resp.StatusCode == http.StatusCreated || resp.StatusCode == http.StatusConflict {
				return nil
			}
			lastErr = fmt.Errorf("toxiproxy route status %s", resp.Status)
		} else {
			lastErr = err
		}
		time.Sleep(200 * time.Millisecond)
	}
	return fmt.Errorf("ensure toxiproxy route: %w", lastErr)
}

// composeRestart 通过 docker compose 重启指定服务，模拟该层故障。
func (c *cli) composeRestart(service string) error {
	if c.composeDir == "" {
		return errors.New("-compose-dir is required in load mode")
	}
	cmd := exec.Command("docker", "compose", "-p", c.project, "-f", filepath.Join(c.composeDir, "docker-compose.yml"),
		"restart", "--timeout", "1", service)
	cmd.Dir = c.composeDir
	out, err := cmd.CombinedOutput()
	if err != nil {
		return fmt.Errorf("restart %s: %w: %s", service, err, strings.TrimSpace(string(out)))
	}
	return nil
}

func runProbe(c *cli) error {
	if err := ensureToxiproxyRoute(c); err != nil {
		return err
	}
	ready := make(chan string, 1)
	opts := c.sessionOptions()
	opts.OnReady = func(protocol string) {
		select {
		case ready <- protocol:
		default:
		}
	}
	s := session.NewWithOptions(c.nodeConfig("probe-node", c.target), "collect", opts)
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()
	select {
	case protocol := <-ready:
		fmt.Printf("ready protocol=%s target=%s\n", protocol, c.target)
		return nil
	case <-time.After(c.timeout):
		return fmt.Errorf("probe timeout after %s", c.timeout)
	}
}

type eventStat struct {
	Round      int     `json:"round"`
	Fault      string  `json:"fault"`
	Node       string  `json:"node"`
	RecoveryMS float64 `json:"recovery_ms"`
}

type faultStats struct {
	Events     int       `json:"events"`
	Success    int       `json:"success"`
	P50MS      float64   `json:"p50_ms"`
	P95MS      float64   `json:"p95_ms"`
	MaxMS      float64   `json:"max_ms"`
	MeanMS     float64   `json:"mean_ms"`
	RecoveryMS []float64 `json:"-"`
}

type roundResult struct {
	Round      int         `json:"round"`
	Fault      string      `json:"fault"`
	FaultCmdMS float64     `json:"fault_cmd_ms"`
	RoundMS    float64     `json:"round_ms"`
	Recovered  int         `json:"recovered"`
	Expected   int         `json:"expected"`
	Events     []eventStat `json:"events"`
}

type loadSummary struct {
	TotalEvents int                    `json:"total_events"`
	Recovered   int                    `json:"recovered"`
	SuccessRate float64                `json:"success_rate"`
	MinMS       float64                `json:"min_ms"`
	P50MS       float64                `json:"p50_ms"`
	P95MS       float64                `json:"p95_ms"`
	MaxMS       float64                `json:"max_ms"`
	MeanMS      float64                `json:"mean_ms"`
	ByFault     map[string]*faultStats `json:"by_fault"`
}

type loadResult struct {
	StartedAt  string        `json:"started_at"`
	FinishedAt string        `json:"finished_at"`
	DurationS  float64       `json:"duration_seconds"`
	Topology   string        `json:"topology"`
	Target     string        `json:"target"`
	Proxy      string        `json:"proxy"`
	Nodes      int           `json:"nodes"`
	Rounds     int           `json:"rounds"`
	Summary    loadSummary   `json:"summary"`
	RoundItems []roundResult `json:"round_details"`
}

type nodeState struct {
	mu          sync.Mutex
	nodeID      string
	ready       bool
	downAt      time.Time
	disconnects int
	recoverySeq int
	recoveryMS  float64
	lastErr     string
}

func (n *nodeState) onReady() {
	now := time.Now()
	n.mu.Lock()
	defer n.mu.Unlock()
	if !n.downAt.IsZero() {
		n.recoveryMS = float64(now.Sub(n.downAt).Microseconds()) / 1000.0
		n.recoverySeq++
		n.downAt = time.Time{}
	}
	n.ready = true
}

func (n *nodeState) onDisconnect(err error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if !n.ready {
		return
	}
	n.ready = false
	n.downAt = time.Now()
	n.disconnects++
	if err != nil {
		n.lastErr = err.Error()
	}
}

func (n *nodeState) snapshot() (ready bool, disconnects, recoverySeq int) {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.ready, n.disconnects, n.recoverySeq
}

func (n *nodeState) lastRecovery() float64 {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.recoveryMS
}

func runLoad(c *cli) error {
	if err := ensureToxiproxyRoute(c); err != nil {
		return err
	}
	states := make([]*nodeState, c.nodes)
	sessions := make([]*session.Session, c.nodes)
	for i := 0; i < c.nodes; i++ {
		id := fmt.Sprintf("node-%02d", i+1)
		st := &nodeState{nodeID: id}
		states[i] = st
		opts := c.sessionOptions()
		opts.OnReady = func(string) { st.onReady() }
		opts.OnDisconnect = func(err error) { st.onDisconnect(err) }
		mode := "collect"
		if i%5 == 4 {
			mode = "migrate"
		}
		sessions[i] = session.NewWithOptions(c.nodeConfig(id, c.target), mode, opts)
		go sessions[i].Run()
	}
	defer func() {
		for _, s := range sessions {
			s.Close()
		}
		for _, s := range sessions {
			s.Wait()
		}
	}()

	allReady := func() bool {
		for _, st := range states {
			ready, _, _ := st.snapshot()
			if !ready {
				return false
			}
		}
		return true
	}
	waitAllReady := func(timeout time.Duration) bool {
		deadline := time.Now().Add(timeout)
		for time.Now().Before(deadline) {
			if allReady() {
				return true
			}
			time.Sleep(20 * time.Millisecond)
		}
		return false
	}
	if !waitAllReady(180 * time.Second) {
		return errors.New("initial connect: timeout waiting for all nodes ready")
	}

	// 每轮 10 次断线（10 个并发节点）；每组：LB×3、代理×3、网络抖动×3、控制台×1
	pattern := []string{"lb", "proxy", "jitter", "lb", "proxy", "jitter", "lb", "proxy", "jitter", "console"}
	serviceOf := map[string]string{"lb": "lb", "proxy": "proxy", "jitter": "toxiproxy", "console": "console"}
	totalRounds := c.cycles * len(pattern)
	result := loadResult{
		StartedAt: time.Now().UTC().Format(time.RFC3339),
		Topology:  "node -> toxiproxy(18888) -> tinyproxy HTTP CONNECT(8888) -> nginx stream(443 TLS 直通) -> console(9090 mTLS)",
		Target:    c.target,
		Proxy:     c.proxyURL,
		Nodes:     c.nodes,
		Rounds:    totalRounds,
	}
	var allRecoveries []float64
	byFault := map[string]*faultStats{}
	startAll := time.Now()

	roundNo := 0
	failedRounds := 0
	for cycle := 0; cycle < c.cycles; cycle++ {
		for _, fault := range pattern {
			roundNo++
			type snap struct {
				disconnects, recoverySeq int
			}
			before := make([]snap, c.nodes)
			for i, st := range states {
				_, d, r := st.snapshot()
				before[i] = snap{d, r}
			}
			start := time.Now()
			faultCmdStart := time.Now()
			if err := c.composeRestart(serviceOf[fault]); err != nil {
				return err
			}
			if fault == "jitter" {
				if err := ensureToxiproxyRoute(c); err != nil {
					return err
				}
			}
			faultCmdMS := float64(time.Since(faultCmdStart).Microseconds()) / 1000.0

			deadline := time.Now().Add(180 * time.Second)
			recoveredAll := false
			for time.Now().Before(deadline) {
				ok := true
				for i, st := range states {
					ready, d, r := st.snapshot()
					if !ready || d < before[i].disconnects+1 || r < before[i].recoverySeq+1 {
						ok = false
						break
					}
				}
				if ok {
					recoveredAll = true
					break
				}
				time.Sleep(20 * time.Millisecond)
			}
			roundEvents := make([]eventStat, 0, c.nodes)
			recovered := 0
			fs := byFault[fault]
			if fs == nil {
				fs = &faultStats{}
				byFault[fault] = fs
			}
			for i, st := range states {
				fs.Events++
				ready, d, r := st.snapshot()
				if !ready || d < before[i].disconnects+1 || r < before[i].recoverySeq+1 {
					roundEvents = append(roundEvents, eventStat{Round: roundNo, Fault: fault, Node: st.nodeID, RecoveryMS: -1})
					continue
				}
				rec := st.lastRecovery()
				recovered++
				fs.Success++
				fs.RecoveryMS = append(fs.RecoveryMS, rec)
				roundEvents = append(roundEvents, eventStat{Round: roundNo, Fault: fault, Node: st.nodeID, RecoveryMS: round1(rec)})
				allRecoveries = append(allRecoveries, rec)
			}
			if !recoveredAll {
				failedRounds++
			}
			rr := roundResult{
				Round:      roundNo,
				Fault:      fault,
				FaultCmdMS: round1(faultCmdMS),
				RoundMS:    round1(float64(time.Since(start).Microseconds()) / 1000.0),
				Recovered:  recovered,
				Expected:   c.nodes,
				Events:     roundEvents,
			}
			result.RoundItems = append(result.RoundItems, rr)
			fmt.Printf("round %3d/%d fault=%-7s cmd=%6.0fms round=%6.0fms recovered=%d/%d\n",
				roundNo, totalRounds, fault, faultCmdMS, rr.RoundMS, recovered, c.nodes)
		}
	}

	sort.Float64s(allRecoveries)
	total := totalRounds * c.nodes
	summary := loadSummary{
		TotalEvents: total,
		Recovered:   len(allRecoveries),
		SuccessRate: float64(len(allRecoveries)) / float64(total),
		ByFault:     byFault,
	}
	if len(allRecoveries) > 0 {
		summary.MinMS = round1(allRecoveries[0])
		summary.P50MS = round1(percentile(allRecoveries, 50))
		summary.P95MS = round1(percentile(allRecoveries, 95))
		summary.MaxMS = round1(allRecoveries[len(allRecoveries)-1])
		var sum float64
		for _, v := range allRecoveries {
			sum += v
		}
		summary.MeanMS = round1(sum / float64(len(allRecoveries)))
	}
	for _, fs := range byFault {
		sort.Float64s(fs.RecoveryMS)
		if len(fs.RecoveryMS) > 0 {
			fs.P50MS = round1(percentile(fs.RecoveryMS, 50))
			fs.P95MS = round1(percentile(fs.RecoveryMS, 95))
			fs.MaxMS = round1(fs.RecoveryMS[len(fs.RecoveryMS)-1])
			var sum float64
			for _, v := range fs.RecoveryMS {
				sum += v
			}
			fs.MeanMS = round1(sum / float64(len(fs.RecoveryMS)))
		}
	}
	result.Summary = summary
	result.FinishedAt = time.Now().UTC().Format(time.RFC3339)
	result.DurationS = round1(time.Since(startAll).Seconds())
	if err := writeJSON(c.out, result); err != nil {
		return err
	}
	fmt.Printf("SUMMARY total=%d recovered=%d success_rate=%.4f p50=%.1fms p95=%.1fms max=%.1fms duration=%.1fs\n",
		total, len(allRecoveries), summary.SuccessRate, summary.P50MS, summary.P95MS, summary.MaxMS, result.DurationS)
	if len(allRecoveries) != total || failedRounds > 0 {
		return fmt.Errorf("not all disconnects recovered: %d/%d, failed rounds %d", len(allRecoveries), total, failedRounds)
	}
	return nil
}

func percentile(sorted []float64, p float64) float64 {
	if len(sorted) == 0 {
		return 0
	}
	idx := int(math.Ceil(p/100.0*float64(len(sorted)))) - 1
	if idx < 0 {
		idx = 0
	}
	if idx >= len(sorted) {
		idx = len(sorted) - 1
	}
	return sorted[idx]
}

func round1(v float64) float64 {
	return math.Round(v*10) / 10
}

// ---- 实验模式 ----

type timelinePoint struct {
	AtS   float64 `json:"at_s"`
	Event string  `json:"event"`
	Error string  `json:"error,omitempty"`
}

type idleResult struct {
	StartedAt        string  `json:"started_at"`
	DurationS        float64 `json:"duration_seconds"`
	ProxyTimeoutS    int     `json:"nginx_proxy_timeout_s"`
	DefaultHeartbeat struct {
		Target      string          `json:"target"`
		Disconnects int             `json:"disconnects"`
		ReadyCount  uint64          `json:"ready_count"`
		Timeline    []timelinePoint `json:"timeline"`
	} `json:"default_heartbeat_30s"`
	FastHeartbeat struct {
		Target      string          `json:"target"`
		Disconnects int             `json:"disconnects"`
		ReadyCount  uint64          `json:"ready_count"`
		Timeline    []timelinePoint `json:"timeline"`
	} `json:"fast_heartbeat_5s"`
	Conclusion string `json:"conclusion"`
}

func runIdle(c *cli) error {
	if err := ensureToxiproxyRoute(c); err != nil {
		return err
	}
	start := time.Now()
	var mu sync.Mutex
	var timeline30, timeline5 []timelinePoint
	var disconnects30, disconnects5 int
	record := func(list *[]timelinePoint, ev string, err error) {
		mu.Lock()
		defer mu.Unlock()
		p := timelinePoint{AtS: round1(time.Since(start).Seconds()), Event: ev}
		if err != nil {
			p.Error = err.Error()
		}
		*list = append(*list, p)
	}
	opts30 := c.sessionOptions()
	opts30.OnReady = func(string) { record(&timeline30, "ready", nil) }
	opts30.OnDisconnect = func(err error) {
		mu.Lock()
		disconnects30++
		mu.Unlock()
		record(&timeline30, "disconnect", err)
	}
	opts5 := c.sessionOptions()
	opts5.OnReady = func(string) { record(&timeline5, "ready", nil) }
	opts5.OnDisconnect = func(err error) {
		mu.Lock()
		disconnects5++
		mu.Unlock()
		record(&timeline5, "disconnect", err)
	}
	s30 := session.NewWithOptions(c.nodeConfig("idle-hb30", c.idleTarget), "collect", opts30)
	s5 := session.NewWithOptions(c.nodeConfig("idle-hb5", c.idleFastTarget), "collect", opts5)
	go s30.Run()
	go s5.Run()
	defer func() {
		s30.Close()
		s5.Close()
		s30.Wait()
		s5.Wait()
	}()
	waitReady := func(s *session.Session, name string) error {
		deadline := time.Now().Add(c.timeout)
		for time.Now().Before(deadline) {
			if s.ReadyCount() >= 1 {
				return nil
			}
			time.Sleep(50 * time.Millisecond)
		}
		return fmt.Errorf("%s not ready within %s", name, c.timeout)
	}
	if err := waitReady(s30, "heartbeat-30s"); err != nil {
		return err
	}
	if err := waitReady(s5, "heartbeat-5s"); err != nil {
		return err
	}
	time.Sleep(c.idleFor)
	mu.Lock()
	d30, d5 := disconnects30, disconnects5
	t30 := append([]timelinePoint(nil), timeline30...)
	t5 := append([]timelinePoint(nil), timeline5...)
	mu.Unlock()
	fail := d30 < 2 || d5 != 0
	conclusion := "nginx proxy_timeout 10s 小于心跳间隔 30s 时，长连接按约 10s 被负载均衡关闭并重连；心跳改为 5s 后连接保持稳定"
	if fail {
		conclusion = fmt.Sprintf("结果与预期不符：hb30 disconnects=%d（期望 ≥2），hb5 disconnects=%d（期望 0）", d30, d5)
	}
	res := idleResult{
		StartedAt:     start.UTC().Format(time.RFC3339),
		DurationS:     round1(c.idleFor.Seconds()),
		ProxyTimeoutS: 10,
		Conclusion:    conclusion,
	}
	res.DefaultHeartbeat.Target = c.idleTarget
	res.DefaultHeartbeat.Disconnects = d30
	res.DefaultHeartbeat.ReadyCount = s30.ReadyCount()
	res.DefaultHeartbeat.Timeline = t30
	res.FastHeartbeat.Target = c.idleFastTarget
	res.FastHeartbeat.Disconnects = d5
	res.FastHeartbeat.ReadyCount = s5.ReadyCount()
	res.FastHeartbeat.Timeline = t5
	if err := writeJSON(c.out, res); err != nil {
		return err
	}
	fmt.Printf("IDLE hb30 disconnects=%d ready=%d; hb5 disconnects=%d ready=%d\n", d30, s30.ReadyCount(), d5, s5.ReadyCount())
	if fail {
		return errors.New(conclusion)
	}
	return nil
}

type terminationResult struct {
	StartedAt  string `json:"started_at"`
	Mode       string `json:"mode"`
	Target     string `json:"target"`
	Ready      bool   `json:"ready"`
	Protocol   string `json:"protocol"`
	Conclusion string `json:"conclusion"`
}

func runTermination(c *cli) error {
	if err := ensureToxiproxyRoute(c); err != nil {
		return err
	}
	ready := make(chan string, 1)
	opts := c.sessionOptions()
	opts.OnReady = func(protocol string) {
		select {
		case ready <- protocol:
		default:
		}
	}
	s := session.NewWithOptions(c.nodeConfig("terminate-node", c.termTarget), "collect", opts)
	go s.Run()
	defer func() {
		s.Close()
		s.Wait()
	}()
	res := terminationResult{
		StartedAt: time.Now().UTC().Format(time.RFC3339),
		Mode:      "lb-terminate-mtls-then-reencrypt-to-console",
		Target:    c.termTarget,
	}
	select {
	case protocol := <-ready:
		res.Ready = true
		res.Protocol = protocol
		res.Conclusion = "LB 终止客户端 mTLS 后可用 lb-client 证书重新加密连到控制台，连接可用；但控制台 gRPC 传输层看到的客户端证书 CN 为 lb-client 而非节点证书，节点身份在网关丢失，因此生产采用 TLS 直通"
	case <-time.After(c.timeout):
		res.Conclusion = "超时：TLS 终止后再连后端未建立连接"
	}
	if err := writeJSON(c.out, res); err != nil {
		return err
	}
	fmt.Printf("TERMINATION ready=%v protocol=%s\n", res.Ready, res.Protocol)
	if !res.Ready {
		return errors.New(res.Conclusion)
	}
	return nil
}
