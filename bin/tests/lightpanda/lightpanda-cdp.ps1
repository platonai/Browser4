# CDP helpers for the lightpanda probes and harnesses.
#
# Unlike Chrome (and moli), lightpanda exposes a single browser-level WebSocket at
# ws://host:port/ and scopes targets to the CDP connection that created them: page commands
# must carry the sessionId returned by Target.attachToTarget(flatten = true). The helpers here
# therefore open one root socket per connection and route commands by sessionId.
#
# Dot-source from a script:  . (Join-Path $PSScriptRoot 'lightpanda-cdp.ps1')

function Get-FreePort {
    $listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, 0)
    $listener.Start()
    $port = $listener.LocalEndpoint.Port
    $listener.Stop()
    return $port
}

function Wait-LightpandaReady([int] $Port, [int] $Seconds = 40) {
    $deadline = (Get-Date).AddSeconds($Seconds)
    while ((Get-Date) -lt $deadline) {
        try {
            $r = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/json/version" -UseBasicParsing -TimeoutSec 2
            if ($r.StatusCode -eq 200) { return ($r.Content | ConvertFrom-Json) }
        } catch { Start-Sleep -Milliseconds 400 }
    }
    throw "lightpanda CDP endpoint did not become ready on port $Port within $Seconds s"
}

function New-LightpandaConnection([int] $Port) {
    $socket = [System.Net.WebSockets.ClientWebSocket]::new()
    $socket.ConnectAsync([Uri]"ws://127.0.0.1:$Port/", [Threading.CancellationToken]::None).Wait()
    return @{
        Socket   = $socket
        Buffer   = New-Object byte[] 65536
        Text     = New-Object System.Text.StringBuilder
        Pending  = $null
        NextId   = 1000
        Events   = New-Object System.Collections.Generic.List[string]
    }
}

function Read-LightpandaCdpMessage($Connection, [int] $TimeoutMs = 15000) {
    $deadline = (Get-Date).AddMilliseconds($TimeoutMs)
    while ($true) {
        if ($null -eq $Connection.Pending) {
            $Connection.Pending = $Connection.Socket.ReceiveAsync(
                [System.ArraySegment[byte]]::new($Connection.Buffer),
                [Threading.CancellationToken]::None)
        }
        $remaining = [int][math]::Max(20, ($deadline - (Get-Date)).TotalMilliseconds)
        if (-not $Connection.Pending.Wait($remaining)) { return $null }
        $result = $Connection.Pending.Result
        $Connection.Pending = $null
        if ($result.MessageType -eq [System.Net.WebSockets.WebSocketMessageType]::Close) { return $null }
        if ($result.Count -gt 0) {
            [void]$Connection.Text.Append([System.Text.Encoding]::UTF8.GetString($Connection.Buffer, 0, $result.Count))
        }
        if (-not $result.EndOfMessage) { continue }
        if ($Connection.Text.Length -eq 0) { continue }
        $text = $Connection.Text.ToString()
        [void]$Connection.Text.Clear()
        try { return ($text | ConvertFrom-Json) } catch { return $null }
    }
}

function Invoke-LightpandaCdp($Connection, [string] $Method, $Params = @{}, [string] $SessionId = '', [int] $TimeoutMs = 30000) {
    $Connection.NextId++
    $id = $Connection.NextId
    $payload = [ordered]@{ id = $id; method = $Method; params = $Params }
    if (-not [string]::IsNullOrWhiteSpace($SessionId)) { $payload['sessionId'] = $SessionId }
    $json = $payload | ConvertTo-Json -Depth 12 -Compress
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($json)
    $Connection.Socket.SendAsync(
        [System.ArraySegment[byte]]::new($bytes),
        [System.Net.WebSockets.WebSocketMessageType]::Text,
        $true,
        [Threading.CancellationToken]::None).Wait() | Out-Null

    $deadline = (Get-Date).AddMilliseconds($TimeoutMs)
    while ((Get-Date) -lt $deadline) {
        $remaining = [int][math]::Max(50, ($deadline - (Get-Date)).TotalMilliseconds)
        $msg = Read-LightpandaCdpMessage -Connection $Connection -TimeoutMs $remaining
        if ($null -eq $msg) { break }
        if ($msg.PSObject.Properties.Name -contains 'method') {
            $Connection.Events.Add([string]$msg.method)
            continue
        }
        if ($null -ne $msg.id -and [int]$msg.id -eq $id) { return $msg }
    }
    throw "CDP response timeout for $Method"
}

function Close-LightpandaConnection($Connection) {
    if ($null -eq $Connection) { return }
    try { $Connection.Socket.Dispose() } catch { }
}

function Get-LightpandaRssMiB([int] $Port, [int] $RootPid = 0) {
    # On Windows the lightpanda binary is a WSL shim, so the real process lives inside WSL and
    # is invisible to Get-CimInstance. Read it through `ps` there, scoped to this port.
    if (Get-Command wsl -ErrorAction SilentlyContinue) {
        try {
            $lines = & wsl -e bash -lc "ps -eo rss=,args=" 2>$null
            $sum = 0
            $count = 0
            foreach ($line in $lines) {
                if ($line -match '^\s*(\d+)\s+(.*)$') {
                    $rssKb = [int]$matches[1]
                    $cmd = $matches[2]
                    if ($cmd -match 'lightpanda\s+serve' -and $cmd -match "--port\s+$Port(\s|$)") {
                        $sum += $rssKb
                        $count++
                    }
                }
            }
            if ($count -gt 0) { return [math]::Round($sum / 1024, 1) }
        } catch { }
    }
    if ($RootPid -gt 0) {
        $all = @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue)
        $ids = New-Object System.Collections.Generic.HashSet[int]
        [void]$ids.Add($RootPid)
        $changed = $true
        while ($changed) {
            $changed = $false
            foreach ($p in $all) {
                if ($ids.Contains([int]$p.ParentProcessId) -and -not $ids.Contains([int]$p.ProcessId)) {
                    [void]$ids.Add([int]$p.ProcessId)
                    $changed = $true
                }
            }
        }
        $sum = 0
        foreach ($id in $ids) {
            $proc = Get-Process -Id $id -ErrorAction SilentlyContinue
            if ($proc) { $sum += $proc.WorkingSet64 }
        }
        if ($sum -gt 0) { return [math]::Round($sum / 1MB, 1) }
    }
    return $null
}

function Stop-LightpandaProcess([int] $RootPid) {
    if ($RootPid -le 0) { return }
    $p = Get-Process -Id $RootPid -ErrorAction SilentlyContinue
    if ($p) {
        try { & taskkill /PID $RootPid /T /F 2>&1 | Out-Null } catch { }
        try { Stop-Process -Id $RootPid -Force -ErrorAction SilentlyContinue } catch { }
    }
}

function ConvertTo-WslPath([string] $Path) {
    $full = [System.IO.Path]::GetFullPath($Path)
    if ($full -match '^([A-Za-z]):\\(.*)$') {
        return '/mnt/' + $matches[1].ToLowerInvariant() + '/' + ($matches[2] -replace '\\', '/')
    }
    return ($full -replace '\\', '/')
}

function Test-WslLocalHttpGet([string] $Url) {
    $out = & wsl -e bash -lc "curl -s -o /dev/null -w '%{http_code}' --max-time 3 '$Url'" 2>$null
    return ($out -match '^2\d\d$')
}

function Get-WslHostGateway {
    # The Windows address a WSL process can reach: WSL's default gateway on NAT-networked WSL.
    # Servers pinned to it are reachable from both Windows processes and lightpanda inside WSL.
    if (-not (Get-Command wsl -ErrorAction SilentlyContinue)) { return $null }
    $bash = "ip route show default | sed -n 's/.*via \([0-9.]*\).*/\1/p' | head -1"
    $out = & wsl -e bash -lc $bash 2>$null
    $ip = (($out | Select-Object -First 1) -as [string])
    if ($ip -and $ip.Trim() -match '^\d{1,3}(\.\d{1,3}){3}$') { return $ip.Trim() }
    return $null
}

function Test-WslLoopbackTcp([int] $Port) {
    # A TCP connect succeeds as soon as the relay listens on WSL's 127.0.0.1:<Port>; the upstream
    # Windows server may not be up yet (the in-test fixture server starts after this check).
    $script = "import socket;socket.create_connection(('127.0.0.1',$Port),2).close()"
    & wsl -e python3 -c $script 2>$null | Out-Null
    return ($LASTEXITCODE -eq 0)
}

function Ensure-WslRelay {
    param([Parameter(Mandatory = $true)][int[]] $Port)
    # lightpanda on Windows is a WSL shim, so its `localhost` is WSL's loopback. Servers on the
    # Windows host (MockSite on 18080, the in-test fixture server on the fixed fixture port) are
    # only reachable from lightpanda when a relay inside WSL forwards 127.0.0.1:<Port> to the
    # Windows host. Started through Win32_Process.Create so the relay is not a child of this
    # shell (and is not reaped with it). The first port is assumed to be MockSite, whose /ec/
    # endpoint must be up on the Windows host.
    if (-not (Get-Command wsl -ErrorAction SilentlyContinue)) { return $false }
    $ports = @($Port | Sort-Object -Unique)
    $mockPort = $ports[0]
    if (-not (Test-WslLocalHttpGet "http://localhost:$mockPort/ec/")) {
        try {
            $probe = Invoke-WebRequest -Uri "http://localhost:$mockPort/ec/" -UseBasicParsing -TimeoutSec 3
            if ($probe.StatusCode -ne 200) { return $false }
        } catch {
            throw "Windows MockSite on http://localhost:$mockPort/ec/ is not reachable. Start it first: pwsh ./bin/test.ps1 mock-site -Dmock.site.port=$mockPort"
        }
    }
    $missing = @($ports | Where-Object { -not (Test-WslLoopbackTcp $_) })
    if ($missing.Count -eq 0) { return $true }
    $relayScript = ConvertTo-WslPath (Join-Path $PSScriptRoot 'wsl-relay.py')
    $cmd = "wsl.exe -e python3 $relayScript $($missing -join ' ')"
    $r = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{ CommandLine = $cmd }
    if ($r.ReturnValue -ne 0) { throw "Failed to start the WSL relay (Win32_Process.Create returned $($r.ReturnValue))." }
    $deadline = (Get-Date).AddSeconds(10)
    while ((Get-Date) -lt $deadline) {
        $pending = @($missing | Where-Object { -not (Test-WslLoopbackTcp $_) })
        if ($pending.Count -eq 0) {
            if (Test-WslLocalHttpGet "http://localhost:$mockPort/ec/") { return $true }
        }
        Start-Sleep -Milliseconds 300
    }
    throw "WSL relay for port(s) $($missing -join ', ') did not become ready within 10 s (launched pid $($r.ProcessId))."
}
