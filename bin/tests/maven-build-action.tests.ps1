#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# ═══════════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Contract checks for the shared Maven build action's transient retry.

.DESCRIPTION
    A release once failed at the Maven Build step a few seconds in: the
    kotlin-maven-plugin compiler daemon can fail its handshake on a fresh
    runner ("Failed connecting to the daemon in 4 retries"), and the same
    tree then passes on a manual re-run.  bin/test.ps1 and
    build-runtime-bundle.ps1 already retry that failure once; the CI action
    did not, so a release needed a human re-run.

    These checks pin the action's side of that contract:
      * the build output is captured so the failure can be classified;
      * a known-transient failure is retried exactly once, with the Kotlin
        daemon disabled, and a timeout is never retried;
      * a real model/compile/test failure does not match the markers and is
        not retried;
      * the first real error is emitted as annotation so the release
        monitor's truncated task can still name the cause.

    Run standalone:
        pwsh bin/tests/maven-build-action.tests.ps1

    Run via runner:
        pwsh bin/test.ps1 ps
#>

[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent (Split-Path -Parent $ScriptDir)
$ActionPath = Join-Path $RepoRoot '.github' 'actions' 'maven-build' 'action.yml'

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

if (-not (Test-Path -LiteralPath $ActionPath)) {
    Write-Host "FATAL: Maven build action not found at $ActionPath" -ForegroundColor Red
    exit 1
}

$action = Get-Content -LiteralPath $ActionPath -Raw

Write-Host '━━━ maven-build action: transient retry contract ━━━' -ForegroundColor Cyan

Write-Check -Name 'build output is captured for failure classification' `
    -Ok ($action -match 'tee' -and $action -match '\$\{RUNNER_TEMP') `
    -Detail 'the action must stream and capture the Maven log'

Write-Check -Name 'the Kotlin daemon failure markers are recognised' `
    -Ok ($action -match 'connecting to the daemon' -and $action -match 'kotlin\.\{0,24\}daemon') `
    -Detail "expected the same pattern as bin/test.ps1's KotlinDaemonErrorPattern"

Write-Check -Name 'a daemon failure retries with the daemon disabled' `
    -Ok ($action -match 'retry_args="\$retry_args -Dkotlin\.compiler\.daemon=false"' -or
         $action -match '-Dkotlin\.compiler\.daemon=false') `
    -Detail 'the retry must run in-process so a broken daemon cannot fail it again'

Write-Check -Name 'the retry is bounded to one extra attempt' `
    -Ok ($action -notmatch 'for\s+\w+\s+in\s+1\s+2\s+3' -and
         ($action -match 'run_maven_attempt' -and
          ([regex]::Matches($action, 'run_maven_attempt\s+"')).Count -eq 2)) `
    -Detail 'exactly one initial attempt and at most one retry invocation'

Write-Check -Name 'a timeout is never retried' `
    -Ok ($action -match '\$exit_code" -ne 124') `
    -Detail 'timeout(1) exits 124 and must not be repeated'

Write-Check -Name 'a non-transient failure is not retried' `
    -Ok ($action -match 'grep -Eqi "\$transient_pattern"') `
    -Detail 'the retry must be gated by the captured log, not by exit code alone'

Write-Check -Name 'an early network failure is retried, a late one is not' `
    -Ok ($action -match '\[ "\$attempt_seconds" -lt 120 \]') `
    -Detail 'only a short attempt may be repeated, so a real build is never re-run'

Write-Check -Name 'the first real Maven error is emitted as an annotation' `
    -Ok ($action -match '::error::Maven Build:') `
    -Detail 'the release monitor truncates long logs; the annotation survives'

Write-Check -Name 'the failure tail is printed for the monitor' `
    -Ok ($action -match 'tail -n 200 "\$attempt_log"') `
    -Detail 'a failed run must end with the Maven tail, not just an exit code'

Write-Host ''
if ($script:Failures -gt 0) {
    Write-Host "FAILED: $($script:Failures) check(s)" -ForegroundColor Red
    exit 1
}

Write-Host 'All maven-build action checks passed.' -ForegroundColor Green
exit 0
