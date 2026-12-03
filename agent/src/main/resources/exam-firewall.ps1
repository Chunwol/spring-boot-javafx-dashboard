# PCAgent exam internet lockdown. The agent prepends $Action and $InputJson and runs this
# script as SYSTEM through -EncodedCommand, so no writable script file is executed.
# Existing firewall rules are never modified: the agent adds its own outbound Block rules
# (block rules win over allow rules) and restores only the profile values it changed.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$group = 'PCAgent Exam Lockdown'
$examDir = Join-Path $env:ProgramData 'PCAgent\exam'
$snapshotPath = Join-Path $examDir 'firewall-snapshot.json'
$profileNames = @('Domain', 'Private', 'Public')

function Protect-ExamDir {
    # Standard users can create folders under ProgramData, so never follow a link or reuse a folder they own.
    foreach ($path in @((Split-Path -Parent $examDir), $examDir)) {
        $item = Get-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
        if ($item -and ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { [IO.Directory]::Delete($path) }
    }
    if (Test-Path -LiteralPath $examDir) {
        $owner = (Get-Item -LiteralPath $examDir -Force).GetAccessControl('Owner').GetOwner([Security.Principal.SecurityIdentifier]).Value
        if ($owner -notin @('S-1-5-18', 'S-1-5-32-544')) {
            Rename-Item -LiteralPath $examDir -NewName ('exam.untrusted-' + [guid]::NewGuid().ToString('N'))
        }
    }
    New-Item -ItemType Directory -Force -Path $examDir | Out-Null
    & icacls.exe $examDir /setowner '*S-1-5-32-544' /L /C /Q | Out-Null
    & icacls.exe $examDir /inheritance:r /grant:r '*S-1-5-18:(OI)(CI)F' '*S-1-5-32-544:(OI)(CI)F' /L /C /Q | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'EXAM_DIR_ACL_FAILED' }
}

function Get-OurRules([string]$store) {
    @(Get-NetFirewallRule -PolicyStore $store -Group $group -ErrorAction SilentlyContinue)
}

function Get-Inventory {
    $dns = @(Get-DnsClientServerAddress -ErrorAction SilentlyContinue | ForEach-Object { $_.ServerAddresses })
    $dhcp = @(Get-CimInstance Win32_NetworkAdapterConfiguration -Filter 'IPEnabled=True' -ErrorAction SilentlyContinue |
        Where-Object { $_.DHCPEnabled -and $_.DHCPServer } | ForEach-Object { $_.DHCPServer })
    $local = @(Get-NetIPAddress -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -ne '::1' } |
        ForEach-Object { ($_.IPAddress -replace '%.*$', '') + '/' + $_.PrefixLength })
    $scmate = @()
    # Only installs under Program Files count: a student cannot put a program there to get it allowed.
    $scmateRoot = '^(' + ((@($env:ProgramFiles, ${env:ProgramFiles(x86)}) | Where-Object { $_ } |
        ForEach-Object { [regex]::Escape($_) }) -join '|') + ')\\SCMATE[^\\]*\\'
    $ids = @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue |
        Where-Object { $_.ExecutablePath -match $scmateRoot } | ForEach-Object { [int]$_.ProcessId })
    if ($ids.Count -gt 0) {
        $scmate = @(Get-NetTCPConnection -ErrorAction SilentlyContinue |
            Where-Object { $ids -contains $_.OwningProcess -and $_.RemoteAddress -notin @('0.0.0.0', '::', '127.0.0.1', '::1') } |
            ForEach-Object { $_.RemoteAddress })
    }
    [ordered]@{
        dns = @($dns | Where-Object { $_ } | Sort-Object -Unique)
        dhcp = @($dhcp | Where-Object { $_ } | Sort-Object -Unique)
        local = @($local | Sort-Object -Unique)
        scmate = @($scmate | Sort-Object -Unique)
    }
}

function Get-Verification {
    $svc = Get-Service -Name MpsSvc -ErrorAction SilentlyContinue
    if (-not $svc -or $svc.Status -ne 'Running') { return [ordered]@{ ok = $false; detail = 'FIREWALL_SERVICE_STOPPED'; signature = $null } }
    $active = @(Get-NetFirewallProfile -PolicyStore ActiveStore)
    if (@($active | Where-Object { [string]$_.Enabled -ne 'True' }).Count -gt 0) {
        $gpo = @(Get-NetFirewallProfile -PolicyStore RSOP -ErrorAction SilentlyContinue | Where-Object { [string]$_.Enabled -eq 'False' })
        return [ordered]@{ ok = $false; detail = $(if ($gpo.Count) { 'GPO_FIREWALL_DISABLED' } else { 'PROFILE_DISABLED' }); signature = $null }
    }
    if (@($active | Where-Object { [string]$_.AllowLocalFirewallRules -eq 'False' }).Count -gt 0) {
        return [ordered]@{ ok = $false; detail = 'GPO_BLOCKS_LOCAL_RULES'; signature = $null }
    }
    $rules = @(Get-OurRules 'ActiveStore' | Where-Object { [string]$_.Enabled -eq 'True' -and [string]$_.Action -eq 'Block' -and [string]$_.Direction -eq 'Outbound' })
    if ($rules.Count -eq 0) { return [ordered]@{ ok = $false; detail = 'RULE_MISSING'; signature = $null } }
    $signatures = @($rules | ForEach-Object { [string]$_.Description } | Sort-Object -Unique)
    if ($signatures.Count -ne 1 -or -not $signatures[0].StartsWith('sig:')) { return [ordered]@{ ok = $false; detail = 'RULE_MISMATCH'; signature = $null } }
    [ordered]@{ ok = $true; detail = ''; signature = $signatures[0].Substring(4) }
}

function Read-Snapshot {
    if (-not (Test-Path -LiteralPath $snapshotPath)) { return $null }
    $snapshot = Get-Content -LiteralPath $snapshotPath -Raw | ConvertFrom-Json
    $valid = @('True', 'False', 'NotConfigured')
    $actions = @('Allow', 'Block', 'NotConfigured')
    foreach ($name in $profileNames) {
        $entry = @($snapshot.profiles | Where-Object { $_.name -eq $name })
        if ($entry.Count -ne 1 -or $entry[0].enabled -notin $valid -or $entry[0].inbound -notin $actions -or $entry[0].outbound -notin $actions) {
            throw 'SNAPSHOT_INVALID'
        }
    }
    $snapshot
}

function Invoke-Apply($request) {
    $svc = Get-Service -Name MpsSvc
    if ($svc.Status -ne 'Running') {
        try { Start-Service -Name MpsSvc } catch { return [ordered]@{ state = 'FAILED'; detail = 'FIREWALL_SERVICE_STOPPED' } }
    }
    Protect-ExamDir
    $snapshot = Read-Snapshot
    if (-not $snapshot) {
        # First activation: remember only the values this script will change.
        $profiles = @(Get-NetFirewallProfile -PolicyStore PersistentStore | ForEach-Object {
            [ordered]@{ name = [string]$_.Name; enabled = [string]$_.Enabled; inbound = [string]$_.DefaultInboundAction; outbound = [string]$_.DefaultOutboundAction }
        })
        $temporary = $snapshotPath + '.tmp'
        ([ordered]@{ createdAt = (Get-Date).ToString('o'); profiles = $profiles } | ConvertTo-Json -Depth 4) |
            Set-Content -LiteralPath $temporary -Encoding UTF8
        Move-Item -LiteralPath $temporary -Destination $snapshotPath -Force
        $snapshot = Read-Snapshot
    }
    Get-OurRules 'PersistentStore' | Remove-NetFirewallRule
    $description = 'sig:' + [string]$request.signature
    if (@($request.v4).Count -gt 0) {
        New-NetFirewallRule -PolicyStore PersistentStore -DisplayName ($group + ' IPv4') -Group $group -Description $description `
            -Direction Outbound -Action Block -Profile Any -RemoteAddress @($request.v4) | Out-Null
    }
    if (@($request.v6).Count -gt 0) {
        New-NetFirewallRule -PolicyStore PersistentStore -DisplayName ($group + ' IPv6') -Group $group -Description $description `
            -Direction Outbound -Action Block -Profile Any -RemoteAddress @($request.v6) | Out-Null
    }
    foreach ($entry in $snapshot.profiles) {
        if ($entry.enabled -ne 'True') {
            # This profile had the firewall off: keep inbound open as before, only outbound is restricted.
            Set-NetFirewallProfile -PolicyStore PersistentStore -Name $entry.name -DefaultInboundAction Allow -Enabled True
        }
    }
    $verification = Get-Verification
    if (-not $verification.ok) { return [ordered]@{ state = 'FAILED'; detail = $verification.detail } }
    if ($verification.signature -ne [string]$request.signature) { return [ordered]@{ state = 'FAILED'; detail = 'RULE_MISMATCH' } }
    [ordered]@{ state = 'ACTIVE'; detail = '' }
}

function Invoke-Release {
    Get-OurRules 'PersistentStore' | Remove-NetFirewallRule
    if (Test-Path -LiteralPath $examDir) { Protect-ExamDir }
    $snapshot = Read-Snapshot
    if ($snapshot) {
        foreach ($entry in $snapshot.profiles) {
            Set-NetFirewallProfile -PolicyStore PersistentStore -Name $entry.name -Enabled $entry.enabled `
                -DefaultInboundAction $entry.inbound -DefaultOutboundAction $entry.outbound
        }
        Remove-Item -LiteralPath $snapshotPath -Force
    }
    if ((Get-OurRules 'ActiveStore').Count -gt 0) { return [ordered]@{ state = 'FAILED'; detail = 'RULE_REMOVE_FAILED' } }
    [ordered]@{ state = 'OFF'; detail = '' }
}

try {
    $request = $InputJson | ConvertFrom-Json
    switch ($Action) {
        'Status' {
            $result = [ordered]@{
                inventory = Get-Inventory
                verification = Get-Verification
                snapshot = (Test-Path -LiteralPath $snapshotPath)
                rules = (Get-OurRules 'PersistentStore').Count
            }
        }
        'Apply' { $result = Invoke-Apply $request }
        'Release' { $result = Invoke-Release }
        default { $result = [ordered]@{ state = 'FAILED'; detail = 'UNKNOWN_ACTION' } }
    }
} catch {
    $message = [string]$_.Exception.Message
    if ($message.Length -gt 180) { $message = $message.Substring(0, 180) }
    $result = [ordered]@{ state = 'FAILED'; detail = 'ERROR: ' + $message }
}
Write-Output ($result | ConvertTo-Json -Compress -Depth 6)
