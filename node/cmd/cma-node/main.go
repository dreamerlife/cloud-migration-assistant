// 采集节点 / 迁移执行节点（架构 4.3、4.4）
package main

import (
	"flag"
	"log"
	"os"
	"os/signal"
	"syscall"

	"cma/node/internal/config"
	"cma/node/internal/session"
)

func main() {
	mode := flag.String("mode", "collect", "collect | migrate")
	cfgPath := flag.String("config", "/etc/cma/node.yaml", "配置文件")
	flag.Parse()

	if *mode != "collect" && *mode != "migrate" {
		log.Fatalf("unknown mode: %s", *mode)
	}
	cfg, err := config.Load(*cfgPath)
	if err != nil {
		log.Fatalf("load config: %v", err)
	}

	s := session.New(cfg, *mode)
	go s.Run()

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGINT, syscall.SIGTERM)
	<-sig
	s.Close()
}
