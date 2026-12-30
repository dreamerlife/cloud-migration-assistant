package agent

import (
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"sync"
)

// 远程控制动作常量。
const (
	ControlActionStop      = "stop"
	ControlActionUninstall = "uninstall"
)

// installBackupPattern 仅匹配 installer 创建的 install-<32 位十六进制> 回滚备份目录。
var installBackupPattern = regexp.MustCompile(`^install-[0-9a-f]{32}$`)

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
	WorkDir   string
	ConfigDir string
	// BinDir Agent 程序目录（Windows 服务模式由 main 设置为可执行文件所在目录；远程 uninstall 清理程序与 EXE）。
	BinDir      string
	ServiceUnit string
	// WindowsServiceName Windows 服务名（仅服务模式下由 main 设置；非空时远程 stop/uninstall 同步操作 SCM）。
	WindowsServiceName string
	OnStop             func()
	RemoveFunc         func(path string) error
	// DeferRemove 延迟删除正在占用的程序文件（默认 Windows 退出后由独立清理进程完成；测试可注入）。
	DeferRemove func(dir string, names []string) error
	// ReloadService 卸载服务单元后重载 systemd（测试可注入；默认执行 systemctl daemon-reload）。
	ReloadService func() error
	// Systemctl 执行 systemctl 子命令（测试可注入；默认仅在 systemd 主机上执行）。
	Systemctl func(args ...string) error

	deferMu         sync.Mutex
	deferredCleanup func() error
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

// Handle 执行远程控制指令并结束 Agent 运行（兼容直接调用）；需要先回执执行结果时使用 Execute 后再 Stop。
func (h *ControlHandler) Handle(action string) error {
	if err := h.Execute(action); err != nil {
		return err
	}
	if err := h.RunDeferredCleanup(); err != nil {
		return err
	}
	h.Stop()
	return nil
}

// RunDeferredCleanup 启动退出后延迟清理（需在控制回执发送之后、Stop 之前调用）；无待清理项时为空操作。
func (h *ControlHandler) RunDeferredCleanup() error {
	h.deferMu.Lock()
	fn := h.deferredCleanup
	h.deferredCleanup = nil
	h.deferMu.Unlock()
	if fn == nil {
		return nil
	}
	return fn()
}

// scheduleDeferredRemove 登记延迟清理任务而不立即启动进程，避免卸载时清理进程与回执抢占 CPU。
func (h *ControlHandler) scheduleDeferredRemove(dir string, names []string) error {
	schedule := h.DeferRemove
	if schedule == nil {
		schedule = h.deferRemoveDefault
	}
	copied := append([]string(nil), names...)
	h.deferMu.Lock()
	h.deferredCleanup = func() error { return schedule(dir, copied) }
	h.deferMu.Unlock()
	return nil
}

// Stop 触发运行上下文取消（退出服务/进程）。
func (h *ControlHandler) Stop() {
	if h.OnStop != nil {
		h.OnStop()
	}
}

// Execute 执行远程控制指令的动作部分（禁用服务、清理目录与文件），不触发进程退出。
// 卸载先校验全部目录归属，再清理文件，避免进程先退出导致清理未完成。
func (h *ControlHandler) Execute(action string) error {
	switch action {
	case ControlActionStop:
		if h.ServiceUnit != "" {
			unit := filepath.Base(h.ServiceUnit)
			_ = h.systemctl("disable", unit)
			_ = h.systemctl("stop", "--no-block", unit)
		}
		return h.controlPlatformStop()
	case ControlActionUninstall:
		// 校验全部归属后才允许改变服务或文件。绝不递归删除调用方传入的路径。
		if err := checkAgentDir(h.WorkDir, "work"); err != nil {
			return err
		}
		if err := checkAgentDir(h.ConfigDir, "config"); err != nil {
			return err
		}
		if err := checkAgentDir(h.BinDir, "bin"); err != nil {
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
		if err := cleanAgentDir(h.WorkDir, rm, "online", "instance"); err != nil {
			return err
		}
		if err := cleanInstallBackups(h.ConfigDir); err != nil {
			return err
		}
		if err := cleanAgentDir(h.ConfigDir, rm, "token", "agent.key", "agent.crt", "ca.crt"); err != nil {
			return err
		}
		if err := cleanProgramDir(h.BinDir, rm, h.scheduleDeferredRemove, h.deferRemoveDefault, "cma-agent.exe"); err != nil {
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

func (h *ControlHandler) deferRemoveDefault(dir string, names []string) error {
	return deferRemoveAgentFiles(dir, names, os.Getpid())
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

// cleanAgentDir 仅删除列举的 Agent 专属文件；目录仍有其他文件（可能是客户业务文件）时
// 保留目录与 .cma-agent 归属标记，保证卸载后仍可重装且不误删客户文件；目录清空时一并移除标记与目录。
func cleanAgentDir(dir string, remove func(string) error, names ...string) error {
	if dir == "" {
		return nil
	}
	for _, name := range names {
		if err := remove(filepath.Join(dir, name)); err != nil && !errors.Is(err, os.ErrNotExist) {
			return fmt.Errorf("remove agent file %s: %w", name, err)
		}
	}
	entries, err := os.ReadDir(dir)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	markerPresent := false
	for _, entry := range entries {
		if entry.Name() == ".cma-agent" {
			markerPresent = true
			continue
		}
		// 目录中仍有非 Agent 文件：保留归属标记与目录，后续安装可识别为 Agent 目录。
		return nil
	}
	if markerPresent {
		if err := remove(filepath.Join(dir, ".cma-agent")); err != nil && !errors.Is(err, os.ErrNotExist) {
			return fmt.Errorf("remove agent marker: %w", err)
		}
	}
	if err := remove(dir); err != nil && !errors.Is(err, os.ErrNotExist) {
		return fmt.Errorf("remove agent directory: %w", err)
	}
	return nil
}

// cleanInstallBackups 删除配置目录下 installer 创建的 install-* 回滚备份（含证书、私钥与令牌）。
// 仅匹配严格命名的真实目录，跳过链接/重解析点与任何其他文件，避免误删客户文件。
func cleanInstallBackups(configDir string) error {
	if configDir == "" {
		return nil
	}
	entries, err := os.ReadDir(configDir)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	for _, entry := range entries {
		if !entry.IsDir() || !installBackupPattern.MatchString(entry.Name()) {
			continue
		}
		path := filepath.Join(configDir, entry.Name())
		info, err := os.Lstat(path)
		if err != nil {
			if errors.Is(err, os.ErrNotExist) {
				continue
			}
			return err
		}
		if !info.IsDir() || info.Mode()&os.ModeSymlink != 0 {
			continue
		}
		// 安装器的备份只有两层。按清单逐项移除，既不跟随目录链接，也不递归删除用户内容。
		if err := cleanBackupFiles(filepath.Join(path, "previous"), "agent.crt", "agent.key", "ca.crt", "token", "cma-agent.exe"); err != nil {
			return err
		}
		if err := cleanBackupFiles(path, "ca.crt", "cma-agent.exe"); err != nil {
			return err
		}
	}
	return nil
}

func cleanBackupFiles(dir string, names ...string) error {
	info, err := os.Lstat(dir)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	if !info.IsDir() || info.Mode()&os.ModeSymlink != 0 {
		return fmt.Errorf("invalid agent backup directory %q", dir)
	}
	for _, name := range names {
		file := filepath.Join(dir, name)
		st, err := os.Lstat(file)
		if errors.Is(err, os.ErrNotExist) {
			continue
		}
		if err != nil {
			return err
		}
		if !st.Mode().IsRegular() {
			continue
		}
		if err := os.Remove(file); err != nil {
			return fmt.Errorf("remove agent backup %s: %w", name, err)
		}
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		return err
	}
	if len(entries) == 0 {
		return os.Remove(dir)
	}
	return nil
}

// cleanProgramDir 删除程序目录中的 Agent 文件；正在运行而无法删除的文件交由延迟清理
// （进程退出后删除 EXE，再在目录为空时移除归属标记与目录），其余文件与目录保持不动。
func cleanProgramDir(dir string, remove func(string) error, deferRemove func(string, []string) error,
	platformDefer func(string, []string) error, files ...string) error {
	if dir == "" {
		return nil
	}
	var inUse []string
	for _, name := range files {
		if err := remove(filepath.Join(dir, name)); err != nil && !errors.Is(err, os.ErrNotExist) {
			inUse = append(inUse, name)
		}
	}
	if len(inUse) > 0 {
		schedule := deferRemove
		if schedule == nil {
			schedule = platformDefer
		}
		if schedule == nil {
			return fmt.Errorf("remove agent program files %v: file in use and no deferred cleanup available", inUse)
		}
		if err := schedule(dir, inUse); err != nil {
			return fmt.Errorf("schedule agent program cleanup: %w", err)
		}
		return nil
	}
	return cleanAgentDir(dir, remove)
}
