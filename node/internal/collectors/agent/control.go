package agent

import (
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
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
	ConfigDir   string
	ServiceUnit string
	// WindowsServiceName Windows 服务名（仅服务模式下由 main 设置；非空时远程 stop/uninstall 同步操作 SCM）。
	WindowsServiceName string
	OnStop             func()
	RemoveFunc         func(path string) error
	// ReloadService 卸载服务单元后重载 systemd（测试可注入；默认执行 systemctl daemon-reload）。
	ReloadService func() error
	// Systemctl 执行 systemctl 子命令（测试可注入；默认仅在 systemd 主机上执行）。
	Systemctl func(args ...string) error
}

func (h *ControlHandler) systemctl(args ...string) error {
	if h.Systemctl != nil {
		return h.Systemctl(args...)
	}
	if runtime.GOOS != "linux" || h.ServiceUnit == "" {
		return nil
	}
	if _, err := os.Stat("/run/systemd/system"); err != nil {
		return nil
	}
	return exec.Command("systemctl", args...).Run()
}

// Handle 执行远程控制指令。卸载先清理文件再停止进程，避免进程先退出导致清理未完成。
func (h *ControlHandler) Handle(action string) error {
	switch action {
	case ControlActionStop:
		if h.ServiceUnit != "" {
			unit := filepath.Base(h.ServiceUnit)
			_ = h.systemctl("disable", unit)
			_ = h.systemctl("stop", "--no-block", unit)
		}
		if err := h.controlPlatformStop(); err != nil {
			return err
		}
		if h.OnStop != nil {
			h.OnStop()
		}
		return nil
	case ControlActionUninstall:
		// 校验全部归属后才允许改变服务或文件。绝不递归删除调用方传入的路径。
		if err := checkAgentDir(h.WorkDir, "work"); err != nil {
			return err
		}
		if err := checkAgentDir(h.ConfigDir, "config"); err != nil {
			return err
		}
		if h.ServiceUnit != "" && (h.WindowsServiceName != "" || filepath.Base(h.ServiceUnit) != "cma-agent.service") {
			return errors.New("invalid agent unit")
		}
		rm := h.RemoveFunc
		if rm == nil {
			rm = os.Remove
		}
		if h.ServiceUnit != "" {
			_ = h.systemctl("disable", filepath.Base(h.ServiceUnit))
		}
		if err := h.controlPlatformUninstall(); err != nil {
			return err
		}
		if h.OnStop != nil {
			defer h.OnStop()
		}
		if err := cleanAgentDir(h.WorkDir, rm, "online"); err != nil {
			return err
		}
		if err := cleanAgentDir(h.ConfigDir, rm, "token", "agent.key", "agent.crt", "ca.crt"); err != nil {
			return err
		}
		if h.ServiceUnit != "" {
			if err := rm(h.ServiceUnit); err != nil && !errors.Is(err, os.ErrNotExist) {
				return fmt.Errorf("remove service unit %q: %w", h.ServiceUnit, err)
			}
			if h.ReloadService != nil {
				if err := h.ReloadService(); err != nil {
					return fmt.Errorf("reload service manager: %w", err)
				}
			} else if err := h.systemctl("daemon-reload"); err != nil {
				return fmt.Errorf("reload service manager: %w", err)
			}
			_ = h.systemctl("stop", "--no-block", filepath.Base(h.ServiceUnit))
		}
		return nil
	default:
		return fmt.Errorf("unknown control action %q", action)
	}
}

func checkAgentDir(dir, kind string) error {
	if dir == "" {
		return nil
	}
	if !filepath.IsAbs(dir) || filepath.Clean(dir) != dir || filepath.Dir(dir) == dir {
		return fmt.Errorf("unsafe agent %s directory", kind)
	}
	info, err := os.Lstat(dir)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	if !info.IsDir() || info.Mode()&os.ModeSymlink != 0 {
		return fmt.Errorf("invalid agent %s directory", kind)
	}
	marker := filepath.Join(dir, ".cma-agent")
	meta, err := os.Lstat(marker)
	if err != nil || !meta.Mode().IsRegular() || meta.Size() > 16 {
		return fmt.Errorf("unowned agent %s directory", kind)
	}
	data, err := os.ReadFile(marker)
	if err != nil || strings.TrimSpace(string(data)) != kind {
		return fmt.Errorf("invalid agent %s marker", kind)
	}
	return nil
}

func cleanAgentDir(dir string, remove func(string) error, names ...string) error {
	if dir == "" {
		return nil
	}
	for _, name := range append(names, ".cma-agent") {
		if err := remove(filepath.Join(dir, name)); err != nil && !errors.Is(err, os.ErrNotExist) {
			return fmt.Errorf("remove agent file %s: %w", name, err)
		}
	}
	// 非空目录可能有客户文件，留在原处。
	d, err := os.Open(dir)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	_, readErr := d.Readdirnames(1)
	if err := d.Close(); err != nil {
		return err
	}
	if errors.Is(readErr, io.EOF) {
		return remove(dir)
	}
	return readErr
}
