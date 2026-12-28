package windows

// Windows 采集命令（全部只读 PowerShell，精确列入 docs/delivery/whitelist.md 与 whitelist 包）。
const (
	CmdOS               = `Get-CimInstance Win32_OperatingSystem | Select-Object Caption,Version,BuildNumber,OSArchitecture,CSName | ConvertTo-Json -Compress`
	CmdComputerSystem   = `Get-CimInstance Win32_ComputerSystem | Select-Object Name,TotalPhysicalMemory,NumberOfLogicalProcessors | ConvertTo-Json -Compress`
	CmdProcessor        = `Get-CimInstance Win32_Processor | Select-Object Name,NumberOfCores,NumberOfLogicalProcessors | ConvertTo-Json -Compress`
	CmdTimeZone         = `Get-TimeZone | Select-Object Id,DisplayName | ConvertTo-Json -Compress`
	CmdTimeZoneFallback = `Get-CimInstance Win32_TimeZone | Select-Object Caption,StandardName | ConvertTo-Json -Compress`
	CmdNTP              = `Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Services\W32Time\Parameters' | Select-Object NtpServer,Type | ConvertTo-Json -Compress`
	CmdW32Time          = `Get-Service w32time | Select-Object Name,Status | ConvertTo-Json -Compress`
	CmdDiskDrive        = `Get-CimInstance Win32_DiskDrive | Select-Object Index,Model,Size,MediaType | ConvertTo-Json -Compress`
	CmdLogicalDisk      = `Get-CimInstance Win32_LogicalDisk -Filter "DriveType=3" | Select-Object DeviceID,VolumeName,FileSystem,Size,FreeSpace | ConvertTo-Json -Compress`
	CmdVolume           = `Get-Volume | Select-Object DriveLetter,FileSystemLabel,FileSystem,Size,SizeRemaining,DriveType | ConvertTo-Json -Compress`
	CmdIPAddress        = `Get-NetIPAddress | Select-Object InterfaceAlias,InterfaceIndex,IPAddress,AddressFamily,PrefixLength | ConvertTo-Json -Compress`
	CmdRoute            = `Get-NetRoute -AddressFamily IPv4 | Select-Object DestinationPrefix,NextHop,InterfaceIndex,RouteMetric | ConvertTo-Json -Compress`
	CmdTCP              = `Get-NetTCPConnection | Select-Object LocalAddress,LocalPort,RemoteAddress,RemotePort,State,OwningProcess | ConvertTo-Json -Compress`
	CmdUDP              = `Get-NetUDPEndpoint | Select-Object LocalAddress,LocalPort,OwningProcess | ConvertTo-Json -Compress`
	CmdNetAdapter       = `Get-CimInstance Win32_NetworkAdapterConfiguration -Filter "IPEnabled=True" | Select-Object Description,MACAddress,IPAddress,DefaultIPGateway,DNSServerSearchOrder | ConvertTo-Json -Compress -Depth 4`
	CmdProcess          = `$owners=@{}; try { Get-Process -IncludeUserName -ErrorAction SilentlyContinue | ForEach-Object { $owners[$_.Id]=$_.UserName } } catch { $owners=@{} }; Get-CimInstance Win32_Process | Select-Object ProcessId,Name,CommandLine,@{Name='User';Expression={$owners[[int]$_.ProcessId]}} | ConvertTo-Json -Compress`
	CmdService          = `Get-CimInstance Win32_Service | Select-Object Name,DisplayName,State,StartMode,PathName | ConvertTo-Json -Compress`
	CmdScheduledTask    = `Get-ScheduledTask | Select-Object TaskName,TaskPath,State | ConvertTo-Json -Compress`
	CmdUninstall64      = `Get-ItemProperty 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*' | Select-Object DisplayName,DisplayVersion,Publisher,InstallDate | Where-Object { $_.DisplayName } | ConvertTo-Json -Compress`
	CmdUninstall32      = `Get-ItemProperty 'HKLM:\Software\Wow6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*' | Select-Object DisplayName,DisplayVersion,Publisher,InstallDate | Where-Object { $_.DisplayName } | ConvertTo-Json -Compress`
	CmdSmbMapping       = `Get-SmbMapping | Select-Object LocalPath,RemotePath,Status | ConvertTo-Json -Compress`
	CmdIISSslBindings   = `Import-Module WebAdministration; Get-ChildItem IIS:\SslBindings | Select-Object Host,Port,Thumbprint,Store | ConvertTo-Json -Compress`
	CmdIISSites         = `Import-Module WebAdministration; Get-Website | Select-Object Name,State,PhysicalPath | ConvertTo-Json -Compress`
	CmdCerts            = `Get-ChildItem Cert:\LocalMachine\My | Select-Object Subject,Thumbprint,NotAfter,DnsNameList | ConvertTo-Json -Compress -Depth 4`

	// CmdPerfSample 单次受控 PowerShell 调用返回全部性能采样原始计数（A-02）：
	// 仅使用英文类名/属性名的 CIM 数值字段，避免中文系统 PDH 计数器名称本地化；
	// 输出单行 JSON，供 60 秒无代理采样解析九项指标（不写目标机磁盘、不修改配置）。
	CmdPerfSample = `[pscustomobject]@{ cpu = @(Get-CimInstance Win32_PerfRawData_PerfOS_Processor -ErrorAction SilentlyContinue | Select-Object Name,PercentIdleTime,Timestamp_Sys100NS); mem = @(Get-CimInstance Win32_OperatingSystem -ErrorAction SilentlyContinue | Select-Object TotalVisibleMemorySize,FreePhysicalMemory); disk = @(Get-CimInstance Win32_PerfRawData_PerfDisk_PhysicalDisk -ErrorAction SilentlyContinue | Select-Object Name,DiskReadsPerSec,DiskWritesPerSec,DiskReadBytesPerSec,DiskWriteBytesPerSec); net = @(Get-CimInstance Win32_PerfRawData_Tcpip_NetworkInterface -ErrorAction SilentlyContinue | Select-Object Name,BytesReceivedPerSec,BytesSentPerSec); volumes = @(Get-CimInstance Win32_LogicalDisk -Filter "DriveType=3" -ErrorAction SilentlyContinue | Select-Object DeviceID,Size,FreeSpace) } | ConvertTo-Json -Compress -Depth 4`
)

// ConfigCommands 返回一轮 Windows 配置采集（PRD 3.2.1）使用的全部白名单只读命令（按执行顺序去重）。
// 供支持 BatchCommandRunner 的执行器一次性批量运行，避免为每条命令重复启动 PowerShell。
func ConfigCommands() []string {
	return []string{
		CmdOS, CmdComputerSystem, CmdProcessor, CmdTimeZone, CmdTimeZoneFallback, CmdNTP,
		CmdDiskDrive, CmdLogicalDisk, CmdVolume, CmdProcess, CmdService, CmdScheduledTask,
		CmdUninstall64, CmdUninstall32, CmdIPAddress, CmdNetAdapter, CmdRoute, CmdTCP, CmdUDP,
		CmdSmbMapping, CmdCerts, CmdIISSslBindings, CmdIISSites,
	}
}
