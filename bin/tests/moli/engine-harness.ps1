# Shared helpers for the comparison harnesses in this directory.
#
# TEMPORARY HOME: kept in bin/tests/moli while open issues and external
# references point at these paths; migration to a generic multi-engine harness
# directory is planned - do not delete or move this file yet. The content is
# already engine-agnostic (descriptors + arm resolution only), so that move is a
# path change for the dot-source line, nothing more.
#
# Dot-source it, do not run it:
#   . (Join-Path $PSScriptRoot 'engine-harness.ps1')
#
# It owns three things the harness scripts would otherwise triplicate:
#   - engine descriptors from engines.psd1 (lookup, capability rendering, version probe);
#   - arm resolution: which arms exist on this machine, which are skipped, why;
#   - the WSL plumbing an engine that runs inside WSL needs (relay + host gateway).
#
# ASCII only: several harness entry points are invoked through Windows PowerShell 5.1,
# which decodes a BOM-less file with the ANSI code page (see AGENTS.md).

function Get-ToolVersion([string] $Command, [string[]] $VersionArgs) {
    $tool = Get-Command $Command -ErrorAction SilentlyContinue
    if (-not $tool) { return $null }
    try {
        $output = & $tool.Source @VersionArgs 2>&1 | Select-Object -First 1
        return ($output -as [string])
    } catch {
        return $null
    }
}

function Get-ChromeFileVersion {
    if (-not ($IsWindows -or $env:OS -eq 'Windows_NT')) { return $null }
    $candidates = @(
        (Join-Path $env:ProgramFiles 'Google\Chrome\Application\chrome.exe'),
        (Join-Path ${env:ProgramFiles(x86)} 'Google\Chrome\Application\chrome.exe'),
        (Join-Path $env:LOCALAPPDATA 'Google\Chrome\Application\chrome.exe')
    )
    foreach ($path in $candidates) {
        if ($path -and (Test-Path $path)) {
            return (Get-Item $path).VersionInfo.ProductVersion
        }
    }
    return $null
}

function Get-EngineDescriptor([hashtable] $Engines, [string] $Channel) {
    if ($Engines.ContainsKey($Channel)) { return $Engines[$Channel] }
    foreach ($key in $Engines.Keys) {
        if (@($Engines[$key].Aliases) -contains $Channel) { return $Engines[$key] }
    }
    # Unknown arm: a generic Chromium channel. It still runs, it is just not described.
    return @{}
}

function Format-Capabilities($Capabilities) {
    if (-not $Capabilities) { return '(undeclared)' }
    if ($Capabilities -is [System.Collections.IDictionary] -and $Capabilities.Count -eq 0) { return '(undeclared)' }
    $parts = @()
    if ($Capabilities.ContainsKey('IsChromiumBased')) {
        $parts += $(if ($Capabilities.IsChromiumBased) { 'chromium' } else { 'native-cdp' })
    }
    if ($Capabilities.ContainsKey('StealthInjectable')) {
        $parts += $(if ($Capabilities.StealthInjectable) { 'stealth' } else { 'own-stealth' })
    }
    if ($Capabilities.ContainsKey('Headed') -and -not $Capabilities.Headed) { $parts += 'headless-only' }
    if ($Capabilities.ContainsKey('Extensions') -and -not $Capabilities.Extensions) { $parts += 'no-extensions' }
    if ($Capabilities.ContainsKey('LoadsResourcesByDefault') -and -not $Capabilities.LoadsResourcesByDefault) { $parts += 'resources-off' }
    if ($null -ne $Capabilities.MaxConcurrentPages) { $parts += "max-pages=$($Capabilities.MaxConcurrentPages)" }
    if ($null -ne $Capabilities.MaxConcurrentPagesPerContext) { $parts += "max-pages/context=$($Capabilities.MaxConcurrentPagesPerContext)" }
    if ($parts.Count -eq 0) { return '(undeclared)' }
    return ($parts -join ', ')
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
    # Servers pinned to it are reachable from both Windows processes and an engine inside WSL.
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

function Get-WslRelayScript {
    # The relay lives with the lightpanda tooling; accept a local copy too so the
    # harness stays self-contained if it is ever moved.
    $candidates = @(
        (Join-Path $PSScriptRoot 'wsl-relay.py'),
        (Join-Path (Split-Path -Parent $PSScriptRoot) 'lightpanda/wsl-relay.py')
    )
    foreach ($path in $candidates) {
        if (Test-Path $path) { return $path }
    }
    return $null
}

function Ensure-WslRelay {
    param([Parameter(Mandatory = $true)][int[]] $Port)
    # A WSL-backed engine's `localhost` is WSL's loopback. Servers on the Windows
    # host (MockSite, the in-test fixture server) are only reachable when a relay
    # inside WSL forwards 127.0.0.1:<Port> to the Windows host. Started through
    # Win32_Process.Create so the relay is not a child of this shell (and is not
    # reaped with it). The first port is assumed to be MockSite, whose /ec/
    # endpoint must be up on the Windows host.
    if (-not (Get-Command wsl -ErrorAction SilentlyContinue)) {
        throw 'wsl is required for a WSL-backed arm, but no wsl command was found.'
    }
    $ports = @($Port | Where-Object { $_ -gt 0 } | Sort-Object -Unique)
    if ($ports.Count -eq 0) { return $true }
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
    $relay = Get-WslRelayScript
    if (-not $relay) {
        throw "wsl-relay.py not found next to this script or in bin/tests/lightpanda; cannot expose port(s) $($missing -join ', ') to WSL."
    }
    $relayScript = ConvertTo-WslPath $relay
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

function Resolve-ComparisonArms {
    # Decides which arms this machine can run. The baseline missing is fatal (except in
    # -DryRun, where it is only reported: the plan is what a dry run is for). A missing
    # non-baseline binary skips that arm and records why, so a three-arm run still yields
    # a report on a two-engine machine; -StrictArms turns the skip into an error.
    param(
        [hashtable] $Engines,
        [string[]] $ArmOrder,
        [string] $Baseline,
        [switch] $StrictArms,
        [switch] $DryRun
    )
    $armInfo = @{}
    $runnable = New-Object System.Collections.Generic.List[string]
    foreach ($channel in $ArmOrder) {
        $engine = Get-EngineDescriptor -Engines $Engines -Channel $channel
        $binaryCommand = [string]$engine.BinaryCommand
        $binaryExists = $true
        if ($binaryCommand) {
            $binaryExists = [bool](Get-Command $binaryCommand -ErrorAction SilentlyContinue)
        }
        $version = $null
        if ($engine.VersionCommand -and $binaryExists) {
            $version = Get-ToolVersion -Command $engine.VersionCommand -VersionArgs @($engine.VersionArgs)
        }
        $armInfo[$channel] = [ordered]@{
            id            = $channel
            kind          = [string]$engine.Kind
            aliases       = @($engine.Aliases)
            capabilities  = $engine.Capabilities
            binaryCommand = $binaryCommand
            binaryExists  = $binaryExists
            version       = $version
            note          = [string]$engine.Note
            wslFixture    = [bool]$engine.WslFixture
            processName   = [string]$engine.ProcessName
            skipped       = $false
            skipReason    = $null
            mvnProps      = @($engine.MvnProps | Where-Object { $_ })
        }
        if (-not $binaryExists) {
            $hint = if ($engine.InstallHint) { " Install it ($($engine.InstallHint))." } else { '' }
            $reason = "binary '$binaryCommand' not found on PATH.$hint"
            if ($channel -eq $Baseline) {
                if (-not $DryRun) { throw "Baseline arm '$channel': $reason" }
                Write-Warning "Baseline arm '$channel': $reason"
            } elseif ($StrictArms) {
                throw "Arm '$channel': $reason"
            } else {
                Write-Warning "Skipping arm '$channel': $reason"
                $armInfo[$channel].skipped = $true
                $armInfo[$channel].skipReason = $reason
                continue
            }
        }
        $runnable.Add($channel)
    }
    if ($runnable.Count -eq 0) { throw 'No runnable arms: every arm was skipped.' }
    return [pscustomobject]@{ ArmInfo = $armInfo; Runnable = $runnable.ToArray() }
}

function Get-EngineProcessName {
    # Windows process name used by the RSS samplers. $null means the engine has no
    # host process this run can attribute memory to (a WSL-backed engine), and the
    # caller must record that instead of reporting a silent zero.
    param($ArmInfo, [string] $Channel)
    $declared = [string]$ArmInfo[$Channel].processName
    if ($declared) { return $declared }
    if ($Channel -eq 'chrome') { return 'chrome.exe' }
    return $null
}

function Get-RotatedArms {
    # Latin-square rotation: round k starts at arm (k mod N), so no arm keeps the
    # first or the last slot and a machine slowdown lands on every arm equally.
    param([string[]] $Arms, [int] $Offset)
    $n = $Arms.Count
    if ($n -le 1) { return $Arms }
    $k = (($Offset % $n) + $n) % $n
    if ($k -eq 0) { return $Arms }
    return @(@($Arms[$k..($n - 1)]) + @($Arms[0..($k - 1)]))
}
