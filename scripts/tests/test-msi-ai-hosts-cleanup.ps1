#Requires -Version 5.1
$ErrorActionPreference = 'Stop'
$root = Split-Path (Split-Path $PSScriptRoot -Parent) -Parent
[xml]$wix = Get-Content -LiteralPath (Join-Path $root 'scripts\main.wxs') -Raw
$actions = @($wix.Wix.Product.CustomAction)
$cleanup = $actions | Where-Object Id -eq 'CA_RemoveAiHosts'
if (-not $cleanup) { throw 'MSI does not define CA_RemoveAiHosts.' }
if ($cleanup.Execute -ne 'deferred' -or $cleanup.Impersonate -ne 'no' -or $cleanup.Return -ne 'check') {
    throw 'MSI cleanup must run deferred as SYSTEM and fail if hosts cleanup fails.'
}
if ($cleanup.ExeCommand -notmatch 'remove-ai-hosts-blocklist\.ps1' -or $cleanup.ExeCommand -notmatch '-StopAgent') {
    throw 'MSI cleanup does not invoke the managed hosts cleanup helper and stop the agent.'
}
$sequence = @($wix.Wix.Product.InstallExecuteSequence.Custom)
$scheduled = $sequence | Where-Object Action -eq 'CA_RemoveAiHosts'
if (-not $scheduled -or $scheduled.Before -ne 'RemoveFiles' -or $scheduled.InnerText -notmatch 'REMOVE="ALL"') {
    throw 'MSI cleanup is not scheduled before file removal during full uninstall.'
}
$build = Get-Content -LiteralPath (Join-Path $root 'agent\build.gradle') -Raw
if ($build -notmatch 'from\("\$\{rootDir\}/scripts/remove-ai-hosts-blocklist\.ps1"\)') {
    throw 'MSI and agent build do not package the cleanup helper.'
}
Write-Host 'PASS: MSI includes and runs hosts cleanup as SYSTEM before removing application files.'
