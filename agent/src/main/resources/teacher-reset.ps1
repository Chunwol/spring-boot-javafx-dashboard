# 교수PC 로그온 초기화. 에이전트가 $LocalAppData, $Downloads, $Browsers를 앞에 붙여
# 로그온할 때 그 사용자 권한으로 실행되는 예약 작업(-EncodedCommand)에 넣는다.
# 사용자가 바꿀 수 있는 경로를 다루므로 관리자 권한으로 실행하지 않는다.
# 크롬·엣지 사용자 데이터는 지우고, 다운로드는 AppData 아래로 옮겨 7일 뒤 지운다.
$ErrorActionPreference = 'Continue'
$ProgressPreference = 'SilentlyContinue'
$failed = 0

# rd /s는 안에 있는 링크를 지우기만 하고 대상은 건드리지 않는다.
function Remove-Tree([string]$path) {
    & "$env:SystemRoot\System32\cmd.exe" /d /c rd /s /q "$path" 2>&1 | Out-Null
}

if ($Browsers) {
    Get-Process -Name $Browsers -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep -Seconds 2
}

foreach ($relative in 'Google\Chrome\User Data', 'Microsoft\Edge\User Data') {
    $target = Join-Path $LocalAppData $relative
    if (Test-Path -LiteralPath $target) {
        Remove-Tree $target
        if (Test-Path -LiteralPath $target) { $failed++ }
    }
}

$agentData = Join-Path $LocalAppData 'PCAgent'
$hold = Join-Path $agentData 'download-hold'
New-Item -ItemType Directory -Force -Path $hold | Out-Null
$limit = (Get-Date).AddDays(-7).ToString('yyyyMMdd')
Get-ChildItem -LiteralPath $hold -Directory -Force | Where-Object {
    $_.Name -match '^(\d{8})-\d{6}$' -and $Matches[1] -lt $limit
} | ForEach-Object { Remove-Tree $_.FullName }

$items = @(Get-ChildItem -LiteralPath $Downloads -Force -ErrorAction SilentlyContinue | Where-Object { $_.Name -ne 'desktop.ini' })
if ($items.Count -gt 0) {
    $batch = (New-Item -ItemType Directory -Force -Path (Join-Path $hold (Get-Date -Format 'yyyyMMdd-HHmmss'))).FullName
    foreach ($item in $items) {
        try { Move-Item -LiteralPath $item.FullName -Destination $batch -Force -ErrorAction Stop } catch { $failed++ }
    }
}

Add-Content -LiteralPath (Join-Path $agentData 'teacher-reset.log') -Encoding UTF8 `
    -Value ('{0} moved={1} failed={2}' -f (Get-Date -Format 's'), $items.Count, $failed)
