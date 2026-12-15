// agentverify 是 T0-07（ADR-10）Agent 短连接采集的验证工具：
//   - server：本地 TCP 目标服务端（接受连接并等待客户端关闭）
//   - gen：短连接发生器（可配置每秒连接数、连接持续时间 < 1 秒与总时长），记录每条连接四元组
//   - compare：将发生器记录与 cma-agent 输出的采集事件 JSONL 比对，计算捕获率与捕获时延
package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"log"
	"math/rand"
	"net"
	"os"
	"sort"
	"strconv"
	"sync"
	"time"
)

type serverConfig struct {
	addr      string
	readyFile string
}

func main() {
	if len(os.Args) < 2 {
		fmt.Fprintf(os.Stderr, "usage: %s <server|gen|compare> [flags]\n", os.Args[0])
		os.Exit(2)
	}
	mode := os.Args[1]
	fs := flag.NewFlagSet(mode, flag.ExitOnError)
	var err error
	switch mode {
	case "server":
		var c serverConfig
		fs.StringVar(&c.addr, "addr", "127.0.0.1:19000", "监听地址")
		fs.StringVar(&c.readyFile, "ready-file", "", "监听成功后写入实际地址的文件")
		_ = fs.Parse(os.Args[2:])
		err = runServer(c)
	case "gen":
		var c genConfig
		fs.StringVar(&c.target, "target", "127.0.0.1:19000", "目标地址")
		fs.StringVar(&c.network, "network", "tcp", "网络类型 tcp/tcp4/tcp6")
		fs.IntVar(&c.cps, "cps", 50, "每秒连接数")
		fs.DurationVar(&c.duration, "duration", 30*time.Second, "持续时长")
		fs.DurationVar(&c.connMin, "conn-min", 100*time.Millisecond, "连接最短持续时间（应 < 1 秒）")
		fs.DurationVar(&c.connMax, "conn-max", 800*time.Millisecond, "连接最长持续时间（应 < 1 秒）")
		fs.Int64Var(&c.seed, "seed", 1, "随机种子")
		fs.StringVar(&c.out, "out", "", "输出 JSON 路径")
		_ = fs.Parse(os.Args[2:])
		err = runGen(c)
	case "compare":
		var c compareConfig
		fs.StringVar(&c.genFile, "gen", "", "发生器输出 JSON")
		fs.StringVar(&c.eventsFile, "events", "", "cma-agent events-out JSONL")
		fs.StringVar(&c.out, "out", "", "比对结果 JSON 输出路径")
		fs.DurationVar(&c.window, "window", 5*time.Second, "捕获时延窗口（5 秒内）")
		fs.Float64Var(&c.threshold, "threshold", 0.95, "捕获率门禁阈值")
		_ = fs.Parse(os.Args[2:])
		err = runCompare(c)
	default:
		fmt.Fprintf(os.Stderr, "unknown mode %q\n", mode)
		os.Exit(2)
	}
	if err != nil {
		log.Fatalf("%s failed: %v", mode, err)
	}
}

func runServer(c serverConfig) error {
	ln, err := net.Listen("tcp", c.addr)
	if err != nil {
		return err
	}
	defer func() { _ = ln.Close() }()
	if c.readyFile != "" {
		if err := os.WriteFile(c.readyFile, []byte(ln.Addr().String()), 0o644); err != nil {
			return err
		}
	}
	fmt.Printf("LISTEN %s\n", ln.Addr().String())
	for {
		conn, err := ln.Accept()
		if err != nil {
			if errors.Is(err, net.ErrClosed) {
				return nil
			}
			continue
		}
		go func(c net.Conn) {
			defer func() { _ = c.Close() }()
			buf := make([]byte, 512)
			for {
				_ = c.SetReadDeadline(time.Now().Add(10 * time.Second))
				if _, err := c.Read(buf); err != nil {
					return
				}
			}
		}(conn)
	}
}

type genConfig struct {
	target   string
	network  string
	cps      int
	duration time.Duration
	connMin  time.Duration
	connMax  time.Duration
	seed     int64
	out      string
}

type genConn struct {
	ID                int    `json:"id"`
	StartTime         string `json:"start_time"`
	EndTime           string `json:"end_time,omitempty"`
	LocalAddr         string `json:"local_addr,omitempty"`
	LocalPort         uint16 `json:"local_port,omitempty"`
	RemoteAddr        string `json:"remote_addr,omitempty"`
	RemotePort        uint16 `json:"remote_port,omitempty"`
	Proto             string `json:"proto,omitempty"`
	PlannedDurationMS int64  `json:"planned_duration_ms"`
	DurationMS        int64  `json:"duration_ms"`
	Connected         bool   `json:"connected"`
	Error             string `json:"error,omitempty"`
}

type genResult struct {
	StartedAt       string    `json:"started_at"`
	EndedAt         string    `json:"ended_at"`
	Target          string    `json:"target"`
	CPS             int       `json:"cps"`
	DurationSeconds float64   `json:"duration_seconds"`
	ConnMinMS       int64     `json:"conn_min_ms"`
	ConnMaxMS       int64     `json:"conn_max_ms"`
	Attempted       int       `json:"attempted"`
	Connected       int       `json:"connected"`
	Failed          int       `json:"failed"`
	Connections     []genConn `json:"connections"`
}

func runGen(c genConfig) error {
	if c.cps <= 0 {
		return errors.New("cps must be > 0")
	}
	if c.duration <= 0 {
		return errors.New("duration must be > 0")
	}
	if c.connMin <= 0 {
		c.connMin = 100 * time.Millisecond
	}
	if c.connMax <= 0 {
		c.connMax = 800 * time.Millisecond
	}
	if c.connMax < c.connMin {
		return errors.New("conn-max must be >= conn-min")
	}
	rng := rand.New(rand.NewSource(c.seed))
	start := time.Now()
	end := start.Add(c.duration)
	var spawnDuration time.Duration
	interval := time.Duration(float64(time.Second) / float64(c.cps))
	if interval < time.Microsecond {
		interval = time.Microsecond
	}
	ticker := time.NewTicker(interval)
	defer ticker.Stop()

	var (
		wg      sync.WaitGroup
		mu      sync.Mutex
		results []genConn
		attempt int
	)
	sem := make(chan struct{}, 4096)
	id := 0
	for range ticker.C {
		now := time.Now()
		if !now.Before(end) {
			break
		}
		span := int64(c.connMax - c.connMin)
		dur := c.connMin
		if span > 0 {
			dur += time.Duration(rng.Int63n(span + 1))
		}
		id++
		sem <- struct{}{}
		wg.Add(1)
		go func(id int, dur time.Duration) {
			defer wg.Done()
			defer func() { <-sem }()
			connStart := time.Now()
			g := genConn{
				ID:                id,
				StartTime:         connStart.UTC().Format(time.RFC3339Nano),
				PlannedDurationMS: dur.Milliseconds(),
			}
			conn, err := net.DialTimeout(c.network, c.target, 2*time.Second)
			if err != nil {
				g.Error = err.Error()
				mu.Lock()
				attempt++
				results = append(results, g)
				mu.Unlock()
				return
			}
			lh, lp, lerr := splitAddr(conn.LocalAddr())
			rh, rp, rerr := splitAddr(conn.RemoteAddr())
			if lerr == nil && rerr == nil {
				g.LocalAddr, g.LocalPort = lh, lp
				g.RemoteAddr, g.RemotePort = rh, rp
				g.Proto = protoForHost(lh)
				g.Connected = true
			} else {
				g.Error = fmt.Sprintf("parse addr: %v / %v", lerr, rerr)
			}
			time.Sleep(dur)
			closedAt := time.Now()
			_ = conn.Close()
			g.EndTime = closedAt.UTC().Format(time.RFC3339Nano)
			g.DurationMS = closedAt.Sub(connStart).Milliseconds()
			mu.Lock()
			attempt++
			results = append(results, g)
			mu.Unlock()
		}(id, dur)
	}
	spawnDuration = time.Since(start)
	wg.Wait()
	sort.Slice(results, func(i, j int) bool { return results[i].ID < results[j].ID })
	res := genResult{
		StartedAt:       start.UTC().Format(time.RFC3339Nano),
		EndedAt:         time.Now().UTC().Format(time.RFC3339Nano),
		Target:          c.target,
		CPS:             c.cps,
		DurationSeconds: spawnDuration.Seconds(),
		ConnMinMS:       c.connMin.Milliseconds(),
		ConnMaxMS:       c.connMax.Milliseconds(),
		Attempted:       attempt,
		Connections:     results,
	}
	for _, g := range results {
		if g.Connected {
			res.Connected++
		} else {
			res.Failed++
		}
	}
	if c.out != "" {
		if err := writeJSON(c.out, res); err != nil {
			return err
		}
	}
	fmt.Printf("GEN attempted=%d connected=%d failed=%d duration_s=%.2f\n", res.Attempted, res.Connected, res.Failed, res.DurationSeconds)
	return nil
}

func splitAddr(a net.Addr) (string, uint16, error) {
	host, port, err := net.SplitHostPort(a.String())
	if err != nil {
		return "", 0, err
	}
	p, err := strconv.Atoi(port)
	if err != nil {
		return "", 0, err
	}
	return host, uint16(p), nil
}

func protoForHost(host string) string {
	ip := net.ParseIP(host)
	if ip != nil && ip.To4() == nil {
		return "tcp6"
	}
	return "tcp"
}

type compareConfig struct {
	genFile    string
	eventsFile string
	out        string
	window     time.Duration
	threshold  float64
}

type latencyStats struct {
	Min  float64 `json:"min"`
	P50  float64 `json:"p50"`
	P95  float64 `json:"p95"`
	Max  float64 `json:"max"`
	Mean float64 `json:"mean"`
}

type compareResult struct {
	Generated           int            `json:"generated"`
	Captured            int            `json:"captured"`
	CaptureRate         float64        `json:"capture_rate"`
	CapturedWithin5s    int            `json:"captured_within_window"`
	CaptureRateWithin5s float64        `json:"capture_rate_within_window"`
	WindowSeconds       float64        `json:"window_seconds"`
	Threshold           float64        `json:"threshold"`
	Passed              bool           `json:"passed"`
	UniqueCapturedKeys  int            `json:"unique_captured_keys"`
	MatchedBySource     map[string]int `json:"matched_by_source"`
	LatencyMS           latencyStats   `json:"latency_ms"`
	MissedSample        []string       `json:"missed_sample,omitempty"`
}

type agentEvent struct {
	Kind      string    `json:"kind"`
	Source    string    `json:"source"`
	Key       string    `json:"key"`
	Conn      agentConn `json:"conn"`
	Time      time.Time `json:"time"`
	FirstSeen time.Time `json:"first_seen"`
}

type agentConn struct {
	Proto      string `json:"proto"`
	LocalAddr  string `json:"local_addr"`
	LocalPort  uint16 `json:"local_port"`
	RemoteAddr string `json:"remote_addr"`
	RemotePort uint16 `json:"remote_port"`
}

type capturedEntry struct {
	eventTime time.Time
	sources   map[string]bool
}

func runCompare(c compareConfig) error {
	if c.genFile == "" || c.eventsFile == "" {
		return errors.New("-gen and -events are required")
	}
	if c.window <= 0 {
		c.window = 5 * time.Second
	}
	var gen genResult
	gb, err := os.ReadFile(c.genFile)
	if err != nil {
		return err
	}
	if err := json.Unmarshal(gb, &gen); err != nil {
		return fmt.Errorf("parse gen json: %w", err)
	}

	captured, err := readAgentEvents(c.eventsFile)
	if err != nil {
		return err
	}

	matched := 0
	within := 0
	bySource := map[string]int{}
	var latencies []float64
	var missed []string
	for _, g := range gen.Connections {
		if !g.Connected || g.LocalPort == 0 {
			continue
		}
		clientKey := connKey(g.Proto, g.LocalAddr, g.LocalPort, g.RemoteAddr, g.RemotePort)
		serverKey := connKey(g.Proto, g.RemoteAddr, g.RemotePort, g.LocalAddr, g.LocalPort)
		var evidence time.Time
		sources := map[string]bool{}
		for _, k := range []string{clientKey, serverKey} {
			if e, ok := captured[k]; ok {
				if evidence.IsZero() || e.eventTime.Before(evidence) {
					evidence = e.eventTime
				}
				for s := range e.sources {
					sources[s] = true
				}
			}
		}
		if evidence.IsZero() {
			if len(missed) < 20 {
				missed = append(missed, fmt.Sprintf("%s:%d->%s:%d", g.LocalAddr, g.LocalPort, g.RemoteAddr, g.RemotePort))
			}
			continue
		}
		matched++
		startTime, perr := time.Parse(time.RFC3339Nano, g.StartTime)
		latency := 0.0
		if perr == nil {
			latency = float64(evidence.Sub(startTime)) / float64(time.Millisecond)
		}
		latencies = append(latencies, latency)
		if latency <= float64(c.window)/float64(time.Millisecond) {
			within++
		}
		hasEBPF, hasPoll := sources["ebpf"], sources["poll"]
		switch {
		case hasEBPF && hasPoll:
			bySource["both"]++
		case hasEBPF:
			bySource["ebpf"]++
		case hasPoll:
			bySource["poll"]++
		default:
			bySource["unknown"]++
		}
	}
	total := gen.Connected
	if total == 0 {
		total = gen.Attempted
	}
	res := compareResult{
		Generated:          gen.Connected,
		Captured:           matched,
		CapturedWithin5s:   within,
		WindowSeconds:      c.window.Seconds(),
		Threshold:          c.threshold,
		UniqueCapturedKeys: len(captured),
		MatchedBySource:    bySource,
		MissedSample:       missed,
		LatencyMS:          summarizeLatency(latencies),
	}
	if total > 0 {
		res.CaptureRate = float64(matched) / float64(total)
		res.CaptureRateWithin5s = float64(within) / float64(total)
	}
	res.Passed = res.CaptureRateWithin5s >= c.threshold
	if err := writeJSON(c.out, res); err != nil {
		return err
	}
	fmt.Printf("COMPARE generated=%d captured=%d capture_rate=%.4f within_%s=%.4f passed=%v\n",
		res.Generated, res.Captured, res.CaptureRate, c.window, res.CaptureRateWithin5s, res.Passed)
	return nil
}

func connKey(proto, local string, lport uint16, remote string, rport uint16) string {
	return fmt.Sprintf("%s|%s|%s", proto,
		net.JoinHostPort(local, strconv.Itoa(int(lport))),
		net.JoinHostPort(remote, strconv.Itoa(int(rport))))
}

func readAgentEvents(path string) (map[string]*capturedEntry, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer func() { _ = f.Close() }()
	out := make(map[string]*capturedEntry)
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 0, 64*1024), 4*1024*1024)
	lineNo := 0
	for sc.Scan() {
		lineNo++
		line := sc.Bytes()
		if len(line) == 0 {
			continue
		}
		var ev agentEvent
		if err := json.Unmarshal(line, &ev); err != nil {
			return nil, fmt.Errorf("events line %d: %w", lineNo, err)
		}
		key := ev.Key
		if key == "" && ev.Conn.Proto != "" {
			key = connKey(ev.Conn.Proto, ev.Conn.LocalAddr, ev.Conn.LocalPort, ev.Conn.RemoteAddr, ev.Conn.RemotePort)
		}
		if key == "" {
			continue
		}
		ts := ev.Time
		if ts.IsZero() {
			ts = ev.FirstSeen
		}
		e, ok := out[key]
		if !ok {
			e = &capturedEntry{eventTime: ts, sources: map[string]bool{}}
			out[key] = e
		} else if ev.Kind != "closed" && (e.eventTime.IsZero() || ts.Before(e.eventTime)) {
			e.eventTime = ts
		}
		if ev.Kind != "closed" && ev.Source != "" {
			e.sources[ev.Source] = true
		}
	}
	if err := sc.Err(); err != nil {
		return nil, err
	}
	return out, nil
}

func summarizeLatency(vals []float64) latencyStats {
	if len(vals) == 0 {
		return latencyStats{}
	}
	s := append([]float64(nil), vals...)
	sort.Float64s(s)
	var sum float64
	for _, v := range s {
		sum += v
	}
	pct := func(p float64) float64 {
		if len(s) == 1 {
			return s[0]
		}
		idx := int(float64(len(s)-1)*p + 0.5)
		if idx < 0 {
			idx = 0
		}
		if idx >= len(s) {
			idx = len(s) - 1
		}
		return s[idx]
	}
	round := func(v float64) float64 { return float64(int64(v*10+0.5)) / 10 }
	return latencyStats{
		Min:  round(s[0]),
		P50:  round(pct(0.50)),
		P95:  round(pct(0.95)),
		Max:  round(s[len(s)-1]),
		Mean: round(sum / float64(len(s))),
	}
}

func writeJSON(path string, v any) error {
	b, err := json.MarshalIndent(v, "", "  ")
	if err != nil {
		return err
	}
	b = append(b, '\n')
	if path == "" {
		fmt.Println(string(b))
		return nil
	}
	return os.WriteFile(path, b, 0o644)
}
