#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# - Use $IsWindows / $IsLinux / $IsMacOS for platform detection.
# - Avoid Windows-only cmdlets; keep to core PowerShell.
# ═══════════════════════════════════════════════════════════════════

<#
.SYNOPSIS
    Contract checks for release.yml's single macOS runner job.

.DESCRIPTION
    GitHub-hosted Apple Silicon runners are scarce. release.yml used to split
    macOS work across three sequential jobs (CLI binaries in
    build-cli-binaries, the darwin-arm64 runtime bundle in
    build-runtime-bundles and the desktop smoke test in
    smoke-test-runtime-bundle), so a capacity crunch could cancel the release
    after any of three separate runner acquisitions. v4.17.9 and v4.17.10 both
    lost the CLI and runtime-bundle macOS jobs that way ("The job was not
    acquired by Runner of type hosted even after multiple attempts").

    All macOS work now lives in build-macos. These checks keep it there and
    pin the artifact/release wiring so a later workflow edit cannot silently
    reintroduce extra macOS jobs.

    Run standalone:
        pwsh bin/tests/release-workflow.tests.ps1

    Run via runner:
        pwsh bin/test.ps1 ps
#>

[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent (Split-Path -Parent $ScriptDir)
$WorkflowPath = Join-Path $RepoRoot '.github' 'workflows' 'release.yml'

$script:Failures = 0

function Write-Check([string]$Name, [bool]$Ok, [string]$Detail = '') {
    if ($Ok) {
        Write-Host "  [PASS] $Name" -ForegroundColor Green
    } else {
        Write-Host "  [FAIL] $Name" -ForegroundColor Red
        if ($Detail) { Write-Host "         $Detail" -ForegroundColor DarkGray }
        $script:Failures++
    }
}

if (-not (Test-Path -LiteralPath $WorkflowPath)) {
    Write-Host "FATAL: release.yml not found at $WorkflowPath" -ForegroundColor Red
    exit 1
}

$workflow = Get-Content -LiteralPath $WorkflowPath -Raw

Write-Host '━━━ release.yml: single macOS runner job ━━━' -ForegroundColor Cyan

$runnerMacosMatches = [regex]::Matches($workflow, '(?m)^\s*runs-on:\s*.*macos', 'IgnoreCase')
Write-Check -Name 'exactly one job targets a macOS runner' `
    -Ok ($runnerMacosMatches.Count -eq 1) `
    -Detail "found $($runnerMacosMatches.Count) 'runs-on' lines mentioning macOS"

$matrixMacosMatches = [regex]::Matches($workflow, '(?m)^\s+os:\s*macos-', 'IgnoreCase')
Write-Check -Name 'no matrix entry targets a macOS runner' `
    -Ok ($matrixMacosMatches.Count -eq 0) `
    -Detail "found $($matrixMacosMatches.Count) matrix 'os: macos-*' entries"

Write-Check -Name 'the single macOS job is build-macos' `
    -Ok ($workflow -match '(?ms)^\s{2}build-macos:\s*$.*?runs-on:\s*macos-latest') `
    -Detail 'all macOS steps must stay inside the build-macos job'

Write-Check -Name 'build-macos builds both macOS CLI binaries and the darwin-arm64 bundle' `
    -Ok ($workflow -match 'x86_64-apple-darwin' -and
         $workflow -match 'aarch64-apple-darwin' -and
         $workflow -match 'browser4-bundle-runtime-darwin-arm64\.tar\.gz' -and
         $workflow -match 'build-runtime-bundle\.ps1') `
    -Detail 'build-macos must build the CLI targets and the runtime bundle'

Write-Check -Name 'build-macos runs the smoke test itself' `
    -Ok ($workflow -match 'smoke-test-runtime-bundle\.sh') `
    -Detail 'the macOS smoke test belongs in build-macos, not another macOS job'

Write-Check -Name 'build-macos uploads all three macOS release artifacts' `
    -Ok (($workflow -match 'name:\s*browser4-cli-darwin-x64') -and
         ($workflow -match 'name:\s*browser4-cli-darwin-arm64') -and
         ($workflow -match 'name:\s*browser4-bundle-runtime-darwin-arm64')) `
    -Detail 'artifact names must match publish-github-release verification'

Write-Check -Name 'publish-cli-npm waits for build-macos' `
    -Ok ($workflow -match '(?m)^\s*needs:\s*\[prepare,\s*build-core-and-docker,\s*build-cli-binaries,\s*build-macos\]') `
    -Detail 'npm publish consumes the macOS CLI binaries from build-macos'

Write-Check -Name 'publish-github-release waits for build-macos and requires success' `
    -Ok ($workflow -match '(?m)^\s*-\s*build-macos\s*$' -and
         $workflow -match "needs\.build-macos\.result == 'success'") `
    -Detail 'the release must not publish without the macOS artifacts'

Write-Check -Name 'cleanup-on-failure waits for build-macos' `
    -Ok ($workflow -match '(?ms)^\s{2}cleanup-on-failure:.*?needs:.*?-\s*build-macos\s') `
    -Detail 'the failure report should include the macOS job result'

Write-Host ''
if ($script:Failures -gt 0) {
    Write-Host "FAILED: $($script:Failures) check(s)" -ForegroundColor Red
    exit 1
}

Write-Host 'All release.yml macOS checks passed.' -ForegroundColor Green
exit 0
