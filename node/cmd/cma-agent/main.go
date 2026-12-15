// 轻量 Agent（PRD D-03）：CPU ≤ 2%、内存 ≤ 100 MB，10 秒性能采样，
// 短连接采集通过 /proc/net + sock_diag 1 秒轮询，内核 ≥ 4.18 启用 eBPF 补充；
// 上报到采集节点 TCP 8443（上报协议在 T3-01 接入）。
package main

import (
	"bufio"
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"os"
	"os/signal"
	"runtime/pprof"
	"sync"
	"syscall"
	"time"

	"cma/node/internal/collectors/agent"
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
}

func main() {
	collectorAddr := flag.String("collector", "", "采集节点地址 host:8443")
	interval := flag.Duration("interval", 10*time.Second, "性能采样间隔（T3-01 使用）")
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
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if *duration > 0 {
		var cancel context.CancelFunc
		ctx, cancel = context.WithTimeout(ctx, *duration)
		defer cancel()
	}

	started := time.Now()
	if err := c.Run(ctx); err != nil {
		log.Fatalf("collector run: %v", err)
	}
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
	log.Printf("agent collector stopped mode=%s events=%d stats.new=%d captured_records=%d",
		sum.Capabilities.Mode, eventsWritten, sum.Stats.NewConnections, sum.RecordsRetained)
}
