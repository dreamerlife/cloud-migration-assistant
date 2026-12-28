//go:build windows

package agent

import (
	"context"
	"encoding/json"
	"os"
	"testing"
	"time"

	wincollector "cma/node/internal/collectors/windows"
)

func TestNativeWindowsAgent(t *testing.T) {
	c := NewCollector(DefaultConfig())
	caps := c.ProbeCapabilities()
	if caps.OS != "windows" || caps.Mode != ModePoll || !caps.Fallback || caps.FallbackReason != WindowsNoEBPFReason {
		t.Fatalf("unexpected probe: %+v", caps)
	}
	pid := uint32(os.Getpid())
	if ReadProcessComm("", pid) == "" {
		t.Fatal("process name unavailable")
	}
	if args, err := ReadProcessArgs("", pid); err != nil || len(args) == 0 {
		t.Fatalf("process args unavailable: %v", err)
	}
	if _, err := readWinSystemTimes(); err != nil {
		t.Fatal(err)
	}
	if _, err := readWinMemoryUsedPercent(); err != nil {
		t.Fatal(err)
	}
	if _, err := readWinNetCounters(); err != nil {
		t.Fatal(err)
	}
	if _, err := queryWindowsTCPTable(winAFInet); err != nil {
		t.Fatal(err)
	}
	if _, err := queryWindowsUDPTable(winAFInet); err != nil {
		t.Fatal(err)
	}
	runner := LocalCommandRunner{Timeout: 30 * time.Second}
	if _, err := runner.Run(context.Background(), "hostname", false); err == nil {
		t.Fatal("linux command accepted")
	}
	if _, err := runner.Run(context.Background(), wincollector.CmdOS, true); err == nil {
		t.Fatal("sudo accepted")
	}
	result, err := runner.Run(context.Background(), wincollector.CmdOS, false)
	if err != nil || result.ExitCode != 0 || !json.Valid(result.Stdout) {
		t.Fatalf("PowerShell OS probe failed: %v, exit=%d", err, result.ExitCode)
	}
}

// 真实 PowerShell 批处理也要单独验证，不能只验证走原生接口的两个基础字段。
func TestWindowsPowerShellBatchFrames(t *testing.T) {
	cmds := []string{wincollector.CmdProcessor, wincollector.CmdTimeZoneFallback}
	result, err := (LocalCommandRunner{BatchTimeout: 25 * time.Second}).RunBatch(context.Background(), cmds)
	if err != nil {
		t.Fatal(err)
	}
	for _, cmd := range cmds {
		if result[cmd].ExitCode != 0 || !json.Valid(result[cmd].Stdout) {
			t.Fatal("invalid PowerShell batch frame")
		}
	}
}
