#!/usr/bin/env pwsh
#requires -Version 7

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# - Use $IsWindows / $IsLinux / $IsMacOS for platform detection.
# - Use "($IsWindows -or $env:OS -eq 'Windows_NT')" for PS 5.1 compat.
# - Windows-only env vars ($env:TEMP) need $env:TMPDIR fallback.
# - Guard "chcp" and other Windows-only commands behind platform checks.
# ═══════════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Acceptance test for a production (or prerelease) release of browser4-cli.

.DESCRIPTION
    Downloads, installs, exercises, uninstalls, and re-installs the global
    browser4-cli from the public OSS distribution channel.

    By default tests the latest stable release.  Use -Version to test a
    specific version (including prereleases like v4.12.0-rc.1).

    The stress suite (multi-scenarios.ps1) is opt-in via -Stress.

    The script is designed to be run in CI or locally before tagging a release.
    It simulates a real end user's journey:

      1. Create a random working directory under ${system_temp_dir}/.browser4-acceptance.
      2. Clean any pre-existing global installation.
      3. Install browser4-cli via the remote bootstrap script (as-is, no patching).
      4. Verify the CLI is on PATH after install (no manual fixups — fails if install script is broken).
      5. Smoke-test the CLI (--help, --version, config --help, agent-run --help, invalid command).
      6. Cold-start the browser server (browser4-cli open), verify server responds to health checks.
      7. Measure warm-start latency and compare against cold-start.
      8. Clean up server processes (close-all, kill-all), verify server is no longer reachable.
      9. Uninstall and verify runtime data / caches are removed.
     10. Repeat the install cycle to verify idempotency.
     11. (With -Stress) Run multi-scenarios.ps1 against the global CLI with captured output.

    KEY PRINCIPLE: This test acts like a real end user. It does NOT patch the
    install script, create missing symlinks, or manually clean up after uninstall.
    If any of those are needed, the test FAILS — because a real user would hit
    the same broken behavior.

    OUTPUT: quiet by default — one header line per step, one result line per
    check, one summary line per child process.  The install script, the CLI and
    the stress suite are captured, not echoed: their raw output goes to
    <WorkingDir>/logs/ and the whole run transcript to <WorkingDir>/logs/run.log.
    Failures stay loud (inline reason + a FAILED STEPS block in the summary,
    plus the tail of the failing child's output).  Pass -ShowDetails to stream
    every child-output line to the console for debugging.

    Running with no arguments shows this help message (safe default).

.PARAMETER WorkingDir
    Working directory for temporary artifacts.
    Default: a random subdirectory under the system temp directory
    (e.g. /tmp/.browser4-acceptance/20260611-143052-a3f2 on Unix,
    %TEMP%\.browser4-acceptance\20260611-143052-a3f2 on Windows).

.PARAMETER Stress
    Enable the multi-scenario stress suite (multi-scenarios.ps1).
    Stress tests are skipped by default.

.PARAMETER MultiScenariosIterations
    Number of iterations for the multi-scenario suite (default: 1).
    Only applies when -Stress is set.

.PARAMETER RemoveWorkingDir
    Delete the working directory on exit (default: keep it for review).
    A run with failed steps always keeps it, so <WorkingDir>/logs/ survives.

.PARAMETER ShowDetails
    Stream every line of child-process output (install script, CLI invocations,
    stress suite) to the console, and print the full step-header blocks.  This
    is the pre-4.16 firehose — useful when diagnosing a failure, unreadable for
    a normal run.  Default: off (compact output, full detail in logs/).

.PARAMETER Version
    Specific release version tag to test (e.g. "v4.12.0-rc.1" or "v4.11.0").
    When set, the install scripts are invoked with this version instead of
    downloading the latest stable release.  The release status report also
    queries the specific tag endpoint (GitHub /releases/tags/:tag, npm
    package version, OSS /download/:tag) rather than — or in addition to —
    the /latest endpoints.

    Supports prerelease tags like "v4.12.0-rc.1".  The GitHub API
    /releases/latest endpoint excludes prereleases, but /releases/tags/*
    returns them, so the report uses the tag-specific endpoint when a
    version is given.

    Default: empty (use latest stable release).

.PARAMETER Run
    Run the acceptance test with default settings (latest stable release,
    auto-generated working directory, no stress suite).  Without -Run or any
    other parameter the script shows this help message and exits — a safe
    default so that accidentally invoking the script with no arguments
    doesn't start a long-running test.

.PARAMETER Help
    Show this help message.

.EXAMPLE
    .\test-production.ps1
    (shows help — no arguments = safe default)

.EXAMPLE
    .\test-production.ps1 -Run
    (run with all defaults: latest stable, temp working dir, no stress)

.EXAMPLE
    .\test-production.ps1 -Stress

.EXAMPLE
    .\test-production.ps1 -Stress -MultiScenariosIterations 3 -RemoveWorkingDir

.EXAMPLE
    .\test-production.ps1 -Version v4.12.0-rc.1 -Stress
    (test a prerelease candidate)
#>


[CmdletBinding()]
param(
    [string] $WorkingDir = '',
    [string] $Version = '',
    [switch] $Stress,
    [int] $MultiScenariosIterations = 1,
    [switch] $RemoveWorkingDir,
    [switch] $ShowDetails,
    [switch] $Run,
    [switch] $Help
)

# Show help when called with no arguments (safe default).
if ($PSBoundParameters.Count -eq 0 -or $Help) {
    Write-Host ''
    Write-Host 'Browser4 Production Acceptance Test' -ForegroundColor Cyan
    Write-Host '────────────────────────────────────' -ForegroundColor Cyan
    Write-Host ''

    # PowerShell only binds comment-based help to a script when the help block
    # is the very first line of the file, and it must be followed by two blank
    # lines.  This script leads with a shebang so it stays executable directly
    # (./bin/test-production.ps1), which makes Get-Help render nothing but the
    # syntax line and throw the prose away.  Print the block ourselves.
    $helpText = ''
    try {
        $helpSource = Get-Content -LiteralPath $MyInvocation.MyCommand.Path -Raw -Encoding UTF8 -ErrorAction Stop
        $helpStart = $helpSource.IndexOf('<#')
        if ($helpStart -ge 0) {
            $helpEnd = $helpSource.IndexOf('#>', $helpStart)
            if ($helpEnd -gt $helpStart) {
                $helpText = $helpSource.Substring($helpStart + 2, $helpEnd - $helpStart - 2).Trim()
            }
        }
    } catch {
        # Fall through to Get-Help below.
    }

    if ($helpText) {
        Write-Host $helpText
    } else {
        Get-Help -Full $MyInvocation.MyCommand.Path
    }

    Write-Host ''
    Write-Host 'Quick start' -ForegroundColor Cyan
    Write-Host '  ./bin/test-production.ps1 -Run                 full run, latest stable release'
    Write-Host '  ./bin/test-production.ps1 -Stress              + multi-scenario stress suite'
    Write-Host '  ./bin/test-production.ps1 -Run -ShowDetails   stream every child-process line'
    exit 0
}

$ErrorActionPreference = 'Stop'
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path

# ── Console encoding: always UTF-8 ────────────────────────────────────────────
# A redirected stream starts on the Windows OEM code page (CP936 on a Chinese
# host) while CI logs and the acceptance transcript are read as UTF-8.  Under
# CP936 the decoration turns into line noise: "·" and "─" become "??" (A1 A4 /
# A1 A5 read as UTF-8) and "═" becomes "?T" (A8 54 — the 0x54 is a literal 'T').
# Same pin as bin/test.ps1; the pwsh children this runner starts inherit their
# own console, so the pin here keeps this runner's own output readable.
try {
    if ([Console]::OutputEncoding.CodePage -ne 65001) {
        [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
    }
} catch {
    # A host without a usable console must not fail the run over an encoding.
}

# Resolve the repo root for informational purposes only — do NOT require it.
# This script is designed to run from any location with a globally-installed
# browser4-cli.  Sibling scripts are resolved relative to $ScriptDir, and
# remote fallbacks are used when they are missing.
$RepoRoot = if (Test-Path (Join-Path $ScriptDir '..' 'pom.xml')) {
    Resolve-Path (Join-Path $ScriptDir '..')
} else {
    $null
}

# ─────────────────────────────────────────────────────
# Resolve working directory — default to a random
# subdirectory under the system temp dir so each
# run is isolated without the caller needing to supply
# a unique path.
# ─────────────────────────────────────────────────────
if (-not $WorkingDir) {
    $acceptanceRoot = Join-Path ([System.IO.Path]::GetTempPath()) '.browser4-acceptance'
    $timestamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $randomSuffix = -join ((48..57) + (97..102) | Get-Random -Count 8 | ForEach-Object { [char]$_ })
    $WorkingDir = Join-Path $acceptanceRoot "$timestamp-$randomSuffix"
}

# ─────────────────────────────────────────────────────
# Output mode + run log
#
# A full acceptance run used to echo every line the install script, the CLI
# and the stress suite produced — thousands of lines per run, with the one
# failing check buried in the middle of them.  The default is now compact:
# one header line per step, one result line per check, one summary line per
# child process; raw child output is captured under <WorkingDir>/logs/.
# -ShowDetails restores the old firehose for debugging.
# ─────────────────────────────────────────────────────
$script:ShowDetails = [bool]$ShowDetails
$script:LogDir      = Join-Path $WorkingDir 'logs'
$script:RunLogPath  = Join-Path $script:LogDir 'run.log'
$script:RunLogReady = $false

# Failed steps are recorded so the final summary can list them with their
# reason instead of leaving the operator to scroll back through the output.
$script:FailedStepRecords = [System.Collections.Generic.List[object]]::new()

# ─────────────────────────────────────────────────────
# OS detection — use PS7 automatic variables where
# available, fall back to manual detection on PS 5.1.
# Avoid assigning to $IsLinux / $IsWindows / $IsMacOS
# directly because they are read-only in PS 7+.
# ─────────────────────────────────────────────────────
if ($PSVersionTable.PSVersion.Major -ge 6) {
    $script:OSWin   = $IsWindows
    $script:OSLinux = $IsLinux
    $script:OSMac   = $IsMacOS
} else {
    $script:OSWin   = [System.Environment]::OSVersion.Platform -eq 'Win32NT'
    $script:OSMac   = $false
    $script:OSLinux = $false
}

# ─────────────────────────────────────────────────────
# Platform-specific paths
# $env:TEMP / $env:LOCALAPPDATA / $env:APPDATA are
# Windows concepts and may be $null on Linux/macOS.
# Resolve them once at the top so Join-Path never
# receives a null Path argument.
# ─────────────────────────────────────────────────────
$script:TempDir = if ($env:TEMP) {
    $env:TEMP
} elseif ($env:TMPDIR) {
    $env:TMPDIR
} else {
    '/tmp'
}
$script:LocalAppData = if ($env:LOCALAPPDATA) {
    $env:LOCALAPPDATA
} else {
    Join-Path $env:HOME '.local'
}
$script:AppData = if ($env:APPDATA) {
    $env:APPDATA
} else {
    $env:HOME  # ~/.browser4 lives under HOME on Linux/macOS
}

# ─────────────────────────────────────────────────────
# Constants
# ─────────────────────────────────────────────────────
$InstallPs1Url = 'https://browser4.oss-cn-beijing.aliyuncs.com/scripts/install-browser4-cli.ps1'
$InstallShUrl  = 'https://browser4.oss-cn-beijing.aliyuncs.com/scripts/install-browser4-cli.sh'

# Documented default server endpoint.  This is a LAST-RESORT fallback only:
# the CLI's built-in default is not stable across releases (`CliState::default()`
# ships `http://localhost:8182`), and a user may point `config.json` at any port.
# Every health check below therefore resolves the endpoint the CLI actually
# recorded — see Get-ServerBaseUrlCandidates — instead of hardcoding this one.
$ServerBaseUrl = 'http://localhost:18182'
$ServerHealthUrl = "$ServerBaseUrl/actuator/health"

# The CLI's historical built-in default, kept as a fallback candidate so a
# server launched without a `config.json` in the test sandbox is still found.
$LegacyServerBaseUrl = 'http://localhost:8182'

# Set once a health probe has observed a live server, so the later
# "is the server down?" checks target the same endpoint instead of re-guessing.
$script:ActiveServerBaseUrl = ''

# The user's real ~/.browser4 (read-only — never modified by this test).
# Used only as a source for copying config into the test sandbox.
$UserBrowser4Home = if ($OSWin) { Join-Path $env:USERPROFILE '.browser4' } else { Join-Path $env:HOME '.browser4' }

# Test-specific data directories — isolated from the user's real ~/.browser4.
# These are set both as script variables AND exported as environment variables
# so the Rust CLI (state.rs) picks them up and routes all state/runtime data
# into the working directory instead of the user's home.
$Browser4Home  = Join-Path $WorkingDir 'state'       # BROWSER4_CLI_STATE_DIR
$RuntimeDataDir = Join-Path $WorkingDir 'runtime'    # BROWSER4_RUNTIME_DIR

# Save original env-var values so we can restore them on exit.
# Process-level env vars set in a script persist after the script exits
# and would leak into the calling shell if not restored.
$_prevBrowser4CliStateDir = [System.Environment]::GetEnvironmentVariable('BROWSER4_CLI_STATE_DIR')
$_prevBrowser4RuntimeDir  = [System.Environment]::GetEnvironmentVariable('BROWSER4_RUNTIME_DIR')
$_prevBrowser4ServerOpts  = [System.Environment]::GetEnvironmentVariable('BROWSER4_SERVER_OPTS')
$_prevBrowser4AutoUpgrade = [System.Environment]::GetEnvironmentVariable('BROWSER4_AUTO_UPGRADE')

# Export environment variables so the CLI binary uses the test sandbox.
# - BROWSER4_CLI_STATE_DIR  → state directory (cli-state.json, sessions/)
# - BROWSER4_RUNTIME_DIR    → runtime bundle & download cache
# - BROWSER4_SERVER_OPTS    → JVM options for the backend server
#   (app.name tag distinguishes test-server instances from production ones)
# - BROWSER4_AUTO_UPGRADE   → off: the tested binary is a *release* build, so
#   the default `notify` policy would print an upgrade hint on stderr whenever
#   a newer release exists, polluting assertions and adding a network probe.
$env:BROWSER4_CLI_STATE_DIR = $Browser4Home
$env:BROWSER4_RUNTIME_DIR   = $RuntimeDataDir
$env:BROWSER4_SERVER_OPTS   = '-Dapp.name=browser4-acceptance-test'
$env:BROWSER4_AUTO_UPGRADE  = 'off'

# ─────────────────────────────────────────────────────
# State tracking
# ─────────────────────────────────────────────────────
$TotalSteps  = 0
$PassedSteps = 0
$FailedSteps = 0

# ─────────────────────────────────────────────────────
# Output layer
#
# Every helper here follows one rule: the console gets what a human needs to
# follow the run (one line per step / per check / per child process), while the
# run log gets everything.  Raw child output is never echoed verbatim unless
# -ShowDetails is set, or unless the child FAILED (then its tail is shown —
# that is the key information a failure report must not bury).
# ─────────────────────────────────────────────────────

<#
.SYNOPSIS
    Append one line (or a block) to the run transcript.

.DESCRIPTION
    The transcript is the full-fidelity record of the run; the console is the
    digest.  Failures, child-process output, and resolved paths all land here
    even when the console stays quiet.  Tolerates being called before the log
    directory exists (and in unit tests, where it may not be configured at all).
#>
function Add-RunLog {
    param([string]$Text)
    if (-not $script:RunLogPath) { return }
    try {
        if (-not $script:RunLogReady) {
            $dir = Split-Path -Parent $script:RunLogPath
            if ($dir -and -not (Test-Path $dir)) {
                New-Item -ItemType Directory -Path $dir -Force | Out-Null
            }
            $script:RunLogReady = $true
        }
        Add-Content -Path $script:RunLogPath -Value $Text -Encoding UTF8 -ErrorAction SilentlyContinue
    } catch {
        # Logging must never fail the run.
    }
}

<#
.SYNOPSIS
    Collapse arbitrary command output into a single readable line.

.DESCRIPTION
    Child processes emit newlines, Windows CRLF, and — for progress bars —
    lone CRs followed by a redraw ("▶ scenario … `r⏳ 12s / 600s").  Splitting
    only on newlines therefore yields a single multi-kilobyte "line" for a
    spinner.  This keeps the LAST CR segment (the current redraw), flattens
    whitespace, and truncates with an ellipsis.
#>
function Format-OneLine {
    param(
        [string]$Text,
        [int]$MaxChars = 160
    )
    if (-not $Text) { return '' }
    # Keep the last carriage-return segment: progress redraws overwrite in place.
    $lastCr = $Text.LastIndexOf("`r")
    if ($lastCr -ge 0 -and $lastCr -lt ($Text.Length - 1)) {
        $Text = $Text.Substring($lastCr + 1)
    }
    $flat = ($Text -replace "`r", ' ' -replace "`n", ' ' -replace '\s+', ' ').Trim()
    if ($MaxChars -gt 3 -and $flat.Length -gt $MaxChars) {
        $flat = $flat.Substring(0, $MaxChars - 1) + '…'
    }
    return $flat
}

<#
.SYNOPSIS
    Split raw child output into printable lines (CR-aware, blank-stripped).
#>
function Get-CleanLines {
    param(
        [string]$Text,
        [int]$MaxChars = 200
    )
    if (-not $Text) { return @() }
    return @(
        [regex]::Split($Text, "`r`n|`r|`n") |
            ForEach-Object { Format-OneLine -Text $_ -MaxChars $MaxChars } |
            Where-Object { $_ }
    )
}

<#
.SYNOPSIS
    Print a line only when -ShowDetails is set.

.DESCRIPTION
    For context that is useful while debugging but noise during a normal run
    (resolved URLs, install paths, poll progress).
#>
function Write-Detail {
    param([string]$Message)
    Add-RunLog "    · $Message"
    if ($script:ShowDetails) {
        Write-Host "    · $Message" -ForegroundColor DarkGray
    }
}

<#
.SYNOPSIS
    Report a child process's output without flooding the console.

.DESCRIPTION
    Default: one summary line (line count + last meaningful line).
    -Failed: the tail of the output, so the actual error is on screen.
    -ShowDetails: every line.

    -LogFile records where the untouched output lives, so a reader can go from
    "install script failed" to the exact failure without re-running.

.PARAMETER Label
    Human name of the child, e.g. 'install script'.  Used in every message.

.PARAMETER Text
    The captured output (stdout + stderr, either joined or as an array).

.PARAMETER LogFile
    Path the raw output was written to, if any.

.PARAMETER Failed
    Show the tail instead of the one-line summary.

.PARAMETER TailLines
    How many trailing lines to show when -Failed (default 12).
#>
function Write-ChildOutput {
    param(
        [string]$Label,
        [string]$Text,
        [string]$LogFile = '',
        [switch]$Failed,
        [int]$TailLines = 12
    )

    # Accept arrays (e.g. native-command captures) as well as single strings.
    $raw = if ($Text -is [array]) { ($Text | ForEach-Object { "$_" }) -join "`n" } else { "$Text" }
    if ($raw.Trim()) { Add-RunLog "--- $Label ---`n$raw" }

    $lines = @(Get-CleanLines -Text $raw)
    $where = if ($LogFile) { " ($LogFile)" } else { '' }

    if ($lines.Count -eq 0) {
        if ($Failed) {
            Write-WarningMsg "$Label produced no output$where"
        } else {
            Write-Detail "$Label`: no output"
        }
        return
    }

    if ($script:ShowDetails) {
        Write-Info "$Label output ($($lines.Count) lines)$where"
        foreach ($line in $lines) { Write-Host "      $line" -ForegroundColor DarkGray }
        return
    }

    if ($Failed) {
        $tail = @($lines | Select-Object -Last ([Math]::Max(1, $TailLines)))
        Write-WarningMsg "$Label — failure output, last $($tail.Count) of $($lines.Count) lines$($where):"
        foreach ($line in $tail) { Write-Host "      $line" -ForegroundColor DarkYellow }
        return
    }

    # Compact success: one line that proves something real happened.  The
    # step-result line next to it already says pass/fail; this says what the
    # child actually printed, without the other N-1 lines.
    $unit = if ($lines.Count -eq 1) { 'line' } else { 'lines' }
    Write-Info "$Label`: $($lines.Count) $unit$where · last: $(Format-OneLine -Text $lines[-1] -MaxChars 100)"
}

function Write-StepHeader {
    param([string]$Title)
    Add-RunLog ''
    Add-RunLog "━━ $Title"
    Write-Host ''
    if ($script:ShowDetails) {
        Write-Host ('━' * 60) -ForegroundColor Cyan
        Write-Host "  $Title" -ForegroundColor Cyan
        Write-Host ('━' * 60) -ForegroundColor Cyan
        return
    }
    # One line instead of three: '── CYCLE 1 · STEP H — open (cold start) ──────'
    $pad = 62 - $Title.Length
    $rule = if ($pad -gt 0) { ' ' + ('─' * $pad) } else { '' }
    Write-Host "── $Title$rule" -ForegroundColor Cyan
}

function Write-StepResult {
    param(
        [string]$Step,
        [bool]$Passed,
        [string]$Detail = ''
    )
    $script:TotalSteps++
    if ($Passed) {
        $script:PassedSteps++
        $icon = '✅'
        $color = 'Green'
    } else {
        $script:FailedSteps++
        $icon = '❌'
        $color = 'Red'
        # Remember the failure so the summary can list it.  Lazily created so
        # the AST-extracted unit tests can call this function standalone.
        if (-not $script:FailedStepRecords) {
            $script:FailedStepRecords = [System.Collections.Generic.List[object]]::new()
        }
        # Tag the record with the cycle so the summary's FAILED STEPS block can
        # distinguish cycle 1's failure from cycle 2's failure of the same step.
        $recordStep = if ($script:StepContext) { "$Step [$script:StepContext]" } else { $Step }
        $script:FailedStepRecords.Add([PSCustomObject]@{ Step = $recordStep; Detail = $Detail })
    }
    $msg = "  $icon $Step"
    if ($Detail) { $msg += "  |  $Detail" }
    Add-RunLog $msg
    Write-Host $msg -ForegroundColor $color
}

function Write-Info {
    param([string]$Message)
    Add-RunLog "    › $Message"
    Write-Host "    › $Message" -ForegroundColor DarkGray
}

function Write-WarningMsg {
    param([string]$Message)
    Add-RunLog "    ⚠ $Message"
    Write-Host "    ⚠ $Message" -ForegroundColor Yellow
}

<#
.SYNOPSIS
    True when the console can redraw a line in place.

.DESCRIPTION
    In-place progress (a `r redraw) is a nice touch on a terminal and pure
    garbage in a CI log or a redirected transcript, so it is gated on that.
#>
function Test-InteractiveHost {
    try {
        return (-not [Console]::IsOutputRedirected) -and ($Host.Name -eq 'ConsoleHost')
    } catch {
        return $false
    }
}

function Assert-OutputContains {
    param(
        [string]$Output,
        [string]$Pattern,
        [string]$Description = $Pattern
    )
    if ($Output -match [regex]::Escape($Pattern)) {
        return $true
    }
    # One line each: a dumped 500-char multi-line blob made every assertion
    # failure look like a crash instead of "expected 'Usage:', got this".
    Write-WarningMsg "Expected output to contain: $Description"
    Write-WarningMsg "Actual output: $(Format-OneLine -Text $Output -MaxChars 220)"
    return $false
}

function Assert-ExitOk {
    param([int]$ExitCode)
    return $ExitCode -eq 0
}

function Invoke-CliCommand {
    param(
        [string[]]$Arguments,
        [int]$TimeoutSeconds = 120,
        [switch]$IgnoreExitCode
    )
    $sw = [Diagnostics.Stopwatch]::StartNew()
    try {
        # Resolve the executable path.  Start-Process handles .cmd wrappers
        # and .exe files equally well when given the full path.
        $exe = (Get-Command 'browser4-cli' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1).Source
        if (-not $exe) { $exe = 'browser4-cli' }

        $tmpOut = Join-Path $TempDir 'b4cli-stdout.txt'
        $tmpErr = Join-Path $TempDir 'b4cli-stderr.txt'
        Remove-Item $tmpOut, $tmpErr -Force -ErrorAction SilentlyContinue

        $proc = Start-Process `
            -FilePath $exe `
            -ArgumentList $Arguments `
            -NoNewWindow `
            -PassThru `
            -RedirectStandardOutput $tmpOut `
            -RedirectStandardError $tmpErr

        $completed = $proc.WaitForExit($TimeoutSeconds * 1000)
        if (-not $completed) {
            Write-WarningMsg "Command timed out after ${TimeoutSeconds}s — killing process (PID $($proc.Id))"
            $proc.Kill($true) | Out-Null
            $proc.WaitForExit(5000) | Out-Null
        }

        $stdout = Get-Content -Path $tmpOut -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
        $stderr = Get-Content -Path $tmpErr -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
        Remove-Item $tmpOut, $tmpErr -Force -ErrorAction SilentlyContinue

        $combined = (@($stdout, $stderr) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }) -join "`n"

        $sw.Stop()
        return [PSCustomObject]@{
            ExitCode = if ($completed) { [int]$proc.ExitCode } else { -1 }
            Output   = $combined.Trim()
            Stdout   = if ($stdout) { $stdout.Trim() } else { '' }
            Stderr   = if ($stderr) { $stderr.Trim() } else { '' }
            Elapsed  = $sw.Elapsed
        }
    } catch {
        $sw.Stop()
        return [PSCustomObject]@{
            ExitCode = -1
            Output   = "Command failed: $_"
            Stdout   = ''
            Stderr   = "Command failed: $_"
            Elapsed  = $sw.Elapsed
        }
    }
}

function Invoke-PwshScriptWithTimeout {
    param(
        [string]$ScriptPath,
        [int]$TimeoutSeconds = 90
    )
    # Run a PowerShell script under a hard wall-clock timeout so a
    # misbehaving cleanup script (stuck subprocess, leftover prompt)
    # can never hang the acceptance harness.  Mirrors Invoke-CliCommand.
    $pwshExe = (Get-Command 'pwsh' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1).Source
    if (-not $pwshExe) {
        Write-WarningMsg "pwsh not found — cannot run $ScriptPath"
        return $null
    }

    $tmpOut = Join-Path $TempDir 'remove-script-stdout.txt'
    $tmpErr = Join-Path $TempDir 'remove-script-stderr.txt'
    Remove-Item $tmpOut, $tmpErr -Force -ErrorAction SilentlyContinue

    try {
        $proc = Start-Process `
            -FilePath $pwshExe `
            -ArgumentList @('-NoProfile', '-File', $ScriptPath) `
            -NoNewWindow `
            -PassThru `
            -RedirectStandardOutput $tmpOut `
            -RedirectStandardError $tmpErr

        $completed = $proc.WaitForExit($TimeoutSeconds * 1000)
        if (-not $completed) {
            Write-WarningMsg "$(Split-Path -Leaf $ScriptPath) timed out after ${TimeoutSeconds}s — killed (PID $($proc.Id))"
            $proc.Kill($true) | Out-Null
            $proc.WaitForExit(5000) | Out-Null
        }

        $stdout = Get-Content -Path $tmpOut -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
        $stderr = Get-Content -Path $tmpErr -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
        return [PSCustomObject]@{
            ExitCode = if ($completed) { [int]$proc.ExitCode } else { -1 }
            Output   = (@($stdout, $stderr) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }) -join "`n"
            TimedOut = -not $completed
        }
    } catch {
        Write-WarningMsg "Could not run $ScriptPath : $_"
        return $null
    } finally {
        Remove-Item $tmpOut, $tmpErr -Force -ErrorAction SilentlyContinue
    }
}

function Invoke-CliCommandAsync {
    param(
        [string[]]$Arguments,
        [int]$TimeoutSeconds = 30
    )
    # Locate the actual executable to pass to Start-Process.
    # Use Select-Object -First 1 in case multiple browser4-cli
    # commands exist on PATH (e.g. npm version + standalone binary).
    $exe = (Get-Command 'browser4-cli' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1).Source
    if (-not $exe) { $exe = 'browser4-cli' }

    # Use unique file names per invocation so overlapping async calls
    # never clobber each other's output.
    $outFile = Join-Path $TempDir "b4cli-async-$([System.IO.Path]::GetRandomFileName()).stdout.txt"
    $errFile = Join-Path $TempDir "b4cli-async-$([System.IO.Path]::GetRandomFileName()).stderr.txt"

    $proc = Start-Process `
        -FilePath $exe `
        -ArgumentList $Arguments `
        -NoNewWindow `
        -PassThru `
        -RedirectStandardOutput $outFile `
        -RedirectStandardError $errFile

    # Attach output paths so Wait-ProcessAndCollect can find them.
    $proc | Add-Member -NotePropertyName '_StdoutFile' -NotePropertyValue $outFile
    $proc | Add-Member -NotePropertyName '_StderrFile' -NotePropertyValue $errFile

    return $proc
}

function Wait-ProcessAndCollect {
    param(
        [System.Diagnostics.Process]$Process,
        [int]$TimeoutSeconds = 30
    )
    if (-not $Process.WaitForExit($TimeoutSeconds * 1000)) {
        $Process.Kill($true) | Out-Null
        $Process.WaitForExit(5000) | Out-Null
    }
    $outFile = $Process._StdoutFile
    $errFile = $Process._StderrFile
    $stdout = Get-Content -Path $outFile -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
    $stderr = Get-Content -Path $errFile -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
    Remove-Item $outFile, $errFile -Force -ErrorAction SilentlyContinue

    $combined = (@($stdout, $stderr) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }) -join "`n"
    return [PSCustomObject]@{
        ExitCode = [int]$Process.ExitCode
        Output   = $combined.Trim()
        Stdout   = $stdout.Trim()
        Stderr   = $stderr.Trim()
    }
}

function Get-CliCommandAsyncOutput {
    param([System.Diagnostics.Process]$Process)
    # Read what an async CLI invocation has produced so far WITHOUT waiting for
    # it and WITHOUT deleting its redirect files.  A failed `open` otherwise has
    # no diagnostics at all, because `Invoke-CliCommandAsync` attaches the
    # output files to the process and nothing ever reads them.
    $stdout = Get-Content -Path $Process._StdoutFile -Raw -Encoding UTF8 -ErrorAction SilentlyContinue
    $stderr = Get-Content -Path $Process._StderrFile -Raw -Encoding UTF8 -ErrorAction SilentlyContinue

    $exited = $true
    $exitCode = $null
    try {
        $exited = $Process.HasExited
        if ($exited) { $exitCode = [int]$Process.ExitCode }
    } catch {
        # Stale process object — treat whatever we read as final.
    }

    return [PSCustomObject]@{
        Exited   = $exited
        ExitCode = $exitCode
        Stdout   = if ($stdout) { $stdout.Trim() } else { '' }
        Stderr   = if ($stderr) { $stderr.Trim() } else { '' }
    }
}

function Remove-CliCommandAsyncOutput {
    param([System.Diagnostics.Process]$Process)
    # Best effort: while `open` is still running the files stay locked on
    # Windows, the delete fails, and the next step can still read them.
    Remove-Item $Process._StdoutFile, $Process._StderrFile -Force -ErrorAction SilentlyContinue
}

function Get-RuntimeBundleDir {
    # Locate the installed runtime bundle so callers can report where it lives,
    # tail `logs/pulsar.log` from it, or delete it to force the cold-start
    # download path.
    #
    # Layouts, newest first:
    #   current : {runtime data dir}/runtime/{tag}/  holding
    #             lib/Browser4Bundle.jar — plus runtime/bin/java[.exe]
    #   legacy  : a `browser4-bundle` directory holding Browser4Bundle.jar
    #
    # The previous implementation probed only the legacy shape, so it never
    # matched an installed runtime: `open (warm start)` was always reported as
    # "skipped (bundle not cached)", a failed cold start lost its server-log
    # tail, and the cold-start download path was never actually exercised.
    $searchRoots = @($RuntimeDataDir, $Browser4Home)
    if ($OSWin) {
        $searchRoots += Join-Path $AppData 'browser4'
        $searchRoots += Join-Path $LocalAppData 'browser4'
    }

    foreach ($root in $searchRoots) {
        if (-not (Test-Path $root)) { continue }

        $versionsRoot = Join-Path $root 'runtime'
        if (Test-Path $versionsRoot) {
            # Prefer the version the CLI recorded as current, then any other
            # versioned install, newest first.
            $candidates = @()
            $currentTagFile = Join-Path $versionsRoot 'current.tag'
            if (Test-Path $currentTagFile) {
                $tag = Get-Content -Path $currentTagFile -Raw -ErrorAction SilentlyContinue
                if ($tag) { $candidates += (Join-Path $versionsRoot $tag.Trim()) }
            }
            $candidates += @(Get-ChildItem -Path $versionsRoot -Directory -ErrorAction SilentlyContinue |
                    Sort-Object LastWriteTime -Descending |
                    ForEach-Object { $_.FullName })

            foreach ($candidate in $candidates) {
                if (-not $candidate) { continue }
                if (Test-Path (Join-Path (Join-Path $candidate 'lib') 'Browser4Bundle.jar')) {
                    return $candidate
                }
            }
        }

        # Legacy layout (pre-versioned installs and local dev bundles).
        $legacy = Get-ChildItem -Path $root -Recurse -Directory -Filter 'browser4-bundle' -ErrorAction SilentlyContinue |
            Where-Object { Test-Path (Join-Path $_.FullName 'Browser4Bundle.jar') } |
            Select-Object -First 1
        if ($legacy) { return $legacy.FullName }
    }

    return $null
}

# ═══════════════════════════════════════════════════════════════
# NEW: Health-check-based server readiness
# ═══════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Return the ordered, de-duplicated list of server base URLs worth probing.

.DESCRIPTION
    The CLI's default server port is NOT fixed: the documented default is
    18182, `CliState::default()` ships 8182, and a user's `config.json` can
    point anywhere.  Hardcoding one port made every `open` health check fail
    on a clean sandbox even though the server was up and serving, so the
    endpoint is resolved from what the CLI itself recorded — falling back to
    the known defaults only when nothing is found.

    Sources, in priority order:
      1. The endpoint already observed healthy during this run.
      2. `cli-state.json` / `cli-managed-processes.json` in the test sandbox
         (written by the CLI when it launches or adopts a server).
      3. The user's real `~/.browser4/config.json` `server` value (read-only).
      4. The documented default (18182), then the CLI's built-in 8182.
#>
function Get-ServerBaseUrlCandidates {
    $candidates = [System.Collections.Generic.List[string]]::new()

    if ($script:ActiveServerBaseUrl) { $candidates.Add($script:ActiveServerBaseUrl) }

    foreach ($file in @(
            (Join-Path $Browser4Home 'cli-state.json'),
            (Join-Path $Browser4Home 'cli-managed-processes.json')
        )) {
        if (-not (Test-Path $file)) { continue }
        try {
            $data = Get-Content -Path $file -Raw -Encoding UTF8 -ErrorAction Stop | ConvertFrom-Json
            if ($data.baseUrl) { $candidates.Add([string]$data.baseUrl) }
            foreach ($proc in @($data.processes)) {
                if ($proc -and $proc.baseUrl) { $candidates.Add([string]$proc.baseUrl) }
            }
        } catch {
            # Partially written or mid-update state file — retry on the next poll.
        }
    }

    $userConfigJson = Join-Path $UserBrowser4Home 'config.json'
    if (Test-Path $userConfigJson) {
        try {
            $cfg = Get-Content -Path $userConfigJson -Raw -Encoding UTF8 -ErrorAction Stop | ConvertFrom-Json
            if ($cfg.server) { $candidates.Add([string]$cfg.server) }
        } catch {
            # Unreadable user config is not fatal — fall through to the defaults.
        }
    }

    $candidates.Add($ServerBaseUrl)
    $candidates.Add($LegacyServerBaseUrl)

    return @($candidates |
        Where-Object { $_ } |
        ForEach-Object { ([string]$_).Trim().TrimEnd('/') } |
        Where-Object { $_ -match '^https?://' } |
        Select-Object -Unique)
}

<#
.SYNOPSIS
    Return the first server base URL that currently answers /actuator/health,
    or $null when nothing responds.

.DESCRIPTION
    Used for the shutdown checks ("prove the server is gone").  Deliberately
    does not cache a negative result, so a server that is still shutting down
    is re-probed on the next caller invocation.
#>
function Test-ServerReachable {
    param([int]$TimeoutSeconds = 3)
    foreach ($base in (Get-ServerBaseUrlCandidates)) {
        try {
            $response = Invoke-WebRequest -Uri "$base/actuator/health" -TimeoutSec $TimeoutSeconds -UseBasicParsing -ErrorAction Stop
            if ($response.StatusCode -eq 200) { return $base }
        } catch {
            # Not listening / not healthy — try the next candidate.
        }
    }
    return $null
}

<#
.SYNOPSIS
    Poll the Browser4 server health endpoint until it responds or times out.

.DESCRIPTION
    Probes every candidate endpoint from Get-ServerBaseUrlCandidates
    (/actuator/health) with exponential backoff, re-resolving the candidates
    on every attempt so the real endpoint is picked up as soon as the CLI
    records it.  Returns an object with .Healthy (bool), .BaseUrl (the
    endpoint that answered, or the last one tried), .Elapsed, .Content and
    .LastError.

    This replaces brittle Start-Sleep-based polling with a real readiness
    check — exactly what the CLI itself and Docker healthcheck use.

    Quiet by design: a cold start polls for up to two minutes and each failed
    probe carries a multi-line Invoke-RestMethod exception, which used to be
    printed once per attempt.  On a terminal the wait is a single redrawn
    progress line; in a log the interesting facts are the final result and
    .LastError, which the caller prints only when the wait fails.
#>
function Wait-ServerHealthy {
    param(
        [string]$BaseUrl = '',
        [int]$TimeoutSeconds = 120
    )
    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    $sleep = 1
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $lastStatus = ''
    $lastBaseUrl = ''
    $lastError = ''
    $interactive = Test-InteractiveHost

    while (([DateTime]::UtcNow) -lt $deadline) {
        # Re-resolve on every attempt: `open` writes its state file only after
        # the server is up, so the first polls may have to fall back.
        $targets = if ($BaseUrl) { @($BaseUrl.TrimEnd('/')) } else { @(Get-ServerBaseUrlCandidates) }

        foreach ($target in $targets) {
            $lastBaseUrl = $target
            try {
                # Invoke-RestMethod parses the JSON response directly into a
                # PSCustomObject — avoids the byte[]-vs-string inconsistency
                # that Invoke-WebRequest + ConvertFrom-Json can hit when the
                # server returns a compressed or chunked response on Windows.
                $healthData = Invoke-RestMethod -Uri "$target/actuator/health" -TimeoutSec 5 -ErrorAction Stop

                if ($healthData.status -eq 'UP') {
                    $script:ActiveServerBaseUrl = $target
                    $sw.Stop()
                    if ($interactive) { Clear-ProgressLine }
                    return [PSCustomObject]@{
                        Healthy   = $true
                        BaseUrl   = $target
                        Elapsed   = $sw.Elapsed
                        Content   = ($healthData | ConvertTo-Json -Compress)
                        LastError = ''
                    }
                }

                # Status field present but not UP (e.g. DOWN, OUT_OF_SERVICE)
                $lastStatus = $healthData.status
                $lastError = "status=$($healthData.status) at $target"
                Write-Detail "health: status=$lastStatus at $target (waiting for UP)"
            } catch {
                # Server not reachable, non-2xx, or invalid JSON — all expected
                # during startup.  Keep the real cause for the caller; do not
                # print the exception on every poll.
                $lastError = Format-OneLine -Text "$_" -MaxChars 200
                Write-Detail "health: not ready at $target — $lastError"
            }
        }

        if ($interactive) {
            $waited = [Math]::Floor($sw.Elapsed.TotalSeconds)
            $label = if ($lastStatus) { "status=$lastStatus" } else { 'waiting for server' }
            Write-Host "`r    ⏳ $label … ${waited}s / ${TimeoutSeconds}s" -NoNewline -ForegroundColor DarkGray
        }

        $remaining = ($deadline - [DateTime]::UtcNow).TotalSeconds
        if ($remaining -le 0) { break }
        $sleep = [Math]::Min($sleep * 1.5, 15)
        Start-Sleep -Seconds ([Math]::Min($sleep, $remaining))
    }

    if ($interactive) { Clear-ProgressLine }
    $sw.Stop()
    return [PSCustomObject]@{
        Healthy   = $false
        BaseUrl   = $lastBaseUrl
        Elapsed   = $sw.Elapsed
        Content   = ''
        LastError = if ($lastError) { $lastError } else { 'no endpoint answered /actuator/health' }
    }
}

<#
.SYNOPSIS
    End an in-place progress line (no-op when nothing was drawn).
#>
function Clear-ProgressLine {
    if (-not (Test-InteractiveHost)) { return }
    Write-Host "`r$(' ' * 60)`r" -NoNewline
}

# ═══════════════════════════════════════════════════════════════
# NEW: Install from remote bootstrap script (no patching)
# ═══════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Download and execute the remote install script AS-IS.

.DESCRIPTION
    Downloads the platform-appropriate install script and runs it without
    any modifications.  If the published script has bugs (e.g. PS7-incompatible
    variable names), this function will surface them by returning $false —
    just as a real user would encounter them.

    This replaces the old inline install logic that patched the downloaded
    script, created missing .cmd wrappers, and manually created symlinks.

    The script's own output (download progress, backend install, PATH notes)
    used to be inherited straight onto the console — several hundred lines per
    install, four installs per run.  It is captured to -LogFile instead and
    reduced to one summary line; on failure its tail is printed, because that
    tail is where the actual error is.

.PARAMETER LogFile
    Where to write the install script's raw stdout/stderr.  Defaults to a file
    under <WorkingDir>/logs/.
#>
function Invoke-InstallFromRemoteScript {
    param([string]$LogFile = '')

    if (-not $LogFile) {
        $LogFile = Join-Path $script:LogDir ("install-{0}.log" -f (Get-Date -Format 'HHmmss-fff'))
    }
    if ($script:LogDir -and -not (Test-Path $script:LogDir)) {
        New-Item -ItemType Directory -Path $script:LogDir -Force | Out-Null
    }

    Write-Info 'Installing via the remote bootstrap script (unmodified) …'
    $installOutput = ''

    try {
        if ($OSWin) {
            Write-Detail "URL: $InstallPs1Url"
            $installScript = Join-Path $TempDir 'install-browser4-cli.ps1'
            Invoke-WebRequest -Uri $InstallPs1Url -OutFile $installScript -UseBasicParsing -ErrorAction Stop
            Write-Detail "Downloaded install script to $installScript"

            # Run the script AS-IS.  No variable-name patches, no workarounds.
            # If the published script is broken, the test MUST fail.
            # $LASTEXITCODE is NOT set when invoking .ps1 scripts with & —
            # use Start-Process to capture the actual exit code.
            $psArgs = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $installScript)
            if ($Version) {
                Write-Detail "Installing specific version: $Version"
                $psArgs += @('-Version', $Version)
            }
            # Redirect both streams: the install script downloads a CLI binary
            # and then a runtime bundle, and would otherwise own the console.
            $installProc = Start-Process -FilePath 'powershell.exe' -ArgumentList $psArgs -Wait -NoNewWindow -PassThru `
                -RedirectStandardOutput $LogFile -RedirectStandardError "$LogFile.err"
            $exitCode = $installProc.ExitCode
        } else {
            Write-Detail "URL: $InstallShUrl"
            $installScript = Join-Path $TempDir 'install-browser4-cli.sh'
            Invoke-WebRequest -Uri $InstallShUrl -OutFile $installScript -UseBasicParsing -ErrorAction Stop
            Write-Detail "Downloaded install script to $installScript"

            # 2>&1 keeps $LASTEXITCODE intact (a `*>` redirect does not) and
            # captures what the script prints, including the backend download.
            $bashArgs = @()
            if ($Version) {
                Write-Detail "Installing specific version: $Version"
                $bashArgs = @('--version', $Version)
            }
            $captured = & bash $installScript @bashArgs 2>&1
            $exitCode = $LASTEXITCODE
            $installOutput = (@($captured) | ForEach-Object { "$_" }) -join "`n"
            if ($installOutput) {
                Set-Content -Path $LogFile -Value $installOutput -Encoding UTF8
            }
        }

        if ($OSWin) {
            $installOutput = (@(
                    (Get-Content -Path $LogFile -Raw -Encoding UTF8 -ErrorAction SilentlyContinue),
                    (Get-Content -Path "$LogFile.err" -Raw -Encoding UTF8 -ErrorAction SilentlyContinue)
                ) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }) -join "`n"
        }

        if ($exitCode -ne 0) {
            Write-WarningMsg "Install script exited with code $exitCode"
            Write-ChildOutput -Label 'install script' -Text $installOutput -LogFile $LogFile -Failed
            return $false
        }

        Write-ChildOutput -Label 'install script' -Text $installOutput -LogFile $LogFile
        return $true
    } catch {
        Write-WarningMsg "Install script download/execution failed: $_"
        Write-ChildOutput -Label 'install script' -Text $installOutput -LogFile $LogFile -Failed
        return $false
    }
}

# ═══════════════════════════════════════════════════════════════
# NEW: Refresh session PATH from system state
# ═══════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Reload PATH for the current session from persistent system state.

.DESCRIPTION
    After the install script modifies persistent PATH (registry on Windows,
    shell rc files on Linux/macOS), the current session may not see the
    change.  This function reads the persistent state into the session.

    Unlike the old script, this does NOT create missing symlinks, .cmd
    wrappers, or directories — it only refreshes PATH.  If the binary is
    missing after this, the test will fail at the verification step.
#>
function Update-SessionPath {
    if ($OSWin) {
        $userPath   = [System.Environment]::GetEnvironmentVariable('Path', 'User')
        $machinePath = [System.Environment]::GetEnvironmentVariable('Path', 'Machine')
        $env:Path = (@($userPath, $machinePath) | Where-Object { $_ }) -join [System.IO.Path]::PathSeparator
        Write-Detail 'Session PATH refreshed from registry (User + Machine)'
    } else {
        # ~/.local/bin is the default install location on Linux/macOS.
        # Many distros already include it in PATH via .profile; if not,
        # add it so the test can proceed.
        $localBin = Join-Path $env:HOME '.local/bin'
        $pathEntries = $env:Path -split [System.IO.Path]::PathSeparator
        if ((Test-Path $localBin) -and ($localBin -notin $pathEntries)) {
            $env:Path = "$localBin$([System.IO.Path]::PathSeparator)$env:Path"
            Write-Detail 'Added ~/.local/bin to session PATH'
        }
    }
}

# ═══════════════════════════════════════════════════════════════
# NEW: Resolve the CLI binary path
# ═══════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Find the browser4-cli executable on PATH.

.DESCRIPTION
    Returns the full path to the browser4-cli executable, or $null if
    it cannot be found.  Does NOT create any files or symlinks.
#>
function Resolve-CliPath {
    $cmd = Get-Command 'browser4-cli' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cmd) {
        if ($cmd -is [string]) { return $cmd } else { return $cmd.Source }
    }
    # Fallback: try which/where.exe
    $whichCmd = if ($OSWin) { 'where.exe' } else { 'which' }
    $raw = & $whichCmd 'browser4-cli' 2>$null | Select-Object -First 1
    if ($raw) { return $raw.Trim() }
    return $null
}

# ═══════════════════════════════════════════════════════════════
# STEP 0 — Setup working directory
# ═══════════════════════════════════════════════════════════════
Write-StepHeader 'STEP 0 — Setup'

Write-Info "Target version : $(if ($Version) { $Version } else { 'latest (stable)' })"
Write-Info "WorkingDir     : $WorkingDir"
Write-Info "Sandbox state  : $Browser4Home"
Write-Info "Sandbox runtime: $RuntimeDataDir"
Write-Info "Run log        : $script:RunLogPath"
Write-Detail "User home (read-only): $UserBrowser4Home"
Write-Detail "ServerHealth fallback: $ServerHealthUrl (legacy $LegacyServerBaseUrl)"
Write-Detail "Server opts: $env:BROWSER4_SERVER_OPTS"
Write-Detail "Output mode: $(if ($script:ShowDetails) { 'details (-ShowDetails)' } else { 'compact (pass -ShowDetails for every line)' })"

if (-not (Test-Path $WorkingDir)) {
    New-Item -ItemType Directory -Path $WorkingDir -Force | Out-Null
}
Push-Location $WorkingDir

# ─────────────────────────────────────────────────────
# Helper: copy config from the user's real ~/.browser4
# into the test sandbox so the backend server can read
# config files (e.g. LLM keys).  The real home is only
# READ — never modified by this test.
#
# For clean-room (new user) testing this function is
# intentionally NOT called.
# ─────────────────────────────────────────────────────
function Copy-ConfigFromUserHome {
    if (-not (Test-Path $UserBrowser4Home)) {
        Write-Detail 'No real ~/.browser4 — nothing to copy config from'
        return
    }

    $userConfig = Join-Path $UserBrowser4Home 'config'
    if (-not (Test-Path $userConfig)) {
        Write-Detail 'No config directory in real ~/.browser4 — nothing to copy'
        return
    }

    if (-not (Test-Path $Browser4Home)) {
        New-Item -ItemType Directory -Path $Browser4Home -Force | Out-Null
    }

    $targetConfig = Join-Path $Browser4Home 'config'
    if (Test-Path $targetConfig) {
        Write-Detail "Config already exists at $targetConfig — replacing with user config"
        Remove-Item $targetConfig -Recurse -Force -ErrorAction SilentlyContinue
    }

    Copy-Item -Path $userConfig -Destination $targetConfig -Recurse -Force
    Write-Detail "Copied config from $userConfig to $targetConfig"
}

try {

# ─────────────────────────────────────────────────────
# Test sandbox is isolated via BROWSER4_CLI_STATE_DIR
# and BROWSER4_RUNTIME_DIR env vars (set above).
# The user's real ~/.browser4 is never touched.
# ─────────────────────────────────────────────────────

# ═══════════════════════════════════════════════════════════════
# STEP 1 — Check for existing global browser4-cli and uninstall
# ═══════════════════════════════════════════════════════════════
Write-StepHeader 'STEP 1 — Pre-clean: check for existing global browser4-cli'

$existingCli = Get-Command 'browser4-cli' -CommandType Application -ErrorAction SilentlyContinue
if (-not $existingCli) {
    $whichCmd = if ($OSWin) { 'where.exe' } else { 'which' }
    $raw = & $whichCmd 'browser4-cli' 2>$null | Select-Object -First 1
    if ($raw) { $existingCli = $raw.Trim() }
}

if ($existingCli) {
    $existingPath = if ($existingCli -is [string]) { $existingCli } else { $existingCli.Source }
    Write-Info "Found existing global browser4-cli: $existingPath"
    Write-Info 'Uninstalling it (a real user starts from a clean install) …'

    $result = Invoke-CliCommand -Arguments @('uninstall', '--yes') -IgnoreExitCode
    if ($result.Output -match 'too many arguments') {
        Write-Detail 'uninstall --yes not supported by this binary; retrying without --yes …'
        $result = Invoke-CliCommand -Arguments @('uninstall') -TimeoutSeconds 30 -IgnoreExitCode
    }
    Write-ChildOutput -Label 'browser4-cli uninstall' -Text $result.Output -Failed:($result.ExitCode -ne 0)

    # Also use the comprehensive remove script (non-interactive).
    $removeScript = Join-Path $ScriptDir 'tools' 'remove-global-browser4-cli.ps1'
    if (-not (Test-Path $removeScript) -and $RepoRoot) {
        $removeScript = Join-Path $RepoRoot 'bin' 'tools' 'remove-global-browser4-cli.ps1'
    }
    if (Test-Path $removeScript) {
        # Run under a hard timeout: the script must never be able to hang
        # the whole harness (it no longer prompts, but belt and suspenders).
        $cleanupResult = Invoke-PwshScriptWithTimeout -ScriptPath $removeScript
        if ($null -ne $cleanupResult) {
            if ($cleanupResult.TimedOut) {
                Write-WarningMsg 'remove-global-browser4-cli.ps1 did not finish within the timeout and was killed.'
            } elseif ($cleanupResult.ExitCode -ne 0) {
                Write-WarningMsg "remove-global-browser4-cli.ps1 exited with code $($cleanupResult.ExitCode)"
            }
            Write-ChildOutput -Label 'remove-global-browser4-cli.ps1' -Text $cleanupResult.Output `
                -Failed:($cleanupResult.TimedOut -or $cleanupResult.ExitCode -ne 0)
        }
    }

    # Verify the CLI is actually gone after uninstall.
    # `uninstall` manages package-manager installs only (npm/pnpm/yarn/
    # cargo).  A standalone release binary in the official install dir
    # (install-browser4-cli.sh/.ps1) is intentionally NOT removed — users
    # refresh it by re-running the install script.  So a leftover standalone
    # binary is expected and reported as info, not a failure; any OTHER
    # path still on PATH means the uninstall is broken — a real user
    # would have the same problem.
    Update-SessionPath
    $stillOnPath = Resolve-CliPath
    if ($stillOnPath) {
        $standaloneCliPaths = @()
        if ($OSWin) {
            # Windows: binary link (or .cmd wrapper fallback) inside the install dir.
            # LOCALAPPDATA is $null on Unix — only touch it on Windows.
            $standaloneCliPaths += Join-Path $env:LOCALAPPDATA 'Programs\browser4-cli\browser4-cli.exe'
            $standaloneCliPaths += Join-Path $env:LOCALAPPDATA 'Programs\browser4-cli\browser4-cli.cmd'
        } else {
            # Linux/macOS: standalone binary lives under ~/.local/bin.
            # $env:HOME is always set on Unix but commonly ABSENT on Windows,
            # so this Join-Path must never run on the Windows path.
            $standaloneCliPaths += Join-Path $env:HOME '.local/bin/browser4-cli'
        }
        if ($stillOnPath -in $standaloneCliPaths) {
            Write-Info "Standalone binary remains at $stillOnPath — outside uninstall scope; the install cycle will refresh it"
            Write-StepResult -Step 'Pre-clean' -Passed $true `
                -Detail "Package installs removed; standalone binary at $stillOnPath remains (updated by install script)"
        } else {
            Write-WarningMsg "CLI still on PATH after uninstall: $stillOnPath"
            Write-StepResult -Step 'Pre-clean' -Passed $false -Detail "browser4-cli still present after uninstall: $stillOnPath"
        }
    } else {
        Write-StepResult -Step 'Pre-clean' -Passed $true -Detail 'Removed existing global CLI'
    }
} else {
    Write-StepResult -Step 'Pre-clean' -Passed $true -Detail 'No existing installation (clean start)'
}

# ═══════════════════════════════════════════════════════════════
# STEP 2 — Report: latest release status across all channels
# ═══════════════════════════════════════════════════════════════
if ($Version) {
    Write-StepHeader "STEP 2 — Report: release status for $Version"
} else {
    Write-StepHeader 'STEP 2 — Report: latest release status'
}

$GitHubRepo     = 'platonai/Browser4'
$GitHubReleases = "https://github.com/$GitHubRepo/releases"
$GitHubApiLatest = "https://api.github.com/repos/$GitHubRepo/releases/latest"
# When a specific version is requested, also query the tag endpoint.
# /releases/latest excludes prereleases — /releases/tags/* includes them.
$GitHubApiTag    = if ($Version) { "https://api.github.com/repos/$GitHubRepo/releases/tags/$Version" } else { '' }
$NpmPackage     = 'browser4-cli'
$NpmRegistry    = "https://registry.npmjs.org/$NpmPackage/latest"
# npm versions do not use the "v" prefix (GitHub tags do).
$NpmVersion     = if ($Version) { $Version -replace '^v', '' } else { '' }
$NpmVersionUrl  = if ($NpmVersion) { "https://registry.npmjs.org/$NpmPackage/$NpmVersion" } else { '' }
$OssBaseUrl     = 'https://browser4.oss-cn-beijing.aliyuncs.com'
$OssReleases    = "$OssBaseUrl/releases"
# mirrors.json lives under the runtime data dir.  For the release status
# report we read from the user's real home (read-only); the test sandbox
# won't have this file yet.
$MirrorsConfig  = Join-Path $UserBrowser4Home 'runtime' 'mirrors.json'

# ── Build the report table ──────────────────────────
$reportRows = @()

# 1. GitHub Releases — query /latest AND /tags/:version when a specific
#    version is requested (so we see prerelease status, assets, etc.)
Write-Detail 'Querying GitHub Releases API …'
try {
    $ghHeaders = @{ 'User-Agent' = 'browser4-test-production/1.0' }
    if ($env:GITHUB_TOKEN) {
        $ghHeaders['Authorization'] = "Bearer $env:GITHUB_TOKEN"
    }

    # Primary query: /latest (stable) or /tags/:version (specific, incl. prereleases)
    $ghQueryUrl = if ($Version) { $GitHubApiTag } else { $GitHubApiLatest }
    $ghResponse = Invoke-WebRequest -Uri $ghQueryUrl -Headers $ghHeaders -UseBasicParsing -TimeoutSec 15 -ErrorAction Stop
    $ghData = $ghResponse.Content | ConvertFrom-Json
    $ghTag = $ghData.tag_name
    $ghPublished = $ghData.published_at
    $ghPrerelease = if ($ghData.prerelease) { ' (PRERELEASE)' } else { '' }
    $ghAssets = ($ghData.assets | ForEach-Object { $_.name }) -join ', '
    $ghStatus = 'OK'
    $ghDetail = "tag=$ghTag$ghPrerelease  published=$ghPublished  assets=$($ghData.assets.Count)"

    # When testing a prerelease, also check /latest for context
    if ($Version -and $ghData.prerelease) {
        try {
            $ghLatestResponse = Invoke-WebRequest -Uri $GitHubApiLatest -Headers $ghHeaders -UseBasicParsing -TimeoutSec 15 -ErrorAction Stop
            $ghLatestData = $ghLatestResponse.Content | ConvertFrom-Json
            $ghDetail += "  |  latest stable: $($ghLatestData.tag_name)"
        } catch {
            $ghDetail += '  |  latest stable: (unreachable)'
        }
    }
} catch {
    $ghTag = '-'
    $ghStatus = "ERROR: $($_.Exception.Message)"
    $ghDetail = $ghStatus
    Write-WarningMsg "GitHub API failed: $_"
}
$reportRows += [PSCustomObject]@{
    Channel  = 'GitHub Releases'
    Version  = $ghTag
    Status   = $ghStatus
    Detail   = $ghDetail
    Url      = $GitHubReleases
}

# 2. npm Releases
Write-Detail 'Querying npm registry …'
try {
    $npmQueryUrl = if ($Version) { $NpmVersionUrl } else { $NpmRegistry }
    $npmResponse = Invoke-WebRequest -Uri $npmQueryUrl -UseBasicParsing -TimeoutSec 15 -ErrorAction Stop
    $npmData = $npmResponse.Content | ConvertFrom-Json
    $npmVersion = $npmData.version
    $npmStatus = 'OK'
    $npmDetail = "version=$npmVersion"
    if ($Version) {
        # If querying a specific version, also check the dist-tag (latest vs this version)
        try {
            $npmLatestResponse = Invoke-WebRequest -Uri $NpmRegistry -UseBasicParsing -TimeoutSec 15 -ErrorAction Stop
            $npmLatestData = $npmLatestResponse.Content | ConvertFrom-Json
            $npmDetail += "  |  latest: $($npmLatestData.version)"
        } catch { }
    }
} catch {
    $npmVersion = '-'
    $npmStatus = "ERROR: $($_.Exception.Message)"
    $npmDetail = $npmStatus
    Write-WarningMsg "npm registry failed: $_"
}
$reportRows += [PSCustomObject]@{
    Channel  = 'npm Registry'
    Version  = $npmVersion
    Status   = $npmStatus
    Detail   = $npmDetail
    Url      = "https://www.npmjs.com/package/$NpmPackage"
}

# 3. Aliyun OSS CDN — HEAD known public assets (OSS does not
#    support directory listing so we can't GET /releases/).
Write-Detail 'Checking Aliyun OSS CDN …'
$ossOk = $false
$ossDetail = ''
try {
    # Check 1: the install script (always published)
    $ossInstallUrl = "$OssBaseUrl/scripts/install-browser4-cli.ps1"
    $ossInstallResp = Invoke-WebRequest -Uri $ossInstallUrl -Method Head -UseBasicParsing -TimeoutSec 10 -ErrorAction Stop
    $ossOk1 = ($ossInstallResp.StatusCode -eq 200)
    $ossDetail += "install-script: HTTP $($ossInstallResp.StatusCode)"

    # Check 2: a release asset (version-specific when -Version is set,
    #           otherwise use the /latest redirect)
    if ($Version) {
        $ossAssetUrl = "$OssReleases/download/$Version/browser4-cli-win32-x64.exe"
        $ossAssetLabel = "version-asset ($Version)"
    } else {
        $ossAssetUrl = "$OssReleases/download/latest/browser4-cli-win32-x64.exe"
        $ossAssetLabel = 'latest-asset'
    }
    try {
        $ossLatestResp = Invoke-WebRequest -Uri $ossAssetUrl -Method Head -UseBasicParsing -TimeoutSec 10 -ErrorAction Stop
        $ossOk2 = ($ossLatestResp.StatusCode -eq 200 -or $ossLatestResp.StatusCode -eq 302)
        $ossDetail += "  $ossAssetLabel`: HTTP $($ossLatestResp.StatusCode)"
    } catch {
        $ossOk2 = $false
        $ossDetail += "  $ossAssetLabel`: unreachable"
    }

    $ossOk = $ossOk1 -and $ossOk2
    $ossStatus = if ($ossOk) { 'OK' } else { 'DEGRADED' }
} catch {
    $ossStatus = "ERROR: $($_.Exception.Message)"
    $ossDetail = $ossStatus
    Write-WarningMsg "Aliyun OSS CDN check failed: $_"
}
$reportRows += [PSCustomObject]@{
    Channel  = 'Aliyun OSS CDN'
    Version  = "(see GitHub tag)"
    Status   = $ossStatus
    Detail   = $ossDetail
    Url      = $OssReleases
}

# 4. Custom mirrors (mirrors.json)
Write-Detail 'Checking custom download mirrors …'
$mirrorEntries = @()
if (Test-Path $MirrorsConfig) {
    try {
        $mirrorsData = Get-Content $MirrorsConfig -Raw | ConvertFrom-Json
        $mirrorEntries = @($mirrorsData.mirrors | ForEach-Object {
            [PSCustomObject]@{ Name = $_.name; BaseUrl = $_.base_url }
        })
    } catch {
        Write-WarningMsg "Could not parse mirrors.json: $_"
    }
}
$builtinMirrors = @(
    [PSCustomObject]@{ Name = 'github';     BaseUrl = "$GitHubReleases" },
    [PSCustomObject]@{ Name = 'aliyun-oss'; BaseUrl = "$OssReleases" }
)
$allMirrors = @($builtinMirrors) + ($mirrorEntries | Where-Object { $_.Name -notin @('github', 'aliyun-oss') })

foreach ($mirror in ($allMirrors | Sort-Object Name -Unique)) {
    $mirrorLabel = if ($mirror.Name -in @('github', 'aliyun-oss')) {
        "$($mirror.Name) (built-in)"
    } else {
        "$($mirror.Name) (custom)"
    }
    $reportRows += [PSCustomObject]@{
        Channel  = $mirrorLabel
        Version  = '-'
        Status   = 'configured'
        Detail   = $mirror.BaseUrl
        Url      = $mirror.BaseUrl
    }
}

# ── Print report ────────────────────────────────────
# One line per channel, no box.  The old boxed layout spent three lines of
# decoration plus a second wrapped line per channel on a table whose useful
# content is four short fields.
Write-Host ''
Write-Host ("  {0,-26} {1,-18} {2,-12} {3}" -f 'CHANNEL', 'VERSION', 'STATUS', 'DETAIL') -ForegroundColor DarkCyan
Write-Host ('  ' + ('─' * 96)) -ForegroundColor DarkCyan

foreach ($row in $reportRows) {
    $statusColor = if ($row.Status -match '^OK|configured$') { 'Green' } else { 'Red' }
    $detail = Format-OneLine -Text $row.Detail -MaxChars 60
    Write-Host ("  {0,-26} " -f (Format-OneLine -Text $row.Channel -MaxChars 26)) -NoNewline -ForegroundColor White
    Write-Host ("{0,-18} " -f (Format-OneLine -Text $row.Version -MaxChars 18)) -NoNewline -ForegroundColor Yellow
    Write-Host ("{0,-12} " -f (Format-OneLine -Text $row.Status -MaxChars 12)) -NoNewline -ForegroundColor $statusColor
    Write-Host $detail -ForegroundColor DarkGray
    if ($row.Url -and $row.Url -ne '-') {
        Write-Detail "$($row.Channel): $($row.Url)"
    }
}
Write-Host ''

$allChannelsOk = ($reportRows | Where-Object { $_.Status -notmatch '^OK|configured$' }).Count -eq 0
Write-StepResult -Step 'Release status report' -Passed $allChannelsOk `
    -Detail $(if ($allChannelsOk) { 'all channels reachable' } else { 'one or more channels unreachable' })

# ═══════════════════════════════════════════════════════════════
# Core test cycle — simulates a real end user's journey
# ═══════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Run one full install→exercise→uninstall cycle.

.DESCRIPTION
    Each cycle simulates what a real user does:
      1. Runs the remote install script (as-is, no patches).
      2. Verifies browser4-cli is on PATH.
      3. Runs --help, --version, and exercises key subcommands.
      4. Tests error handling with an invalid command.
      5. Cold-starts the server (browser4-cli open), verifies it responds
         to health checks.
      6. Optionally measures warm-start latency vs cold-start.
      7. Shuts down the server and verifies it is no longer reachable.
      8. Uninstalls and verifies runtime data is removed.

    When -CopyConfig is passed, config (LLM keys, etc.) from the user's
    real ~/.browser4 is copied into the test sandbox before starting the
    server.  When omitted, the cycle tests the clean-room first-run experience.

    When -MeasureStartupTime is passed, the cycle runs a second `open`
    with the cached bundle and compares startup latencies.
#>
function Invoke-InstallationCycle {
    param(
        [int]$CycleNumber,
        [string]$CycleLabel,
        [switch]$CopyConfig,
        [switch]$MeasureStartupTime
    )

    $cycleTitle = 'CYCLE {0}: {1}' -f $CycleNumber, $CycleLabel
    $cyclePad = 62 - $cycleTitle.Length
    $cycleRule = if ($cyclePad -gt 0) { ' ' + ('═' * $cyclePad) } else { '' }
    Write-Host ''
    Write-Host "══ $cycleTitle$cycleRule" -ForegroundColor Magenta

    # Failures recorded from here on are tagged with the cycle, so the summary
    # can tell a cycle-1 failure from a cycle-2 failure of the same step.
    $script:StepContext = "cycle $CycleNumber"

    # ─────────────────────────────────────────────────
    # STEP A — Install browser4-cli from the remote
    #           bootstrap script (NO PATCHING)
    # ─────────────────────────────────────────────────
    Write-StepHeader "CYCLE $CycleNumber · STEP A — install browser4-cli (remote script)"

    $installLog = Join-Path $script:LogDir ("install-cycle{0}.log" -f $CycleNumber)
    $installedOk = Invoke-InstallFromRemoteScript -LogFile $installLog

    if (-not $installedOk) {
        Write-StepResult -Step 'Install' -Passed $false -Detail 'Remote install script failed — a real user would be stuck here'
        return $false
    }

    # Refresh session PATH so we can find the newly installed binary.
    Update-SessionPath

    # ─────────────────────────────────────────────────
    # STEP B — Verify browser4-cli is on PATH
    # ─────────────────────────────────────────────────
    Write-StepHeader "CYCLE $CycleNumber · STEP B — browser4-cli on PATH"

    $cliPath = Resolve-CliPath
    if ($cliPath) {
        Write-StepResult -Step 'CLI on PATH' -Passed $true `
            -Detail $cliPath
    } else {
        Write-StepResult -Step 'CLI on PATH' -Passed $false `
            -Detail 'browser4-cli not found on PATH after install — install script may be broken'
        return $false
    }

    # ─────────────────────────────────────────────────
    # STEP C — browser4-cli --help
    # ─────────────────────────────────────────────────
    Write-StepHeader "CYCLE $CycleNumber · STEP C — browser4-cli --help"

    $helpResult = Invoke-CliCommand -Arguments @('--help')
    $helpOk = (Assert-ExitOk $helpResult.ExitCode) -and
              (Assert-OutputContains $helpResult.Output 'browser4-cli' 'CLI name') -and
              (Assert-OutputContains $helpResult.Output 'Usage:' 'Usage section')
    Write-StepResult -Step '--help' -Passed $helpOk `
        -Detail "exit=$($helpResult.ExitCode) $('{0:F1}s' -f $helpResult.Elapsed.TotalSeconds)"

    if ($helpOk) {
        Write-Detail "Help output: $((Get-CleanLines -Text $helpResult.Output).Count) lines"
        Write-Detail "Version: $(Format-OneLine -Text $helpResult.Output -MaxChars 100)"
    }

    # ─────────────────────────────────────────────────
    # STEP D — browser4-cli --version
    # ─────────────────────────────────────────────────
    Write-StepHeader "CYCLE $CycleNumber · STEP D — browser4-cli --version"

    $versionResult = Invoke-CliCommand -Arguments @('--version')
    $versionOk = Assert-ExitOk $versionResult.ExitCode
    Write-StepResult -Step '--version' -Passed $versionOk `
        -Detail (Format-OneLine -Text $versionResult.Output -MaxChars 80)

    # ─────────────────────────────────────────────────
    # STEP E — Invalid command (error handling)
    #           A real user WILL make typos.
    #           The output must be helpful — not a
    #           stack trace or an empty response.
    # ─────────────────────────────────────────────────
    Write-StepHeader "CYCLE $CycleNumber · STEP E — invalid command (error handling)"

    $invalidResult = Invoke-CliCommand -Arguments @('--nonexistent-flag-xyz123') -IgnoreExitCode
    $hasOutput = $invalidResult.Output.Length -gt 0
    $hasHelpfulMessage = $invalidResult.Output -match 'error|unknown|usage|help|invalid|unrecognized|try|see|Usage'
    $invalidOk = ($invalidResult.ExitCode -ne 0) -and $hasOutput -and $hasHelpfulMessage

    $invalidDetail = "exit=$($invalidResult.ExitCode) "
    if ($hasOutput) {
        $invalidDetail += "output: $(Format-OneLine -Text $invalidResult.Output -MaxChars 100)"
    } else {
        $invalidDetail += '(no output — bad user experience!)'
    }

    Write-StepResult -Step 'Invalid command' -Passed $invalidOk -Detail $invalidDetail

    # ─────────────────────────────────────────────────
    # STEP F — browser4-cli config --help
    #           Users need to configure API keys.
    # ─────────────────────────────────────────────────
    Write-StepHeader "CYCLE $CycleNumber · STEP F — browser4-cli config --help"

    $configResult = Invoke-CliCommand -Arguments @('config', '--help') -IgnoreExitCode
    $configOk = ($configResult.ExitCode -eq 0) -and ($configResult.Output.Length -gt 0)
    Write-StepResult -Step 'config --help' -Passed $configOk `
        -Detail "exit=$($configResult.ExitCode)"

    # ─────────────────────────────────────────────────
    # STEP G — browser4-cli agent-run --help
    #           Agent is a headline feature.
    # ─────────────────────────────────────────────────
    Write-StepHeader "CYCLE $CycleNumber · STEP G — browser4-cli agent-run --help"

    $agentResult = Invoke-CliCommand -Arguments @('agent-run', '--help') -IgnoreExitCode
    $agentOk = ($agentResult.ExitCode -eq 0) -and ($agentResult.Output.Length -gt 0)
    Write-StepResult -Step 'agent-run --help' -Passed $agentOk `
        -Detail "exit=$($agentResult.ExitCode)"

    # ─────────────────────────────────────────────────
    # STEP H — browser4-cli open (cold start)
    #           Verifies the server actually responds
    #           to health checks — not just that a
    #           bundle directory appeared on disk.
    # ─────────────────────────────────────────────────
    $startupLabel = if ($CopyConfig) { 'cold start, with config' } else { 'cold start, clean room' }
    Write-StepHeader "CYCLE $CycleNumber · STEP H — open ($startupLabel)"

    if ($CopyConfig) {
        Copy-ConfigFromUserHome
    } else {
        Write-Detail 'No config copied — testing a brand-new user first run'
    }

    # Ensure no runtime bundle is cached so we test the cold-start path
    $bundleBefore = Get-RuntimeBundleDir
    if ($bundleBefore) {
        Write-Detail "Removing cached runtime bundle before test: $bundleBefore"
        Remove-Item $bundleBefore -Recurse -Force -ErrorAction SilentlyContinue
    } else {
        Write-Detail 'No runtime bundle cached — the download path will be exercised'
    }

    Write-Info 'Starting server (cold start: runtime bundle download) …'
    $coldStartSw = [Diagnostics.Stopwatch]::StartNew()
    $openProc = Invoke-CliCommandAsync -Arguments @('open')

    # Poll the server health endpoint until it responds or we time out.
    # The endpoint is resolved from the CLI's own state because its default
    # port has drifted from the documented 18182 (see Get-ServerBaseUrlCandidates).
    Write-Detail "Polling for readiness (candidates: $((Get-ServerBaseUrlCandidates) -join ', ')) …"
    $coldHealth = Wait-ServerHealthy -TimeoutSeconds 120
    $coldStartSw.Stop()
    $coldStartTime = $coldStartSw.Elapsed

    $coldStartOk = $coldHealth.Healthy
    if ($coldStartOk) {
        Write-Info "Server healthy at $($coldHealth.BaseUrl) after $($coldHealth.Elapsed.TotalSeconds.ToString('F1'))s (wall clock $($coldStartTime.TotalSeconds.ToString('F1'))s)"

        # Diagnostic: what the health endpoint said, and where the bundle landed.
        Write-Detail "Health response: $(Format-OneLine -Text $coldHealth.Content -MaxChars 160)"
        $bundleAfter = Get-RuntimeBundleDir
        if ($bundleAfter) { Write-Detail "Runtime bundle at: $bundleAfter" }
    } else {
        Write-WarningMsg "Server did NOT become healthy within $($coldHealth.Elapsed.TotalSeconds.ToString('F1'))s"
        Write-WarningMsg "Last endpoint probed: $($coldHealth.BaseUrl)"
        Write-WarningMsg "Last probe result: $($coldHealth.LastError)"

        # Surface what `open` itself reported.  Without this a failed cold start
        # is undiagnosable: the CLI's own error (download failure, JVM crash,
        # port conflict) goes to the async process's redirect files, which
        # nothing else in this script ever reads.
        $openOutput = Get-CliCommandAsyncOutput -Process $openProc
        Write-WarningMsg "browser4-cli open: exited=$($openOutput.Exited) exitCode=$($openOutput.ExitCode)"
        if ($openOutput.Stdout) {
            Write-ChildOutput -Label 'open stdout' -Text $openOutput.Stdout -Failed -TailLines 10
        }
        if ($openOutput.Stderr) {
            Write-ChildOutput -Label 'open stderr' -Text $openOutput.Stderr -Failed -TailLines 10
        }

        # Check if a bundle at least appeared (download/extract may have worked)
        $bundleAfter = Get-RuntimeBundleDir
        if ($bundleAfter) {
            Write-Info "Runtime bundle exists at $bundleAfter but the server is not responding"
            # Check for server log (nested Join-Path keeps this portable)
            $logPath = Join-Path (Join-Path $bundleAfter 'logs') 'pulsar.log'
            Add-RunLog "server log: $logPath"
            if (Test-Path $logPath) {
                $logTail = Get-Content -Path $logPath -Tail 10 -ErrorAction SilentlyContinue | Out-String
                Write-ChildOutput -Label 'pulsar.log tail' -Text $logTail -Failed
            }
        } else {
            Write-WarningMsg "Runtime bundle not found either — download/extract may have failed (see $script:LogDir)"
        }
    }

    # The async `open` output has served its diagnostic purpose.
    Remove-CliCommandAsyncOutput -Process $openProc

    Write-StepResult -Step 'open (cold start)' -Passed $coldStartOk `
        -Detail "healthy=$coldStartOk time=$($coldStartTime.TotalSeconds.ToString('F1'))s"

    # ─────────────────────────────────────────────────
    # STEP I — Warm start (only if cold start succeeded
    #           and measurement is requested)
    # ─────────────────────────────────────────────────
    if ($MeasureStartupTime -and $coldStartOk) {
        Write-StepHeader "CYCLE $CycleNumber · STEP I — open (warm start, bundle cached)"

        $bundleCached = Get-RuntimeBundleDir
        if ($bundleCached) {
            Write-Detail "Bundle cached at: $bundleCached"
            Write-Detail 'Stopping server before warm-start measurement …'

            # Stop the server that cold-start launched.
            # Use Invoke-CliCommand for consistent stdout/stderr capture
            # and timeout handling (bare & would silently fail if PATH
            # were stale).
            $null = Invoke-CliCommand -Arguments @('close-all') -TimeoutSeconds 30 -IgnoreExitCode
            Start-Sleep -Seconds 2
            $null = Invoke-CliCommand -Arguments @('kill-all') -TimeoutSeconds 30 -IgnoreExitCode
            Start-Sleep -Seconds 3

            # Verify server is down before measuring warm start
            $stillReachable = Test-ServerReachable -TimeoutSeconds 2
            if ($stillReachable) {
                Write-WarningMsg "Server still reachable at $stillReachable after kill-all — waiting longer"
                Start-Sleep -Seconds 10
            } else {
                Write-Detail 'Server confirmed stopped'
            }

            # Measure warm start
            Write-Info 'Starting server (warm start: bundle already cached) …'
            $warmStartSw = [Diagnostics.Stopwatch]::StartNew()
            $warmProc = Invoke-CliCommandAsync -Arguments @('open')
            $warmHealth = Wait-ServerHealthy -TimeoutSeconds 60
            $warmStartSw.Stop()
            $warmStartTime = $warmStartSw.Elapsed

            $warmOk = $warmHealth.Healthy
            $coldSec = $coldStartTime.TotalSeconds
            $warmSec = $warmStartTime.TotalSeconds
            $speedup = if ($coldSec -gt 0) { [Math]::Round(($coldSec - $warmSec) / $coldSec * 100) } else { 0 }
            $speedupLabel = if ($speedup -gt 0) { "${speedup}% faster" } else { 'no speedup' }

            if ($warmOk) {
                Write-Info "Server healthy at $($warmHealth.BaseUrl) after $($warmSec.ToString('F1'))s ($speedupLabel than the $($coldSec.ToString('F1'))s cold start)"
            } else {
                Write-WarningMsg "Warm start did NOT become healthy within $($warmHealth.Elapsed.TotalSeconds.ToString('F1'))s — $($warmHealth.LastError)"
            }

            Write-StepResult -Step 'open (warm start)' -Passed $warmOk `
                -Detail "cold=$($coldSec.ToString('F1'))s warm=$($warmSec.ToString('F1'))s $speedupLabel"
        } else {
            Write-WarningMsg 'No cached bundle — skipping warm start test'
            Write-StepResult -Step 'open (warm start)' -Passed $true -Detail 'skipped (bundle not cached)'
        }
    }

    # ─────────────────────────────────────────────────
    # STEP J — close-all / kill-all + verify shutdown
    # ─────────────────────────────────────────────────
    Write-StepHeader "CYCLE $CycleNumber · STEP J — close-all / kill-all"

    # close-all
    $closeResult = Invoke-CliCommand -Arguments @('close-all') -TimeoutSeconds 30 -IgnoreExitCode
    Write-StepResult -Step 'close-all' -Passed $true `
        -Detail "exit=$($closeResult.ExitCode)"

    Start-Sleep -Seconds 2

    # kill-all
    $killResult = Invoke-CliCommand -Arguments @('kill-all') -TimeoutSeconds 30 -IgnoreExitCode
    Write-StepResult -Step 'kill-all' -Passed $true `
        -Detail "exit=$($killResult.ExitCode)"

    Start-Sleep -Seconds 2

    # Verify the server is no longer reachable.
    # This confirms kill-all actually stopped the server process —
    # a real user expects "kill-all" to mean the server is gone.
    Write-Detail "Verifying the server is no longer reachable (candidates: $((Get-ServerBaseUrlCandidates) -join ', ')) …"
    $reachableAt = Test-ServerReachable -TimeoutSeconds 3
    $serverStillUp = [bool]$reachableAt
    if ($serverStillUp) {
        Write-WarningMsg "Server still responding at $reachableAt"
    }

    if ($serverStillUp) {
        Write-WarningMsg 'Server is still reachable after kill-all — force-killing remaining processes'
        try {
            Get-Process -Name 'java' -ErrorAction SilentlyContinue |
                Where-Object { $_.CommandLine -match 'browser4|Browser4Bundle' } |
                ForEach-Object {
                    Write-Detail "Force-killing PID $($_.Id): $($_.ProcessName)"
                    Stop-Process -Id $_.Id -Force -ErrorAction SilentlyContinue
                }
        } catch {
            Write-Detail 'Process cleanup skipped (non-fatal)'
        }
        Start-Sleep -Seconds 2
    }

    $shutdownOk = -not $serverStillUp
    Write-StepResult -Step 'Server shutdown' -Passed $shutdownOk `
        -Detail $(if ($shutdownOk) { 'server unreachable (clean shutdown)' } else { 'server still reachable!' })

    # ═══════════════════════════════════════════════════════════════
    # STEP K — browser4-cli uninstall + verify artifacts removed
    # ═══════════════════════════════════════════════════════════════
    Write-StepHeader "CYCLE $CycleNumber · STEP K — uninstall"

    # Record pre-uninstall state so we can verify removal
    $hadRuntimeData = Test-Path $RuntimeDataDir
    Write-Detail "Runtime data dir before uninstall: $RuntimeDataDir (exists=$hadRuntimeData)"

    # Run uninstall with --yes for non-interactive mode.
    # Older binaries may not support --yes; fall back to bare uninstall.
    $uninstallResult = Invoke-CliCommand -Arguments @('uninstall', '--yes') -TimeoutSeconds 120 -IgnoreExitCode
    if ($uninstallResult.Output -match 'too many arguments') {
        Write-Detail 'uninstall --yes not supported by this binary; retrying without --yes …'
        $uninstallResult = Invoke-CliCommand -Arguments @('uninstall') -TimeoutSeconds 120 -IgnoreExitCode
    }
    Write-ChildOutput -Label 'browser4-cli uninstall' -Text $uninstallResult.Output `
        -Failed:($uninstallResult.ExitCode -ne 0)

    # Allow the filesystem to settle
    Start-Sleep -Seconds 3

    # Verify: if runtime data existed before uninstall, it should be gone now.
    # We do NOT manually delete it — if uninstall left it behind, that's a bug
    # a real user would encounter.
    $runtimeDataGone = -not (Test-Path $RuntimeDataDir)

    if ($hadRuntimeData -and -not $runtimeDataGone) {
        Write-WarningMsg "Runtime data NOT removed by uninstall: $RuntimeDataDir"
        Write-WarningMsg 'This is a bug — a real user would have leftover files'
    } elseif (-not $hadRuntimeData) {
        Write-Detail 'No runtime data existed before uninstall — nothing to verify'
    }

    $uninstallOk = ($uninstallResult.ExitCode -eq 0) -and $runtimeDataGone
    Write-StepResult -Step 'uninstall' -Passed $uninstallOk `
        -Detail $(if ($uninstallOk) {
            'runtime data removed by uninstall'
        } elseif (-not $runtimeDataGone) {
            'FAILED: runtime data not removed — user would have leftover files'
        } else {
            "uninstall exit=$($uninstallResult.ExitCode)"
        })

    # Verify the CLI state directory survived uninstall.
    # The state directory is intentionally preserved so settings
    # survive an uninstall/reinstall cycle.
    $homeSurvived = Test-Path $Browser4Home
    Write-StepResult -Step 'state directory preserved' -Passed $homeSurvived `
        -Detail $(if ($homeSurvived) { 'state directory intact' } else { 'STATE DIRECTORY MISSING — settings lost!' })

    return $uninstallOk
}

# ═══════════════════════════════════════════════════════════════
# Run Cycle 1 — Clean-room install (no pre-existing config)
#               Simulates a brand-new user's first experience.
# ═══════════════════════════════════════════════════════════════
$cycle1Ok = Invoke-InstallationCycle -CycleNumber 1 -CycleLabel 'FRESH INSTALL (clean-room)'
$script:StepContext = ''

# ═══════════════════════════════════════════════════════════════
# Run Cycle 2 — Re-install with config and timing
#               Simulates a returning user who has config set up.
# ═══════════════════════════════════════════════════════════════
$cycle2Ok = Invoke-InstallationCycle -CycleNumber 2 -CycleLabel 'RE-INSTALL (with config + timing)' -CopyConfig -MeasureStartupTime
$script:StepContext = ''

# ═══════════════════════════════════════════════════════════════
# FINAL STEP — Multi-scenarios stress test (opt-in via -Stress)
# ═══════════════════════════════════════════════════════════════
Write-StepHeader 'FINAL STEP — Multi-scenarios stress test (opt-in via -Stress)'

if (-not $Stress) {
    Write-Info '-Stress not set — skipping multi-scenarios suite (opt-in)'
    Write-StepResult -Step 'multi-scenarios' -Passed $true -Detail 'skipped (use -Stress to enable)'
} else {
    # Ensure browser4-cli is available (cycle 2 may have uninstalled)
    $cliCheck = Resolve-CliPath
    if (-not $cliCheck) {
        Write-WarningMsg 'browser4-cli not on PATH — re-installing for the stress suite …'
        $reinstallOk = Invoke-InstallFromRemoteScript -LogFile (Join-Path $script:LogDir 'install-stress.log')
        if (-not $reinstallOk) {
            Write-StepResult -Step 'multi-scenarios' -Passed $false -Detail 'reinstall failed — cannot run scenarios'
        } else {
            Update-SessionPath
            $cliCheck = Resolve-CliPath
        }
    }

    if ($cliCheck) {
        # Ensure config is available before running multi-scenarios
        Copy-ConfigFromUserHome

        # ── Re-pin the runtime bundle before the stress suite ──────────────
        # Both cycles above end with `uninstall`, which deletes the runtime
        # data directory — including the bundle the CLI was installed with.
        # Without re-installing it, the suite's first `open` resolves "latest
        # stable" and silently exercises a DIFFERENT backend than the CLI under
        # test.  An older backend then rejects parameters the newer CLI sends
        # (e.g. `engine` on `command.run`) and the agent scenarios fail for a
        # reason that has nothing to do with the release under test.
        #
        # This mirrors what the install script already does for the CLI
        # itself: pass -Version through as --tag so both halves match.
        if ($Version) {
            Write-Info "Pinning the Browser4 runtime to $Version before the stress suite …"
            $runtimeInstall = Invoke-CliCommand -Arguments @('install', '--tag', $Version) -TimeoutSeconds 1800 -IgnoreExitCode
            if ($runtimeInstall.ExitCode -eq 0) {
                Write-Detail "Runtime pinned to $Version"
            } else {
                Write-WarningMsg "browser4-cli install --tag $Version exited with $($runtimeInstall.ExitCode)"
                Write-WarningMsg 'The stress suite may run against a different runtime version than the CLI under test.'
                Write-ChildOutput -Label 'browser4-cli install' -Text $runtimeInstall.Output -Failed
            }
        }

        $multiScenariosScript = Join-Path $ScriptDir '..' 'browser4-tests' 'tests-production' 'multi-scenarios.ps1'
        if (-not (Test-Path $multiScenariosScript) -and $RepoRoot) {
            # Fall back to repo-relative path for bw-compat
            $multiScenariosScript = Join-Path $RepoRoot 'browser4-tests' 'tests-production' 'multi-scenarios.ps1'
        }
        if (-not (Test-Path $multiScenariosScript)) {
            Write-WarningMsg "multi-scenarios.ps1 not found at: $multiScenariosScript"
            Write-StepResult -Step 'multi-scenarios' -Passed $false -Detail 'script not found'
        } else {
            Write-Info "Running multi-scenarios.ps1 -Iterations $MultiScenariosIterations -UseGlobalCli -SkipServerBuild"
            Write-Detail "Working directory: $WorkingDir"

            # Capture stdout/stderr in the run's log dir (not the shared temp
            # dir) so a failing run leaves the suite's own logs next to ours.
            $multiStdout = Join-Path $script:LogDir 'multi-scenarios.stdout.log'
            $multiStderr = Join-Path $script:LogDir 'multi-scenarios.stderr.log'
            Remove-Item $multiStdout, $multiStderr -Force -ErrorAction SilentlyContinue
            Write-Detail "Suite output: $multiStdout (also mirrored in $script:RunLogPath)"

            try {
                $multiArgs = @(
                    '-NoProfile',
                    '-NonInteractive',
                    '-File', $multiScenariosScript,
                    '-Iterations', $MultiScenariosIterations,
                    '-UseGlobalCli',
                    '-SkipServerBuild'
                )

                # Launch without -Wait so we can stream progress to the
                # console.  Each scenario can run up to 600 s (10 min);
                # total timeout is iterations × scenarios × 600 s plus
                # a generous margin for sequential execution.
                $multiProc = Start-Process `
                    -FilePath 'pwsh' `
                    -ArgumentList $multiArgs `
                    -NoNewWindow `
                    -PassThru `
                    -RedirectStandardOutput $multiStdout `
                    -RedirectStandardError $multiStderr

                # Per-scenario budgets, mirrored from multi-scenarios.ps1
                # ($ScenarioTimeoutOverrides keyed on stress-session.ps1, and
                # $ScenarioTimeoutDefault = 600 for everything else).  The outer
                # budget has to exceed their SUM: sizing it from a flat 600s per
                # scenario made it smaller than the inner budget it wraps, so a
                # suite still legitimately inside its own limits got killed.
                $scenarioBudgetsSeconds = @(
                    3600, # stress-session.ps1   (3 iterations of real page loads)
                    600,  # agent-run-page-visit.ps1
                    600,  # agent-run-page-visit-interact.ps1
                    600   # swarm-agents.ps1
                )
                $multiScenarioCount = $scenarioBudgetsSeconds.Count
                $perIterationBudget = ($scenarioBudgetsSeconds | Measure-Object -Sum).Sum
                $multiTimeout = [Math]::Max(
                    $MultiScenariosIterations * $perIterationBudget + 300,
                    3600
                )
                Write-Detail "Multi-scenarios timeout: ${multiTimeout}s (${MultiScenariosIterations} iter × ${perIterationBudget}s inner budget over ${multiScenarioCount} scenarios + margin)"

                $multiDeadline = [DateTime]::UtcNow.AddSeconds($multiTimeout)
                $multiStartTime = [DateTime]::UtcNow
                $stdoutOffset = 0
                $stderrOffset = 0
                $multiCompleted = $false
                # The heartbeat only fires when nothing else has been printed
                # for a while, so a busy suite does not stack heartbeats on top
                # of its own progress lines.
                $lastHeartbeat = [DateTime]::UtcNow
                $heartbeatInterval = [TimeSpan]::FromSeconds(60)

                # Progress lines worth echoing while the suite runs: scenario
                # start/result, iteration banner, per-iteration totals.  Every
                # other line still goes to the log — the suite's own Write-Host
                # progress redraws ("▶ … `r⏳ 12s / 600s") would otherwise emit
                # one multi-kilobyte line per poll and bury the results.
                # Covers both the per-run line ("Passes: 1 Failures: 0") and the
                # summary block ("Passes     : 1"), which pads before the colon.
                $stressKeyPattern = '^(▶|✅|❌|⏱|⚠|Iteration \d|Passes|Failures|Total runs|Failed iterations|MULTI-SCENARIO|Logs directory)'

                while (-not $multiCompleted -and ([DateTime]::UtcNow -lt $multiDeadline)) {
                    $multiCompleted = $multiProc.WaitForExit(10000)

                    if (Test-Path $multiStdout) {
                        try {
                            $outLines = Get-Content -Path $multiStdout -Encoding UTF8 -ErrorAction SilentlyContinue
                            $newOut = if ($outLines) {
                                $outLines | Select-Object -Skip $stdoutOffset
                            } else { @() }
                            foreach ($line in $newOut) {
                                $clean = Format-OneLine -Text $line -MaxChars 160
                                if (-not $clean) { continue }
                                Add-RunLog "    $clean"
                                if ($script:ShowDetails -or $clean -match $stressKeyPattern) {
                                    Write-Host "    $clean" -ForegroundColor DarkGray
                                    $lastHeartbeat = [DateTime]::UtcNow
                                }
                            }
                            $stdoutOffset += @($newOut).Count
                        } catch {}
                    }
                    if (Test-Path $multiStderr) {
                        try {
                            $errLines = Get-Content -Path $multiStderr -Encoding UTF8 -ErrorAction SilentlyContinue
                            $newErr = if ($errLines) {
                                $errLines | Select-Object -Skip $stderrOffset
                            } else { @() }
                            foreach ($line in $newErr) {
                                $clean = Format-OneLine -Text $line -MaxChars 160
                                if (-not $clean) { continue }
                                Add-RunLog "    [stderr] $clean"
                                if ($script:ShowDetails) {
                                    Write-Host "    [stderr] $clean" -ForegroundColor DarkYellow
                                }
                            }
                            $stderrOffset += @($newErr).Count
                        } catch {}
                    }

                    # Emit a heartbeat every 30 s so the user knows the
                    # orchestrator hasn't hung — even when the spawned
                    # scripts only write to the console via Write-Host
                    # (which bypasses the redirected stdout file).
                    if (-not $multiCompleted) {
                        $elapsed = [DateTime]::UtcNow - $lastHeartbeat
                        if ($elapsed -ge $heartbeatInterval) {
                            $totalElapsed = [Math]::Floor(([DateTime]::UtcNow - $multiStartTime).TotalSeconds)
                            Write-Info "multi-scenarios still running … ${totalElapsed}s elapsed of ${multiTimeout}s budget"
                            $lastHeartbeat = [DateTime]::UtcNow
                        }
                    }
                }

                if (-not $multiCompleted) {
                    Write-WarningMsg "Multi-scenarios timed out after ${multiTimeout}s — killing process tree"
                    $multiProc.Kill($true) | Out-Null
                    $multiProc.WaitForExit(5000) | Out-Null
                }

                $multiOk = ($multiProc.ExitCode -eq 0)

                if (-not $multiOk) {
                    # The failing scenario's own log path is in the suite's
                    # output, so the tail below is the pointer, not the payload.
                    if (Test-Path $multiStdout) {
                        Write-ChildOutput -Label 'multi-scenarios stdout' -Text `
                            ((Get-Content -Path $multiStdout -Raw -Encoding UTF8 -ErrorAction SilentlyContinue)) `
                            -LogFile $multiStdout -Failed -TailLines 15
                    }
                    if (Test-Path $multiStderr) {
                        Write-ChildOutput -Label 'multi-scenarios stderr' -Text `
                            ((Get-Content -Path $multiStderr -Raw -Encoding UTF8 -ErrorAction SilentlyContinue)) `
                            -LogFile $multiStderr -Failed -TailLines 10
                    }
                }

                $detailExtra = if (-not $multiCompleted) { ' TIMEOUT' } else { '' }
                Write-StepResult -Step 'multi-scenarios' -Passed $multiOk `
                    -Detail "exit=$($multiProc.ExitCode) iterations=$MultiScenariosIterations${detailExtra}"
            } catch {
                Write-StepResult -Step 'multi-scenarios' -Passed $false -Detail "Exception: $_"
            } finally {
                # A failed (or crashed) suite keeps its captured output: the
                # failure tail above points at these files, and deleting them
                # would break the pointer.
                if ($multiOk -eq $true) {
                    Remove-Item $multiStdout, $multiStderr -Force -ErrorAction SilentlyContinue
                } else {
                    Write-Detail "multi-scenarios output kept: $multiStdout"
                }
            }
        }
    }
}

# ═══════════════════════════════════════════════════════════════
# FINAL STEP — Upgrade browser4-cli to latest version
#
# After all test cycles and stress tests have completed, perform a
# final install/upgrade so the user is left with the latest version
# of browser4-cli — regardless of what earlier steps may have
# installed or uninstalled.
# ═══════════════════════════════════════════════════════════════
Write-StepHeader 'FINAL STEP — Upgrade browser4-cli to latest version'

Write-Info 'Ensuring browser4-cli is at the latest version after all tests …'
if ($Version) { Write-Detail "Installing specific version: $Version" }

$finalUpgradeOk = Invoke-InstallFromRemoteScript -LogFile (Join-Path $script:LogDir 'install-final.log')
if ($finalUpgradeOk) {
    Update-SessionPath
    $finalCliPath = Resolve-CliPath
    if ($finalCliPath) {
        $finalVersionResult = Invoke-CliCommand -Arguments @('--version')
        $finalVersion = if ($finalVersionResult.ExitCode -eq 0) { Format-OneLine -Text $finalVersionResult.Output -MaxChars 60 } else { 'unknown' }
        Write-Detail "browser4-cli is now at: $finalVersion"

        # When a specific version was requested, verify the installed
        # version matches.  The CLI outputs "browser4-cli 4.12.0"
        # (no "v" prefix), while $Version uses "v4.12.0" GitHub-tag
        # format.  Strip the "v" before comparing so both forms work.
        $versionMatches = $true
        if ($Version) {
            $expectedVersion = $Version -replace '^v', ''
            $versionMatches = $finalVersion -match [regex]::Escape($expectedVersion)
            if (-not $versionMatches) {
                Write-WarningMsg "VERSION MISMATCH: expected $Version but installed $finalVersion"
                Write-WarningMsg 'The distribution channel may still be serving an older release.'
                Write-WarningMsg 'Verify that the release has been published to all channels (GitHub, npm, OSS CDN).'
                $finalUpgradeOk = $false
            }
        }

        Write-StepResult -Step 'Final upgrade' -Passed $versionMatches `
            -Detail "Installed: $finalVersion$(if (-not $versionMatches) { " (expected: $Version)" } else { '' })"
    } else {
        Write-StepResult -Step 'Final upgrade' -Passed $false `
            -Detail 'Install script completed but browser4-cli not found on PATH'
    }
} else {
    Write-StepResult -Step 'Final upgrade' -Passed $false `
        -Detail 'Install script failed — browser4-cli may not be at latest version'
}

} finally {
    # ═══════════════════════════════════════════════════════════════
    # Cleanup (guaranteed to run even on error)
    # ═══════════════════════════════════════════════════════════════
    Write-StepHeader 'Cleanup'

    # Stop any server processes that are still running
    Write-Detail 'Ensuring no server processes remain …'
    try {
        & 'browser4-cli' 'kill-all' *>$null
    } catch {
        # browser4-cli may not be available
    }
    Start-Sleep -Seconds 2

    # Force-kill any remaining Java processes tied to Browser4
    try {
        $remaining = Get-Process -Name 'java' -ErrorAction SilentlyContinue |
            Where-Object { $_.CommandLine -match 'browser4|Browser4Bundle' }
        if ($remaining) {
            Write-WarningMsg "Force-killing $($remaining.Count) remaining browser4 processes"
            $remaining | ForEach-Object {
                Write-Detail "PID $($_.Id): $($_.ProcessName)"
                Stop-Process -Id $_.Id -Force -ErrorAction SilentlyContinue
            }
        } else {
            Write-Detail 'No remaining browser4 processes found'
        }
    } catch {
        Write-Detail 'Process check skipped (non-fatal)'
    }

    # Test sandbox directories are under $WorkingDir and will be
    # cleaned up with the working directory.  No restore needed
    # because the user's real ~/.browser4 was never touched.

    # Return to original directory
    Pop-Location

    # Clean up working directory (kept by default for review;
    # pass -RemoveWorkingDir to delete it).  A failing run always keeps it:
    # the install/CLI/stress logs under logs/ are the only place the full
    # child-process output exists, and deleting them on failure is how a
    # diagnosable run becomes a mystery.
    if ($RemoveWorkingDir -and $FailedSteps -eq 0) {
        Write-Detail "Removing working directory: $WorkingDir"
        try {
            Remove-Item $WorkingDir -Recurse -Force -ErrorAction SilentlyContinue
        } catch {
            Write-WarningMsg "Could not fully remove $WorkingDir : $_"
        }
    } elseif ($RemoveWorkingDir) {
        Write-Info "Working directory kept (failed steps present): $WorkingDir"
    } else {
        Write-Info "Working directory kept for review: $WorkingDir"
    }

    # Clean up temp install scripts
    Remove-Item (Join-Path $TempDir 'install-browser4-cli.ps1') -Force -ErrorAction SilentlyContinue
    Remove-Item (Join-Path $TempDir 'install-browser4-cli.sh') -Force -ErrorAction SilentlyContinue

    # Restore original env-var values so the test sandbox doesn't leak
    # into the calling shell session.
    Write-Detail 'Restoring original environment variables …'
    if ($_prevBrowser4CliStateDir) {
        $env:BROWSER4_CLI_STATE_DIR = $_prevBrowser4CliStateDir
    } else {
        Remove-Item Env:\BROWSER4_CLI_STATE_DIR -ErrorAction SilentlyContinue
    }
    if ($_prevBrowser4RuntimeDir) {
        $env:BROWSER4_RUNTIME_DIR = $_prevBrowser4RuntimeDir
    } else {
        Remove-Item Env:\BROWSER4_RUNTIME_DIR -ErrorAction SilentlyContinue
    }
    if ($_prevBrowser4ServerOpts) {
        $env:BROWSER4_SERVER_OPTS = $_prevBrowser4ServerOpts
    } else {
        Remove-Item Env:\BROWSER4_SERVER_OPTS -ErrorAction SilentlyContinue
    }
    if ($_prevBrowser4AutoUpgrade) {
        $env:BROWSER4_AUTO_UPGRADE = $_prevBrowser4AutoUpgrade
    } else {
        Remove-Item Env:\BROWSER4_AUTO_UPGRADE -ErrorAction SilentlyContinue
    }
}

# ═══════════════════════════════════════════════════════════════
# Summary
# ═══════════════════════════════════════════════════════════════
Write-Host ''
Write-Host ('══ TEST-PRODUCTION RESULTS ' + ('═' * 36)) -ForegroundColor Cyan
Write-Host "  Steps  : $TotalSteps total · $PassedSteps passed · $FailedSteps failed" `
    -ForegroundColor $(if ($FailedSteps -eq 0) { 'Green' } else { 'Red' })
Write-Host "  Cycle 1: $(if ($cycle1Ok) { '✅ clean-room install' } else { '❌ clean-room install' })"
Write-Host "  Cycle 2: $(if ($cycle2Ok) { '✅ re-install + timing' } else { '❌ re-install + timing' })"
Write-Host "  Final  : $(if ($finalUpgradeOk) { '✅ upgraded to latest' } else { '❌ upgrade to latest' })"

# The failure list is the whole point of the summary: it names every failed
# check and its reason, so the operator never has to hunt through the log.
if ($FailedSteps -gt 0) {
    Write-Host ''
    Write-Host '  FAILED STEPS' -ForegroundColor Red
    $failed = @($script:FailedStepRecords)
    if ($failed.Count -gt 0) {
        foreach ($record in $failed) {
            $detail = if ($record.Detail) { " — $($record.Detail)" } else { '' }
            Write-Host "    ❌ $($record.Step)$detail" -ForegroundColor Red
        }
    } else {
        Write-Host "    ❌ $FailedSteps step(s) failed (details in the log)" -ForegroundColor Red
    }
}

if ($script:RunLogPath -and (Test-Path $script:RunLogPath)) {
    Write-Host ''
    Write-Host "  Run log: $script:RunLogPath" -ForegroundColor DarkGray
    if ($script:LogDir -and (Test-Path $script:LogDir)) {
        $extra = @(Get-ChildItem -Path $script:LogDir -File -Filter '*.log' -ErrorAction SilentlyContinue |
                Where-Object { $_.FullName -ne $script:RunLogPath })
        if ($extra.Count -gt 0) {
            Write-Host "  Child logs: $($script:LogDir) ($($extra.Count) files)" -ForegroundColor DarkGray
        }
    }
    if (-not $script:ShowDetails) {
        Write-Host '  Tip: pass -ShowDetails to stream child-process output next time.' -ForegroundColor DarkGray
    }
}

if ($FailedSteps -gt 0) {
    Write-Host ''
    Write-Host '  Some acceptance checks FAILED — see the list above.' -ForegroundColor Red
}

exit $(if ($FailedSteps -eq 0) { 0 } else { 1 })
