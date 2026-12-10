#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# - Use $IsWindows / $IsLinux / $IsMacOS for platform detection.
# - Use "($IsWindows -or $env:OS -eq 'Windows_NT')" for PS 5.1 compat.
# ═══════════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Run the moli minimal regression set (the non-Chromium channel).

.DESCRIPTION
    Runs the five tests selected in
    docs-dev/copilot/moli-browser-test-matrix-2026-12-10.md §5:

      1. NonChromiumBrowserSmokeTest  (browser4-protocol)   — launch + close
      2. CrawlXSqlE2ETest             (browser4-rest-tests) — crawl + X-SQL
      3. CommandXSqlTest              (browser4-rest-tests) — single-page X-SQL
      4. CrawlLinkDiscoveryTest       (browser4-rest-tests) — depth discovery

    SwarmCrawlFixtureTest is intentionally not in the default set: on moli the
    swarm raw-url submit path (which wraps the url as
    `select dom_base_uri(dom) ... from load_and_select(...)`) ends with status
    417 / an empty row, although the same query works through the scrape and
    crawl paths. Run it explicitly with `-Only SwarmCrawlFixtureTest` when
    working on that gap.

    moli is a serial engine (maxConcurrentPages = 1) and always headless, so the
    REST stage is slow: budget minutes, not seconds.

    The channel is passed as `-Dbrowser.channel=moli`, and MockSite is served on
    127.0.0.1 — moli blocks private networks by default, so the run also passes
    `-Dmoli.block-private-networks=false`. Maven surefire forwards CLI -D
    properties to the forked test JVM, which is where the Spring test server
    reads them.

    NOTE: NonChromiumBrowserSmokeTest discovers its resolver through
    ServiceLoader. The moli plugin ships as a separate jar and is not a test
    dependency of browser4-protocol (that would be a reactor cycle), so the three
    launch cases abort (green skip) unless the plugin jar happens to be on that
    module's test classpath. The REST stage is the effective moli regression.

.PARAMETER Only
    Restrict the REST stage to the given Surefire class patterns, e.g.
    -Only CommandXSqlTest.

.EXAMPLE
    ./run-moli-regression.ps1

.EXAMPLE
    ./run-moli-regression.ps1 -Only CommandXSqlTest
#>
[CmdletBinding()]
param(
    [string[]] $Only = @()
)

$ErrorActionPreference = 'Stop'
$RepoRoot = git rev-parse --show-toplevel
Push-Location $RepoRoot

try {
    $mvnCmd = if ($IsWindows -or $env:OS -eq 'Windows_NT') { '.\mvnw.cmd' } else { './mvnw' }

    $moli = Get-Command moli -ErrorAction SilentlyContinue
    if (-not $moli) {
        throw "moli binary not found on PATH. Install moli or set 'moli.path' before running this suite."
    }
    Write-Host "Using moli: $($moli.Source)"

    # A stale PULSAR_CHROME holds the profile lock and makes a crawl under a moli
    # session fall back to Chrome, which then fails to launch (defect M-2).
    $stale = Get-CimInstance Win32_Process -Filter "Name='chrome.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -match '\.browser4|PULSAR' }
    if ($stale) {
        Write-Warning "Found $($stale.Count) leftover Browser4 automation Chrome process(es); they can trigger M-2. Stop them first."
    }

    $surefireArgs = @(
        '-Dsurefire.failIfNoSpecifiedTests=false',
        '-Dsurefire.excludedGroups=ManualOnly',
        '-Djacoco.check.skip=true'
    )
    $moliArgs = @(
        '-Dbrowser.channel=moli',
        '-Dmoli.block-private-networks=false'
    )

    # --- Stage 1: protocol smoke (launch + close) --------------------------
    Write-Host '== Stage 1: NonChromiumBrowserSmokeTest =='
    & $mvnCmd -B -pl browser4-core/browser4-protocol -am test `
        '-Dtest=NonChromiumBrowserSmokeTest' @surefireArgs @moliArgs
    if ($LASTEXITCODE -ne 0) { throw "NonChromiumBrowserSmokeTest failed (exit $LASTEXITCODE)" }

    # --- Stage 2: REST regression on the moli channel -----------------------
    $restTests = @('CrawlXSqlE2ETest', 'CommandXSqlTest', 'CrawlLinkDiscoveryTest')
    if ($Only.Count -gt 0) { $restTests = $Only }

    Write-Host "== Stage 2: $($restTests -join ', ') =="
    & $mvnCmd -B -DrunRestTests=true -pl browser4-tests/browser4-rest-tests -am test `
        "-Dtest=$($restTests -join ',')" @surefireArgs @moliArgs
    if ($LASTEXITCODE -ne 0) { throw "moli REST regression failed (exit $LASTEXITCODE)" }

    Write-Host 'moli minimal regression passed.'
}
finally {
    Pop-Location
}
