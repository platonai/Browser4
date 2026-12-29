#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# - Use $IsWindows / $IsLinux / $IsMacOS for platform detection.
# - Use "($IsWindows -or $env:OS -eq 'Windows_NT')" for PS 5.1 compat.
# ═══════════════════════════════════════════════════════════════════
# TEMPORARY HOME: kept in bin/tests/moli while open issues and external
# references point at these paths; migration to a generic multi-engine
# harness directory is planned - do not delete or move these scripts yet.
<#
.SYNOPSIS
    Turn the Surefire reports collected by run-channel-comparison.ps1 into a
    comparison.json and a comparison.md, aligned across N arms.

.DESCRIPTION
    Reads <Out>/comparison-meta.json and <Out>/runs/<arm>/<stage>/round-*/,
    aligns test cases by "classname#name", and emits:

      comparison.json - machine-readable rows (status per arm, median seconds, verdict)
      comparison.md   - arm table, summary, differences and per-arm timing

    Older output directories (baseline + candidate only) are still understood:
    when comparison-meta.json has no "arms" array the two channels are used.

    The verdict is deliberately mechanical, always relative to the baseline arm:
      SAME-PASS        every arm passed
      CANDIDATE-FAIL   two-arm run: baseline passed, candidate failed
      CANDIDATE-SKIP   two-arm run: baseline passed, candidate skipped
      ARM-FAIL         N-arm run: baseline passed, at least one arm failed
      ARM-SKIP         N-arm run: baseline passed, an arm skipped, none failed
      BASELINE-FAIL    baseline failed but at least one other arm passed
      BOTH-FAIL        baseline and every other arm failed the case (usually a
                       product bug, not an engine gap)
      BASELINE-SKIP    the baseline itself did not run the case

    The verdicts are inputs to the human attribution step in
    docs-dev/copilot/moli/moli-vs-chrome-comparison-test-plan-2026-12-11.md
    (DIFF-EXPECTED / ENGINE-GAP / PRODUCT-BUG), not final conclusions. The
    markdown report keeps an empty "Attribution" column for that step.

.PARAMETER Out
    Comparison directory produced by run-channel-comparison.ps1.

.PARAMETER Quiet
    Do not print the console summary.

.EXAMPLE
    ./summarize-channel-comparison.ps1 -Out target/comparison/20261211-101500

.EXAMPLE
    ./summarize-channel-comparison.ps1 -Out target/comparison/three-arms
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string] $Out,
    [switch] $Quiet
)

$ErrorActionPreference = 'Stop'

function Get-Median([double[]] $Values) {
    $items = @($Values | Where-Object { $null -ne $_ } | Sort-Object)
    if ($items.Count -eq 0) { return $null }
    $mid = [int][math]::Floor($items.Count / 2)
    if ($items.Count % 2 -eq 1) {
        return [math]::Round($items[$mid], 3)
    }
    return [math]::Round((($items[$mid - 1] + $items[$mid]) / 2), 3)
}

function Get-AggregateStatus([string[]] $Statuses) {
    if (-not $Statuses -or $Statuses.Count -eq 0) { return 'MISSING' }
    if ($Statuses -contains 'FAIL') { return 'FAIL' }
    if ($Statuses -contains 'SKIP') { return 'SKIP' }
    return 'PASS'
}

function Get-ArmVerdict([string] $BaselineStatus, [hashtable] $ArmStatuses, [string[]] $OtherArms) {
    $others = @($OtherArms)
    $failed = @($others | Where-Object { $ArmStatuses[$_] -eq 'FAIL' })
    $skipped = @($others | Where-Object { $ArmStatuses[$_] -in @('SKIP', 'MISSING') })

    if ($BaselineStatus -eq 'FAIL') {
        # Every arm failing the same case is a product bug, not an engine difference.
        if ($others.Count -gt 0 -and $failed.Count -eq $others.Count) { return 'BOTH-FAIL' }
        return 'BASELINE-FAIL'
    }
    if ($BaselineStatus -ne 'PASS') { return 'BASELINE-SKIP' }

    if ($failed.Count -eq 0 -and $skipped.Count -eq 0) { return 'SAME-PASS' }
    if ($others.Count -eq 1) {
        if ($failed.Count -gt 0) { return 'CANDIDATE-FAIL' }
        return 'CANDIDATE-SKIP'
    }
    if ($failed.Count -gt 0) { return 'ARM-FAIL' }
    return 'ARM-SKIP'
}

function Format-CapabilitiesCell($Capabilities) {
    if (-not $Capabilities) { return '' }
    $pairs = @()
    if ($Capabilities -is [System.Collections.IDictionary]) {
        foreach ($key in ($Capabilities.Keys | Sort-Object)) {
            $pairs += "$key=$($Capabilities[$key])"
        }
    } else {
        foreach ($prop in $Capabilities.PSObject.Properties) {
            $pairs += "$($prop.Name)=$($prop.Value)"
        }
    }
    return ($pairs -join ', ')
}

function Read-SurefireReport([string] $Path, [string] $Channel, [string] $Stage, [hashtable] $Target) {
    try {
        $doc = New-Object System.Xml.XmlDocument
        $doc.Load($Path)
    } catch {
        Write-Warning "Unreadable Surefire report, skipped: $Path ($($_.Exception.Message))"
        return
    }

    $caseNodes = $doc.SelectNodes('//testcase')
    foreach ($caseNode in $caseNodes) {
        $classname = $caseNode.GetAttribute('classname')
        $name = $caseNode.GetAttribute('name')
        if ([string]::IsNullOrWhiteSpace($classname) -and [string]::IsNullOrWhiteSpace($name)) {
            continue
        }

        $status = 'PASS'
        if ($caseNode.SelectSingleNode('failure') -or $caseNode.SelectSingleNode('error')) {
            $status = 'FAIL'
        } elseif ($caseNode.SelectSingleNode('skipped')) {
            $status = 'SKIP'
        }

        $time = 0.0
        [void][double]::TryParse($caseNode.GetAttribute('time'), [System.Globalization.NumberStyles]::Float,
            [System.Globalization.CultureInfo]::InvariantCulture, [ref]$time)

        $id = "$classname#$name"
        $key = "$Stage|$id"
        if (-not $Target.ContainsKey($key)) {
            $Target[$key] = @{
                stage     = $Stage
                id        = $id
                classname = $classname
                name      = $name
                statuses  = New-Object System.Collections.Generic.List[string]
                times     = New-Object System.Collections.Generic.List[double]
                evidence  = New-Object System.Collections.Generic.List[string]
            }
        }

        $entry = $Target[$key]
        $entry.statuses.Add($status)
        $entry.times.Add($time)
        $entry.evidence.Add($Path)
    }
}

try {
    $outDir = [System.IO.Path]::GetFullPath($Out)
    $metaPath = Join-Path $outDir 'comparison-meta.json'
    if (-not (Test-Path $metaPath)) {
        throw "comparison-meta.json not found in $outDir. Run run-channel-comparison.ps1 first."
    }
    $meta = Get-Content -Path $metaPath -Raw -Encoding UTF8 | ConvertFrom-Json

    $baseline = [string]$meta.baseline
    $stages = @($meta.stages)

    # Arms: newer runs write an "arms" array enriched from engines.psd1; older runs
    # only have baseline + candidate.
    $armIds = @()
    if ($meta.PSObject.Properties.Name -contains 'arms' -and $meta.arms) {
        $armIds = @($meta.arms | ForEach-Object { [string]$_.id })
    }
    if ($armIds.Count -eq 0) {
        $armIds = @($baseline)
        if ($meta.PSObject.Properties.Name -contains 'candidate' -and $meta.candidate) {
            $armIds += [string]$meta.candidate
        }
    }
    $armIds = @($armIds | Select-Object -Unique)
    $otherArms = @($armIds | Where-Object { $_ -ne $baseline })
    if ($otherArms.Count -eq 0) {
        throw "comparison-meta.json names no arm besides the baseline ('$baseline')."
    }

    $armMeta = @{}
    foreach ($id in $armIds) {
        $entry = $null
        if ($meta.PSObject.Properties.Name -contains 'arms' -and $meta.arms) {
            $entry = @($meta.arms | Where-Object { [string]$_.id -eq $id }) | Select-Object -First 1
        }
        $version = ''
        if ($entry -and $entry.version) { $version = [string]$entry.version }
        if (-not $version -and ($meta.PSObject.Properties.Name -contains 'engine') -and $meta.engine) {
            # Older output directories only recorded versions under meta.engine.<channel>.
            if (@($meta.engine.PSObject.Properties.Name) -contains $id) {
                $version = [string]$meta.engine.$id
            }
        }
        $armMeta[$id] = [ordered]@{
            id           = $id
            kind         = if ($entry) { [string]$entry.kind } else { '' }
            capabilities = if ($entry) { $entry.capabilities } else { $null }
            version      = $version
            skipped      = if ($entry) { [bool]$entry.skipped } else { $false }
            skipReason   = if ($entry) { [string]$entry.skipReason } else { '' }
        }
    }

    $perArm = @{}
    foreach ($id in $armIds) { $perArm[$id] = @{} }

    $runsRoot = Join-Path $outDir 'runs'
    if (-not (Test-Path $runsRoot)) {
        throw "runs/ not found in $outDir; no Surefire reports were collected."
    }

    foreach ($id in $armIds) {
        $armDir = Join-Path $runsRoot $id
        if (-not (Test-Path $armDir)) { continue }
        foreach ($stageDir in Get-ChildItem -Path $armDir -Directory) {
            $stage = $stageDir.Name
            foreach ($roundDir in Get-ChildItem -Path $stageDir.FullName -Directory -Filter 'round-*') {
                foreach ($moduleDir in Get-ChildItem -Path $roundDir.FullName -Directory) {
                    $reports = @(Get-ChildItem -Path $moduleDir.FullName -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue)
                    foreach ($report in $reports) {
                        Read-SurefireReport -Path $report.FullName -Channel $id -Stage $stage -Target $perArm[$id]
                    }
                }
            }
        }
    }

    $rows = New-Object System.Collections.Generic.List[object]
    $verdictNames = @(
        'SAME-PASS', 'CANDIDATE-FAIL', 'CANDIDATE-SKIP', 'ARM-FAIL', 'ARM-SKIP',
        'BASELINE-FAIL', 'BOTH-FAIL', 'BASELINE-SKIP', 'UNKNOWN'
    )
    $counts = @{}
    foreach ($name in $verdictNames) { $counts[$name] = 0 }
    $counts['total'] = 0

    foreach ($stage in $stages) {
        $keys = @()
        foreach ($id in $armIds) { $keys += $perArm[$id].Keys }
        $stageKeys = @($keys | Where-Object { $_ -like "$stage|*" } | Sort-Object -Unique)

        foreach ($key in $stageKeys) {
            $sample = $null
            $statuses = @{}
            $armRows = [ordered]@{}
            $evidence = @()

            foreach ($id in $armIds) {
                $entry = $perArm[$id][$key]
                $status = if ($entry) { Get-AggregateStatus -Statuses $entry.statuses.ToArray() } else { 'MISSING' }
                $statuses[$id] = $status
                if (-not $sample -and $entry) { $sample = $entry }
                if ($entry) { $evidence += @($entry.evidence | Select-Object -Unique) }
                $armRows[$id] = [ordered]@{
                    status  = $status
                    seconds = if ($entry) { Get-Median -Values $entry.times.ToArray() } else { $null }
                    ratio   = $null
                }
            }

            $baseSeconds = $armRows[$baseline].seconds
            foreach ($id in $otherArms) {
                $seconds = $armRows[$id].seconds
                if ($null -ne $baseSeconds -and $baseSeconds -gt 0 -and $null -ne $seconds) {
                    $armRows[$id].ratio = [math]::Round($seconds / $baseSeconds, 2)
                }
            }

            $verdict = Get-ArmVerdict -BaselineStatus $statuses[$baseline] -ArmStatuses $statuses -OtherArms $otherArms
            $counts[$verdict]++
            $counts['total']++

            # Two-arm compatibility fields: the first non-baseline arm.
            $legacyArm = $otherArms[0]
            $rows.Add([ordered]@{
                    stage            = $stage
                    id               = $sample.id
                    classname        = $sample.classname
                    name             = $sample.name
                    arms             = $armRows
                    baselineStatus   = $statuses[$baseline]
                    candidateStatus  = $statuses[$legacyArm]
                    baselineSeconds  = $baseSeconds
                    candidateSeconds = $armRows[$legacyArm].seconds
                    ratio            = $armRows[$legacyArm].ratio
                    verdict          = $verdict
                    attribution      = 'pending'
                    evidence         = @($evidence | ForEach-Object { $_.Substring($outDir.Length).TrimStart('\', '/') })
                })
        }
    }

    $json = [ordered]@{
        meta    = $meta
        summary = $counts
        cases   = $rows.ToArray()
    }
    $jsonPath = Join-Path $outDir 'comparison.json'
    $json | ConvertTo-Json -Depth 12 | Set-Content -Path $jsonPath -Encoding UTF8

    # ---- markdown ---------------------------------------------------------
    $md = New-Object System.Collections.Generic.List[string]
    $md.Add('# Channel comparison report')
    $md.Add('')
    $md.Add('| Field | Value |')
    $md.Add('|---|---|')
    $md.Add("| Run | $($meta.runId) |")
    $md.Add("| Baseline | $baseline |")
    $md.Add("| Arms | $($armIds -join ', ') |")
    $md.Add("| Stages | $($stages -join ', ') |")
    $md.Add("| Repeats | $($meta.repeat) |")
    $md.Add("| Commit | $($meta.commit) |")
    $md.Add("| Started | $($meta.startedAt) |")
    if ($meta.PSObject.Properties.Name -contains 'engine' -and $meta.engine -and $meta.engine.java) {
        $md.Add("| Java | $($meta.engine.java) |")
    }
    $md.Add('')

    $md.Add('## Arms')
    $md.Add('')
    $md.Add('| Arm | Kind | Version | Skipped | Capabilities |')
    $md.Add('|---|---|---|---|---|')
    foreach ($id in $armIds) {
        $info = $armMeta[$id]
        $skipped = if ($info.skipped) { "yes: $($info.skipReason)" } else { 'no' }
        $md.Add("| $id | $($info.kind) | $($info.version) | $skipped | $(Format-CapabilitiesCell $info.capabilities) |")
    }
    $md.Add('')

    $md.Add('## Summary')
    $md.Add('')
    $md.Add('| Verdict | Count |')
    $md.Add('|---|---|')
    foreach ($name in @('total') + $verdictNames) {
        $md.Add("| $name | $($counts[$name]) |")
    }
    $md.Add('')

    $differences = @($rows | Where-Object { $_.verdict -ne 'SAME-PASS' })
    $md.Add('## Differences')
    $md.Add('')
    if ($differences.Count -eq 0) {
        $md.Add('None: every aligned test case passed on every arm.')
    } else {
        $headerCells = @('Stage', 'Test') + @($armIds) + @('Verdict', 'Attribution')
        $md.Add('| ' + ($headerCells -join ' | ') + ' |')
        $md.Add('|---|---|' + ((1..$armIds.Count | ForEach-Object { '---|' }) -join '') + '---|---|')
        foreach ($row in $differences) {
            $cells = @($row.stage, "``$($row.id)``")
            foreach ($id in $armIds) { $cells += $row.arms[$id].status }
            $cells += @($row.verdict, $row.attribution)
            $md.Add('| ' + ($cells -join ' | ') + ' |')
        }
    }
    $md.Add('')

    $md.Add('## Timing')
    $md.Add('')
    $md.Add('Median seconds per test case (all rounds). Ratio = arm / baseline; below 1 means the arm is faster than the baseline.')
    $md.Add('')
    $timingHeader = @('Stage', 'Test', $baseline) + @($otherArms)
    $md.Add('| ' + ($timingHeader -join ' | ') + ' |')
    $md.Add('|---|---|' + ((1..($timingHeader.Count - 2) | ForEach-Object { '---|' }) -join ''))
    foreach ($row in @($rows | Sort-Object stage, classname, name)) {
        $cells = @($row.stage, "``$($row.id)``", $row.arms[$baseline].seconds)
        foreach ($id in $otherArms) {
            $seconds = $row.arms[$id].seconds
            $ratio = $row.arms[$id].ratio
            $cells += if ($null -eq $seconds) { 'n/a' } elseif ($null -eq $ratio) { "$seconds" } else { "$seconds (x$ratio)" }
        }
        $md.Add('| ' + ($cells -join ' | ') + ' |')
    }
    $md.Add('')

    $md.Add('## Runs')
    $md.Add('')
    $md.Add('| Arm | Stage | Round | Module | Exit | Seconds | Reports |')
    $md.Add('|---|---|---|---|---|---|---|')
    foreach ($run in @($meta.runs)) {
        $md.Add("| $($run.channel) | $($run.stage) | $($run.round) | $($run.module) | $($run.exitCode) | $($run.durationSeconds) | $($run.reportCount) |")
    }
    $md.Add('')

    $mdPath = Join-Path $outDir 'comparison.md'
    $md -join [Environment]::NewLine | Set-Content -Path $mdPath -Encoding UTF8

    if (-not $Quiet) {
        Write-Host ''
        Write-Host ("Comparison summary: total={0} same-pass={1} arm-fail={2} arm-skip={3} candidate-fail={4} candidate-skip={5} baseline-fail={6} both-fail={7}" -f `
                $counts['total'], $counts['SAME-PASS'], $counts['ARM-FAIL'], $counts['ARM-SKIP'], `
                $counts['CANDIDATE-FAIL'], $counts['CANDIDATE-SKIP'], $counts['BASELINE-FAIL'], $counts['BOTH-FAIL'])
        Write-Host "Wrote $jsonPath"
        Write-Host "Wrote $mdPath"
    }
} catch {
    Write-Error $_
    exit 1
}
