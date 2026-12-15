//go:build linux

package agent

import (
	"bytes"
	"context"
	_ "embed"
	"errors"
	"fmt"
	"sync"
	"sync/atomic"
	"time"

	"github.com/cilium/ebpf"
	"github.com/cilium/ebpf/link"
	"github.com/cilium/ebpf/perf"
	"github.com/cilium/ebpf/rlimit"
)

// ebpfObject 为 agent_sock.bpf.c 编译产物（clang -target bpf，含 BTF/CO-RE 重定位）。
//
//go:embed agent_sock.o
var ebpfObject []byte

type ebpfLinuxSource struct {
	coll   *ebpf.Collection
	link   link.Link
	reader *perf.Reader
	lost   atomic.Uint64
	once   sync.Once
}

// startEBPFPlatform 加载 CO-RE eBPF 程序并挂载 raw_tracepoint/inet_sock_set_state。
// 内核 < 4.18（调用方已判断）、无 BTF、缺少权限或跟踪点不存在时返回错误，由采集器回退到轮询。
func startEBPFPlatform() (ebpfSource, error) {
	// 5.11+ 内核不再需要 RLIMIT_MEMLOCK；老内核（4.18~5.10）需要提升限制。
	if err := rlimit.RemoveMemlock(); err != nil {
		return nil, fmt.Errorf("remove memlock limit: %w", err)
	}
	spec, err := ebpf.LoadCollectionSpecFromReader(bytes.NewReader(ebpfObject))
	if err != nil {
		return nil, fmt.Errorf("parse ebpf object: %w", err)
	}
	coll, err := ebpf.NewCollection(spec)
	if err != nil {
		return nil, fmt.Errorf("load ebpf collection (CO-RE/BTF): %w", err)
	}
	events := coll.Maps["events"]
	if events == nil {
		coll.Close()
		return nil, errors.New("ebpf map events not found")
	}
	rd, err := perf.NewReader(events, 16*1024)
	if err != nil {
		coll.Close()
		return nil, fmt.Errorf("create perf reader: %w", err)
	}
	// 兼容不同内核版本的 tracepoint 参数签名：
	// 先尝试 4 参数版本（sk, other, oldstate, newstate）；若内核只接受 3 参数版本
	// （sk, oldstate, newstate），挂载会返回 EINVAL（ctx 访问越界），再尝试 3 参数版本。
	lnk, err := attachTracepointVariant(coll, "handle_inet_sock_set_state_4")
	if err != nil {
		lnk2, err2 := attachTracepointVariant(coll, "handle_inet_sock_set_state_3")
		if err2 != nil {
			_ = rd.Close()
			coll.Close()
			return nil, fmt.Errorf("attach raw tracepoint inet_sock_set_state: 4-arg: %v; 3-arg: %w", err, err2)
		}
		lnk = lnk2
	}
	return &ebpfLinuxSource{coll: coll, link: lnk, reader: rd}, nil
}

func attachTracepointVariant(coll *ebpf.Collection, progName string) (link.Link, error) {
	prog := coll.Programs[progName]
	if prog == nil {
		return nil, fmt.Errorf("ebpf program %s not found", progName)
	}
	return link.AttachRawTracepoint(link.RawTracepointOptions{
		Name:    "inet_sock_set_state",
		Program: prog,
	})
}

func (s *ebpfLinuxSource) Read(ctx context.Context, emit func(EBPFConn)) error {
	done := make(chan struct{})
	defer close(done)
	go func() {
		select {
		case <-ctx.Done():
			_ = s.reader.Close()
		case <-done:
		}
	}()
	for {
		rec, err := s.reader.Read()
		if err != nil {
			if errors.Is(err, perf.ErrClosed) || ctx.Err() != nil {
				return nil
			}
			return fmt.Errorf("read perf events: %w", err)
		}
		if rec.LostSamples > 0 {
			s.lost.Add(rec.LostSamples)
		}
		if len(rec.RawSample) == 0 {
			continue
		}
		ev, err := DecodeEBPFEvent(rec.RawSample, time.Now())
		if err != nil {
			// 罕见畸形/非 TCP 事件，跳过即可，不影响采集循环。
			continue
		}
		emit(ev)
	}
}

func (s *ebpfLinuxSource) LostSamples() uint64 {
	return s.lost.Load()
}

func (s *ebpfLinuxSource) Close() error {
	var firstErr error
	s.once.Do(func() {
		if s.reader != nil {
			firstErr = s.reader.Close()
		}
		if s.link != nil {
			if err := s.link.Close(); err != nil && firstErr == nil {
				firstErr = err
			}
		}
		if s.coll != nil {
			s.coll.Close()
		}
	})
	return firstErr
}
