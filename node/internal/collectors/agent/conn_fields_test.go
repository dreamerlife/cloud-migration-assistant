package agent

import "testing"

func TestMergeConnFieldsPreservesPID(t *testing.T) {
	dst := Conn{State: TCPEstablished}
	mergeConnFields(&dst, Conn{PID: 4242})
	if dst.PID != 4242 {
		t.Fatalf("PID = %d, want 4242 (merged from source)", dst.PID)
	}
	// 已有 PID 不被 0 或后续值覆盖。
	mergeConnFields(&dst, Conn{PID: 7})
	if dst.PID != 4242 {
		t.Fatalf("PID = %d, want 4242 (first value preserved)", dst.PID)
	}
}
