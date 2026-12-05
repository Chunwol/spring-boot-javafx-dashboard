# 교수PC 로그온 초기화. 에이전트가 $UsersRoot, $DataRoot, $Browsers, $HoldOwners를 앞에 붙여
# 로그온할 때 SYSTEM으로 실행되는 예약 작업(-EncodedCommand)에 넣는다.
# 크롬·엣지 사용자 데이터는 지우고, 다운로드는 관리자만 여는 폴더로 옮겨 7일 뒤 지운다.
# SYSTEM이 사용자 폴더를 지우므로 링크(junction)는 어느 단계에서도 따라가지 않는다.
$ErrorActionPreference = 'Continue'
$ProgressPreference = 'SilentlyContinue'
$failed = 0

function Test-PlainFolder([string]$path) {
    $current = Get-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
    if (-not $current -or -not $current.PSIsContainer) { return $false }
    while ($current -and $current.FullName.Length -gt $UsersRoot.Length) {
        if ($current.Attributes -band [IO.FileAttributes]::ReparsePoint) { return $false }
        $current = $current.Parent
    }
    $true
}

# rd /s는 안에 있는 링크를 지우기만 하고 대상은 건드리지 않는다.
function Remove-Tree([string]$path) {
    & "$env:SystemRoot\System32\cmd.exe" /d /c rd /s /q "$path" 2>&1 | Out-Null
}

if ($Browsers) {
    Get-Process -Name $Browsers -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep -Seconds 2
}

$users = @(Get-ChildItem -LiteralPath $UsersRoot -Directory -Force -ErrorAction SilentlyContinue | Where-Object {
    $_.Name -notin 'Public', 'Default', 'Default User', 'All Users' -and -not ($_.Attributes -band [IO.FileAttributes]::ReparsePoint)
})

foreach ($user in $users) {
    foreach ($relative in 'AppData\Local\Google\Chrome\User Data', 'AppData\Local\Microsoft\Edge\User Data') {
        $target = Join-Path $user.FullName $relative
        if (Test-PlainFolder $target) {
            Remove-Tree $target
            if (Test-Path -LiteralPath $target) { $failed++ }
        }
    }
}

$hold = Join-Path $DataRoot 'download-hold'
New-Item -ItemType Directory -Force -Path $hold | Out-Null
$holdItem = Get-Item -LiteralPath $hold -Force
if ($holdItem.Attributes -band [IO.FileAttributes]::ReparsePoint) {
    $failed++
} else {
    $grants = @($HoldOwners | ForEach-Object { "$($_):(OI)(CI)F" })
    & "$env:SystemRoot\System32\icacls.exe" $hold /inheritance:r /grant:r $grants | Out-Null
    $limit = (Get-Date).AddDays(-7).ToString('yyyyMMdd')
    Get-ChildItem -LiteralPath $hold -Directory -Force | Where-Object {
        $_.Name -match '^(\d{8})-\d{6}-' -and $Matches[1] -lt $limit
    } | ForEach-Object { Remove-Tree $_.FullName }

    foreach ($user in $users) {
        $downloads = Join-Path $user.FullName 'Downloads'
        if (-not (Test-PlainFolder $downloads)) { continue }
        $items = @(Get-ChildItem -LiteralPath $downloads -Force | Where-Object { $_.Name -ne 'desktop.ini' })
        if ($items.Count -eq 0) { continue }
        $name = '{0}-{1}' -f (Get-Date -Format 'yyyyMMdd-HHmmss'), ($user.Name -replace '[^\w-]', '_')
        $batch = (New-Item -ItemType Directory -Force -Path (Join-Path $hold $name)).FullName
        foreach ($item in $items) {
            try { Move-Item -LiteralPath $item.FullName -Destination $batch -Force -ErrorAction Stop } catch { $failed++ }
        }
    }
}

Add-Content -LiteralPath (Join-Path $DataRoot 'teacher-reset.log') -Encoding UTF8 `
    -Value ('{0} users={1} failed={2}' -f (Get-Date -Format 's'), $users.Count, $failed)
