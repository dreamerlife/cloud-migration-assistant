//go:build windows

package agent

import (
	"fmt"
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
	signal, err := windows.CreateEvent(nil, 1, 0, nil)
	if err != nil {
		return err
	}
	a.signal = signal
	path, _ := windows.UTF16PtrFromString("Security")
	query, _ := windows.UTF16PtrFromString("*[System[Provider[@Name='Microsoft-Windows-Security-Auditing'] and EventID=5156] and EventData[Data[@Name='Protocol']='17']]")
	const futureOnly = 1
	sub, _, callErr := evtSubscribe.Call(0, uintptr(signal), uintptr(unsafe.Pointer(path)), uintptr(unsafe.Pointer(query)), 0, 0, 0, futureOnly)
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
	var events [64]uintptr
	var count uint32
	ok, _, err := evtNext.Call(a.sub, uintptr(len(events)), uintptr(unsafe.Pointer(&events[0])), 0, 0, uintptr(unsafe.Pointer(&count)))
	if ok == 0 {
		if err == windows.ERROR_NO_MORE_ITEMS || err == windows.ERROR_TIMEOUT {
			return nil, windows.ResetEvent(a.signal)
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
	return conns, renderErr
}
