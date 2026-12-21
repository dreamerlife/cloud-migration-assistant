//go:build linux || darwin

package agent

import "golang.org/x/sys/unix"

// DiskUsagePercent 返回指定挂载点的磁盘使用率（0~100）；不可用时返回 -1。
func DiskUsagePercent(path string) float64 {
	if path == "" {
		path = "/"
	}
	var st unix.Statfs_t
	if err := unix.Statfs(path, &st); err != nil {
		return -1
	}
	total := uint64(st.Blocks) * uint64(st.Bsize)
	if total == 0 {
		return -1
	}
	avail := uint64(st.Bavail) * uint64(st.Bsize)
	if avail > total {
		avail = total
	}
	return float64(total-avail) * 100.0 / float64(total)
}
