#!/usr/bin/env pwsh

<#
.SYNOPSIS
    Probe how many concurrent tabs one lightpanda process can actually load.

.DESCRIPTION
    Mirrors bin/tests/moli/probe-moli-tabs.ps1 for lightpanda, with the protocol difference
    that matters: lightpanda exposes one browser-level WebSocket (`ws://host:port/`) and
    scopes targets to the connection that created them. By default this probe opens one root
    connection per tab (matching how Browser4 drives tabs), creates the target on it, attaches
    with `Target.attachToTarget(flatten = true)` and sends page commands with the returned
    sessionId. `-SingleConnection` instead multiplexes all tabs over one root connection: the
    per-tab connection setup is far too slow (and opens more root sockets than the product
    ever does) for large N such as 1248, so use it for capacity batches at that scale.

    Starts a single `lightpanda serve` process, then for N = 1, 2, 4, 8:
      - creates N targets (one root connection per tab, or all over one with -SingleConnection),
      - dispatches Page.navigate to all of them before polling (so the loads overlap),
      - polls Runtime.evaluate until the document has a non-empty body,
      - records how many targets produced content, the per-target wall clock,
        and the RSS of the lightpanda process(es) for this port.

    An "empty page" is a real outcome here: the probe counts body length, not HTTP status.

    The probe is hermetic by default: it navigates to a data: URL carrying a marker.
    Point -Url at a MockSite product page to probe real rendering instead.

.EXAMPLE
    pwsh bin/tests/lightpanda/probe-lightpanda-tabs.ps1
    pwsh bin/tests/lightpanda/probe-lightpanda-tabs.ps1 -Url http://localhost:18080/ec/dp/B0E000001
    pwsh bin/tests/lightpanda/probe-lightpanda-tabs.ps1 -Url http://localhost:18080/ec/dp/B0E000001 -Targets 1248 -SingleConnection -TimeoutSeconds 120
#>
[CmdletBinding()]
param(
    [string] $Url = '',
    # [string[]] so `pwsh -File script.ps1 -Targets 1,2,4,8` keeps the list instead of
    # collapsing it into a single integer.
    [string[]] $Targets = @(),
    [int] $TimeoutSeconds = 45,
    [string] $Out = '',
    [string] $LightpandaPath = '',
    [string] $ContentSelector = '',
    # Multiplex every tab over one root WebSocket instead of one connection per tab.
    [switch] $SingleConnection
)

$ErrorActionPreference = 'Stop'
$RepoRoot = git rev-parse --show-toplevel
Push-Location $RepoRoot
. (Join-Path $PSScriptRoot 'lightpanda-cdp.ps1')

$Marker = 'B4_LIGHTPANDA_TAB_PROBE_OK'

function Write-Banner([string] $Text) {
    Write-Host ''
    Write-Host ('=' * 70)
    Write-Host $Text
    Write-Host ('=' * 70)
}

function Resolve-Lightpanda {
    if (-not [string]::IsNullOrWhiteSpace($LightpandaPath)) { return $LightpandaPath }
    $cmd = Get-Command lightpanda -ErrorAction SilentlyContinue
    if (-not $cmd) { throw 'lightpanda binary not found on PATH; pass -LightpandaPath.' }
    return $cmd.Source
}

function Get-PageInfo($Connection, [string] $SessionId, [string] $Selector) {
    $selJson = if ([string]::IsNullOrWhiteSpace($Selector)) { 'null' } else { $Selector | ConvertTo-Json }
    $expr = "JSON.stringify({title: document.title || '', length: document.body ? document.body.innerText.length : -1, url: location.href, matches: ($selJson ? document.querySelectorAll($selJson).length : -1)})"
    $resp = Invoke-LightpandaCdp -Connection $Connection -Method 'Runtime.evaluate' -Params @{
        expression    = $expr
        returnByValue = $true
    } -SessionId $SessionId -TimeoutMs 5000
    if ($resp.result -and $resp.result.result -and $null -ne $resp.result.result.value) {
        try { return ($resp.result.result.value | ConvertFrom-Json) } catch { }
    }
    return [pscustomobject]@{ title = ''; length = -1; url = ''; matches = -1 }
}

function Measure-TabBatch([int] $Port, [int] $Count, [string] $TargetUrl, [switch] $SingleConnection) {
    $stamp = 'B4_PROBE_{0}_{1}' -f $Count, (Get-Date -Format 'HHmmssfff')
    $pageUrl = $TargetUrl.Replace('__MARKER__', $stamp)

    Write-Banner ("N={0}{1}" -f $Count, $(if ($SingleConnection) { ' (single root connection)' } else { '' }))

    $tabs = @()
    $shared = if ($SingleConnection) { New-LightpandaConnection -Port $Port } else { $null }
    for ($i = 0; $i -lt $Count; $i++) {
        $conn = $null
        try {
            $conn = if ($SingleConnection) { $shared } else { New-LightpandaConnection -Port $Port }
            $created = Invoke-LightpandaCdp -Connection $conn -Method 'Target.createTarget' -Params @{ url = 'about:blank' } -TimeoutMs 15000
            $targetId = $created.result.targetId
            $attached = Invoke-LightpandaCdp -Connection $conn -Method 'Target.attachToTarget' -Params @{ targetId = $targetId; flatten = $true } -TimeoutMs 15000
            $tabs += [pscustomobject]@{
                Connection = $conn
                TargetId   = $targetId
                SessionId  = [string]$attached.result.sessionId
            }
        } catch {
            if ($conn -and -not $SingleConnection) { Close-LightpandaConnection $conn }
            $tabs += [pscustomobject]@{ Connection = $null; TargetId = ''; SessionId = ''; Error = $_.Exception.Message }
        }
    }
    if ($SingleConnection) {
        $createdCount = @($tabs | Where-Object { $null -ne $_.Connection }).Count
        Write-Host "  created $createdCount/$Count targets over one root connection"
    }

    $startWatch = [System.Diagnostics.Stopwatch]::StartNew()
    foreach ($tab in $tabs) {
        if ($null -eq $tab.Connection) { continue }
        try {
            Invoke-LightpandaCdp -Connection $tab.Connection -Method 'Page.enable' -SessionId $tab.SessionId -TimeoutMs 5000 | Out-Null
            Invoke-LightpandaCdp -Connection $tab.Connection -Method 'Page.navigate' -Params @{ url = $pageUrl } -SessionId $tab.SessionId -TimeoutMs 5000 | Out-Null
        } catch { }
    }

    $pending = New-Object System.Collections.Generic.List[int]
    for ($i = 0; $i -lt $Count; $i++) { $pending.Add($i) }
    $done = @{}
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ($pending.Count -gt 0 -and (Get-Date) -lt $deadline) {
        foreach ($i in @($pending)) {
            if ($null -eq $tabs[$i].Connection) { [void]$pending.Remove($i); continue }
            try {
                $info = Get-PageInfo -Connection $tabs[$i].Connection -SessionId $tabs[$i].SessionId -Selector $ContentSelector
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

    foreach ($tab in $tabs) {
        if ($null -eq $tab.Connection) { continue }
        if ($tab.TargetId) {
            try { Invoke-LightpandaCdp -Connection $tab.Connection -Method 'Target.closeTarget' -Params @{ targetId = $tab.TargetId } -TimeoutMs 5000 | Out-Null } catch { }
        }
        if (-not $SingleConnection) { Close-LightpandaConnection $tab.Connection }
    }
    if ($SingleConnection -and $shared) { Close-LightpandaConnection $shared }

    $seconds = @($results | Where-Object { $_.content } | ForEach-Object { $_.seconds } | Sort-Object)
    $p50 = if ($seconds.Count -gt 0) { $seconds[[int][math]::Floor($seconds.Count / 2)] } else { $null }
    $p90index = if ($seconds.Count -gt 0) { [int][math]::Ceiling(0.9 * $seconds.Count) - 1 } else { 0 }
    $p90 = if ($seconds.Count -gt 0) { $seconds[[math]::Min($p90index, $seconds.Count - 1)] } else { $null }

    $summary = [ordered]@{
        n           = $Count
        withContent = @($results | Where-Object { $_.content }).Count
        empty       = @($results | Where-Object { -not $_.content }).Count
        p50Seconds  = $p50
        p90Seconds  = $p90
        maxSeconds  = if ($seconds.Count -gt 0) { $seconds[-1] } else { $null }
        rssMiB      = Get-LightpandaRssMiB -Port $Port -RootPid $script:LightpandaPid
        targets     = $results
    }
    Write-Host ("  content {0}/{1}, empty {2}, p50 {3}s, p90 {4}s, max {5}s, RSS {6} MiB" -f `
            $summary.withContent, $Count, $summary.empty, $summary.p50Seconds, $summary.p90Seconds, $summary.maxSeconds, $summary.rssMiB)
    return $summary
}

try {
    $lp = Resolve-Lightpanda
    if ([string]::IsNullOrWhiteSpace($Out)) {
        $Out = Join-Path $RepoRoot ('target/probe/lightpanda-tabs/' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
    } elseif (-not [System.IO.Path]::IsPathRooted($Out)) {
        $Out = Join-Path $RepoRoot $Out
    }
    New-Item -ItemType Directory -Force -Path $Out | Out-Null

    $port = Get-FreePort
    $profile = Join-Path $env:TEMP ("b4-lightpanda-probe-" + (Get-Date -Format 'HHmmss'))
    New-Item -ItemType Directory -Force -Path $profile | Out-Null

    if ([string]::IsNullOrWhiteSpace($Url)) {
        $Url = "data:text/html,<html><body><h1>__MARKER__</h1><p>" + ('x' * 400) + "</p></body></html>"
        $urlSource = 'data-url (hermetic)'
    } else {
        $urlSource = $Url
        if ($Url -match '^https?://(localhost|127\.0\.0\.1):(\d+)') {
            if ($IsWindows -or $env:OS -eq 'Windows_NT') {
                if (Ensure-WslRelay -Port ([int]$matches[2])) {
                    Write-Host "Local URL: WSL relay on port $($matches[2]) is ready (lightpanda runs inside WSL)."
                }
            }
        }
    }

    Write-Banner "Starting lightpanda on port $port"
    Write-Host "binary : $lp"
    Write-Host "profile: $profile"
    Write-Host "page   : $urlSource"

    $lpArgs = @('serve', '--host', '127.0.0.1', '--port', "$port", '--obey-robots')
    $proc = Start-Process -FilePath $lp -ArgumentList $lpArgs -PassThru -WindowStyle Hidden
    $script:LightpandaPid = $proc.Id

    $version = Wait-LightpandaReady -Port $port
    Write-Host ("lightpanda ready: {0}" -f ($version | ConvertTo-Json -Compress))

    $targetList = @($Targets | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ } | ForEach-Object { [int]$_ })
    if ($targetList.Count -eq 0) { $targetList = @(1, 2, 4, 8) }

    $summaries = @()
    foreach ($n in $targetList) {
        $summaries += Measure-TabBatch -Port $port -Count $n -TargetUrl $Url -SingleConnection:$SingleConnection
    }

    $report = [ordered]@{
        probedAt = (Get-Date).ToString('o')
        lightpanda = [string]$version.'Lightpanda-Version'
        binary   = $lp
        port     = $port
        pageUrl  = $urlSource
        timeout  = $TimeoutSeconds
        selector = $ContentSelector
        connectionMode = if ($SingleConnection) { 'single-root-connection' } else { 'per-tab-root-connection' }
        batches  = $summaries
    }
    $jsonPath = Join-Path $Out 'tabs.json'
    $report | ConvertTo-Json -Depth 10 | Set-Content -Path $jsonPath -Encoding UTF8
    Write-Host ''
    Write-Host "Wrote $jsonPath"

    $md = New-Object System.Collections.Generic.List[string]
    $md.Add('# lightpanda concurrent tab probe')
    $md.Add('')
    $md.Add("page: ``$urlSource`` | timeout: $TimeoutSeconds s | selector: ``$ContentSelector`` | connection: ``$($report.connectionMode)``")
    $md.Add('')
    $md.Add('| N tabs | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) |')
    $md.Add('|---|---|---|---|---|---|---|')
    foreach ($s in $summaries) {
        $md.Add("| $($s.n) | $($s.withContent) | $($s.empty) | $($s.p50Seconds) | $($s.p90Seconds) | $($s.maxSeconds) | $($s.rssMiB) |")
    }
    $mdPath = Join-Path $Out 'tabs.md'
    $md -join [Environment]::NewLine | Set-Content -Path $mdPath -Encoding UTF8
    Write-Host "Wrote $mdPath"
} finally {
    if ($script:LightpandaPid) { Stop-LightpandaProcess $script:LightpandaPid }
    if ($profile -and (Test-Path $profile)) { Remove-Item $profile -Recurse -Force -ErrorAction SilentlyContinue }
    Pop-Location
}
