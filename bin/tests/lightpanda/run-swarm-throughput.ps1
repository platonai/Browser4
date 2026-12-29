#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: Linux / macOS / Windows.
# ═══════════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Compatibility wrapper: lightpanda vs Chrome swarm throughput comparison.

.DESCRIPTION
    The throughput harness is now N-arm and lives in
    bin/tests/moli/run-swarm-throughput.ps1, with engine descriptors in
    bin/tests/moli/engines.psd1. This wrapper keeps the lightpanda entry point
    (and the commands recorded in bin/tests/lightpanda/README.md) working:

      pwsh bin/tests/lightpanda/run-swarm-throughput.ps1 -Arm both -Site mock -Pages 160 -Waves 1

    is the same as

      pwsh bin/tests/moli/run-swarm-throughput.ps1 -Arms chrome,lightpanda -Site mock -Pages 160 -Waves 1

    `-Arm` keeps its historical three values (chrome / lightpanda / both). The
    per-arm server properties come from the lightpanda descriptor, so the WSL relay
    and fixture pinning apply as before. The chrome `cdp-tabs` and moli
    `parallel-tabs` / `processes` diagnostic topologies stay in the shared script;
    lightpanda only ever runs the product swarm path (it has no /devtools/page
    target discovery).

.PARAMETER Arm
    chrome, lightpanda, or both. Default: both.

.PARAMETER ArmOrder
    Which arm runs first: 'chrome-first' or 'lightpanda-first'. Default: chrome-first.
#>
[CmdletBinding()]
param(
    [ValidateSet('chrome', 'lightpanda', 'both')] [string] $Arm = 'both',
    [ValidateSet('mock', 'amazon', 'custom')] [string] $Site = 'mock',
    [int] $Pages = 160,
    [int] $Concurrency = 32,
    [int] $Waves = 5,
    [int] $ChromeContexts = 4,
    [int] $ChromeTabs = 8,
    [int] $ChromeWarmupPages = -1,
    [string] $ArmOrder = 'chrome-first',
    [string] $ServerOpts = '',
    [switch] $AllowMissing,
    [double] $MinInFlightRatio = 0.8,
    [string] $ChromePath = '',
    [ValidateSet('swarm', 'cdp-tabs')] [string] $ChromeTopology = 'swarm',
    [switch] $StrictShape,
    [string] $Seeds = '',
    [string] $MockBase = 'http://localhost:18080',
    [string] $Out = '',
    [string] $DataDir = '',
    [string] $CliPath = '',
    [string] $Server = '',
    [int] $WaitTimeoutSeconds = 1800,
    [int] $PageTimeoutSeconds = 120,
    [string] $LoadOptions = '-scrollCount 1 -waitAfterLoad 2s',
    [switch] $SkipWarmup,
    [switch] $KeepStaleBrowsers,
    [switch] $StrictArms,
    [switch] $DryRun
)

$ErrorActionPreference = 'Stop'

$harness = Join-Path (Split-Path -Parent $PSScriptRoot) 'moli/run-swarm-throughput.ps1'
if (-not (Test-Path $harness)) {
    throw "Shared throughput harness not found: $harness"
}

$arms = if ($Arm -eq 'both') { @('chrome', 'lightpanda') } else { @($Arm) }

# -ServerOpts is forwarded only when bound: the shared harness then computes the
# per-arm -D properties from the engine descriptors instead of a hardcoded default.
$forward = @{
    Arms               = $arms
    Site               = $Site
    Pages              = $Pages
    Concurrency        = $Concurrency
    Waves              = $Waves
    ChromeContexts     = $ChromeContexts
    ChromeTabs         = $ChromeTabs
    ChromeWarmupPages  = $ChromeWarmupPages
    ArmOrder           = $ArmOrder
    AllowMissing       = $AllowMissing
    MinInFlightRatio   = $MinInFlightRatio
    ChromePath         = $ChromePath
    ChromeTopology     = $ChromeTopology
    StrictShape        = $StrictShape
    Seeds              = $Seeds
    MockBase           = $MockBase
    Out                = $Out
    DataDir            = $DataDir
    CliPath            = $CliPath
    Server             = $Server
    WaitTimeoutSeconds = $WaitTimeoutSeconds
    PageTimeoutSeconds = $PageTimeoutSeconds
    LoadOptions        = $LoadOptions
    SkipWarmup         = $SkipWarmup
    KeepStaleBrowsers  = $KeepStaleBrowsers
    StrictArms         = $StrictArms
    DryRun             = $DryRun
}
if ($PSBoundParameters.ContainsKey('ServerOpts')) { $forward['ServerOpts'] = $ServerOpts }

& $harness @forward

exit $LASTEXITCODE
