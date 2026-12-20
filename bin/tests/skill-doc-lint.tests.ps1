#!/usr/bin/env pwsh

# ═══════════════════════════════════════════════════════════════════
# CROSS-PLATFORM: This script must run on Linux, macOS, and Windows.
# - Use Join-Path / [System.IO.Path] for every path.
# - Keep fixture content ASCII-only so Set-Content's default encoding
#   (UTF-8 without BOM on pwsh, ANSI on Windows PowerShell) writes the
#   same bytes either way and the frontmatter stays byte-identical.
# ═══════════════════════════════════════════════════════════════════
<#
.SYNOPSIS
    Boundary tests for the rules in bin/skill-doc-lint.ps1 (M4/M6/M7/M10).

.DESCRIPTION
    M6 covers line-count and context-cost (estimated tokens) budgets; the later
    Describe blocks cover the short-catalog M4 exception, the M5 decision-tree
    detection, M7 anchor/discoverability checks and the M10 wording advisory.

    M6 is two rules, not one, because the two kinds of document are read
    differently (methodology v2.3):

      * the manifest (SKILL.md) loads in full on every activation, so it is a
        hard gate: 500 lines -> conformant, 501 lines -> issue (exit 1)
      * decision/procedure references are read on demand, where the methodology
        states a 500-line *target* rather than a machine test:
            501..700 lines -> advisory (reported, exit 0)
            >700 lines     -> hard failure (a split candidate, exit 1)
            -Strict        -> advisories become failures
      * `catalog` documents are unbounded
      * there is no minimum: a short document that answers its tier's questions
        is conformant

    This split is the fix for a gate that failed 24 times in 100 runs over a
    skills/ document — every time a reference that had grown past 500 lines,
    never a PowerShell defect.  The fixtures are conformant in every other check
    (they carry their tier's template sections), so the exit code asserts M6
    alone instead of masking it behind an M4 skeleton failure.

    Run standalone:
        pwsh bin/tests/skill-doc-lint.tests.ps1

    Run via runner:
        pwsh bin/test.ps1 ps
#>

BeforeAll {
    $script:LintPath = (Resolve-Path (Join-Path $PSScriptRoot '..' 'skill-doc-lint.ps1')).Path

    # The template skeleton each tier needs for M4, so an M6 boundary case fails
    # for M6 and nothing else.
    $script:TemplateByTier = @{
        decision  = @('Quick Comparison', 'Decision Tree', 'When to Use Each', 'Quick Patterns', 'Reference Map')
        procedure = @('Quick Start', 'When to Use', 'How It Works', 'Patterns', 'Flags', 'Errors & Recovery')
        catalog   = @('Overview', 'Quick Index')
    }
    $script:TemplateSkill = @('Core Loop', 'Key Concepts', 'Command Map', 'Decision Trees', 'Critical Warnings', 'Quick Patterns', 'Reference Map')

    # New-Fixture creates an isolated skills root for one test case.
    function New-Fixture {
        $root = Join-Path ([System.IO.Path]::GetTempPath()) ("b4-skill-lint-" + [guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory -Path $root -Force | Out-Null
        return $root
    }

    # New-Doc writes one fixture document under $Root: frontmatter, a heading, the
    # tier's template sections, then padding until the file holds exactly $Lines
    # physical lines.
    function New-Doc {
        param(
            [Parameter(Mandatory)][string]$Root,
            [Parameter(Mandatory)][string]$RelativePath,
            [Parameter(Mandatory)][string]$Tier,
            [Parameter(Mandatory)][int]$Lines
        )

        $path = Join-Path $Root $RelativePath
        New-Item -ItemType Directory -Path (Split-Path -Parent $path) -Force | Out-Null

        $name = [System.IO.Path]::GetFileNameWithoutExtension($path)
        $body = @(
            '---'
            "title: ""$name"""
            'description: ""fixture document for the M6 boundary tests""'
            "tier: $Tier"
            '---'
            ''
            "# $name"
        )

        $sections = if ($name -eq 'SKILL') { $script:TemplateSkill } else { $script:TemplateByTier[$Tier] }
        foreach ($section in @($sections)) { $body += @('', "## $section") }
        while ($body.Count -lt $Lines) { $body += 'Padding line for the line-count fixture.' }

        Set-Content -Path $path -Value $body
        return $path
    }

    # Write-Raw writes a fixture document verbatim (ASCII-only bodies).
    function Write-Raw {
        param([string]$Root, [string]$RelativePath, [string[]]$Body)
        $path = Join-Path $Root $RelativePath
        New-Item -ItemType Directory -Path (Split-Path -Parent $path) -Force | Out-Null
        Set-Content -Path $path -Value $Body
    }

    # New-CatalogDoc builds a conformant catalog body with an optional extra section.
    function New-CatalogDoc {
        param([string]$Title, [string]$Extra)
        $body = @(
            '---'
            "title: ""$Title"""
            'description: "fixture catalog document"'
            'tier: catalog'
            '---'
            ''
            "# $Title"
            ''
            '## Overview'
            ''
            'Overview text.'
            ''
            '## Quick Index'
            ''
            '| Name | Returns | Description |'
            '|---|---|---|'
            '| x | y | z |'
        )
        if ($Extra) { $body += @('', $Extra) }
        return $body
    }

    # Invoke-Lint lints one fixture root and returns its full output (Write-Host
    # included) together with the exit code.
    function Invoke-Lint {
        param(
            [Parameter(Mandatory)][string]$Root,
            [switch]$Strict
        )

        $lintArgs = @{ Path = $Root }
        if ($Strict) { $lintArgs['Strict'] = $true }
        $output = & $script:LintPath @lintArgs *>&1 | Out-String
        return [pscustomobject]@{ Output = $output; ExitCode = $LASTEXITCODE }
    }
}

Describe 'skill-doc-lint M6 line-count rule' {

    It 'accepts a SKILL.md at exactly the 500-line cap' {
        $root = New-Fixture
        New-Doc -Root $root -RelativePath 'ok/SKILL.md' -Tier 'decision' -Lines 500 | Out-Null

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Match 'checked 1 files, 0 issue\(s\)'
        $result.Output | Should -Not -Match '\[M6\]'
        $result.ExitCode | Should -Be 0
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'flags a SKILL.md past the cap' {
        $root = New-Fixture
        New-Doc -Root $root -RelativePath 'over/SKILL.md' -Tier 'decision' -Lines 501 | Out-Null

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Match '\[M6\] SKILL\.md is 501 lines \(cap 500\)'
        $result.Output | Should -Match 'move 1 line\(s\) into references/'
        $result.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'accepts a short decision document (no minimum)' {
        $root = New-Fixture
        New-Doc -Root $root -RelativePath 'short/references/decision-doc.md' -Tier 'decision' -Lines 92 | Out-Null

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Not -Match '\[M6\]'
        $result.ExitCode | Should -Be 0
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'reports a decision document just over its target as an advisory' {
        $root = New-Fixture
        New-Doc -Root $root -RelativePath 'long/references/decision-doc.md' -Tier 'decision' -Lines 501 | Out-Null

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Match '\[M6\] advisory: decision doc is 501 lines \(target 500, \+1\)'
        $result.Output | Should -Match 'checked 1 files, 0 issue\(s\), 1 advisory\(ies\)'
        $result.ExitCode | Should -Be 0
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'still advises (not fails) at the top of the advisory band' {
        $root = New-Fixture
        New-Doc -Root $root -RelativePath 'long/references/decision-doc.md' -Tier 'decision' -Lines 700 | Out-Null

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Match '\[M6\] advisory: decision doc is 700 lines'
        $result.ExitCode | Should -Be 0
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'fails a decision document past the hard ceiling' {
        $root = New-Fixture
        New-Doc -Root $root -RelativePath 'huge/references/decision-doc.md' -Tier 'decision' -Lines 701 | Out-Null

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Match '\[M6\] decision doc is 701 lines \(hard ceiling 700, target 500\)'
        $result.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'promotes an advisory to a failure under -Strict' {
        $root = New-Fixture
        New-Doc -Root $root -RelativePath 'long/references/decision-doc.md' -Tier 'decision' -Lines 501 | Out-Null

        $result = Invoke-Lint -Root $root -Strict

        $result.Output | Should -Match '\[M6\] advisory: decision doc is 501 lines'
        $result.Output | Should -Match '-Strict: 1 advisory\(ies\) counted as failure\(s\)'
        $result.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'accepts a short procedure document (no minimum)' {
        $root = New-Fixture
        New-Doc -Root $root -RelativePath 'short/references/procedure-doc.md' -Tier 'procedure' -Lines 92 | Out-Null

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Not -Match '\[M6\]'
        $result.ExitCode | Should -Be 0
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'advises on a procedure document over target and fails past the ceiling' {
        $root = New-Fixture
        New-Doc -Root $root -RelativePath 'long/references/procedure-doc.md' -Tier 'procedure' -Lines 541 | Out-Null
        $advised = Invoke-Lint -Root $root
        $advised.Output | Should -Match '\[M6\] advisory: procedure doc is 541 lines \(target 500, \+41\)'
        $advised.ExitCode | Should -Be 0

        New-Doc -Root $root -RelativePath 'long/references/procedure-doc.md' -Tier 'procedure' -Lines 701 | Out-Null
        $failed = Invoke-Lint -Root $root
        $failed.Output | Should -Match '\[M6\] procedure doc is 701 lines \(hard ceiling 700, target 500\)'
        $failed.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'leaves a long catalog document unbounded' {
        $root = New-Fixture
        New-Doc -Root $root -RelativePath 'catalog/references/catalog-doc.md' -Tier 'catalog' -Lines 800 | Out-Null

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Not -Match '\[M6\]'
        $result.ExitCode | Should -Be 0
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }
}

Describe 'skill-doc-lint context-cost budgets (M6) and template refinements (M4/M5)' {

    It 'accepts a short catalog (<=80 lines) without Quick Index' {
        $root = New-Fixture
        Write-Raw -Root $root -RelativePath 's/references/short-catalog.md' -Body @(
            '---'
            'title: "short-catalog"'
            'description: "fixture short catalog"'
            'tier: catalog'
            '---'
            ''
            '# short-catalog'
            ''
            '## Overview'
            ''
            'Short catalog body without an index table.'
        )

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Not -Match '\[M4\]'
        $result.ExitCode | Should -Be 0
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'still requires Quick Index on a longer catalog' {
        $root = New-Fixture
        $body = @(
            '---'
            'title: "long-catalog"'
            'description: "fixture long catalog"'
            'tier: catalog'
            '---'
            ''
            '# long-catalog'
            ''
            '## Overview'
            ''
            'Prologue line for the long catalog fixture.'
        )
        while ($body.Count -lt 85) { $body += 'Padding line for the catalog fixture.' }
        Write-Raw -Root $root -RelativePath 's/references/long-catalog.md' -Body $body

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Match '\[M4\] tier=catalog: missing section: Quick Index'
        $result.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'flags a renamed decision-tree heading in a catalog (M5)' {
        $root = New-Fixture
        Write-Raw -Root $root -RelativePath 's/references/cat.md' -Body @(
            '---'
            'title: "cat"'
            'description: "fixture catalog with a decision tree"'
            'tier: catalog'
            '---'
            ''
            '# cat'
            ''
            '## Overview'
            ''
            'Overview text.'
            ''
            '## Quick Index'
            ''
            '| Name | Returns | Description |'
            '|---|---|---|'
            '| x | y | z |'
            ''
            '## Choosing a Path (Decision Tree)'
            ''
            'Tree text.'
        )

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Match '\[M5\] catalog contains a decision-tree section'
        $result.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'advises on a catalog past its token target and fails past its ceiling' {
        $root = New-Fixture
        $big = 'a' * 44000   # ~11,000 estimated tokens: over 10,000 target, under 16,000 ceiling
        Write-Raw -Root $root -RelativePath 's/references/wide.md' -Body @(
            '---'
            'title: "wide"'
            'description: "fixture wide catalog"'
            'tier: catalog'
            '---'
            ''
            '# wide'
            ''
            '## Overview'
            ''
            $big
            ''
            '## Quick Index'
            ''
            '| Name | Returns | Description |'
            '|---|---|---|'
            '| x | y | z |'
        )

        $advised = Invoke-Lint -Root $root
        $advised.Output | Should -Match '\[M6\] advisory: catalog doc is ~1\d\d\d\d tokens \(target 10000'
        $advised.ExitCode | Should -Be 0

        $huge = 'a' * 68000   # ~17,000 estimated tokens: past the 16,000 ceiling
        Write-Raw -Root $root -RelativePath 's/references/wide.md' -Body @(
            '---'
            'title: "wide"'
            'description: "fixture wide catalog"'
            'tier: catalog'
            '---'
            ''
            '# wide'
            ''
            '## Overview'
            ''
            $huge
            ''
            '## Quick Index'
            ''
            '| Name | Returns | Description |'
            '|---|---|---|'
            '| x | y | z |'
        )

        $failed = Invoke-Lint -Root $root
        $failed.Output | Should -Match '\[M6\] catalog doc is ~1\d\d\d\d tokens \(hard ceiling 16000'
        $failed.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'fails a distilled copy past the 20,000-char cap' {
        $root = New-Fixture
        Write-Raw -Root $root -RelativePath 'd/canon.md' -Body @(
            '---'
            'title: "canon"'
            'description: "fixture canonical doc"'
            'tier: catalog'
            '---'
            ''
            '# canon'
            ''
            '## Overview'
            ''
            'Canonical overview text.'
        )
        Write-Raw -Root $root -RelativePath 'd/distilled.md' -Body @(
            '---'
            'title: "distilled"'
            'description: "fixture distilled copy"'
            'tier: catalog'
            'x-role: distilled'
            'source: canon.md'
            '---'
            ''
            '# distilled'
            ''
            ('b' * 20500)
        )

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Match '\[M6\] distilled copy is 2\d\d\d\d chars \(hard ceiling 20000\)'
        $result.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }
}

Describe 'skill-doc-lint link, discovery and wording checks (M7/M10)' {

    It 'flags a broken #anchor and accepts a valid one (M7)' {
        $root = New-Fixture
        Write-Raw -Root $root -RelativePath 'x/references/target.md' -Body @(
            '---'
            'title: "target"'
            'description: "fixture target doc"'
            'tier: catalog'
            '---'
            ''
            '# target'
            ''
            '## Overview'
            ''
            'Overview text.'
            ''
            '## Quick Index'
            ''
            '| Name | Returns | Description |'
            '|---|---|---|'
            '| x | y | z |'
            ''
            '## Real Heading'
            ''
            'Body text.'
        )
        Write-Raw -Root $root -RelativePath 'x/references/source.md' -Body (New-CatalogDoc 'source' 'See [target](target.md#real-heading).')

        $ok = Invoke-Lint -Root $root
        $ok.Output | Should -Not -Match '\[M7\]'
        $ok.ExitCode | Should -Be 0

        Write-Raw -Root $root -RelativePath 'x/references/source.md' -Body (New-CatalogDoc 'source' 'See [target](target.md#missing-anchor).')
        $bad = Invoke-Lint -Root $root
        $bad.Output | Should -Match '\[M7\] broken anchor: target\.md#missing-anchor'
        $bad.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'advises when a reference doc is not linked from SKILL.md (M7)' {
        $root = New-Fixture
        New-Doc -Root $root -RelativePath 'demo/SKILL.md' -Tier 'decision' -Lines 20 | Out-Null
        Write-Raw -Root $root -RelativePath 'demo/references/orphan.md' -Body (New-CatalogDoc 'orphan' '')

        $result = Invoke-Lint -Root $root
        $result.Output | Should -Match '\[M7\] advisory: reference doc not linked from SKILL\.md'
        $result.ExitCode | Should -Be 0

        $strict = Invoke-Lint -Root $root -Strict
        $strict.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'advises on duplicated prose wording across documents (M10)' {
        $root = New-Fixture
        $dup = 'This sentence is deliberately duplicated across two documents to trigger the M10 advisory.'
        Write-Raw -Root $root -RelativePath 'x/references/a.md' -Body (New-CatalogDoc 'a' $dup)
        Write-Raw -Root $root -RelativePath 'x/references/b.md' -Body (New-CatalogDoc 'b' $dup)

        $result = Invoke-Lint -Root $root
        $result.Output | Should -Match '\[M10\] advisory: duplicated prose wording'
        $result.ExitCode | Should -Be 0

        $strict = Invoke-Lint -Root $root -Strict
        $strict.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }
}

Describe 'skill-doc-lint development-mode content rule (M11)' {

    It 'accepts a SKILL.md that only documents the installed product' {
        $root = New-Fixture
        New-Doc -Root $root -RelativePath 'demo/SKILL.md' -Tier 'decision' -Lines 24 | Out-Null

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Not -Match '\[M11\]'
        $result.ExitCode | Should -Be 0
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'flags development-mode content in SKILL.md (M11)' {
        $root = New-Fixture
        $path = New-Doc -Root $root -RelativePath 'demo/SKILL.md' -Tier 'decision' -Lines 24
        Add-Content -Path $path -Value 'From a checkout run ./b4w.ps1 instead of the installed binary.'

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Match '\[M11\] development-mode content'
        $result.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }

    It 'flags development-mode content in a distilled copy (M11)' {
        $root = New-Fixture
        Write-Raw -Root $root -RelativePath 'd/canon.md' -Body (New-CatalogDoc 'canon' '')
        Write-Raw -Root $root -RelativePath 'd/distilled.md' -Body @(
            '---'
            'title: "distilled"'
            'description: "fixture distilled copy"'
            'tier: catalog'
            'x-role: distilled'
            'source: canon.md'
            '---'
            ''
            '# distilled'
            ''
            'Commands run from a source checkout with dev ports 8282 and up.'
        )

        $result = Invoke-Lint -Root $root

        $result.Output | Should -Match '\[M11\] development-mode content'
        $result.ExitCode | Should -Be 1
        Remove-Item -Path $root -Recurse -Force -ErrorAction SilentlyContinue
    }
}
