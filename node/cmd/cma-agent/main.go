// 轻量 Agent（PRD D-03）：CPU ≤ 2%、内存 ≤ 100 MB，10 秒采样，上报到采集节点 TCP 8443
package main

import (
	"flag"
	"log"
	"time"

	"cma/node/internal/collectors/agent"
)

func main() {
	collector := flag.String("collector", "", "采集节点地址 host:8443")
	interval := flag.Duration("interval", 10*time.Second, "采样间隔")
	flag.Parse()
	if *collector == "" {
		log.Fatal("--collector is required")
	}
	agent.Run(*collector, *interval)
}
