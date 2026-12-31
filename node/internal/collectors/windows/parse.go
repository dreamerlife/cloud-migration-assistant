package windows

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	"cma/node/internal/executor"
)

type collectState struct {
	ctx          context.Context
	exec         executor.CommandRunner
	batch        map[string]executor.CommandResult
	payload      *Payload
	now          time.Time
	processNames map[int]string
}

func (s *collectState) run(command string) (executor.CommandResult, error) {
	if err := s.ctx.Err(); err != nil {
		return executor.CommandResult{}, err
	}
	if s.batch != nil {
		if res, ok := s.batch[command]; ok {
			return res, nil
		}
		return executor.CommandResult{ExitCode: 1}, nil
	}
	result, err := s.exec.Run(s.ctx, command, false)
	if err != nil && s.payload.Source == "agent" && s.ctx.Err() == nil {
		return executor.CommandResult{ExitCode: 1}, nil
	}
	return result, err
}

func (s *collectState) gap(item, reason string) {
	s.payload.Gaps = append(s.payload.Gaps, Gap{Item: item, Reason: reason})
}

func ok(res executor.CommandResult) bool { return res.ExitCode == 0 }

func decodeObject[T any](data []byte) (T, error) {
	var out T
	trimmed := bytes.TrimSpace(data)
	if len(trimmed) == 0 || string(trimmed) == "null" {
		return out, errors.New("empty json")
	}
	if err := json.Unmarshal(trimmed, &out); err != nil {
		return out, err
	}
	return out, nil
}

func decodeList[T any](data []byte) ([]T, error) {
	trimmed := bytes.TrimSpace(data)
	if len(trimmed) == 0 || string(trimmed) == "null" {
		return []T{}, nil
	}
	if trimmed[0] == '[' {
		var out []T
		if err := json.Unmarshal(trimmed, &out); err != nil {
			return nil, err
		}
		return out, nil
	}
	var one T
	if err := json.Unmarshal(trimmed, &one); err != nil {
		return nil, err
	}
	return []T{one}, nil
}

// Collect 通过受控 CommandRunner 读取 Windows 配置，Agent 与 WinRM 输出统一 JSON。
func (c *Collector) Collect(ctx context.Context, req executor.Request, session executor.Session,
	exec executor.CommandRunner) (executor.CollectResult, error) {
	if exec == nil {
		return executor.CollectResult{}, errors.New("windows: command runner required")
	}
	now := c.opts.Now().UTC()
	source := c.opts.Source
	payload := &Payload{SchemaVersion: SchemaVersion, CollectedAt: now.Format(time.RFC3339), Source: source}
	// 执行器支持批量时，一轮配置采集合并为少量 PowerShell 调用（本机 Agent），
	// 收到部分结果时仅使用完整项。只有执行器完全不支持本轮批量执行时才逐条执行。
	var batch map[string]executor.CommandResult
	if runner, ok := exec.(executor.BatchCommandRunner); ok {
		results, err := runner.RunBatch(ctx, ConfigCommands())
		if ctx.Err() != nil {
			return executor.CollectResult{}, ctx.Err()
		}
		if err != nil && results == nil && source == "agent" {
			return executor.CollectResult{}, err
		}
		if err != nil {
			c.opts.Logf("windows: batch config incomplete: %v", err)
		}
		batch = results
	}
	state := &collectState{ctx: ctx, exec: exec, batch: batch, payload: payload, now: now, processNames: map[int]string{}}

	if c.opts.UDPRemoteMissing {
		state.gap("udp_remote", "当前采集周期没有可核对的 UDP 远端记录")
	}
	for _, step := range []func(*collectState) error{
		collectSystem, collectResources, collectSoftware, collectNetwork, collectStorage, collectWeb,
	} {
		if err := step(state); err != nil {
			return executor.CollectResult{}, err
		}
	}
	normalizePayload(payload)
	data, err := json.Marshal(payload)
	if err != nil {
		return executor.CollectResult{}, fmt.Errorf("windows: encode payload: %w", err)
	}
	host := executor.HostRecord{
		IP: req.Target, Hostname: payload.System.Hostname, Source: source, PayloadJSON: data, CollectedAt: now,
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

func collectOS(s *collectState) error {
	osRes, err := s.run(CmdOS)
	if err != nil {
		return err
	}
	if !ok(osRes) {
		return &collectorError{reason: executor.ReasonUnknown,
			err: fmt.Errorf("windows: OS query failed: %s", strings.TrimSpace(string(osRes.Stderr)))}
	}
	osInfo, err := decodeObject[struct {
		Caption        string
		Version        string
		BuildNumber    string
		OSArchitecture string
		CSName         string
	}](osRes.Stdout)
	if err != nil {
		return fmt.Errorf("windows: parse OS: %w", err)
	}
	s.payload.System.Hostname = osInfo.CSName
	s.payload.System.OSName = osInfo.Caption
	s.payload.System.OSVersion = osInfo.Version
	s.payload.System.OSVersionID = osInfo.BuildNumber
	s.payload.System.OSID = "windows"
	s.payload.System.Kernel = osInfo.BuildNumber
	s.payload.System.Arch = normalizeArch(osInfo.OSArchitecture)
	return nil
}

func collectSystem(s *collectState) error {
	if err := collectOS(s); err != nil {
		if s.payload.Source != "agent" || s.ctx.Err() != nil {
			return err
		}
		s.gap("os", "操作系统信息不可用")
	}
	csRes, err := s.run(CmdComputerSystem)
	if err != nil {
		return err
	}
	if ok(csRes) {
		cs, parseErr := decodeObject[struct {
			Name                      string
			TotalPhysicalMemory       int64
			NumberOfLogicalProcessors int
		}](csRes.Stdout)
		if parseErr == nil {
			if cs.Name != "" {
				s.payload.System.Hostname = cs.Name
			}
			s.payload.Resources.MemBytes = cs.TotalPhysicalMemory
			s.payload.Resources.VCPU = cs.NumberOfLogicalProcessors
		}
	} else {
		s.gap("computer_system", "Win32_ComputerSystem query failed")
	}

	cpuRes, err := s.run(CmdProcessor)
	if err != nil {
		return err
	}
	if ok(cpuRes) {
		processors, parseErr := decodeList[struct {
			Name                      string
			NumberOfCores             int
			NumberOfLogicalProcessors int
		}](cpuRes.Stdout)
		if parseErr == nil && len(processors) > 0 {
			logical := 0
			for _, processor := range processors {
				logical += processor.NumberOfLogicalProcessors
				if s.payload.System.CPUModel == "" {
					s.payload.System.CPUModel = strings.TrimSpace(processor.Name)
				}
			}
			if logical > 0 {
				s.payload.Resources.VCPU = logical
			}
		}
	} else {
		s.gap("cpu", "Win32_Processor query failed")
	}

	tzRes, err := s.run(CmdTimeZone)
	if err != nil {
		return err
	}
	if ok(tzRes) {
		tz, parseErr := decodeObject[struct {
			Id          string
			DisplayName string
		}](tzRes.Stdout)
		if parseErr == nil {
			s.payload.System.Timezone = tz.Id
		}
	}
	if s.payload.System.Timezone == "" {
		// Windows Server 2012 R2 默认 PowerShell 4 无 Get-TimeZone，回退 Win32_TimeZone（CIM）
		fallback, err := s.run(CmdTimeZoneFallback)
		if err != nil {
			return err
		}
		if ok(fallback) {
			tz, parseErr := decodeObject[struct {
				Caption      string
				StandardName string
			}](fallback.Stdout)
			if parseErr == nil {
				s.payload.System.Timezone = firstNonEmpty(tz.StandardName, tz.Caption)
			}
		}
	}
	if s.payload.System.Timezone == "" {
		s.gap("timezone", "Get-TimeZone and Win32_TimeZone failed")
	}

	ntpRes, err := s.run(CmdNTP)
	if err != nil {
		return err
	}
	if ok(ntpRes) {
		ntp, parseErr := decodeObject[struct {
			NtpServer string
			Type      string
		}](ntpRes.Stdout)
		if parseErr == nil {
			s.payload.System.NTPServers = parseWindowsNTP(ntp.NtpServer)
		}
	} else {
		s.gap("ntp", "W32Time parameters unavailable")
	}
	return nil
}

func normalizeArch(arch string) string {
	switch strings.ToLower(strings.TrimSpace(arch)) {
	case "64-bit", "64bit", "x64":
		return "amd64"
	case "32-bit", "32bit", "x86":
		return "386"
	default:
		return arch
	}
}

func parseWindowsNTP(raw string) []string {
	servers := []string{}
	for _, field := range strings.Fields(raw) {
		if idx := strings.Index(field, ","); idx >= 0 {
			field = field[:idx]
		}
		field = strings.TrimSpace(field)
		if field != "" {
			servers = append(servers, field)
		}
	}
	return uniqueStrings(servers)
}

func collectResources(s *collectState) error {
	diskRes, err := s.run(CmdDiskDrive)
	if err != nil {
		return err
	}
	if ok(diskRes) {
		disks, parseErr := decodeList[struct {
			Index     int
			Model     string
			Size      int64
			MediaType string
		}](diskRes.Stdout)
		if parseErr == nil {
			for _, disk := range disks {
				s.payload.Resources.Disks = append(s.payload.Resources.Disks, Disk{
					Name: fmt.Sprintf("disk%d", disk.Index), Type: "disk",
					Model: strings.TrimSpace(disk.Model), SizeBytes: disk.Size,
				})
			}
		}
	} else {
		s.gap("disks", "Win32_DiskDrive query failed")
	}

	logicalRes, err := s.run(CmdLogicalDisk)
	if err != nil {
		return err
	}
	if ok(logicalRes) {
		disks, parseErr := decodeList[struct {
			DeviceID   string
			VolumeName string
			FileSystem string
			Size       int64
			FreeSpace  int64
		}](logicalRes.Stdout)
		if parseErr == nil {
			for _, disk := range disks {
				s.payload.Resources.Partitions = append(s.payload.Resources.Partitions, Partition{
					Device: disk.DeviceID, Mountpoint: disk.DeviceID, FSType: disk.FileSystem,
					SizeBytes: disk.Size, UsedBytes: disk.Size - disk.FreeSpace, AvailableBytes: disk.FreeSpace,
				})
			}
		}
	} else {
		volumeRes, err := s.run(CmdVolume)
		if err != nil {
			return err
		}
		if ok(volumeRes) {
			volumes, parseErr := decodeList[struct {
				DriveLetter     string
				FileSystemLabel string
				FileSystem      string
				Size            int64
				SizeRemaining   int64
				DriveType       string
			}](volumeRes.Stdout)
			if parseErr == nil {
				for _, vol := range volumes {
					if vol.DriveLetter == "" || strings.EqualFold(vol.DriveType, "CD-ROM") {
						continue
					}
					device := vol.DriveLetter + ":"
					s.payload.Resources.Partitions = append(s.payload.Resources.Partitions, Partition{
						Device: device, Mountpoint: device, FSType: vol.FileSystem,
						SizeBytes: vol.Size, UsedBytes: vol.Size - vol.SizeRemaining,
						AvailableBytes: vol.SizeRemaining,
					})
				}
			}
		} else {
			s.gap("filesystems", "LogicalDisk and Get-Volume failed")
		}
	}
	return nil
}

func collectSoftware(s *collectState) error {
	procRes, err := s.run(CmdProcess)
	if err != nil {
		return err
	}
	if ok(procRes) {
		processes, parseErr := decodeList[struct {
			ProcessId   int
			Name        string
			CommandLine *string
			User        string
		}](procRes.Stdout)
		if parseErr == nil {
			missingOwner := false
			for _, process := range processes {
				if process.User == "" {
					missingOwner = true
				}
				args := ""
				if process.CommandLine != nil {
					args = *process.CommandLine
				}
				s.payload.Software.Processes = append(s.payload.Software.Processes, Process{
					PID: process.ProcessId, User: process.User, Comm: process.Name, Args: args,
				})
				s.processNames[process.ProcessId] = process.Name
			}
			if missingOwner {
				s.gap("process_owner", "部分进程的所属用户不可用")
			}
		} else {
			s.gap("processes", "进程信息解析失败")
		}
	} else {
		s.gap("processes", "Win32_Process query failed")
	}

	svcRes, err := s.run(CmdService)
	if err != nil {
		return err
	}
	if ok(svcRes) {
		services, parseErr := decodeList[struct {
			Name        string
			DisplayName string
			State       string
			StartMode   string
			PathName    string
		}](svcRes.Stdout)
		if parseErr == nil {
			for _, service := range services {
				s.payload.Software.Services = append(s.payload.Software.Services, Service{
					Name: service.Name, Load: "loaded", Active: strings.ToLower(service.State),
					Sub: service.State, Description: service.DisplayName,
				})
				if strings.EqualFold(service.StartMode, "Auto") {
					s.payload.Software.Autostart = append(s.payload.Software.Autostart, Autostart{
						Name: service.Name, State: service.StartMode, Enabled: true,
					})
				}
			}
		}
	} else {
		s.gap("services", "Win32_Service query failed")
	}

	taskRes, err := s.run(CmdScheduledTask)
	if err != nil {
		return err
	}
	if ok(taskRes) {
		tasks, parseErr := decodeList[struct {
			TaskName string
			TaskPath string
			State    string
		}](taskRes.Stdout)
		if parseErr == nil {
			for _, task := range tasks {
				s.payload.Software.ScheduledTasks = append(s.payload.Software.ScheduledTasks, ScheduledTask{
					Source: "TaskScheduler", Schedule: task.TaskPath, Command: task.TaskName,
				})
			}
		}
	} else {
		s.gap("scheduled_tasks", "Get-ScheduledTask failed")
	}

	packages64, err := s.run(CmdUninstall64)
	if err != nil {
		return err
	}
	packages32, err := s.run(CmdUninstall32)
	if err != nil {
		return err
	}
	added := 0
	for _, item := range []struct {
		res  executor.CommandResult
		arch string
	}{{packages64, "amd64"}, {packages32, "x86"}} {
		if !ok(item.res) {
			continue
		}
		entries, parseErr := decodeList[struct {
			DisplayName    string
			DisplayVersion string
			Publisher      string
			InstallDate    string
		}](item.res.Stdout)
		if parseErr != nil {
			continue
		}
		for _, entry := range entries {
			if strings.TrimSpace(entry.DisplayName) == "" {
				continue
			}
			s.payload.Software.Packages = append(s.payload.Software.Packages, Package{
				Name: entry.DisplayName, Version: entry.DisplayVersion, Arch: item.arch, Source: "registry",
			})
			added++
		}
	}
	if added == 0 && (!ok(packages64) && !ok(packages32)) {
		s.gap("packages", "uninstall registry unavailable")
	}
	return nil
}

// PowerShell 的 TCP 状态可能是枚举数字，也可能是文本。
func tcpState(raw json.RawMessage) string {
	state := strings.ToLower(strings.Trim(string(raw), "\""))
	names := [...]string{"", "closed", "listen", "synsent", "synreceived", "established",
		"finwait1", "finwait2", "closewait", "closing", "lastack", "timewait", "deletetcb", "bound"}
	if n, err := strconv.Atoi(state); err == nil && n > 0 && n < len(names) {
		return names[n]
	}
	return state
}

func collectNetwork(s *collectState) error {
	aliasByIndex := map[int]string{}
	ipRes, err := s.run(CmdIPAddress)
	if err != nil {
		return err
	}
	if ok(ipRes) {
		addresses, parseErr := decodeList[struct {
			InterfaceAlias string
			InterfaceIndex int
			IPAddress      string
			AddressFamily  string
			PrefixLength   int
		}](ipRes.Stdout)
		if parseErr == nil {
			for _, item := range addresses {
				aliasByIndex[item.InterfaceIndex] = item.InterfaceAlias
			}
		}
	}

	adapterRes, err := s.run(CmdNetAdapter)
	if err != nil {
		return err
	}
	dnsSeen := map[string]bool{}
	if ok(adapterRes) {
		adapters, parseErr := decodeList[struct {
			Description          string
			MACAddress           string
			IPAddress            []string
			DefaultIPGateway     []string
			DNSServerSearchOrder []string
		}](adapterRes.Stdout)
		if parseErr == nil {
			for _, adapter := range adapters {
				s.payload.Network.Interfaces = append(s.payload.Network.Interfaces, Interface{
					Name: adapter.Description, MAC: adapter.MACAddress, Addresses: adapter.IPAddress,
				})
				for _, dns := range adapter.DNSServerSearchOrder {
					if dns != "" && !dnsSeen[dns] {
						dnsSeen[dns] = true
						s.payload.Network.DNSServers = append(s.payload.Network.DNSServers, dns)
					}
				}
			}
		}
	} else {
		s.gap("network_interfaces", "Win32_NetworkAdapterConfiguration query failed")
	}

	routeRes, err := s.run(CmdRoute)
	if err != nil {
		return err
	}
	if ok(routeRes) {
		routes, parseErr := decodeList[struct {
			DestinationPrefix string
			NextHop           string
			InterfaceIndex    int
			RouteMetric       int
		}](routeRes.Stdout)
		if parseErr == nil {
			for _, route := range routes {
				device := aliasByIndex[route.InterfaceIndex]
				if device == "" {
					device = strconv.Itoa(route.InterfaceIndex)
				}
				s.payload.Network.Routes = append(s.payload.Network.Routes, Route{
					Destination: route.DestinationPrefix, Gateway: route.NextHop, Device: device,
					Metric: route.RouteMetric,
				})
			}
		}
	} else {
		s.gap("routes", "Get-NetRoute failed")
	}

	tcpRes, err := s.run(CmdTCP)
	if err != nil {
		return err
	}
	tcpOK := ok(tcpRes)
	if tcpOK {
		connections, parseErr := decodeList[struct {
			LocalAddress  string
			LocalPort     int
			RemoteAddress string
			RemotePort    int
			State         json.RawMessage
			OwningProcess int
		}](tcpRes.Stdout)
		tcpOK = parseErr == nil
		if tcpOK {
			for _, conn := range connections {
				process := s.processNames[conn.OwningProcess]
				state := tcpState(conn.State)
				if state == "listen" {
					s.payload.Network.ListeningPorts = append(s.payload.Network.ListeningPorts, ListeningPort{
						Protocol: "tcp", Address: conn.LocalAddress, Port: conn.LocalPort,
						Process: process, PID: conn.OwningProcess,
					})
					continue
				}
				s.payload.Network.Connections = append(s.payload.Network.Connections, Connection{
					Protocol: "tcp", LocalAddress: conn.LocalAddress, LocalPort: conn.LocalPort,
					RemoteAddress: conn.RemoteAddress, RemotePort: conn.RemotePort,
					State: state, Process: process, PID: conn.OwningProcess,
				})
			}
		}
	}

	udpRes, err := s.run(CmdUDP)
	if err != nil {
		return err
	}
	udpOK := ok(udpRes)
	if udpOK {
		endpoints, parseErr := decodeList[struct {
			LocalAddress  string
			LocalPort     int
			OwningProcess int
		}](udpRes.Stdout)
		udpOK = parseErr == nil
		if udpOK {
			for _, ep := range endpoints {
				s.payload.Network.ListeningPorts = append(s.payload.Network.ListeningPorts, ListeningPort{
					Protocol: "udp", Address: ep.LocalAddress, Port: ep.LocalPort,
					Process: s.processNames[ep.OwningProcess], PID: ep.OwningProcess,
				})
			}
		}
	}
	if !tcpOK {
		s.gap("tcp", "TCP 连接与监听端口不可用")
	}
	if !udpOK {
		s.gap("udp", "UDP 端口不可用")
	}
	return nil
}

func collectStorage(s *collectState) error {
	res, err := s.run(CmdSmbMapping)
	if err != nil {
		return err
	}
	if ok(res) {
		mappings, parseErr := decodeList[struct {
			LocalPath  string
			RemotePath string
			Status     string
		}](res.Stdout)
		if parseErr == nil {
			for _, mapping := range mappings {
				if mapping.RemotePath == "" {
					continue
				}
				s.payload.Storage.Mounts = append(s.payload.Storage.Mounts, Mount{
					Source: mapping.RemotePath, Mountpoint: mapping.LocalPath, FSType: "smb",
				})
			}
		}
	} else {
		s.gap("mounts", "Get-SmbMapping failed")
	}
	return nil
}

func collectWeb(s *collectState) error {
	certRes, err := s.run(CmdCerts)
	if err != nil {
		return err
	}
	certByThumb := map[string]Certificate{}
	if ok(certRes) {
		certs, parseErr := decodeList[struct {
			Subject     string
			Thumbprint  string
			NotAfter    json.RawMessage
			DnsNameList json.RawMessage
		}](certRes.Stdout)
		if parseErr == nil {
			for _, item := range certs {
				thumb := strings.ToUpper(strings.TrimSpace(item.Thumbprint))
				domains := parseDnsNames(item.DnsNameList)
				if len(domains) == 0 {
					domains = parseSubjectCN(item.Subject)
				}
				cert := Certificate{
					Source: "iis", Path: thumb, Domains: domains, Subject: item.Subject,
					NotAfter: parseWindowsDate(item.NotAfter),
				}
				certByThumb[thumb] = cert
			}
		}
	} else {
		s.gap("certificates", "certificate store unavailable")
	}

	bindRes, err := s.run(CmdIISSslBindings)
	if err != nil {
		return err
	}
	entry := WebConfig{Type: "iis", ServerNames: []string{}, Listen: []string{}, Certificates: []Certificate{}}
	switch {
	case ok(bindRes):
		entry.Available = true
		bindings, parseErr := decodeList[struct {
			Host       string
			Port       json.RawMessage
			Thumbprint string
			Store      string
		}](bindRes.Stdout)
		if parseErr == nil {
			seen := map[string]bool{}
			for _, binding := range bindings {
				port := rawToString(binding.Port)
				listen := binding.Host
				if listen == "" || listen == "*" {
					listen = "0.0.0.0"
				}
				if port != "" {
					listen = listen + ":" + port
				}
				if !seen[listen] {
					seen[listen] = true
					entry.Listen = append(entry.Listen, listen)
				}
				thumb := strings.ToUpper(strings.TrimSpace(binding.Thumbprint))
				if cert, found := certByThumb[thumb]; found {
					entry.Certificates = append(entry.Certificates, cert)
					if !containsCertificate(s.payload.Certificates, cert.Path) {
						s.payload.Certificates = append(s.payload.Certificates, cert)
					}
				}
			}
		}
	case iisUnavailable(bindRes):
		entry.Available = false
	default:
		entry.Error = strings.TrimSpace(firstNonEmpty(string(bindRes.Stderr), string(bindRes.Stdout)))
		s.gap("web:iis", "IIS SSL bindings query failed")
	}
	if entry.Available {
		siteRes, err := s.run(CmdIISSites)
		if err != nil {
			return err
		}
		if ok(siteRes) {
			sites, parseErr := decodeList[struct {
				Name         string
				State        string
				PhysicalPath string
			}](siteRes.Stdout)
			if parseErr == nil {
				for _, site := range sites {
					entry.ServerNames = append(entry.ServerNames, site.Name)
				}
			}
		}
	}
	s.payload.Web = append(s.payload.Web, entry)
	if len(s.payload.Certificates) == 0 && len(certByThumb) > 0 && !entry.Available {
		for _, cert := range certByThumb {
			s.payload.Certificates = append(s.payload.Certificates, cert)
		}
		sort.Slice(s.payload.Certificates, func(i, j int) bool {
			return s.payload.Certificates[i].Path < s.payload.Certificates[j].Path
		})
	}
	return nil
}

func iisUnavailable(res executor.CommandResult) bool {
	msg := strings.ToLower(string(res.Stderr) + string(res.Stdout))
	return res.ExitCode == 127 || strings.Contains(msg, "webadministration") ||
		strings.Contains(msg, "not recognized") || strings.Contains(msg, "cannot find") ||
		strings.Contains(msg, "module") || strings.Contains(msg, "not found")
}

var (
	subjectCNRe = regexp.MustCompile(`CN=([^,]+)`)
	dateMSRe    = regexp.MustCompile(`/Date\((-?\d+)\)/`)
)

func parseSubjectCN(subject string) []string {
	if m := subjectCNRe.FindStringSubmatch(subject); m != nil {
		return []string{strings.TrimSpace(m[1])}
	}
	return []string{}
}

func parseDnsNames(raw json.RawMessage) []string {
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 || string(trimmed) == "null" {
		return []string{}
	}
	var stringsList []string
	if err := json.Unmarshal(trimmed, &stringsList); err == nil {
		return uniqueStrings(stringsList)
	}
	var objects []struct{ Unicode string }
	if err := json.Unmarshal(trimmed, &objects); err == nil {
		domains := make([]string, 0, len(objects))
		for _, obj := range objects {
			if obj.Unicode != "" {
				domains = append(domains, obj.Unicode)
			}
		}
		return uniqueStrings(domains)
	}
	var single struct{ Unicode string }
	if err := json.Unmarshal(trimmed, &single); err == nil && single.Unicode != "" {
		return []string{single.Unicode}
	}
	return []string{}
}

func parseWindowsDate(raw json.RawMessage) string {
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 || string(trimmed) == "null" {
		return ""
	}
	var text string
	if err := json.Unmarshal(trimmed, &text); err != nil {
		return ""
	}
	if m := dateMSRe.FindStringSubmatch(text); m != nil {
		if ms, err := strconv.ParseInt(m[1], 10, 64); err == nil {
			return time.UnixMilli(ms).UTC().Format(time.RFC3339)
		}
	}
	for _, layout := range []string{time.RFC3339, "2006-01-02T15:04:05", "2006-01-02 15:04:05", time.RFC1123Z} {
		if parsed, err := time.Parse(layout, text); err == nil {
			return parsed.UTC().Format(time.RFC3339)
		}
	}
	return text
}

func rawToString(raw json.RawMessage) string {
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 || string(trimmed) == "null" {
		return ""
	}
	var text string
	if err := json.Unmarshal(trimmed, &text); err == nil {
		return text
	}
	return string(trimmed)
}

func containsCertificate(items []Certificate, path string) bool {
	for _, item := range items {
		if item.Path == path {
			return true
		}
	}
	return false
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

func firstNonEmpty(values ...string) string {
	for _, value := range values {
		if strings.TrimSpace(value) != "" {
			return value
		}
	}
	return ""
}

func normalizePayload(p *Payload) {
	p.System.NTPServers = nonNilStrings(p.System.NTPServers)
	p.Resources.Disks = nonNil(p.Resources.Disks)
	p.Resources.Partitions = nonNil(p.Resources.Partitions)
	p.Network.Interfaces = nonNil(p.Network.Interfaces)
	for i := range p.Network.Interfaces {
		p.Network.Interfaces[i].Addresses = nonNilStrings(p.Network.Interfaces[i].Addresses)
	}
	p.Network.Routes = nonNil(p.Network.Routes)
	p.Network.DNSServers = nonNilStrings(p.Network.DNSServers)
	p.Network.ListeningPorts = nonNil(p.Network.ListeningPorts)
	p.Network.Connections = nonNil(p.Network.Connections)
	p.Software.Packages = nonNil(p.Software.Packages)
	p.Software.Processes = nonNil(p.Software.Processes)
	p.Software.Services = nonNil(p.Software.Services)
	p.Software.Autostart = nonNil(p.Software.Autostart)
	p.Software.ScheduledTasks = nonNil(p.Software.ScheduledTasks)
	p.Storage.Mounts = nonNil(p.Storage.Mounts)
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

func nonNil[T any](v []T) []T {
	if v == nil {
		return []T{}
	}
	return v
}
