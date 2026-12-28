#!/usr/bin/env pwsh

<#
.SYNOPSIS
    Probe how many concurrent tabs one Chrome process can actually load.

.DESCRIPTION
    The Chrome leg of the C-tier capacity probe (methodology gap #2), isomorphic to
    bin/tests/moli/probe-moli-tabs.ps1 and bin/tests/lightpanda/probe-lightpanda-tabs.ps1:

    - starts one Chrome process with a throwaway profile and a fixed CDP port,
    - for N = 1, 2, 4, 8: creates N targets over the browser-level WebSocket,
      opens one page-level WebSocket per target, dispatches Page.navigate to all
      of them before polling (so the loads overlap),
    - polls Runtime.evaluate until the document has a non-empty body (or, with
      -ContentSelector, until the selector matches),
    - records how many targets produced content, the per-target wall clock, and
      the RSS of the whole Chrome process tree.

    Connection mode is `browser-ws-plus-per-tab-page-ws` (browser WebSocket for
    Target.* management, one page WebSocket per tab for Page/Runtime), which is
    the same shape as the moli probe; lightpanda's probe can multiplex everything
    over one root connection (-SingleConnection) because that is how its engine
    exposes targets. Chrome is not probed at N=1248: the product swarm shape of
    32 tabs already peaks around 17 GiB RSS, so 1248 tabs would be tens of GiB and
    is not a meaningful capacity point. Use N up to 8 (or 16/32) for Chrome.

    An "empty page" is a real outcome here: the probe counts body length, not HTTP status.

    The probe is hermetic by default: it navigates to a data: URL carrying a marker.
    Point -Url at a MockSite product page to probe real rendering instead.

.EXAMPLE
    pwsh bin/tests/chrome/probe-chrome-tabs.ps1
    pwsh bin/tests/chrome/probe-chrome-tabs.ps1 -Url http://localhost:18080/ec/dp/B0E000001 -ContentSelector '#productTitle' -Out target/probe/chrome-tabs/mocksite
#>
[CmdletBinding()]
param(
    [string] $Url = '',
    # [string[]] so `pwsh -File script.ps1 -Targets 1,2,4,8` keeps the list instead of
    # collapsing it into a single integer (1248); a single comma-separated value is split below.
    [string[]] $Targets = @(),
    [int] $TimeoutSeconds = 45,
    [string] $Out = '',
    [string] $ChromePath = '',
    [string] $ContentSelector = ''
)

$ErrorActionPreference = 'Stop'
$RepoRoot = git rev-parse --show-toplevel
Push-Location $RepoRoot

function Write-Banner([string] $Text) {
    Write-Host ''
    Write-Host ('=' * 70)
    Write-Host $Text
    Write-Host ('=' * 70)
}

function Get-FreePort {
    $listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, 0)
    $listener.Start()
    $port = $listener.LocalEndpoint.Port
    $listener.Stop()
    return $port
}

function Resolve-Chrome {
    if (-not [string]::IsNullOrWhiteSpace($ChromePath)) {
        if (-not (Test-Path $ChromePath)) { throw "Chrome binary not found: $ChromePath" }
        return $ChromePath
    }
    $candidates = @(
        "$env:PROGRAMFILES\Google\Chrome\Application\chrome.exe",
        "${env:PROGRAMFILES(X86)}\Google\Chrome\Application\chrome.exe",
        "$env:LOCALAPPDATA\Google\Chrome\Application\chrome.exe",
        '/usr/bin/google-chrome',
        '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
    )
    foreach ($c in $candidates) { if ($c -and (Test-Path $c)) { return $c } }
    throw 'Chrome binary not found; pass -ChromePath.'
}

function Wait-CdpReady([int] $Port, [int] $Seconds = 40) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        try {
            $r = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/json/version" -UseBasicParsing -TimeoutSec 2
            if ($r.StatusCode -eq 200) { return ($r.Content | ConvertFrom-Json) }
        } catch { Start-Sleep -Milliseconds 400 }
    }
    throw "Chrome CDP endpoint did not become ready on port $Port within $Seconds s"
}

function Invoke-Cdp([System.Net.WebSockets.ClientWebSocket] $Socket, [string] $Method, $Params = @{}, [int] $ResponseTimeoutMs = 15000) {
    $id = Get-Random -Minimum 1000 -Maximum 999999
    $payload = @{ id = $id; method = $Method; params = $Params } | ConvertTo-Json -Depth 8 -Compress
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($payload)
    $segment = [System.ArraySegment[byte]]::new($bytes)
    $Socket.SendAsync($segment, [System.Net.WebSockets.WebSocketMessageType]::Text, $true, [Threading.CancellationToken]::None).Wait() | Out-Null

    $buffer = New-Object byte[] 65536
    $deadline = (Get-Date).AddMilliseconds($ResponseTimeoutMs)
    while ((Get-Date) -lt $deadline) {
        $accumulated = New-Object System.Text.StringBuilder
        do {
            $recvSegment = [System.ArraySegment[byte]]::new($buffer)
            $task = $Socket.ReceiveAsync($recvSegment, [Threading.CancellationToken]::None)
            if (-not $task.Wait([int][math]::Max(50, ($deadline - (Get-Date)).TotalMilliseconds))) { break }
            $result = $task.Result
            if ($result.Count -gt 0) {
                [void]$accumulated.Append([System.Text.Encoding]::UTF8.GetString($buffer, 0, $result.Count))
            }
        } while (-not $result.EndOfMessage)

        if ($accumulated.Length -eq 0) { continue }
        try { $msg = $accumulated.ToString() | ConvertFrom-Json } catch { continue }
        if ($msg.id -eq $id) { return $msg }
    }
    throw "CDP response timeout for $Method"
}

function Send-CdpNoReply([System.Net.WebSockets.ClientWebSocket] $Socket, [string] $Method, $Params = @{}) {
    $payload = @{ id = (Get-Random -Minimum 1000 -Maximum 999999); method = $Method; params = $Params } | ConvertTo-Json -Depth 8 -Compress
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($payload)
    $Socket.SendAsync([System.ArraySegment[byte]]::new($bytes), [System.Net.WebSockets.WebSocketMessageType]::Text, $true, [Threading.CancellationToken]::None).Wait() | Out-Null
}

function Open-TargetSocket([string] $WebSocketUrl) {
    $socket = [System.Net.WebSockets.ClientWebSocket]::new()
    $socket.ConnectAsync([Uri]$WebSocketUrl, [Threading.CancellationToken]::None).Wait()
    return $socket
}

function Get-PageInfo([System.Net.WebSockets.ClientWebSocket] $Socket, [string] $Selector) {
    $selJson = if ([string]::IsNullOrWhiteSpace($Selector)) { 'null' } else { $Selector | ConvertTo-Json }
    $expr = "JSON.stringify({title: document.title || '', length: document.body ? document.body.innerText.length : -1, url: location.href, matches: ($selJson ? document.querySelectorAll($selJson).length : -1)})"
    $resp = Invoke-Cdp -Socket $Socket -Method 'Runtime.evaluate' -Params @{
        expression = $expr
        returnByValue = $true
    } -ResponseTimeoutMs 5000
    if ($resp.result -and $resp.result.result -and $null -ne $resp.result.result.value) {
        try { return ($resp.result.result.value | ConvertFrom-Json) } catch { }
    }
    return [pscustomobject]@{ title = ''; length = -1; url = ''; matches = -1 }
}

function Get-TreeStats([int] $RootPid) {
    $all = @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue)
    $ids = New-Object System.Collections.Generic.HashSet[int]
    [void]$ids.Add($RootPid)
    $changed = $true
    while ($changed) {
        $changed = $false
        foreach ($p in $all) {
            if ($ids.Contains([int]$p.ParentProcessId) -and -not $ids.Contains([int]$p.ProcessId)) {
                [void]$ids.Add([int]$p.ProcessId); $changed = $true
            }
        }
    }
    $sum = 0
    $count = 0
    foreach ($id in $ids) {
        $proc = Get-Process -Id $id -ErrorAction SilentlyContinue
        if ($proc) { $sum += $proc.WorkingSet64; $count++ }
    }
    return [pscustomobject]@{ rssMiB = [math]::Round($sum / 1MB, 1); procs = $count }
}

function Measure-TabBatch([int] $Port, [int] $Count, [string] $TargetUrl) {
    $stamp = 'B4_PROBE_{0}_{1}' -f $Count, (Get-Date -Format 'HHmmssfff')
    $pageUrl = $TargetUrl.Replace('__MARKER__', $stamp)

    Write-Banner "N=$Count"

    # Create the targets first, then dispatch every navigation before polling, so the
    # page loads overlap exactly the way a tab-per-page workload would.
    $targetIds = @()
    for ($i = 0; $i -lt $Count; $i++) {
        $t = Invoke-Cdp -Socket $browserSocket -Method 'Target.createTarget' -Params @{ url = 'about:blank' }
        $targetIds += $t.result.targetId
    }

    $sockets = @()
    $startWatch = [System.Diagnostics.Stopwatch]::StartNew()
    for ($i = 0; $i -lt $Count; $i++) {
        $sock = Open-TargetSocket ("ws://127.0.0.1:$Port/devtools/page/" + $targetIds[$i])
        $sockets += $sock
        Send-CdpNoReply -Socket $sock -Method 'Page.enable'
        Send-CdpNoReply -Socket $sock -Method 'Page.navigate' -Params @{ url = $pageUrl }
    }

    $pending = New-Object System.Collections.Generic.List[int]
    for ($i = 0; $i -lt $Count; $i++) { $pending.Add($i) }
    $done = @{}
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ($pending.Count -gt 0 -and (Get-Date) -lt $deadline) {
        foreach ($i in @($pending)) {
            try {
                $info = Get-PageInfo -Socket $sockets[$i] -Selector $ContentSelector
                $hasContent = if ($ContentSelector) { $info.matches -gt 0 } else { $info.length -gt 0 }
                if ($hasContent) {
                    $done[$i] = [pscustomobject]@{
                        seconds    = [math]::Round($startWatch.Elapsed.TotalSeconds, 2)
                        title      = [string]$info.title
                        bodyLength = [int]$info.length
                        matches    = [int]$info.matches
                    }
                    [void]$pending.Remove($i)
                }
            } catch { }
        }
        if ($pending.Count -gt 0) { Start-Sleep -Milliseconds 250 }
    }
    $startWatch.Stop()

    $results = @()
    foreach ($i in 0..($Count - 1)) {
        $results += [pscustomobject]@{
            target     = $i
            content    = $done.ContainsKey($i)
            seconds    = if ($done.ContainsKey($i)) { $done[$i].seconds } else { $null }
            bodyLength = if ($done.ContainsKey($i)) { $done[$i].bodyLength } else { $null }
            matches    = if ($done.ContainsKey($i)) { $done[$i].matches } else { $null }
            title      = if ($done.ContainsKey($i)) { $done[$i].title } else { $null }
        }
    }

    foreach ($sock in $sockets) { try { $sock.Dispose() } catch { } }
    foreach ($tid in $targetIds) {
        try { Invoke-Cdp -Socket $browserSocket -Method 'Target.closeTarget' -Params @{ targetId = $tid } | Out-Null } catch { }
    }

    $seconds = @($results | Where-Object { $_.content } | ForEach-Object { $_.seconds } | Sort-Object)
    $p50 = if ($seconds.Count -gt 0) { $seconds[[int][math]::Floor($seconds.Count / 2)] } else { $null }
    $p90index = if ($seconds.Count -gt 0) { [int][math]::Ceiling(0.9 * $seconds.Count) - 1 } else { 0 }
    $p90 = if ($seconds.Count -gt 0) { $seconds[[math]::Min($p90index, $seconds.Count - 1)] } else { $null }
    $tree = Get-TreeStats -RootPid $script:ChromePid

    $summary = [ordered]@{
        n           = $Count
        withContent = @($results | Where-Object { $_.content }).Count
        empty       = @($results | Where-Object { -not $_.content }).Count
        p50Seconds  = $p50
        p90Seconds  = $p90
        maxSeconds  = if ($seconds.Count -gt 0) { $seconds[-1] } else { $null }
        rssMiB      = $tree.rssMiB
        procs       = $tree.procs
        targets     = $results
    }
    Write-Host ("  content {0}/{1}, empty {2}, p50 {3}s, p90 {4}s, max {5}s, RSS {6} MiB, procs {7}" -f `
            $summary.withContent, $Count, $summary.empty, $summary.p50Seconds, $summary.p90Seconds, $summary.maxSeconds, $summary.rssMiB, $summary.procs)
    return $summary
}

try {
    $chrome = Resolve-Chrome
    if ([string]::IsNullOrWhiteSpace($Out)) {
        $Out = Join-Path $RepoRoot ('target/probe/chrome-tabs/' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
    } elseif (-not [System.IO.Path]::IsPathRooted($Out)) {
        $Out = Join-Path $RepoRoot $Out
    }
    New-Item -ItemType Directory -Force -Path $Out | Out-Null

    $port = Get-FreePort
    $profile = Join-Path $env:TEMP ("b4-chrome-probe-" + (Get-Date -Format 'HHmmss'))
    New-Item -ItemType Directory -Force -Path $profile | Out-Null

    if ([string]::IsNullOrWhiteSpace($Url)) {
        $Url = "data:text/html,<html><body><h1>__MARKER__</h1><p>" + ('x' * 400) + "</p></body></html>"
        $urlSource = 'data-url (hermetic)'
    } else {
        $urlSource = $Url
    }

    Write-Banner "Starting Chrome on port $port"
    Write-Host "binary : $chrome"
    Write-Host "profile: $profile"
    Write-Host "page   : $urlSource"

    $chromeArgs = @(
        "--remote-debugging-port=$port",
        "--user-data-dir=`"$profile`"",
        '--headless=new',
        '--no-first-run',
        '--no-default-browser-check',
        '--disable-background-networking',
        '--disable-component-update',
        '--disable-sync',
        '--disable-extensions',
        '--disable-gpu',
        '--remote-allow-origins=*',
        'about:blank'
    )
    $proc = Start-Process -FilePath $chrome -ArgumentList $chromeArgs -PassThru -WindowStyle Hidden
    $script:ChromePid = $proc.Id

    $version = Wait-CdpReady -Port $port
    Write-Host ("Chrome ready: {0}" -f ($version | ConvertTo-Json -Compress))
    $browserSocket = Open-TargetSocket $version.webSocketDebuggerUrl

    $targetList = @()
    foreach ($raw in $Targets) {
        foreach ($part in ($raw -split ',')) {
            $parsed = 0
            if ([int]::TryParse($part.Trim(), [ref] $parsed) -and $parsed -gt 0) { $targetList += $parsed }
        }
    }
    if ($targetList.Count -eq 0) { $targetList = @(1, 2, 4, 8) }

    $summaries = @()
    foreach ($n in $targetList) {
        $summaries += Measure-TabBatch -Port $port -Count $n -TargetUrl $Url
    }

    $report = [ordered]@{
        probedAt       = (Get-Date).ToString('o')
        chrome         = [string]$version.Browser
        binary         = $chrome
        port           = $port
        pageUrl        = $urlSource
        timeout        = $TimeoutSeconds
        selector       = $ContentSelector
        connectionMode = 'browser-ws-plus-per-tab-page-ws'
        batches        = $summaries
    }
    $jsonPath = Join-Path $Out 'tabs.json'
    $report | ConvertTo-Json -Depth 10 | Set-Content -Path $jsonPath -Encoding UTF8
    Write-Host ''
    Write-Host "Wrote $jsonPath"

    $md = New-Object System.Collections.Generic.List[string]
    $md.Add('# Chrome concurrent tab probe')
    $md.Add('')
    $md.Add("page: ``$urlSource`` | timeout: $TimeoutSeconds s | selector: ``$ContentSelector`` | connection: ``$($report.connectionMode)``")
    $md.Add('')
    $md.Add('| N tabs | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) | procs |')
    $md.Add('|---|---|---|---|---|---|---|---|')
    foreach ($s in $summaries) {
        $md.Add("| $($s.n) | $($s.withContent) | $($s.empty) | $($s.p50Seconds) | $($s.p90Seconds) | $($s.maxSeconds) | $($s.rssMiB) | $($s.procs) |")
    }
    $mdPath = Join-Path $Out 'tabs.md'
    $md -join [Environment]::NewLine | Set-Content -Path $mdPath -Encoding UTF8
    Write-Host "Wrote $mdPath"

    try { $browserSocket.Dispose() } catch { }
} finally {
    if ($script:ChromePid) {
        $p = Get-Process -Id $script:ChromePid -ErrorAction SilentlyContinue
        if ($p) {
            Write-Host "Stopping Chrome pid $($script:ChromePid)"
            if ($IsWindows -or $env:OS -eq 'Windows_NT') {
                & taskkill /PID $script:ChromePid /T /F 2>&1 | Out-Null
            } else {
                Stop-Process -Id $script:ChromePid -Force -ErrorAction SilentlyContinue
            }
        }
    }
    if ($profile -and (Test-Path $profile)) {
        for ($attempt = 0; $attempt -lt 5; $attempt++) {
            try { Remove-Item $profile -Recurse -Force -ErrorAction Stop; break } catch { Start-Sleep -Milliseconds 500 }
        }
    }
    Pop-Location
}
