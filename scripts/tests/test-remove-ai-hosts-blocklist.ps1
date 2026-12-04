#Requires -Version 5.1
$ErrorActionPreference = 'Stop'
$helper = Join-Path (Split-Path $PSScriptRoot -Parent) 'remove-ai-hosts-blocklist.ps1'
$fixture = Join-Path $env:TEMP ('PCAgent-hosts-test-' + [guid]::NewGuid() + '.txt')
try {
    $expected = "127.0.0.1 localhost`r`n192.0.2.4 intranet`r`n"
    [IO.File]::WriteAllText($fixture,
        "127.0.0.1 localhost`r`n# BEGIN PCAgent AI BLOCKLIST`r`n0.0.0.0 example.ai`r`n# END PCAgent AI BLOCKLIST`r`n192.0.2.4 intranet`r`n",
        [Text.UTF8Encoding]::new($false))
    & $helper -HostsPath $fixture
    if ([IO.File]::ReadAllText($fixture) -cne $expected) { throw 'Surrounding hosts content was not preserved.' }

    $empty = "keep`n# BEGIN PCAgent AI BLOCKLIST`n# END PCAgent AI BLOCKLIST`n"
    [IO.File]::WriteAllText($fixture, $empty, [Text.UTF8Encoding]::new($false))
    & $helper -HostsPath $fixture
    if ([IO.File]::ReadAllText($fixture) -cne $empty) { throw 'A section that blocks nothing must not be rewritten.' }

    $malformed = "keep`n# BEGIN PCAgent AI BLOCKLIST`nmissing end marker`n"
    [IO.File]::WriteAllText($fixture, $malformed, [Text.UTF8Encoding]::new($false))
    $rejected = $false
    try { & $helper -HostsPath $fixture } catch { $rejected = $true }
    if (-not $rejected) { throw 'Malformed marker was not rejected.' }
    if ([IO.File]::ReadAllText($fixture) -cne $malformed) { throw 'Malformed hosts file was modified.' }
    Write-Host 'PASS: managed section removed; unmanaged lines preserved; malformed markers rejected unchanged.'
} finally {
    Remove-Item -LiteralPath $fixture -Force -ErrorAction SilentlyContinue
}
