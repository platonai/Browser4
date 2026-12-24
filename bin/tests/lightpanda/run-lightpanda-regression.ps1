#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# - Use $IsWindows / $IsLinux / $IsMacOS for platform detection.
# - Use "($IsWindows -or $env:OS -eq 'Windows_NT')" for PS 5.1 compat.
# ═══════════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Run the lightpanda minimal regression set (the non-Chromium channel).

.DESCRIPTION
    Mirrors bin/tests/moli/run-moli-regression.ps1 for lightpanda:

      1. NonChromiumBrowserSmokeTest  (browser4-browser-moli module) — launch + close
         (the class hosts the smoke test and its `Lightpanda launch + close` case)
      2. CrawlXSqlE2ETest             (browser4-rest-tests) — crawl + X-SQL
      3. CommandXSqlTest              (browser4-rest-tests) — single-page X-SQL
      4. CrawlLinkDiscoveryTest       (browser4-rest-tests) — depth discovery

    The channel is passed as `-Dbrowser.channel=lightpanda`.

    Two environment details differ from moli and are handled here:
    - lightpanda is only reachable from the test JVM when its resolver jar is on the test
      classpath; browser4-rest-tests declares it as a test dependency for that reason.
    - On Windows the `lightpanda` binary is a WSL shim, so lightpanda's `localhost` is WSL's
      loopback. The REST tests run against a fixed MockSite port (default 18080) on the Windows
      host, and `Ensure-WslRelay` (lightpanda-cdp.ps1) starts a relay inside WSL so lightpanda
      can reach it. Start MockSite first:
          pwsh ./bin/test.ps1 mock-site -Dmock.site.port=18080

.PARAMETER Only
    Restrict the REST stage to the given Surefire class patterns, e.g.
    -Only CommandXSqlTest.

.PARAMETER MockPort
    MockSite port shared by the test JVM and lightpanda. Default: 18080.

.EXAMPLE
    ./run-lightpanda-regression.ps1

.EXAMPLE
    ./run-lightpanda-regression.ps1 -Only CommandXSqlTest
#>
[CmdletBinding()]
param(
    [string[]] $Only = @(),
    [int] $MockPort = 18080,
    [int] $FixturePort = 18081
)

$ErrorActionPreference = 'Stop'
$RepoRoot = git rev-parse --show-toplevel
Push-Location $RepoRoot
. (Join-Path $PSScriptRoot 'lightpanda-cdp.ps1')

try {
    $mvnCmd = if ($IsWindows -or $env:OS -eq 'Windows_NT') { '.\mvnw.cmd' } else { './mvnw' }

    $lightpanda = Get-Command lightpanda -ErrorAction SilentlyContinue
    if (-not $lightpanda) {
        throw "lightpanda binary not found on PATH. Install it or set 'lightpanda.path' before running this suite."
    }
    Write-Host "Using lightpanda: $($lightpanda.Source)"

    $FixtureHost = ''
    if ($IsWindows -or $env:OS -eq 'Windows_NT') {
        [void](Ensure-WslRelay -Port $MockPort)
        $FixtureHost = Get-WslHostGateway
    }

    $stale = Get-CimInstance Win32_Process -Filter "Name='chrome.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -match '\.browser4|PULSAR' }
    if ($stale) {
        Write-Warning "Found $($stale.Count) leftover Browser4 automation Chrome process(es). Stop them first."
    }

    $surefireArgs = @(
        '-Dsurefire.failIfNoSpecifiedTests=false',
        '-Dsurefire.excludedGroups=ManualOnly',
        '-Djacoco.check.skip=true'
    )
    $channelArgs = @(
        '-Dbrowser.channel=lightpanda',
        "-Dmock.server.port=$MockPort"
    )
    if ($FixturePort -gt 0 -and $FixtureHost) {
        $channelArgs += "-Dbrowser4.test.fixture.port=$FixturePort"
        $channelArgs += "-Dbrowser4.test.fixture.host=$FixtureHost"
    }

    # --- Stage 1: plugin smoke (launch + close) ----------------------------
    Write-Host '== Stage 1: NonChromiumBrowserSmokeTest =='
    & $mvnCmd -B -pl browser4-plugins/browser4-browser-moli -am test `
        '-Dtest=NonChromiumBrowserSmokeTest' @surefireArgs
    if ($LASTEXITCODE -ne 0) { throw "NonChromiumBrowserSmokeTest failed (exit $LASTEXITCODE)" }

    # --- Stage 2: REST regression on the lightpanda channel -----------------
    $restTests = @('CrawlXSqlE2ETest', 'CommandXSqlTest', 'CrawlLinkDiscoveryTest')
    if ($Only.Count -gt 0) { $restTests = $Only }

    Write-Host "== Stage 2: $($restTests -join ', ') =="
    & $mvnCmd -B -DrunRestTests=true -pl browser4-tests/browser4-rest-tests -am test `
        "-Dtest=$($restTests -join ',')" @surefireArgs @channelArgs
    if ($LASTEXITCODE -ne 0) { throw "lightpanda REST regression failed (exit $LASTEXITCODE)" }

    Write-Host 'lightpanda minimal regression passed.'
}
finally {
    Pop-Location
}
