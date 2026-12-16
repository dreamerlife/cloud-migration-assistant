package session

import "sync/atomic"

// SeqSource 分配节点上行上报的序号（架构 9 断连续传）。
//
// 序号必须跨连接单调递增：控制台按 (node_id, seq) 记账并保留 14 天，
// 重连后若序号归零，后续上报会被判为重复序号而跳过业务处理。
// 心跳与证书续签请求不带序号（seq = 0），不占用本序号空间。
//
// T1-09 提供进程内实现；T1-10 的本地 SQLite 队列提供跨重启的持久实现。
type SeqSource interface {
	// Next 返回下一个上报序号，必须大于此前返回过的任何序号。
	Next() uint64
}

// memorySeq 进程内单调序号，跨重连保持递增，进程重启后归零。
// 仅用于尚未接入本地队列的场景；生产节点应由 T1-10 的持久实现替换。
type memorySeq struct {
	last atomic.Uint64
}

func (m *memorySeq) Next() uint64 { return m.last.Add(1) }

// NewMemorySeq 创建进程内单调序号分配器。
func NewMemorySeq() SeqSource { return &memorySeq{} }
