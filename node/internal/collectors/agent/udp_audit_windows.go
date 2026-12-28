//go:build windows

package agent

import (
	"fmt"
	"runtime"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	eventAPI     = windows.NewLazySystemDLL("wevtapi.dll")
	evtSubscribe = eventAPI.NewProc("EvtSubscribe")
	evtNext      = eventAPI.NewProc("EvtNext")
	evtRender    = eventAPI.NewProc("EvtRender")
	evtClose     = eventAPI.NewProc("EvtClose")
)

type udpAudit struct {
	sub     uintptr
	signal  windows.Handle
	retryAt time.Time
}

func (a *udpAudit) close() {
	if a.sub != 0 {
		_, _, _ = evtClose.Call(a.sub)
		a.sub = 0
	}
	if a.signal != 0 {
		_ = windows.CloseHandle(a.signal)
		a.signal = 0
	}
}

func (a *udpAudit) open() error {
	// 首轮主动枚举到 ERROR_NO_MORE_ITEMS，Windows 才会为后续事件发出通知。
	signal, err := windows.CreateEvent(nil, 1, 1, nil)
	if err != nil {
		return err
	}
	a.signal = signal
	path, _ := windows.UTF16PtrFromString("Security")
	query, _ := windows.UTF16PtrFromString(udpAuditEventQuery)
	const futureOnly = 1
	sub, _, callErr := evtSubscribe.Call(0, uintptr(signal), uintptr(unsafe.Pointer(path)), uintptr(unsafe.Pointer(query)), 0, 0, 0, futureOnly)
	// 指针仅通过 uintptr 参数传入系统调用：显式保活，避免 GC 在首次轮询的分配点回收参数缓冲。
	runtime.KeepAlive(path)
	runtime.KeepAlive(query)
	if sub == 0 {
		a.close()
		return fmt.Errorf("UDP event subscription: %w", callErr)
	}
	a.sub = sub
	return nil
}

// 每轮最多拉取 64 个新事件，渲染缓冲上限 32 KiB，零超时，不追溯历史或修改审计策略。
func (a *udpAudit) poll(now time.Time, endpoints []Conn) ([]Conn, error) {
	if a.sub == 0 {
		if now.Before(a.retryAt) {
			return nil, nil
		}
		a.retryAt = now.Add(time.Minute)
		if err := a.open(); err != nil {
			return nil, err
		}
	}
	// 拉取式订阅只有在系统发出信号后才能枚举。先复位再读取，避免覆盖读取期间到达的新信号。
	state, err := windows.WaitForSingleObject(a.signal, 0)
	if err != nil {
		return nil, fmt.Errorf("UDP event wait: %w", err)
	}
	if state == uint32(windows.WAIT_TIMEOUT) {
		return nil, nil
	}
	if state != windows.WAIT_OBJECT_0 {
		return nil, fmt.Errorf("UDP event wait: unexpected status %d", state)
	}
	if err := windows.ResetEvent(a.signal); err != nil {
		return nil, fmt.Errorf("UDP event reset: %w", err)
	}
	var events [64]uintptr
	var count uint32
	ok, _, err := evtNext.Call(a.sub, uintptr(len(events)), uintptr(unsafe.Pointer(&events[0])), 0, 0, uintptr(unsafe.Pointer(&count)))
	if ok == 0 {
		// 无新事件时 EvtNext 返回 FALSE；部分系统在无事件时不会设置 last error，按无事件处理而不是记错。
		if err == nil || err == windows.ERROR_NO_MORE_ITEMS || err == windows.ERROR_TIMEOUT {
			return nil, nil
		}
		a.close()
		return nil, fmt.Errorf("UDP event read: %w", err)
	}
	var buf [16384]uint16
	var conns []Conn
	var renderErr error
	const eventXML = 1
	for _, h := range events[:count] {
		var used, props uint32
		ok, _, err := evtRender.Call(0, h, eventXML, unsafe.Sizeof(buf), uintptr(unsafe.Pointer(&buf[0])), uintptr(unsafe.Pointer(&used)), uintptr(unsafe.Pointer(&props)))
		_, _, _ = evtClose.Call(h)
		if ok == 0 {
			renderErr = fmt.Errorf("UDP event render: %w", err)
			continue
		}
		if cn, matched := auditUDPConn(windows.UTF16ToString(buf[:used/2]), now, endpoints); matched {
			conns = append(conns, cn)
		}
	}
	// 即使本轮不足 64 条也需要再枚举至无数据，避免订阅在第一批之后不再通知。
	// 每轮最多一批，下一轮继续，不在主循环中无限排空。
	if err := windows.SetEvent(a.signal); err != nil {
		return conns, fmt.Errorf("UDP event rearm: %w", err)
	}
	return conns, renderErr
}
