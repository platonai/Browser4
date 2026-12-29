#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# - Use $IsWindows / $IsLinux / $IsMacOS for platform detection.
# - Use "($IsWindows -or $env:OS -eq 'Windows_NT')" for PS 5.1 compat.
# ═══════════════════════════════════════════════════════════════════
# TEMPORARY HOME: kept in bin/tests/moli while open issues and external
# references point at these paths; migration to a generic multi-engine
# harness directory is planned - do not delete or move these scripts yet.
<#
.SYNOPSIS
    Run the same test stages once per browser channel (N arms) and collect the
    Surefire reports for a side-by-side comparison.

.DESCRIPTION
    Implements the execution half of
    docs-dev/copilot/moli/moli-vs-chrome-comparison-test-plan-2026-12-11.md,
    generalized from two channels to N arms:

      stage (from channel-comparison-stages.psd1)
        -> for each arm (baseline first, then the rest)
          -> for each round (1..Repeat)
            -> mvn -pl <module> -am test -Dtest=<classes> -Dbrowser.channel=<arm>
            -> copy target/surefire-reports/TEST-*.xml under <Out>/runs/...

    The arms never share a JVM: browser.channel is a system property read by the
    Spring test server, so each arm needs its own Maven fork. That is why this is
    a multi-run harness rather than a parameterized test.

    Per-arm plumbing (binary probe, install hint, extra -D properties such as
    moli's -Dmoli.block-private-networks=false, declared capabilities) lives in
    engines.psd1 next to this script. An arm without an entry still runs as a
    generic Chromium channel: no probe, no extra properties, no capabilities.

    An arm whose binary is missing is skipped and recorded in the metadata, so a
    three-arm run still produces a report on a machine that only has two engines.
    Pass -StrictArms to fail instead of skipping.

    Repeat exists for the performance batch: each round is an independent Maven
    fork, and the summarizer reports both the per-round result and the median
    per-test time. Use Repeat = 1 for pure correctness runs.

    The baseline must stay green. A failing baseline makes every other arm's
    difference ambiguous (product bug vs. broken environment), so this script
    stops when the baseline stage fails. Non-baseline failures are recorded and
    reported instead of aborting - they are the data the comparison exists for.

.PARAMETER Baseline
    Channel used as the control. Default: chrome (explicit -Dbrowser.channel=chrome).
    It must be one of the arms and always runs first.

.PARAMETER Candidate
    Single channel under test (two-arm shorthand). Ignored when -Arms is given.
    Default: moli.

.PARAMETER Arms
    Channels to run, baseline included, e.g. 'chrome,moli,lightpanda'. Arms with
    no binary on this machine are skipped unless -StrictArms is set.

.PARAMETER StrictArms
    Fail when an arm's binary is missing instead of skipping that arm.

.PARAMETER MockPort
    Port passed to the test JVM as -Dmock.server.port. Default: 0 (not passed, the
    tests keep their own default). A WSL-backed arm needs it: the relay forwards
    this port into WSL so the engine reaches the same MockSite as the baseline.

.PARAMETER FixturePort
    Port pinned for the per-test fixture server (-Dbrowser4.test.fixture.port).
    Default: 0 (not passed). Set together with -MockPort when an arm runs inside
    WSL: WSL cannot reach Windows' 127.0.0.1, so both arms are pointed at the
    Windows host gateway instead.

.NOTES
    An engine descriptor with WslFixture = $true (lightpanda on Windows) makes the
    script start the WSL relay and pin the fixture host before any arm runs. That
    state is shared by every arm so the comparison still loads identical URLs.

.PARAMETER Stage
    One or more stage names from channel-comparison-stages.psd1. Default: core.

.PARAMETER Repeat
    Number of independent Maven forks per stage per channel. Default: 1.

.PARAMETER CriticalMemoryThresholdMiB
    Value for -Dcritical.memory.threshold.MiB. The reactor plus a serial engine
    can push the test JVM heap over the default gate, which then refuses new
    drivers and fails a page visit with 1601 before the browser is tested.
    Default: 600 (the value used by the moli supplementary plan). Use 0 to keep
    the product default.

.PARAMETER KeepStaleChrome
    Skip stopping leftover Browser4 automation Chrome processes. They lock the
    default profile and contribute to the heap pressure above, so cleaning them
    is the default on Windows.

.PARAMETER ExcludedGroups
    Value for -Dsurefire.excludedGroups. Default: ManualOnly,RequiresAI.
    Unlike the root pom default this deliberately keeps E2ETest enabled (the
    comparison needs a real browser) while dropping ManualOnly and RequiresAI
    (a model or an external CLI in the loop cannot be attributed to an engine
    difference). Pass '' to use the root pom default.

.PARAMETER Out
    Output directory. Default: target/comparison/<yyyyMMdd-HHmmss>, or
    target/comparison/<RunId> when -RunId is given.

.PARAMETER RunId
    Stable name for this run, used as the output directory name when -Out is not
    given (the historical lightpanda harness spelling).

.PARAMETER DryRun
    Print the Maven commands and stage plan without running them.

.EXAMPLE
    ./run-channel-comparison.ps1 -Stage smoke -DryRun

.EXAMPLE
    ./run-channel-comparison.ps1 -Stage core -Repeat 1

.EXAMPLE
    ./run-channel-comparison.ps1 -Stage core,interaction -Repeat 5

.EXAMPLE
    ./run-channel-comparison.ps1 -Arms chrome,moli,lightpanda -Stage smoke,core
#>
[CmdletBinding()]
param(
    [string] $Baseline = 'chrome',
    [string] $Candidate = 'moli',
    [string[]] $Arms = @(),
    [switch] $StrictArms,
    [Alias('Stages')]
    [string[]] $Stage = @('core'),
    [int] $Repeat = 1,
    [int] $MockPort = 0,
    [int] $FixturePort = 0,
    [int] $CriticalMemoryThresholdMiB = 600,
    [string] $Out = '',
    [string] $RunId = '',
    [string] $ExcludedGroups = 'ManualOnly,RequiresAI',
    [switch] $KeepStaleChrome,
    [switch] $DryRun
)

$ErrorActionPreference = 'Stop'
$RepoRoot = git rev-parse --show-toplevel
Push-Location $RepoRoot

function Write-StageBanner([string] $Text) {
    Write-Host ''
    Write-Host ('=' * 78)
    Write-Host $Text
    Write-Host ('=' * 78)
}

# Shared engine/arm helpers (engine descriptors, binary probe, WSL relay).
. (Join-Path $PSScriptRoot 'engine-harness.ps1')

function Clear-StaleAutomationChrome {
    if (-not ($IsWindows -or $env:OS -eq 'Windows_NT')) { return }
    $stale = @(Get-CimInstance Win32_Process -Filter "Name='chrome.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -match '\.browser4|PULSAR' })
    if ($stale.Count -eq 0) { return }
    Write-Host "Stopping $($stale.Count) leftover Browser4 automation Chrome process(es); they lock the default profile and starve the test JVM of memory."
    foreach ($process in $stale) {
        Stop-Process -Id $process.ProcessId -Force -ErrorAction SilentlyContinue
    }
    Start-Sleep -Seconds 2
}

function Clear-SurefireReports([string] $ModuleDir) {
    $reports = Join-Path (Join-Path $RepoRoot $ModuleDir) 'target/surefire-reports'
    if (Test-Path $reports) {
        Remove-Item -Path $reports -Recurse -Force -ErrorAction SilentlyContinue
    }
}

function Copy-SurefireReports([string] $ModuleDir, [string] $Destination) {
    $reports = Join-Path (Join-Path $RepoRoot $ModuleDir) 'target/surefire-reports'
    if (-not (Test-Path $reports)) {
        return [pscustomobject]@{ Count = 0; Failed = 0 }
    }
    if (Test-Path $Destination) {
        Remove-Item -Path $Destination -Recurse -Force -ErrorAction SilentlyContinue
    }
    New-Item -ItemType Directory -Force -Path $Destination | Out-Null

    $files = @(Get-ChildItem -Path $reports -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue)
    $failed = 0
    foreach ($file in $files) {
        Copy-Item $file.FullName -Destination $Destination -Force
        try {
            $doc = New-Object System.Xml.XmlDocument
            $doc.Load($file.FullName)
            # Count nodes rather than the root attributes: this works for both a
            # <testsuite> and a <testsuites> root and cannot silently read '' as 0.
            $failed += $doc.SelectNodes('//failure').Count + $doc.SelectNodes('//error').Count
        } catch {
            Write-Warning "Unreadable Surefire report: $($file.FullName)"
        }
    }
    return [pscustomobject]@{ Count = $files.Count; Failed = $failed }
}

try {
    $mvnCmd = if ($IsWindows -or $env:OS -eq 'Windows_NT') {
        (Join-Path $RepoRoot 'mvnw.cmd')
    } else {
        (Join-Path $RepoRoot 'mvnw')
    }

    $cataloguePath = Join-Path $PSScriptRoot 'channel-comparison-stages.psd1'
    if (-not (Test-Path $cataloguePath)) {
        throw "Stage catalogue not found: $cataloguePath"
    }
    $catalogue = Import-PowerShellDataFile -Path $cataloguePath

    # `pwsh -File script.ps1 -Stage core,interaction` binds the whole "core,interaction"
    # text as one value under -File, so split on commas as well as accepting an array.
    $Stage = @($Stage | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })

    $unknown = @($Stage | Where-Object { -not $catalogue.ContainsKey($_) })
    if ($unknown.Count -gt 0) {
        throw "Unknown stage(s): $($unknown -join ', '). Known stages: $($catalogue.Keys -join ', ')"
    }
    if ($Repeat -lt 1) {
        throw "-Repeat must be >= 1 (got $Repeat)"
    }

    # ---- arms -------------------------------------------------------------
    # `pwsh -File ... -Arms chrome,moli` binds the whole text as one value, so split
    # on commas here exactly like -Stage above.
    $Arms = @($Arms | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    if ($Arms.Count -eq 0) {
        $Arms = @($Baseline, $Candidate)
    }
    $Arms = @($Arms | Select-Object -Unique)
    if (-not ($Arms -contains $Baseline)) {
        throw "-Baseline '$Baseline' must be one of the arms ($($Arms -join ', ' ))."
    }
    $armOrder = @($Baseline) + @($Arms | Where-Object { $_ -ne $Baseline })

    $enginesPath = Join-Path $PSScriptRoot 'engines.psd1'
    if (-not (Test-Path $enginesPath)) {
        Write-Warning "Engine descriptors not found next to this script: $enginesPath. Every arm runs as a generic Chromium channel."
    }
    $engines = if (Test-Path $enginesPath) { Import-PowerShellDataFile -Path $enginesPath } else { @{} }
    $armResolution = Resolve-ComparisonArms -Engines $engines -ArmOrder $armOrder -Baseline $Baseline -StrictArms:$StrictArms -DryRun:$DryRun
    $armInfo = $armResolution.ArmInfo
    $runnableArms = @($armResolution.Runnable)
    $channels = @($runnableArms)

    # ---- WSL-backed arms --------------------------------------------------
    # lightpanda on Windows is a WSL shim, so its localhost is WSL's loopback. The
    # per-test fixture server is pinned to a fixed port bound to the Windows host
    # gateway that WSL can reach; relay and host are shared by every arm, otherwise
    # the arms would load different URLs.
    $fixtureHost = ''
    $wslArms = @($runnableArms | Where-Object { $armInfo[$_].wslFixture })
    if ($wslArms.Count -gt 0) {
        if ($IsWindows -or $env:OS -eq 'Windows_NT') {
            if ($MockPort -le 0) { $MockPort = 18080 }
            if ($FixturePort -le 0) { $FixturePort = 18081 }
            if (-not $DryRun) {
                [void](Ensure-WslRelay -Port @($MockPort, $FixturePort))
                $fixtureHost = Get-WslHostGateway
                if (-not $fixtureHost) {
                    throw 'Could not resolve the WSL host gateway; the fixture server cannot be reached from the WSL-backed arm.'
                }
                Write-Host ("WSL fixture: mock.server.port={0} fixture={1}:{2} arm(s)={3}" -f $MockPort, $fixtureHost, $FixturePort, ($wslArms -join ', '))
            }
        } else {
            Write-Warning "Arm(s) $($wslArms -join ', ') declare WslFixture, but this host is not Windows; the relay is skipped."
        }
    }

    if ([string]::IsNullOrWhiteSpace($Out)) {
        $name = if ([string]::IsNullOrWhiteSpace($RunId)) { Get-Date -Format 'yyyyMMdd-HHmmss' } else { $RunId }
        $Out = Join-Path $RepoRoot ('target/comparison/' + $name)
    } elseif (-not [System.IO.Path]::IsPathRooted($Out)) {
        $Out = Join-Path $RepoRoot $Out
    }
    $Out = [System.IO.Path]::GetFullPath($Out)
    New-Item -ItemType Directory -Force -Path $Out | Out-Null

    $startedAt = Get-Date
    $runs = New-Object System.Collections.Generic.List[object]

    Write-Host "Comparison run: $Out"
    Write-Host "Baseline: $Baseline  Arms: $($armOrder -join ', ')  Repeats: $Repeat"
    Write-Host "Stages: $($Stage -join ', ')"
    foreach ($channel in $armOrder) {
        $info = $armInfo[$channel]
        $state = if ($info.skipped) { 'SKIP' } else { 'run ' }
        $binary = if ($info.binaryCommand) { $info.binaryCommand } else { 'launcher' }
        Write-Host ("  {0,-12} {1} kind={2,-10} binary={3,-10} caps={4}" -f $info.id, $state, $info.kind, $binary, (Format-Capabilities $info.capabilities))
        if ($info.note) { Write-Host ("  {0,-12}      note: {1}" -f '', $info.note) }
    }

    if (-not $DryRun -and -not $KeepStaleChrome) {
        Clear-StaleAutomationChrome
    }

    foreach ($channel in $channels) {
        foreach ($stageName in $Stage) {
            $stageDef = $catalogue[$stageName]
            for ($round = 1; $round -le $Repeat; $round++) {
                foreach ($suite in $stageDef.Suites) {
                    $mvnArgs = @(
                        '-B'
                        '-pl', $suite.Module
                        '-am'
                        'test'
                        "-Dtest=$($suite.Tests -join ',')"
                        '-Dsurefire.failIfNoSpecifiedTests=false'
                        '-Djacoco.check.skip=true'
                        "-Dbrowser.channel=$channel"
                    )
                    if (-not [string]::IsNullOrWhiteSpace($ExcludedGroups)) {
                        $mvnArgs += "-Dsurefire.excludedGroups=$ExcludedGroups"
                    }
                    if ($suite.RestTests) {
                        $mvnArgs += '-DrunRestTests=true'
                    }
                    # A serial engine plus a 15-module reactor leaves the test JVM under
                    # heap pressure; the default critical-memory gate then refuses new
                    # drivers and a page visit fails with 1601 instead of testing the
                    # browser. 600 MiB is the value used by the moli supplementary plan.
                    if ($CriticalMemoryThresholdMiB -gt 0) {
                        $mvnArgs += "-Dcritical.memory.threshold.MiB=$CriticalMemoryThresholdMiB"
                    }
                    # A WSL-backed arm reaches MockSite and the per-test fixture server
                    # through the relay, so both arms must be pointed at the same host.
                    if ($MockPort -gt 0) {
                        $mvnArgs += "-Dmock.server.port=$MockPort"
                    }
                    if ($FixturePort -gt 0 -and $fixtureHost) {
                        $mvnArgs += "-Dbrowser4.test.fixture.port=$FixturePort"
                        $mvnArgs += "-Dbrowser4.test.fixture.host=$fixtureHost"
                    }
                    # Channel plumbing declared in engines.psd1 (e.g. moli's private-network
                    # block applies to the test JVM, not to the CLI in this shell).
                    foreach ($prop in $armInfo[$channel].mvnProps) {
                        $mvnArgs += $prop
                    }

                    Write-StageBanner "[$channel] stage=$stageName round=$round/$Repeat module=$($suite.Module)"
                    Write-Host ($mvnCmd + ' ' + ($mvnArgs -join ' '))

                    $moduleSlug = $suite.Module -replace '[\\/]', '__'
                    $reportDir = Join-Path $Out ("runs/{0}/{1}/round-{2:D2}/{3}" -f $channel, $stageName, $round, $moduleSlug)

                    if ($DryRun) {
                        $runs.Add([ordered]@{
                                channel         = $channel
                                stage           = $stageName
                                round           = $round
                                module          = $suite.Module
                                tests           = @($suite.Tests)
                                exitCode        = $null
                                durationSeconds = $null
                                reportDir       = $null
                                dryRun          = $true
                            })
                        continue
                    }

                    $runStarted = Get-Date
                    Clear-SurefireReports -ModuleDir $suite.Module
                    & $mvnCmd @mvnArgs
                    $exitCode = $LASTEXITCODE
                    $durationSeconds = [math]::Round(((Get-Date) - $runStarted).TotalSeconds, 1)
                    $reportStats = Copy-SurefireReports -ModuleDir $suite.Module -Destination $reportDir

                    $runs.Add([ordered]@{
                            channel         = $channel
                            stage           = $stageName
                            round           = $round
                            module          = $suite.Module
                            tests           = @($suite.Tests)
                            exitCode        = $exitCode
                            durationSeconds = $durationSeconds
                            reportCount     = $reportStats.Count
                            failedTests     = $reportStats.Failed
                            reportDir       = $reportDir
                            dryRun          = $false
                        })

                    # The wrapper's exit code cannot be trusted on its own: a killed
                    # Maven JVM has been observed to leave a zero behind while the
                    # Surefire forks keep running. The reports are the evidence.
                    $broken = ($reportStats.Count -eq 0) -or ($reportStats.Failed -gt 0)
                    if ($broken) {
                        $reason = if ($reportStats.Count -eq 0) {
                            'no Surefire reports were produced'
                        } else {
                            "$($reportStats.Failed) failing test(s)"
                        }
                        if ($channel -eq $Baseline) {
                            throw "Baseline ($channel) failed in stage '$stageName' ($reason, exit $exitCode). A failed baseline makes every candidate difference ambiguous; fix the baseline before comparing."
                        }
                        Write-Warning "Candidate ($channel) failed in stage '$stageName' ($reason, exit $exitCode). Failure recorded, comparison continues."
                    }
                }
            }
        }
    }

    if (-not $DryRun) {
        $meta = [ordered]@{
            runId     = Split-Path -Leaf $Out
            startedAt = $startedAt.ToString('o')
            finishedAt = (Get-Date).ToString('o')
            repoRoot  = $RepoRoot
            commit    = (git rev-parse HEAD)
            baseline  = $Baseline
            # Two-arm shorthand kept for readers of older reports; -Arms writes arms.
            candidate = if ($armOrder.Count -eq 2) { $armOrder[1] } else { $null }
            arms      = @($armOrder | ForEach-Object { $armInfo[$_] })
            repeat    = $Repeat
            mockPort    = $MockPort
            fixturePort = $FixturePort
            fixtureHost = $fixtureHost
            stages    = @($Stage)
            engine    = [ordered]@{
                # Per-arm engine versions and capabilities are in arms[]; this block is
                # the toolchain every arm shares.
                chrome = Get-ChromeFileVersion
                java   = Get-ToolVersion -Command 'java' -VersionArgs @('-version')
                os     = [System.Runtime.InteropServices.RuntimeInformation]::OSDescription
            }
            runs      = $runs.ToArray()
        }
        $metaPath = Join-Path $Out 'comparison-meta.json'
        $meta | ConvertTo-Json -Depth 10 | Set-Content -Path $metaPath -Encoding UTF8
        Write-Host "Wrote $metaPath"

        $summarizer = Join-Path $PSScriptRoot 'summarize-channel-comparison.ps1'
        if (Test-Path $summarizer) {
            & $summarizer -Out $Out
        } else {
            Write-Warning "Summarizer not found next to this script: $summarizer"
        }
    }

    Write-Host ''
    Write-Host "Comparison output: $Out"
} finally {
    Pop-Location
}
