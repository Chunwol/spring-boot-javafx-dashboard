# PCAgent exam USB external storage block. The agent prepends $Action and $InputJson and runs this
# script as SYSTEM through -EncodedCommand, so no writable script file is executed.
# Blocks USB flash drives, external USB HDD/SSD (USBSTOR/UASPStor), and phone MTP/WPD storage while
# keeping USB keyboards, mice, headsets, webcams, and internal system/boot disks untouched.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$stateKey = 'HKLM:\SOFTWARE\PCAgent\Exam'
$policyRoot = 'HKLM:\SOFTWARE\Policies\Microsoft\Windows\RemovableStorageDevices'
$removableDiskGuid = '{53f5630d-b6bf-11d0-94f2-00a0c91efb8b}'
$wpdGuid = '{6ac27878-a6fa-4155-ba85-f98f491d4f33}'
$guidKeys = @($removableDiskGuid, $wpdGuid)
$servicePaths = @{
    usbstor = 'HKLM:\SYSTEM\CurrentControlSet\Services\USBSTOR'
    uasp    = 'HKLM:\SYSTEM\CurrentControlSet\Services\UASPStor'
}

function Get-ServiceStart([string]$path) {
    if (-not (Test-Path -LiteralPath $path)) { return $null }
    $val = (Get-ItemProperty -LiteralPath $path -Name Start -ErrorAction SilentlyContinue).Start
    if ($null -eq $val) { return $null }
    return [int]$val
}

function Set-ServiceStart([string]$path, [int]$value) {
    if (-not (Test-Path -LiteralPath $path)) { return }
    Set-ItemProperty -LiteralPath $path -Name Start -Type DWord -Value $value
}

function Get-SavedSnapshot {
    $raw = (Get-ItemProperty -LiteralPath $stateKey -Name UsbBlockSnapshot -ErrorAction SilentlyContinue).UsbBlockSnapshot
    if (-not $raw) { return $null }
    try { return ($raw | ConvertFrom-Json) } catch { return $null }
}

function Save-Snapshot($snapshot) {
    New-Item -Path $stateKey -Force | Out-Null
    New-ItemProperty -LiteralPath $stateKey -Name UsbBlockSnapshot -PropertyType String -Force `
        -Value ($snapshot | ConvertTo-Json -Depth 4 -Compress) | Out-Null
}

function Remove-Snapshot {
    Remove-ItemProperty -LiteralPath $stateKey -Name UsbBlockSnapshot -ErrorAction SilentlyContinue
}

function Test-PolicyBlocked {
    foreach ($guid in $guidKeys) {
        $keyPath = Join-Path $policyRoot $guid
        $val = (Get-ItemProperty -LiteralPath $keyPath -Name Deny_All -ErrorAction SilentlyContinue).Deny_All
        if ([int]$val -ne 1) { return $false }
    }
    return $true
}

function Test-AnyPolicyPresent {
    foreach ($guid in $guidKeys) {
        $keyPath = Join-Path $policyRoot $guid
        if (Test-Path -LiteralPath $keyPath) {
            $val = (Get-ItemProperty -LiteralPath $keyPath -Name Deny_All -ErrorAction SilentlyContinue).Deny_All
            if ($null -ne $val) { return $true }
        }
    }
    return $false
}

function Get-SystemDiskInstanceIds {
    $ids = New-Object System.Collections.Generic.HashSet[string]([System.StringComparer]::OrdinalIgnoreCase)
    try {
        $sysDisks = @(Get-Disk -ErrorAction SilentlyContinue | Where-Object { $_.IsSystem -or $_.IsBoot -or $_.BusType -ne 'USB' })
        foreach ($d in $sysDisks) {
            if ($d.Path) { [void]$ids.Add([string]$d.Path) }
        }
    } catch {}
    return $ids
}

function Get-TargetUsbStorageDevices([string[]]$statuses) {
    $devices = @()
    try {
        # USB mass storage disk drives (USBSTOR\*) and WPD (phone MTP/PTP) only.
        # Never matches HIDClass, Keyboard, Mouse, MEDIA, AudioEndpoint, Camera, or SATA/NVMe disks.
        $usbDisks = @(Get-PnpDevice -Class DiskDrive -ErrorAction SilentlyContinue |
            Where-Object { $_.InstanceId -like 'USBSTOR\*' -and $_.Status -in $statuses })
        $wpdDevices = @(Get-PnpDevice -Class WPD -ErrorAction SilentlyContinue |
            Where-Object { $_.Status -in $statuses })
        $devices = @($usbDisks + $wpdDevices)
    } catch {}
    return @($devices | Where-Object { $_ -and $_.InstanceId } | Sort-Object -Property InstanceId -Unique)
}

function Get-Verification {
    $usbstorStart = Get-ServiceStart $servicePaths.usbstor
    if ($null -ne $usbstorStart -and $usbstorStart -ne 4) {
        return [ordered]@{ ok = $false; detail = 'USBSTOR_NOT_DISABLED' }
    }
    $uaspStart = Get-ServiceStart $servicePaths.uasp
    if ($null -ne $uaspStart -and $uaspStart -ne 4) {
        return [ordered]@{ ok = $false; detail = 'UASP_NOT_DISABLED' }
    }
    if (-not (Test-PolicyBlocked)) {
        return [ordered]@{ ok = $false; detail = 'POLICY_MISSING' }
    }
    $activeTargets = @(Get-TargetUsbStorageDevices @('OK'))
    if ($activeTargets.Count -gt 0) {
        return [ordered]@{ ok = $false; detail = 'ACTIVE_USB_DEVICE_PRESENT' }
    }
    return [ordered]@{ ok = $true; detail = '' }
}

function Invoke-Apply {
    $existing = Get-SavedSnapshot
    $origUsbstor = 3
    $origUasp = 3
    $disabledIds = New-Object System.Collections.Generic.HashSet[string]([System.StringComparer]::OrdinalIgnoreCase)

    if ($existing) {
        if ($null -ne $existing.usbstorStart -and [int]$existing.usbstorStart -ne 4) { $origUsbstor = [int]$existing.usbstorStart }
        if ($null -ne $existing.uaspStart -and [int]$existing.uaspStart -ne 4) { $origUasp = [int]$existing.uaspStart }
        foreach ($id in @($existing.disabledInstanceIds)) {
            if ($id) { [void]$disabledIds.Add([string]$id) }
        }
    } else {
        $curUsbstor = Get-ServiceStart $servicePaths.usbstor
        if ($null -ne $curUsbstor -and $curUsbstor -ne 4) { $origUsbstor = $curUsbstor }
        $curUasp = Get-ServiceStart $servicePaths.uasp
        if ($null -ne $curUasp -and $curUasp -ne 4) { $origUasp = $curUasp }
    }

    # 1. Disable USBSTOR and UASPStor drivers for newly inserted USB drives
    Set-ServiceStart $servicePaths.usbstor 4
    Set-ServiceStart $servicePaths.uasp 4

    # 2. Apply Windows RemovableStorageDevices Deny_All policy for Removable Disks & WPD
    foreach ($guid in $guidKeys) {
        $keyPath = Join-Path $policyRoot $guid
        New-Item -Path $keyPath -Force | Out-Null
        New-ItemProperty -LiteralPath $keyPath -Name Deny_All -PropertyType DWord -Value 1 -Force | Out-Null
    }

    # 3. Immediately disable already-connected USB storage disks & WPD devices
    $activeTargets = @(Get-TargetUsbStorageDevices @('OK'))
    foreach ($dev in $activeTargets) {
        [void]$disabledIds.Add([string]$dev.InstanceId)
        try {
            Disable-PnpDevice -InstanceId $dev.InstanceId -Confirm:$false -ErrorAction SilentlyContinue | Out-Null
        } catch {}
    }

    # Save idempotent snapshot (original Start values are never overwritten with 4)
    Save-Snapshot ([ordered]@{
        createdAt           = $(if ($existing -and $existing.createdAt) { [string]$existing.createdAt } else { (Get-Date).ToString('o') })
        usbstorStart        = $origUsbstor
        uaspStart           = $origUasp
        disabledInstanceIds = @($disabledIds)
    })

    $verification = Get-Verification
    if (-not $verification.ok) {
        return [ordered]@{ state = 'FAILED'; detail = $verification.detail }
    }
    return [ordered]@{ state = 'ACTIVE'; detail = '' }
}

function Invoke-Release {
    $existing = Get-SavedSnapshot
    $restoreUsbstor = 3
    $restoreUasp = 3
    $toEnable = New-Object System.Collections.Generic.HashSet[string]([System.StringComparer]::OrdinalIgnoreCase)

    if ($existing) {
        if ($null -ne $existing.usbstorStart -and [int]$existing.usbstorStart -ne 4) { $restoreUsbstor = [int]$existing.usbstorStart }
        if ($null -ne $existing.uaspStart -and [int]$existing.uaspStart -ne 4) { $restoreUasp = [int]$existing.uaspStart }
        foreach ($id in @($existing.disabledInstanceIds)) {
            if ($id) { [void]$toEnable.Add([string]$id) }
        }
    }

    # 1. Remove policy keys
    foreach ($guid in $guidKeys) {
        $keyPath = Join-Path $policyRoot $guid
        Remove-Item -LiteralPath $keyPath -Recurse -Force -ErrorAction SilentlyContinue
    }

    # 2. Restore USBSTOR and UASPStor driver Start values
    Set-ServiceStart $servicePaths.usbstor $restoreUsbstor
    Set-ServiceStart $servicePaths.uasp $restoreUasp

    # 3. Re-enable all snapshot-tracked AND currently disabled USBSTOR/WPD devices
    $disabledNow = @(Get-TargetUsbStorageDevices @('Error'))
    foreach ($dev in $disabledNow) {
        [void]$toEnable.Add([string]$dev.InstanceId)
    }
    foreach ($id in $toEnable) {
        try {
            Enable-PnpDevice -InstanceId $id -Confirm:$false -ErrorAction SilentlyContinue | Out-Null
        } catch {}
    }

    # 4. Remove snapshot
    Remove-Snapshot

    if (Test-AnyPolicyPresent) {
        return [ordered]@{ state = 'FAILED'; detail = 'POLICY_REMOVE_FAILED' }
    }
    return [ordered]@{ state = 'OFF'; detail = '' }
}

$result = switch ($Action) {
    'Status' {
        $snapshot = Get-SavedSnapshot
        $usbstorStart = Get-ServiceStart $servicePaths.usbstor
        $uaspStart = Get-ServiceStart $servicePaths.uasp
        $serviceBlocked = ($usbstorStart -eq 4) -or ($uaspStart -eq 4)
        $policyPresent = Test-AnyPolicyPresent
        $disabledDevices = @(Get-TargetUsbStorageDevices @('Error')).Count
        [ordered]@{
            snapshot        = ($null -ne $snapshot)
            policyPresent   = $policyPresent
            serviceBlocked  = $serviceBlocked
            disabledDevices = $disabledDevices
            verification    = Get-Verification
        }
    }
    'Apply'   { Invoke-Apply }
    'Release' { Invoke-Release }
    default   { throw "Unknown action: $Action" }
}
$result | ConvertTo-Json -Depth 6 -Compress
