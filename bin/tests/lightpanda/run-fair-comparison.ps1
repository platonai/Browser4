#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# - Use $IsWindows / $IsLinux / $IsMacOS for platform detection.
# ═══════════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Compatibility wrapper: lightpanda vs Chrome fair timing comparison.

.DESCRIPTION
    The fair-timing harness is now N-arm and lives in
    bin/tests/moli/run-fair-comparison.ps1, with engine descriptors in
    bin/tests/moli/engines.psd1. This wrapper keeps the lightpanda entry point
    (and the commands recorded in bin/tests/lightpanda/README.md) working:

      pwsh bin/tests/lightpanda/run-fair-comparison.ps1 -Rounds 5 -Warmup 1

    is the same as

      pwsh bin/tests/moli/run-fair-comparison.ps1 -Arms chrome,lightpanda -Rounds 5 -Warmup 1

    The WSL relay (MockSite 18080 + fixture 18081) and the fixture-host pinning
    live in the shared harness and are triggered by WslFixture = $true in the
    lightpanda descriptor, so they apply to every arm of the run. Lightpanda has
    no Windows host process, so its RSS series is reported as unsupported instead
    of an empty one.

.PARAMETER Baseline
    Control arm. Default: chrome.

.PARAMETER Candidate
    Arm under test. Default: lightpanda.

.PARAMETER ModuleOnly
    Skip the per-round reactor rebuild (-am); install the dependency chain once first.
#>
[CmdletBinding()]
param(
    [string] $Baseline = 'chrome',
    [string] $Candidate = 'lightpanda',
    [int] $Rounds = 5,
    [int] $Warmup = 1,
    [string] $Stage = 'fair',
    [string] $Out = '',
    [int] $MockPort = 18080,
    [int] $FixturePort = 18081,
    [int] $CriticalMemoryThresholdMiB = 600,
    [string] $ExcludedGroups = 'ManualOnly,RequiresAI',
    [string[]] $ExtraMavenArgs = @(),
    [switch] $KeepBackend,
    [switch] $KeepStaleChrome,
    [switch] $ModuleOnly,
    [switch] $DryRun
)

$ErrorActionPreference = 'Stop'

$harness = Join-Path (Split-Path -Parent $PSScriptRoot) 'moli/run-fair-comparison.ps1'
if (-not (Test-Path $harness)) {
    throw "Shared fair-comparison harness not found: $harness"
}

& $harness `
    -Baseline $Baseline `
    -Arms @($Baseline, $Candidate) `
    -Rounds $Rounds `
    -Warmup $Warmup `
    -Stage $Stage `
    -Out $Out `
    -MockPort $MockPort `
    -FixturePort $FixturePort `
    -CriticalMemoryThresholdMiB $CriticalMemoryThresholdMiB `
    -ExcludedGroups $ExcludedGroups `
    -ExtraMavenArgs $ExtraMavenArgs `
    -KeepBackend:$KeepBackend `
    -KeepStaleChrome:$KeepStaleChrome `
    -ModuleOnly:$ModuleOnly `
    -DryRun:$DryRun

exit $LASTEXITCODE
