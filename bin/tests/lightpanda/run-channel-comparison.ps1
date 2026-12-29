#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# - Use $IsWindows / $IsLinux / $IsMacOS for platform detection.
# ═══════════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Compatibility wrapper: lightpanda vs Chrome channel comparison.

.DESCRIPTION
    The comparison harness is now N-arm and lives in
    bin/tests/moli/run-channel-comparison.ps1, with engine descriptors in
    bin/tests/moli/engines.psd1. This wrapper keeps the lightpanda entry point
    (and the commands recorded in bin/tests/lightpanda/README.md) working:

      pwsh bin/tests/lightpanda/run-channel-comparison.ps1 -Stage smoke,core

    is the same as

      pwsh bin/tests/moli/run-channel-comparison.ps1 -Arms chrome,lightpanda -Stage smoke,core

    The WSL relay (MockSite 18080 + fixture 18081) and the fixture-host pinning
    now live in the shared harness and are triggered by WslFixture = $true in the
    lightpanda descriptor, so they apply to every arm of the run.

.PARAMETER RunId
    Stable name for this run, used as the output directory name when -Out is not
    given (historical spelling kept for the commands recorded in the README).
#>
[CmdletBinding()]
param(
    [string] $Baseline = 'chrome',
    [string] $Candidate = 'lightpanda',
    [Alias('Stages')]
    [string[]] $Stage = @('core'),
    [int] $Repeat = 1,
    [int] $MockPort = 18080,
    [int] $FixturePort = 18081,
    [int] $CriticalMemoryThresholdMiB = 600,
    [string] $Out = '',
    [string] $RunId = '',
    [string] $ExcludedGroups = 'ManualOnly,RequiresAI',
    [switch] $KeepStaleChrome,
    [switch] $StrictArms,
    [switch] $DryRun
)

$ErrorActionPreference = 'Stop'

$harness = Join-Path (Split-Path -Parent $PSScriptRoot) 'moli/run-channel-comparison.ps1'
if (-not (Test-Path $harness)) {
    throw "Shared comparison harness not found: $harness"
}

& $harness `
    -Baseline $Baseline `
    -Arms @($Baseline, $Candidate) `
    -Stage $Stage `
    -Repeat $Repeat `
    -MockPort $MockPort `
    -FixturePort $FixturePort `
    -CriticalMemoryThresholdMiB $CriticalMemoryThresholdMiB `
    -Out $Out `
    -RunId $RunId `
    -ExcludedGroups $ExcludedGroups `
    -KeepStaleChrome:$KeepStaleChrome `
    -StrictArms:$StrictArms `
    -DryRun:$DryRun

exit $LASTEXITCODE
