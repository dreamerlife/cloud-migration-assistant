//go:build windows

package agent

import (
	"os"
	"os/exec"
	"testing"
	"unsafe"

	"golang.org/x/sys/windows"
)

// 在子进程内验证，避免作业限制污染同一测试进程中的其他用例。
func TestWindowsJobBudget(t *testing.T) {
	if os.Getenv("CMA_JOB_TEST_CHILD") != "1" {
		child := exec.Command(os.Args[0], "-test.run=^TestWindowsJobBudget$")
		child.Env = append(os.Environ(), "CMA_JOB_TEST_CHILD=1")
		if out, err := child.CombinedOutput(); err != nil {
			t.Fatalf("job test: %v %s", err, out)
		}
		return
	}
	cfg := DefaultConfig()
	if err := ApplyProcessBudget(cfg); err != nil {
		t.Fatal(err)
	}
	var limits windows.JOBOBJECT_EXTENDED_LIMIT_INFORMATION
	if err := windows.QueryInformationJobObject(0, windows.JobObjectExtendedLimitInformation, uintptr(unsafe.Pointer(&limits)), uint32(unsafe.Sizeof(limits)), nil); err != nil {
		t.Fatal(err)
	}
	if limits.JobMemoryLimit != 100<<20 || limits.BasicLimitInformation.LimitFlags&windows.JOB_OBJECT_LIMIT_JOB_MEMORY == 0 {
		t.Fatal("memory limit missing")
	}
	var cpu struct{ Flags, Rate uint32 }
	if err := windows.QueryInformationJobObject(0, windows.JobObjectCpuRateControlInformation, uintptr(unsafe.Pointer(&cpu)), uint32(unsafe.Sizeof(cpu)), nil); err != nil {
		t.Fatal(err)
	}
	if cpu.Flags&5 != 5 || cpu.Rate != 200/windows.GetActiveProcessorCount(windows.ALL_PROCESSOR_GROUPS) {
		t.Fatal("CPU limit missing")
	}
}
