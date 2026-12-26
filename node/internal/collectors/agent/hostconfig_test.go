package agent

import (
	"context"
	"encoding/json"
	"errors"
	"reflect"
	"runtime"
	"strings"
	"testing"
	"time"

	"cma/node/internal/executor"
)

func TestSplitCommand(t *testing.T) {
	cases := []struct {
		in   string
		want []string
	}{
		{"uname -a", []string{"uname", "-a"}},
		{`openssl x509 -in "/etc/ssl/my cert.pem" -noout`, []string{"openssl", "x509", "-in", "/etc/ssl/my cert.pem", "-noout"}},
		{"  cat   /etc/os-release ", []string{"cat", "/etc/os-release"}},
		{"hostname", []string{"hostname"}},
		{"", nil},
	}
	for _, tc := range cases {
		got, err := SplitCommand(tc.in)
		if err != nil {
			t.Fatalf("SplitCommand(%q): %v", tc.in, err)
		}
		if !reflect.DeepEqual(got, tc.want) {
			t.Fatalf("SplitCommand(%q) = %v, want %v", tc.in, got, tc.want)
		}
	}
	if _, err := SplitCommand(`echo "unclosed`); err == nil {
		t.Fatal("expected error for unclosed quote")
	}
}

func TestLimitedBufferCapsOutput(t *testing.T) {
	b := &limitedBuffer{limit: 4}
	n, err := b.Write([]byte("abcde"))
	if err != nil || n != 5 {
		t.Fatalf("Write = %d, %v", n, err)
	}
	if !b.overflow || b.buf.String() != "abcd" {
		t.Fatalf("overflow=%v buf=%q", b.overflow, b.buf.String())
	}
}

func TestLocalCommandRunnerRejectsNonWhitelisted(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("Unix procfs 和命令夹具，Windows 见原生采集测试")
	}
	r := LocalCommandRunner{Timeout: time.Second}
	if _, err := r.Run(context.Background(), "rm -rf /", false); err == nil {
		t.Fatal("expected whitelist rejection")
	}
	if _, err := r.Run(context.Background(), "hostname", true); err == nil {
		t.Fatal("sudo only allows PRD 3.2.3 four commands")
	}
	res, err := r.Run(context.Background(), "hostname", false)
	if err != nil {
		t.Fatalf("hostname run: %v", err)
	}
	if res.ExitCode != 0 || len(strings.TrimSpace(string(res.Stdout))) == 0 {
		t.Fatalf("hostname result = %+v", res)
	}
}

type stubRunner struct {
	responses map[string]executor.CommandResult
}

func (s stubRunner) Run(_ context.Context, command string, _ bool) (executor.CommandResult, error) {
	if res, ok := s.responses[command]; ok {
		return res, nil
	}
	return executor.CommandResult{ExitCode: 127, Stderr: []byte("not found")}, nil
}

func TestCollectHostPayloadUsesAgentSource(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("Unix procfs 和命令夹具，Windows 见原生采集测试")
	}
	runner := stubRunner{responses: map[string]executor.CommandResult{
		"uname -a": {Stdout: []byte("Linux agent-host 6.10.0 #1 SMP x86_64 GNU/Linux\n")},
	}}
	now := time.Unix(1700000000, 0).UTC()
	data, err := NewCollector(DefaultConfig()).CollectHostPayload(context.Background(), "10.0.0.10", now, runner)
	if err != nil {
		t.Fatalf("CollectHostPayload: %v", err)
	}
	var payload struct {
		Source string `json:"source"`
		System struct {
			Kernel string `json:"kernel"`
			Arch   string `json:"arch"`
		} `json:"system"`
	}
	if err := json.Unmarshal(data, &payload); err != nil {
		t.Fatalf("unmarshal payload: %v", err)
	}
	if payload.Source != "agent" {
		t.Fatalf("payload source = %q, want agent", payload.Source)
	}
	if payload.System.Kernel != "6.10.0" || payload.System.Arch != "x86_64" {
		t.Fatalf("unexpected system: %+v", payload.System)
	}
	if _, err := NewCollector(DefaultConfig()).CollectHostPayload(context.Background(), "10.0.0.10", now, failingRunner{}); err == nil {
		t.Fatal("expected error for non-linux host")
	}
}

type failingRunner struct{}

func (failingRunner) Run(context.Context, string, bool) (executor.CommandResult, error) {
	return executor.CommandResult{}, errors.New("exec failed")
}
