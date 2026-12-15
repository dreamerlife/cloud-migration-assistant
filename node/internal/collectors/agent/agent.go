// Package agent 实现轻量 Agent（PRD D-03）的短连接采集：
// 1 秒轮询 /proc/net/tcp{,6} 与 netlink sock_diag，内核 ≥ 4.18 时用 CO-RE eBPF
// 挂载 raw_tracepoint/inet_sock_set_state 补充捕获生命周期小于 1 秒的短连接；
// 自动回退并上报能力；提供 CPU ≤ 2%、内存 ≤ 100 MB 的资源自限。
package agent

import (
	"context"
	"log"
	"time"
)

// Run 兼容旧入口：使用默认配置持续运行采集循环，直到进程退出。
// 新的命令行入口（cmd/cma-agent）直接构造 Collector 以支持完整配置与自测输出。
func Run(collector string, interval time.Duration) {
	cfg := DefaultConfig()
	if interval > 0 {
		cfg.SampleInterval = interval
	}
	c := NewCollector(cfg)
	log.Printf("agent collector started target=%s poll_interval=%s sample_interval=%s", collector, cfg.PollInterval, cfg.SampleInterval)
	if err := c.Run(context.Background()); err != nil {
		log.Printf("agent collector stopped: %v", err)
	}
}
