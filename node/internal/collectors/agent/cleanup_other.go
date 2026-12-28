//go:build !windows

package agent

import "errors"

// deferRemoveAgentFiles 非 Windows 平台不支持延迟清理正在运行的程序文件。
func deferRemoveAgentFiles(string, []string, int) error {
	return errors.New("deferred program cleanup is only supported on windows")
}
