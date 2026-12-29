#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# - Use $IsWindows / $IsLinux / $IsMacOS for platform detection.
# ═══════════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Compatibility wrapper: summarize a comparison produced for lightpanda.

.DESCRIPTION
    The summarizer is now shared and N-arm aware; it lives in
    bin/tests/moli/summarize-channel-comparison.ps1. Older lightpanda run
    directories (baseline + candidate only) are still understood by it.

.PARAMETER Out
    Comparison directory produced by run-channel-comparison.ps1.

.PARAMETER Quiet
    Do not print the console summary.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string] $Out,
    [switch] $Quiet
)

$ErrorActionPreference = 'Stop'

$target = Join-Path (Split-Path -Parent $PSScriptRoot) 'moli/summarize-channel-comparison.ps1'
if (-not (Test-Path $target)) {
    throw "Shared summarizer not found: $target"
}

& $target -Out $Out -Quiet:$Quiet
exit $LASTEXITCODE
