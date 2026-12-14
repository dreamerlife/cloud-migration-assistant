// Package agent 轻量 Agent 采集循环：/proc 与 sock_diag 1 秒轮询短连接，10 秒采样性能（架构 12）。
package agent

import (
	"log"
	"time"
)

func Run(collector string, interval time.Duration) {
	t := time.NewTicker(interval)
	defer t.Stop()
	for range t.C {
		// TODO(D-03): 采集 CPU / 内存 / 磁盘 / 网络与连接，经 AgentService.Report 上报
		log.Printf("sample -> %s", collector)
	}
}
