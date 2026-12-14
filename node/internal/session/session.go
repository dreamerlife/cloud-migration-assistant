// Package session 维护与控制台的 gRPC 双向流（架构 3.3）：断线指数退避重连、30 秒心跳、协议协商。
package session

import (
	"log"
	"time"

	"cma/node/internal/config"
)

type Session struct {
	cfg  *config.Config
	mode string
	stop chan struct{}
}

func New(cfg *config.Config, mode string) *Session {
	return &Session{cfg: cfg, mode: mode, stop: make(chan struct{})}
}

func (s *Session) Run() {
	backoff := time.Second
	for {
		select {
		case <-s.stop:
			return
		default:
		}
		if err := s.connectOnce(); err != nil {
			log.Printf("session: %v, retry in %s", err, backoff)
			time.Sleep(backoff)
			if backoff < time.Minute {
				backoff *= 2
			}
			continue
		}
		backoff = time.Second
	}
}

// connectOnce 建立 NodeService.Connect 流。
// TODO: make proto 生成代码后实现 Hello / Heartbeat / 任务分发 / 结果上报。
func (s *Session) connectOnce() error {
	<-s.stop
	return nil
}

func (s *Session) Close() { close(s.stop) }
