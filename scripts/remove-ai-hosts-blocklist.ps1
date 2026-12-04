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
    # Undo an active exam internet lockdown: drop only the agent's rules and restore saved profile values.
    try {
        Get-NetFirewallRule -PolicyStore PersistentStore -Group 'PCAgent Exam Lockdown' -ErrorAction SilentlyContinue | Remove-NetFirewallRule
        $stateKey = 'HKLM:\SOFTWARE\PCAgent\Exam'
        $saved = (Get-ItemProperty -LiteralPath $stateKey -Name FirewallSnapshot -ErrorAction SilentlyContinue).FirewallSnapshot
        if ($saved) {
            foreach ($entry in ($saved | ConvertFrom-Json).profiles) {
                Set-NetFirewallProfile -PolicyStore PersistentStore -Name $entry.name -Enabled $entry.enabled `
                    -DefaultInboundAction $entry.inbound -DefaultOutboundAction $entry.outbound
            }
            Remove-ItemProperty -LiteralPath $stateKey -Name FirewallSnapshot -Force
        }
    } catch {
        Write-Warning ('Exam lockdown cleanup failed: ' + $_.Exception.Message)
    }
}
# Remove only the name resolution (NRPT) rules the agent added.
try {
    Get-DnsClientNrptRule -ErrorAction Stop | Where-Object { $_.Comment -eq 'PCAgent AI BLOCKLIST' } |
        ForEach-Object { Remove-DnsClientNrptRule -Name $_.Name -Force }
} catch {
    Write-Warning ('NRPT cleanup failed: ' + $_.Exception.Message)
}
# Remove only the browser policy values that the agent recorded as added by itself.
$policyMarker = Join-Path $env:ProgramData 'PCAgent\ai-browser-policy.txt'
if (Test-Path -LiteralPath $policyMarker) {
    $known = @{
        'HKLM\SOFTWARE\Policies\Google\Chrome|NetworkPredictionOptions' = 'HKLM:\SOFTWARE\Policies\Google\Chrome'
        'HKLM\SOFTWARE\Policies\Microsoft\Edge|NetworkPredictionOptions' = 'HKLM:\SOFTWARE\Policies\Microsoft\Edge'
        'HKLM\SOFTWARE\Policies\Microsoft\Edge|HubsSidebarEnabled' = 'HKLM:\SOFTWARE\Policies\Microsoft\Edge'
        'HKLM\SOFTWARE\Policies\Google\Chrome|DnsOverHttpsMode' = 'HKLM:\SOFTWARE\Policies\Google\Chrome'
        'HKLM\SOFTWARE\Policies\Microsoft\Edge|DnsOverHttpsMode' = 'HKLM:\SOFTWARE\Policies\Microsoft\Edge'
        'HKLM\SOFTWARE\Policies\Mozilla\Firefox\DNSOverHTTPS|Enabled' = 'HKLM:\SOFTWARE\Policies\Mozilla\Firefox\DNSOverHTTPS'
    }
    foreach ($id in @(Get-Content -LiteralPath $policyMarker)) {
        if ($known.ContainsKey($id)) {
            Remove-ItemProperty -LiteralPath $known[$id] -Name ($id -split '\|')[1] -ErrorAction SilentlyContinue
        }
    }
    Remove-Item -LiteralPath $policyMarker -Force -ErrorAction SilentlyContinue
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

# The hosts file is protected by antivirus software: leave it alone unless our section still blocks something.
if (($endIndexes[0] - $startIndexes[0]) -le 1) { return }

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
