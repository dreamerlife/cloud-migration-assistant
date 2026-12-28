<#
.SYNOPSIS
  Sample CPU and working set of the Windows Agent including all descendant processes (B-07 resource check).
.DESCRIPTION
  - Process tree: agent process and all descendants (recursive ParentProcessId), identified by PID + creation time.
  - CPU counters: Win32_Process KernelModeTime + UserModeTime (100ns units, summed across all logical CPUs).
    Each row reports the delta since the previous sample; cpu_one_core_pct uses 100% = one logical core.
  - Actual sample interval: interval_s is the wall time between the two completed CPU reads; percentages use it
    instead of assuming a fixed 5 second interval.
  - Exited child processes are no longer in the tree; use a smaller -IntervalSeconds to observe short-lived children.
  - Read-only: only reads process/service information and optional pid/online files; appends rows to CSV.
  NOTE: keep this file ASCII-only so Windows PowerShell 5.1 can parse it without a UTF-8 BOM.
#>
param(
    [int]$DurationSeconds = 3600,
    [double]$IntervalSeconds = 5,
    [string]$OutFile = 'C:\ProgramData\CmaB07\agent-resource-samples.csv',
    [string]$ServiceName = 'CmaAgent',
    [string]$AgentProcessName = 'cma-agent',
    [string]$WorkRoot = 'C:\ProgramData\CmaB07',
    [string]$OnlineFile = 'C:\ProgramData\CmaAgent\work\online'
)

$ErrorActionPreference = 'Continue'
function Get-CreationTicks($Process) {
    if ($Process.CreationDate -is [DateTime]) { return $Process.CreationDate.ToUniversalTime().Ticks }
    if ($Process.CreationDate) {
        try { return [Management.ManagementDateTimeConverter]::ToDateTime([string]$Process.CreationDate).ToUniversalTime().Ticks }
        catch { return 0 }
    }
    return 0
}

$header = 'timestamp_utc,service_state,start_mode,pid,process_count,worker_process_count,cpu_seconds,agent_cpu_seconds,child_cpu_seconds,interval_s,cpu_one_core_pct,cpu_system_pct,working_set_mb,agent_working_set_mb,child_working_set_mb,private_mb,node_running,https_running,online_file,stale_parent_edges,unknown_creation_times'
if (-not [IO.File]::Exists($OutFile)) {
    Set-Content -LiteralPath $OutFile -Value $header -Encoding UTF8
}

$start = [DateTime]::UtcNow
$prevAt = $null
$prevCpu = @{}  # process instance key (PID|creation ticks) -> cumulative CPU seconds

while (([DateTime]::UtcNow - $start).TotalSeconds -lt $DurationSeconds) {
    $svc = Get-Service -Name $ServiceName -ErrorAction SilentlyContinue
    $state = 'NotFound'
    $startMode = ''
    if ($svc) { $state = [string]$svc.Status; $startMode = [string]$svc.StartType }
    $agent = Get-Process -Name $AgentProcessName -ErrorAction SilentlyContinue | Sort-Object Id | Select-Object -First 1
    $agentPid = 0
    if ($agent) { $agentPid = [int]$agent.Id }

    # Process tree snapshot (agent process and all descendants), read from one process table query.
    $staleEdges = 0
    $unknownTimes = 0
    $tree = @()
    if ($agentPid -gt 0) {
        $all = @(Get-CimInstance Win32_Process -Property ProcessId, ParentProcessId, CreationDate, KernelModeTime, UserModeTime, WorkingSetSize -ErrorAction SilentlyContinue)
        $childMap = @{}
        foreach ($p in $all) {
            $parent = [int]$p.ParentProcessId
            if (-not $childMap.ContainsKey($parent)) { $childMap[$parent] = New-Object System.Collections.ArrayList }
            [void]$childMap[$parent].Add($p)
        }
        $seen = New-Object System.Collections.Generic.HashSet[int]
        $queue = New-Object System.Collections.Queue
        foreach ($p in $all) {
            if ([int]$p.ProcessId -eq $agentPid) { [void]$queue.Enqueue($p); break }
        }
        $items = New-Object System.Collections.ArrayList
        while ($queue.Count -gt 0) {
            $cur = $queue.Dequeue()
            $curPid = [int]$cur.ProcessId
            $parentTicks = Get-CreationTicks $cur
            if ($parentTicks -eq 0) { $unknownTimes++ }
            if (-not $seen.Add($curPid)) { continue }
            [void]$items.Add($cur)
            if ($childMap.ContainsKey($curPid)) {
                foreach ($c in $childMap[$curPid]) {
                    # ParentProcessId survives parent exit. A child older than this PID instance belongs to a different tree.
                    $childTicks = Get-CreationTicks $c
                    if ($childTicks -gt 0 -and $childTicks -lt $parentTicks) { $staleEdges++; continue }
                    if (-not $seen.Contains([int]$c.ProcessId)) { [void]$queue.Enqueue($c) }
                }
            }
        }
        $tree = @($items)
    }
    # Timestamp is taken after the process table query: it is the actual observation time of this CPU reading.
    $at = [DateTime]::UtcNow

    $cpuNow = @{}
    $agentCpu = 0.0
    $childCpu = 0.0
    $agentWs = 0.0
    $childWs = 0.0
    $workerCount = 0
    foreach ($p in $tree) {
        $creationTicks = Get-CreationTicks $p
        $key = '' + [int]$p.ProcessId + '|' + $creationTicks
        $cum = ([double]$p.KernelModeTime + [double]$p.UserModeTime) / 10000000.0
        $cpuNow[$key] = $cum
        $delta = 0.0
        if ($prevCpu.ContainsKey($key)) {
            $delta = $cum - [double]$prevCpu[$key]
            if ($delta -lt 0) { $delta = 0 }
        }
        elseif ($prevAt -and $creationTicks -gt $prevAt.Ticks -and $creationTicks -le $at.Ticks) {
            # A process born within this interval has no previous row, but all of its CPU is attributable.
            $delta = $cum
        }
        $ws = [double]$p.WorkingSetSize / 1MB
        if ([int]$p.ProcessId -eq $agentPid) {
            $agentCpu += $delta
            $agentWs += $ws
        } else {
            $childCpu += $delta
            $childWs += $ws
            $workerCount++
        }
    }
    $totalCpu = $agentCpu + $childCpu
    $totalWs = $agentWs + $childWs

    $interval = ''
    $oneCore = ''
    $systemPct = ''
    if ($prevAt -and $at -gt $prevAt) {
        $elapsed = ($at - $prevAt).TotalSeconds
        if ($elapsed -gt 0) {
            $interval = [math]::Round($elapsed, 3)
            $oneCore = [math]::Round($totalCpu / $elapsed * 100, 4)
            $systemPct = [math]::Round($totalCpu / $elapsed / [Environment]::ProcessorCount * 100, 4)
        }
    }
    $privateMb = 0.0
    if ($agent) { $privateMb = [double]$agent.PrivateMemorySize64 / 1MB }

    $nodeRunning = $false
    if ([IO.File]::Exists((Join-Path $WorkRoot 'node.pid'))) {
        $n = 0
        if ([int]::TryParse(([IO.File]::ReadAllText((Join-Path $WorkRoot 'node.pid'))).Trim(), [ref]$n) -and
                $n -gt 0 -and [bool](Get-Process -Id $n -ErrorAction SilentlyContinue)) { $nodeRunning = $true }
    }
    $httpsRunning = $false
    if ([IO.File]::Exists((Join-Path $WorkRoot 'https.pid'))) {
        $n = 0
        if ([int]::TryParse(([IO.File]::ReadAllText((Join-Path $WorkRoot 'https.pid'))).Trim(), [ref]$n) -and
                $n -gt 0 -and [bool](Get-Process -Id $n -ErrorAction SilentlyContinue)) { $httpsRunning = $true }
    }
    $online = [IO.File]::Exists($OnlineFile)

    $row = @(
        $at.ToString('o'), $state, $startMode, $agentPid, $tree.Count, $workerCount,
        [math]::Round($totalCpu, 4), [math]::Round($agentCpu, 4), [math]::Round($childCpu, 4), $interval,
        $oneCore, $systemPct, [math]::Round($totalWs, 4), [math]::Round($agentWs, 4), [math]::Round($childWs, 4),
        [math]::Round($privateMb, 4), $nodeRunning, $httpsRunning, $online, $staleEdges, $unknownTimes
    ) -join ','
    Add-Content -LiteralPath $OutFile -Value $row -Encoding UTF8
    $prevCpu = $cpuNow
    $prevAt = $at

    $next = $at.AddSeconds($IntervalSeconds)
    $sleepMs = [int][Math]::Max(0, ($next - [DateTime]::UtcNow).TotalMilliseconds)
    Start-Sleep -Milliseconds $sleepMs
}