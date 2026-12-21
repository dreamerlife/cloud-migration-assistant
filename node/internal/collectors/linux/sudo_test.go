package linux

import (
	"context"
	"strings"
	"testing"

	"cma/node/internal/executor"
	"cma/node/internal/whitelist"
)

type mapRunner struct {
	responses map[string]executor.CommandResult
	calls     []string
}

func (m *mapRunner) Run(_ context.Context, command string, sudo bool) (executor.CommandResult, error) {
	if err := whitelist.Check("linux", command, sudo); err != nil {
		return executor.CommandResult{}, err
	}
	key := command
	if sudo {
		key = "sudo:" + command
	}
	m.calls = append(m.calls, key)
	if res, ok := m.responses[key]; ok {
		return res, nil
	}
	return executor.CommandResult{ExitCode: 1, Stderr: []byte("command failed")}, nil
}

func TestTrySudoNetworkProcess_NetstatAndLsofFallback(t *testing.T) {
	// 1) ss sudo 失败，netstat -tunap 补全成功
	m1 := &mapRunner{responses: map[string]executor.CommandResult{
		"ss -tunap": {ExitCode: 0, Stdout: []byte("Netid State Recv-Q Send-Q Local Address:Port Peer Address:Port Process\ntcp LISTEN 0 128 0.0.0.0:80 0.0.0.0:*\n")},
		"sudo:netstat -tunap": {
			ExitCode: 0,
			Stdout: []byte("Active Internet connections (servers and established)\n" +
				"Proto Recv-Q Send-Q Local Address Foreign Address State PID/Program name\n" +
				"tcp 0 0 0.0.0.0:80 0.0.0.0:* LISTEN 1234/nginx\n" +
				"tcp 0 0 10.0.0.2:40000 10.0.0.3:3306 ESTABLISHED 5678/java\n"),
		},
	}}
	s1 := &collectState{ctx: context.Background(), exec: m1, payload: &Payload{}}
	if err := collectNetwork(s1); err != nil {
		t.Fatalf("collectNetwork failed: %v", err)
	}
	if len(s1.payload.Gaps) != 0 {
		for _, g := range s1.payload.Gaps {
			if g.Item == "network_process" {
				t.Fatalf("expected no network_process gap, got %+v", s1.payload.Gaps)
			}
		}
	}
	if len(s1.payload.Network.ListeningPorts) != 1 || s1.payload.Network.ListeningPorts[0].Process != "nginx" {
		t.Fatalf("unexpected listening ports: %+v", s1.payload.Network.ListeningPorts)
	}
	if len(s1.payload.Network.Connections) != 1 || s1.payload.Network.Connections[0].Process != "java" {
		t.Fatalf("unexpected connections: %+v", s1.payload.Network.Connections)
	}

	// 2) ss 与 netstat sudo 均失败，lsof -i -n -P 补全成功
	m2 := &mapRunner{responses: map[string]executor.CommandResult{
		"ss -tunap": {ExitCode: 0, Stdout: []byte("Netid State Recv-Q Send-Q Local Address:Port Peer Address:Port Process\ntcp LISTEN 0 128 0.0.0.0:443 0.0.0.0:*\n")},
		"sudo:lsof -i -n -P": {
			ExitCode: 0,
			Stdout: []byte("COMMAND PID USER FD TYPE DEVICE SIZE/OFF NODE NAME\n" +
				"nginx 100 root 6u IPv4 123 0t0 TCP *:443 (LISTEN)\n" +
				"java 200 app 9u IPv4 456 0t0 TCP 10.0.0.2:50000->10.0.0.5:6379 (ESTABLISHED)\n"),
		},
	}}
	s2 := &collectState{ctx: context.Background(), exec: m2, payload: &Payload{}}
	if err := collectNetwork(s2); err != nil {
		t.Fatalf("collectNetwork lsof failed: %v", err)
	}
	if len(s2.payload.Network.ListeningPorts) != 1 || s2.payload.Network.ListeningPorts[0].Process != "nginx" {
		t.Fatalf("unexpected lsof listening: %+v", s2.payload.Network.ListeningPorts)
	}
	if len(s2.payload.Network.Connections) != 1 || s2.payload.Network.Connections[0].Process != "java" {
		t.Fatalf("unexpected lsof connections: %+v", s2.payload.Network.Connections)
	}
}

func TestBackfillProcessCmdline(t *testing.T) {
	m := &mapRunner{responses: map[string]executor.CommandResult{
		"sudo:cat /proc/4242/cmdline": {ExitCode: 0, Stdout: []byte("/usr/bin/java\x00-Xmx2g\x00-jar\x00app.jar")},
	}}
	s := &collectState{ctx: context.Background(), exec: m, payload: &Payload{}}
	procs := []Process{{PID: 4242, User: "app", Comm: "java", Args: ""}}
	if err := backfillProcessCmdline(s, procs); err != nil {
		t.Fatalf("backfillProcessCmdline failed: %v", err)
	}
	if procs[0].Args != "/usr/bin/java -Xmx2g -jar app.jar" {
		t.Fatalf("unexpected args: %q", procs[0].Args)
	}
	if len(s.payload.Gaps) != 0 {
		t.Fatalf("unexpected gaps: %+v", s.payload.Gaps)
	}

	// 权限不足时记录 process_cmdline gap 并停止继续重试
	mDeny := &mapRunner{responses: map[string]executor.CommandResult{}}
	sDeny := &collectState{ctx: context.Background(), exec: mDeny, payload: &Payload{}}
	procsDeny := []Process{{PID: 1001, Comm: "mysqld"}, {PID: 1002, Comm: "redis-server"}}
	if err := backfillProcessCmdline(sDeny, procsDeny); err != nil {
		t.Fatalf("backfillProcessCmdline deny failed: %v", err)
	}
	if len(mDeny.calls) != 1 || !strings.HasPrefix(mDeny.calls[0], "sudo:cat /proc/1001/cmdline") {
		t.Fatalf("expected single sudo cmdline attempt then stop, got %+v", mDeny.calls)
	}
	if len(sDeny.payload.Gaps) != 1 || sDeny.payload.Gaps[0].Item != "process_cmdline" {
		t.Fatalf("expected process_cmdline gap, got %+v", sDeny.payload.Gaps)
	}
}
