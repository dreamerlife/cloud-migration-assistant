package executor

import (
	"context"
	"errors"
	"log"
	"sync"
)

// ErrUnsupportedMethod 没有注册对应采集方式（ssh / winrm 由 T2-03 / T2-05 注册）。
var ErrUnsupportedMethod = errors.New("executor: unsupported collection method")

// Manager 管理节点上运行中的采集任务：按 task_id 跟踪取消函数，支持 TaskControl.cancel
// 与关闭时取消全部任务并等待资源释放（T2-02）。
type Manager struct {
	exec *Executor
	mu   sync.Mutex
	run  map[string]context.CancelFunc
	wg   sync.WaitGroup
	logf func(format string, args ...any)
}

// NewManager 创建任务管理器。
func NewManager(exec *Executor) *Manager {
	logf := log.Printf
	if exec != nil {
		logf = exec.opts.Logf
	}
	return &Manager{exec: exec, run: map[string]context.CancelFunc{}, logf: logf}
}

// Start 异步启动任务；task_id 为空或已在运行时返回 false。
func (m *Manager) Start(task Task) bool {
	if m == nil || m.exec == nil || task.TaskID == "" {
		if m != nil && m.logf != nil {
			m.logf("executor: reject task with empty task_id")
		}
		return false
	}
	m.mu.Lock()
	if _, exists := m.run[task.TaskID]; exists {
		m.mu.Unlock()
		m.logf("executor: task %s is already running", task.TaskID)
		return false
	}
	ctx, cancel := context.WithCancel(context.Background())
	m.run[task.TaskID] = cancel
	m.mu.Unlock()

	m.wg.Add(1)
	go func() {
		defer m.wg.Done()
		defer func() {
			m.mu.Lock()
			delete(m.run, task.TaskID)
			m.mu.Unlock()
			cancel()
		}()
		summary := m.exec.Run(ctx, task)
		m.logf("executor: task %s finished status=%s completed=%d failed=%d",
			task.TaskID, summary.Status, summary.Completed, summary.Failed)
	}()
	return true
}

// Cancel 取消指定任务；任务不在运行返回 false。
func (m *Manager) Cancel(taskID string) bool {
	m.mu.Lock()
	cancel, ok := m.run[taskID]
	m.mu.Unlock()
	if !ok {
		return false
	}
	cancel()
	return true
}

// Running 返回指定任务是否仍在运行。
func (m *Manager) Running(taskID string) bool {
	m.mu.Lock()
	defer m.mu.Unlock()
	_, ok := m.run[taskID]
	return ok
}

// Count 返回运行中的任务数。
func (m *Manager) Count() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return len(m.run)
}

// Wait 等待全部任务结束。
func (m *Manager) Wait() { m.wg.Wait() }

// Close 取消全部运行中的任务并等待其退出（节点关闭时释放连接与协程）。
func (m *Manager) Close() {
	m.mu.Lock()
	for _, cancel := range m.run {
		cancel()
	}
	m.mu.Unlock()
	m.wg.Wait()
}

// Router 按采集方式（ssh / winrm 等）分发到对应采集器；T2-03 / T2-05 在 cma-node 中注册。
type Router struct {
	mu         sync.RWMutex
	collectors map[string]Collector
}

// NewRouter 创建采集器路由。
func NewRouter() *Router {
	return &Router{collectors: map[string]Collector{}}
}

// Register 注册采集方式对应的采集器。
func (r *Router) Register(method string, collector Collector) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.collectors[method] = collector
}

func (r *Router) lookup(method string) (Collector, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	collector, ok := r.collectors[method]
	if !ok || collector == nil {
		return nil, ErrUnsupportedMethod
	}
	return collector, nil
}

// Open 实现 Collector。
func (r *Router) Open(ctx context.Context, req Request) (Session, error) {
	collector, err := r.lookup(req.Method)
	if err != nil {
		return nil, err
	}
	return collector.Open(ctx, req)
}

// Collect 实现 Collector。
func (r *Router) Collect(ctx context.Context, req Request, session Session, exec CommandRunner) (CollectResult, error) {
	collector, err := r.lookup(req.Method)
	if err != nil {
		return CollectResult{}, err
	}
	return collector.Collect(ctx, req, session, exec)
}
