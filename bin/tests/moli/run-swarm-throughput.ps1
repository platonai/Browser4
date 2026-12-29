#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: Linux / macOS / Windows.
# ═══════════════════════════════════════════════════════════════════
# TEMPORARY HOME: kept in bin/tests/moli while open issues and external
# references point at these paths; migration to a generic multi-engine
# harness directory is planned - do not delete or move these scripts yet.
<#
.SYNOPSIS
    Swarm throughput comparison: 160 product pages at 32-way concurrency, the
    chrome baseline vs N engine arms through the same product path.

.DESCRIPTION
    Implements docs-dev/copilot/swarm-throughput-comparison-plan-2026-12-17.md,
    generalized from chrome/moli to N arms (any engine engines.psd1 describes).

    Topology (the product path, identical for every engine):
      swarm create --channel <arm> --max-browser-contexts 4 --max-open-tabs 8
      then one `swarm submit --seed-file <wave> --load-options ... --wait` per wave.
      Every arm requests the same shape and submits the same seeds through the same
      commands; an engine that declares a lower page ceiling clamps the *effective*
      shape (moli: one page per browser process, so the contexts are kept and only
      the tabs are lowered), and the report records requested vs effective next to
      the throughput so the two are never confused.

      `-ChromeTopology cdp-tabs` / `-MoliTopology parallel-tabs|processes` are
      diagnostic topologies that bypass the product path; they are chrome/moli only
      and are kept for isolating engine capacity from product behaviour.

    Every page is opened, scrolled once (-scrollCount 1) and its HTML is persisted
    by the default storeContent behaviour. Page counts are verified by measuring the
    data directory before and after, not by assuming a fixed file path.

    `crawl` has no --channel option, so the `processes` topology pins the engine the
    only way the product supports: it opens a dedicated session with
    `open --channel moli` and every worker passes `--session <name>`. The crawl copies
    that session's channel into its own config and fails the seed with the real reason
    when the engine cannot be resolved (CrawlSessionBinder), so the arm can never
    quietly measure Chrome — no dependence on the backend's default `browser.channel`.

.PARAMETER Arms
    Engines to measure, baseline included, e.g. 'chrome,moli,lightpanda'. 'both' is
    the legacy shorthand for chrome,moli and a single value runs one arm. An arm
    whose binary is missing is skipped and recorded in the report unless -StrictArms
    is set. Server-side -D properties come from each arm's engines.psd1 descriptor.

.PARAMETER StrictArms
    Fail when an arm's binary is missing instead of skipping that arm.

.PARAMETER ArmOrder
    Which arm runs first, written as '<arm>-first' (e.g. moli-first). Default: the
    order of -Arms, baseline first. One invocation can only fix one order, so
    alternating the order across two runs is what removes the OS-cache advantage of
    the arm that runs second.

.PARAMETER Site
    mock or amazon. Default: mock.

.PARAMETER Pages
    Total pages per arm. Default: 160.

.PARAMETER Concurrency
    Pages in flight per wave for the moli arm, and the seed count per wave for
    both arms. Default: 32.

.PARAMETER Waves
    Number of waves. Default: 5. Must satisfy Concurrency * Waves -ge Pages.

.PARAMETER ChromeContexts
    Browser instances for the Chrome arm. Default: 4.

.PARAMETER ChromeTabs
    Tabs per browser instance for the Chrome arm. Default: 8.

.PARAMETER Seeds
    Seed file, one URL per line. Required for -Site amazon; generated from the
    MockSite sitemap for -Site mock.

.PARAMETER MockBase
    MockSite base URL. Default: http://localhost:18080

.PARAMETER Out
    Output directory. Default: target/throughput/<timestamp>

.PARAMETER DataDir
    Browser4 data directory used to count persisted HTML. Default:
    $env:LOCALAPPDATA\pulsar-pereg on Windows, ~/.pulsar elsewhere.

.PARAMETER SkipWarmup
    Skip the site warm-up. Not recommended: the first wave then carries cold-start
    and anti-bot penalties.

.PARAMETER DryRun
    Print the plan without touching a browser.

.EXAMPLE
    pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arms chrome,moli -Site mock -Pages 160 -Concurrency 32 -Waves 5

.EXAMPLE
    pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arms chrome,moli,lightpanda -Pages 32 -Concurrency 8 -Waves 4
#>
[CmdletBinding()]
param(
    [Alias('Arm')]
    [string[]] $Arms = @(),
    [switch] $StrictArms,
    [ValidateSet('mock', 'amazon', 'custom')] [string] $Site = 'mock',
    [int] $Pages = 160,
    [int] $Concurrency = 32,
    [int] $Waves = 5,
    [int] $ChromeContexts = 4,
    [int] $ChromeTabs = 8,
    [int] $ChromeWarmupPages = -1,
    # Which arm runs first, as '<arm>-first'. Empty = the order of -Arms (baseline first).
    [string] $ArmOrder = '',
    # Server-side JVM options (e.g. '-Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true').
    #
    # Default: the union of the running arms' engines.psd1 MvnProps. Today that is
    # '-Dmoli.block-private-networks=false', because moli blocks private/link-local addresses
    # unless told otherwise while the MockSite fixtures live on localhost:18080 — with the
    # resolver default every moli page lands on chrome-error://chromewebdata and waits out the
    # script timeout. The switch is server configuration, and a dev backend started from the
    # runtime bundle inherits neither the config file nor an environment variable the caller never
    # set, so the harness passes it itself. It is applied only when an arm that declares it
    # actually runs; a chrome-only run does not bounce the backend for it. Pass `-ServerOpts ''`
    # to disable the restart entirely.
    #
    # The harness restarts the backend with them and then verifies them against the live JVM.
    # The verification reads `jcmd <pid> VM.system_properties`, NOT the process command line: the
    # dev backend is launched as `java @<argfile>` and the argfile is deleted after startup, so the
    # command line never shows the -D options (an earlier version concluded from that empty command
    # line that a source-checkout backend ignores the variable; the options were in fact reaching
    # the JVM, and that false negative blocked every diagnostic tier).
    [string] $ServerOpts = '',
    # Diagnostics only: report a batch where some seeded pages never registered instead of throwing.
    # Such a run is marked DEGRADED and its throughput counts only the pages that did register.
    [switch] $AllowMissing,
    # The measured wave must actually reach the concurrency its shape declares, or the throughput
    # reads "N in flight" while the batch only ever ran a fraction of N pages at once (observed: a
    # 4 x 8 moli session settling at ~12 pages, peak 15 of 32, because the pool admitted fewer
    # driver slots than the shape declares). The gate compares this fraction of the effective shape
    # against the peak concurrency rebuilt from the tasks' own STARTED/FINISHED timestamps. Set 0 to
    # measure diagnostics-only runs that report the shape they actually reached.
    [double] $MinInFlightRatio = 0.8,
    [string] $ChromePath = '',
    [ValidateSet('swarm', 'cdp-tabs')] [string] $ChromeTopology = 'swarm',
    [ValidateSet('swarm', 'processes', 'parallel-tabs')] [string] $MoliTopology = 'swarm',
    [switch] $StrictShape,
    [int] $MoliBrowsers = 4,
    [int] $MoliTabsPerBrowser = 8,
    [string] $Seeds = '',
    [string] $MockBase = 'http://localhost:18080',
    [string] $Out = '',
    [string] $DataDir = '',
    [string] $CliPath = '',
    [string] $Server = '',
    [int] $WaitTimeoutSeconds = 1800,
    [int] $PageTimeoutSeconds = 120,
    [string] $LoadOptions = '-scrollCount 1 -waitAfterLoad 2s',
    [switch] $SkipWarmup,
    [switch] $KeepStaleBrowsers,
    [switch] $DryRun
)

$ErrorActionPreference = 'Stop'
$RepoRoot = git rev-parse --show-toplevel
Push-Location $RepoRoot
. (Join-Path $PSScriptRoot 'moli-cdp.ps1')
# Shared arm resolution: engine descriptors, binary probe, WSL relay.
. (Join-Path $PSScriptRoot 'engine-harness.ps1')

function Write-Banner([string] $Text) {
    Write-Host ''
    Write-Host ('=' * 78)
    Write-Host $Text
    Write-Host ('=' * 78)
}

function Get-ToolVersion([string] $Command, [string[]] $VersionArgs) {
    $tool = Get-Command $Command -ErrorAction SilentlyContinue
    if (-not $tool) { return $null }
    try { return ((& $tool.Source @VersionArgs 2>&1 | Select-Object -First 1) -as [string]) } catch { return $null }
}

function Get-ChromeFileVersion {
    if (-not ($IsWindows -or $env:OS -eq 'Windows_NT')) { return $null }
    $candidates = @(
        (Join-Path $env:ProgramFiles 'Google\Chrome\Application\chrome.exe'),
        (Join-Path ${env:ProgramFiles(x86)} 'Google\Chrome\Application\chrome.exe'),
        (Join-Path $env:LOCALAPPDATA 'Google\Chrome\Application\chrome.exe')
    )
    foreach ($path in $candidates) {
        if ($path -and (Test-Path $path)) { return (Get-Item $path).VersionInfo.ProductVersion }
    }
    return $null
}

function Get-Provenance {
    # A throughput number is only reproducible if the commit, dirty state and engine versions
    # travel with it; a stale runtime bundle once produced numbers the repository could no longer
    # reproduce.
    $dirty = $false
    try { $dirty = @(git status --porcelain).Count -gt 0 } catch { }
    return [ordered]@{
        commit = (git rev-parse HEAD)
        dirty = $dirty
        chrome = Get-ChromeFileVersion
        moli = Get-ToolVersion -Command 'moli' -VersionArgs @('--version')
        java = Get-ToolVersion -Command 'java' -VersionArgs @('-version')
        os = [System.Runtime.InteropServices.RuntimeInformation]::OSDescription
    }
}

function Resolve-Cli {
    if (-not [string]::IsNullOrWhiteSpace($CliPath)) {
        if (-not (Test-Path $CliPath)) { throw "CLI not found: $CliPath" }
        return $CliPath
    }
    $wrapper = if ($IsWindows -or $env:OS -eq 'Windows_NT') { 'b4w.ps1' } else { 'b4w.sh' }
    $path = Join-Path $RepoRoot $wrapper
    if (-not (Test-Path $path)) { throw "CLI wrapper not found: $path. Pass -CliPath explicitly." }
    return $path
}

function Resolve-DataDir {
    if (-not [string]::IsNullOrWhiteSpace($DataDir)) { return $DataDir }
    # Dev mode keeps app data per workspace under ~/.browser4/workspaces/<repo>-<hash>/app-data.
    $workspaces = Join-Path $HOME '.browser4/workspaces'
    if (Test-Path $workspaces) {
        $leaf = Split-Path $RepoRoot -Leaf
        $candidates = @(Get-ChildItem $workspaces -Directory -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -like "$leaf*" } |
            ForEach-Object { Join-Path $_.FullName 'app-data' } |
            Where-Object { Test-Path $_ } |
            Sort-Object { (Get-Item $_).LastWriteTime } -Descending)
        if ($candidates.Count -gt 0) { return $candidates[0] }
    }
    if ($IsWindows -or $env:OS -eq 'Windows_NT') {
        if ($env:LOCALAPPDATA) { return (Join-Path $env:LOCALAPPDATA 'pulsar-pereg') }
    }
    return (Join-Path $HOME '.pulsar')
}

function Invoke-Cli {
    param(
        [string[]] $CliArgs,
        [int] $TimeoutSeconds = 600
    )
    # The `@(...)` wrapper matters: a single-element `if` expression unrolls to a scalar string,
    # and splatting a string passes it to pwsh one character at a time (`status` -> s t a t u s).
    $full = @(if ([string]::IsNullOrWhiteSpace($Server)) { $CliArgs } else { @('--server', $Server) + $CliArgs })
    $output = & pwsh -NoProfile -File $script:CliPath @full 2>&1
    return [pscustomobject]@{ ExitCode = $LASTEXITCODE; Output = ($output | Out-String) }
}

function Get-HtmlFileCount([string] $Root) {
    if ([string]::IsNullOrWhiteSpace($Root) -or -not (Test-Path $Root)) { return $null }
    return @(Get-ChildItem $Root -Recurse -Include '*.html', '*.htm' -File -ErrorAction SilentlyContinue).Count
}

function Stop-StaleBrowsers {
    if ($KeepStaleBrowsers) { return }
    if (-not ($IsWindows -or $env:OS -eq 'Windows_NT')) { return }
    # Channel-scoped browser pools survive `swarm close` (they are owned by the app-level
    # fetcher), so the Chrome arm's contexts would otherwise stay resident — and half the
    # host RAM — while the moli arm runs, tripping the driver pool's critical-memory gate.
    # NOTE: this reaps processes out from under a live backend. Callers close the swarm
    # session first so the backend releases its pool through the official path; even then
    # do not run this harness while another Browser4 session is in use.
    $stale = @(Get-CimInstance Win32_Process -Filter "Name='chrome.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -match '\.browser4|PULSAR' })
    if ($stale.Count -gt 0) {
        Write-Host "Stopping $($stale.Count) leftover automation Chrome process(es)."
        foreach ($p in $stale) { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue }
        Start-Sleep -Milliseconds 500
        # A browser process killed first can leave renderer children whose command line still
        # carries the profile path; sweep once more.
        $rest = @(Get-CimInstance Win32_Process -Filter "Name='chrome.exe'" -ErrorAction SilentlyContinue |
            Where-Object { $_.CommandLine -match '\.browser4|PULSAR' })
        foreach ($p in $rest) { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue }
    }
    # moli: only reap the instances Browser4 owns. The backend launches moli with a profile
    # under the app data root, and this script launches its own under -Out; anything else is
    # someone else's moli and must not be killed by a benchmark run.
    $moli = @(Get-CimInstance Win32_Process -Filter "Name='moli.exe'" -ErrorAction SilentlyContinue |
        Where-Object {
            $_.CommandLine -and (
                $_.CommandLine -match '\.browser4' -or
                (-not [string]::IsNullOrWhiteSpace($Out) -and $_.CommandLine -like "*$Out*")
            )
        })
    if ($moli.Count -gt 0) {
        Write-Host "Stopping $($moli.Count) leftover Browser4-owned moli process(es)."
        foreach ($p in $moli) { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue }
    }
    Start-Sleep -Seconds 2
}

function Get-SeedsFromMockSite([int] $Needed) {
    $sitemapUrl = "$MockBase/ec/sitemap.xml"
    $resp = Invoke-WebRequest -Uri $sitemapUrl -UseBasicParsing -TimeoutSec 30
    $urls = @([regex]::Matches($resp.Content, 'https?://[^<\s]+/ec/dp/[A-Za-z0-9_-]+') |
        ForEach-Object { $_.Value } | Select-Object -Unique)
    if ($urls.Count -eq 0) { throw "MockSite sitemap yielded no product URLs. Check $sitemapUrl." }
    if ($urls.Count -lt $Needed) {
        # MockSite ships a fixed catalogue; repeat it with a per-run query so every seed
        # stays a distinct URL without changing what the page renders.
        Write-Host "MockSite has $($urls.Count) product pages; cycling them with a cache-buster to reach $Needed."
        $cycled = New-Object System.Collections.Generic.List[string]
        $round = 1
        while ($cycled.Count -lt $Needed) {
            foreach ($url in $urls) {
                if ($cycled.Count -ge $Needed) { break }
                # `${url}` matters: PowerShell reads "$url?b4run=2" as one variable name.
                $cycled.Add($(if ($round -eq 1) { $url } else { "${url}?b4run=$round" }))
            }
            $round++
        }
        return $cycled.ToArray()
    }
    return @($urls | Select-Object -First $Needed)
}

function Get-SeedsFromFile([string] $Path, [int] $Needed) {
    if ([string]::IsNullOrWhiteSpace($Path)) { throw "-Seeds is required for -Site amazon" }
    if (-not (Test-Path $Path)) { throw "Seed file not found: $Path" }
    $urls = @(Get-Content $Path | ForEach-Object { $_.Trim() } | Where-Object { $_ -and -not $_.StartsWith('#') } | Select-Object -Unique)
    if ($urls.Count -lt $Needed) { throw "Seed file has $($urls.Count) unique URLs, need $Needed" }
    return @($urls | Select-Object -First $Needed)
}

function New-WaveFiles([string[]] $AllSeeds, [string] $Dir, [int] $PerWave) {
    $files = New-Object System.Collections.Generic.List[string]
    $index = 0
    $wave = 1
    while ($index -lt $AllSeeds.Count) {
        $chunk = $AllSeeds[$index..([math]::Min($index + $PerWave - 1, $AllSeeds.Count - 1))]
        $path = Join-Path $Dir ("wave-{0:D2}.txt" -f $wave)
        $chunk | Set-Content -Path $path -Encoding UTF8
        $files.Add($path)
        $index += $PerWave
        $wave++
    }
    return $files.ToArray()
}

function Invoke-WarmupMock {
    Write-Banner 'Warmup: MockSite'
    $sitemap = Invoke-WebRequest -Uri "$MockBase/ec/sitemap.xml" -UseBasicParsing -TimeoutSec 30
    Write-Host "sitemap: HTTP $($sitemap.StatusCode)"
    $probe = Get-SeedsFromMockSite -Needed 3
    foreach ($url in $probe) {
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        $resp = Invoke-WebRequest -Uri $url -UseBasicParsing -TimeoutSec 60
        $sw.Stop()
        Write-Host ("  {0} -> {1} in {2:N0} ms" -f $url, $resp.StatusCode, $sw.Elapsed.TotalMilliseconds)
        if ($resp.StatusCode -ne 200) { throw "Warmup page failed: $url" }
    }
}

function Invoke-WarmupAmazon {
    Write-Banner 'Warmup: amazon.com'
    $cli = $script:CliPath
    # `goto` declares no --args option (only --new-tab), so the LoadOptions belong on the
    # `crawl` calls below; passing them here is rejected as an unknown option.
    Write-Host 'Step 1/3: homepage'
    $r1 = Invoke-Cli -CliArgs @('goto', 'https://www.amazon.com/')
    if ($r1.ExitCode -ne 0) { throw "Warmup failed opening the Amazon homepage (exit $($r1.ExitCode)).`n$($r1.Output)" }
    Write-Host 'Step 2/3: a bestseller listing page'
    $r2 = Invoke-Cli -CliArgs @('goto', 'https://www.amazon.com/Best-Sellers/zgbs')
    if ($r2.ExitCode -ne 0) { throw "Warmup failed opening a listing page (exit $($r2.ExitCode)).`n$($r2.Output)" }
    Write-Host 'Step 3/3: three product pages, sequential'
    foreach ($url in (Get-SeedsFromFile -Path $Seeds -Needed 3)) {
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        $r = Invoke-Cli -CliArgs @('crawl', $url, '--args', $LoadOptions, '-refresh')
        $sw.Stop()
        Write-Host ("  {0} -> exit {1} in {2:N1} s" -f $url, $r.ExitCode, $sw.Elapsed.TotalSeconds)
        if ($r.ExitCode -ne 0) { throw "Amazon warmup page failed: $url (exit $($r.ExitCode)). Aborting instead of hammering the site." }
    }
}

function New-PinnedChannelSession([string] $Channel) {
    # `crawl` has no --channel, so the session's channel is the only way to pin the engine
    # (CrawlSessionBinder copies it into the crawl's config and fails the seed loudly when
    # it cannot be resolved). A unique name per run guarantees the channel is applied
    # instead of reusing a session an earlier run created on a different engine.
    $name = "tf-$Channel-arm-" + (Get-Date -Format 'HHmmss')
    # `open` is also the earliest loud check available: it launches the browser, so a
    # channel the backend cannot resolve fails here with the real error instead of
    # surfacing as 160 failed pages.
    $open = Invoke-Cli -CliArgs @('-s', $name, 'open', '--channel', $Channel, '--headless')
    if ($open.ExitCode -ne 0) {
        throw @"
Could not open a $Channel-pinned session ('$name', exit $($open.ExitCode)).

$($open.Output)

The crawl workers bind to that session's browser, so without it the arm would have to
fall back to the backend's default channel — which is exactly the silent-Chrome case this
arm must not measure. Make sure the $Channel engine is installed and on the backend
classpath (bin/install-non-chromium-browsers.ps1 -Only Moli), then retry.
"@
    }
    Write-Host "  pinned session '$name' -> channel $Channel"
    return $name
}

function Resolve-Jcmd {
    $candidate = (Get-Command jcmd -ErrorAction SilentlyContinue).Source
    if ($candidate) { return $candidate }
    if ($env:JAVA_HOME) {
        $exe = if ($IsWindows -or $env:OS -eq 'Windows_NT') { 'jcmd.exe' } else { 'jcmd' }
        $fallback = Join-Path $env:JAVA_HOME (Join-Path 'bin' $exe)
        if (Test-Path $fallback) { return $fallback }
    }
    return $null
}

function Resolve-Jstat {
    $candidate = (Get-Command jstat -ErrorAction SilentlyContinue).Source
    if ($candidate) { return $candidate }
    if ($env:JAVA_HOME) {
        $exe = if ($IsWindows -or $env:OS -eq 'Windows_NT') { 'jstat.exe' } else { 'jstat' }
        $fallback = Join-Path $env:JAVA_HOME (Join-Path 'bin' $exe)
        if (Test-Path $fallback) { return $fallback }
    }
    return $null
}

function Start-GcSampler([int] $BackendPid, [string] $OutDir, [string] $Label) {
    # JVM GC pause time is not a Windows perf counter: PercentProcessorTime is CPU time, so a JVM
    # that spends its arm in stop-the-world pauses is indistinguishable from one that is working.
    # jstat reads the JVM's hsperfdata counters from outside (no attach, no safepoint, no extra
    # thread in the measured JVM) and prints cumulative YGC/YGCT/FGC/FGCT/CGC/CGCT/GCT plus heap
    # usage every 2 s. One long-lived jstat per arm keeps the sampling cost flat.
    $jstat = Resolve-Jstat
    if ($BackendPid -le 0 -or -not $jstat) {
        if ($BackendPid -gt 0) { Write-Host '  jstat not found; JVM GC sampling skipped' }
        return $null
    }
    $gcPath = Join-Path $OutDir "$Label-gc.txt"
    $gcErr = Join-Path $OutDir "$Label-gc.err"
    Remove-Item -Force $gcPath, $gcErr -ErrorAction SilentlyContinue
    $proc = Start-Process -FilePath $jstat -ArgumentList @('-gc', '-t', "$BackendPid", '2000') -RedirectStandardOutput $gcPath -RedirectStandardError $gcErr -PassThru -WindowStyle Hidden
    return [pscustomobject]@{ Process = $proc; Path = $gcPath; ErrPath = $gcErr; StartedAt = (Get-Date) }
}

function Stop-GcSampler($Sampler) {
    if ($null -eq $Sampler) { return Get-GcStats -Path '' -SpanSeconds 0 }
    $spanSeconds = [math]::Round(((Get-Date) - $Sampler.StartedAt).TotalSeconds, 1)
    $proc = $Sampler.Process
    if ($proc -and -not $proc.HasExited) {
        if ($IsWindows -or $env:OS -eq 'Windows_NT') {
            & taskkill /PID $proc.Id /T /F 2>&1 | Out-Null
        } else {
            Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
        }
    }
    Start-Sleep -Milliseconds 300
    if ($Sampler.ErrPath -and (Test-Path $Sampler.ErrPath) -and (Get-Item $Sampler.ErrPath).Length -eq 0) {
        Remove-Item -Force $Sampler.ErrPath -ErrorAction SilentlyContinue
    }
    return Get-GcStats -Path $Sampler.Path -SpanSeconds $spanSeconds
}

function Get-GcStats([string] $Path, [double] $SpanSeconds = 0) {
    $empty = [pscustomobject]@{
        Samples = 0; SpanSeconds = $SpanSeconds
        YoungCollections = $null; YoungTimeSeconds = $null
        FullCollections = $null; FullTimeSeconds = $null
        ConcurrentCollections = $null; ConcurrentTimeSeconds = $null
        TotalCollections = $null; TotalTimeSeconds = $null
        HeapUsedPeakMiB = $null; HeapUsedLastMiB = $null
        OldUsedPeakMiB = $null; MetaUsedPeakMiB = $null
    }
    if ([string]::IsNullOrWhiteSpace($Path) -or -not (Test-Path $Path)) { return $empty }
    # `jstat -gc -t <pid> <interval>`: one header line, then fixed-width numeric rows. Columns are
    # mapped by header name (JDKs with G1 add CGC/CGCT; Serial/Parallel omit them), never by index.
    $header = $null
    $rows = New-Object System.Collections.Generic.List[object]
    foreach ($line in @(Get-Content -Path $Path -ErrorAction SilentlyContinue)) {
        if ($line -match '\bS0C\b' -and $line -match '\bGCT\b') {
            $header = @($line.Trim() -split '\s+')
            continue
        }
        if ($null -eq $header) { continue }
        $tokens = @($line.Trim() -split '\s+')
        if ($tokens.Count -ne $header.Count) { continue }
        $row = @{}
        for ($i = 0; $i -lt $header.Count; $i++) {
            $val = 0.0
            if ([double]::TryParse($tokens[$i], [System.Globalization.NumberStyles]::Float, [System.Globalization.CultureInfo]::InvariantCulture, [ref] $val)) {
                $row[$header[$i]] = $val
            }
        }
        if ($row.Count -gt 0) { $rows.Add($row) }
    }
    if ($rows.Count -eq 0) { return $empty }
    $first = $rows[0]
    $last = $rows[$rows.Count - 1]
    $delta = {
        param([string] $column)
        if ($first.ContainsKey($column) -and $last.ContainsKey($column)) {
            return [math]::Round([double]$last[$column] - [double]$first[$column], 3)
        }
        return $null
    }
    $young = & $delta 'YGC'; $youngT = & $delta 'YGCT'
    $full = & $delta 'FGC'; $fullT = & $delta 'FGCT'
    $conc = & $delta 'CGC'; $concT = & $delta 'CGCT'
    $totalT = & $delta 'GCT'
    $totalCount = 0
    $hasCount = $false
    foreach ($c in @($young, $full, $conc)) {
        if ($null -ne $c) { $totalCount += [int]$c; $hasCount = $true }
    }
    $heapPeak = 0.0; $oldPeak = 0.0; $metaPeak = 0.0
    foreach ($r in $rows) {
        $heap = 0.0
        foreach ($col in @('S0U', 'S1U', 'EU', 'OU')) { if ($r.ContainsKey($col)) { $heap += [double]$r[$col] } }
        $heapMiB = $heap / 1024
        if ($heapMiB -gt $heapPeak) { $heapPeak = $heapMiB }
        if ($r.ContainsKey('OU') -and ($r['OU'] / 1024) -gt $oldPeak) { $oldPeak = [double]$r['OU'] / 1024 }
        if ($r.ContainsKey('MU') -and ($r['MU'] / 1024) -gt $metaPeak) { $metaPeak = [double]$r['MU'] / 1024 }
    }
    $lastHeap = 0.0
    foreach ($col in @('S0U', 'S1U', 'EU', 'OU')) { if ($last.ContainsKey($col)) { $lastHeap += [double]$last[$col] } }
    return [pscustomobject]@{
        Samples               = $rows.Count
        SpanSeconds           = $SpanSeconds
        YoungCollections      = $young
        YoungTimeSeconds      = $youngT
        FullCollections       = $full
        FullTimeSeconds       = $fullT
        ConcurrentCollections = $conc
        ConcurrentTimeSeconds = $concT
        TotalCollections      = if ($hasCount) { $totalCount } else { $null }
        TotalTimeSeconds      = $totalT
        HeapUsedPeakMiB       = [math]::Round($heapPeak, 1)
        HeapUsedLastMiB       = [math]::Round($lastHeap / 1024, 1)
        OldUsedPeakMiB        = [math]::Round($oldPeak, 1)
        MetaUsedPeakMiB       = [math]::Round($metaPeak, 1)
    }
}

function Get-ServerJvmSystemProperties([int] $ProcessId) {
    # The dev backend is started as `java @<argfile>` and the argfile is removed once the JVM is
    # up, so the process command line exposes neither the -D options nor the program arguments.
    # Reading that command line and concluding "the option was dropped" is a measurement
    # artifact -- jcmd's system-property snapshot is the authoritative readback. Returns $null
    # when no jcmd is available or it refuses to attach.
    $jcmd = Resolve-Jcmd
    if (-not $jcmd) { return $null }
    $text = @(& $jcmd $ProcessId VM.system_properties 2>$null)
    if ($LASTEXITCODE -ne 0 -or $text.Count -eq 0) { return $null }
    $props = @{}
    foreach ($line in $text) {
        $idx = $line.IndexOf('=')
        if ($idx -le 0) { continue }
        # jcmd escapes '=', ':' and '\\' inside a value (e.g. port\=18182).
        $props[$line.Substring(0, $idx)] = ($line.Substring($idx + 1) -replace '\\(.)', '$1')
    }
    return $props
}

function Get-MissingServerOpts {
    # Pure arithmetic of the restart check: which requested options the live JVM does not carry.
    # -D tokens are compared against the jcmd system-property snapshot; everything else against
    # `sun.java.command`, where Spring's program arguments appear.
    param($Properties, [string[]] $Tokens)
    $missing = @()
    foreach ($token in $Tokens) {
        if ($token.StartsWith('-D')) {
            $eq = $token.IndexOf('=')
            $key = if ($eq -gt 2) { $token.Substring(2, $eq - 2) } else { $token.Substring(2) }
            $expected = if ($eq -gt 2) { $token.Substring($eq + 1) } else { '' }
            $actual = $Properties[$key]
            if ($null -eq $actual -or ($expected -and $actual -ne $expected)) {
                $seen = if ($null -eq $actual) { '<absent>' } else { $actual }
                $missing += "$token (jvm: $seen)"
            }
        } elseif (-not ([string]$Properties['sun.java.command'] -like "*$token*")) {
            $missing += "$token (not in sun.java.command)"
        }
    }
    return $missing
}

function Merge-ServerOpts([string] $Opts) {
    # A restart must not drop options the caller already exported (e.g. -Dbrowser4.diagnosis).
    # Java keeps the LAST -D for a key, so the options this run decided on go after the existing
    # ones and win any conflict.
    $existing = @($env:BROWSER4_SERVER_OPTS -split '\s+' | Where-Object { $_ })
    $wanted = @($Opts -split '\s+' | Where-Object { $_ })
    return (@($existing) + @($wanted)) -join ' '
}

function Restart-ServerWithOpts([string] $Opts) {
    $Opts = Merge-ServerOpts -Opts $Opts
    $tokens = @($Opts -split '\s+' | Where-Object { $_ })
    if ($tokens.Count -eq 0) { return }
    $env:BROWSER4_SERVER_OPTS = $Opts
    $stopped = Invoke-Cli -CliArgs @('stop')
    Write-Host "  stop exit $($stopped.ExitCode)"
    $opened = Invoke-Cli -CliArgs @('open', '--headless')
    if ($opened.ExitCode -ne 0) {
        throw "Failed to start the backend with -ServerOpts '$Opts': exit $($opened.ExitCode)`n$($opened.Output)"
    }
    $status = Invoke-Cli -CliArgs @('status')
    if ($status.Output -notmatch 'Server URL:\s*http://[^:/\s]+:(\d+)') {
        throw "Cannot determine the backend port from `status`:`n$($status.Output)"
    }
    $port = [int]$matches[1]
    $listener = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $listener) { throw "No listener on port $port after the backend start." }
    $props = Get-ServerJvmSystemProperties -ProcessId $listener.OwningProcess
    if ($null -eq $props) {
        throw @"
Cannot read the effective options of the backend JVM on port $port (jcmd unavailable or refused).

The backend runs as `java @<argfile>` and the argfile is deleted after startup, so its command
line cannot prove which -D options reached the JVM. Install a JDK that ships jcmd (or point
JAVA_HOME at one) and retry, rather than reporting a diagnostic tier that was never verified.
"@
    }
    $missing = @(Get-MissingServerOpts -Properties $props -Tokens $tokens)
    if ($missing.Count -gt 0) {
        throw @"
The backend JVM on port $port does not carry: $($missing -join ', ').
BROWSER4_SERVER_OPTS was set, so the option was dropped on the way to the JVM (Windows detached
spawn keeps the provider's environment). A run started this way measures the product-default tier,
not the requested one, so it is rejected instead of reported.
"@
    }
    Write-Host "  backend pid $($listener.OwningProcess) on port $port carries the requested options (verified via jcmd)"
}

function Get-TaskTimelineStats(
    [string] $ListOutput) {
    # `swarm list --batch` prints one row per task with its own STARTED/FINISHED wall-clock
    # timestamps. Rebuilding the interval overlap from them gives the concurrency the backend
    # really sustained; the 2 s `processing` sampler cannot tell "the pool never filled" from
    # "the wave finished between two samples". Start rate and median task duration are reported
    # with the peak because throughput under a paced start is start-rate x duration, not the shape.
    $rx = [regex]'(?<started>\d{4}-\d\d-\d\d \d\d:\d\d:\d\d)\s+(?<finished>\d{4}-\d\d-\d\d \d\d:\d\d:\d\d)'
    $rows = New-Object System.Collections.Generic.List[object]
    foreach ($line in ($ListOutput -split "`r?`n")) {
        if ($line -notmatch 'swarm-submit') { continue }
        $m = $rx.Match($line)
        if (-not $m.Success) { continue }
        $started = [datetime]::ParseExact($m.Groups['started'].Value, 'yyyy-MM-dd HH:mm:ss', $null)
        $finished = [datetime]::ParseExact($m.Groups['finished'].Value, 'yyyy-MM-dd HH:mm:ss', $null)
        if ($finished -lt $started) { continue }
        $rows.Add([pscustomobject]@{ started = $started; finished = $finished })
    }
    if ($rows.Count -eq 0) {
        return [pscustomobject]@{ Tasks = 0; Peak = $null; StartRatePerSecond = $null; MedianSeconds = $null }
    }
    # Ends sort before starts at the same timestamp: at second granularity a slot that one task
    # releases and the next acquires in the same second must not be counted twice.
    $events = New-Object System.Collections.Generic.List[object]
    foreach ($r in $rows) {
        $events.Add([pscustomobject]@{ at = $r.started; delta = 1 })
        $events.Add([pscustomobject]@{ at = $r.finished; delta = -1 })
    }
    $live = 0; $peak = 0
    foreach ($e in ($events | Sort-Object at, delta)) {
        $live += $e.delta
        if ($live -gt $peak) { $peak = $live }
    }
    $durations = @($rows | ForEach-Object { ($_.finished - $_.started).TotalSeconds } | Sort-Object)
    $ordered = @($rows | Sort-Object started)
    $startSpan = ($ordered[-1].started - $ordered[0].started).TotalSeconds
    $rate = if ($startSpan -gt 0) { [math]::Round($rows.Count / $startSpan, 2) } else { $null }
    [pscustomobject]@{
        Tasks              = $rows.Count
        Peak               = $peak
        StartRatePerSecond = $rate
        MedianSeconds      = [math]::Round($durations[[int][math]::Floor($durations.Count / 2)], 1)
    }
}

function Get-BatchCounts(
    [string] $ListOutput) {
    # `swarm list --batch` summarises as "Status: 32 total, 32 completed" for a clean batch and
    # "Status: 32 total, 13 failed, 8 processing, 11 queued" while some tasks are still live.
    if ($ListOutput -match 'Status:\s*(\d+)\s+total,\s*(.+)') {
        $total = [int]$matches[1]
        $rest = $matches[2]
        $completed = if ($rest -match '(\d+)\s+completed') { [int]$matches[1] } else { 0 }
        $failed = if ($rest -match '(\d+)\s+failed') { [int]$matches[1] } else { 0 }
        $pending = 0
        foreach ($m in [regex]::Matches($rest, '(\d+)\s+(?:processing|queued|pending)')) {
            $pending += [int]$m.Groups[1].Value
        }
        # Tasks can leave the summary without landing in any named bucket (observed: 160 tracked,
        # 157 completed, 0 failed, 0 pending). Deriving the remainder away is how a lost task
        # becomes a clean report, so it is computed and surfaced instead.
        $unaccounted = $total - $completed - $failed - $pending
        return [pscustomobject]@{
            Total = $total; Completed = $completed; Failed = $failed
            Pending = $pending; Unaccounted = $unaccounted
        }
    }
    return [pscustomobject]@{ Total = $null; Completed = $null; Failed = $null; Pending = $null; Unaccounted = $null }
}

function Get-BackendPid {
    # The E-tier attribution needs the backend JVM's CPU. Resolve the process listening on the
    # backend port once per arm (default 18182; -Server may point elsewhere).
    $port = 18182
    if (-not [string]::IsNullOrWhiteSpace($Server)) {
        try { $u = [Uri]$Server; if ($u.Port -gt 0) { $port = $u.Port } } catch { }
    }
    try {
        $conn = Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction Stop | Select-Object -First 1
        if ($conn) { return [int]$conn.OwningProcess }
    } catch { }
    return 0
}

function Start-MemorySampler([string] $EngineName, [string] $OutDir, [string] $Label, [string] $ProbeUrl = '', [int] $BackendPid = 0) {
    # Engine RSS is sampled only for processes this run owns (command line under .browser4 or the
    # run's output dir), so the user's own Chrome — or a browser left over from another session —
    # cannot inflate the arm. Alongside RSS the same 2 s tick records whole-machine CPU, the
    # backend JVM's CPU and the latency of one HTTP probe against MockSite (only when -ProbeUrl is
    # set), which is what the E-tier bottleneck attribution needs. Sampling runs in a job because
    # a wave blocks on `swarm submit --wait`.
    $samplePath = Join-Path $OutDir "$Label-memory.csv"
    $stopPath = Join-Path $OutDir "$Label-memory.stop"
    Remove-Item -Force $stopPath, $samplePath -ErrorAction SilentlyContinue
    $job = Start-Job -ScriptBlock {
        param($engine, $outDir, $samplePath, $stopPath, $probeUrl, $backendPid)
        $rows = New-Object System.Collections.Generic.List[string]
        $http = $null
        if ($probeUrl) {
            try {
                $http = New-Object System.Net.Http.HttpClient
                $http.Timeout = [TimeSpan]::FromSeconds(5)
            } catch { $http = $null }
        }
        while (-not (Test-Path $stopPath)) {
            $totalProcs = 0; $totalMiB = 0.0
            $rendererProcs = 0; $rendererMiB = 0.0
            $browserProcs = 0; $browserMiB = 0.0
            foreach ($p in @(Get-CimInstance Win32_Process -Filter "Name='$engine'" -ErrorAction SilentlyContinue)) {
                $cmd = $p.CommandLine
                if (-not $cmd) { continue }
                if ($cmd -notlike '*.browser4*' -and $cmd -notlike "*$outDir*") { continue }
                $mb = [double]$p.WorkingSetSize / 1MB
                $totalProcs++; $totalMiB += $mb
                if ($cmd -like '*--type=renderer*') {
                    $rendererProcs++; $rendererMiB += $mb
                } elseif ($cmd -notlike '*--type=*') {
                    # The browser/UI process: no --type switch on the command line.
                    $browserProcs++; $browserMiB += $mb
                }
            }
            $cpuPct = ''
            try {
                $cpu = Get-CimInstance Win32_PerfFormattedData_PerfOS_Processor -Filter "Name='_Total'" -ErrorAction Stop
                if ($null -ne $cpu -and $null -ne $cpu.PercentProcessorTime) { $cpuPct = [int]$cpu.PercentProcessorTime }
            } catch { }
            $backendPct = ''
            if ($backendPid -gt 0) {
                try {
                    $proc = Get-CimInstance Win32_PerfFormattedData_PerfProc_Process -Filter "IDProcess=$backendPid" -ErrorAction Stop
                    if ($proc) { $backendPct = [int]$proc.PercentProcessorTime }
                } catch { }
            }
            $probeMs = ''
            if ($null -ne $http) {
                try {
                    $sw = [System.Diagnostics.Stopwatch]::StartNew()
                    $resp = $http.GetAsync($probeUrl).GetAwaiter().GetResult()
                    $sw.Stop()
                    $ok = $resp.IsSuccessStatusCode
                    $resp.Dispose()
                    if ($ok) { $probeMs = [math]::Round($sw.Elapsed.TotalMilliseconds, 1) }
                } catch { }
            }
            if ($totalProcs -gt 0 -or $cpuPct -ne '' -or $probeMs -ne '') {
                $rows.Add(("{0},{1},{2},{3},{4},{5},{6},{7},{8},{9}" -f (Get-Date -Format 'HH:mm:ss'),
                        $totalProcs, [math]::Round($totalMiB, 1),
                        $rendererProcs, [math]::Round($rendererMiB, 1),
                        $browserProcs, [math]::Round($browserMiB, 1),
                        $cpuPct, $backendPct, $probeMs))
            }
            Start-Sleep -Seconds 2
        }
        if ($null -ne $http) { $http.Dispose() }
        $rows | Set-Content -Path $samplePath -Encoding UTF8
    } -ArgumentList $EngineName, $OutDir, $samplePath, $stopPath, $ProbeUrl, $BackendPid
    return [pscustomobject]@{ Job = $job; StopPath = $stopPath; SamplePath = $samplePath }
}

function Stop-MemorySampler($Sampler) {
    # A sampler that was never started (an engine with no host process) still has to return
    # the empty stats shape: the report reads MemoryPeakMiB unconditionally.
    if ($null -eq $Sampler) { return Get-MemoryStats -SamplePath '' }
    New-Item -ItemType File -Force -Path $Sampler.StopPath | Out-Null
    try { Wait-Job -Job $Sampler.Job -Timeout 30 | Out-Null } catch { }
    Receive-Job -Job $Sampler.Job -ErrorAction SilentlyContinue | Out-Null
    Remove-Job -Job $Sampler.Job -Force -ErrorAction SilentlyContinue
    return Get-MemoryStats -SamplePath $Sampler.SamplePath
}

function Get-MemoryStats([string] $SamplePath) {
    $empty = [pscustomobject]@{
        PeakMiB = $null; AvgMiB = $null; Procs = $null; Samples = 0
        RendererPeakMiB = $null; RendererAvgMiB = $null; RendererProcs = $null
        BrowserPeakMiB = $null; BrowserProcs = $null
        CpuPeakPct = $null; CpuAvgPct = $null
        BackendCpuPeakPct = $null; BackendCpuAvgPct = $null
        MockAvgMs = $null; MockP50Ms = $null; MockP95Ms = $null; MockMaxMs = $null; MockSamples = 0
    }
    if (-not (Test-Path $SamplePath)) { return $empty }
    # time,totalProcs,totalMiB,rendererProcs,rendererMiB,browserProcs,browserMiB,cpuPct,backendCpuPct,mockMs
    $rows = @(Get-Content $SamplePath | Where-Object { $_ -match '^\d' } | ForEach-Object {
            $parts = $_ -split ','
            $cpu = if ($parts.Count -gt 7 -and $parts[7] -ne '') { [double]$parts[7] } else { $null }
            $bcpu = if ($parts.Count -gt 8 -and $parts[8] -ne '') { [double]$parts[8] } else { $null }
            $mock = if ($parts.Count -gt 9 -and $parts[9] -ne '') { [double]$parts[9] } else { $null }
            [pscustomobject]@{
                Procs = [int]$parts[1]; MiB = [double]$parts[2]
                RendererProcs = [int]$parts[3]; RendererMiB = [double]$parts[4]
                BrowserProcs = [int]$parts[5]; BrowserMiB = [double]$parts[6]
                CpuPct = $cpu; BackendCpuPct = $bcpu; MockMs = $mock
            }
        })
    if ($rows.Count -eq 0) { return $empty }
    $rendererRows = @($rows | Where-Object { $_.RendererProcs -gt 0 })
    $cpus = @($rows | ForEach-Object { $_.CpuPct } | Where-Object { $null -ne $_ })
    $bcpus = @($rows | ForEach-Object { $_.BackendCpuPct } | Where-Object { $null -ne $_ })
    $mocks = @($rows | ForEach-Object { $_.MockMs } | Where-Object { $null -ne $_ })
    $sortedMocks = @($mocks | Sort-Object)
    $mockAt = {
        param([double] $q)
        if ($sortedMocks.Count -eq 0) { return $null }
        $idx = [math]::Min($sortedMocks.Count - 1, [int][math]::Floor(($sortedMocks.Count - 1) * $q))
        return [math]::Round([double]$sortedMocks[$idx], 1)
    }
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
        CpuPeakPct      = if ($cpus.Count -gt 0) { ($cpus | Measure-Object -Maximum).Maximum } else { $null }
        CpuAvgPct       = if ($cpus.Count -gt 0) { [math]::Round(($cpus | Measure-Object -Average).Average, 1) } else { $null }
        BackendCpuPeakPct = if ($bcpus.Count -gt 0) { ($bcpus | Measure-Object -Maximum).Maximum } else { $null }
        BackendCpuAvgPct  = if ($bcpus.Count -gt 0) { [math]::Round(($bcpus | Measure-Object -Average).Average, 1) } else { $null }
        MockAvgMs       = if ($mocks.Count -gt 0) { [math]::Round(($mocks | Measure-Object -Average).Average, 1) } else { $null }
        MockP50Ms       = & $mockAt 0.50
        MockP95Ms       = & $mockAt 0.95
        MockMaxMs       = if ($mocks.Count -gt 0) { [math]::Round(($mocks | Measure-Object -Maximum).Maximum, 1) } else { $null }
        MockSamples     = $mocks.Count
    }
}

function Invoke-SwarmArm([string] $Channel, [string[]] $WaveFiles, [string] $OutDir) {
    Write-Banner "$Channel arm: product swarm, requesting $ChromeContexts contexts x $ChromeTabs tabs"
    # ensureSwarmSession reuses an existing session, so a session left over from an earlier
    # run keeps its old contexts/tabs — and a session whose browsers were reaped stays wedged
    # with queued tasks. Close first, then create, so the requested shape is what we measure.
    $closed = Invoke-Cli -CliArgs @('swarm', 'close')
    if ($closed.ExitCode -eq 0) { Write-Host '  closed the previous swarm session' }
    $create = Invoke-Cli -CliArgs @(
        'swarm', 'create',
        '--channel', $Channel,
        '--max-browser-contexts', "$ChromeContexts",
        '--max-open-tabs', "$ChromeTabs",
        '--clear-stale'
    )
    if ($create.ExitCode -ne 0) { throw "swarm create ($Channel) failed (exit $($create.ExitCode)).`n$($create.Output)" }
    Write-Host $create.Output
    $create.Output | Set-Content -Path (Join-Path $OutDir "$Channel-create.txt") -Encoding UTF8

    # The echo is the only place the post-clamp shape is reported. Guessing the requested
    # shape when it cannot be read would hide a moli clamp behind a 4x8 label, so an
    # unreadable echo is a hard failure rather than a silent fallback.
    if ($create.Output -notmatch 'contexts=(\d+),\s*max-tabs=(\d+)') {
        throw @"
Could not read the effective swarm shape from ``swarm create`` (expected 'contexts=<n>, max-tabs=<n>').

$($create.Output)

Refusing to report a throughput number for a topology that was never verified.
"@
    }
    $effectiveContexts = [int]$matches[1]
    $effectiveTabs = [int]$matches[2]
    $inFlight = $effectiveContexts * $effectiveTabs
    if ($effectiveContexts -ne $ChromeContexts -or $effectiveTabs -ne $ChromeTabs) {
        $note = "swarm session ($Channel) came up as $effectiveContexts contexts x $effectiveTabs tabs, not the requested $ChromeContexts x $ChromeTabs."
        if ($StrictShape -or $Channel -eq 'chrome') {
            throw "$note Refusing to measure a different topology."
        }
        # The engine declares its own page ceiling (moli: 1 page per browser process) and the
        # backend clamps to it. The request stays identical across arms; only the effective
        # shape differs, and the report states both so the result is never read as a
        # like-for-like pool.
        Write-Host "  NOTE: $note The engine declares a lower ceiling; measuring the effective shape."
    }

    $waveResults = New-Object System.Collections.Generic.List[object]
    $armWatch = [System.Diagnostics.Stopwatch]::StartNew()
    # A warm-up smaller than the slot count leaves the remaining slots to pay cold start inside the
    # measured wave, so the default (-1) warms exactly one page per effective slot.
    $warmPages = if ($ChromeWarmupPages -lt 0) { [math]::Max($inFlight, 1) } else { $ChromeWarmupPages }
    if ($warmPages -gt 0 -and $WaveFiles.Count -gt 0) {
        # Browser contexts take tens of seconds to start on a fresh session; without a
        # discarded warm-up batch that cost lands in the first measured wave.
        $warmSeeds = @(Get-Content $WaveFiles[0] | Where-Object { $_ } | Select-Object -First $warmPages)
        if ($warmSeeds.Count -gt 0) {
            $warmFile = Join-Path $OutDir "$Channel-warmup.txt"
            $warmSeeds | Set-Content -Path $warmFile -Encoding UTF8
            Write-Banner "$Channel warm-up batch ($($warmSeeds.Count) pages, discarded)"
            $warm = Invoke-Cli -CliArgs @(
                'swarm', 'submit', '--seed-file', $warmFile, '--load-options', $LoadOptions,
                '--batch-id', "tf-$Channel-warmup", '--refresh', '--wait', '--wait-timeout', "$WaitTimeoutSeconds"
            )
            Write-Host ("  warm-up exit {0}" -f $warm.ExitCode)
        }
        $armWatch.Restart()
    }
    # Start after the discarded warm-up so the peak belongs to the measured waves only.
    # The engine's host process name comes from engines.psd1; an arm with none (a
    # WSL-backed engine) is reported without RSS instead of a silent zero.
    $engineName = Get-EngineProcessName -ArmInfo $armInfo -Channel $Channel
    $probeUrl = if ($Site -eq 'mock') { "$($MockBase.TrimEnd('/'))/" } else { '' }
    $backendPid = Get-BackendPid
    $memorySampler = if ($engineName) {
        Start-MemorySampler -EngineName $engineName -OutDir $OutDir -Label "$Channel-wave" -ProbeUrl $probeUrl -BackendPid $backendPid
    } else {
        Write-Warning "[$Channel] no host process to sample (engine runs outside Windows); RSS/CPU are not captured for this arm."
        $null
    }
    $gcSampler = Start-GcSampler -BackendPid $backendPid -OutDir $OutDir -Label "$Channel-wave"
    foreach ($file in $WaveFiles) {
        $name = [System.IO.Path]::GetFileNameWithoutExtension($file)
        $batchId = "tf-$Channel-$name-" + (Get-Date -Format 'HHmmss')
        Write-Banner "$Channel wave $name ($batchId)"
        $submitOut = Join-Path $OutDir ("$Channel-$name-submit.txt")
        $submitArgs = @(
            'swarm', 'submit',
            '--seed-file', $file,
            '--load-options', $LoadOptions,
            '--batch-id', $batchId,
            '--refresh',
            '--wait',
            '--wait-timeout', "$WaitTimeoutSeconds"
        )
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        # `--wait` blocks, so the submit runs as a job: the in-flight count can only be sampled
        # while the wave is actually draining. The echo `swarm create` shape is a label, not proof
        # that the backend really keeps that many pages in flight.
        $swJob = Start-Job -ScriptBlock {
            param($cli, $cliArgs, $outFile)
            & $cli @cliArgs *>&1 | Set-Content -Path $outFile -Encoding UTF8
            return $LASTEXITCODE
        } -ArgumentList $script:CliPath, $submitArgs, $submitOut
        $inFlightSamples = New-Object System.Collections.Generic.List[int]
        $deadline = (Get-Date).AddSeconds($WaitTimeoutSeconds + 120)
        while ((Get-Date) -lt $deadline) {
            $probe = Invoke-Cli -CliArgs @('swarm', 'list', '--batch', $batchId)
            $processing = 0
            foreach ($m in [regex]::Matches($probe.Output, '(\d+)\s+processing')) {
                $processing += [int]$m.Groups[1].Value
            }
            $inFlightSamples.Add($processing)
            if ($swJob.State -ne 'Running') { break }
            Start-Sleep -Seconds 2
        }
        Wait-Job -Job $swJob -Timeout 60 | Out-Null
        $submitExit = Receive-Job -Job $swJob -ErrorAction SilentlyContinue | Select-Object -Last 1
        Remove-Job -Job $swJob -Force -ErrorAction SilentlyContinue
        $sw.Stop()
        $submit = [pscustomobject]@{
            ExitCode = $submitExit
            Output   = (Get-Content -Path $submitOut -Raw -ErrorAction SilentlyContinue)
        }
        $list = Invoke-Cli -CliArgs @('swarm', 'list', '--batch', $batchId)
        $listPath = Join-Path $OutDir ("$Channel-$name-list.txt")
        $list.Output | Set-Content -Path $listPath -Encoding UTF8
        $counts = Get-BatchCounts -ListOutput $list.Output
        $pages = @(Get-Content $file | Where-Object { $_ }).Count
        # The CLI wall clock is quantized by its poll interval; the batch window is measured from
        # the tasks' own timestamps and is the accurate per-wave duration.
        $taskSpan = $null
        if ($list.Output -match 'Batch window \(local\):\s*(\d{4}-\d{2}-\d{2}) (\d{2}:\d{2}:\d{2})\s*->\s*(?:(\d{4}-\d{2}-\d{2})\s+)?(\d{2}:\d{2}:\d{2})') {
            $startText = "$($matches[1]) $($matches[2])"
            $endDate = if ($matches[3]) { $matches[3] } else { $matches[1] }
            $taskSpan = [math]::Round(((Get-Date "$endDate $($matches[4])") - (Get-Date $startText)).TotalSeconds, 1)
        }
        $inFlightPeak = if ($inFlightSamples.Count -gt 0) {
            ($inFlightSamples | Measure-Object -Maximum).Maximum
        } else { $null }
        # The sampler above is advisory; the task timestamps are the record. A wave that never
        # filled the pool is rejected here instead of being reported as an N-way load.
        $timeline = Get-TaskTimelineStats -ListOutput $list.Output
        if ($MinInFlightRatio -gt 0 -and $null -ne $timeline.Peak) {
            $requiredPeak = [math]::Ceiling($inFlight * $MinInFlightRatio)
            if ($timeline.Peak -lt $requiredPeak) {
                $rateText = if ($null -ne $timeline.StartRatePerSecond) { "$($timeline.StartRatePerSecond)/s" } else { 'n/a' }
                throw @"
Wave $name never reached the concurrency its shape declares: peak $($timeline.Peak) of $inFlight requested ($requiredPeak required).

The tasks started at $rateText and each ran a median of $($timeline.MedianSeconds) s, so at most
$($timeline.Peak) pages were ever in flight: the throughput below would be start-rate x page duration,
not an $inFlight-way load. Either the driver pool admitted fewer slots than the session shape declares
(the backend logs ``LoadingWebDriverPool ... every driver slot is taken`` / ``no driver became
available`` in that state), or the session's contexts were still starting when the wave began.

Pass -MinInFlightRatio 0 for a diagnostics-only run that reports the concurrency it actually reached.
"@
            }
        }
        # The status line's own total lags behind the submitted seeds (158/160 and 157/160 were both
        # observed), so a gap measured against that total hides tasks that never registered. The
        # seeded page count is the authoritative denominator.
        $missing = $pages - $counts.Completed - $counts.Failed - $counts.Pending
        if ($null -eq $counts.Unaccounted -or $missing -gt $counts.Unaccounted) {
            $counts.Unaccounted = $missing
        }
        if ($null -eq $counts.Total) {
            throw @"
Could not read the batch summary from ``swarm list --batch $batchId`` (expected 'Status: <n> total, ...').

$($list.Output)

Refusing to report a throughput number for a batch whose outcome was never verified.
"@
        }
        if ($counts.Unaccounted -ne 0) {
            if (-not $AllowMissing) {
                throw @"
Batch $batchId has $($counts.Unaccounted) task(s) that are neither completed, failed nor pending
(Status: $($counts.Total) total, $($counts.Completed) completed, $($counts.Failed) failed, $($counts.Pending) pending).

$($list.Output)

A batch with unaccounted tasks cannot be reported as a throughput measurement; the task list is $listPath.
Pass -AllowMissing only for diagnostics: the run is then reported as DEGRADED and the throughput
is computed from the pages that actually registered.
"@
            }
            Write-Warning "Batch $batchId is DEGRADED: $($counts.Unaccounted) seeded page(s) never registered (-AllowMissing)."
        }
        Write-Host ("  submit exit {0}, wall clock {1:N1} s, task span {2} s, in-flight peak {3} (sampled) / {4} (task timestamps, of {5}), starts {6}/s, median task {7} s, completed {8} failed {9} pending {10}" -f `
                $submit.ExitCode, $sw.Elapsed.TotalSeconds, $taskSpan, $inFlightPeak, $timeline.Peak, $inFlight, $timeline.StartRatePerSecond, $timeline.MedianSeconds, $counts.Completed, $counts.Failed, $counts.Pending)
        $waveResults.Add([ordered]@{
                arm = $Channel; wave = $name; batchId = $batchId; pages = $pages
                submitExitCode = $submit.ExitCode
                completed = $counts.Completed; failed = $counts.Failed; pending = $counts.Pending
                unaccounted = $counts.Unaccounted
                inFlightPeak = $inFlightPeak; taskSpanSeconds = $taskSpan
                timelinePeak = $timeline.Peak; startRatePerSecond = $timeline.StartRatePerSecond
                medianTaskSeconds = $timeline.MedianSeconds
                wallClockSeconds = [math]::Round($sw.Elapsed.TotalSeconds, 1)
                listLog = $listPath
            })
    }
    $armWatch.Stop()
    $memory = Stop-MemorySampler $memorySampler
    $gc = Stop-GcSampler $gcSampler

    $completed = 0; $failed = 0; $pending = 0; $unaccounted = 0
    $taskSpanSeconds = 0.0; $inFlightPeak = 0; $timelinePeak = 0
    $startRates = New-Object System.Collections.Generic.List[double]
    $medianTasks = New-Object System.Collections.Generic.List[double]
    foreach ($w in $waveResults) {
        if ($null -ne $w.completed) { $completed += $w.completed }
        if ($null -ne $w.failed) { $failed += $w.failed }
        if ($null -ne $w.pending) { $pending += $w.pending }
        if ($null -ne $w.unaccounted) { $unaccounted += $w.unaccounted }
        if ($null -ne $w.taskSpanSeconds) { $taskSpanSeconds += $w.taskSpanSeconds }
        if ($null -ne $w.inFlightPeak -and $w.inFlightPeak -gt $inFlightPeak) { $inFlightPeak = $w.inFlightPeak }
        if ($null -ne $w.timelinePeak -and $w.timelinePeak -gt $timelinePeak) { $timelinePeak = $w.timelinePeak }
        if ($null -ne $w.startRatePerSecond) { $startRates.Add($w.startRatePerSecond) }
        if ($null -ne $w.medianTaskSeconds) { $medianTasks.Add($w.medianTaskSeconds) }
    }
    return [pscustomobject]@{
        Channel = $Channel
        RequestedContexts = $ChromeContexts; RequestedTabs = $ChromeTabs
        EffectiveContexts = $effectiveContexts; EffectiveTabs = $effectiveTabs
        EffectiveInFlight = $inFlight
        ShapesMatch = ($effectiveContexts -eq $ChromeContexts -and $effectiveTabs -eq $ChromeTabs)
        Waves = $waveResults.ToArray()
        Completed = $completed; Failed = $failed; Pending = $pending; Unaccounted = $unaccounted
        WallClockSeconds = [math]::Round($armWatch.Elapsed.TotalSeconds, 1)
        TaskSpanSeconds = [math]::Round($taskSpanSeconds, 1); InFlightPeak = $inFlightPeak
        TimelinePeak = $timelinePeak
        StartRatePerSecond = if ($startRates.Count -gt 0) { [math]::Round(($startRates | Measure-Object -Average).Average, 2) } else { $null }
        MedianTaskSeconds = if ($medianTasks.Count -gt 0) { ($medianTasks | Measure-Object -Maximum).Maximum } else { $null }
        MemoryPeakMiB = $memory.PeakMiB; MemoryAvgMiB = $memory.AvgMiB
        MemoryProcs = $memory.Procs; MemorySamples = $memory.Samples
        RendererPeakMiB = $memory.RendererPeakMiB; RendererAvgMiB = $memory.RendererAvgMiB
        RendererProcs = $memory.RendererProcs
        BrowserPeakMiB = $memory.BrowserPeakMiB; BrowserProcs = $memory.BrowserProcs
        CpuPeakPct = $memory.CpuPeakPct; CpuAvgPct = $memory.CpuAvgPct
        BackendCpuPeakPct = $memory.BackendCpuPeakPct; BackendCpuAvgPct = $memory.BackendCpuAvgPct
        MockLatencyAvgMs = $memory.MockAvgMs; MockLatencyP50Ms = $memory.MockP50Ms
        MockLatencyP95Ms = $memory.MockP95Ms; MockLatencyMaxMs = $memory.MockMaxMs
        MockLatencySamples = $memory.MockSamples
        GcSamples = $gc.Samples; GcSpanSeconds = $gc.SpanSeconds
        GcYoungCollections = $gc.YoungCollections; GcYoungTimeSeconds = $gc.YoungTimeSeconds
        GcFullCollections = $gc.FullCollections; GcFullTimeSeconds = $gc.FullTimeSeconds
        GcConcurrentCollections = $gc.ConcurrentCollections; GcConcurrentTimeSeconds = $gc.ConcurrentTimeSeconds
        GcTotalCollections = $gc.TotalCollections; GcTotalTimeSeconds = $gc.TotalTimeSeconds
        GcHeapUsedPeakMiB = $gc.HeapUsedPeakMiB; GcHeapUsedLastMiB = $gc.HeapUsedLastMiB
        GcOldUsedPeakMiB = $gc.OldUsedPeakMiB; GcMetaUsedPeakMiB = $gc.MetaUsedPeakMiB
    }
}

function Invoke-MoliArm([string[]] $Seeds, [string] $OutDir) {
    Write-Banner "moli arm: $Concurrency crawl processes"
    $sessionName = New-PinnedChannelSession -Channel 'moli'
    $logDir = Join-Path $OutDir 'worker-logs'
    New-Item -ItemType Directory -Force -Path $logDir | Out-Null

    $chunks = @{}
    for ($worker = 0; $worker -lt $Concurrency; $worker++) {
        $slice = @()
        for ($i = $worker; $i -lt $Seeds.Count; $i += $Concurrency) { $slice += $Seeds[$i] }
        $chunks[$worker] = $slice
    }

    $script:CliForWorkers = $script:CliPath
    $script:LoadOptionsForWorkers = $LoadOptions
    $script:ServerForWorkers = $Server
    $script:SessionForWorkers = $sessionName
    $armWatch = [System.Diagnostics.Stopwatch]::StartNew()
    $jobs = @()
    for ($worker = 0; $worker -lt $Concurrency; $worker++) {
        $urls = $chunks[$worker]
        $log = Join-Path $logDir ("worker-{0:D2}.log" -f $worker)
        $jobs += Start-Job -ScriptBlock {
            param($Cli, $Urls, $LoadOptions, $Log, $Server, $Session)
            $serverArgs = if ([string]::IsNullOrWhiteSpace($Server)) { @() } else { @('--server', $Server) }
            $results = @()
            foreach ($url in $Urls) {
                $sw = [System.Diagnostics.Stopwatch]::StartNew()
                $out = & pwsh -NoProfile -File $Cli @serverArgs crawl $url --session $Session --args $LoadOptions 2>&1
                $code = $LASTEXITCODE
                $sw.Stop()
                $line = "{0} exit={1} seconds={2:N1}" -f $url, $code, $sw.Elapsed.TotalSeconds
                Add-Content -Path $Log -Value $line
                $results += [pscustomobject]@{ url = $url; exitCode = $code; seconds = [math]::Round($sw.Elapsed.TotalSeconds, 1) }
            }
            return $results
        } -ArgumentList $script:CliForWorkers, $urls, $script:LoadOptionsForWorkers, $log, $script:ServerForWorkers, $script:SessionForWorkers
    }
    $all = @()
    foreach ($job in $jobs) {
        $r = Receive-Job -Job $job -Wait -AutoRemoveJob
        $all += @($r)
    }
    $armWatch.Stop()

    $ok = @($all | Where-Object { $_.exitCode -eq 0 }).Count
    $failed = @($all | Where-Object { $_.exitCode -ne 0 }).Count
    Write-Host ("  workers done: {0} ok, {1} failed, wall clock {2:N1} s" -f $ok, $failed, $armWatch.Elapsed.TotalSeconds)
    return [pscustomobject]@{
        Pages = $all; Success = $ok; Failed = $failed
        Channel = 'moli'; Session = $sessionName
        WallClockSeconds = [math]::Round($armWatch.Elapsed.TotalSeconds, 1)
        LogDir = $logDir
    }
}

function Start-CdpInstances([string] $Kind, [int] $Count, [string] $OutDir) {
    $binary = if ($Kind -eq 'chrome') {
        if (-not $script:ChromeBinary) { throw 'Chrome binary not resolved' }
        $script:ChromeBinary
    } else {
        (Get-Command moli -ErrorAction Stop).Source
    }
    $instances = New-Object System.Collections.Generic.List[object]
    for ($i = 0; $i -lt $Count; $i++) {
        $port = Get-FreePort
        $profile = Join-Path $OutDir ("$Kind-profiles/browser-{0:D2}" -f $i)
        New-Item -ItemType Directory -Force -Path $profile | Out-Null
        if ($Kind -eq 'chrome') {
            # Same engine settings the swarm session would use, so the only difference
            # against the moli arm is the browser itself.
            $argv = @(
                '--headless=new', "--remote-debugging-port=$port", "--user-data-dir=$profile",
                '--no-first-run', '--no-default-browser-check', '--disable-gpu',
                '--disable-background-timer-throttling', 'about:blank'
            )
            $proc = Start-Process -FilePath $binary -ArgumentList $argv -PassThru -WindowStyle Hidden
        } else {
            $argv = @('serve', '--host', '127.0.0.1', '--port', "$port", '--profile-dir', $profile)
            # moli blocks private addresses by default; the MockSite fixtures are on localhost.
            $previous = $env:MOLI_BLOCK_PRIVATE_NETWORKS
            $env:MOLI_BLOCK_PRIVATE_NETWORKS = 'false'
            $proc = Start-Process -FilePath $binary -ArgumentList $argv -PassThru -WindowStyle Hidden
            $env:MOLI_BLOCK_PRIVATE_NETWORKS = $previous
        }
        $version = Wait-CdpReady -Port $port -Seconds 90
        $instances.Add([pscustomobject]@{
                index = $i; port = $port; pid = $proc.Id
                ws = $version.webSocketDebuggerUrl; profile = $profile
            })
        Write-Host ("  {0} browser {1}: port {2}, pid {3}" -f $Kind, $i, $port, $proc.Id)
    }
    return $instances.ToArray()
}

function Resolve-ChromeBinary {
    if (-not [string]::IsNullOrWhiteSpace($ChromePath)) {
        if (-not (Test-Path $ChromePath)) { throw "Chrome binary not found: $ChromePath" }
        return $ChromePath
    }
    $candidates = @(
        "$env:PROGRAMFILES\Google\Chrome\Application\chrome.exe",
        "${env:PROGRAMFILES(X86)}\Google\Chrome\Application\chrome.exe",
        "$env:LOCALAPPDATA\Google\Chrome\Application\chrome.exe",
        '/usr/bin/google-chrome', '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
    )
    foreach ($c in $candidates) { if ($c -and (Test-Path $c)) { return $c } }
    throw 'Chrome binary not found; pass -ChromePath.'
}

function Stop-MoliInstances($Instances) {
    foreach ($instance in $Instances) {
        if ($IsWindows -or $env:OS -eq 'Windows_NT') {
            & taskkill /PID $instance.pid /T /F 2>&1 | Out-Null
        } else {
            Stop-Process -Id $instance.pid -Force -ErrorAction SilentlyContinue
        }
    }
}

# Driven in a child job so all configured browsers load concurrently: with four
# browsers of eight tabs each, in-flight is 32, the same shape as Chrome's 4x8.
$script:MoliTabWorker = {
    param($Index, $WsUrl, $Port, $Seeds, $HtmlDir, $TimeoutSeconds, $LibPath, $ScrollWaitMs)
    . $LibPath
    $browserSocket = Open-CdpSocket -WebSocketUrl $WsUrl
    $targets = @()
    foreach ($seed in $Seeds) {
        $t = Invoke-Cdp -Socket $browserSocket -Method 'Target.createTarget' -Params @{ url = 'about:blank' }
        $targets += $t.result.targetId
    }
    $pages = @()
    for ($n = 0; $n -lt $Seeds.Count; $n++) {
        $sock = Open-CdpSocket -WebSocketUrl ("ws://127.0.0.1:$Port/devtools/page/" + $targets[$n])
        Send-CdpNoReply -Socket $sock -Method 'Page.enable'
        $pages += [pscustomobject]@{
            url = $Seeds[$n]; target = $targets[$n]; socket = $sock
            watch = [System.Diagnostics.Stopwatch]::StartNew()
            loaded = $false; ok = $false; seconds = $null; bytes = 0; error = ''
        }
    }
    foreach ($page in $pages) {
        Send-CdpNoReply -Socket $page.socket -Method 'Page.navigate' -Params @{ url = $page.url }
    }

    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        $pending = @($pages | Where-Object { -not $_.loaded })
        if ($pending.Count -eq 0) { break }
        foreach ($page in $pending) {
            try {
                $resp = Invoke-Cdp -Socket $page.socket -Method 'Runtime.evaluate' -Params @{
                    # Body length plus the product title, not document.readyState: `complete`
                    # waits for third-party fonts/images, which measures the CDN rather than
                    # the engine and penalises whichever browser actually fetches them.
                    expression    = '(document.body ? document.body.innerText.length : -1) + ":" + (document.querySelector("#productTitle") ? document.querySelector("#productTitle").innerText.length : 0)'
                    returnByValue = $true
                } -ResponseTimeoutMs 5000
                $value = [string]$resp.result.result.value
                if ($value -match '^(\d+):(\d+)$' -and [int]$matches[1] -gt 0 -and [int]$matches[2] -gt 0) {
                    $page.loaded = $true
                    $page.watch.Stop()
                    $page.seconds = [math]::Round($page.watch.Elapsed.TotalSeconds, 2)
                    # Exactly one scroll down, then let lazy content settle before capture.
                    Send-CdpNoReply -Socket $page.socket -Method 'Runtime.evaluate' -Params @{ expression = 'window.scrollBy(0, window.innerHeight)' }
                    Start-Sleep -Milliseconds $ScrollWaitMs
                    $doc = Invoke-Cdp -Socket $page.socket -Method 'DOM.getDocument' -Params @{ depth = 0 } -ResponseTimeoutMs 15000
                    $html = Invoke-Cdp -Socket $page.socket -Method 'DOM.getOuterHTML' -Params @{ nodeId = $doc.result.root.nodeId } -ResponseTimeoutMs 90000
                    $file = Join-Path $HtmlDir ("browser-{0:D2}-{1}.html" -f $Index, $page.target)
                    [System.IO.File]::WriteAllText($file, $html.result.outerHTML, [System.Text.Encoding]::UTF8)
                    $page.bytes = (Get-Item $file).Length
                    $page.ok = $page.bytes -gt 0
                }
            } catch {
                $page.error = $_.Exception.Message
            }
        }
        Start-Sleep -Milliseconds 150
    }
    foreach ($page in @($pages | Where-Object { -not $_.loaded })) { $page.watch.Stop() }

    foreach ($page in $pages) {
        try { $page.socket.Dispose() } catch { }
    }
    foreach ($tid in $targets) {
        try { Invoke-Cdp -Socket $browserSocket -Method 'Target.closeTarget' -Params @{ targetId = $tid } | Out-Null } catch { }
    }
    try { $browserSocket.Dispose() } catch { }

    return @($pages | ForEach-Object {
            [pscustomobject]@{ url = $_.url; ok = $_.ok; seconds = $_.seconds; bytes = $_.bytes; error = $_.error }
        })
}

function Invoke-CdpTabsArm([string] $Kind, [int] $Browsers, [int] $Tabs, [string[]] $WaveFiles, [string] $OutDir) {
    Write-Banner "$Kind arm: $Browsers browsers x $Tabs parallel tabs"
    $instances = Start-CdpInstances -Kind $Kind -Count $Browsers -OutDir $OutDir
    $htmlDir = Join-Path $OutDir "html-$Kind"
    New-Item -ItemType Directory -Force -Path $htmlDir | Out-Null

    $waveResults = New-Object System.Collections.Generic.List[object]
    $allPages = New-Object System.Collections.Generic.List[object]
    $armWatch = [System.Diagnostics.Stopwatch]::StartNew()
    $rss = @()
    try {
        foreach ($file in $WaveFiles) {
            $name = [System.IO.Path]::GetFileNameWithoutExtension($file)
            $seeds = @(Get-Content $file | Where-Object { $_ })
            Write-Banner "$Kind wave $name ($($seeds.Count) seeds)"
            $sw = [System.Diagnostics.Stopwatch]::StartNew()
            $jobs = @()
            for ($b = 0; $b -lt $Browsers; $b++) {
                $slice = @()
                for ($i = $b; $i -lt $seeds.Count; $i += $Browsers) { $slice += $seeds[$i] }
                $jobs += Start-Job -ScriptBlock $script:MoliTabWorker -ArgumentList @(
                    $b, $instances[$b].ws, $instances[$b].port, $slice, $htmlDir, $PageTimeoutSeconds, $script:MoliCdpLib, 500
                )
            }
            $wavePages = @()
            foreach ($job in $jobs) { $wavePages += @(Receive-Job -Job $job -Wait -AutoRemoveJob) }
            $sw.Stop()
            $ok = @($wavePages | Where-Object { $_.ok }).Count
            $failed = @($wavePages | Where-Object { -not $_.ok }).Count
            Write-Host ("  wave {0}: {1} ok, {2} failed, wall clock {3:N1} s" -f $name, $ok, $failed, $sw.Elapsed.TotalSeconds)
            $allPages.AddRange([object[]]@($wavePages))
            $waveResults.Add([ordered]@{
                    wave = $name; pages = $wavePages.Count; ok = $ok; failed = $failed
                    wallClockSeconds = [math]::Round($sw.Elapsed.TotalSeconds, 1)
                })
        }
    } finally {
        $armWatch.Stop()
        $rss = @(foreach ($instance in $instances) { Get-TreeRssMiB -RootPid $instance.pid })
        Stop-MoliInstances -Instances $instances
    }

    $ok = @($allPages | Where-Object { $_.ok }).Count
    $failed = @($allPages | Where-Object { -not $_.ok }).Count
    Write-Host ("  arm done: {0} ok, {1} failed, wall clock {2:N1} s" -f $ok, $failed, $armWatch.Elapsed.TotalSeconds)
    return [pscustomobject]@{
        topology         = 'parallel-tabs'
        browsers         = $Browsers
        tabsPerBrowser   = $Tabs
        Pages            = $allPages.ToArray()
        Success          = $ok
        Failed           = $failed
        Waves            = $waveResults.ToArray()
        WallClockSeconds = [math]::Round($armWatch.Elapsed.TotalSeconds, 1)
        HtmlDir          = $htmlDir
        RssMiB           = $rss
    }
}

function Get-ArmTopology([string] $Channel) {
    # The product path is the default for every arm. The two diagnostic topologies are
    # chrome/moli only: they bypass `swarm` to isolate engine capacity from product behaviour.
    if ($Channel -eq 'chrome' -and $ChromeTopology -eq 'cdp-tabs') { return 'cdp-tabs' }
    if ($Channel -eq 'moli' -and $MoliTopology -eq 'parallel-tabs') { return 'parallel-tabs' }
    if ($Channel -eq 'moli' -and $MoliTopology -eq 'processes') { return 'processes' }
    return 'swarm'
}

try {
    $script:CliPath = Resolve-Cli
    $script:MoliCdpLib = Join-Path $PSScriptRoot 'moli-cdp.ps1'
    if ($Concurrency -lt 1) { throw '-Concurrency must be >= 1' }
    if ($Waves -lt 1) { throw '-Waves must be >= 1' }
    if (($Concurrency * $Waves) -lt $Pages) { throw "-Concurrency * -Waves ($($Concurrency * $Waves)) must cover -Pages ($Pages)" }
    if ($MoliTopology -eq 'parallel-tabs' -and ($MoliBrowsers * $MoliTabsPerBrowser) -lt $Concurrency) {
        throw "-MoliBrowsers * -MoliTabsPerBrowser ($($MoliBrowsers * $MoliTabsPerBrowser)) must cover -Concurrency ($Concurrency)"
    }

    # ---- arms -------------------------------------------------------------
    # `pwsh -File ... -Arms chrome,moli` binds the whole text as one value, so split
    # on commas; 'both' stays the legacy shorthand for chrome,moli.
    $Arms = @($Arms | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ -and $_ -ne 'both' })
    $Arms = @($Arms | Select-Object -Unique)
    if ($Arms.Count -eq 0) { $Arms = @('chrome', 'moli') }
    $enginesPath = Join-Path $PSScriptRoot 'engines.psd1'
    if (-not (Test-Path $enginesPath)) {
        Write-Warning "Engine descriptors not found next to this script: $enginesPath. Every arm runs as a generic Chromium channel with no server properties."
    }
    $engines = if (Test-Path $enginesPath) { Import-PowerShellDataFile -Path $enginesPath } else { @{} }
    # The first requested arm is the control of this invocation: if it is missing the run
    # has nothing to compare against, so its absence is fatal (except in -DryRun).
    $armResolution = Resolve-ComparisonArms -Engines $engines -ArmOrder $Arms -Baseline $Arms[0] -StrictArms:$StrictArms -DryRun:$DryRun
    $armInfo = $armResolution.ArmInfo
    $runArms = @($armResolution.Runnable)
    $runsOrder = @($runArms)
    if ($ArmOrder) {
        if ($ArmOrder -notmatch '^(?<arm>[A-Za-z0-9_-]+)-first$') {
            throw "-ArmOrder '$ArmOrder' must be '<arm>-first', e.g. moli-first."
        }
        $firstArm = $matches['arm']
        if ($runArms -notcontains $firstArm) {
            throw "-ArmOrder names '$firstArm', which is not a runnable arm ($($runArms -join ', '))."
        }
        $runsOrder = @($firstArm) + @($runArms | Where-Object { $_ -ne $firstArm })
    }
    $nonChromeArms = @($runArms | Where-Object { $_ -ne 'chrome' })
    if ($runArms -notcontains 'chrome') {
        Write-Warning 'The chrome baseline is not in this run; the throughput numbers have no Chromium control.'
    }

    if ([string]::IsNullOrWhiteSpace($Out)) {
        $Out = Join-Path $RepoRoot ('target/throughput/' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
    } elseif (-not [System.IO.Path]::IsPathRooted($Out)) {
        $Out = Join-Path $RepoRoot $Out
    }
    $Out = [System.IO.Path]::GetFullPath($Out)
    New-Item -ItemType Directory -Force -Path $Out | Out-Null

    Write-Host "Swarm throughput comparison -> $Out"
    Write-Host "arms=$($runArms -join ',') site=$Site pages=$Pages concurrency=$Concurrency waves=$Waves"
    Write-Host "chrome: $ChromeContexts contexts x $ChromeTabs tabs = $($ChromeContexts * $ChromeTabs) pages in flight"
    foreach ($channel in $Arms) {
        $info = $armInfo[$channel]
        $state = if ($info.skipped) { 'SKIP' } else { 'run ' }
        $binary = if ($info.binaryCommand) { $info.binaryCommand } else { 'launcher' }
        Write-Host ("  {0,-12} {1} kind={2,-10} binary={3,-10} caps={4}" -f $info.id, $state, $info.kind, $binary, (Format-Capabilities $info.capabilities))
        if ($info.skipReason) { Write-Host ("  {0,-12}      skipped: {1}" -f '', $info.skipReason) }
    }

    $freeMemMiB = if ($IsWindows -or $env:OS -eq 'Windows_NT') {
        [math]::Round((Get-CimInstance Win32_OperatingSystem).FreePhysicalMemory / 1024)
    } else { $null }
    $neededMiB = if ($MoliTopology -eq 'processes') { 10240 } else { 4096 }
    if (-not $DryRun -and $null -ne $freeMemMiB -and $freeMemMiB -lt $neededMiB -and $nonChromeArms.Count -gt 0) {
        throw "Only $freeMemMiB MiB free; the non-Chromium arm(s) $($nonChromeArms -join ', ') need roughly $([math]::Round($neededMiB / 1024, 1)) GB with this topology. Free memory first."
    }

    $seedUrls = @()
    if ($DryRun) {
        # A dry run must not depend on a running site or a prepared seed file.
        $fetched = @()
        try {
            $fetched = if ($Site -eq 'mock') { @(Get-SeedsFromMockSite -Needed $Pages) } else { @(Get-SeedsFromFile -Path $Seeds -Needed $Pages) }
        } catch {
            Write-Host "Dry run: seed source unavailable ($($_.Exception.Message)); using placeholders."
        }
        if ($fetched.Count -ge $Pages) {
            $seedUrls = $fetched
        } else {
            $prefix = if ($Site -eq 'mock') { "$MockBase/ec/dp/DRYRUN" } elseif ($Site -eq 'custom') { 'https://example.invalid/custom/DRYRUN' } else { 'https://www.amazon.com/dp/DRYRUN' }
            $placeholder = New-Object System.Collections.Generic.List[string]
            for ($n = 1; $n -le $Pages; $n++) { $placeholder.Add("$prefix$n") }
            $seedUrls = $placeholder.ToArray()
        }
    } elseif ($Site -eq 'mock') {
        $seedUrls = @(Get-SeedsFromMockSite -Needed $Pages)
    } else {
        $seedUrls = @(Get-SeedsFromFile -Path $Seeds -Needed $Pages)
    }
    $waveFiles = New-WaveFiles -AllSeeds $seedUrls -Dir $Out -PerWave $Concurrency
    Write-Host "seeds: $($seedUrls.Count) unique, $($waveFiles.Count) wave file(s)"

    # The default -ServerOpts comes from the arms' engines.psd1 descriptors (moli declares the
    # private-network switch). A chrome-only run keeps its backend untouched unless the caller
    # bound the parameter; `$PSBoundParameters` is the only way to tell an explicit
    # `-ServerOpts ''` (no restart) from the computed default.
    $armServerProps = @()
    foreach ($channel in $runArms) { $armServerProps += $armInfo[$channel].mvnProps }
    $armServerProps = @($armServerProps | Select-Object -Unique)
    $effectiveServerOpts = if ($PSBoundParameters.ContainsKey('ServerOpts')) {
        $ServerOpts
    } elseif ($armServerProps.Count -gt 0) {
        ($armServerProps -join ' ')
    } else { '' }

    if ($DryRun) {
        Write-Banner 'Dry run'
        Write-Host "CLI: $script:CliPath"
        Write-Host "data dir (HTML count): $(Resolve-DataDir)"
        Write-Host "server opts: $(if ($effectiveServerOpts) { $effectiveServerOpts } else { '(none - the running backend is kept)' })"
        $i = 1
        foreach ($f in $waveFiles) { Write-Host ("  wave {0}: {1} ({2} urls)" -f $i, $f, @(Get-Content $f).Count); $i++ }
        Write-Host "load options: $LoadOptions"
        foreach ($channel in $runsOrder) {
            switch (Get-ArmTopology -Channel $channel) {
                'parallel-tabs' {
                    $browsers = if ($channel -eq 'moli') { $MoliBrowsers } else { $ChromeContexts }
                    $tabs = if ($channel -eq 'moli') { $MoliTabsPerBrowser } else { $ChromeTabs }
                    Write-Host "${channel}: $browsers browsers x $tabs parallel tabs = $($browsers * $tabs) in flight (HTML goes to $Out/html-$channel)"
                }
                'cdp-tabs' {
                    Write-Host "${channel}: $ChromeContexts browsers x $ChromeTabs parallel tabs = $($ChromeContexts * $ChromeTabs) in flight (HTML goes to $Out/html-$channel)"
                }
                'processes' {
                    Write-Host "${channel}: $Concurrency crawl processes"
                }
                default {
                    Write-Host "${channel}: product swarm $ChromeContexts x $ChromeTabs; effective shape is whatever the engine declares"
                }
            }
        }
        Write-Host "warmup: $(if ($SkipWarmup) { 'skipped' } else { 'enabled' })"
        Write-Host 'No browser was started.'
        return
    }

    # A diagnostic tier only means something if the JVM actually received the switches; the
    # restart helper reads them back from the live JVM and fails loudly when they are missing.
    if ($effectiveServerOpts) { Restart-ServerWithOpts -Opts $effectiveServerOpts }

    # Release the channel-scoped pool through the official path first; only then reap what is
    # left. Killing browsers while the backend still owns a session leaves it holding dead
    # drivers, which is how a later arm ends up failing with "JavaScript is not injected".
    $closedUpfront = Invoke-Cli -CliArgs @('swarm', 'close')
    if ($closedUpfront.ExitCode -eq 0) { Write-Host '  closed the previous swarm session' }
    Stop-StaleBrowsers
    $dataDir = Resolve-DataDir
    $htmlBefore = Get-HtmlFileCount -Root $dataDir
    Write-Host "HTML files before: $(if ($null -eq $htmlBefore) { 'unknown (data dir missing)' } else { $htmlBefore })"

    if (-not $SkipWarmup) {
        if ($Site -eq 'mock') { Invoke-WarmupMock }
        elseif ($Site -eq 'amazon') { Invoke-WarmupAmazon }
        else { Write-Host 'custom site: no site-specific warmup (pass -SkipWarmup to silence)' }
    }

    $report = [ordered]@{
        startedAt = (Get-Date).ToString('o')
        site = $Site
        seedSource = if ($Site -eq 'custom') { $Seeds } else { $null }
        pages = $Pages
        concurrency = $Concurrency
        waves = $Waves
        moliTopology = $MoliTopology
        loadOptions = $LoadOptions
        serverOpts = $effectiveServerOpts
        provenance = Get-Provenance
        dataDir = $dataDir
        htmlFilesBefore = $htmlBefore
        baseline = if ($runArms -contains 'chrome') { 'chrome' } else { $runArms[0] }
        armOrder = @($runsOrder)
        arms = [ordered]@{}
        # Legacy per-arm keys: older reports and notes read .chrome / .moli.
        chrome = $null
        moli = $null
    }

    # What each arm is actually doing, recorded next to its numbers so requested and
    # effective shapes are never confused in the report.
    $armDisplay = @{}
    foreach ($currentArm in $runsOrder) {
        $topology = Get-ArmTopology -Channel $currentArm
        switch ($topology) {
            'cdp-tabs' {
                $script:ChromeBinary = Resolve-ChromeBinary
                $armResult = Invoke-CdpTabsArm -Kind $currentArm -Browsers $ChromeContexts -Tabs $ChromeTabs -WaveFiles $waveFiles -OutDir $Out
                $armDisplay[$currentArm] = [ordered]@{
                    label    = "$currentArm (CDP tabs, not the product path)"
                    shape    = "$ChromeContexts browsers x $ChromeTabs tabs"
                    inFlight = $ChromeContexts * $ChromeTabs
                    ok       = $armResult.Success
                    okSuffix = '/ ' + $Pages + ' ok'
                }
            }
            'parallel-tabs' {
                $armResult = Invoke-CdpTabsArm -Kind $currentArm -Browsers $MoliBrowsers -Tabs $MoliTabsPerBrowser -WaveFiles $waveFiles -OutDir $Out
                $armDisplay[$currentArm] = [ordered]@{
                    label    = "$currentArm (CDP tabs, not the product path)"
                    shape    = "$MoliBrowsers browsers x $MoliTabsPerBrowser tabs"
                    inFlight = $MoliBrowsers * $MoliTabsPerBrowser
                    ok       = $armResult.Success
                    okSuffix = '/ ' + $Pages + ' ok'
                }
            }
            'processes' {
                $armResult = Invoke-MoliArm -Seeds $seedUrls -OutDir $Out
                $armDisplay[$currentArm] = [ordered]@{
                    label    = "$currentArm (crawl processes)"
                    shape    = "$Concurrency crawl processes"
                    inFlight = $Concurrency
                    ok       = $armResult.Success
                    okSuffix = '/ ' + $Pages + ' ok'
                }
            }
            default {
                $armResult = Invoke-SwarmArm -Channel $currentArm -WaveFiles $waveFiles -OutDir $Out
                $requested = "$ChromeContexts x $ChromeTabs"
                $armDisplay[$currentArm] = [ordered]@{
                    label    = "$currentArm (product swarm)"
                    shape    = "$($armResult.EffectiveContexts) contexts x $($armResult.EffectiveTabs) tabs (requested $requested)"
                    inFlight = "$($armResult.EffectiveInFlight) / $($armResult.TimelinePeak)"
                    ok       = $armResult.Completed
                    okSuffix = "/ $Pages ok, $($armResult.Failed) failed, $($armResult.Pending) pending, $($armResult.Unaccounted) unaccounted"
                }
            }
        }
        $report.arms[$currentArm] = $armResult
        if ($currentArm -eq 'chrome' -or $currentArm -eq 'moli') { $report[$currentArm] = $armResult }
        # Reset only between arms, not after the last one: each arm has to start from a
        # clean browser pool, and the final cleanup happens after the report is written.
        if ($runsOrder.Count -gt 1 -and -not $KeepStaleBrowsers -and $currentArm -ne $runsOrder[-1]) {
            Write-Banner 'Reset between arms'
            $closedBetween = Invoke-Cli -CliArgs @('swarm', 'close')
            Write-Host "  swarm close exit $($closedBetween.ExitCode)"
            Stop-StaleBrowsers
        }
    }

    $htmlAfter = Get-HtmlFileCount -Root $dataDir
    $armHtml = @(
        foreach ($dir in @(Get-ChildItem -Path $Out -Directory -Filter 'html*' -ErrorAction SilentlyContinue)) {
            $n = Get-HtmlFileCount -Root $dir.FullName
            if ($null -ne $n) { "$($dir.Name)=$n" }
        }
    ) -join ', '
    $report.htmlFilesAfter = $htmlAfter
    $report.htmlFilesDelta = if ($null -ne $htmlBefore -and $null -ne $htmlAfter) { $htmlAfter - $htmlBefore } else { $null }
    $report.armHtmlFiles = $armHtml
    $report.finishedAt = (Get-Date).ToString('o')

    $jsonPath = Join-Path $Out 'throughput.json'
    $report | ConvertTo-Json -Depth 12 | Set-Content -Path $jsonPath -Encoding UTF8

    $md = New-Object System.Collections.Generic.List[string]
    $md.Add('# Swarm throughput comparison')
    $md.Add('')
    $md.Add("site: ``$Site`` | pages: $Pages | concurrency: $Concurrency | waves: $Waves")
    if ($Site -eq 'custom') { $md.Add("seeds: ``$Seeds``") }
    $prov = $report.provenance
    $md.Add("commit: ``$($prov.commit)`` | dirty: $($prov.dirty) | chrome: $($prov.chrome) | moli: $($prov.moli) | java: $($prov.java)")
    if (-not [string]::IsNullOrWhiteSpace($report.serverOpts)) { $md.Add("server opts: ``$($report.serverOpts)``") }
    $md.Add('')
    $md.Add('| Arm | Effective shape | In flight (declared / observed) | Wall clock (s) | Pages | Pages/min | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |')
    $md.Add('|---|---|---|---|---|---|---|---|---|')
    foreach ($tableArm in $runsOrder) {
        $armReport = $report.arms[$tableArm]
        $display = $armDisplay[$tableArm]
        $secs = $armReport.WallClockSeconds
        if ($null -eq $secs -or $secs -le 0) { continue }
        $ok = $display.ok
        $rate = if ($null -ne $ok) { [math]::Round($ok / ($secs / 60), 1) } else { '-' }
        $mem = if ($null -ne $armReport.MemoryPeakMiB) {
            "$($armReport.MemoryPeakMiB) | $($armReport.MemoryAvgMiB) | $($armReport.MemoryProcs)"
        } else { '- | - | -' }
        $md.Add("| $($display.label) | $($display.shape) | $($display.inFlight) | $secs | $ok $($display.okSuffix) | $rate | $mem |")
    }
    $md.Add('')
    $md.Add('RSS is the summed working set of the engine processes this run owns (command line under `.browser4` or the run output dir), sampled every 2 s during the measured waves. The discarded warm-up is excluded, so the peak describes steady-state loading, not cold start.')
    $md.Add('')
    $md.Add('| Arm | Scope | Peak MiB | Avg MiB | Peak procs |')
    $md.Add('|---|---|---|---|---|')
    foreach ($memArm in $runsOrder) {
        $memReport = $report.arms[$memArm]
        if ($null -eq $memReport -or $null -eq $memReport.MemoryPeakMiB) { continue }
        $md.Add("| $memArm | total | $($memReport.MemoryPeakMiB) | $($memReport.MemoryAvgMiB) | $($memReport.MemoryProcs) |")
        $md.Add("| $memArm | renderer (--type=renderer) | $($memReport.RendererPeakMiB) | $($memReport.RendererAvgMiB) | $($memReport.RendererProcs) |")
        $md.Add("| $memArm | browser/UI (no --type=) | $($memReport.BrowserPeakMiB) | - | $($memReport.BrowserProcs) |")
    }
    $md.Add('')
    $md.Add('An engine that renders every tab inside one per-context process (e.g. moli) has no `--type=renderer` child: its renderer row stays 0 by design and its browser/UI row is the whole engine. Contrast a Chromium *renderer* row with such an engine''s *total* row for page-rendering memory, and the totals for whole-engine cost.')
    $md.Add('')
    $md.Add('| Arm | CPU peak % | CPU avg % | Backend CPU peak % | Backend CPU avg % | MockSite p50 ms | MockSite p95 ms | MockSite max ms |')
    $md.Add('|---|---|---|---|---|---|---|---|')
    foreach ($sysArm in $runsOrder) {
        $sysReport = $report.arms[$sysArm]
        if ($null -eq $sysReport -or ($null -eq $sysReport.CpuPeakPct -and $null -eq $sysReport.MockLatencyP50Ms)) { continue }
        $md.Add("| $sysArm | $($sysReport.CpuPeakPct) | $($sysReport.CpuAvgPct) | $($sysReport.BackendCpuPeakPct) | $($sysReport.BackendCpuAvgPct) | $($sysReport.MockLatencyP50Ms) | $($sysReport.MockLatencyP95Ms) | $($sysReport.MockLatencyMaxMs) |")
    }
    $md.Add('')
    $md.Add('CPU and probe latency share the 2 s sampler with RSS: CPU is Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime; backend CPU is the backend JVM process on the server port (PercentProcessorTime); MockSite latency is one HTTP GET to `-MockBase` per tick (only for `-Site mock`). The probe adds one request per tick and is an E-tier attribution input, not a throughput metric.')
    $md.Add('')
    $md.Add('| Arm | jstat samples | GC window (s) | Young GC | Young GC time (s) | Full GC | Full GC time (s) | Concurrent GC | Concurrent time (s) | Total GC time (s) | GC % of arm | Heap used peak (MiB) | Old used peak (MiB) |')
    $md.Add('|---|---|---|---|---|---|---|---|---|---|---|---|---|')
    foreach ($gcArm in $runsOrder) {
        $gcReport = $report.arms[$gcArm]
        if ($null -eq $gcReport) { continue }
        $gcPct = if ($null -ne $gcReport.GcTotalTimeSeconds -and $gcReport.WallClockSeconds -gt 0) { [math]::Round(100 * $gcReport.GcTotalTimeSeconds / $gcReport.WallClockSeconds, 2) } else { $null }
        $md.Add("| $gcArm | $($gcReport.GcSamples) | $($gcReport.GcSpanSeconds) | $($gcReport.GcYoungCollections) | $($gcReport.GcYoungTimeSeconds) | $($gcReport.GcFullCollections) | $($gcReport.GcFullTimeSeconds) | $($gcReport.GcConcurrentCollections) | $($gcReport.GcConcurrentTimeSeconds) | $($gcReport.GcTotalTimeSeconds) | $gcPct | $($gcReport.GcHeapUsedPeakMiB) | $($gcReport.GcOldUsedPeakMiB) |")
    }
    $md.Add('')
    $md.Add('JVM GC is sampled by one `jstat -gc -t <backendPid> 2000` process per arm, started with the RSS sampler after the discarded warm-up and stopped with it; jstat reads the JVM hsperfdata counters from outside the process (no attach, no forced safepoint). Counts and times are the delta between the first and last sample; `GC % of arm` divides that delta by the arm wall clock. `jstat samples = 0` means jstat was unavailable or no backend pid could be resolved on the server port.')
    foreach ($armName in $runsOrder) {
        # PowerShell variable names are case-insensitive, so this must NOT be `$arm`:
        # that would rebind an arm-list parameter and abort the report.
        $armReport = $report.arms[$armName]
        if ($null -eq $armReport -or $null -eq $armReport.Waves) { continue }
        $md.Add('')
        $md.Add("$armName waves:")
        $md.Add('')
        $md.Add("| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak (sampled) | In-flight peak (task timestamps) | Starts/s | Median task (s) | Task span (s) | Wall clock (s) |")
        $md.Add('|---|---|---|---|---|---|---|---|---|---|---|---|')
        foreach ($w in $armReport.Waves) {
            $ok = if ($null -ne $w.completed) { $w.completed } else { $w.ok }
            $bad = if ($null -ne $w.failed) { $w.failed } else { $w.failed }
            $pend = if ($null -ne $w.pending) { $w.pending } else { '-' }
            $unacc = if ($null -ne $w.unaccounted) { $w.unaccounted } else { '-' }
            $peak = if ($null -ne $w.inFlightPeak) { $w.inFlightPeak } else { '-' }
            $tpeak = if ($null -ne $w.timelinePeak) { $w.timelinePeak } else { '-' }
            $rate = if ($null -ne $w.startRatePerSecond) { $w.startRatePerSecond } else { '-' }
            $mtask = if ($null -ne $w.medianTaskSeconds) { $w.medianTaskSeconds } else { '-' }
            $span = if ($null -ne $w.taskSpanSeconds) { $w.taskSpanSeconds } else { '-' }
            $md.Add("| $($w.wave) | $($w.pages) | $ok | $bad | $pend | $unacc | $peak | $tpeak | $rate | $mtask | $span | $($w.wallClockSeconds) |")
        }
        if ($null -ne $armReport.InFlightPeak) {
            $md.Add('')
            $md.Add("$armName task span $($armReport.TaskSpanSeconds) s (task timestamps) vs wall clock $($armReport.WallClockSeconds) s; in-flight peak $($armReport.InFlightPeak) sampled / $($armReport.TimelinePeak) from task timestamps, of requested $($armReport.EffectiveInFlight); starts $($armReport.StartRatePerSecond)/s, median task $($armReport.MedianTaskSeconds) s.")
            $md.Add('')
            $md.Add("Concurrency here is what the batch actually sustained, not what the shape declares: with a paced start each page's slot time is ``start rate x page duration``, so a wave that admits fewer driver slots than the shape reports a lower in-flight peak. Runs below $([math]::Round(100 * $MinInFlightRatio))% of the effective shape are rejected by the harness (``-MinInFlightRatio``) rather than reported as an N-way load.")
        }
    }
    foreach ($rssArm in $runsOrder) {
        $rssReport = $report.arms[$rssArm]
        if ($null -eq $rssReport -or $null -eq $rssReport.RssMiB) { continue }
        $md.Add('')
        $md.Add("$rssArm per-browser RSS (MiB): $($rssReport.RssMiB -join ', ')")
    }
    $md.Add('')
    # Informational only: the page store prunes and overwrites, so the HTML file count can move
    # down between two runs and never proves completion. Completion comes from the batch summary.
    $md.Add("Page store HTML files (informational, not a completion check): before $(if ($null -eq $htmlBefore) { 'unknown' } else { $htmlBefore }), after $(if ($null -eq $htmlAfter) { 'unknown' } else { $htmlAfter })")
    if ($armHtml) { $md.Add("HTML files written by the parallel-tab arms: $armHtml (under $Out)") }
    $mdPath = Join-Path $Out 'throughput.md'
    $md -join [Environment]::NewLine | Set-Content -Path $mdPath -Encoding UTF8

    Write-Host "Wrote $jsonPath"
    Write-Host "Wrote $mdPath"

    if (-not $KeepStaleBrowsers) {
        $closedAtEnd = Invoke-Cli -CliArgs @('swarm', 'close')
        if ($closedAtEnd.ExitCode -eq 0) { Write-Host '  closed the swarm session' }
        Stop-StaleBrowsers
    }
} finally {
    Pop-Location
}
