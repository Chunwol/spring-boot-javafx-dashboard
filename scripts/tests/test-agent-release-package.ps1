#Requires -Version 7.0
$ErrorActionPreference = 'Stop'
$repo = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
$tempRoot = Join-Path $env:TEMP ('PCAgent-release-test-' + [guid]::NewGuid())
$tempScripts = Join-Path $tempRoot 'scripts'
$tempAgent = Join-Path $tempRoot 'agent\build\libs'
$base = Join-Path $tempRoot 'dist\manual-install\PCAgent-1.1.70-manual'
try {
    New-Item -ItemType Directory -Path $tempScripts,$tempAgent,(Join-Path $base 'jre'),(Join-Path $base 'vnc') -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path (Split-Path $PSScriptRoot -Parent) 'build-agent-release.ps1') -Destination $tempScripts
    foreach ($name in @('agent-watchdog.ps1','install-helper.ps1','agent-bundle-updater.ps1','ai-lock-ui.ps1','manual-install-cleanup.ps1','install.bat','uninstall.bat','remove-ai-hosts-blocklist.ps1','manual-install-readme.txt')) {
        Copy-Item -LiteralPath (Join-Path (Split-Path $PSScriptRoot -Parent) $name) -Destination $tempScripts
    }
    [IO.File]::WriteAllText((Join-Path $tempAgent 'agent.jar'), 'fake agent')
    [IO.File]::WriteAllText((Join-Path $base 'jre\java.exe'), 'fake jre')
    [IO.File]::WriteAllText((Join-Path $base 'vnc\winvnc.exe'), 'fake vnc')
    $manifest = [ordered]@{ components = [ordered]@{ jre = '25'; vnc = '1.4' } }
    $manifest | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $base 'bundle-manifest.json')

    & (Join-Path $tempScripts 'build-agent-release.ps1') -Version '1.1.71' -BaseManualDir $base
    $manual = Join-Path $tempRoot 'dist\manual-install\PCAgent-1.1.71-manual'
    $bundle = Join-Path $tempRoot 'dist\update-bundle\PCAgent-1.1.71-update-bundle'
    foreach ($path in @((Join-Path $manual 'ai-lock-ui.ps1'),(Join-Path $bundle 'ai-lock-ui.ps1'),(Join-Path $manual 'remove-ai-hosts-blocklist.ps1'),(Join-Path $bundle 'remove-ai-hosts-blocklist.ps1'))) {
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { throw "Release output missing: $path" }
    }
    foreach ($dir in @($manual,$bundle)) {
        $releaseManifest = Get-Content -LiteralPath (Join-Path $dir 'bundle-manifest.json') -Raw | ConvertFrom-Json
        foreach ($relative in @('ai-lock-ui.ps1','remove-ai-hosts-blocklist.ps1')) {
            if (-not (@($releaseManifest.files.path) -contains $relative)) { throw "Manifest omits $relative in $dir" }
        }
    }
    Write-Host 'PASS: official builder includes the AI lock UI in both packages and manifest hashes.'
} finally {
    Remove-Item -LiteralPath $tempRoot -Recurse -Force -ErrorAction SilentlyContinue
}
