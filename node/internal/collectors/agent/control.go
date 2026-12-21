package agent

import (
	"errors"
	"fmt"
	"os"
	"os/exec"
	"sync"
)

// 远程控制动作常量。
const (
	ControlActionStop      = "stop"
	ControlActionUninstall = "uninstall"
)

// BoundedQueue 内存有界 FIFO 缓冲队列，超出容量时丢弃最旧元素以防 OOM（严守 ≤ 100 MB 上限）。
type BoundedQueue[T any] struct {
	mu      sync.Mutex
	maxSize int
	items   []T
	dropped uint64
}

// NewBoundedQueue 创建指定最大容量的有界缓冲队列。
func NewBoundedQueue[T any](maxSize int) *BoundedQueue[T] {
	if maxSize <= 0 {
		maxSize = 1024
	}
	return &BoundedQueue[T]{
		maxSize: maxSize,
		items:   make([]T, 0, min(maxSize, 256)),
	}
}

// Push 入队；若已满则丢弃队首最旧元素并计入 dropped。
func (q *BoundedQueue[T]) Push(v T) {
	q.mu.Lock()
	defer q.mu.Unlock()
	if len(q.items) >= q.maxSize {
		copy(q.items, q.items[1:])
		q.items = q.items[:len(q.items)-1]
		q.dropped++
	}
	q.items = append(q.items, v)
}

// Prepend 将一批较旧元素按原顺序放回队首（失败重试时保持时间戳顺序），超出容量时丢弃最旧元素。
func (q *BoundedQueue[T]) Prepend(items []T) {
	if len(items) == 0 {
		return
	}
	q.mu.Lock()
	defer q.mu.Unlock()
	combined := make([]T, 0, len(items)+len(q.items))
	combined = append(combined, items...)
	combined = append(combined, q.items...)
	if len(combined) > q.maxSize {
		drop := len(combined) - q.maxSize
		combined = combined[drop:]
		q.dropped += uint64(drop)
	}
	q.items = combined
}

// Drain 一次性取出并清空当前队列元素。
func (q *BoundedQueue[T]) Drain() []T {
	q.mu.Lock()
	defer q.mu.Unlock()
	if len(q.items) == 0 {
		return nil
	}
	out := make([]T, len(q.items))
	copy(out, q.items)
	q.items = q.items[:0]
	return out
}

// Len 返回当前队列长度。
func (q *BoundedQueue[T]) Len() int {
	q.mu.Lock()
	defer q.mu.Unlock()
	return len(q.items)
}

// Dropped 返回累计因超限丢弃的元素数。
func (q *BoundedQueue[T]) Dropped() uint64 {
	q.mu.Lock()
	defer q.mu.Unlock()
	return q.dropped
}

// ControlHandler 处理远程控制指令（停止采集、卸载清理服务单元与证书/工作目录）。
type ControlHandler struct {
	WorkDir     string
	ServiceUnit string
	OnStop      func()
	RemoveFunc  func(path string) error
	// ReloadService 卸载服务单元后重载 systemd（测试可注入；默认执行 systemctl daemon-reload）。
	ReloadService func() error
}

// Handle 执行远程控制指令。
func (h *ControlHandler) Handle(action string) error {
	switch action {
	case ControlActionStop:
		if h.OnStop != nil {
			h.OnStop()
		}
		return nil
	case ControlActionUninstall:
		if h.OnStop != nil {
			h.OnStop()
		}
		rm := h.RemoveFunc
		if rm == nil {
			rm = os.RemoveAll
		}
		if h.WorkDir != "" {
			if err := rm(h.WorkDir); err != nil {
				return fmt.Errorf("cleanup workdir %q: %w", h.WorkDir, err)
			}
		}
		if h.ServiceUnit != "" {
			if err := rm(h.ServiceUnit); err != nil && !errors.Is(err, os.ErrNotExist) {
				return fmt.Errorf("remove service unit %q: %w", h.ServiceUnit, err)
			}
			if h.ReloadService != nil {
				if err := h.ReloadService(); err != nil {
					return fmt.Errorf("reload service manager: %w", err)
				}
			} else if err := exec.Command("systemctl", "daemon-reload").Run(); err != nil {
				return fmt.Errorf("reload service manager: %w", err)
			}
		}
		return nil
	default:
		return fmt.Errorf("unknown control action %q", action)
	}
}
