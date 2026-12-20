# CDP helpers shared by the moli probes and the throughput harness.
# Dot-source from bin/tests/moli/run-swarm-throughput.ps1:  . (Join-Path $PSScriptRoot 'moli-cdp.ps1')

function Get-FreePort {
    $listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, 0)
    $listener.Start()
    $port = $listener.LocalEndpoint.Port
    $listener.Stop()
    return $port
}

function Wait-CdpReady([int] $Port, [int] $Seconds = 40) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        try {
            $r = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/json/version" -UseBasicParsing -TimeoutSec 2
            if ($r.StatusCode -eq 200) { return ($r.Content | ConvertFrom-Json) }
        } catch { Start-Sleep -Milliseconds 400 }
    }
    throw "CDP endpoint did not become ready on port $Port within $Seconds s"
}

function Invoke-Cdp([System.Net.WebSockets.ClientWebSocket] $Socket, [string] $Method, $Params = @{}, [int] $ResponseTimeoutMs = 30000) {
    $id = Get-Random -Minimum 1000 -Maximum 999999
    $payload = @{ id = $id; method = $Method; params = $Params } | ConvertTo-Json -Depth 8 -Compress
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($payload)
    $Socket.SendAsync([System.ArraySegment[byte]]::new($bytes), [System.Net.WebSockets.WebSocketMessageType]::Text, $true, [Threading.CancellationToken]::None).Wait() | Out-Null

    $buffer = New-Object byte[] 65536
    $deadline = (Get-Date).AddMilliseconds($ResponseTimeoutMs)
    while ((Get-Date) -lt $deadline) {
        $accumulated = New-Object System.Text.StringBuilder
        do {
            $task = $Socket.ReceiveAsync([System.ArraySegment[byte]]::new($buffer), [Threading.CancellationToken]::None)
            $remaining = [int][math]::Max(50, ($deadline - (Get-Date)).TotalMilliseconds)
            if (-not $task.Wait($remaining)) { break }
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

function Open-CdpSocket([string] $WebSocketUrl) {
    $socket = [System.Net.WebSockets.ClientWebSocket]::new()
    $socket.ConnectAsync([Uri]$WebSocketUrl, [Threading.CancellationToken]::None).Wait()
    return $socket
}

function Get-TreeRssMiB([int] $RootPid) {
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
    foreach ($id in $ids) {
        $proc = Get-Process -Id $id -ErrorAction SilentlyContinue
        if ($proc) { $sum += $proc.WorkingSet64 }
    }
    return [math]::Round($sum / 1MB, 1)
}
