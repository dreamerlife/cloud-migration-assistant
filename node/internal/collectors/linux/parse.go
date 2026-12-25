package linux

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"time"

	"cma/node/internal/executor"
)

type collectState struct {
	ctx     context.Context
	exec    executor.CommandRunner
	payload *Payload
	now     time.Time
}

func (s *collectState) run(command string, sudo bool) (executor.CommandResult, error) {
	return s.exec.Run(s.ctx, command, sudo)
}

func (s *collectState) gap(item, reason string) {
	s.payload.Gaps = append(s.payload.Gaps, Gap{Item: item, Reason: reason})
}

func ok(res executor.CommandResult) bool { return res.ExitCode == 0 }

func notFound(res executor.CommandResult) bool {
	return res.ExitCode == 127 || strings.Contains(strings.ToLower(string(res.Stderr)), "not found")
}

// Collect 执行 Linux 无代理采集：只经受控 CommandRunner 调用白名单命令，输出统一 JSON。
func (c *Collector) Collect(ctx context.Context, req executor.Request, session executor.Session,
	exec executor.CommandRunner) (executor.CollectResult, error) {
	if exec == nil {
		return executor.CollectResult{}, errors.New("linux: command runner required")
	}
	now := c.opts.Now().UTC()
	source := c.opts.Source
	if source == "" {
		source = "ssh"
	}
	payload := &Payload{
		SchemaVersion: SchemaVersion,
		CollectedAt:   now.Format(time.RFC3339),
		Source:        source,
	}
	state := &collectState{ctx: ctx, exec: exec, payload: payload, now: now}

	unameRes, err := state.run("uname -a", false)
	if err != nil {
		return executor.CollectResult{}, err
	}
	if !ok(unameRes) || !strings.Contains(string(unameRes.Stdout), "Linux") {
		return executor.CollectResult{}, &collectorError{reason: executor.ReasonOSUnsupported,
			err: errors.New("linux: target is not a supported linux host")}
	}
	payload.System.Kernel, payload.System.Arch = parseUname(string(unameRes.Stdout))

	for _, step := range []func(*collectState) error{
		collectSystem, collectResources, collectNetwork, collectSoftware, collectStorage, collectWeb,
	} {
		if err := step(state); err != nil {
			return executor.CollectResult{}, err
		}
	}
	normalizePayload(payload)

	data, err := json.Marshal(payload)
	if err != nil {
		return executor.CollectResult{}, fmt.Errorf("linux: encode payload: %w", err)
	}
	host := executor.HostRecord{
		IP:          req.Target,
		Hostname:    payload.System.Hostname,
		Source:      source,
		PayloadJSON: data,
		CollectedAt: now,
	}
	connections := make([]executor.Connection, 0, len(payload.Network.Connections))
	for _, conn := range payload.Network.Connections {
		connections = append(connections, executor.Connection{
			SrcIP: conn.LocalAddress, DstIP: conn.RemoteAddress, DstPort: int32(conn.RemotePort),
			Process: conn.Process, FirstSeen: now.Unix(), LastSeen: now.Unix(), Count: 1,
		})
	}
	return executor.CollectResult{Hosts: []executor.HostRecord{host}, Connections: connections}, nil
}

func parseUname(output string) (kernel, arch string) {
	fields := strings.Fields(strings.TrimSpace(output))
	if len(fields) >= 3 {
		kernel = fields[2]
	}
	if len(fields) >= 2 {
		arch = fields[len(fields)-2]
	}
	return kernel, arch
}

func collectSystem(s *collectState) error {
	res, err := s.run("hostname", false)
	if err != nil {
		return err
	}
	if ok(res) {
		s.payload.System.Hostname = strings.TrimSpace(string(res.Stdout))
	} else {
		s.gap("hostname", "hostname command failed")
	}

	osRes, err := s.run("cat /etc/os-release", false)
	if err != nil {
		return err
	}
	if ok(osRes) {
		fields := parseOSRelease(string(osRes.Stdout))
		s.payload.System.OSName = firstNonEmpty(fields["PRETTY_NAME"], fields["NAME"])
		s.payload.System.OSVersion = fields["VERSION_ID"]
		s.payload.System.OSID = strings.ToLower(fields["ID"])
		s.payload.System.OSVersionID = fields["VERSION_ID"]
	} else {
		s.gap("os_release", "cannot read /etc/os-release")
	}

	tdRes, err := s.run("timedatectl", false)
	if err != nil {
		return err
	}
	if ok(tdRes) {
		for _, line := range strings.Split(string(tdRes.Stdout), "\n") {
			trimmed := strings.TrimSpace(line)
			if strings.HasPrefix(trimmed, "Time zone:") {
				rest := strings.TrimSpace(strings.TrimPrefix(trimmed, "Time zone:"))
				s.payload.System.Timezone = strings.Fields(rest)[0]
				break
			}
		}
	}
	if s.payload.System.Timezone == "" {
		s.gap("timezone", "timedatectl unavailable")
	}

	chronyRes, err := s.run("chronyc sources", false)
	if err != nil {
		return err
	}
	if ok(chronyRes) {
		servers, synced := parseChronyc(string(chronyRes.Stdout))
		s.payload.System.NTPServers = servers
		s.payload.System.NTPSynced = &synced
	} else {
		servers := []string{}
		for _, cmd := range []string{"cat /etc/chrony.conf", "cat /etc/ntp.conf"} {
			confRes, err := s.run(cmd, false)
			if err != nil {
				return err
			}
			if ok(confRes) {
				servers = append(servers, parseNTPConfig(string(confRes.Stdout))...)
			}
		}
		if len(servers) > 0 {
			s.payload.System.NTPServers = uniqueStrings(servers)
		} else {
			s.payload.System.NTPServers = []string{}
			s.gap("ntp", "chronyc and ntp config unavailable")
		}
	}
	return nil
}

func parseOSRelease(output string) map[string]string {
	fields := map[string]string{}
	for _, line := range strings.Split(output, "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		key, value, found := strings.Cut(line, "=")
		if !found {
			continue
		}
		value = strings.TrimSpace(value)
		value = strings.Trim(value, `"'`)
		fields[strings.TrimSpace(key)] = value
	}
	return fields
}

func parseChronyc(output string) ([]string, bool) {
	servers := []string{}
	synced := false
	for _, line := range strings.Split(output, "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "MS ") || strings.HasPrefix(line, "210 ") ||
			strings.HasPrefix(line, "=") || strings.Contains(line, "Number of sources") {
			continue
		}
		if strings.HasPrefix(line, "^") || strings.HasPrefix(line, "=") || strings.HasPrefix(line, "#") {
			fields := strings.Fields(line)
			if len(fields) >= 2 {
				servers = append(servers, fields[1])
			}
			if strings.HasPrefix(line, "^*") {
				synced = true
			}
		}
	}
	return uniqueStrings(servers), synced
}

func parseNTPConfig(output string) []string {
	servers := []string{}
	for _, line := range strings.Split(output, "\n") {
		trimmed := strings.TrimSpace(line)
		if trimmed == "" || strings.HasPrefix(trimmed, "#") {
			continue
		}
		fields := strings.Fields(trimmed)
		if len(fields) >= 2 && (fields[0] == "server" || fields[0] == "pool") {
			servers = append(servers, fields[1])
		}
	}
	return servers
}

func collectResources(s *collectState) error {
	cpuRes, err := s.run("cat /proc/cpuinfo", false)
	if err != nil {
		return err
	}
	if ok(cpuRes) {
		s.payload.Resources.VCPU, s.payload.System.CPUModel = parseCPUInfo(string(cpuRes.Stdout))
	} else {
		s.gap("cpu", "cannot read /proc/cpuinfo")
	}

	memRes, err := s.run("cat /proc/meminfo", false)
	if err != nil {
		return err
	}
	if ok(memRes) {
		s.payload.Resources.MemBytes = parseMemInfo(string(memRes.Stdout))
	} else {
		s.gap("memory", "cannot read /proc/meminfo")
	}

	lsblkRes, err := s.run("lsblk -J -b", false)
	if err != nil {
		return err
	}
	disks, parsed := parseLsblkJSON(lsblkRes.Stdout)
	if !ok(lsblkRes) || !parsed {
		fallback, err := s.run("lsblk -b -o NAME,TYPE,SIZE,MODEL,ROTA,MOUNTPOINT", false)
		if err != nil {
			return err
		}
		if ok(fallback) {
			disks = parseLsblkText(string(fallback.Stdout))
		} else {
			s.gap("disks", "lsblk unavailable")
		}
	}
	s.payload.Resources.Disks = disks

	dfRes, err := s.run("df -PT", false)
	if err != nil {
		return err
	}
	if ok(dfRes) {
		s.payload.Resources.Partitions = parseDF(string(dfRes.Stdout))
	} else {
		s.gap("filesystems", "df failed")
	}
	return nil
}

func parseCPUInfo(output string) (int, string) {
	vcpu := 0
	model := ""
	for _, line := range strings.Split(output, "\n") {
		key, value, found := strings.Cut(line, ":")
		if !found {
			continue
		}
		key = strings.TrimSpace(key)
		value = strings.TrimSpace(value)
		if key == "processor" {
			vcpu++
		}
		if key == "model name" && model == "" {
			model = value
		}
	}
	return vcpu, model
}

func parseMemInfo(output string) int64 {
	for _, line := range strings.Split(output, "\n") {
		if strings.HasPrefix(line, "MemTotal:") {
			fields := strings.Fields(line)
			if len(fields) >= 2 {
				kb, err := strconv.ParseInt(fields[1], 10, 64)
				if err == nil {
					return kb * 1024
				}
			}
		}
	}
	return 0
}

type lsblkJSONDevice struct {
	Name       string            `json:"name"`
	Type       string            `json:"type"`
	Model      string            `json:"model"`
	Size       int64             `json:"size"`
	Rota       *bool             `json:"rota"`
	Mountpoint *string           `json:"mountpoint"`
	Children   []lsblkJSONDevice `json:"children"`
}

func parseLsblkJSON(data []byte) ([]Disk, bool) {
	var doc struct {
		BlockDevices []lsblkJSONDevice `json:"blockdevices"`
	}
	if err := json.Unmarshal(data, &doc); err != nil {
		return nil, false
	}
	disks := []Disk{}
	var walk func([]lsblkJSONDevice)
	walk = func(devices []lsblkJSONDevice) {
		for _, dev := range devices {
			mountpoint := ""
			if dev.Mountpoint != nil {
				mountpoint = *dev.Mountpoint
			}
			disks = append(disks, Disk{
				Name: dev.Name, Type: dev.Type, Model: strings.TrimSpace(dev.Model),
				SizeBytes: dev.Size, Rotational: dev.Rota, Mountpoint: mountpoint,
			})
			walk(dev.Children)
		}
	}
	walk(doc.BlockDevices)
	return disks, true
}

func parseLsblkText(output string) []Disk {
	disks := []Disk{}
	for _, line := range strings.Split(output, "\n") {
		fields := strings.Fields(line)
		if len(fields) < 4 || fields[0] == "NAME" {
			continue
		}
		disk := Disk{Name: fields[0], Type: fields[1]}
		disk.SizeBytes, _ = strconv.ParseInt(fields[2], 10, 64)
		if len(fields) >= 6 {
			disk.Rotational = boolPtr(fields[len(fields)-2] == "1")
			disk.Model = strings.Join(fields[3:len(fields)-2], " ")
			if mount := fields[len(fields)-1]; mount != "-" {
				disk.Mountpoint = mount
			}
		} else if len(fields) == 5 {
			disk.Model = fields[3]
			disk.Rotational = boolPtr(fields[4] == "1")
		}
		disks = append(disks, disk)
	}
	return disks
}

func parseDF(output string) []Partition {
	partitions := []Partition{}
	for _, line := range strings.Split(output, "\n") {
		if p, ok := parseDFRow(line); ok && !isPseudoFS(p.FSType) {
			partitions = append(partitions, p)
		}
	}
	return partitions
}

// 配置清单与性能采样共享字段解析，挂载点筛选由各自的调用方负责。
func parseDFRow(line string) (Partition, bool) {
	fields := strings.Fields(line)
	if len(fields) < 7 || fields[0] == "Filesystem" {
		return Partition{}, false
	}
	size, sizeErr := strconv.ParseInt(fields[2], 10, 64)
	used, usedErr := strconv.ParseInt(fields[3], 10, 64)
	avail, _ := strconv.ParseInt(fields[4], 10, 64)
	if sizeErr != nil || usedErr != nil || used < 0 {
		return Partition{}, false
	}
	return Partition{Device: fields[0], FSType: fields[1], SizeBytes: size * 1024,
		UsedBytes: used * 1024, AvailableBytes: avail * 1024, Mountpoint: fields[6]}, true
}

func isPseudoFS(fsType string) bool {
	switch strings.ToLower(fsType) {
	case "tmpfs", "devtmpfs", "squashfs", "proc", "sysfs", "devpts", "cgroup", "cgroup2", "overlay", "nsfs", "debugfs":
		return true
	default:
		return false
	}
}

func collectNetwork(s *collectState) error {
	addrRes, err := s.run("ip -j addr", false)
	if err != nil {
		return err
	}
	interfaces, parsed := parseIPAddrJSON(addrRes.Stdout)
	if !ok(addrRes) || !parsed {
		fallback, err := s.run("ip addr", false)
		if err != nil {
			return err
		}
		if ok(fallback) {
			interfaces = parseIPAddrText(string(fallback.Stdout))
		} else {
			s.gap("network_interfaces", "ip addr unavailable")
		}
	}
	s.payload.Network.Interfaces = interfaces

	routeRes, err := s.run("ip -j route", false)
	if err != nil {
		return err
	}
	routes, parsed := parseIPRouteJSON(routeRes.Stdout)
	if !ok(routeRes) || !parsed {
		fallback, err := s.run("ip route", false)
		if err != nil {
			return err
		}
		if ok(fallback) {
			routes = parseIPRouteText(string(fallback.Stdout))
		} else {
			s.gap("routes", "ip route unavailable")
		}
	}
	s.payload.Network.Routes = routes

	resolvRes, err := s.run("cat /etc/resolv.conf", false)
	if err != nil {
		return err
	}
	if ok(resolvRes) {
		s.payload.Network.DNSServers = parseResolvConf(string(resolvRes.Stdout))
	} else {
		s.gap("dns", "cannot read /etc/resolv.conf")
	}

	ssRes, err := s.run("ss -tunap", false)
	if err != nil {
		return err
	}
	var listening []ListeningPort
	var connections []Connection
	var missing bool
	if ok(ssRes) {
		listening, connections, missing = parseSS(string(ssRes.Stdout))
		if missing {
			sudoListening, sudoConnections, filled, err := trySudoNetworkProcess(s)
			if err != nil {
				return err
			}
			if filled {
				listening, connections = sudoListening, sudoConnections
			} else {
				s.gap("network_process", "sudo unavailable or permission denied")
			}
		}
	} else {
		sudoListening, sudoConnections, filled, err := trySudoNetworkProcess(s)
		if err != nil {
			return err
		}
		if filled {
			listening, connections = sudoListening, sudoConnections
		} else {
			fallback, err := s.run("ss -tuln", false)
			if err != nil {
				return err
			}
			if ok(fallback) {
				listening, connections, _ = parseSS(string(fallback.Stdout))
				s.gap("network_process", "ss -tunap unavailable")
			} else {
				s.gap("network_connections", "ss unavailable")
			}
		}
	}
	s.payload.Network.ListeningPorts = listening
	s.payload.Network.Connections = connections
	return nil
}

func hasProcess(listening []ListeningPort, connections []Connection) bool {
	for _, item := range listening {
		if item.Process != "" {
			return true
		}
	}
	for _, item := range connections {
		if item.Process != "" {
			return true
		}
	}
	return false
}

type ipAddrJSON struct {
	IfName    string `json:"ifname"`
	Address   string `json:"address"`
	MTU       int    `json:"mtu"`
	OperState string `json:"operstate"`
	AddrInfo  []struct {
		Family    string `json:"family"`
		Local     string `json:"local"`
		PrefixLen int    `json:"prefixlen"`
	} `json:"addr_info"`
}

func parseIPAddrJSON(data []byte) ([]Interface, bool) {
	var items []ipAddrJSON
	if err := json.Unmarshal(data, &items); err != nil {
		return nil, false
	}
	interfaces := make([]Interface, 0, len(items))
	for _, item := range items {
		iface := Interface{Name: item.IfName, MAC: item.Address, State: item.OperState, MTU: item.MTU,
			Addresses: []string{}}
		for _, addr := range item.AddrInfo {
			if addr.Local != "" {
				iface.Addresses = append(iface.Addresses, fmt.Sprintf("%s/%d", addr.Local, addr.PrefixLen))
			}
		}
		interfaces = append(interfaces, iface)
	}
	return interfaces, true
}

var (
	ifaceLineRe = regexp.MustCompile(`^\d+:\s+([^:@]+)(?:@[^:]+)?:\s+<[^>]*>.*?(?:mtu\s+(\d+))?.*?(?:state\s+(\w+))?`)
	inetRe      = regexp.MustCompile(`inet6?\s+(\S+)`)
	etherRe     = regexp.MustCompile(`link/ether\s+(\S+)`)
)

func parseIPAddrText(output string) []Interface {
	interfaces := []Interface{}
	var current *Interface
	for _, line := range strings.Split(output, "\n") {
		if m := ifaceLineRe.FindStringSubmatch(line); m != nil {
			interfaces = append(interfaces, Interface{
				Name: strings.TrimSpace(m[1]), State: m[3], Addresses: []string{},
			})
			current = &interfaces[len(interfaces)-1]
			if m[2] != "" {
				current.MTU, _ = strconv.Atoi(m[2])
			}
			continue
		}
		if current == nil {
			continue
		}
		if m := etherRe.FindStringSubmatch(line); m != nil {
			current.MAC = m[1]
		}
		if m := inetRe.FindStringSubmatch(line); m != nil {
			current.Addresses = append(current.Addresses, m[1])
		}
	}
	return interfaces
}

type ipRouteJSON struct {
	Dst     string `json:"dst"`
	Gateway string `json:"gateway"`
	Dev     string `json:"dev"`
	Metric  int    `json:"metric"`
}

func parseIPRouteJSON(data []byte) ([]Route, bool) {
	var items []ipRouteJSON
	if err := json.Unmarshal(data, &items); err != nil {
		return nil, false
	}
	routes := make([]Route, 0, len(items))
	for _, item := range items {
		routes = append(routes, Route{Destination: item.Dst, Gateway: item.Gateway, Device: item.Dev,
			Metric: item.Metric})
	}
	return routes, true
}

func parseIPRouteText(output string) []Route {
	routes := []Route{}
	for _, line := range strings.Split(output, "\n") {
		fields := strings.Fields(line)
		if len(fields) == 0 {
			continue
		}
		route := Route{Destination: fields[0]}
		for i := 0; i+1 < len(fields); i++ {
			switch fields[i] {
			case "via":
				route.Gateway = fields[i+1]
			case "dev":
				route.Device = fields[i+1]
			case "metric":
				route.Metric, _ = strconv.Atoi(fields[i+1])
			}
		}
		routes = append(routes, route)
	}
	return routes
}

func parseResolvConf(output string) []string {
	servers := []string{}
	for _, line := range strings.Split(output, "\n") {
		fields := strings.Fields(strings.TrimSpace(line))
		if len(fields) >= 2 && fields[0] == "nameserver" {
			servers = append(servers, fields[1])
		}
	}
	return uniqueStrings(servers)
}

var ssUserRe = regexp.MustCompile(`\("([^"]+)",pid=(\d+)`)

func parseSS(output string) ([]ListeningPort, []Connection, bool) {
	listening := []ListeningPort{}
	connections := []Connection{}
	missing := false
	for _, line := range strings.Split(output, "\n") {
		fields := strings.Fields(line)
		if len(fields) < 6 || (fields[0] != "tcp" && fields[0] != "udp") {
			continue
		}
		proto, state := fields[0], fields[1]
		localAddr, localPort := splitHostPort(fields[4])
		remoteAddr, remotePort := splitHostPort(fields[5])
		process := ""
		pid := 0
		if m := ssUserRe.FindStringSubmatch(line); m != nil {
			process = m[1]
			pid, _ = strconv.Atoi(m[2])
		} else {
			missing = true
		}
		if state == "LISTEN" || (proto == "udp" && state == "UNCONN") {
			listening = append(listening, ListeningPort{Protocol: proto, Address: localAddr, Port: localPort,
				Process: process, PID: pid})
			continue
		}
		if remoteAddr == "" || remotePort == 0 {
			continue
		}
		connections = append(connections, Connection{
			Protocol: proto, LocalAddress: localAddr, LocalPort: localPort,
			RemoteAddress: remoteAddr, RemotePort: remotePort, State: state, Process: process, PID: pid,
		})
	}
	return listening, connections, missing
}

func splitHostPort(value string) (string, int) {
	idx := strings.LastIndex(value, ":")
	if idx < 0 {
		return value, 0
	}
	host := strings.Trim(value[:idx], "[]")
	port, _ := strconv.Atoi(value[idx+1:])
	if strings.Contains(host, "%") {
		host = strings.Split(host, "%")[0]
	}
	return host, port
}

func collectSoftware(s *collectState) error {
	psRes, err := s.run("ps -eo pid,user,comm,args", false)
	if err != nil {
		return err
	}
	if ok(psRes) {
		procs := parsePS(string(psRes.Stdout))
		if err := backfillProcessCmdline(s, procs); err != nil {
			return err
		}
		s.payload.Software.Processes = procs
	} else {
		s.gap("processes", "ps failed")
	}

	servicesRes, err := s.run("systemctl list-units --type=service --no-pager", false)
	if err != nil {
		return err
	}
	if ok(servicesRes) {
		s.payload.Software.Services = parseSystemctlUnits(string(servicesRes.Stdout))
	} else {
		s.gap("services", "systemctl list-units failed")
	}

	autostartRes, err := s.run("systemctl list-unit-files --type=service --no-pager", false)
	if err != nil {
		return err
	}
	if ok(autostartRes) {
		s.payload.Software.Autostart = parseSystemctlUnitFiles(string(autostartRes.Stdout))
	} else {
		s.gap("autostart", "systemctl list-unit-files failed")
	}

	whoRes, err := s.run("whoami", false)
	if err != nil {
		return err
	}
	user := ""
	if ok(whoRes) {
		user = strings.TrimSpace(string(whoRes.Stdout))
	}
	tasks := []ScheduledTask{}
	crontabRes, err := s.run("crontab -l", false)
	if err != nil {
		return err
	}
	if ok(crontabRes) {
		tasks = append(tasks, parseCrontab(string(crontabRes.Stdout), user)...)
	} else if !notFound(crontabRes) && !strings.Contains(strings.ToLower(string(crontabRes.Stderr)), "no crontab") {
		s.gap("crontab", "crontab -l failed")
	}
	etcCronRes, err := s.run("cat /etc/crontab", false)
	if err != nil {
		return err
	}
	if ok(etcCronRes) {
		tasks = append(tasks, parseEtcCrontab(string(etcCronRes.Stdout))...)
	}
	s.payload.Software.ScheduledTasks = tasks

	osID := s.payload.System.OSID
	var pkgRes executor.CommandResult
	if osID == "ubuntu" || osID == "debian" {
		pkgRes, err = s.run("dpkg -l", false)
		if err != nil {
			return err
		}
		if ok(pkgRes) {
			s.payload.Software.Packages = parseDpkg(string(pkgRes.Stdout))
		} else {
			pkgRes, err = s.run("rpm -qa", false)
			if err != nil {
				return err
			}
			if ok(pkgRes) {
				s.payload.Software.Packages = parseRPM(string(pkgRes.Stdout))
			}
		}
	} else {
		pkgRes, err = s.run("rpm -qa", false)
		if err != nil {
			return err
		}
		if ok(pkgRes) {
			s.payload.Software.Packages = parseRPM(string(pkgRes.Stdout))
		} else {
			pkgRes, err = s.run("dpkg -l", false)
			if err != nil {
				return err
			}
			if ok(pkgRes) {
				s.payload.Software.Packages = parseDpkg(string(pkgRes.Stdout))
			}
		}
	}
	if s.payload.Software.Packages == nil {
		s.gap("packages", "rpm and dpkg unavailable")
	}
	return nil
}

func parsePS(output string) []Process {
	processes := []Process{}
	for _, line := range strings.Split(output, "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "PID ") {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 3 {
			continue
		}
		pid, err := strconv.Atoi(fields[0])
		if err != nil {
			continue
		}
		args := strings.Join(fields[3:], " ")
		processes = append(processes, Process{PID: pid, User: fields[1], Comm: fields[2], Args: args})
	}
	return processes
}

func parseSystemctlUnits(output string) []Service {
	services := []Service{}
	for _, line := range strings.Split(output, "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "UNIT ") || strings.HasPrefix(line, "LOAD ") ||
			strings.HasPrefix(line, "To show all") || strings.Contains(line, "passed") {
			continue
		}
		line = strings.TrimPrefix(line, "●")
		fields := strings.Fields(line)
		if len(fields) < 4 || !strings.Contains(fields[0], ".") {
			continue
		}
		description := ""
		if len(fields) >= 5 {
			description = strings.Join(fields[4:], " ")
		}
		services = append(services, Service{Name: fields[0], Load: fields[1], Active: fields[2],
			Sub: fields[3], Description: description})
	}
	return services
}

func parseSystemctlUnitFiles(output string) []Autostart {
	items := []Autostart{}
	for _, line := range strings.Split(output, "\n") {
		fields := strings.Fields(strings.TrimSpace(line))
		if len(fields) < 2 || fields[0] == "UNIT" || !strings.Contains(fields[0], ".") ||
			strings.HasPrefix(fields[0], "To ") {
			continue
		}
		items = append(items, Autostart{Name: fields[0], State: fields[1], Enabled: fields[1] == "enabled"})
	}
	return items
}

func parseCrontab(output, user string) []ScheduledTask {
	tasks := []ScheduledTask{}
	for _, line := range strings.Split(output, "\n") {
		trimmed := strings.TrimSpace(line)
		if trimmed == "" || strings.HasPrefix(trimmed, "#") || strings.Contains(trimmed, "=") &&
			len(strings.Fields(trimmed)) > 0 && strings.Contains(strings.Fields(trimmed)[0], "=") {
			continue
		}
		fields := strings.Fields(trimmed)
		if len(fields) < 6 {
			continue
		}
		tasks = append(tasks, ScheduledTask{Source: "crontab", User: user,
			Schedule: strings.Join(fields[:5], " "), Command: strings.Join(fields[5:], " ")})
	}
	return tasks
}

func parseEtcCrontab(output string) []ScheduledTask {
	tasks := []ScheduledTask{}
	for _, line := range strings.Split(output, "\n") {
		trimmed := strings.TrimSpace(line)
		if trimmed == "" || strings.HasPrefix(trimmed, "#") {
			continue
		}
		fields := strings.Fields(trimmed)
		if len(fields) < 7 || strings.Contains(fields[0], "=") {
			continue
		}
		tasks = append(tasks, ScheduledTask{Source: "/etc/crontab", User: fields[5],
			Schedule: strings.Join(fields[:5], " "), Command: strings.Join(fields[6:], " ")})
	}
	return tasks
}

var rpmRe = regexp.MustCompile(`^(.+)-([^-]+)-([^-]+)\.([^.]+)$`)

func parseRPM(output string) []Package {
	packages := []Package{}
	for _, line := range strings.Split(output, "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		m := rpmRe.FindStringSubmatch(line)
		if m == nil {
			continue
		}
		packages = append(packages, Package{Name: m[1], Version: m[2] + "-" + m[3], Arch: m[4], Source: "rpm"})
	}
	return packages
}

func parseDpkg(output string) []Package {
	packages := []Package{}
	for _, line := range strings.Split(output, "\n") {
		fields := strings.Fields(line)
		if len(fields) < 4 || !strings.HasPrefix(fields[0], "ii") {
			continue
		}
		packages = append(packages, Package{Name: fields[1], Version: fields[2], Arch: fields[3], Source: "dpkg"})
	}
	return packages
}

func collectStorage(s *collectState) error {
	res, err := s.run("mount", false)
	if err != nil {
		return err
	}
	if ok(res) {
		s.payload.Storage.Mounts = parseMounts(string(res.Stdout))
	} else {
		s.gap("mounts", "mount failed")
	}
	return nil
}

var mountRe = regexp.MustCompile(`^(\S+) on (.+) type (\S+) \(`)

func parseMounts(output string) []Mount {
	mounts := []Mount{}
	for _, line := range strings.Split(output, "\n") {
		m := mountRe.FindStringSubmatch(strings.TrimSpace(line))
		if m == nil {
			continue
		}
		fsType := strings.ToLower(m[3])
		if !strings.HasPrefix(fsType, "nfs") && !strings.HasPrefix(fsType, "cifs") && !strings.HasPrefix(fsType, "smb") {
			continue
		}
		mounts = append(mounts, Mount{Source: m[1], Mountpoint: m[2], FSType: m[3]})
	}
	return mounts
}

func collectWeb(s *collectState) error {
	certIndex := map[string]bool{}
	for _, spec := range []struct {
		name string
		cmd  string
	}{
		{"nginx", "nginx -T"},
		{"apache", "httpd -S"},
	} {
		res, err := s.run(spec.cmd, false)
		if err != nil {
			return err
		}
		entry := WebConfig{Type: spec.name, ServerNames: []string{}, Listen: []string{},
			Certificates: []Certificate{}}
		if ok(res) {
			entry.Available = true
			var certPaths []string
			if spec.name == "nginx" {
				entry.ServerNames, entry.Listen, certPaths = parseNginxConfig(string(res.Stdout))
			} else {
				entry.ServerNames, entry.Listen, certPaths = parseApacheConfig(string(res.Stdout))
			}
			for _, path := range certPaths {
				cert := s.collectCertificate(spec.name, path)
				entry.Certificates = append(entry.Certificates, cert)
				key := spec.name + "|" + path
				if !certIndex[key] {
					certIndex[key] = true
					s.payload.Certificates = append(s.payload.Certificates, cert)
				}
			}
		} else if !notFound(res) {
			entry.Error = strings.TrimSpace(firstNonEmpty(string(res.Stderr), string(res.Stdout)))
			s.gap("web:"+spec.name, "web config command failed")
		}
		s.payload.Web = append(s.payload.Web, entry)
	}
	return nil
}

func (s *collectState) collectCertificate(source, path string) Certificate {
	cert := Certificate{Source: source, Path: path, Domains: []string{}}
	res, err := s.run("openssl x509 -in "+path+" -noout -subject -enddate -ext subjectAltName", false)
	if err != nil {
		cert.Error = err.Error()
		return cert
	}
	if !ok(res) {
		res, err = s.run("openssl x509 -in "+path+" -noout -subject -enddate", false)
		if err != nil {
			cert.Error = err.Error()
			return cert
		}
	}
	if !ok(res) {
		cert.Error = strings.TrimSpace(firstNonEmpty(string(res.Stderr), string(res.Stdout)))
		s.gap("certificate:"+path, "openssl x509 failed")
		return cert
	}
	subject, notAfter, domains := parseOpenSSL(string(res.Stdout))
	cert.Subject = subject
	cert.NotAfter = notAfter
	cert.Domains = domains
	return cert
}

var (
	nginxServerNameRe = regexp.MustCompile(`(?m)^\s*server_name\s+([^;]+);`)
	nginxListenRe     = regexp.MustCompile(`(?m)^\s*listen\s+([^;]+);`)
	nginxCertRe       = regexp.MustCompile(`(?m)^\s*ssl_certificate\s+([^;]+);`)
	apacheNameRe      = regexp.MustCompile(`namevhost\s+(\S+)`)
	apacheListenRe    = regexp.MustCompile(`(\*|[0-9.]+|\[[^\]]+\]):(\d+)`)
	apacheCertRe      = regexp.MustCompile(`(?i)SSLCertificateFile\s+(\S+)`)
)

func parseNginxConfig(output string) ([]string, []string, []string) {
	serverNames := []string{}
	for _, m := range nginxServerNameRe.FindAllStringSubmatch(output, -1) {
		serverNames = append(serverNames, strings.Fields(m[1])...)
	}
	listens := []string{}
	for _, m := range nginxListenRe.FindAllStringSubmatch(output, -1) {
		listens = append(listens, strings.Fields(m[1])[0])
	}
	certPaths := []string{}
	for _, m := range nginxCertRe.FindAllStringSubmatch(output, -1) {
		certPaths = append(certPaths, strings.Trim(strings.TrimSpace(m[1]), `"'`))
	}
	return uniqueStrings(serverNames), uniqueStrings(listens), uniqueStrings(certPaths)
}

func parseApacheConfig(output string) ([]string, []string, []string) {
	serverNames := []string{}
	listens := []string{}
	for _, line := range strings.Split(output, "\n") {
		if m := apacheNameRe.FindStringSubmatch(line); m != nil {
			serverNames = append(serverNames, m[1])
		}
		for _, m := range apacheListenRe.FindAllStringSubmatch(line, -1) {
			listens = append(listens, m[1]+":"+m[2])
		}
	}
	certPaths := []string{}
	for _, m := range apacheCertRe.FindAllStringSubmatch(output, -1) {
		certPaths = append(certPaths, strings.Trim(m[1], `"'`))
	}
	return uniqueStrings(serverNames), uniqueStrings(listens), uniqueStrings(certPaths)
}

var (
	subjectCNRe = regexp.MustCompile(`CN\s*=\s*([^,\n]+)`)
	notAfterRe  = regexp.MustCompile(`notAfter\s*=\s*(.+)`)
	dnsRe       = regexp.MustCompile(`DNS:([^,\s]+)`)
)

func parseOpenSSL(output string) (subject, notAfter string, domains []string) {
	domains = []string{}
	cn := ""
	for _, line := range strings.Split(output, "\n") {
		trimmed := strings.TrimSpace(line)
		if strings.HasPrefix(trimmed, "subject=") {
			subject = strings.TrimSpace(strings.TrimPrefix(trimmed, "subject="))
			if m := subjectCNRe.FindStringSubmatch(subject); m != nil {
				cn = strings.TrimSpace(m[1])
			}
		}
		if m := notAfterRe.FindStringSubmatch(trimmed); m != nil {
			raw := strings.TrimSpace(m[1])
			parsed, err := time.Parse("Jan _2 15:04:05 2006 MST", raw)
			if err == nil {
				notAfter = parsed.UTC().Format(time.RFC3339)
			} else {
				notAfter = raw
			}
		}
		if strings.Contains(trimmed, "Subject Alternative Name") {
			for _, m := range dnsRe.FindAllStringSubmatch(trimmed, -1) {
				domains = append(domains, m[1])
			}
		}
	}
	for _, m := range dnsRe.FindAllStringSubmatch(output, -1) {
		if !containsString(domains, m[1]) {
			domains = append(domains, m[1])
		}
	}
	if len(domains) == 0 && cn != "" {
		domains = append(domains, cn)
	}
	return subject, notAfter, uniqueStrings(domains)
}

func normalizePayload(p *Payload) {
	p.System.NTPServers = nonNilStrings(p.System.NTPServers)
	p.Resources.Disks = nonNilDisks(p.Resources.Disks)
	p.Resources.Partitions = nonNilPartitions(p.Resources.Partitions)
	p.Network.Interfaces = nonNilInterfaces(p.Network.Interfaces)
	for i := range p.Network.Interfaces {
		p.Network.Interfaces[i].Addresses = nonNilStrings(p.Network.Interfaces[i].Addresses)
	}
	p.Network.Routes = nonNilRoutes(p.Network.Routes)
	p.Network.DNSServers = nonNilStrings(p.Network.DNSServers)
	p.Network.ListeningPorts = nonNilListening(p.Network.ListeningPorts)
	p.Network.Connections = nonNilConnections(p.Network.Connections)
	p.Software.Packages = nonNilPackages(p.Software.Packages)
	p.Software.Processes = nonNilProcesses(p.Software.Processes)
	p.Software.Services = nonNilServices(p.Software.Services)
	p.Software.Autostart = nonNilAutostart(p.Software.Autostart)
	p.Software.ScheduledTasks = nonNilTasks(p.Software.ScheduledTasks)
	p.Storage.Mounts = nonNilMounts(p.Storage.Mounts)
	if p.Web == nil {
		p.Web = []WebConfig{}
	}
	for i := range p.Web {
		p.Web[i].ServerNames = nonNilStrings(p.Web[i].ServerNames)
		p.Web[i].Listen = nonNilStrings(p.Web[i].Listen)
		if p.Web[i].Certificates == nil {
			p.Web[i].Certificates = []Certificate{}
		}
		for j := range p.Web[i].Certificates {
			p.Web[i].Certificates[j].Domains = nonNilStrings(p.Web[i].Certificates[j].Domains)
		}
	}
	if p.Certificates == nil {
		p.Certificates = []Certificate{}
	}
	for i := range p.Certificates {
		p.Certificates[i].Domains = nonNilStrings(p.Certificates[i].Domains)
	}
	if p.Gaps == nil {
		p.Gaps = []Gap{}
	}
}

func nonNilStrings(v []string) []string {
	if v == nil {
		return []string{}
	}
	return v
}

func nonNilDisks(v []Disk) []Disk {
	if v == nil {
		return []Disk{}
	}
	return v
}

func nonNilPartitions(v []Partition) []Partition {
	if v == nil {
		return []Partition{}
	}
	return v
}

func nonNilInterfaces(v []Interface) []Interface {
	if v == nil {
		return []Interface{}
	}
	return v
}

func nonNilRoutes(v []Route) []Route {
	if v == nil {
		return []Route{}
	}
	return v
}

func nonNilListening(v []ListeningPort) []ListeningPort {
	if v == nil {
		return []ListeningPort{}
	}
	return v
}

func nonNilConnections(v []Connection) []Connection {
	if v == nil {
		return []Connection{}
	}
	return v
}

func nonNilPackages(v []Package) []Package {
	if v == nil {
		return []Package{}
	}
	return v
}

func nonNilProcesses(v []Process) []Process {
	if v == nil {
		return []Process{}
	}
	return v
}

func nonNilServices(v []Service) []Service {
	if v == nil {
		return []Service{}
	}
	return v
}

func nonNilAutostart(v []Autostart) []Autostart {
	if v == nil {
		return []Autostart{}
	}
	return v
}

func nonNilTasks(v []ScheduledTask) []ScheduledTask {
	if v == nil {
		return []ScheduledTask{}
	}
	return v
}

func nonNilMounts(v []Mount) []Mount {
	if v == nil {
		return []Mount{}
	}
	return v
}

func uniqueStrings(items []string) []string {
	seen := map[string]bool{}
	result := make([]string, 0, len(items))
	for _, item := range items {
		if item == "" || seen[item] {
			continue
		}
		seen[item] = true
		result = append(result, item)
	}
	return result
}

func containsString(items []string, target string) bool {
	for _, item := range items {
		if item == target {
			return true
		}
	}
	return false
}

func firstNonEmpty(values ...string) string {
	for _, value := range values {
		if strings.TrimSpace(value) != "" {
			return value
		}
	}
	return ""
}

func boolPtr(value bool) *bool { return &value }
