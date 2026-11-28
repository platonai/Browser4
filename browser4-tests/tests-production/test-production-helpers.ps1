#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# - Use $IsWindows / $IsLinux / $IsMacOS for platform detection.
# - Use "($IsWindows -or $env:OS -eq 'Windows_NT')" for PS 5.1 compat.
# - Windows-only env vars ($env:TEMP) need $env:TMPDIR fallback.
# - Guard "chcp" and other Windows-only commands behind platform checks.
# ═══════════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Unit tests for helper functions defined in test-production.ps1.

.DESCRIPTION
    Extracts pure helper functions from test-production.ps1 via PowerShell's
    AST parser and tests them in isolation -- no browser4-cli installation,
    no network access, no side effects.

    Covers: Assert-OutputContains, Assert-ExitOk, Write-StepResult,
            Get-RuntimeBundleDir, Update-SessionPath, Resolve-CliPath.

    Run standalone:
        pwsh browser4-tests/tests-production/test-production-helpers.ps1

    Run via runner:
        pwsh browser4-tests/tests-production/run-tests.ps1 test-production-helpers
#>

[CmdletBinding()]
param()

$ErrorActionPreference = 'Continue'

# -------------------------------------------------------------------
# Load shared test utilities
# -------------------------------------------------------------------
Import-Module "$PSScriptRoot\test-utils.psm1" -Force
Start-TestSession -Name 'test-production-helpers'

$CliBin = Get-CliBin  # printed for diagnostic purposes
Write-Host "Using CLI: $CliBin" -ForegroundColor DarkGray

Write-TestHeader -Name 'test-production-helpers'

# -------------------------------------------------------------------
# Track additional content-based assertions
# -------------------------------------------------------------------
$script:ContentFailures = 0

function Assert-Output {
    param(
        [string] $Label,
        [scriptblock] $Condition
    )
    if (& $Condition) {
        Write-Host "    ✅ $Label" -ForegroundColor Green
    } else {
        $script:ContentFailures++
        Write-Host "    ❌ $Label" -ForegroundColor Red
    }
}

# -------------------------------------------------------------------
# Helper: extract function definitions from test-production.ps1
# via the PowerShell AST parser.  This avoids executing the full
# acceptance test while still testing the exact current source.
# -------------------------------------------------------------------
function Get-FunctionDefinitionsFromScript {
    param([string]$ScriptPath)

    if (-not (Test-Path $ScriptPath)) {
        Write-Host "ERROR: test-production.ps1 not found at: $ScriptPath" -ForegroundColor Red
        throw "Script not found: $ScriptPath"
    }

    $tokens = $null
    $errors = $null
    $ast = [System.Management.Automation.Language.Parser]::ParseFile(
        $ScriptPath, [ref]$tokens, [ref]$errors
    )

    if ($errors.Count -gt 0) {
        Write-Host "ERROR: Parse errors in $ScriptPath" -ForegroundColor Red
        foreach ($e in $errors) {
            Write-Host "  $($e.Message)" -ForegroundColor Red
        }
        throw "Failed to parse $ScriptPath"
    }

    # FindAll with $true = searchNestedFunctions so helpers inside other
    # functions are also extracted (though test-production.ps1 has none).
    $functionDefs = $ast.FindAll({
        param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst]
    }, $true)

    if ($functionDefs.Count -eq 0) {
        Write-Host "WARNING: No function definitions found in $ScriptPath" -ForegroundColor Yellow
    }

    Write-Host "Extracted $($functionDefs.Count) function definitions from test-production.ps1" -ForegroundColor DarkGray

    return ($functionDefs | ForEach-Object { $_.Extent.Text }) -join "`n`n"
}

# -------------------------------------------------------------------
# Set up script-scoped variables that the extracted functions reference.
# These mirror lines 108-176 of test-production.ps1 exactly.
# -------------------------------------------------------------------

# OS detection (mirrors lines 108-121 of test-production.ps1)
if ($PSVersionTable.PSVersion.Major -ge 6) {
    $script:OSWin   = $IsWindows
    $script:OSLinux = $IsLinux
    $script:OSMac   = $IsMacOS
} else {
    $script:OSWin   = [System.Environment]::OSVersion.Platform -eq 'Win32NT'
    $script:OSMac   = $false
    $script:OSLinux = $false
}

# Platform-specific paths (mirrors lines 130-146)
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
    $env:HOME
}

# Constants (mirrors test-production.ps1's constant block)
$InstallPs1Url   = 'https://browser4.oss-cn-beijing.aliyuncs.com/scripts/install-browser4-cli.ps1'
$InstallShUrl    = 'https://browser4.oss-cn-beijing.aliyuncs.com/scripts/install-browser4-cli.sh'
# The harness runs against a sandbox state dir, but the extracted helpers only
# need *a* value here — the directory-discovery tests override it per case.
$Browser4Home    = if ($script:OSWin) { Join-Path $env:USERPROFILE '.browser4' } else { Join-Path $env:HOME '.browser4' }
$UserBrowser4Home = $Browser4Home
# Documented default — only a last-resort fallback for the endpoint resolver.
$ServerBaseUrl   = 'http://localhost:18182'
$ServerHealthUrl = "$ServerBaseUrl/actuator/health"
# The CLI's built-in default, kept as the second fallback candidate.
$LegacyServerBaseUrl = 'http://localhost:8182'
# Set by Wait-ServerHealthy once a live endpoint is observed.
$script:ActiveServerBaseUrl = ''

# Runtime data directory (mirrors lines 158-169)
$RuntimeDataDir = if ($script:OSWin) {
    Join-Path $script:AppData 'browser4'
} elseif ($script:OSMac) {
    Join-Path $env:HOME 'Library/Application Support/browser4'
} else {
    if ($env:XDG_DATA_HOME) {
        Join-Path $env:XDG_DATA_HOME 'browser4'
    } else {
        Join-Path $env:HOME '.local/share/browser4'
    }
}

# State tracking counters (mirrors lines 174-176)
$script:TotalSteps  = 0
$script:PassedSteps = 0
$script:FailedSteps = 0

# -------------------------------------------------------------------
# Resolve the path to test-production.ps1 and extract function defs
# -------------------------------------------------------------------
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path

# This helper unit-tests the acceptance harness, so — unlike every other script
# in this directory — it does need a repository checkout.  Resolve the harness
# from the repo root and fail with an actionable message when there is none.
# Split-Path twice instead of joining '..\..' so the lookup also works on
# Linux/macOS, where a backslash is a literal character, not a separator.
$RepoRootCandidate = Split-Path -Parent (Split-Path -Parent $ScriptDir)
$RepoRoot = if ($RepoRootCandidate -and (Test-Path (Join-Path $RepoRootCandidate 'pom.xml'))) {
    $RepoRootCandidate
} elseif ($env:BROWSER4_REPO_ROOT -and (Test-Path (Join-Path $env:BROWSER4_REPO_ROOT 'pom.xml'))) {
    (Resolve-Path $env:BROWSER4_REPO_ROOT).Path
} else {
    $null
}

$TestProductionPath = if ($RepoRoot) {
    Join-Path (Join-Path $RepoRoot 'bin') 'test-production.ps1'
} else {
    ''
}

if (-not $TestProductionPath -or -not (Test-Path $TestProductionPath)) {
    Write-Host ''
    Write-Host 'ERROR: bin/test-production.ps1 was not found.' -ForegroundColor Red
    Write-Host '       This script unit-tests the acceptance harness, so it must run from' -ForegroundColor Red
    Write-Host '       inside a Browser4 checkout.  Set BROWSER4_REPO_ROOT to the checkout' -ForegroundColor Red
    Write-Host '       root when running it from anywhere else.' -ForegroundColor Red
    exit 1
}

Write-Host "Source : $TestProductionPath" -ForegroundColor DarkGray
Write-Host "OS     : Win=$($script:OSWin) Linux=$($script:OSLinux) Mac=$($script:OSMac)" -ForegroundColor DarkGray

$functionText = Get-FunctionDefinitionsFromScript -ScriptPath $TestProductionPath
Invoke-Expression $functionText

Write-Host ''

# -------------------------------------------------------------------
# Helper: reset step counters between Write-StepResult test cases
# -------------------------------------------------------------------
function Reset-Counters {
    $script:TotalSteps  = 0
    $script:PassedSteps = 0
    $script:FailedSteps = 0
}

# -------------------------------------------------------------------
# Helper: assert a function returns an expected value and register
# the result with the test framework.
# -------------------------------------------------------------------
function Assert-Returns {
    param(
        [string]$Label,
        $Actual,
        $Expected,
        [string]$Description = ''
    )
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $passed = ($Actual -eq $Expected) -or
              ($null -eq $Actual -and $null -eq $Expected)
    $sw.Stop()
    $exitCode = if ($passed) { 0 } else { 1 }
    $detail = if ($Description) { $Description } else { "expected=$Expected actual=$Actual" }
    Register-CliResult -Label $Label -ExitCode $exitCode -Elapsed $sw.Elapsed

    if (-not $passed) {
        Write-Host "    ❌ $Label — expected '$Expected', got '$Actual'" -ForegroundColor Red
        $script:ContentFailures++
    } else {
        Write-Host "    ✅ $Label" -ForegroundColor Green
    }
}

# ═══════════════════════════════════════════════════════════════════
# TESTS: Assert-OutputContains
# ═══════════════════════════════════════════════════════════════════
Write-Host "━━━ Assert-OutputContains: basic matching ━━━" -ForegroundColor Cyan

$actual = Assert-OutputContains -Output 'hello world' -Pattern 'hello'
Assert-Returns -Label 'pattern at start' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output 'say hello world' -Pattern 'hello'
Assert-Returns -Label 'pattern in middle' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output 'goodbye hello' -Pattern 'hello'
Assert-Returns -Label 'pattern at end' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output 'hello world' -Pattern 'xyz'
Assert-Returns -Label 'pattern absent' -Actual $actual -Expected $false

$actual = Assert-OutputContains -Output 'hello world' -Pattern 'hello world'
Assert-Returns -Label 'pattern equals entire output' -Actual $actual -Expected $true

Write-Host "━━━ Assert-OutputContains: empty / null edge cases ━━━" -ForegroundColor Cyan

$actual = Assert-OutputContains -Output '' -Pattern 'x'
Assert-Returns -Label 'empty output, non-empty pattern' -Actual $actual -Expected $false

$actual = Assert-OutputContains -Output '' -Pattern ''
Assert-Returns -Label 'both empty' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output $null -Pattern 'x'
Assert-Returns -Label 'null output' -Actual $actual -Expected $false

Write-Host "━━━ Assert-OutputContains: regex meta-character escaping ━━━" -ForegroundColor Cyan

# [regex]::Escape must treat these as literals, not regex operators.
$actual = Assert-OutputContains -Output 'price is 5.99' -Pattern '5.99'
Assert-Returns -Label 'dot is literal (not "any char")' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output 'a+b*c' -Pattern 'a+b*c'
Assert-Returns -Label 'plus and star are literal' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output 'file [v1].txt' -Pattern '[v1]'
Assert-Returns -Label 'square brackets are literal' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output '(test) {1,2}' -Pattern '(test) {1,2}'
Assert-Returns -Label 'parentheses and braces are literal' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output 'cost ^ 2 = 4' -Pattern '^'
Assert-Returns -Label 'caret is literal (not start anchor)' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output 'a|b|c' -Pattern 'a|b'
Assert-Returns -Label 'pipe is literal (not alternation)' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output 'C:\Users\test' -Pattern 'C:\Users\test'
Assert-Returns -Label 'backslash is literal' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output 'costs $5.00' -Pattern '$5.00'
Assert-Returns -Label 'dollar sign is literal (not end anchor)' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output 'ready?' -Pattern 'ready?'
Assert-Returns -Label 'question mark is literal (not optional quantifier)' -Actual $actual -Expected $true

Write-Host "━━━ Assert-OutputContains: multi-line / long output ━━━" -ForegroundColor Cyan

$actual = Assert-OutputContains -Output "line1`nline2`nline3" -Pattern 'line2'
Assert-Returns -Label 'multi-line output' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output "line1`nline2`nline3" -Pattern "line2`nline3"
Assert-Returns -Label 'multi-line pattern' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output ('x' * 600) -Pattern 'notfound'
Assert-Returns -Label 'output >500 chars, pattern not present' -Actual $actual -Expected $false

Write-Host "━━━ Assert-OutputContains: case sensitivity ━━━" -ForegroundColor Cyan

# PowerShell -match is case-insensitive by default.
$actual = Assert-OutputContains -Output 'hello world' -Pattern 'HELLO'
Assert-Returns -Label 'case-insensitive match (lowercase output, uppercase pattern)' -Actual $actual -Expected $true

$actual = Assert-OutputContains -Output 'HELLO WORLD' -Pattern 'hello'
Assert-Returns -Label 'case-insensitive match (uppercase output, lowercase pattern)' -Actual $actual -Expected $true

# ═══════════════════════════════════════════════════════════════════
# TESTS: Assert-ExitOk
# ═══════════════════════════════════════════════════════════════════
Write-Host "━━━ Assert-ExitOk ━━━" -ForegroundColor Cyan

$actual = Assert-ExitOk 0
Assert-Returns -Label 'exit code 0 returns true' -Actual $actual -Expected $true

$actual = Assert-ExitOk 1
Assert-Returns -Label 'exit code 1 returns false' -Actual $actual -Expected $false

$actual = Assert-ExitOk (-1)
Assert-Returns -Label 'exit code -1 returns false' -Actual $actual -Expected $false

$actual = Assert-ExitOk 255
Assert-Returns -Label 'exit code 255 returns false' -Actual $actual -Expected $false

# Note: [int] type constraint coerces $null to 0, so $null is treated as OK.
# In practice, exit codes from process objects are never $null.
$actual = Assert-ExitOk $null
Assert-Returns -Label 'null exit code coerces to 0 → returns true' -Actual $actual -Expected $true

# ═══════════════════════════════════════════════════════════════════
# TESTS: Write-StepResult (counter behavior)
# ═══════════════════════════════════════════════════════════════════
Write-Host "━━━ Write-StepResult: single pass ━━━" -ForegroundColor Cyan

Reset-Counters
$out = Write-StepResult -Step 'alpha' -Passed $true -Detail 'ok'
Assert-Returns -Label 'single pass: TotalSteps=1' -Actual $script:TotalSteps -Expected 1
Assert-Returns -Label 'single pass: PassedSteps=1' -Actual $script:PassedSteps -Expected 1
Assert-Returns -Label 'single pass: FailedSteps=0' -Actual $script:FailedSteps -Expected 0

Write-Host "━━━ Write-StepResult: single fail ━━━" -ForegroundColor Cyan

Reset-Counters
$out = Write-StepResult -Step 'beta' -Passed $false -Detail 'fail'
Assert-Returns -Label 'single fail: TotalSteps=1' -Actual $script:TotalSteps -Expected 1
Assert-Returns -Label 'single fail: PassedSteps=0' -Actual $script:PassedSteps -Expected 0
Assert-Returns -Label 'single fail: FailedSteps=1' -Actual $script:FailedSteps -Expected 1

Write-Host "━━━ Write-StepResult: accumulation ━━━" -ForegroundColor Cyan

Reset-Counters
$null = Write-StepResult -Step 'a' -Passed $true
$null = Write-StepResult -Step 'b' -Passed $true
$null = Write-StepResult -Step 'c' -Passed $false
$null = Write-StepResult -Step 'd' -Passed $true
$null = Write-StepResult -Step 'e' -Passed $false
Assert-Returns -Label 'accumulation: TotalSteps=5' -Actual $script:TotalSteps -Expected 5
Assert-Returns -Label 'accumulation: PassedSteps=3' -Actual $script:PassedSteps -Expected 3
Assert-Returns -Label 'accumulation: FailedSteps=2' -Actual $script:FailedSteps -Expected 2

Write-Host "━━━ Write-StepResult: edge cases ━━━" -ForegroundColor Cyan

Reset-Counters
$out = Write-StepResult -Step 'gamma' -Passed $true -Detail ''
Assert-Returns -Label 'empty detail: TotalSteps=1' -Actual $script:TotalSteps -Expected 1
Assert-Returns -Label 'empty detail: PassedSteps=1' -Actual $script:PassedSteps -Expected 1

Reset-Counters
$out = Write-StepResult -Step 'delta' -Passed $true
# When Detail is omitted, param $Detail defaults to '' (not $null, due to [string] type)
Assert-Returns -Label 'no detail param: TotalSteps=1' -Actual $script:TotalSteps -Expected 1
Assert-Returns -Label 'no detail param: PassedSteps=1' -Actual $script:PassedSteps -Expected 1

# ═══════════════════════════════════════════════════════════════════
# TESTS: output-layer helpers (Format-OneLine / Get-CleanLines)
#
# These exist so a child process's output can be shown without flooding the
# console.  The CR cases matter: the install script and the stress suite
# redraw progress with '\r', and a naive newline split produced single
# multi-kilobyte "lines" that buried every result.
# ═══════════════════════════════════════════════════════════════════
Write-Host "━━━ Format-OneLine: one-line compaction ━━━" -ForegroundColor Cyan

$actual = Format-OneLine -Text 'plain text'
Assert-Returns -Label 'FOL: plain text unchanged' -Actual $actual -Expected 'plain text'

$actual = Format-OneLine -Text "  padded   text  "
Assert-Returns -Label 'FOL: whitespace trimmed and collapsed' -Actual $actual -Expected 'padded text'

$actual = Format-OneLine -Text "line1`nline2"
Assert-Returns -Label 'FOL: newlines become one space' -Actual $actual -Expected 'line1 line2'

$actual = Format-OneLine -Text "`r  progress 1`r  progress 42`r  progress 100"
Assert-Returns -Label 'FOL: CR redraw keeps the last frame' -Actual $actual -Expected 'progress 100'

$actual = Format-OneLine -Text ('x' * 50) -MaxChars 20
Assert-Returns -Label 'FOL: truncates to MaxChars' -Actual $actual.Length -Expected 20
Assert-Returns -Label 'FOL: truncation ends with an ellipsis' -Actual $actual.EndsWith('…') -Expected $true

$actual = Format-OneLine -Text ''
Assert-Returns -Label 'FOL: empty input → empty string' -Actual $actual -Expected ''

$actual = Format-OneLine -Text $null
Assert-Returns -Label 'FOL: null input → empty string' -Actual $actual -Expected ''

Write-Host "━━━ Get-CleanLines ━━━" -ForegroundColor Cyan

$actual = @(Get-CleanLines -Text "a`r`nb`rc`nd")
Assert-Returns -Label 'GCL: CRLF, lone CR and LF all split' -Actual ($actual -join '|') -Expected 'a|b|c|d'

$actual = @(Get-CleanLines -Text "a`n`n   `n b")
Assert-Returns -Label 'GCL: blank and whitespace-only lines dropped' -Actual ($actual -join '|') -Expected 'a|b'

$actual = @(Get-CleanLines -Text '')
Assert-Returns -Label 'GCL: empty input → no lines' -Actual $actual.Count -Expected 0

$actual = @(Get-CleanLines -Text ('y' * 30) -MaxChars 10)
Assert-Returns -Label 'GCL: every line is truncated' -Actual $actual[0].Length -Expected 10

# ═══════════════════════════════════════════════════════════════════
# TESTS: Write-StepResult records failures for the summary
# ═══════════════════════════════════════════════════════════════════
Write-Host "━━━ Write-StepResult: failure records ━━━" -ForegroundColor Cyan

# Note: @($null).Count is 1 in PowerShell (the null becomes an element), so
# assert on the list's own .Count instead of wrapping it.
Reset-Counters
$script:FailedStepRecords = [System.Collections.Generic.List[object]]::new()
$null = Write-StepResult -Step 'ok-step' -Passed $true -Detail 'fine'
Assert-Returns -Label 'WSR: a passing step is not recorded' -Actual $script:FailedStepRecords.Count -Expected 0

$null = Write-StepResult -Step 'bad-step' -Passed $false -Detail 'boom'
Assert-Returns -Label 'WSR: a failing step is recorded' -Actual $script:FailedStepRecords.Count -Expected 1
Assert-Returns -Label 'WSR: record keeps the step name' -Actual $script:FailedStepRecords[0].Step -Expected 'bad-step'
Assert-Returns -Label 'WSR: record keeps the detail' -Actual $script:FailedStepRecords[0].Detail -Expected 'boom'

$null = Write-StepResult -Step 'bad-step-2' -Passed $false
Assert-Returns -Label 'WSR: a second failure is appended' -Actual $script:FailedStepRecords.Count -Expected 2
Assert-Returns -Label 'WSR: recorded step with no detail has empty detail' -Actual $script:FailedStepRecords[1].Detail -Expected ''

# The list is created lazily so the AST-extracted functions can run standalone
# (the acceptance script itself initializes it up front).
$script:FailedStepRecords = $null
$null = Write-StepResult -Step 'lazy-step' -Passed $false
Assert-Returns -Label 'WSR: failure list is created on demand' -Actual ($null -ne $script:FailedStepRecords) -Expected $true
Assert-Returns -Label 'WSR: lazy list holds the failure' -Actual $script:FailedStepRecords.Count -Expected 1

# ═══════════════════════════════════════════════════════════════════
# TESTS: Write-ChildOutput (console digest vs full log)
# ═══════════════════════════════════════════════════════════════════
Write-Host "━━━ Write-ChildOutput: compact / failed / details ━━━" -ForegroundColor Cyan

function Get-ConsoleText {
    param([scriptblock]$Block)
    # Write-Host writes to the information stream, so 6>&1 captures exactly
    # what the operator would have seen — without printing it during the test.
    return ((& $Block 6>&1 | ForEach-Object { $_.ToString() }) -join "`n")
}

$childText = "downloading runtime bundle`n[1/4] 25%`n[2/4] 50%`n[3/4] 75%`n[4/4] done"
$script:ShowDetails = $false

$out = Get-ConsoleText { Write-ChildOutput -Label 'install script' -Text $childText }
$consoleLines = @($out -split "`n" | Where-Object { $_ })
Assert-Returns -Label 'WCO compact: one console line only' -Actual $consoleLines.Count -Expected 1
Assert-Returns -Label 'WCO compact: names the child' -Actual ($out -match 'install script') -Expected $true
Assert-Returns -Label 'WCO compact: hides the child lines' -Actual ($out -match '\[2/4\]') -Expected $false

$out = Get-ConsoleText { Write-ChildOutput -Label 'install script' -Text 'only one thing' }
Assert-Returns -Label 'WCO compact: singular "line"' -Actual ($out -match '1 line') -Expected $true

$out = Get-ConsoleText { Write-ChildOutput -Label 'open stderr' -Text $childText -Failed -TailLines 2 }
Assert-Returns -Label 'WCO failed: shows the tail' -Actual ($out -match '\[4/4\] done') -Expected $true
Assert-Returns -Label 'WCO failed: hides the head' -Actual ($out -match 'downloading runtime bundle') -Expected $false
Assert-Returns -Label 'WCO failed: labels the tail as failure output' -Actual ($out -match 'failure output') -Expected $true

$script:ShowDetails = $true
$out = Get-ConsoleText { Write-ChildOutput -Label 'install script' -Text $childText }
Assert-Returns -Label 'WCO details: every line is echoed' -Actual ($out -match '\[2/4\] 50%') -Expected $true
Assert-Returns -Label 'WCO details: no failure banner on success' -Actual ($out -match 'failure output') -Expected $false
$script:ShowDetails = $false

# Compact mode still records everything in the run log — the console is a
# digest, not the record.  Point the log at a temp file for this case.
$tmpLogRoot = Join-Path ([System.IO.Path]::GetTempPath()) "b4-test-runlog-$([System.IO.Path]::GetRandomFileName())"
$script:RunLogPath = Join-Path $tmpLogRoot 'logs/run.log'
$script:RunLogReady = $false
try {
    $null = Get-ConsoleText { Write-ChildOutput -Label 'install script' -Text $childText }
    $logText = if (Test-Path $script:RunLogPath) { Get-Content -Path $script:RunLogPath -Raw } else { '' }
    Assert-Returns -Label 'WCO log: raw child output is recorded' -Actual ($logText -match '\[2/4\] 50%') -Expected $true
    Assert-Returns -Label 'WCO log: block is labelled' -Actual ($logText -match '--- install script ---') -Expected $true
} finally {
    $script:RunLogPath = ''
    $script:RunLogReady = $false
    Remove-Item $tmpLogRoot -Recurse -Force -ErrorAction SilentlyContinue
}

# ═══════════════════════════════════════════════════════════════════
# TESTS: Get-RuntimeBundleDir
# ═══════════════════════════════════════════════════════════════════
Write-Host "━━━ Get-RuntimeBundleDir: directory discovery ━━━" -ForegroundColor Cyan

# We test by creating a controlled temp tree and overriding $Browser4Home.
# Each test case gets its own isolated temp directory.
function New-TestHome {
    param([scriptblock]$Setup)
    $testRoot = Join-Path ([System.IO.Path]::GetTempPath()) "b4-test-grbd-$([System.IO.Path]::GetRandomFileName())"
    $null = New-Item -Path $testRoot -ItemType Directory -Force
    try {
        & $Setup $testRoot
        $originalHome = $Browser4Home
        $originalRuntimeDir = $RuntimeDataDir
        $originalAppData = $script:AppData
        $originalLocalAppData = $script:LocalAppData
        $originalOSWin = $script:OSWin
        # Override paths so Get-RuntimeBundleDir searches the test tree.
        # Force Windows search path to exercise both roots on all platforms.
        Set-Variable -Scope script -Name Browser4Home  -Value $testRoot
        Set-Variable -Scope script -Name RuntimeDataDir -Value $testRoot
        Set-Variable -Scope script -Name AppData       -Value $testRoot
        Set-Variable -Scope script -Name LocalAppData  -Value $testRoot
        Set-Variable -Scope script -Name OSWin         -Value $true  # enable multi-root search
        try {
            $result = Get-RuntimeBundleDir
            return @{ Root = $testRoot; Result = $result }
        } finally {
            Set-Variable -Scope script -Name Browser4Home  -Value $originalHome
            Set-Variable -Scope script -Name RuntimeDataDir -Value $originalRuntimeDir
            Set-Variable -Scope script -Name AppData        -Value $originalAppData
            Set-Variable -Scope script -Name LocalAppData   -Value $originalLocalAppData
            Set-Variable -Scope script -Name OSWin          -Value $originalOSWin
        }
    } catch {
        # Best-effort cleanup on failure
        Remove-Item $testRoot -Recurse -Force -ErrorAction SilentlyContinue
        throw
    }
}

# Build a path from segments without embedding backslashes: this script claims
# to run on Linux/macOS too, where `'a\b'` is a single literal file name rather
# than a nested path, which would silently break every case below.
function Join-Segments {
    param([string]$Root, [string[]]$Segments)
    $path = $Root
    foreach ($segment in $Segments) { $path = Join-Path $path $segment }
    return $path
}

# Case 1: No home directory at all
$r = New-TestHome -Setup { param($root) }
Remove-Item $r.Root -Recurse -Force -ErrorAction SilentlyContinue
Assert-Returns -Label 'GRBD: no home dir → null' -Actual $r.Result -Expected $null

# Case 2: Home dir exists but empty
$r = New-TestHome -Setup { param($root) { } }
Assert-Returns -Label 'GRBD: empty home dir → null' -Actual $r.Result -Expected $null
Remove-Item $r.Root -Recurse -Force -ErrorAction SilentlyContinue

# Case 3: browser4-bundle dir exists but no Browser4Bundle.jar inside
$r = New-TestHome -Setup {
    param($root)
    $null = New-Item -Path (Join-Segments $root @('runtime', 'browser4-bundle')) -ItemType Directory -Force
}
Assert-Returns -Label 'GRBD: bundle dir without jar → null' -Actual $r.Result -Expected $null
Remove-Item $r.Root -Recurse -Force -ErrorAction SilentlyContinue

# Case 4: browser4-bundle dir with Browser4Bundle.jar — found
$r = New-TestHome -Setup {
    param($root)
    $bundleDir = Join-Segments $root @('runtime', 'browser4-bundle')
    $null = New-Item -Path $bundleDir -ItemType Directory -Force
    $null = New-Item -Path (Join-Path $bundleDir 'Browser4Bundle.jar') -ItemType File -Force
}
$found = ($null -ne $r.Result) -and $r.Result.EndsWith('browser4-bundle')
Assert-Returns -Label 'GRBD: bundle dir with jar → path' -Actual $found -Expected $true
Remove-Item $r.Root -Recurse -Force -ErrorAction SilentlyContinue

# Case 5: Two nested browser4-bundle dirs, only one has the jar
$r = New-TestHome -Setup {
    param($root)
    $emptyDir = Join-Segments $root @('a', 'browser4-bundle')
    $fullDir  = Join-Segments $root @('b', 'browser4-bundle')
    $null = New-Item -Path $emptyDir -ItemType Directory -Force
    $null = New-Item -Path $fullDir  -ItemType Directory -Force
    $null = New-Item -Path (Join-Path $fullDir 'Browser4Bundle.jar') -ItemType File -Force
}
$found = ($null -ne $r.Result) -and $r.Result.EndsWith('browser4-bundle')
Assert-Returns -Label 'GRBD: finds bundle with jar among multiple' -Actual $found -Expected $true
Remove-Item $r.Root -Recurse -Force -ErrorAction SilentlyContinue

# Case 6: Bundle is deep (nested several levels)
$r = New-TestHome -Setup {
    param($root)
    $bundleDir = Join-Segments $root @('x', 'y', 'z', 'browser4-bundle')
    $null = New-Item -Path $bundleDir -ItemType Directory -Force
    $null = New-Item -Path (Join-Path $bundleDir 'Browser4Bundle.jar') -ItemType File -Force
}
$found = ($null -ne $r.Result) -and $r.Result.EndsWith('browser4-bundle')
Assert-Returns -Label 'GRBD: finds deeply nested bundle' -Actual $found -Expected $true
Remove-Item $r.Root -Recurse -Force -ErrorAction SilentlyContinue

# Case 7: Browser4Bundle.jar is a directory, not a file
# Test-Path returns $true for directories too, so this is a doc-edge-case.
$r = New-TestHome -Setup {
    param($root)
    $bundleDir = Join-Segments $root @('runtime', 'browser4-bundle')
    $null = New-Item -Path $bundleDir -ItemType Directory -Force
    # Create Browser4Bundle.jar as a directory (not a file)
    $null = New-Item -Path (Join-Path $bundleDir 'Browser4Bundle.jar') -ItemType Directory -Force
}
$found = ($null -ne $r.Result) -and $r.Result.EndsWith('browser4-bundle')
Assert-Returns -Label 'GRBD: jar-is-directory (finds it — Test-Path is true for dirs)' -Actual $found -Expected $true
Remove-Item $r.Root -Recurse -Force -ErrorAction SilentlyContinue

# ── Current (versioned) layout: {root}/runtime/{tag}/lib/Browser4Bundle.jar ──
# The legacy cases above kept passing while the real layout went undetected,
# which is exactly how `open (warm start)` came to be reported as
# "skipped (bundle not cached)" on every run.

# Case 8: current.tag names the installed version
$r = New-TestHome -Setup {
    param($root)
    $libDir = Join-Path (Join-Path (Join-Path $root 'runtime') 'v4.14.0-rc.7') 'lib'
    $null = New-Item -Path $libDir -ItemType Directory -Force
    $null = New-Item -Path (Join-Path $libDir 'Browser4Bundle.jar') -ItemType File -Force
    Set-Content -Path (Join-Path (Join-Path $root 'runtime') 'current.tag') -Value 'v4.14.0-rc.7'
}
$found = ($null -ne $r.Result) -and $r.Result.EndsWith('v4.14.0-rc.7')
Assert-Returns -Label 'GRBD: versioned layout via current.tag → install dir' -Actual $found -Expected $true
Remove-Item $r.Root -Recurse -Force -ErrorAction SilentlyContinue

# Case 9: versioned layout without current.tag is still discovered by scanning
$r = New-TestHome -Setup {
    param($root)
    $libDir = Join-Path (Join-Path (Join-Path $root 'runtime') 'v4.13.25') 'lib'
    $null = New-Item -Path $libDir -ItemType Directory -Force
    $null = New-Item -Path (Join-Path $libDir 'Browser4Bundle.jar') -ItemType File -Force
}
$found = ($null -ne $r.Result) -and $r.Result.EndsWith('v4.13.25')
Assert-Returns -Label 'GRBD: versioned layout without current.tag → install dir' -Actual $found -Expected $true
Remove-Item $r.Root -Recurse -Force -ErrorAction SilentlyContinue

# Case 10: versioned directory present but no lib/Browser4Bundle.jar → not a bundle
$r = New-TestHome -Setup {
    param($root)
    $null = New-Item -Path (Join-Path (Join-Path (Join-Path $root 'runtime') 'v4.14.0-rc.7') 'lib') -ItemType Directory -Force
    Set-Content -Path (Join-Path (Join-Path $root 'runtime') 'current.tag') -Value 'v4.14.0-rc.7'
}
Assert-Returns -Label 'GRBD: versioned dir without jar → null' -Actual $r.Result -Expected $null
Remove-Item $r.Root -Recurse -Force -ErrorAction SilentlyContinue

# Case 11: a stale current.tag pointing at a deleted version falls back to scanning
$r = New-TestHome -Setup {
    param($root)
    $libDir = Join-Path (Join-Path (Join-Path $root 'runtime') 'v4.13.25') 'lib'
    $null = New-Item -Path $libDir -ItemType Directory -Force
    $null = New-Item -Path (Join-Path $libDir 'Browser4Bundle.jar') -ItemType File -Force
    Set-Content -Path (Join-Path (Join-Path $root 'runtime') 'current.tag') -Value 'v4.99.0-gone'
}
$found = ($null -ne $r.Result) -and $r.Result.EndsWith('v4.13.25')
Assert-Returns -Label 'GRBD: stale current.tag → falls back to an existing install' -Actual $found -Expected $true
Remove-Item $r.Root -Recurse -Force -ErrorAction SilentlyContinue

# ═══════════════════════════════════════════════════════════════════
# TESTS: Get-ServerBaseUrlCandidates
# ═══════════════════════════════════════════════════════════════════
Write-Host "━━━ Get-ServerBaseUrlCandidates: endpoint discovery ━━━" -ForegroundColor Cyan

# The harness must never hardcode the server endpoint: the CLI's built-in
# default (8182) and the documented one (18182) disagree, and a user's
# config.json can point anywhere.  These cases pin the resolution order.
function New-EndpointTestHome {
    param([scriptblock]$Setup)
    $testRoot = Join-Path ([System.IO.Path]::GetTempPath()) "b4-test-endpoint-$([System.IO.Path]::GetRandomFileName())"
    $null = New-Item -Path $testRoot -ItemType Directory -Force
    $originalHome     = $Browser4Home
    $originalUserHome = $UserBrowser4Home
    $originalActive   = $script:ActiveServerBaseUrl
    $stateDir = Join-Path $testRoot 'state'
    $userHome = Join-Path $testRoot 'userhome'
    $null = New-Item -Path $stateDir -ItemType Directory -Force
    $null = New-Item -Path $userHome -ItemType Directory -Force
    Set-Variable -Scope script -Name Browser4Home     -Value $stateDir
    Set-Variable -Scope script -Name UserBrowser4Home -Value $userHome
    $script:ActiveServerBaseUrl = ''
    try {
        & $Setup @{ State = $stateDir; UserHome = $userHome; Root = $testRoot }
        Set-Variable -Scope script -Name Browser4Home     -Value $stateDir
        Set-Variable -Scope script -Name UserBrowser4Home -Value $userHome
        return @{ Candidates = @(Get-ServerBaseUrlCandidates) }
    } finally {
        Set-Variable -Scope script -Name Browser4Home     -Value $originalHome
        Set-Variable -Scope script -Name UserBrowser4Home -Value $originalUserHome
        $script:ActiveServerBaseUrl = $originalActive
        Remove-Item $testRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
}

# Case 1: no state at all → documented default first, then the CLI's built-in one
$r = New-EndpointTestHome -Setup { param($dirs) }
Assert-Returns -Label 'ESBUC: empty sandbox → 18182 then 8182' -Actual ($r.Candidates -join ',') `
    -Expected 'http://localhost:18182,http://localhost:8182'

# Case 2: cli-state.json wins — this is what `browser4-cli open` writes
$r = New-EndpointTestHome -Setup {
    param($dirs)
    Set-Content -Path (Join-Path $dirs.State 'cli-state.json') -Value '{"baseUrl":"http://localhost:8182"}' -Encoding UTF8
}
Assert-Returns -Label 'ESBUC: cli-state.json endpoint comes first' -Actual $r.Candidates[0] -Expected 'http://localhost:8182'
Assert-Returns -Label 'ESBUC: documented default still appended' -Actual ($r.Candidates -contains 'http://localhost:18182') -Expected $true

# Case 3: cli-managed-processes.json is used when cli-state.json is absent
$r = New-EndpointTestHome -Setup {
    param($dirs)
    $json = '{"processes":[{"pid":1,"baseUrl":"http://localhost:18282","port":18282}]}'
    Set-Content -Path (Join-Path $dirs.State 'cli-managed-processes.json') -Value $json -Encoding UTF8
}
Assert-Returns -Label 'ESBUC: managed-process endpoint is honoured' -Actual $r.Candidates[0] -Expected 'http://localhost:18282'

# Case 4: the user's own config.json is honoured (read-only)
$r = New-EndpointTestHome -Setup {
    param($dirs)
    Set-Content -Path (Join-Path $dirs.UserHome 'config.json') -Value '{"server":"http://localhost:19090"}' -Encoding UTF8
}
Assert-Returns -Label 'ESBUC: user config.json server is honoured' -Actual ($r.Candidates -contains 'http://localhost:19090') -Expected $true

# Case 5: malformed state must not throw — fall back to the defaults
$r = New-EndpointTestHome -Setup {
    param($dirs)
    Set-Content -Path (Join-Path $dirs.State 'cli-state.json') -Value '{not json' -Encoding UTF8
}
Assert-Returns -Label 'ESBUC: corrupt state file → defaults, no throw' -Actual ($r.Candidates -join ',') `
    -Expected 'http://localhost:18182,http://localhost:8182'

# Case 6: endpoints are de-duplicated and normalised (trailing slash trimmed)
$r = New-EndpointTestHome -Setup {
    param($dirs)
    Set-Content -Path (Join-Path $dirs.State 'cli-state.json') -Value '{"baseUrl":"http://localhost:18182/"}' -Encoding UTF8
}
Assert-Returns -Label 'ESBUC: duplicates collapsed, trailing slash trimmed' -Actual ($r.Candidates -join ',') `
    -Expected 'http://localhost:18182,http://localhost:8182'

# ═══════════════════════════════════════════════════════════════════
# TESTS: Update-SessionPath
# ═══════════════════════════════════════════════════════════════════
Write-Host "━━━ Update-SessionPath ━━━" -ForegroundColor Cyan

if ($script:OSWin) {
    Write-Host "    ℹ️  Skipping Update-SessionPath detailed tests on Windows (registry-dependent)" -ForegroundColor DarkGray
    # Smoke test: call it and verify it doesn't crash
    $originalPath = $env:Path
    try {
        Update-SessionPath
        Assert-Returns -Label 'USP: does not crash on Windows' -Actual $true -Expected $true
    } catch {
        Assert-Returns -Label "USP: crashed on Windows: $_" -Actual $false -Expected $true
    }
    $env:Path = $originalPath
} else {
    # Unix: test adding ~/.local/bin to PATH
    $localBin = Join-Path $env:HOME '.local/bin'
    $originalPath = $env:Path
    try {
        # Case 1: ~/.local/bin exists but not in PATH
        $null = New-Item -Path $localBin -ItemType Directory -Force -ErrorAction SilentlyContinue
        # Remove ~/.local/bin from PATH if present
        $cleanPath = ($env:Path -split [System.IO.Path]::PathSeparator |
            Where-Object { $_ -ne $localBin }) -join [System.IO.Path]::PathSeparator
        $env:Path = $cleanPath
        Update-SessionPath
        $hasLocalBin = ($env:Path -split [System.IO.Path]::PathSeparator) -contains $localBin
        Assert-Returns -Label 'USP: adds ~/.local/bin when exists and not in PATH' -Actual $hasLocalBin -Expected $true
    } finally {
        $env:Path = $originalPath
    }

    # Case 2: ~/.local/bin already in PATH — no duplicate
    $originalPath = $env:Path
    try {
        $null = New-Item -Path $localBin -ItemType Directory -Force -ErrorAction SilentlyContinue
        $env:Path = "$localBin$([System.IO.Path]::PathSeparator)$originalPath"
        $countBefore = ($env:Path -split [System.IO.Path]::PathSeparator |
            Where-Object { $_ -eq $localBin }).Count
        Update-SessionPath
        $countAfter = ($env:Path -split [System.IO.Path]::PathSeparator |
            Where-Object { $_ -eq $localBin }).Count
        $notDuped = $countAfter -eq $countBefore
        Assert-Returns -Label 'USP: does not duplicate ~/.local/bin' -Actual $notDuped -Expected $true
    } finally {
        $env:Path = $originalPath
    }

    # Case 3: ~/.local/bin does not exist — PATH unchanged
    $originalPath = $env:Path
    try {
        Remove-Item $localBin -Recurse -Force -ErrorAction SilentlyContinue
        $env:Path = ($env:Path -split [System.IO.Path]::PathSeparator |
            Where-Object { $_ -ne $localBin }) -join [System.IO.Path]::PathSeparator
        $pathBefore = $env:Path
        Update-SessionPath
        $unchanged = $env:Path -eq $pathBefore
        Assert-Returns -Label 'USP: PATH unchanged when ~/.local/bin missing' -Actual $unchanged -Expected $true
    } finally {
        $env:Path = $originalPath
    }
}

# ═══════════════════════════════════════════════════════════════════
# TESTS: Resolve-CliPath
# ═══════════════════════════════════════════════════════════════════
Write-Host "━━━ Resolve-CliPath ━━━" -ForegroundColor Cyan

# Test that Resolve-CliPath returns $null when browser4-cli is NOT on PATH.
# We do this by temporarily stripping PATH entries that contain browser4-cli.
$originalPath = $env:Path
try {
    # Remove any path entries that contain browser4-cli
    $strippedEntries = ($env:Path -split [System.IO.Path]::PathSeparator) |
        Where-Object {
            $entry = $_
            if (-not $entry) { return $false }
            $cliCandidate = Join-Path $entry 'browser4-cli'
            $cliCandidateExe = Join-Path $entry 'browser4-cli.exe'
            $cliCandidateCmd = Join-Path $entry 'browser4-cli.cmd'
            -not ((Test-Path $cliCandidate) -or (Test-Path $cliCandidateExe) -or (Test-Path $cliCandidateCmd))
        }
    $env:Path = ($strippedEntries -join [System.IO.Path]::PathSeparator)
    $result = Resolve-CliPath
    Assert-Returns -Label 'RCP: returns null when CLI not on PATH' -Actual $result -Expected $null
} finally {
    $env:Path = $originalPath
}

# Also smoke-test: if CLI IS available, it returns a non-null path.
$env:Path = $originalPath
$cliAvailable = $null -ne (Get-Command 'browser4-cli' -CommandType Application -ErrorAction SilentlyContinue)
if ($cliAvailable) {
    $result = Resolve-CliPath
    $found = $null -ne $result
    Assert-Returns -Label 'RCP: returns non-null when CLI is on PATH' -Actual $found -Expected $true
} else {
    Write-Host "    ℹ️  browser4-cli not on PATH — skipping positive case for Resolve-CliPath" -ForegroundColor DarkGray
}

# ═══════════════════════════════════════════════════════════════════
# TESTS: Invoke-CliCommand (via fake CLI script)
# ═══════════════════════════════════════════════════════════════════
# NOTE: Get-Command on Linux only scans PATH at pwsh startup.  Setting
# $env:Path at runtime won't make newly-added executables visible.
# We work around this by writing the test body to a temp script and
# re-launching pwsh with the fake CLI directory already on PATH.
Write-Host "━━━ Invoke-CliCommand: re-launching with fake CLI on PATH ━━━" -ForegroundColor Cyan

# Ensure PATH is populated before we check anything
if (-not $env:Path) {
    if ($script:OSWin) {
        $env:Path = "$env:SystemRoot\System32;$env:SystemRoot;$env:SystemRoot\System32\Wbem"
    } else {
        $env:Path = '/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin'
    }
}

# Decide whether we can test Invoke-CliCommand inline or need a subprocess.
$canTestIccInline = $false
if ($script:OSWin) {
    # On Windows Get-Command re-scans PATH; create .cmd and test inline.
    $FakeCliDir = Join-Path ([System.IO.Path]::GetTempPath()) "b4-fake-cli-$([System.IO.Path]::GetRandomFileName())"
    $null = New-Item -Path $FakeCliDir -ItemType Directory -Force
    $fakeCmd = Join-Path $FakeCliDir 'browser4-cli.cmd'
    @'
@echo off
set MODE=%1
if "%MODE%"=="normal" (echo hello stdout&& echo hello stderr >&2&& exit /b 0)
if "%MODE%"=="empty" (exit /b 0)
if "%MODE%"=="stderr-only" (echo error message >&2&& exit /b 1)
if "%MODE%"=="slow" (ping -n 30 127.0.0.1 > nul&& exit /b 0)
if "%MODE%"=="exit-42" (echo some output&& exit /b 42)
exit /b 0
'@ | Set-Content -Path $fakeCmd
    $env:Path = "$FakeCliDir;$env:Path"
    $canTestIccInline = $true
} else {
    # On Linux / macOS, check whether a fake browser4-cli is already on PATH
    # (e.g. the test runner set it up before invoking pwsh).
    $existing = Get-Command 'browser4-cli' -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($existing) {
        Write-Host "    browser4-cli found on PATH: $($existing.Source)" -ForegroundColor DarkGray
        $canTestIccInline = $true
        $FakeCliDir = $null
    }
}

if ($canTestIccInline) {
    # ── Run tests inline (PATH already set correctly) ──
    try {
        Write-Host "━━━ Invoke-CliCommand: normal execution ━━━" -ForegroundColor Cyan

        $result = Invoke-CliCommand -Arguments @('normal')
        Assert-Returns -Label 'ICC normal: ExitCode=0' -Actual $result.ExitCode -Expected 0
        Assert-Returns -Label 'ICC normal: Stdout contains hello' -Actual ($result.Stdout -match 'hello stdout') -Expected $true
        Assert-Returns -Label 'ICC normal: Stderr contains hello' -Actual ($result.Stderr -match 'hello stderr') -Expected $true
        Assert-Returns -Label 'ICC normal: Elapsed is a TimeSpan' -Actual ($result.Elapsed -is [TimeSpan]) -Expected $true

        Write-Host "━━━ Invoke-CliCommand: empty output ━━━" -ForegroundColor Cyan
        $result = Invoke-CliCommand -Arguments @('empty')
        Assert-Returns -Label 'ICC empty: ExitCode=0' -Actual $result.ExitCode -Expected 0
        Assert-Returns -Label 'ICC empty: Output is empty' -Actual $result.Output -Expected ''

        Write-Host "━━━ Invoke-CliCommand: stderr only ━━━" -ForegroundColor Cyan
        $result = Invoke-CliCommand -Arguments @('stderr-only') -IgnoreExitCode
        Assert-Returns -Label 'ICC stderr-only: ExitCode=1' -Actual $result.ExitCode -Expected 1
        Assert-Returns -Label 'ICC stderr-only: Output has error' -Actual ($result.Output -match 'error message') -Expected $true

        Write-Host "━━━ Invoke-CliCommand: non-zero exit ━━━" -ForegroundColor Cyan
        $result = Invoke-CliCommand -Arguments @('exit-42') -IgnoreExitCode
        Assert-Returns -Label 'ICC exit-42: ExitCode=42' -Actual $result.ExitCode -Expected 42

        Write-Host "━━━ Invoke-CliCommand: timeout ━━━" -ForegroundColor Cyan
        $result = Invoke-CliCommand -Arguments @('slow') -TimeoutSeconds 2
        Assert-Returns -Label 'ICC timeout: ExitCode=-1' -Actual $result.ExitCode -Expected -1

        Write-Host "━━━ Invoke-CliCommand: no arguments ━━━" -ForegroundColor Cyan
        $result = Invoke-CliCommand -Arguments @()
        Assert-Returns -Label 'ICC no-args: ExitCode=0' -Actual $result.ExitCode -Expected 0
        Assert-Returns -Label 'ICC no-args: Result is PSCustomObject' -Actual ($result -is [PSCustomObject]) -Expected $true

    } finally {
        if ($FakeCliDir) {
            Remove-Item $FakeCliDir -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
} else {
    Write-Host "    ℹ️  Skipping Invoke-CliCommand tests (fake CLI not on PATH at startup)." -ForegroundColor DarkGray
    Write-Host "    Run with: FAKE_DIR=`$(mktemp -d) && `<fake-cli> && PATH=`"`$FAKE_DIR:`$PATH`" pwsh ..." -ForegroundColor DarkGray
}

# ═══════════════════════════════════════════════════════════════════
# TESTS: Wait-ServerHealthy (via HttpListener)
# ═══════════════════════════════════════════════════════════════════
Write-Host "━━━ Wait-ServerHealthy ━━━" -ForegroundColor Cyan

# Helper: start a listener on $Port that handles ONE request with the
# given handler scriptblock, then stops.  Uses a PowerShell runspace
# so the main thread can make HTTP requests without blocking.
function Start-OneShotListener {
    param([int]$Port, [scriptblock]$Handler)
    $listener = New-Object System.Net.HttpListener
    try {
        $listener.Prefixes.Add("http://+:$Port/")
        $listener.Start()
    } catch {
        $listener = New-Object System.Net.HttpListener
        $listener.Prefixes.Add("http://localhost:$Port/")
        $listener.Start()
    }

    # Single-request handler in a background runspace
    $ps = [PowerShell]::Create()
    $null = $ps.AddScript({
        param($L, $H)
        $ctx = $L.GetContext()
        & $H $ctx
    }).AddParameter('L', $listener).AddParameter('H', $Handler)

    $rs = [RunspaceFactory]::CreateRunspace()
    $rs.Open()
    $ps.Runspace = $rs
    $async = $ps.BeginInvoke()

    return @{ L = $listener; RS = $rs; PS = $ps; Async = $async }
}

function Stop-OneShotListener {
    param($S)
    try { $S.PS.EndInvoke($S.Async) | Out-Null } catch {}
    try { $S.PS.Dispose() } catch {}
    try { $S.RS.Dispose() } catch {}
    try { $S.L.Stop() } catch {}
    try { $S.L.Close() } catch {}
}

# ── Case 1: Server returns UP immediately ──
Write-Host "━━━ WSH: immediate UP ━━━" -ForegroundColor Cyan
$wshPort = 19800 + (Get-Random -Minimum 0 -Maximum 500)
$wshUrl  = "http://localhost:$wshPort"

$callCount = 0
$srv = Start-OneShotListener -Port $wshPort -Handler {
    param($ctx)
    $script:callCount++
    $json = '{"status":"UP"}'
    $buf = [Text.Encoding]::UTF8.GetBytes($json)
    $ctx.Response.ContentType = 'application/json'
    $ctx.Response.OutputStream.Write($buf, 0, $buf.Length)
    $ctx.Response.Close()
}
Start-Sleep -Milliseconds 200

try {
    $health = Wait-ServerHealthy -BaseUrl $wshUrl -TimeoutSeconds 4
    Assert-Returns -Label 'WSH immediate: Healthy=true' -Actual $health.Healthy -Expected $true
    Assert-Returns -Label 'WSH immediate: Content present' -Actual ($health.Content.Length -gt 0) -Expected $true
    Assert-Returns -Label 'WSH immediate: Elapsed is TimeSpan' -Actual ($health.Elapsed -is [TimeSpan]) -Expected $true
} finally {
    Stop-OneShotListener $srv
}

# ── Case 2: Server returns DOWN then UP (multi-request loop) ──
Write-Host "━━━ WSH: delayed UP ━━━" -ForegroundColor Cyan
$wshPort2 = 19800 + (Get-Random -Minimum 0 -Maximum 500)
$wshUrl2  = "http://localhost:$wshPort2"

# Multi-request listener: returns DOWN for the first 2 requests, then UP.
# Uses a temp file as a poll counter since runspaces don't share variables.
$pollCounterFile = Join-Path ([System.IO.Path]::GetTempPath()) "b4-wsh-poll-$([System.IO.Path]::GetRandomFileName())"
Set-Content -Path $pollCounterFile -Value '0'

$ps2 = [PowerShell]::Create()
$listener2 = New-Object System.Net.HttpListener
try { $listener2.Prefixes.Add("http://+:$wshPort2/"); $listener2.Start() }
catch { $listener2 = New-Object System.Net.HttpListener; $listener2.Prefixes.Add("http://localhost:$wshPort2/"); $listener2.Start() }

$null = $ps2.AddScript({
    param($L, $CounterFile)
    while ($L.IsListening) {
        try {
            $ctx = $L.GetContext()
            $count = [int](Get-Content $CounterFile -Raw) + 1
            Set-Content -Path $CounterFile -Value $count
            if ($count -le 2) {
                $json = '{"status":"DOWN"}'
            } else {
                $json = '{"status":"UP"}'
            }
            $buf = [Text.Encoding]::UTF8.GetBytes($json)
            $ctx.Response.ContentType = 'application/json'
            $ctx.Response.OutputStream.Write($buf, 0, $buf.Length)
            $ctx.Response.Close()
            if ($count -gt 2) { break }
        } catch { break }
    }
}).AddParameter('L', $listener2).AddParameter('CounterFile', $pollCounterFile)
$rs2 = [RunspaceFactory]::CreateRunspace(); $rs2.Open()
$ps2.Runspace = $rs2
$async2 = $ps2.BeginInvoke()
Start-Sleep -Milliseconds 200

try {
    $health = Wait-ServerHealthy -BaseUrl $wshUrl2 -TimeoutSeconds 8
    $finalPollCount = [int](Get-Content $pollCounterFile -Raw -ErrorAction SilentlyContinue)
    Assert-Returns -Label 'WSH delayed: Healthy=true' -Actual $health.Healthy -Expected $true
    Assert-Returns -Label 'WSH delayed: polled multiple times' -Actual ($finalPollCount -ge 3) -Expected $true
} finally {
    try { $ps2.EndInvoke($async2) | Out-Null } catch {}
    try { $ps2.Dispose(); $rs2.Dispose(); $listener2.Stop(); $listener2.Close() } catch {}
    Remove-Item $pollCounterFile -Force -ErrorAction SilentlyContinue
}

# ── Case 3: Server never becomes UP (timeout) ──
Write-Host "━━━ WSH: timeout ━━━" -ForegroundColor Cyan
$wshPort3 = 19800 + (Get-Random -Minimum 0 -Maximum 500)
$wshUrl3  = "http://localhost:$wshPort3"

$srv3 = Start-OneShotListener -Port $wshPort3 -Handler {
    param($ctx)
    $json = '{"status":"DOWN"}'
    $buf = [Text.Encoding]::UTF8.GetBytes($json)
    $ctx.Response.ContentType = 'application/json'
    $ctx.Response.OutputStream.Write($buf, 0, $buf.Length)
    $ctx.Response.Close()
}
Start-Sleep -Milliseconds 200

try {
    $health = Wait-ServerHealthy -BaseUrl $wshUrl3 -TimeoutSeconds 3
    Assert-Returns -Label 'WSH timeout: Healthy=false' -Actual $health.Healthy -Expected $false
    Assert-Returns -Label 'WSH timeout: Content is empty' -Actual $health.Content -Expected ''
} finally {
    Stop-OneShotListener $srv3
}

# ── Case 4: Server returns non-JSON (treated as not ready) ──
Write-Host "━━━ WSH: non-JSON response ━━━" -ForegroundColor Cyan
$wshPort4 = 19800 + (Get-Random -Minimum 0 -Maximum 500)
$wshUrl4  = "http://localhost:$wshPort4"

$srv4 = Start-OneShotListener -Port $wshPort4 -Handler {
    param($ctx)
    $body = '<html>Gateway Timeout</html>'
    $buf = [Text.Encoding]::UTF8.GetBytes($body)
    $ctx.Response.ContentType = 'text/html'
    $ctx.Response.StatusCode = 504
    $ctx.Response.OutputStream.Write($buf, 0, $buf.Length)
    $ctx.Response.Close()
}
Start-Sleep -Milliseconds 200

try {
    $health = Wait-ServerHealthy -BaseUrl $wshUrl4 -TimeoutSeconds 3
    Assert-Returns -Label 'WSH non-JSON: Healthy=false' -Actual $health.Healthy -Expected $false
} finally {
    Stop-OneShotListener $srv4
}

# ── Case 5: Connection refused (no server listening) ──
Write-Host "━━━ WSH: connection refused ━━━" -ForegroundColor Cyan
$deadPort = 19800 + (Get-Random -Minimum 500 -Maximum 999)
$deadUrl = "http://localhost:$deadPort"
$health = Wait-ServerHealthy -BaseUrl $deadUrl -TimeoutSeconds 2
Assert-Returns -Label 'WSH refused: Healthy=false' -Actual $health.Healthy -Expected $false
Assert-Returns -Label 'WSH refused: Content is empty' -Actual $health.Content -Expected ''

# ═══════════════════════════════════════════════════════════════════
# Summary
# ═══════════════════════════════════════════════════════════════════
Write-Host ''
$exitCode = Finish-TestSession
exit $exitCode
