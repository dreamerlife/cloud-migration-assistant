// Package windows 实现 Windows 无代理 WinRM 采集器（T2-05，PRD 3.2.1/3.2.5）。
// Payload 字段合同与 Linux 对齐，供 T2-08 合并与 T2-09 识别复用。
package windows

const SchemaVersion = 1

// Payload 是 HostRecord.payload_json 的字段合同（供 T2-08 合并与 T2-09 识别复用）。
type Payload struct {
	SchemaVersion int           `json:"schema_version"`
	CollectedAt   string        `json:"collected_at"`
	Source        string        `json:"source"`
	System        System        `json:"system"`
	Resources     Resources     `json:"resources"`
	Network       Network       `json:"network"`
	Software      Software      `json:"software"`
	Storage       Storage       `json:"storage"`
	Web           []WebConfig   `json:"web"`
	Certificates  []Certificate `json:"certificates"`
	Gaps          []Gap         `json:"gaps"`
}

type System struct {
	Hostname    string   `json:"hostname"`
	OSName      string   `json:"os_name"`
	OSVersion   string   `json:"os_version"`
	OSID        string   `json:"os_id"`
	OSVersionID string   `json:"os_version_id"`
	Kernel      string   `json:"kernel"`
	Arch        string   `json:"arch"`
	CPUModel    string   `json:"cpu_model"`
	Timezone    string   `json:"timezone"`
	NTPServers  []string `json:"ntp_servers"`
	NTPSynced   *bool    `json:"ntp_synced"`
}

type Resources struct {
	VCPU       int         `json:"vcpu"`
	MemBytes   int64       `json:"mem_bytes"`
	Disks      []Disk      `json:"disks"`
	Partitions []Partition `json:"partitions"`
}

type Disk struct {
	Name       string `json:"name"`
	Type       string `json:"type"`
	Model      string `json:"model"`
	SizeBytes  int64  `json:"size_bytes"`
	Rotational *bool  `json:"rotational"`
	Mountpoint string `json:"mountpoint"`
}

type Partition struct {
	Device         string `json:"device"`
	Mountpoint     string `json:"mountpoint"`
	FSType         string `json:"fstype"`
	SizeBytes      int64  `json:"size_bytes"`
	UsedBytes      int64  `json:"used_bytes"`
	AvailableBytes int64  `json:"available_bytes"`
}

type Network struct {
	Interfaces     []Interface     `json:"interfaces"`
	Routes         []Route         `json:"routes"`
	DNSServers     []string        `json:"dns_servers"`
	ListeningPorts []ListeningPort `json:"listening_ports"`
	Connections    []Connection    `json:"connections"`
}

type Interface struct {
	Name      string   `json:"name"`
	MAC       string   `json:"mac"`
	State     string   `json:"state"`
	MTU       int      `json:"mtu"`
	Addresses []string `json:"addresses"`
}

type Route struct {
	Destination string `json:"destination"`
	Gateway     string `json:"gateway"`
	Device      string `json:"device"`
	Metric      int    `json:"metric"`
}

type ListeningPort struct {
	Protocol string `json:"protocol"`
	Address  string `json:"address"`
	Port     int    `json:"port"`
	Process  string `json:"process"`
	PID      int    `json:"pid"`
}

type Connection struct {
	Protocol      string `json:"protocol"`
	LocalAddress  string `json:"local_address"`
	LocalPort     int    `json:"local_port"`
	RemoteAddress string `json:"remote_address"`
	RemotePort    int    `json:"remote_port"`
	State         string `json:"state"`
	Process       string `json:"process"`
	PID           int    `json:"pid"`
}

type Software struct {
	Packages       []Package       `json:"packages"`
	Processes      []Process       `json:"processes"`
	Services       []Service       `json:"services"`
	Autostart      []Autostart     `json:"autostart"`
	ScheduledTasks []ScheduledTask `json:"scheduled_tasks"`
}

type Package struct {
	Name    string `json:"name"`
	Version string `json:"version"`
	Arch    string `json:"arch"`
	Source  string `json:"source"`
}

type Process struct {
	PID  int    `json:"pid"`
	User string `json:"user"`
	Comm string `json:"comm"`
	Args string `json:"args"`
}

type Service struct {
	Name        string `json:"name"`
	Load        string `json:"load"`
	Active      string `json:"active"`
	Sub         string `json:"sub"`
	Description string `json:"description"`
}

type Autostart struct {
	Name    string `json:"name"`
	State   string `json:"state"`
	Enabled bool   `json:"enabled"`
}

type ScheduledTask struct {
	Source   string `json:"source"`
	User     string `json:"user"`
	Schedule string `json:"schedule"`
	Command  string `json:"command"`
}

type Storage struct {
	Mounts []Mount `json:"mounts"`
}

type Mount struct {
	Source     string `json:"source"`
	Mountpoint string `json:"mountpoint"`
	FSType     string `json:"fstype"`
}

type WebConfig struct {
	Type         string        `json:"type"`
	Available    bool          `json:"available"`
	ServerNames  []string      `json:"server_names"`
	Listen       []string      `json:"listen"`
	Certificates []Certificate `json:"certificates"`
	Error        string        `json:"error,omitempty"`
}

type Certificate struct {
	Source   string   `json:"source"`
	Path     string   `json:"path"`
	Domains  []string `json:"domains"`
	Subject  string   `json:"subject"`
	NotAfter string   `json:"not_after"`
	Error    string   `json:"error,omitempty"`
}

// Gap 记录采集缺失/权限不足（D-07、T3-08 与 T2-09 复用）。
type Gap struct {
	Item   string `json:"item"`
	Reason string `json:"reason"`
}
