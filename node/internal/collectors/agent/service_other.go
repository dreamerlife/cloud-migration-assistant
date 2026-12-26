//go:build !windows

package agent

import "errors"

// WindowsServiceName Windows 服务名；非 Windows 平台保留同名常量以便调用方编译。
const WindowsServiceName = "CmaAgent"

var errWindowsServiceUnsupported = errors.New("agent: Windows service is only supported on windows")

// IsWindowsService 非 Windows 平台始终返回 false。
func IsWindowsService() bool { return false }

// InstallWindowsService 非 Windows 平台不支持。
func InstallWindowsService(string, []string) error { return errWindowsServiceUnsupported }

// UninstallWindowsService 非 Windows 平台不支持。
func UninstallWindowsService() error { return errWindowsServiceUnsupported }

// RunAsWindowsService 非 Windows 平台不支持。
func RunAsWindowsService(string, func(), <-chan struct{}) error { return errWindowsServiceUnsupported }

func (h *ControlHandler) controlPlatformStop() error      { return nil }
func (h *ControlHandler) controlPlatformUninstall() error { return nil }

// ApplyProcessBudget 非 Windows 平台沿用采集器内的资源限制。
func ApplyProcessBudget(Config) error { return nil }
