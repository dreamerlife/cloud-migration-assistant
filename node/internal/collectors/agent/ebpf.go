package agent

import "context"

// ebpfSource 是已成功加载并挂载的 eBPF 事件源抽象（测试可注入替身）。
type ebpfSource interface {
	// Read 阻塞读取 perf 事件并回调 emit，直到 ctx 取消或发生不可恢复错误。
	Read(ctx context.Context, emit func(EBPFConn)) error
	// LostSamples 返回内核侧因缓冲区满丢失的事件数。
	LostSamples() uint64
	// Close 释放 eBPF 资源（幂等）。
	Close() error
}

// startEBPFSource 平台加载入口（测试可替换为模拟实现）。
var startEBPFSource = startEBPFPlatform
