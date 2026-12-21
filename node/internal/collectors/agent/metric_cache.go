package agent

import (
	"sync"

	nodev1 "cma/node/internal/pb/nodev1"
)

// DefaultMetricCacheSize 节点侧暂存的 Agent 指标点上界（防无界内存增长；T3-11 起生产路径由 aggregator 承接，本缓存保留作回退端口）。
const DefaultMetricCacheSize = 5000

// MetricCache 有界内存指标缓存，实现 MetricSink；超出容量时丢弃最旧的点并累计 dropped。
type MetricCache struct {
	mu      sync.Mutex
	max     int
	points  []*nodev1.MetricPoint
	dropped uint64
}

// NewMetricCache 创建指定容量的指标缓存；max <= 0 使用默认值。
func NewMetricCache(max int) *MetricCache {
	if max <= 0 {
		max = DefaultMetricCacheSize
	}
	return &MetricCache{max: max, points: make([]*nodev1.MetricPoint, 0, min(max, 256))}
}

// Consume 实现 MetricSink：追加指标点（强制写入 host_ip）。
func (c *MetricCache) Consume(hostIP string, points []*nodev1.MetricPoint) {
	c.mu.Lock()
	defer c.mu.Unlock()
	for _, p := range points {
		if p == nil {
			continue
		}
		cp := &nodev1.MetricPoint{
			HostIp: hostIP,
			Metric: p.GetMetric(),
			Ts:     p.GetTs(),
			Avg:    p.GetAvg(),
			Max:    p.GetMax(),
		}
		if len(c.points) >= c.max {
			drop := len(c.points) - c.max + 1
			if drop > len(c.points) {
				drop = len(c.points)
			}
			c.points = append(c.points[:0], c.points[drop:]...)
			c.dropped += uint64(drop)
		}
		c.points = append(c.points, cp)
	}
}

// Len 返回当前缓存的指标点数。
func (c *MetricCache) Len() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return len(c.points)
}

// Dropped 返回因超出容量被丢弃的指标点数。
func (c *MetricCache) Dropped() uint64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.dropped
}

// Snapshot 返回当前缓存点的副本。
func (c *MetricCache) Snapshot() []*nodev1.MetricPoint {
	c.mu.Lock()
	defer c.mu.Unlock()
	out := make([]*nodev1.MetricPoint, len(c.points))
	copy(out, c.points)
	return out
}
