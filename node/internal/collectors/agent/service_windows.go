//go:build windows

package agent

import (
	"errors"
	"fmt"
	"strings"
	"syscall"
	"time"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/mgr"
)

// WindowsServiceName Windows 服务名（SCM 注册名）。
const WindowsServiceName = "CmaAgent"

const (
	windowsServiceDisplayName = "Cloud Migration Assistant Agent"
	windowsServiceDescription = "云迁移助手（CMA）轻量采集 Agent：性能、连接与配置采集"
	windowsServiceStopTimeout = 15 * time.Second
	windowsServiceExitWait    = 30 * time.Second
)

// IsWindowsService 判断当前进程是否由服务控制管理器（SCM）启动。
func IsWindowsService() bool {
	ok, err := svc.IsWindowsService()
	return err == nil && ok
}

// InstallWindowsService 注册（或更新）自动启动的 Windows 服务 CmaAgent。
// exePath 为 cma-agent.exe 绝对路径；args 为服务启动时传入的参数（不含 --install-service）。
func InstallWindowsService(exePath string, args []string) error {
	m, err := mgr.Connect()
	if err != nil {
		return fmt.Errorf("connect service manager: %w", err)
	}
	defer func() { _ = m.Disconnect() }()

	commandLine := serviceCommandLine(exePath, args)
	if s, openErr := m.OpenService(WindowsServiceName); openErr == nil {
		defer func() { _ = s.Close() }()
		cfg, cfgErr := s.Config()
		if cfgErr != nil {
			return fmt.Errorf("read existing service config: %w", cfgErr)
		}
		cfg.StartType = mgr.StartAutomatic
		cfg.DisplayName = windowsServiceDisplayName
		cfg.Description = windowsServiceDescription
		cfg.BinaryPathName = commandLine
		if err := s.UpdateConfig(cfg); err != nil {
			return fmt.Errorf("update service config: %w", err)
		}
		return nil
	} else if !errors.Is(openErr, windows.ERROR_SERVICE_DOES_NOT_EXIST) {
		return fmt.Errorf("open existing service: %w", openErr)
	}

	if _, err := m.CreateService(WindowsServiceName, exePath, mgr.Config{
		StartType:   mgr.StartAutomatic,
		DisplayName: windowsServiceDisplayName,
		Description: windowsServiceDescription,
	}, args...); err != nil {
		return fmt.Errorf("create service: %w", err)
	}
	return nil
}

// serviceCommandLine 按 Windows 命令行转义规则拼装服务二进制路径与启动参数。
func serviceCommandLine(exePath string, args []string) string {
	parts := make([]string, 0, len(args)+1)
	parts = append(parts, syscall.EscapeArg(exePath))
	for _, a := range args {
		parts = append(parts, syscall.EscapeArg(a))
	}
	return strings.Join(parts, " ")
}

// UninstallWindowsService 停止并删除 CmaAgent 服务；服务不存在视为成功。
func UninstallWindowsService() error {
	m, err := mgr.Connect()
	if err != nil {
		return fmt.Errorf("connect service manager: %w", err)
	}
	defer func() { _ = m.Disconnect() }()
	s, err := m.OpenService(WindowsServiceName)
	if err != nil {
		if errors.Is(err, windows.ERROR_SERVICE_DOES_NOT_EXIST) {
			return nil
		}
		return fmt.Errorf("open service: %w", err)
	}
	defer func() { _ = s.Close() }()

	_ = disableWindowsService(s)
	if st, qErr := s.Query(); qErr == nil && st.State != svc.Stopped {
		_, _ = s.Control(svc.Stop)
		waitForServiceStopped(s, windowsServiceStopTimeout)
	}
	if err := s.Delete(); err != nil {
		return fmt.Errorf("delete service: %w", err)
	}
	return nil
}

func disableWindowsService(s *mgr.Service) error {
	cfg, err := s.Config()
	if err != nil {
		return fmt.Errorf("read service config: %w", err)
	}
	cfg.StartType = mgr.StartDisabled
	if err := s.UpdateConfig(cfg); err != nil {
		return fmt.Errorf("disable service: %w", err)
	}
	return nil
}

func waitForServiceStopped(s *mgr.Service, timeout time.Duration) bool {
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		if st, err := s.Query(); err == nil && st.State == svc.Stopped {
			return true
		}
		time.Sleep(200 * time.Millisecond)
	}
	return false
}

// RunAsWindowsService 以 Windows 服务方式运行直到 SCM 请求 Stop/Shutdown。
// onStop 在收到停止请求时调用（取消 Agent 运行上下文）；finished 在 Agent 主流程退出后关闭，
// 处理器等待其关闭后向 SCM 回报 Stopped（最多等待 30 秒）。
func RunAsWindowsService(name string, onStop func(), finished <-chan struct{}) error {
	return svc.Run(name, &windowsServiceHandler{onStop: onStop, finished: finished})
}

type windowsServiceHandler struct {
	onStop   func()
	finished <-chan struct{}
}

// Execute 实现 svc.Handler：报告 Running 并接受 Stop/Shutdown，收到后取消运行并优雅回报 Stopped。
func (h *windowsServiceHandler) Execute(_ []string, requests <-chan svc.ChangeRequest, status chan<- svc.Status) (bool, uint32) {
	const accepted = svc.AcceptStop | svc.AcceptShutdown
	status <- svc.Status{State: svc.StartPending}
	status <- svc.Status{State: svc.Running, Accepts: accepted}
	for req := range requests {
		switch req.Cmd {
		case svc.Interrogate:
			status <- req.CurrentStatus
		case svc.Stop, svc.Shutdown:
			status <- svc.Status{State: svc.StopPending}
			if h.onStop != nil {
				h.onStop()
			}
			if h.finished != nil {
				select {
				case <-h.finished:
				case <-time.After(windowsServiceExitWait):
				}
			}
			status <- svc.Status{State: svc.Stopped}
			return false, 0
		default:
			status <- req.CurrentStatus
		}
	}
	return false, 0
}

// controlPlatformStop 远程 stop：禁用服务启动并请求 SCM 停止（仅 Windows 服务模式有效）。
func (h *ControlHandler) controlPlatformStop() error {
	if h.WindowsServiceName == "" {
		return nil
	}
	m, err := mgr.Connect()
	if err != nil {
		return fmt.Errorf("connect service manager: %w", err)
	}
	defer func() { _ = m.Disconnect() }()
	s, err := m.OpenService(h.WindowsServiceName)
	if err != nil {
		if errors.Is(err, windows.ERROR_SERVICE_DOES_NOT_EXIST) {
			return nil
		}
		return fmt.Errorf("open service: %w", err)
	}
	defer func() { _ = s.Close() }()
	if err := disableWindowsService(s); err != nil {
		return err
	}
	if st, qErr := s.Query(); qErr == nil && st.State != svc.Stopped {
		_, _ = s.Control(svc.Stop)
	}
	return nil
}

// controlPlatformUninstall 远程 uninstall：禁用并删除服务记录（工作目录与配置目录由 Handle 清理）。
func (h *ControlHandler) controlPlatformUninstall() error {
	if h.WindowsServiceName == "" {
		return nil
	}
	m, err := mgr.Connect()
	if err != nil {
		return fmt.Errorf("connect service manager: %w", err)
	}
	defer func() { _ = m.Disconnect() }()
	s, err := m.OpenService(h.WindowsServiceName)
	if err != nil {
		if errors.Is(err, windows.ERROR_SERVICE_DOES_NOT_EXIST) {
			return nil
		}
		return fmt.Errorf("open service: %w", err)
	}
	defer func() { _ = s.Close() }()
	_ = disableWindowsService(s)
	if st, qErr := s.Query(); qErr == nil && st.State != svc.Stopped {
		_, _ = s.Control(svc.Stop)
	}
	if err := s.Delete(); err != nil && !errors.Is(err, windows.ERROR_SERVICE_MARKED_FOR_DELETE) {
		return fmt.Errorf("delete service: %w", err)
	}
	return nil
}
