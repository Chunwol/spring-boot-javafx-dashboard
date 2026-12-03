#Requires -Version 5.1
[CmdletBinding()]
param([Parameter(Mandatory = $true)][string]$MsiPath)

$ErrorActionPreference = 'Stop'
$dark = 'C:\Program Files (x86)\WiX Toolset v3.14\bin\dark.exe'
if (-not (Test-Path -LiteralPath $dark -PathType Leaf)) { throw "WiX decompiler not found: $dark" }
$temp = Join-Path $env:TEMP ('PCAgent-MSI-verify-' + [guid]::NewGuid().ToString('N'))
$payload = Join-Path $temp 'payload'
$source = Join-Path $temp 'decompiled.wxs'
try {
    New-Item -ItemType Directory -Path $temp -Force | Out-Null
    & $dark -nologo -x $payload -o $source $MsiPath
    if ($LASTEXITCODE -ne 0) { throw 'WiX MSI decompilation failed.' }
    $wxs = Get-Content -LiteralPath $source -Raw
    if ($wxs -notmatch 'CA_RemoveAiHosts') { throw 'Compiled MSI does not contain the AI hosts cleanup action.' }
    $helperReferences = @([regex]::Matches($wxs, '(?i)remove-ai-hosts-blocklist\.ps1'))
    if ($helperReferences.Count -lt 2) { throw "Compiled MSI does not include a file row for the cleanup helper (references=$($helperReferences.Count))." }
    $helperPayload = Get-ChildItem -LiteralPath $payload -Recurse -File -ErrorAction SilentlyContinue |
        Where-Object Length -lt 100000 |
        Where-Object {
            try { [IO.File]::ReadAllText($_.FullName).Contains('# BEGIN PCAgent AI BLOCKLIST') } catch { $false }
        } | Select-Object -First 1
    if (-not $helperPayload) { throw 'Compiled MSI cabinet does not contain the hosts cleanup helper contents.' }
    Write-Host 'PASS: compiled MSI contains the deferred cleanup action and helper payload.'
} finally {
    Remove-Item -LiteralPath $temp -Recurse -Force -ErrorAction SilentlyContinue
}
