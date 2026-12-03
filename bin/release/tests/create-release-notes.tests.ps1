#!/usr/bin/env pwsh

# ===================================================================
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# - Use $IsWindows / $IsLinux / $IsMacOS for platform detection.
# - Windows-only env vars ($env:TEMP) need a $env:TMPDIR fallback.
# ===================================================================
<#
.SYNOPSIS
    Checks the GitHub release-notes template against the CLI command registry.

.DESCRIPTION
    .github/actions/create-release-notes/action.yml ships the Quick Start shell block
    that every GitHub release publishes. It is hand-written text, so it drifted from
    the CLI twice, and both drifts shipped:

      - `browser4-cli type e15 "Hello World"` and `browser4-cli press e15 Enter` had the
        positional order backwards. The registry is `type <text> [ref]` and
        `press <key> [ref]`, so those two lines typed the literal ref and pressed a key
        named "e15";
      - `browser4-cli batch "open <url>" "snapshot"` put `open` inside a batch, which the
        CLI refuses ("Command 'open' is not supported in batch mode"), and the `batch`
        command itself is deprecated now (it is no longer advertised anywhere).

    The tests below fail on both classes of drift:
      - an example may only name a command the registry defines;
      - the deprecated `batch` command may not appear at all;
      - the order-sensitive examples must follow the registry's argument order, which
        is read from cli/browser4-cli/src/commands.rs rather than hard-coded here.

    Run standalone:
        pwsh bin/release/tests/create-release-notes.tests.ps1

    Run via runner:
        pwsh bin/test.ps1 ps
#>

[CmdletBinding()]
param()

$ErrorActionPreference = 'Continue'

# -------------------------------------------------------------------
# Resolve paths
# -------------------------------------------------------------------
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent (Split-Path -Parent (Split-Path -Parent $ScriptDir))
$ActionPath = Join-Path $RepoRoot '.github/actions/create-release-notes/action.yml'
$CommandsPath = Join-Path $RepoRoot 'cli/browser4-cli/src/commands.rs'
$TestUtilsModule = Join-Path $RepoRoot 'browser4-tests/tests-production/test-utils.psm1'

# -------------------------------------------------------------------
# Load shared test utilities
# -------------------------------------------------------------------
if (Test-Path $TestUtilsModule) {
    Import-Module $TestUtilsModule -Force
    # This test only reads two source files: it needs no CLI and no backend, so it must not
    # take the shared port-18182 cleanup with it (that would kill a server someone is using).
    Start-TestSession -Name 'create-release-notes' -SkipPortCleanup | Out-Null
    Write-TestHeader -Name 'create-release-notes'
}

# -------------------------------------------------------------------
# Assertion helper (same shape as the sibling release tests)
# -------------------------------------------------------------------
$script:ContentFailures = 0

function Assert-True {
    param(
        [string]$Label,
        [bool]$Condition,
        [string]$Detail = ''
    )
    $exitCode = if ($Condition) { 0 } else { 1 }
    if ($Condition) {
        Write-Host "    PASS  $Label" -ForegroundColor Green
    } else {
        $suffix = if ($Detail) { " - $Detail" } else { '' }
        Write-Host "    FAIL  $Label$suffix" -ForegroundColor Red
        $script:ContentFailures++
    }
    if (Get-Command Register-CliResult -ErrorAction SilentlyContinue) {
        Register-CliResult -Label $Label -ExitCode $exitCode -Elapsed ([TimeSpan]::Zero)
    }
}

# -------------------------------------------------------------------
# The CLI command registry, parsed from the CommandDef literals
# -------------------------------------------------------------------
function Get-CliRegistry {
    param([string]$Path)

    $source = Get-Content -LiteralPath $Path -Raw
    $start = $source.IndexOf('pub fn all_commands()')
    if ($start -lt 0) { throw "all_commands() not found in $Path" }
    $end = $source.IndexOf('pub fn commands_map()', $start)
    if ($end -le $start) { throw "commands_map() not found after all_commands() in $Path" }
    $body = $source.Substring($start, $end - $start)

    # Every CommandDef literal starts with `CommandDef {`; the first `name: "..."` in a
    # chunk is the command name (ArgDef/OptionDef literals follow it).
    $registry = @{}
    foreach ($chunk in ($body -split 'CommandDef \{')) {
        if ($chunk -match '(?m)^\s*name:\s*"([a-z0-9_]+)"') {
            $name = $Matches[1]
            $args = @()
            if ($chunk -match '(?s)args:\s*&\[(.*?)\]') {
                foreach ($argMatch in [regex]::Matches($Matches[1], 'ArgDef\s*\{\s*name:\s*"([a-z0-9_]+)"')) {
                    $args += $argMatch.Groups[1].Value
                }
            }
            $registry[$name] = $args
        }
    }
    return $registry
}

# -------------------------------------------------------------------
# The Quick Start block of the release-notes template
# -------------------------------------------------------------------
if (-not (Test-Path -LiteralPath $ActionPath)) {
    Assert-True -Label 'the release-notes action exists' -Condition $false -Detail $ActionPath
    exit 1
}
if (-not (Test-Path -LiteralPath $CommandsPath)) {
    Assert-True -Label 'the CLI command registry exists' -Condition $false -Detail $CommandsPath
    exit 1
}

$actionText = Get-Content -LiteralPath $ActionPath -Raw
$registry = Get-CliRegistry -Path $CommandsPath

$quickStartStart = $actionText.IndexOf('Quick Start')
$quickStartEnd = $actionText.IndexOf('Full Changelog')
$quickStart = if ($quickStartStart -ge 0 -and $quickStartEnd -gt $quickStartStart) {
    $actionText.Substring($quickStartStart, $quickStartEnd - $quickStartStart)
} else { '' }

Assert-True -Label 'the template still has a Quick Start block' `
    -Condition ($quickStart.Length -gt 200) `
    -Detail "quick start length=$($quickStart.Length)"
Assert-True -Label 'the registry parsed the CLI commands' `
    -Condition ($registry.Count -gt 50) `
    -Detail "commands parsed=$($registry.Count)"
Assert-True -Label 'the registry knows the examples order-sensitive commands' `
    -Condition ($registry.ContainsKey('type') -and $registry.ContainsKey('press') -and $registry.ContainsKey('open')) `
    -Detail "type=$($registry.ContainsKey('type')) press=$($registry.ContainsKey('press')) open=$($registry.ContainsKey('open'))"

# -------------------------------------------------------------------
# 1. No example may name a command the registry does not define
# -------------------------------------------------------------------
$exampleLines = [regex]::Matches($quickStart, '(?m)^\s*browser4-cli\s+([^\r\n]+)$') |
    ForEach-Object { $_.Groups[1].Value.Trim() } |
    Where-Object { $_ -notmatch '^<' }

Assert-True -Label 'the Quick Start shows at least one browser4-cli example' `
    -Condition ($exampleLines.Count -ge 5) `
    -Detail "examples=$($exampleLines.Count)"

$unknownExamples = @()
foreach ($line in $exampleLines) {
    $first = ($line -split '\s+')[0]
    if (-not $registry.ContainsKey($first)) { $unknownExamples += "$first  ($line)" }
}
Assert-True -Label 'every Quick Start example names a registered command' `
    -Condition ($unknownExamples.Count -eq 0) `
    -Detail ("unknown: " + ($unknownExamples -join '; '))

# -------------------------------------------------------------------
# 2. The deprecated batch command is not advertised
# -------------------------------------------------------------------
Assert-True -Label 'the template never advertises the deprecated batch command' `
    -Condition (-not ($actionText -match 'browser4-cli\s+batch')) `
    -Detail 'the batch command is deprecated: write a script instead (see --help)'
Assert-True -Label 'the template does not put open into a batch step' `
    -Condition (-not ($actionText -match 'batch[^\r\n]*\"open')) `
    -Detail 'open is refused in batch mode ("not supported in batch mode")'

# -------------------------------------------------------------------
# 3. Positional examples follow the registry's argument order
# -------------------------------------------------------------------
function Get-ExampleArgumentLine {
    param([string]$QuickStart, [string]$Command)
    $match = [regex]::Match($QuickStart, "(?m)^\s*browser4-cli\s+$([regex]::Escape($Command))\s+([^\r\n]+)$")
    if (-not $match.Success) { return '' }
    return $match.Groups[1].Value.Trim()
}

$typeArgsExpected = 'text,ref'
$typeArgsActual = ($registry['type'] -join ',')
Assert-True -Label 'the registry declares type args as text,ref' `
    -Condition ($typeArgsActual -eq $typeArgsExpected) `
    -Detail "registry type args=$typeArgsActual"
$typeLine = Get-ExampleArgumentLine -QuickStart $quickStart -Command 'type'
Assert-True -Label 'the type example puts the text before the ref' `
    -Condition ($typeLine -match '^"[^"]*"\s+\S+$') `
    -Detail "example=type $typeLine"
Assert-True -Label 'the type example does not pass the ref as the text' `
    -Condition ($typeLine -notmatch '^e\d+\b') `
    -Detail "example=type $typeLine"

$pressArgsActual = ($registry['press'] -join ',')
Assert-True -Label 'the registry declares press args as key,ref' `
    -Condition ($pressArgsActual -eq 'key,ref') `
    -Detail "registry press args=$pressArgsActual"
$pressLine = Get-ExampleArgumentLine -QuickStart $quickStart -Command 'press'
Assert-True -Label 'the press example puts the key before the ref' `
    -Condition ($pressLine -match '^[A-Za-z0-9]+\s+\S+$') `
    -Detail "example=press $pressLine"
Assert-True -Label 'the press example does not press an element ref as a key' `
    -Condition ($pressLine -notmatch '^e\d+\b') `
    -Detail "example=press $pressLine"

# -------------------------------------------------------------------
# Summary
# -------------------------------------------------------------------
if (Get-Command Finish-TestSession -ErrorAction SilentlyContinue) {
    $sessionExit = Finish-TestSession
    if ($script:ContentFailures -gt 0 -or $sessionExit -ne 0) { exit 1 }
    exit 0
}

if ($script:ContentFailures -gt 0) { exit 1 }
exit 0
