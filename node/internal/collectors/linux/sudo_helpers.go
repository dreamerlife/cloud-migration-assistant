package linux

import (
	"fmt"
	"strconv"
	"strings"
)

const maxSudoCmdlineProcs = 50

// trySudoNetworkProcess 按 PRD 3.2.3 顺序尝试白名单 sudo 命令补全连接对应进程。
func trySudoNetworkProcess(s *collectState) ([]ListeningPort, []Connection, bool, error) {
	attempts := []struct {
		cmd   string
		parse func(string) ([]ListeningPort, []Connection, bool)
	}{
		{"ss -tunap", parseSS},
		{"netstat -tunap", parseNetstat},
		{"lsof -i -n -P", parseLsof},
	}
	for _, a := range attempts {
		res, err := s.run(a.cmd, true)
		if err != nil {
			return nil, nil, false, err
		}
		if !ok(res) {
			continue
		}
		listening, connections, missing := a.parse(string(res.Stdout))
		if (len(listening) > 0 || len(connections) > 0) && (!missing || hasProcess(listening, connections)) {
			return listening, connections, true, nil
		}
	}
	return nil, nil, false, nil
}

// backfillProcessCmdline 对 ps 输出中缺少 args 的进程尝试 PRD 3.2.3 白名单 sudo cat /proc/<pid>/cmdline 补全。
func backfillProcessCmdline(s *collectState, procs []Process) error {
	attempts := 0
	for i := range procs {
		if procs[i].PID <= 0 || strings.TrimSpace(procs[i].Args) != "" {
			continue
		}
		if attempts >= maxSudoCmdlineProcs {
			break
		}
		attempts++
		cmd := fmt.Sprintf("cat /proc/%d/cmdline", procs[i].PID)
		res, err := s.run(cmd, true)
		if err != nil {
			return err
		}
		if !ok(res) {
			s.gap("process_cmdline", "sudo unavailable or permission denied")
			return nil
		}
		cmdline := strings.TrimSpace(strings.ReplaceAll(string(res.Stdout), "\x00", " "))
		if cmdline != "" {
			procs[i].Args = cmdline
		}
	}
	return nil
}

// parseNetstat 解析 netstat -tunap 输出，提取监听端口与连接及进程归属。
func parseNetstat(output string) ([]ListeningPort, []Connection, bool) {
	var listening []ListeningPort
	var connections []Connection
	missing := false
	for _, raw := range strings.Split(output, "\n") {
		line := strings.TrimSpace(raw)
		if line == "" || strings.HasPrefix(line, "Active") || strings.HasPrefix(line, "Proto") {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 6 {
			continue
		}
		proto := strings.ToLower(fields[0])
		if !strings.HasPrefix(proto, "tcp") && !strings.HasPrefix(proto, "udp") {
			continue
		}
		localAddr, localPort := splitHostPort(fields[3])
		remoteAddr, remotePort := splitHostPort(fields[4])
		state := ""
		pidProgIdx := 5
		if strings.HasPrefix(proto, "tcp") {
			state = fields[5]
			pidProgIdx = 6
		}
		procName, pid := "", 0
		if len(fields) > pidProgIdx {
			pp := fields[pidProgIdx]
			if pp != "-" {
				parts := strings.SplitN(pp, "/", 2)
				pid, _ = strconv.Atoi(parts[0])
				if len(parts) == 2 {
					procName = parts[1]
				}
			} else {
				missing = true
			}
		} else {
			missing = true
		}
		if state == "LISTEN" || (strings.HasPrefix(proto, "udp") && remotePort == 0) {
			listening = append(listening, ListeningPort{
				Protocol: proto, Address: localAddr, Port: localPort, Process: procName, PID: pid,
			})
		} else {
			connections = append(connections, Connection{
				Protocol: proto, LocalAddress: localAddr, LocalPort: localPort,
				RemoteAddress: remoteAddr, RemotePort: remotePort, State: state, Process: procName, PID: pid,
			})
		}
	}
	return listening, connections, missing
}

// parseLsof 解析 lsof -i -n -P 输出，提取监听端口与连接及进程归属。
func parseLsof(output string) ([]ListeningPort, []Connection, bool) {
	var listening []ListeningPort
	var connections []Connection
	for _, raw := range strings.Split(output, "\n") {
		line := strings.TrimSpace(raw)
		if line == "" || strings.HasPrefix(line, "COMMAND") {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 9 {
			continue
		}
		procName := fields[0]
		pid, _ := strconv.Atoi(fields[1])
		proto := strings.ToLower(fields[7])
		nameField := fields[8]
		state := ""
		if len(fields) >= 10 {
			state = strings.Trim(fields[9], "()")
		}
		if strings.Contains(nameField, "->") {
			parts := strings.SplitN(nameField, "->", 2)
			localAddr, localPort := splitHostPort(parts[0])
			remoteAddr, remotePort := splitHostPort(parts[1])
			connections = append(connections, Connection{
				Protocol: proto, LocalAddress: localAddr, LocalPort: localPort,
				RemoteAddress: remoteAddr, RemotePort: remotePort, State: state, Process: procName, PID: pid,
			})
		} else {
			localAddr, localPort := splitHostPort(nameField)
			listening = append(listening, ListeningPort{
				Protocol: proto, Address: localAddr, Port: localPort, Process: procName, PID: pid,
			})
		}
	}
	return listening, connections, false
}
