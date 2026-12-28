//go:build linux || darwin

package agent

import (
	"os"
	"path/filepath"
	"time"
)

// unixMetricSampler 从 /proc 读取原始内容并复用共享 MetricSampler 计算差分指标。
type unixMetricSampler struct {
	sampler    MetricSampler
	procRoot   string
	procNetDir string
}

func newPlatformMetricSampler(procNetDir string) PlatformMetricSampler {
	if procNetDir == "" {
		procNetDir = "/proc/net"
	}
	return &unixMetricSampler{
		procRoot:   filepath.Dir(procNetDir),
		procNetDir: procNetDir,
	}
}

// Sample 读取 /proc/stat、/proc/meminfo、/proc/diskstats、/proc/net/dev 与磁盘使用率后计算指标。
func (s *unixMetricSampler) Sample(now time.Time, diskPath string) ([]MetricSample, error) {
	readOptional := func(path string) []byte {
		data, err := os.ReadFile(path)
		if err != nil {
			return nil
		}
		return data
	}
	statData := readOptional(filepath.Join(s.procRoot, "stat"))
	memData := readOptional(filepath.Join(s.procRoot, "meminfo"))
	diskData := readOptional(filepath.Join(s.procRoot, "diskstats"))
	netData := readOptional(filepath.Join(s.procNetDir, "dev"))
	diskUsed := DiskUsagePercent(diskPath)
	return s.sampler.SampleFromProcData(now, statData, memData, diskData, netData, diskUsed)
}
