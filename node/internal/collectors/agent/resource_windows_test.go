//go:build windows

package agent

import (
	"context"
	"encoding/json"
	"os"
	"os/exec"
	"runtime"
	"testing"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"

	wincollector "cma/node/internal/collectors/windows"
	"cma/node/internal/whitelist"
)

// 在子进程内验证，避免作业限制污染同一测试进程中的其他用例。
func TestWindowsJobBudget(t *testing.T) {
	if agentJobHandle == 0 && os.Getenv("CMA_JOB_TEST_CHILD") != "1" {
		child := exec.Command(os.Args[0], "-test.run=^TestWindowsJobBudget$")
		child.Env = append(os.Environ(), "CMA_JOB_TEST_CHILD=1")
		if out, err := child.CombinedOutput(); err != nil {
			t.Fatalf("job test: %v %s", err, out)
		}
		return
	}
	cfg := DefaultConfig()
	// 同一进程已经启用预算时直接核对它，避免在 WinRM 作业内再次嵌套相同的 Job。
	if agentJobHandle == 0 {
		if err := ApplyProcessBudget(cfg); err != nil {
			t.Fatal(err)
		}
		defer agentCPUGovernor.close()
	}
	if runtime.GOMAXPROCS(0) != 1 {
		t.Fatal("agent runtime parallelism is not limited")
	}
	var limits windows.JOBOBJECT_EXTENDED_LIMIT_INFORMATION
	if err := windows.QueryInformationJobObject(agentJobHandle, windows.JobObjectExtendedLimitInformation, uintptr(unsafe.Pointer(&limits)), uint32(unsafe.Sizeof(limits)), nil); err != nil {
		t.Fatal(err)
	}
	if limits.BasicLimitInformation.LimitFlags&jobObjectLimitWorkingSet == 0 {
		t.Fatal("working set limit missing")
	}
	if limits.BasicLimitInformation.LimitFlags&jobObjectLimitBreakawayOK == 0 {
		t.Fatal("job must allow breakaway for delayed cleanup helper")
	}
	if windows.GetActiveProcessorCount(windows.ALL_PROCESSOR_GROUPS) <= 64 {
		mask := limits.BasicLimitInformation.Affinity
		if limits.BasicLimitInformation.LimitFlags&windows.JOB_OBJECT_LIMIT_AFFINITY == 0 || mask == 0 || mask&(mask-1) != 0 {
			t.Fatal("job must share one allowed processor")
		}
	}
	if limits.BasicLimitInformation.MinimumWorkingSetSize != 1<<20 {
		t.Fatalf("minimum working set = %d, want %d", limits.BasicLimitInformation.MinimumWorkingSetSize, 1<<20)
	}
	if limits.BasicLimitInformation.MaximumWorkingSetSize != 24<<20 {
		t.Fatalf("maximum working set = %d, want %d", limits.BasicLimitInformation.MaximumWorkingSetSize, 24<<20)
	}
	if limits.BasicLimitInformation.LimitFlags&windows.JOB_OBJECT_LIMIT_JOB_MEMORY != 0 {
		t.Fatal("commit memory limit must not be enabled: Go address-space reservations can exceed the RSS budget")
	}
	var cpu struct{ Flags, Rate uint32 }
	if err := windows.QueryInformationJobObject(agentJobHandle, windows.JobObjectCpuRateControlInformation, uintptr(unsafe.Pointer(&cpu)), uint32(unsafe.Sizeof(cpu)), nil); err != nil {
		t.Fatal(err)
	}
	if cpu.Flags&5 != 5 || cpu.Rate != max(1, uint32(float64(200/windows.GetActiveProcessorCount(windows.ALL_PROCESSOR_GROUPS))*windowsJobCPUShare)) {
		t.Fatal("CPU limit missing")
	}
	if agentCPUGovernor == nil || agentCPUGovernor.limitPercent != cfg.CPULimitPercent {
		t.Fatal("rolling-window CPU governor not started")
	}
	if _, err := jobCPUTime(); err != nil {
		t.Fatalf("job cpu accounting unavailable: %v", err)
	}
}

// 本机批量配置执行：所有配置命令均通过 windows 白名单校验；非白名单命令整批拒绝。
func TestWindowsLocalBatchRunnerWhitelist(t *testing.T) {
	if err := whitelistCheckAll(wincollector.ConfigCommands()); err != nil {
		t.Fatalf("config commands must be whitelisted: %v", err)
	}
	runner := LocalCommandRunner{}
	if _, err := runner.RunBatch(context.Background(), []string{"hostname"}); err == nil {
		t.Fatal("non-whitelisted command accepted in batch")
	}
	if _, err := runner.RunBatch(context.Background(), []string{""}); err == nil {
		t.Fatal("empty command accepted in batch")
	}
}

func whitelistCheckAll(commands []string) error {
	for _, command := range commands {
		if err := whitelist.Check(localWhitelistOS, command, false); err != nil {
			return err
		}
	}
	return nil
}

func TestWindowsBudgetPreservesWindowOnLateTick(t *testing.T) {
	g := cpuGovernor{limitPercent: 2, window: 5 * time.Second, safety: 0.75}
	start := time.Unix(100, 0)
	g.record(start, 0)
	g.record(start.Add(4*time.Second), 70*time.Millisecond)
	g.record(start.Add(3*time.Second), 20*time.Millisecond)
	used, allowed, ok := g.usage(start.Add(4 * time.Second))
	if !ok || used != 70*time.Millisecond || allowed != 60*time.Millisecond {
		t.Fatalf("lost CPU budget: %v %v", used, allowed)
	}
}

func TestWindowsLocalBatchSystemFields(t *testing.T) {
	r := LocalCommandRunner{BatchTimeout: 25 * time.Second}
	out, err := r.RunBatch(context.Background(), []string{wincollector.CmdOS, wincollector.CmdComputerSystem})
	if err != nil {
		t.Fatal(err)
	}
	var system struct{ Caption, CSName, OSArchitecture, BuildNumber, Version string }
	var machine struct {
		Name                      string
		TotalPhysicalMemory       uint64
		NumberOfLogicalProcessors int
	}
	if err := json.Unmarshal(out[wincollector.CmdOS].Stdout, &system); err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(out[wincollector.CmdComputerSystem].Stdout, &machine); err != nil {
		t.Fatal(err)
	}
	if system.Caption == "" || system.CSName == "" || system.OSArchitecture != "64-bit" || system.BuildNumber == "" || system.Version == "" || machine.Name != system.CSName || machine.TotalPhysicalMemory == 0 || machine.NumberOfLogicalProcessors <= 0 {
		t.Fatal("incomplete system fields")
	}
}
