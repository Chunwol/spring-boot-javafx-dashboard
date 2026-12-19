# PCAgent fault probe. The agent runs this as SYSTEM through -EncodedCommand and reads the last JSON line.
# It only reads event logs, disk and device state. Nothing on the PC is changed.
# Classroom PCs are restored on every boot, so only evidence written during the current boot is used:
# Windows records the previous blue screen at the start of the boot that follows it.
$ErrorActionPreference = 'SilentlyContinue'
$ProgressPreference = 'SilentlyContinue'

$findings = New-Object System.Collections.Generic.List[object]
function Add-Finding([string]$code, [string]$key, [string]$detail) {
    $findings.Add([ordered]@{ code = $code; key = $key; detail = $detail })
}
function Format-StopCode($value) {
    if ($null -eq $value) { return $null }
    $number = [UInt64]0
    if ($value -is [string]) {
        if ($value -match '0x[0-9a-fA-F]+') { return ('0x{0:X8}' -f [Convert]::ToUInt64($Matches[0].Substring(2), 16)) }
        if (-not [UInt64]::TryParse($value, [ref]$number)) { return $null }
    } else { $number = [UInt64]$value }
    if ($number -eq 0) { return $null }
    return ('0x{0:X8}' -f $number)
}

$boot = (Get-CimInstance Win32_OperatingSystem).LastBootUpTime
$bootKey = 'boot:' + ([DateTimeOffset]$boot).ToUnixTimeSeconds()
$since = $boot.AddMinutes(-5)

# Blue screen: bugcheck record, Kernel-Power 41 with a stop code, or a dump written in this boot.
$stopCode = $null
$evidence = $null
$bugchecks = Get-WinEvent -FilterHashtable @{ LogName = 'System'; Id = 1001; StartTime = $since } |
    Where-Object { $_.ProviderName -in @('Microsoft-Windows-WER-SystemErrorReporting', 'BugCheck') }
foreach ($record in $bugchecks) {
    $evidence = 'bugcheck'
    $stopCode = Format-StopCode ($record.Properties | Select-Object -First 1 -ExpandProperty Value)
    if (-not $stopCode) { $stopCode = Format-StopCode $record.Message }
    if ($stopCode) { break }
}
foreach ($record in Get-WinEvent -FilterHashtable @{ LogName = 'System'; ProviderName = 'Microsoft-Windows-Kernel-Power'; Id = 41; StartTime = $since }) {
    $data = ([xml]$record.ToXml()).Event.EventData.Data | Where-Object { $_.Name -eq 'BugcheckCode' } | Select-Object -First 1
    $code = Format-StopCode ([string]$data.'#text')
    if ($code) {
        if (-not $evidence) { $evidence = 'kernel-power' }
        if (-not $stopCode) { $stopCode = $code }
    }
}
$dumps = @(@(Get-ChildItem -LiteralPath (Join-Path $env:SystemRoot 'Minidump') -Filter '*.dmp' -File) +
    @(Get-Item -LiteralPath (Join-Path $env:SystemRoot 'MEMORY.DMP')) |
    Where-Object { $_ -and $_.LastWriteTime -ge $since })
if (-not $evidence -and $dumps.Count -gt 0) { $evidence = 'dump' }
if ($evidence) {
    $detail = if ($stopCode) { "중지 코드 $stopCode" } else { '중지 코드 확인 불가' }
    Add-Finding 'BSOD' $bootKey ("$detail, 재시작 " + $boot.ToString('yyyy-MM-dd HH:mm'))
}

# WHEA fatal hardware error, also recorded at the start of the next boot.
$whea = Get-WinEvent -FilterHashtable @{ LogName = 'System'; ProviderName = 'Microsoft-Windows-WHEA-Logger'; Id = 18; StartTime = $since } |
    Select-Object -First 1
if ($whea) { Add-Finding 'HARDWARE_ERROR' $bootKey '치명적 하드웨어 오류 기록 (CPU·메모리·메인보드 점검 필요)' }

# Internal disk health. USB drives are skipped because students plug and unplug them.
foreach ($disk in Get-PhysicalDisk) {
    $health = switch ([string]$disk.HealthStatus) { '1' { 'Warning' } '2' { 'Unhealthy' } default { [string]$_ } }
    if ([string]$disk.BusType -in @('USB', '7') -or -not $health -or $health -in @('Healthy', 'Unknown', '0', '5')) { continue }
    $id = if ($disk.SerialNumber) { ([string]$disk.SerialNumber).Trim() } else { [string]$disk.DeviceId }
    Add-Finding 'DISK_HEALTH' ('disk:' + $id) ("$($disk.FriendlyName) 상태 $health")
}
foreach ($predict in Get-CimInstance -Namespace 'root\wmi' -ClassName MSStorageDriver_FailurePredictStatus) {
    if ($predict.PredictFailure) { Add-Finding 'DISK_HEALTH' ('smart:' + $predict.InstanceName) 'SMART 고장 예측' }
}

# Read/write errors on the system disk since this boot.
$systemDisk = (Get-Partition -DriveLetter ($env:SystemDrive.TrimEnd(':'))).DiskNumber
if ($null -ne $systemDisk) {
    $pattern = '\\Harddisk' + $systemDisk + '\\'
    $diskErrors = @(Get-WinEvent -FilterHashtable @{ LogName = 'System'; ProviderName = 'disk'; Id = 7, 51, 153; StartTime = $boot } |
        Where-Object { $_.Message -match $pattern -or (($_.Properties | ForEach-Object { [string]$_.Value }) -join ' ') -match $pattern })
    if ($diskErrors.Count -ge 3) { Add-Finding 'DISK_ERRORS' $bootKey ("시스템 디스크 오류 기록 $($diskErrors.Count)건 (부팅 후)") }
}

# Physical devices in an error state. Virtual and software devices are left out, and so are devices
# that were disabled on purpose (code 22), such as USB storage switched off during an exam.
$physical = '^(PCI|USB|HID|ACPI|HDAUDIO|SCSI|IDE|STORAGE|DISPLAY)\\'
$classes = @('Display', 'Net', 'Keyboard', 'Mouse', 'DiskDrive', 'Media', 'Monitor')
foreach ($device in Get-PnpDevice -PresentOnly) {
    if ($device.Status -ne 'Error' -or $device.ConfigManagerErrorCode -eq 22 -or $device.Class -notin $classes -or
        $device.InstanceId -notmatch $physical) { continue }
    Add-Finding 'DEVICE_ERROR' ('dev:' + $device.InstanceId) ("$($device.FriendlyName) ($($device.Class)) 오류 코드 $($device.ConfigManagerErrorCode)")
}

# Keyboard and mouse actually plugged in. Remote desktop and other virtual inputs do not count.
$inputPattern = '^(HID|ACPI|USB)\\'
if (-not (Get-PnpDevice -PresentOnly -Class Keyboard | Where-Object { $_.InstanceId -match $inputPattern })) {
    Add-Finding 'NO_KEYBOARD' '' '연결된 키보드가 없습니다'
}
if (-not (Get-PnpDevice -PresentOnly -Class Mouse | Where-Object { $_.InstanceId -match $inputPattern })) {
    Add-Finding 'NO_MOUSE' '' '연결된 마우스가 없습니다'
}

# ASCII-only output so the agent reads it the same way whatever the console code page is.
$json = [pscustomobject]@{ findings = @($findings) } | ConvertTo-Json -Depth 4 -Compress
$builder = New-Object System.Text.StringBuilder
foreach ($ch in $json.ToCharArray()) {
    if ([int]$ch -gt 127) { [void]$builder.AppendFormat('\u{0:x4}', [int]$ch) } else { [void]$builder.Append($ch) }
}
$builder.ToString()
