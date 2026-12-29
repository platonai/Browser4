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
    Fair multi-engine timing comparison: warmup, rotated arm order, repeated
    rounds, and single-page cases only.

.DESCRIPTION
    Implements docs-dev/copilot/moli/moli-vs-chrome-fair-test-plan-2026-12-12.md,
    generalized from two channels to N arms: the chrome baseline plus any engine
    that engines.psd1 describes (moli, lightpanda, obscura, or a generic
    Chromium channel).

    What makes it fair compared with the first-pass harness:

      1. Warmup rounds are discarded. The first run of a channel pays driver
         and page setup costs that never repeat.
      2. Round k starts at arm k mod N (Latin-square rotation) instead of running
         one channel to completion, so a machine slowdown, an antivirus scan or
         an OS-cache advantage lands on every arm equally.
      3. Only the `fair` stage runs: one page or one session per case. Multi-page
         crawl cases live in `throughput` because moli is clamped to one page
         while Chrome runs parallel tabs - comparing those under one number
         would measure the concurrency setting, not the engine.
      4. Timing comes from Surefire `testcase time`, which excludes Maven
         startup and compilation. Wall-clock per round is recorded separately.
      5. The environment is snapshotted (CPU, memory, power plan, leftover
         automation Chrome, backend on port 18182) before and after the run.

    Outputs, under <Out>:
      comparison-meta.json / comparison.json / comparison.md  (via summarize)
      fair-metrics.json / fair-metrics.md                     (median + P90 per case)
      fair-run.log.txt                                        (console transcript)

.PARAMETER Arms
    Channels to compare, baseline included, e.g. 'chrome,moli,lightpanda'. An arm
    whose binary is missing is skipped and recorded in the metadata unless
    -StrictArms is set. Per-arm plumbing (extra -D properties, process name, WSL
    fixture) comes from engines.psd1.

.PARAMETER Baseline
    Arm used as the control. Default: chrome. It must be one of the arms and runs
    first within every round.

.PARAMETER StrictArms
    Fail when an arm's binary is missing instead of skipping that arm.

.PARAMETER Rounds
    Measured rounds per channel. Default: 5.

.PARAMETER Warmup
    Warmup rounds per channel, discarded from statistics. Default: 1.

.PARAMETER Stage
    Stage name from channel-comparison-stages.psd1. Default: fair. Use
    `throughput` to measure multi-page crawl separately (report only).

.PARAMETER ExtraMavenArgs
    Extra arguments appended to every Maven invocation. Pass them as an array
    from a direct call, or comma-separated when using `pwsh -File`, e.g.
    -ExtraMavenArgs '-Dbrowser4.diagnosis=true,-Dbrowser4.diag.skipRpaWait=true'
    to run the L1b pure-engine layer described in
    docs-dev/copilot/moli/moli-vs-chrome-test-methodology-2026-12-19.md.

.PARAMETER KeepBackend
    Do not stop the Browser4 backend listening on 18182. By default it is
    stopped so its JVM and browser do not compete with the measured JVMs.

.PARAMETER KeepStaleChrome
    Do not stop leftover automation Chrome processes.

.PARAMETER MockPort
    MockSite port passed to the test JVM as -Dmock.server.port. Default: 0 (not
    passed). A WSL-backed arm needs it: the relay forwards this port into WSL so
    the engine reaches the same MockSite as the baseline.

.PARAMETER FixturePort
    Port pinned for the per-test fixture server (-Dbrowser4.test.fixture.port),
    bound to the Windows host gateway WSL can reach. Default: 0 (not passed).

.PARAMETER ModuleOnly
    Run only the test module (`-pl <module>` without `-am`), skipping the upstream
    reactor rebuild on every round. Use after installing the dependency chain once,
    e.g. `./mvnw.cmd -pl browser4-tests/browser4-rest-tests -am install -DskipTests
    -DrunRestTests=true`, so the per-round Maven overhead is the test module compile.

.PARAMETER DryRun
    Print the execution plan without running Maven.

.EXAMPLE
    pwsh bin/tests/moli/run-fair-comparison.ps1 -Rounds 5 -Warmup 1
#>
[CmdletBinding()]
param(
    [string] $Baseline = 'chrome',
    [string[]] $Arms = @(),
    [switch] $StrictArms,
    [int] $Rounds = 5,
    [int] $Warmup = 1,
    [string] $Stage = 'fair',
    [string] $Out = '',
    [int] $MockPort = 0,
    [int] $FixturePort = 0,
    [int] $CriticalMemoryThresholdMiB = 600,
    [string] $ExcludedGroups = 'ManualOnly,RequiresAI',
    [string[]] $ExtraMavenArgs = @(),
    [switch] $KeepBackend,
    [switch] $KeepStaleChrome,
    [switch] $DryRun,
    [switch] $ModuleOnly
)

$ErrorActionPreference = 'Stop'
$RepoRoot = git rev-parse --show-toplevel
Push-Location $RepoRoot
# Shared arm resolution: engine descriptors, binary probe, WSL relay.
. (Join-Path $PSScriptRoot 'engine-harness.ps1')

function Write-Banner([string] $Text) {
    Write-Host ''
    Write-Host ('=' * 78)
    Write-Host $Text
    Write-Host ('=' * 78)
}

function Get-StaleAutomationChrome {
    if (-not ($IsWindows -or $env:OS -eq 'Windows_NT')) { return @() }
    return @(Get-CimInstance Win32_Process -Filter "Name='chrome.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -match '\.browser4|PULSAR' })
}

function Clear-StaleAutomationChrome {
    $stale = @(Get-StaleAutomationChrome)
    if ($stale.Count -eq 0) { return }
    Write-Host "Stopping $($stale.Count) leftover Browser4 automation Chrome process(es)."
    foreach ($process in $stale) { Stop-Process -Id $process.ProcessId -Force -ErrorAction SilentlyContinue }
    Start-Sleep -Seconds 2
}

function Stop-BackendOnPort([int] $Port) {
    if (-not ($IsWindows -or $env:OS -eq 'Windows_NT')) { return $false }
    $listeners = @(Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue)
    if ($listeners.Count -eq 0) { return $false }
    foreach ($listener in $listeners) {
        Write-Host "Stopping Browser4 backend on port $Port (pid $($listener.OwningProcess))."
        Stop-Process -Id $listener.OwningProcess -Force -ErrorAction SilentlyContinue
    }
    Start-Sleep -Seconds 2
    return $true
}

function Get-EnvironmentSnapshot {
    $snapshot = [ordered]@{ takenAt = (Get-Date).ToString('o') }
    $snapshot.staleAutomationChrome = @(Get-StaleAutomationChrome).Count
    if ($IsWindows -or $env:OS -eq 'Windows_NT') {
        $os = Get-CimInstance Win32_OperatingSystem
        $cpu = Get-CimInstance Win32_Processor | Select-Object -First 1
        $snapshot.os = $os.Caption
        $snapshot.cpu = $cpu.Name
        $snapshot.logicalProcessors = $cpu.NumberOfLogicalProcessors
        $snapshot.totalMemoryMiB = [math]::Round($os.TotalVisibleMemorySize / 1024)
        $snapshot.freeMemoryMiB = [math]::Round($os.FreePhysicalMemory / 1024)
        $snapshot.powerPlan = ((powercfg /getactivescheme 2>$null | Out-String).Trim())
        $snapshot.backendPort18182 = [bool](Get-NetTCPConnection -LocalPort 18182 -State Listen -ErrorAction SilentlyContinue)
    } else {
        $snapshot.os = [System.Runtime.InteropServices.RuntimeInformation]::OSDescription
    }
    return $snapshot
}

function Clear-SurefireReports([string] $ModuleDir) {
    $reports = Join-Path (Join-Path $RepoRoot $ModuleDir) 'target/surefire-reports'
    if (Test-Path $reports) { Remove-Item -Path $reports -Recurse -Force -ErrorAction SilentlyContinue }
}

# Counts a Surefire report's testcases apart from the ones that never ran. A skipped case
# is not a pass: Surefire writes it without timing, so it must neither satisfy the baseline
# gate nor enter the timing series.
function Get-SurefireCounts([string] $Path) {
    $doc = New-Object System.Xml.XmlDocument
    $doc.Load($Path)
    $cases = @($doc.SelectNodes('//testcase'))
    $skipped = @($cases | Where-Object { $_.SelectSingleNode('skipped') }).Count
    $failed = $doc.SelectNodes('//failure').Count + $doc.SelectNodes('//error').Count
    return [pscustomobject]@{ Tests = $cases.Count; Skipped = $skipped; Failed = $failed }
}

function New-SurefireStats([int] $Count, [int] $Tests, [int] $Skipped, [int] $Failed) {
    return [pscustomobject]@{
        Count = $Count; Tests = $Tests; Skipped = $Skipped; Failed = $Failed
        # What actually produced a timing sample.
        Executed = $Tests - $Skipped
    }
}

function Copy-SurefireReports([string] $ModuleDir, [string] $Destination) {
    $reports = Join-Path (Join-Path $RepoRoot $ModuleDir) 'target/surefire-reports'
    if (-not (Test-Path $reports)) { return (New-SurefireStats 0 0 0 0) }
    if (Test-Path $Destination) { Remove-Item -Path $Destination -Recurse -Force -ErrorAction SilentlyContinue }
    New-Item -ItemType Directory -Force -Path $Destination | Out-Null
    $files = @(Get-ChildItem -Path $reports -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue)
    $tests = 0; $skipped = 0; $failed = 0
    foreach ($file in $files) {
        Copy-Item $file.FullName -Destination $Destination -Force
        try {
            $counts = Get-SurefireCounts -Path $file.FullName
            $tests += $counts.Tests
            $skipped += $counts.Skipped
            $failed += $counts.Failed
        } catch { Write-Warning "Unreadable Surefire report: $($file.FullName)" }
    }
    return (New-SurefireStats $files.Count $tests $skipped $failed)
}

function Get-Percentile([double[]] $Values, [double] $Percentile) {
    $sorted = @($Values | Where-Object { $null -ne $_ } | Sort-Object)
    if ($sorted.Count -eq 0) { return $null }
    if ($sorted.Count -eq 1) { return $sorted[0] }
    $index = [int][math]::Ceiling($Percentile / 100.0 * $sorted.Count) - 1
    if ($index -lt 0) { $index = 0 }
    if ($index -ge $sorted.Count) { $index = $sorted.Count - 1 }
    return [math]::Round($sorted[$index], 3)
}

function Get-Median([double[]] $Values) {
    $sorted = @($Values | Where-Object { $null -ne $_ } | Sort-Object)
    if ($sorted.Count -eq 0) { return $null }
    $mid = [int][math]::Floor($sorted.Count / 2)
    if ($sorted.Count % 2 -eq 1) { return [math]::Round($sorted[$mid], 3) }
    return [math]::Round((($sorted[$mid - 1] + $sorted[$mid]) / 2), 3)
}

function Get-CaseStats([double[]] $Values) {
    return [ordered]@{
        rounds = $Values.Count
        min    = Get-Percentile -Values $Values -Percentile 0
        median = Get-Median -Values $Values
        p90    = Get-Percentile -Values $Values -Percentile 90
        max    = Get-Percentile -Values $Values -Percentile 100
    }
}

try {
    # Below this many RSS samples a measured round's memory series is treated as incomplete:
    # the sampler ticks about every 2-3 s, so a full round yields ~100 samples.
    $minMemorySamples = 20
    $mvnCmd = if ($IsWindows -or $env:OS -eq 'Windows_NT') { Join-Path $RepoRoot 'mvnw.cmd' } else { Join-Path $RepoRoot 'mvnw' }
    $catalogue = Import-PowerShellDataFile -Path (Join-Path $PSScriptRoot 'channel-comparison-stages.psd1')
    if (-not $catalogue.ContainsKey($Stage)) {
        throw "Unknown stage '$Stage'. Known stages: $($catalogue.Keys -join ', ')"
    }
function Start-MemorySampler([string] $EngineName, [string] $OutDir, [string] $Label, [int] $RootPid = 0) {
    # Engine RSS is sampled only for processes this run owns. Three rules, unioned:
    #   1. descendants of this script (the Maven fork it launches);
    #   2. command line pointing at .browser4 / the run output dir;
    #   3. command line carrying an explicit --user-data-dir and created after this round
    #      started. Rule 3 exists because Chrome's launched pid can exit within ~1 s of
    #      spawning the real browser, whose ParentProcessId is then a dead pid — the tree
    #      walk breaks at hop 1 and the TEMPORARY profile (%TEMP%\pulsar-pereg\...) carries
    #      neither marker of rule 2 (see docs-dev/copilot/nonchromium-next-round-test-plan-2026-12-25.md §8.2).
    #      An automation browser always gets a throwaway profile dir; a human's Chrome does not.
    # The sample loop runs in a job because the measured Maven fork blocks.
    $samplePath = Join-Path $OutDir "$Label-memory.csv"
    $stopPath = Join-Path $OutDir "$Label-memory.stop"
    Remove-Item -Force $stopPath, $samplePath -ErrorAction SilentlyContinue
    $job = Start-Job -ScriptBlock {
        param($engine, $outDir, $samplePath, $stopPath, $rootPid)
        $rows = New-Object System.Collections.Generic.List[string]
        $ownedSince = (Get-Date).AddSeconds(-10)
        while (-not (Test-Path $stopPath)) {
            $totalProcs = 0; $totalMiB = 0.0
            $rendererProcs = 0; $rendererMiB = 0.0
            $browserProcs = 0; $browserMiB = 0.0
            $all = @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue)
            $byPid = @{}
            foreach ($node in $all) { $byPid[[int]$node.ProcessId] = $node }
            foreach ($p in @($all | Where-Object { $_.Name -ieq $engine })) {
                $cmd = $p.CommandLine
                $owned = $false
                if ($rootPid -gt 0) {
                    $cursor = [int]$p.ParentProcessId
                    for ($hop = 0; $hop -lt 32 -and $cursor -gt 0; $hop++) {
                        if ($cursor -eq $rootPid) { $owned = $true; break }
                        $parent = $byPid[$cursor]
                        if ($null -eq $parent) { break }
                        $cursor = [int]$parent.ParentProcessId
                    }
                }
                if (-not $owned -and $cmd) {
                    $owned = ($cmd -like '*.browser4*') -or ($cmd -like "*$outDir*")
                }
                if (-not $owned -and $cmd -and $cmd -like '*--user-data-dir=*') {
                    try { $created = [datetime]$p.CreationDate } catch { $created = $null }
                    if ($null -ne $created -and $created -ge $ownedSince) { $owned = $true }
                }
                if (-not $owned) { continue }
                $mb = [double]$p.WorkingSetSize / 1MB
                $totalProcs++; $totalMiB += $mb
                if ($cmd -and $cmd -like '*--type=renderer*') {
                    $rendererProcs++; $rendererMiB += $mb
                } elseif (-not $cmd -or $cmd -notlike '*--type=*') {
                    $browserProcs++; $browserMiB += $mb
                }
            }
            if ($totalProcs -gt 0) {
                $rows.Add(("{0},{1},{2},{3},{4},{5},{6}" -f (Get-Date -Format 'HH:mm:ss'),
                        $totalProcs, [math]::Round($totalMiB, 1),
                        $rendererProcs, [math]::Round($rendererMiB, 1),
                        $browserProcs, [math]::Round($browserMiB, 1)))
            }
            Start-Sleep -Seconds 2
        }
        $rows | Set-Content -Path $samplePath -Encoding UTF8
    } -ArgumentList $EngineName, $OutDir, $samplePath, $stopPath, $RootPid
    return [pscustomobject]@{ Job = $job; StopPath = $stopPath; SamplePath = $samplePath }
}

function Stop-MemorySampler($Sampler) {
    if ($null -eq $Sampler) { return $null }
    New-Item -ItemType File -Force -Path $Sampler.StopPath | Out-Null
    try { Wait-Job -Job $Sampler.Job -Timeout 30 | Out-Null } catch { }
    Receive-Job -Job $Sampler.Job -ErrorAction SilentlyContinue | Out-Null
    Remove-Job -Job $Sampler.Job -Force -ErrorAction SilentlyContinue
    $empty = [pscustomobject]@{
        PeakMiB = $null; AvgMiB = $null; Procs = $null; Samples = 0
        RendererPeakMiB = $null; RendererAvgMiB = $null; RendererProcs = $null
        BrowserPeakMiB = $null; BrowserProcs = $null
    }
    if (-not (Test-Path $Sampler.SamplePath)) { return $empty }
    # time,totalProcs,totalMiB,rendererProcs,rendererMiB,browserProcs,browserMiB
    $rows = @(Get-Content $Sampler.SamplePath | Where-Object { $_ -match '^\d' } | ForEach-Object {
            $parts = $_ -split ','
            [pscustomobject]@{
                Procs = [int]$parts[1]; MiB = [double]$parts[2]
                RendererProcs = [int]$parts[3]; RendererMiB = [double]$parts[4]
                BrowserProcs = [int]$parts[5]; BrowserMiB = [double]$parts[6]
            }
        })
    if ($rows.Count -eq 0) { return $empty }
    $rendererRows = @($rows | Where-Object { $_.RendererProcs -gt 0 })
    return [pscustomobject]@{
        PeakMiB         = [math]::Round(($rows | Measure-Object MiB -Maximum).Maximum, 1)
        AvgMiB          = [math]::Round(($rows | Measure-Object MiB -Average).Average, 1)
        Procs           = ($rows | Measure-Object Procs -Maximum).Maximum
        Samples         = $rows.Count
        RendererPeakMiB = if ($rendererRows.Count -gt 0) { [math]::Round(($rendererRows | Measure-Object RendererMiB -Maximum).Maximum, 1) } else { $null }
        RendererAvgMiB  = if ($rendererRows.Count -gt 0) { [math]::Round(($rendererRows | Measure-Object RendererMiB -Average).Average, 1) } else { $null }
        RendererProcs   = ($rows | Measure-Object RendererProcs -Maximum).Maximum
        BrowserPeakMiB  = [math]::Round(($rows | Measure-Object BrowserMiB -Maximum).Maximum, 1)
        BrowserProcs    = ($rows | Measure-Object BrowserProcs -Maximum).Maximum
    }
}

    if ($Rounds -lt 1) { throw "-Rounds must be >= 1" }
    if ($Warmup -lt 0) { throw "-Warmup must be >= 0" }

    # ---- arms -------------------------------------------------------------
    # `pwsh -File ... -Arms chrome,moli` binds the whole text as one value, so split
    # on commas as well as accepting an array.
    $Arms = @($Arms | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    if ($Arms.Count -eq 0) { $Arms = @($Baseline, 'moli') }
    $Arms = @($Arms | Select-Object -Unique)
    if (-not ($Arms -contains $Baseline)) {
        throw "-Baseline '$Baseline' must be one of the arms ($($Arms -join ', '))."
    }
    $armOrder = @($Baseline) + @($Arms | Where-Object { $_ -ne $Baseline })

    $enginesPath = Join-Path $PSScriptRoot 'engines.psd1'
    if (-not (Test-Path $enginesPath)) {
        Write-Warning "Engine descriptors not found next to this script: $enginesPath. Every arm runs as a generic Chromium channel."
    }
    $engines = if (Test-Path $enginesPath) { Import-PowerShellDataFile -Path $enginesPath } else { @{} }
    $armResolution = Resolve-ComparisonArms -Engines $engines -ArmOrder $armOrder -Baseline $Baseline -StrictArms:$StrictArms -DryRun:$DryRun
    $armInfo = $armResolution.ArmInfo
    $Channels = @($armResolution.Runnable)

    # ---- WSL-backed arms --------------------------------------------------
    # lightpanda on Windows is a WSL shim, so its localhost is WSL's loopback. The
    # per-test fixture server is pinned to a fixed port bound to the Windows host
    # gateway that WSL can reach; relay and host are shared by every arm, otherwise
    # the arms would load different URLs.
    $fixtureHost = ''
    $wslArms = @($Channels | Where-Object { $armInfo[$_].wslFixture })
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
        $Out = Join-Path $RepoRoot ('target/comparison/fair-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
    } elseif (-not [System.IO.Path]::IsPathRooted($Out)) {
        $Out = Join-Path $RepoRoot $Out
    }
    $Out = [System.IO.Path]::GetFullPath($Out)
    New-Item -ItemType Directory -Force -Path $Out | Out-Null

    $transcript = Join-Path $Out 'fair-run.log.txt'
    $startedAt = Get-Date
    $runs = New-Object System.Collections.Generic.List[object]
    $stageDef = $catalogue[$Stage]
    $suite = $stageDef.Suites[0]

    Write-Host "Fair comparison: $Out"
    Write-Host "Stage: $Stage - $($stageDef.Description)"
    Write-Host "Warmup: $Warmup round(s) per channel, discarded. Measured rounds: $Rounds (rotating $($Channels -join ' / '); baseline $Baseline)."
    Write-Host "Tests: $($suite.Tests -join ', ')"
    foreach ($channel in $armOrder) {
        $info = $armInfo[$channel]
        $state = if ($info.skipped) { 'SKIP' } else { 'run ' }
        $binary = if ($info.binaryCommand) { $info.binaryCommand } else { 'launcher' }
        Write-Host ("  {0,-12} {1} kind={2,-10} binary={3,-10} caps={4}" -f $info.id, $state, $info.kind, $binary, (Format-Capabilities $info.capabilities))
        if ($info.skipReason) { Write-Host ("  {0,-12}      skipped: {1}" -f '', $info.skipReason) }
    }

    $before = if ($DryRun) { $null } else { Get-EnvironmentSnapshot }
    if (-not $DryRun) {
        if (-not $KeepStaleChrome) { Clear-StaleAutomationChrome }
        if (-not $KeepBackend) { [void](Stop-BackendOnPort 18182) }
        Clear-SurefireReports -ModuleDir $suite.Module
    }

    # `pwsh -File` merges comma-separated arguments into one string, so flatten
    # both forms: an array (direct call) and a comma-separated single string.
    # NOTE: the flattened variable must not be called $ExtraMavenArgs - PowerShell
    # variable names are case-insensitive and that would clear the parameter.
    $extraMvnArgs = @()
    foreach ($item in $ExtraMavenArgs) {
        if ([string]::IsNullOrWhiteSpace($item)) { continue }
        foreach ($part in ($item -split ',')) {
            if (-not [string]::IsNullOrWhiteSpace($part)) { $extraMvnArgs += $part.Trim() }
        }
    }

    # Latin-square rotation: round k starts at arm k mod N, so no arm keeps the first
    # or the last slot. Warmup and measured rounds share the same rotation index so
    # the pattern is continuous across the whole run.
    $roundPlan = New-Object System.Collections.Generic.List[object]
    $rotation = 0
    for ($warm = 1; $warm -le $Warmup; $warm++) {
        foreach ($channel in (Get-RotatedArms -Arms $Channels -Offset $rotation)) {
            $roundPlan.Add([ordered]@{ phase = 'warmup'; channel = $channel; round = $warm })
        }
        $rotation++
    }
    for ($round = 1; $round -le $Rounds; $round++) {
        foreach ($channel in (Get-RotatedArms -Arms $Channels -Offset $rotation)) {
            $roundPlan.Add([ordered]@{ phase = 'measure'; channel = $channel; round = $round })
        }
        $rotation++
    }

    foreach ($plan in $roundPlan) {
        $phase = $plan.phase
        $channel = $plan.channel
        $round = $plan.round
        $label = if ($phase -eq 'warmup') { "warmup $round/$Warmup" } else { "round $round/$Rounds" }

        $mvnArgs = @(
            '-B'
            '-nsu'
            '-pl', $suite.Module
        )
        # -ModuleOnly drops the reactor rebuild: the per-round Maven overhead is then the
        # test module compile only.
        if (-not $ModuleOnly) { $mvnArgs += '-am' }
        $mvnArgs += @(
            'test'
            "-Dtest=$($suite.Tests -join ',')"
            '-Dsurefire.failIfNoSpecifiedTests=false'
            '-Djacoco.check.skip=true'
            "-Dbrowser.channel=$channel"
        )
        if (-not [string]::IsNullOrWhiteSpace($ExcludedGroups)) {
            $mvnArgs += "-Dsurefire.excludedGroups=$ExcludedGroups"
        }
        if ($suite.RestTests) { $mvnArgs += '-DrunRestTests=true' }
        if ($CriticalMemoryThresholdMiB -gt 0) {
            $mvnArgs += "-Dcritical.memory.threshold.MiB=$CriticalMemoryThresholdMiB"
        }
        # Channel plumbing declared in engines.psd1 (e.g. moli's private-network block
        # applies to the test JVM, not to the CLI in this shell).
        foreach ($prop in $armInfo[$channel].mvnProps) { $mvnArgs += $prop }
        # A WSL-backed arm reaches MockSite and the per-test fixture server through the
        # relay, so every arm is pointed at the same host.
        if ($MockPort -gt 0) { $mvnArgs += "-Dmock.server.port=$MockPort" }
        if ($FixturePort -gt 0 -and $fixtureHost) {
            $mvnArgs += "-Dbrowser4.test.fixture.port=$FixturePort"
            $mvnArgs += "-Dbrowser4.test.fixture.host=$fixtureHost"
        }
        if ($extraMvnArgs.Count -gt 0) { $mvnArgs += $extraMvnArgs }

        Write-Banner "[$channel] $label (stage=$Stage)"
        Write-Host ($mvnCmd + ' ' + ($mvnArgs -join ' '))

        if ($DryRun) {
            $runs.Add([ordered]@{
                    channel = $channel; stage = $Stage; phase = $phase; round = $round
                    module = $suite.Module; tests = @($suite.Tests); exitCode = $null
                    durationSeconds = $null; reportCount = $null; failedTests = $null
                    reportDir = $null; dryRun = $true
                })
            continue
        }

        $moduleSlug = $suite.Module -replace '[\\/]', '__'
        $reportDir = Join-Path $Out ("runs/{0}/{1}/round-{2:D2}/{3}" -f $channel, $Stage, $(if ($phase -eq 'warmup') { 0 } else { $round }), $moduleSlug)

        $runStarted = Get-Date
        Clear-SurefireReports -ModuleDir $suite.Module
        $sampler = $null
        $engineName = $null
        if ($phase -eq 'measure') {
            # An engine with no host process (a WSL-backed one) cannot be attributed by a
            # Windows process sampler; record that instead of reporting a silent zero.
            $engineName = Get-EngineProcessName -ArmInfo $armInfo -Channel $channel
            if ($engineName) {
                $sampler = Start-MemorySampler -EngineName $engineName -OutDir $Out -Label ("fair-$channel-$Stage-$round") -RootPid $PID
            } else {
                Write-Warning "[$channel] $label has no host process to sample (engine runs outside Windows); RSS is not captured for this arm."
            }
        }
        & $mvnCmd @mvnArgs
        $exitCode = $LASTEXITCODE
        $memory = Stop-MemorySampler $sampler
        if ($phase -eq 'measure' -and $null -eq $engineName) {
            # Deliberate: the arm's RSS series is unsupported, not missing.
        } elseif ($phase -eq 'measure' -and $null -ne $memory -and $memory.Samples -eq 0) {
            Write-Warning "[$channel] $label produced no engine memory samples; RSS for this round is missing."
        } elseif ($phase -eq 'measure' -and $null -ne $memory -and $memory.Samples -lt $minMemorySamples) {
            Write-Warning "[$channel] $label captured only $($memory.Samples) engine memory sample(s) (< $minMemorySamples); RSS for this round is likely incomplete."
        }
        $durationSeconds = [math]::Round(((Get-Date) - $runStarted).TotalSeconds, 1)

        if ($phase -eq 'measure') {
            $reportStats = Copy-SurefireReports -ModuleDir $suite.Module -Destination $reportDir
        } else {
            # Warmup reports are deliberately not copied: summarize must not see them.
            $reportStats = New-SurefireStats 0 0 0 0
            $raw = Join-Path (Join-Path $RepoRoot $suite.Module) 'target/surefire-reports'
            if (Test-Path $raw) {
                $files = @(Get-ChildItem $raw -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue)
                $tests = 0; $skipped = 0; $failed = 0
                foreach ($file in $files) {
                    try {
                        $counts = Get-SurefireCounts -Path $file.FullName
                        $tests += $counts.Tests
                        $skipped += $counts.Skipped
                        $failed += $counts.Failed
                    } catch { }
                }
                $reportStats = New-SurefireStats $files.Count $tests $skipped $failed
            }
        }

        $runs.Add([ordered]@{
                channel = $channel; stage = $Stage; phase = $phase; round = $round
                module = $suite.Module; tests = @($suite.Tests); exitCode = $exitCode
                durationSeconds = $durationSeconds; reportCount = $reportStats.Count
                executedTests = $reportStats.Executed; skippedTests = $reportStats.Skipped
                failedTests = $reportStats.Failed; reportDir = $reportDir; dryRun = $false
                memoryPeakMiB = $memory.PeakMiB; memoryAvgMiB = $memory.AvgMiB
                memoryPeakProcs = $memory.Procs; memorySamples = $memory.Samples
                memoryRendererPeakMiB = $memory.RendererPeakMiB; memoryRendererAvgMiB = $memory.RendererAvgMiB
                memoryRendererProcs = $memory.RendererProcs
                memoryBrowserPeakMiB = $memory.BrowserPeakMiB; memoryBrowserProcs = $memory.BrowserProcs
            })

        # A round that produced no executed testcase carries no measurement: all-skipped is the
        # shape that used to read as a clean pass and silently green-light an empty comparison.
        $broken = ($reportStats.Count -eq 0) -or ($reportStats.Executed -le 0) -or ($reportStats.Failed -gt 0)
        if ($broken) {
            $reason = if ($reportStats.Count -eq 0) { 'no Surefire reports were produced' }
            elseif ($reportStats.Executed -le 0) { "every testcase was skipped ($($reportStats.Skipped) skipped)" }
            else { "$($reportStats.Failed) failing test(s)" }
            if ($channel -eq $Baseline) {
                throw "Baseline ($channel) failed in $label ($reason, exit $exitCode). A failed baseline invalidates the comparison."
            }
            Write-Warning "Arm ($channel) failed in $label ($reason, exit $exitCode); recorded."
        }
    }

    if (-not $DryRun) {
        # Snapshotted after the last Maven fork: memory, power plan and leftover automation
        # browsers are what a post-run audit needs, so they must not be read before the run.
        $after = Get-EnvironmentSnapshot
        # Attribution verdict per channel: 'ok' only when every measured round produced at
        # least $minMemorySamples samples; 'incomplete' otherwise (a silent one-sided RSS
        # series must be visible in the artifact, not just on the console).
        $memoryAttribution = @{}
        foreach ($channel in $Channels) {
            if (-not (Get-EngineProcessName -ArmInfo $armInfo -Channel $channel)) {
                $memoryAttribution[$channel] = 'unsupported'
                continue
            }
            $measuredRuns = @($runs | Where-Object { $_.phase -eq 'measure' -and $_.channel -eq $channel })
            $under = @($measuredRuns | Where-Object { [int]$_.memorySamples -lt $minMemorySamples }).Count
            $memoryAttribution[$channel] = if ($measuredRuns.Count -eq 0 -or $under -gt 0) { 'incomplete' } else { 'ok' }
        }
        $meta = [ordered]@{
            runId = Split-Path -Leaf $Out
            startedAt = $startedAt.ToString('o')
            finishedAt = (Get-Date).ToString('o')
            repoRoot = $RepoRoot
            commit = (git rev-parse HEAD)
            baseline = $Baseline
            # Two-arm shorthand kept for readers of older reports; -Arms writes arms.
            candidate = if ($Channels.Count -eq 2) { $Channels[1] } else { $null }
            arms = @($armOrder | ForEach-Object { $armInfo[$_] })
            repeat = $Rounds
            warmup = $Warmup
            order = 'rotated'
            stages = @($Stage)
            extraMavenArgs = @($extraMvnArgs)
            mockPort = $MockPort
            fixturePort = $FixturePort
            fixtureHost = $fixtureHost
            memoryAttribution = $memoryAttribution
            environment = [ordered]@{ before = $before; after = $after }
            engine = [ordered]@{
                # Per-arm engine versions and capabilities are in arms[]; this block is
                # the toolchain every arm shares.
                chrome = Get-ChromeFileVersion
                java = Get-ToolVersion -Command 'java' -VersionArgs @('-version')
                os = [System.Runtime.InteropServices.RuntimeInformation]::OSDescription
            }
            runs = $runs.ToArray()
        }
        $metaPath = Join-Path $Out 'comparison-meta.json'
        $meta | ConvertTo-Json -Depth 12 | Set-Content -Path $metaPath -Encoding UTF8
        Write-Host "Wrote $metaPath"

        # ---- fair-metrics: per-case median / P90 / min / max ----------------
        $series = @{}
        foreach ($channel in $Channels) {
            $channelDir = Join-Path (Join-Path $Out 'runs') $channel
            if (-not (Test-Path $channelDir)) { continue }
            foreach ($stageDir in Get-ChildItem $channelDir -Directory) {
                foreach ($roundDir in Get-ChildItem $stageDir.FullName -Directory -Filter 'round-*') {
                    foreach ($moduleDir in Get-ChildItem $roundDir.FullName -Directory) {
                        foreach ($file in @(Get-ChildItem $moduleDir.FullName -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue)) {
                            try {
                                $doc = New-Object System.Xml.XmlDocument
                                $doc.Load($file.FullName)
                            } catch { continue }
                            foreach ($tc in $doc.SelectNodes('//testcase')) {
                                # A skipped case never ran and carries no timing; Surefire writes
                                # it with time="0", which would drag the median toward zero and
                                # make the faster engine look like the one that skipped more.
                                if ($tc.SelectSingleNode('skipped')) { continue }
                                $rawTime = $tc.GetAttribute('time')
                                if ([string]::IsNullOrWhiteSpace($rawTime)) { continue }
                                $time = 0.0
                                if (-not [double]::TryParse($rawTime, [System.Globalization.NumberStyles]::Float,
                                        [System.Globalization.CultureInfo]::InvariantCulture, [ref]$time)) { continue }
                                $id = "$($tc.GetAttribute('classname'))#$($tc.GetAttribute('name'))"
                                if (-not $series.ContainsKey($id)) {
                                    $empty = @{}
                                    foreach ($arm in $Channels) { $empty[$arm] = @() }
                                    $series[$id] = $empty
                                }
                                $series[$id][$channel] = @($series[$id][$channel]) + $time
                            }
                        }
                    }
                }
            }
        }

        $metricCases = New-Object System.Collections.Generic.List[object]
        $sumMedian = [ordered]@{}
        foreach ($arm in $Channels) { $sumMedian[$arm] = 0.0 }
        foreach ($id in ($series.Keys | Sort-Object)) {
            $baselineStats = Get-CaseStats -Values @($series[$id][$Baseline])
            if ($null -ne $baselineStats.median) { $sumMedian[$Baseline] += $baselineStats.median }
            $armStats = [ordered]@{}
            $ratios = [ordered]@{}
            foreach ($arm in $Channels) {
                if ($arm -eq $Baseline) { continue }
                $stats = Get-CaseStats -Values @($series[$id][$arm])
                if ($null -ne $stats.median) { $sumMedian[$arm] += $stats.median }
                $armStats[$arm] = $stats
                $ratios[$arm] = if ($null -ne $baselineStats.median -and $null -ne $stats.median -and $baselineStats.median -gt 0) {
                    [math]::Round($stats.median / $baselineStats.median, 3)
                } else { $null }
            }
            $metricCases.Add([ordered]@{
                    id = $id
                    baseline = $baselineStats
                    arms = $armStats
                    ratios = $ratios
                    # Single ratio kept for readers of the two-arm reports: the first
                    # non-baseline arm, which is the candidate of a `-Arms chrome,moli` run.
                    ratioMedian = if ($Channels.Count -ge 2) { $ratios[$Channels[1]] } else { $null }
                })
        }

        $byArm = [ordered]@{}
        foreach ($arm in $Channels) {
            $ratiosForArm = @($metricCases | ForEach-Object { $_.ratios[$arm] } | Where-Object { $null -ne $_ })
            $byArm[$arm] = [ordered]@{
                medianSumSeconds   = [math]::Round($sumMedian[$arm], 2)
                ratioToBaseline    = if ($arm -eq $Baseline) { 1.0 } elseif ($sumMedian[$Baseline] -gt 0) {
                    [math]::Round($sumMedian[$arm] / $sumMedian[$Baseline], 3)
                } else { $null }
                fasterThanBaseline = @($ratiosForArm | Where-Object { $_ -lt 0.9 }).Count
                slowerThanBaseline = @($ratiosForArm | Where-Object { $_ -gt 1.1 }).Count
                tieBand            = @($ratiosForArm | Where-Object { $_ -ge 0.9 -and $_ -le 1.1 }).Count
            }
        }
        $totals = [ordered]@{
            cases    = $metricCases.Count
            baseline = $Baseline
            byArm    = $byArm
        }
        # Legacy two-arm keys: older experiment notes quote them by name.
        if ($Channels.Count -eq 2 -and $Baseline -eq 'chrome' -and $Channels[1] -eq 'moli') {
            $totals['chromeMedianSumSeconds'] = $byArm['chrome'].medianSumSeconds
            $totals['moliMedianSumSeconds'] = $byArm['moli'].medianSumSeconds
            $totals['moliOverChrome'] = $byArm['moli'].ratioToBaseline
            $totals['fasterMoli'] = $byArm['moli'].fasterThanBaseline
            $totals['fasterChrome'] = $byArm['moli'].slowerThanBaseline
            $totals['tieBand'] = $byArm['moli'].tieBand
        }
        $memoryByChannel = @{}
        foreach ($channel in $Channels) {
            $measured = @($runs | Where-Object {
                    $_.channel -eq $channel -and $_.phase -eq 'measure' -and
                    $null -ne $_.memoryPeakMiB -and $_.memoryPeakMiB -gt 0
                })
            $memoryByChannel[$channel] = if ($measured.Count -eq 0) {
                Write-Warning "No engine RSS samples were captured for $channel; the memory comparison is incomplete."
                $null
            } else {
                # Renderer/browser rows are null when the engine has no such process (moli renders
                # in-process), so each series is filtered before it is aggregated. The per-run
                # records are OrderedDictionary entries; Measure-Object -Property does not bind
                # their keys, so project each series to plain values first.
                $peaks = @($measured | ForEach-Object { $_.memoryPeakMiB })
                $avgs = @($measured | ForEach-Object { $_.memoryAvgMiB } | Where-Object { $null -ne $_ })
                $procs = @($measured | ForEach-Object { $_.memoryPeakProcs } | Where-Object { $null -ne $_ })
                $rendererPeaks = @($measured | ForEach-Object { $_.memoryRendererPeakMiB } | Where-Object { $null -ne $_ })
                $rendererAvgs = @($measured | ForEach-Object { $_.memoryRendererAvgMiB } | Where-Object { $null -ne $_ })
                $rendererProcs = @($measured | ForEach-Object { $_.memoryRendererProcs } | Where-Object { $null -ne $_ })
                $browserPeaks = @($measured | ForEach-Object { $_.memoryBrowserPeakMiB } | Where-Object { $null -ne $_ })
                $browserProcs = @($measured | ForEach-Object { $_.memoryBrowserProcs } | Where-Object { $null -ne $_ })
                [ordered]@{
                    measuredRuns      = $measured.Count
                    peakMiB           = ($peaks | Measure-Object -Maximum).Maximum
                    avgMiB            = if ($avgs.Count -gt 0) { [math]::Round(($avgs | Measure-Object -Average).Average, 1) } else { $null }
                    peakProcs         = ($procs | Measure-Object -Maximum).Maximum
                    rendererPeakMiB   = if ($rendererPeaks.Count -gt 0) { ($rendererPeaks | Measure-Object -Maximum).Maximum } else { $null }
                    rendererAvgMiB    = if ($rendererAvgs.Count -gt 0) { [math]::Round(($rendererAvgs | Measure-Object -Average).Average, 1) } else { $null }
                    rendererPeakProcs = if ($rendererProcs.Count -gt 0) { ($rendererProcs | Measure-Object -Maximum).Maximum } else { $null }
                    browserPeakMiB    = if ($browserPeaks.Count -gt 0) { ($browserPeaks | Measure-Object -Maximum).Maximum } else { $null }
                    browserPeakProcs  = if ($browserProcs.Count -gt 0) { ($browserProcs | Measure-Object -Maximum).Maximum } else { $null }
                }
            }
        }
        $metrics = [ordered]@{
            runId = Split-Path -Leaf $Out
            stage = $Stage
            warmup = $Warmup
            rounds = $Rounds
            order = 'rotated'
            baseline = $Baseline
            arms = @($armOrder | ForEach-Object { $armInfo[$_] })
            extraMavenArgs = @($extraMvnArgs)
            metric = 'surefire testcase time (seconds), warmup and skipped cases excluded'
            memory = [ordered]@{
                metric = 'summed working set of Browser4-owned engine processes (MiB), sampled every 2 s during each measured run'
                attribution = $memoryAttribution
                byArm = $memoryByChannel
            }
            totals = $totals
            cases = $metricCases.ToArray()
        }
        $metricsPath = Join-Path $Out 'fair-metrics.json'
        $metrics | ConvertTo-Json -Depth 10 | Set-Content -Path $metricsPath -Encoding UTF8

        $md = New-Object System.Collections.Generic.List[string]
        $md.Add('# Fair comparison metrics')
        $md.Add('')
        $md.Add("Stage: ``$Stage`` | warmup: $Warmup (discarded) | measured rounds: $Rounds | order: rotated (baseline ``$Baseline``) | skipped cases excluded")
        $extraArgsText = if ($extraMvnArgs.Count -gt 0) { $extraMvnArgs -join ' ' } else { '(none)' }
        $md.Add("Extra Maven args (diagnostic tier): ``$extraArgsText``")
        $md.Add('')
        $md.Add('| Arm | Cases | Median sum (s) | Ratio to baseline | Faster than baseline (<0.90) | Slower than baseline (>1.10) | tie (0.90-1.10) |')
        $md.Add('|---|---|---|---|---|---|---|')
        foreach ($arm in $Channels) {
            $a = $byArm[$arm]
            $md.Add("| $arm | $($totals.cases) | $($a.medianSumSeconds) | $($a.ratioToBaseline) | $($a.fasterThanBaseline) | $($a.slowerThanBaseline) | $($a.tieBand) |")
        }
        $md.Add('')
        $caseHeader = '| Test | ' + $Baseline + ' median | ' + $Baseline + ' P90 |'
        $caseCells = @('---', '---', '---')
        foreach ($arm in $Channels) {
            if ($arm -eq $Baseline) { continue }
            $caseHeader += " $arm median | $arm P90 | $arm / $Baseline |"
            $caseCells += @('---', '---', '---')
        }
        $caseSep = '|' + ($caseCells -join '|') + '|'
        $md.Add($caseHeader)
        $md.Add($caseSep)
        $sortedCases = @($metricCases | Sort-Object {
                $first = @($_.ratios.Values | Where-Object { $null -ne $_ } | Select-Object -First 1)
                if ($first.Count -gt 0) { $first[0] } else { 1.0 }
            })
        foreach ($case in $sortedCases) {
            $row = "| ``$($case.id)`` | $($case.baseline.median) | $($case.baseline.p90) |"
            foreach ($arm in $Channels) {
                if ($arm -eq $Baseline) { continue }
                $stats = $case.arms[$arm]
                $row += " $($stats.median) | $($stats.p90) | $($case.ratios[$arm]) |"
            }
            $md.Add($row)
        }
        $md.Add('')
        $md.Add('## Engine RSS during measured runs')
        $md.Add('')
        $md.Add('| Channel | Scope | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |')
        $md.Add('|---|---|---|---|---|')
        foreach ($channel in $Channels) {
            $m = $memoryByChannel[$channel]
            if ($null -eq $m) {
                $why = if ($memoryAttribution[$channel] -eq 'unsupported') { 'no host process (WSL-backed arm)' } else { '-' }
                $md.Add("| $channel | total | $why | $why | $why |")
                continue
            }
            $md.Add("| $channel | total ($($m.measuredRuns) measured runs) | $($m.peakMiB) | $($m.avgMiB) | $($m.peakProcs) |")
            $md.Add("| $channel | renderer (--type=renderer) | $($m.rendererPeakMiB) | $($m.rendererAvgMiB) | $($m.rendererPeakProcs) |")
            $md.Add("| $channel | browser/UI (no --type=) | $($m.browserPeakMiB) | - | $($m.browserPeakProcs) |")
        }
        $md.Add('')
        $md.Add('An engine that renders every tab inside one process (e.g. moli) reports 0 renderer processes by design and its browser/UI row is the whole engine; compare such an engine''s total row with a Chromium renderer row for page-rendering memory, and with the Chromium total for whole-engine cost.')
        $md.Add('')
        $md.Add("RSS covers only engine processes owned by this run, sampled every 2 s; unrelated browsers are excluded and warmup runs are not sampled. Ownership (union): descendants of this script; or a command line under ``.browser4`` / the run output directory; or an explicit ``--user-data-dir`` created after the round started. Rounds with fewer than $minMemorySamples samples mark the channel ``incomplete`` (attribution: $((($Channels | ForEach-Object { "$_=$($memoryAttribution[$_])" }) -join ', '))).")
        $mdPath = Join-Path $Out 'fair-metrics.md'
        $md -join [Environment]::NewLine | Set-Content -Path $mdPath -Encoding UTF8
        Write-Host "Wrote $metricsPath"
        Write-Host "Wrote $mdPath"

        $summarizer = Join-Path $PSScriptRoot 'summarize-channel-comparison.ps1'
        if (Test-Path $summarizer) { & $summarizer -Out $Out } else { Write-Warning "Summarizer not found: $summarizer" }

        Write-Host ''
        $totalsText = ($Channels | ForEach-Object {
                $a = $byArm[$_]
                "$_/baseline=$($a.ratioToBaseline) faster=$($a.fasterThanBaseline) slower=$($a.slowerThanBaseline) tie=$($a.tieBand)"
            }) -join '; '
        Write-Host "Totals: cases=$($totals.cases) $totalsText"
    }

    Write-Host "Fair comparison output: $Out"
} finally {
    Pop-Location
}