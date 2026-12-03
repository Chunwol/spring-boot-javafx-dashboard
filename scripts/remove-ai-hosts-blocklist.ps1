#Requires -Version 5.1
[CmdletBinding()]
param(
    [string]$HostsPath = "$env:SystemRoot\System32\drivers\etc\hosts",
    [switch]$StopAgent,
    [string]$InstallDir = 'C:\Program Files\PCAgent'
)

$ErrorActionPreference = 'Stop'
$start = '# BEGIN PCAgent AI BLOCKLIST'
$end = '# END PCAgent AI BLOCKLIST'

if ($StopAgent) {
    foreach ($task in @(
        @{ Path = '\'; Name = 'PCAgentWatchdog' },
        @{ Path = '\'; Name = 'PCAgentAiLockUI' },
        @{ Path = '\'; Name = 'PCAgent' },
        @{ Path = '\PCAgent\'; Name = 'Main' }
    )) {
        try { Stop-ScheduledTask -TaskPath $task.Path -TaskName $task.Name -ErrorAction SilentlyContinue } catch {}
    }
    foreach ($task in @(
        @{ Path = '\'; Name = 'PCAgentWatchdog' },
        @{ Path = '\'; Name = 'PCAgentAiLockUI' },
        @{ Path = '\'; Name = 'PCAgent' },
        @{ Path = '\PCAgent\'; Name = 'Main' }
    )) {
        try { Unregister-ScheduledTask -TaskPath $task.Path -TaskName $task.Name -Confirm:$false -ErrorAction SilentlyContinue } catch {}
    }
    Start-Sleep -Seconds 2
    $currentPid = $PID
    Get-CimInstance Win32_Process -Filter "Name = 'powershell.exe' OR Name = 'java.exe' OR Name = 'javaw.exe' OR Name = 'PCAgent.exe' OR Name = 'agent.exe'" |
        Where-Object {
            $_.ProcessId -ne $currentPid -and
            (($_.CommandLine -and $_.CommandLine.IndexOf($InstallDir, [StringComparison]::OrdinalIgnoreCase) -ge 0) -or
             ($_.ExecutablePath -and $_.ExecutablePath.IndexOf($InstallDir, [StringComparison]::OrdinalIgnoreCase) -ge 0))
        } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
    Start-Sleep -Seconds 2
}
if (-not (Test-Path -LiteralPath $HostsPath -PathType Leaf)) { return }

$text = [IO.File]::ReadAllText($HostsPath)
$lines = [regex]::Split($text, "`r`n|`n|`r")
$startIndexes = @(); $endIndexes = @()
for ($i = 0; $i -lt $lines.Length; $i++) {
    if ($lines[$i] -ceq $start) { $startIndexes += $i }
    if ($lines[$i] -ceq $end) { $endIndexes += $i }
}
if ($startIndexes.Count -eq 0 -and $endIndexes.Count -eq 0) { return }
if ($startIndexes.Count -ne 1 -or $endIndexes.Count -ne 1 -or $endIndexes[0] -le $startIndexes[0]) {
    throw 'PCAgent AI hosts markers are malformed; refusing to modify the hosts file.'
}

$kept = @()
if ($startIndexes[0] -gt 0) { $kept += $lines[0..($startIndexes[0] - 1)] }
if ($endIndexes[0] -lt ($lines.Length - 1)) { $kept += $lines[($endIndexes[0] + 1)..($lines.Length - 1)] }
$newline = if ($text.Contains("`r`n")) { "`r`n" } else { "`n" }
$result = $kept -join $newline
$encoding = [Text.UTF8Encoding]::new($false)
$hostsDirectory = Split-Path -Parent $HostsPath
$temporary = Join-Path $hostsDirectory ('.hosts-pcagent-' + [guid]::NewGuid().ToString('N') + '.tmp')
try {
    [IO.File]::WriteAllText($temporary, $result, $encoding)
    Move-Item -LiteralPath $temporary -Destination $HostsPath -Force
} finally {
    if (Test-Path -LiteralPath $temporary) { Remove-Item -LiteralPath $temporary -Force }
}
Write-Host '[OK] PCAgent AI hosts entries removed.'
