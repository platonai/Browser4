#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: Linux / macOS / Windows.
# ═══════════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Swarm throughput comparison: 160 product pages at 32-way concurrency,
    Chrome (4 contexts x 8 tabs via swarm) vs moli (32 crawl processes).

.DESCRIPTION
    Implements docs-dev/copilot/swarm-throughput-comparison-plan-2026-12-17.md.

    Topology (the product path, identical for both engines):
      swarm create --channel <chrome|moli> --max-browser-contexts 4 --max-open-tabs 8
      then one `swarm submit --seed-file <wave> --load-options ... --wait` per wave.
      Both arms request the same shape and submit the same seeds through the same
      commands; an engine that declares a lower page ceiling clamps the *effective*
      shape (moli: one page per browser process, so the contexts are kept and only
      the tabs are lowered), and the report records requested vs effective next to
      the throughput so the two are never confused.

      `-ChromeTopology cdp-tabs` / `-MoliTopology parallel-tabs|processes` are
      diagnostic topologies that bypass the product path; they are kept for
      isolating engine capacity from product behaviour.

    Every page is opened, scrolled once (-scrollCount 1) and its HTML is persisted
    by the default storeContent behaviour. Page counts are verified by measuring the
    data directory before and after, not by assuming a fixed file path.

    The moli arm requires the backend to run with -Dbrowser.channel=moli, because
    `crawl` takes its channel from the server configuration. The script verifies
    that and aborts with instructions instead of silently measuring Chrome.

.PARAMETER Arm
    chrome, moli, or both. Default: both.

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
    pwsh bin/tests/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Concurrency 32 -Waves 5
#>
[CmdletBinding()]
param(
    [ValidateSet('chrome', 'moli', 'both')] [string] $Arm = 'both',
    [ValidateSet('mock', 'amazon')] [string] $Site = 'mock',
    [int] $Pages = 160,
    [int] $Concurrency = 32,
    [int] $Waves = 5,
    [int] $ChromeContexts = 4,
    [int] $ChromeTabs = 8,
    [int] $ChromeWarmupPages = 8,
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
. (Join-Path $PSScriptRoot 'lib/moli-cdp.ps1')

function Write-Banner([string] $Text) {
    Write-Host ''
    Write-Host ('=' * 78)
    Write-Host $Text
    Write-Host ('=' * 78)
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
    $full = if ([string]::IsNullOrWhiteSpace($Server)) { $CliArgs } else { @('--server', $Server) + $CliArgs }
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
    $moli = @(Get-Process moli -ErrorAction SilentlyContinue)
    if ($moli.Count -gt 0) {
        Write-Host "Stopping $($moli.Count) leftover moli process(es)."
        foreach ($p in $moli) { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue }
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
    Write-Host 'Step 1/3: homepage + one scroll'
    $r1 = Invoke-Cli -CliArgs @('goto', 'https://www.amazon.com/', '--args', $LoadOptions)
    if ($r1.ExitCode -ne 0) { throw "Warmup failed opening the Amazon homepage (exit $($r1.ExitCode)).`n$($r1.Output)" }
    Write-Host 'Step 2/3: a bestseller listing page + one scroll'
    $r2 = Invoke-Cli -CliArgs @('goto', 'https://www.amazon.com/Best-Sellers/zgbs', '--args', $LoadOptions)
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

function Assert-MoliBackendChannel {
    $status = Invoke-Cli -CliArgs @('status')
    if ($status.Output -notmatch 'moli') {
        throw @"
The moli arm drives `crawl`, which takes its channel from the backend, and the backend
does not report moli. Restart the backend with the moli channel first, for example:

  `$env:BROWSER4_SERVER_OPTS = '-Dbrowser.channel=moli'
  browser4-cli close ; browser4-cli open --channel moli

Refusing to run the moli arm against a Chrome backend (that would measure Chrome).
"@
    }
}

function Get-BatchCounts([string] $ListOutput) {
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
        return [pscustomobject]@{ Total = $total; Completed = $completed; Failed = $failed; Pending = $pending }
    }
    return [pscustomobject]@{ Total = $null; Completed = $null; Failed = $null; Pending = $null }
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

    $effectiveContexts = $ChromeContexts
    $effectiveTabs = $ChromeTabs
    $shapeReported = $false
    if ($create.Output -match 'contexts=(\d+),\s*max-tabs=(\d+)') {
        $effectiveContexts = [int]$matches[1]
        $effectiveTabs = [int]$matches[2]
        $shapeReported = $true
    }
    $inFlight = $effectiveContexts * $effectiveTabs
    if ($shapeReported -and ($effectiveContexts -ne $ChromeContexts -or $effectiveTabs -ne $ChromeTabs)) {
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
    if ($ChromeWarmupPages -gt 0 -and $WaveFiles.Count -gt 0) {
        # Browser contexts take tens of seconds to start on a fresh session; without a
        # discarded warm-up batch that cost lands in the first measured wave.
        $warmSeeds = @(Get-Content $WaveFiles[0] | Where-Object { $_ } | Select-Object -First $ChromeWarmupPages)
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
    foreach ($file in $WaveFiles) {
        $name = [System.IO.Path]::GetFileNameWithoutExtension($file)
        $batchId = "tf-$Channel-$name-" + (Get-Date -Format 'HHmmss')
        Write-Banner "$Channel wave $name ($batchId)"
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        $submit = Invoke-Cli -CliArgs @(
            'swarm', 'submit',
            '--seed-file', $file,
            '--load-options', $LoadOptions,
            '--batch-id', $batchId,
            '--refresh',
            '--wait',
            '--wait-timeout', "$WaitTimeoutSeconds"
        )
        $sw.Stop()
        $list = Invoke-Cli -CliArgs @('swarm', 'list', '--batch', $batchId)
        $listPath = Join-Path $OutDir ("$Channel-$name-list.txt")
        $list.Output | Set-Content -Path $listPath -Encoding UTF8
        $submit.Output | Set-Content -Path (Join-Path $OutDir ("$Channel-$name-submit.txt")) -Encoding UTF8
        $counts = Get-BatchCounts -ListOutput $list.Output
        $pages = @(Get-Content $file | Where-Object { $_ }).Count
        Write-Host ("  submit exit {0}, wall clock {1:N1} s, completed {2} failed {3} pending {4}" -f `
                $submit.ExitCode, $sw.Elapsed.TotalSeconds, $counts.Completed, $counts.Failed, $counts.Pending)
        $waveResults.Add([ordered]@{
                arm = $Channel; wave = $name; batchId = $batchId; pages = $pages
                submitExitCode = $submit.ExitCode
                completed = $counts.Completed; failed = $counts.Failed; pending = $counts.Pending
                wallClockSeconds = [math]::Round($sw.Elapsed.TotalSeconds, 1)
                listLog = $listPath
            })
    }
    $armWatch.Stop()

    $completed = 0; $failed = 0; $pending = 0
    foreach ($w in $waveResults) {
        if ($null -ne $w.completed) { $completed += $w.completed }
        if ($null -ne $w.failed) { $failed += $w.failed }
        if ($null -ne $w.pending) { $pending += $w.pending }
    }
    return [pscustomobject]@{
        Channel = $Channel
        RequestedContexts = $ChromeContexts; RequestedTabs = $ChromeTabs
        EffectiveContexts = $effectiveContexts; EffectiveTabs = $effectiveTabs
        EffectiveInFlight = $inFlight
        ShapesMatch = (-not $shapeReported) -or ($effectiveContexts -eq $ChromeContexts -and $effectiveTabs -eq $ChromeTabs)
        Waves = $waveResults.ToArray()
        Completed = $completed; Failed = $failed; Pending = $pending
        WallClockSeconds = [math]::Round($armWatch.Elapsed.TotalSeconds, 1)
    }
}

function Invoke-MoliArm([string[]] $Seeds, [string] $OutDir) {
    Write-Banner "moli arm: $Concurrency crawl processes"
    Assert-MoliBackendChannel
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
    $armWatch = [System.Diagnostics.Stopwatch]::StartNew()
    $jobs = @()
    for ($worker = 0; $worker -lt $Concurrency; $worker++) {
        $urls = $chunks[$worker]
        $log = Join-Path $logDir ("worker-{0:D2}.log" -f $worker)
        $jobs += Start-Job -ScriptBlock {
            param($Cli, $Urls, $LoadOptions, $Log, $Server)
            $serverArgs = if ([string]::IsNullOrWhiteSpace($Server)) { @() } else { @('--server', $Server) }
            $results = @()
            foreach ($url in $Urls) {
                $sw = [System.Diagnostics.Stopwatch]::StartNew()
                $out = & pwsh -NoProfile -File $Cli @serverArgs crawl $url --args $LoadOptions 2>&1
                $code = $LASTEXITCODE
                $sw.Stop()
                $line = "{0} exit={1} seconds={2:N1}" -f $url, $code, $sw.Elapsed.TotalSeconds
                Add-Content -Path $Log -Value $line
                $results += [pscustomobject]@{ url = $url; exitCode = $code; seconds = [math]::Round($sw.Elapsed.TotalSeconds, 1) }
            }
            return $results
        } -ArgumentList $script:CliForWorkers, $urls, $script:LoadOptionsForWorkers, $log, $script:ServerForWorkers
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

try {
    $script:CliPath = Resolve-Cli
    $script:MoliCdpLib = Join-Path $PSScriptRoot 'lib/moli-cdp.ps1'
    if ($Concurrency -lt 1) { throw '-Concurrency must be >= 1' }
    if ($Waves -lt 1) { throw '-Waves must be >= 1' }
    if (($Concurrency * $Waves) -lt $Pages) { throw "-Concurrency * -Waves ($($Concurrency * $Waves)) must cover -Pages ($Pages)" }
    if ($MoliTopology -eq 'parallel-tabs' -and ($MoliBrowsers * $MoliTabsPerBrowser) -lt $Concurrency) {
        throw "-MoliBrowsers * -MoliTabsPerBrowser ($($MoliBrowsers * $MoliTabsPerBrowser)) must cover -Concurrency ($Concurrency)"
    }

    if ([string]::IsNullOrWhiteSpace($Out)) {
        $Out = Join-Path $RepoRoot ('target/throughput/' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
    } elseif (-not [System.IO.Path]::IsPathRooted($Out)) {
        $Out = Join-Path $RepoRoot $Out
    }
    $Out = [System.IO.Path]::GetFullPath($Out)
    New-Item -ItemType Directory -Force -Path $Out | Out-Null

    Write-Host "Swarm throughput comparison -> $Out"
    Write-Host "arm=$Arm site=$Site pages=$Pages concurrency=$Concurrency waves=$Waves"
    Write-Host "chrome: $ChromeContexts contexts x $ChromeTabs tabs = $($ChromeContexts * $ChromeTabs) pages in flight"

    if ($Arm -eq 'moli' -or $Arm -eq 'both') {
        if (-not (Get-Command moli -ErrorAction SilentlyContinue)) {
            throw 'moli binary not found on PATH. Install it first (bin/install-non-chromium-browsers.ps1 -Only Moli).'
        }
    }
    $freeMemMiB = if ($IsWindows -or $env:OS -eq 'Windows_NT') {
        [math]::Round((Get-CimInstance Win32_OperatingSystem).FreePhysicalMemory / 1024)
    } else { $null }
    $neededMiB = if ($MoliTopology -eq 'processes') { 10240 } else { 4096 }
    if (-not $DryRun -and $null -ne $freeMemMiB -and $freeMemMiB -lt $neededMiB -and ($Arm -eq 'moli' -or $Arm -eq 'both')) {
        throw "Only $freeMemMiB MiB free; the moli '$MoliTopology' topology needs roughly $([math]::Round($neededMiB / 1024, 1)) GB. Free memory first."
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
            $prefix = if ($Site -eq 'mock') { "$MockBase/ec/dp/DRYRUN" } else { 'https://www.amazon.com/dp/DRYRUN' }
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

    if ($DryRun) {
        Write-Banner 'Dry run'
        Write-Host "CLI: $script:CliPath"
        Write-Host "data dir (HTML count): $(Resolve-DataDir)"
        $i = 1
        foreach ($f in $waveFiles) { Write-Host ("  wave {0}: {1} ({2} urls)" -f $i, $f, @(Get-Content $f).Count); $i++ }
        Write-Host "load options: $LoadOptions"
        Write-Host "moli topology: $MoliTopology"
        if ($MoliTopology -eq 'parallel-tabs') {
            Write-Host "moli: $MoliBrowsers browsers x $MoliTabsPerBrowser parallel tabs = $($MoliBrowsers * $MoliTabsPerBrowser) in flight (HTML goes to $Out/html-moli)"
        } elseif ($MoliTopology -eq 'swarm') {
            Write-Host "moli: product swarm, same request as chrome ($ChromeContexts x $ChromeTabs); effective shape is whatever the engine declares"
        } else {
            Write-Host "moli: $Concurrency crawl processes"
        }
        if ($ChromeTopology -eq 'cdp-tabs') {
            Write-Host "chrome: $ChromeContexts browsers x $ChromeTabs parallel tabs = $($ChromeContexts * $ChromeTabs) in flight (HTML goes to $Out/html-chrome)"
        } else {
            Write-Host "chrome: product swarm $ChromeContexts x $ChromeTabs"
        }
        Write-Host "warmup: $(if ($SkipWarmup) { 'skipped' } else { 'enabled' })"
        Write-Host 'No browser was started.'
        return
    }

    Stop-StaleBrowsers
    $dataDir = Resolve-DataDir
    $htmlBefore = Get-HtmlFileCount -Root $dataDir
    Write-Host "HTML files before: $(if ($null -eq $htmlBefore) { 'unknown (data dir missing)' } else { $htmlBefore })"

    if (-not $SkipWarmup) {
        if ($Site -eq 'mock') { Invoke-WarmupMock } else { Invoke-WarmupAmazon }
    }

    $report = [ordered]@{
        startedAt = (Get-Date).ToString('o')
        site = $Site
        pages = $Pages
        concurrency = $Concurrency
        waves = $Waves
        moliTopology = $MoliTopology
        loadOptions = $LoadOptions
        dataDir = $dataDir
        htmlFilesBefore = $htmlBefore
        chrome = $null
        moli = $null
    }

    if ($Arm -eq 'chrome' -or $Arm -eq 'both') {
        if ($ChromeTopology -eq 'cdp-tabs') {
            $script:ChromeBinary = Resolve-ChromeBinary
            $report.chrome = Invoke-CdpTabsArm -Kind 'chrome' -Browsers $ChromeContexts -Tabs $ChromeTabs -WaveFiles $waveFiles -OutDir $Out
        } else {
            $report.chrome = Invoke-SwarmArm -Channel 'chrome' -WaveFiles $waveFiles -OutDir $Out
        }
    }
    if ($Arm -eq 'both' -and -not $KeepStaleBrowsers) {
        Write-Banner 'Reset between arms'
        $closedBetween = Invoke-Cli -CliArgs @('swarm', 'close')
        Write-Host "  swarm close exit $($closedBetween.ExitCode)"
        Stop-StaleBrowsers
    }
    if ($Arm -eq 'moli' -or $Arm -eq 'both') {
        if ($MoliTopology -eq 'parallel-tabs') {
            $report.moli = Invoke-CdpTabsArm -Kind 'moli' -Browsers $MoliBrowsers -Tabs $MoliTabsPerBrowser -WaveFiles $waveFiles -OutDir $Out
        } elseif ($MoliTopology -eq 'swarm') {
            $report.moli = Invoke-SwarmArm -Channel 'moli' -WaveFiles $waveFiles -OutDir $Out
        } else {
            $report.moli = Invoke-MoliArm -Seeds $seedUrls -OutDir $Out
        }
    }

    $htmlAfter = Get-HtmlFileCount -Root $dataDir
    $armHtml = @(
        foreach ($sub in @('html-chrome', 'html-moli', 'html')) {
            $n = Get-HtmlFileCount -Root (Join-Path $Out $sub)
            if ($null -ne $n) { "$sub=$n" }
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
    $md.Add('')
    $md.Add('| Arm | Effective shape | In flight | Wall clock (s) | Pages | Pages/min |')
    $md.Add('|---|---|---|---|---|---|')
    if ($null -ne $report.chrome) {
        $secs = $report.chrome.WallClockSeconds
        $shape = if ($ChromeTopology -eq 'cdp-tabs') { "$ChromeContexts browsers x $ChromeTabs tabs" } else { "$($report.chrome.EffectiveContexts) contexts x $($report.chrome.EffectiveTabs) tabs" }
        $inFlight = if ($ChromeTopology -eq 'cdp-tabs') { $ChromeContexts * $ChromeTabs } else { $report.chrome.EffectiveInFlight }
        $ok = if ($ChromeTopology -eq 'cdp-tabs') { $report.chrome.Success } else { $report.chrome.Completed }
        $md.Add("| chrome (product swarm) | $shape | $inFlight | $secs | $ok / $Pages ok | $([math]::Round($ok / ($secs / 60), 1)) |")
    }
    if ($null -ne $report.moli) {
        $secs = $report.moli.WallClockSeconds
        if ($MoliTopology -eq 'swarm') {
            $shape = "$($report.moli.EffectiveContexts) contexts x $($report.moli.EffectiveTabs) tabs (requested $ChromeContexts x $ChromeTabs)"
            $inFlight = $report.moli.EffectiveInFlight
            $ok = $report.moli.Completed
            $md.Add("| moli (product swarm) | $shape | $inFlight | $secs | $ok / $Pages ok, $($report.moli.Failed) failed, $($report.moli.Pending) pending | $([math]::Round($ok / ($secs / 60), 1)) |")
        } elseif ($MoliTopology -eq 'parallel-tabs') {
            $shape = "$MoliBrowsers browsers x $MoliTabsPerBrowser tabs"
            $md.Add("| moli (CDP tabs, not the product path) | $shape | $($MoliBrowsers * $MoliTabsPerBrowser) | $secs | $($report.moli.Success) / $Pages ok | $([math]::Round($report.moli.Success / ($secs / 60), 1)) |")
        } else {
            $shape = "$Concurrency crawl processes"
            $md.Add("| moli (crawl processes) | $shape | $Concurrency | $secs | $($report.moli.Success) / $Pages ok | $([math]::Round($report.moli.Success / ($secs / 60), 1)) |")
        }
    }
    foreach ($armName in @('chrome', 'moli')) {
        # PowerShell variable names are case-insensitive, so this must NOT be `$arm`:
        # that would rebind the `[ValidateSet]`-typed `$Arm` parameter and abort the report.
        $armReport = $report[$armName]
        if ($null -eq $armReport -or $null -eq $armReport.Waves) { continue }
        $md.Add('')
        $md.Add("$armName waves:")
        $md.Add('')
        $md.Add('| Wave | Pages | OK | Failed | Pending | Wall clock (s) |')
        $md.Add('|---|---|---|---|---|---|')
        foreach ($w in $armReport.Waves) {
            $ok = if ($null -ne $w.completed) { $w.completed } else { $w.ok }
            $bad = if ($null -ne $w.failed) { $w.failed } else { $w.failed }
            $pend = if ($null -ne $w.pending) { $w.pending } else { '-' }
            $md.Add("| $($w.wave) | $($w.pages) | $ok | $bad | $pend | $($w.wallClockSeconds) |")
        }
    }
    if ($null -ne $report.moli -and $MoliTopology -eq 'parallel-tabs') {
        $md.Add('')
        $md.Add("moli per-browser RSS (MiB): $($report.moli.RssMiB -join ', ')")
    }
    $md.Add('')
    $md.Add("HTML files in data dir: before $(if ($null -eq $htmlBefore) { 'unknown' } else { $htmlBefore }), after $(if ($null -eq $htmlAfter) { 'unknown' } else { $htmlAfter }), delta $(if ($null -eq $report.htmlFilesDelta) { 'unknown' } else { $report.htmlFilesDelta })")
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
