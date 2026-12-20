#!/usr/bin/env pwsh
<#
.SYNOPSIS
    Skill document conformance linter for skills/browser4-cli/methodology.md (checks M1-M11).

.DESCRIPTION
    Checks every .md file under skills/ against the machine-checkable rules of
    skills/browser4-cli/methodology.md:

      M1  Frontmatter exists; title/description/tier present and valid
      M2  title equals the # heading
      M3  name in SKILL.md manifests matches the directory name
      M4  Required template sections present in order (per tier / SKILL.md variant);
          a short catalog (<= 80 lines) may omit Quick Index
      M5  Tier-content rules (flag tables, decision trees, function catalogs)
      M6  Size budgets:
          - lines: the manifest (SKILL.md) is a hard gate at 500 lines; decision/
            procedure references are advisory 501-700 and hard past 700; catalogs
            have no line limit.
          - context cost (estimated tokens = CJK chars x 0.9 + other chars / 4):
            SKILL.md and references have a target and a hard ceiling per tier (see
            the budget block below); distilled copies have a hard 20,000-char cap.
      M7  All relative links resolve AND their #anchors exist; no index links in
          SKILL.md; every references/*.md is directly linked from its SKILL.md
          (otherwise it is hidden from the runtime reference index)
      M8  No emoji in callout lines; broad warnings unique outside SKILL.md section 5
      M10 Duplicated prose wording across documents (P2, advisory only)
      M11 SKILL.md and distilled copies contain no development-mode content (P8):
          no b4w wrappers, development-mode reference, dev port 8282, or
          source-checkout wording

    Exemptions honored from frontmatter:
      x-exempt: P4            skip a check (e.g. governance docs)
      x-role: distilled       distilled copies skip M4/M5 (bounded P2 exception)
      x-role: index           index documents skip M4 (indexes list files, no template)

.PARAMETER Path
    Directory to scan. Defaults to <repo>/skills.

.PARAMETER PassThru
    Also emit the machine-readable JSON issue list.

.PARAMETER Strict
    Treat advisories as failures.  Use it on a release gate (or when burning down
    the M6 debt) where "over the 500-line target" must not ship, even though a
    normal run reports it without failing.

.EXAMPLE
    ./bin/skill-doc-lint.ps1
.EXAMPLE
    ./bin/skill-doc-lint.ps1 -Path skills/browser4-cli -PassThru
.EXAMPLE
    ./bin/skill-doc-lint.ps1 -Strict     # advisories become failures
#>
param(
    [string]$Path,
    [switch]$PassThru,
    [switch]$Strict
)

$ErrorActionPreference = 'Stop'

# Emit UTF-8 through a redirected stream — see Set-Utf8ConsoleEncoding in
# bin/common/Util.ps1 (under CP936 "·" becomes "??" and "═" becomes "?T").
. (Join-Path $PSScriptRoot 'common/Util.ps1')

if (-not $Path) { $Path = Join-Path $PSScriptRoot '..\skills' }
$Path = (Resolve-Path $Path).Path
$PathIsFile = (Test-Path -LiteralPath $Path -PathType Leaf)

# M6 budget — three numbers, for the reason spelled out in the M6 block below.
$script:ManifestCap      = 500   # SKILL.md: loads in full on activation
$script:ReferenceTarget  = 500   # decision/procedure reference: advisory above this
$script:ReferenceCeiling = 700   # ... and a hard failure above this (split candidate)

# M6 context-cost budgets, in *estimated tokens* (see Get-EstimatedTokens).  Lines
# are a poor proxy for context cost (a 316-line decision doc can still be ~10k
# tokens), so each tier also has a token target and hard ceiling.  Catalogs have no
# line limit but are no longer unbounded in context cost (closing the loophole of
# labelling an oversized doc catalog).  Thresholds sit just above the current tree
# so the gate starts clean and trips on new growth.
$script:SkillTokenTarget    = 12000
$script:SkillTokenCeiling   = 16000
$script:RefTokenTarget      = 12000   # decision/procedure reference
$script:RefTokenCeiling     = 18000
$script:CatalogTokenTarget  = 10000
$script:CatalogTokenCeiling = 16000
$script:DistilledCharCap    = 20000   # distilled copy: hard character ceiling

# M4: a small catalog may omit Quick Index (saves boilerplate on split-outs).
$script:SmallCatalogLines   = 80

# M7/M10: anchors live outside code fences; M10 skips non-prose roles.
$script:AnchorCache = @{}
$script:Manifests   = @{}

$issues = [System.Collections.Generic.List[string]]::new()
$counts = @{}

# Advisories: reported and counted, but — unless -Strict — they do not fail the
# run.  M6 uses them for a document that is past its target size without being a
# split candidate yet (see the M6 block).
$advisories = [System.Collections.Generic.List[string]]::new()

function Add-Issue([string]$file, [string]$check, [string]$msg) {
    $issue = "{0}  [{1}] {2}" -f $file, $check, $msg
    $issues.Add($issue)
    if ($counts.ContainsKey($check)) { $counts[$check]++ } else { $counts[$check] = 1 }
}

function Add-Advisory([string]$file, [string]$check, [string]$msg) {
    $advisories.Add(("{0}  [{1}] advisory: {2}" -f $file, $check, $msg))
}

# --- helpers ---------------------------------------------------------------

function Get-Frontmatter([string]$text) {
    $m = [regex]::Match($text, '(?s)^\ufeff?---\r?\n(.*?)\r?\n---')
    if (-not $m.Success) { return $null }
    $fm = @{}
    foreach ($line in ($m.Groups[1].Value -split "`r?`n")) {
        $lm = [regex]::Match($line, '^([A-Za-z0-9_-]+):\s*(.*)$')
        if ($lm.Success) { $fm[$lm.Groups[1].Value] = $lm.Groups[2].Value.Trim().Trim('"') }
    }
    return $fm
}

# H2 headings outside code fences, in document order
function Get-Headings([string[]]$lines) {
    $inCode = $false
    $h = [System.Collections.Generic.List[string]]::new()
    foreach ($line in $lines) {
        if ($line -match '^```') { $inCode = -not $inCode; continue }
        if (-not $inCode -and $line -match '^##\s+(.+)$') { $h.Add($Matches[1].Trim()) }
    }
    return $h
}

# sections of a table (consecutive lines starting with |), outside code fences
function Get-Tables([string[]]$lines) {
    $inCode = $false
    $tables = [System.Collections.Generic.List[object]]::new()
    $cur = [System.Collections.Generic.List[string]]::new()
    foreach ($line in $lines) {
        if ($line -match '^```') { $inCode = -not $inCode; continue }
        if (-not $inCode -and $line -match '^\|') { $cur.Add($line); continue }
        if ($cur.Count -gt 0) { $tables.Add([pscustomobject]@{ Rows = $cur.Count; Sample = $cur[0] }); $cur = [System.Collections.Generic.List[string]]::new() }
    }
    if ($cur.Count -gt 0) { $tables.Add([pscustomobject]@{ Rows = $cur.Count; Sample = $cur[0] }) }
    return $tables
}

# markdown links outside code fences and inline code
function Get-Links([string[]]$lines) {
    $inCode = $false
    $links = [System.Collections.Generic.List[string]]::new()
    foreach ($line in $lines) {
        if ($line -match '^```') { $inCode = -not $inCode; continue }
        if ($inCode) { continue }
        $clean = [regex]::Replace($line, '`[^`]*`', '')
        foreach ($m in [regex]::Matches($clean, '\[[^\]]*\]\(([^)]+)\)')) {
            $links.Add($m.Groups[1].Value)
        }
    }
    return $links
}

# callout lines (> **Warning:** / **Note:** / **Tip:**)
function Get-Callouts([string[]]$lines) {
    $c = [System.Collections.Generic.List[object]]::new()
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match '^>\s*\*\*(Warning|Note|Tip):\*\*(.*)$') {
            $c.Add([pscustomobject]@{ Kind = $Matches[1]; Text = $Matches[2].Trim(); LineNo = $i + 1 })
        }
    }
    return $c
}

$EmojiRe = '[\uD83C-\uDBFF][\uDC00-\uDFFF]|[\u2600-\u27BF\u2B00-\u2BFF\uFE0F\u00A9\u00AE\u2122]'

# Estimated token count for a mixed English/CJK document: CJK chars ~0.9 token
# each, everything else ~4 chars per token.  Deterministic and dependency-free;
# methodology.md documents the same formula so authors can predict the gate.
function Get-EstimatedTokens([string]$Text) {
    if (-not $Text) { return 0 }
    $cjk = ([regex]::Matches($Text, '[\u4e00-\u9fff\u3000-\u303f\uff00-\uffef]')).Count
    return [int][math]::Round($cjk * 0.9 + ($Text.Length - $cjk) / 4.0)
}

# GitHub-flavoured heading slug: lowercase, drop punctuation/emoji (keep unicode
# letters/digits, spaces, hyphens, underscores), spaces -> hyphens.
function Get-HeadingSlug([string]$Heading) {
    $t = $Heading.Trim() -replace '`', ''
    $t = [regex]::Replace($t, '\[([^\]]*)\]\([^)]*\)', '$1')
    $t = $t.ToLowerInvariant()
    $sb = [System.Text.StringBuilder]::new()
    foreach ($ch in $t.ToCharArray()) {
        if ([char]::IsLetterOrDigit($ch) -or $ch -eq '-' -or $ch -eq '_' -or $ch -eq ' ') {
            [void]$sb.Append($ch)
        }
    }
    return ($sb.ToString().Trim() -replace ' ', '-')
}

# Set (lower-cased) of every anchor a document defines: its headings, with the
# GitHub duplicate suffix (-1, -2, ...) for repeated headings.
function Get-AnchorsForFile([string]$FullPath) {
    if ($script:AnchorCache.ContainsKey($FullPath)) { return $script:AnchorCache[$FullPath] }
    $set = [System.Collections.Generic.HashSet[string]]::new()
    $seen = @{}
    $inCode = $false
    $lines = Get-Content -LiteralPath $FullPath -ErrorAction SilentlyContinue
    if ($lines) {
        foreach ($line in $lines) {
            if ($line -match '^```') { $inCode = -not $inCode; continue }
            if ($inCode) { continue }
            if ($line -match '^#{1,6}\s+(.+)$') {
                $slug = Get-HeadingSlug $Matches[1]
                if (-not $slug) { continue }
                $n = if ($seen.ContainsKey($slug)) { $seen[$slug] } else { 0 }
                $seen[$slug] = $n + 1
                $anchor = if ($n -eq 0) { $slug } else { "$slug-$n" }
                [void]$set.Add($anchor.ToLowerInvariant())
            }
        }
    }
    $script:AnchorCache[$FullPath] = $set
    return $set
}

# warning text fingerprints (normalized 25-char windows) for M8 uniqueness
$warningWindows = [System.Collections.Generic.HashSet[string]]::new()

# --- templates -------------------------------------------------------------

$TemplateSkillDecision = @('Core Loop', 'Key Concepts', 'Command Map', 'Decision Trees', 'Critical Warnings', 'Quick Patterns', 'Reference Map')
$TemplateDecision      = @('Quick Comparison', 'Decision Tree', 'When to Use Each', 'Quick Patterns', 'Reference Map')
$TemplateProcedure     = @('Quick Start', 'When to Use', 'How It Works', 'Patterns', 'Flags', 'Errors & Recovery')
$TemplateCatalog       = @('Overview', 'Quick Index')   # reference section heading is free (methodology v2.2)

# per-section heading aliases (methodology v2.1/v2.2): map template section -> accepted equivalents
$AliasesBySection = @{
    'Quick Index'        = @('Quick Reference', 'Table of Contents', 'Commands', 'Function Index')
    'Errors & Recovery'  = @('Error handling')
}

function Test-Template([string[]]$headings, [string[]]$template, [hashtable]$aliasesBySection = @{}) {
    if ($null -eq $aliasesBySection) { $aliasesBySection = @{} }
    # all sections must exist somewhere
    foreach ($needle in $template) {
        $candidates = @($needle) + @($aliasesBySection[$needle])
        $found = $false
        foreach ($h in $headings) {
            foreach ($c in $candidates) {
                if ($null -ne $c -and $h.ToLowerInvariant().Contains($c.ToLowerInvariant())) { $found = $true; break }
            }
            if ($found) { break }
        }
        if (-not $found) { return "missing section: $needle" }
    }
    # and must appear in template order
    $pos = -1
    foreach ($needle in $template) {
        $candidates = @($needle) + @($aliasesBySection[$needle])
        $found = -1
        for ($i = 0; $i -lt $headings.Count; $i++) {
            foreach ($c in $candidates) {
                if ($null -ne $c -and $headings[$i].ToLowerInvariant().Contains($c.ToLowerInvariant()) -and $i -gt $pos) { $found = $i; break }
            }
            if ($found -ge 0) { break }
        }
        if ($found -lt 0) { return "section out of order: $needle" }
        $pos = $found
    }
    return $null
}

# --- scan ------------------------------------------------------------------

if ($PathIsFile) {
    $files = @([System.IO.FileInfo]::new($Path))
} else {
    $files = Get-ChildItem -Path $Path -Recurse -Filter *.md | Sort-Object FullName
}
$skipM8 = $false

# Normalize the root used for Substring computation: ensure a trailing
# separator, so $f.FullName.Substring($root.Length) always yields a relative
# path (never an overlength argument).
$rootForRel = if ($PathIsFile) {
    $Path
} else {
    if ($Path.EndsWith([System.IO.Path]::DirectorySeparatorChar) -or
        $Path.EndsWith([System.IO.Path]::AltDirectorySeparatorChar)) {
        $Path
    } else {
        $Path + [System.IO.Path]::DirectorySeparatorChar
    }
}

foreach ($f in $files) {
    $full = $f.FullName
    if ($PathIsFile) {
        # File mode: the "relative" label is just the filename — we're scanning
        # exactly one file, and there is no multi-level hierarchy to report.
        $rel = [System.IO.Path]::GetFileName($full)
    } else {
        $rel = $full.Substring($rootForRel.Length)
    }
    $lines = Get-Content $full
    $text = $lines -join "`n"
    $base = [System.IO.Path]::GetFileName($f.FullName)
    $dirName = [System.IO.Path]::GetFileName([System.IO.Path]::GetDirectoryName($f.FullName))

    $fm = Get-Frontmatter $text
    $isManifest = $base -eq 'SKILL.md'
    $exempt = @()
    if ($fm -and $fm['x-exempt']) { $exempt = $fm['x-exempt'] -split ',' | ForEach-Object { $_.Trim() } }
    $role = if ($fm) { $fm['x-role'] } else { $null }

    # M1: frontmatter ------------------------------------------------------
    if (-not $fm) {
        Add-Issue $rel 'M1' 'no YAML frontmatter'
    } else {
        foreach ($req in @('title', 'description', 'tier')) {
            if (-not $fm.ContainsKey($req) -or -not $fm[$req]) { Add-Issue $rel 'M1' "missing frontmatter field: $req" }
        }
        if ($fm['tier'] -and $fm['tier'] -notin @('decision', 'procedure', 'catalog')) {
            Add-Issue $rel 'M1' "invalid tier: '$($fm['tier'])' (must be decision|procedure|catalog)"
        }
        if ($role -eq 'distilled') {
            if (-not $fm['source']) { Add-Issue $rel 'M1' 'distilled document missing source field' }
            elseif (-not (Test-Path (Join-Path $f.DirectoryName $fm['source']))) { Add-Issue $rel 'M1' "distilled source does not exist: $($fm['source'])" }
        }
    }

    # M2: title == H1 -------------------------------------------------------
    if ($fm -and $fm['title']) {
        $h1 = $null
        foreach ($line in $lines) { if ($line -match '^#\s+(.+)$') { $h1 = $Matches[1].Trim(); break } }
        if ($h1 -and $fm['title'] -ne $h1) {
            Add-Issue $rel 'M2' "title '$($fm['title'])' != H1 '$h1'"
        }
    }

    # M3: manifest name == directory ---------------------------------------
    if ($isManifest -and $fm -and $fm['name'] -and $fm['name'] -ne $dirName) {
        Add-Issue $rel 'M3' "name '$($fm['name'])' != directory '$dirName'"
    }

    $headings = @(Get-Headings $lines)

    # M4: template sections -------------------------------------------------
    if ($fm -and $fm['tier'] -and $role -notin @('distilled', 'index') -and 'P4' -notin $exempt) {
        $tpl = $null
        if ($isManifest) {
            $tpl = if ($fm['tier'] -eq 'procedure') { $TemplateProcedure } else { $TemplateSkillDecision }
        } else {
            switch ($fm['tier']) {
                'decision'  { $tpl = $TemplateDecision }
                'procedure' { $tpl = $TemplateProcedure }
                'catalog'   {
                    # A short catalog (<= SmallCatalogLines) may omit Quick Index;
                    # Overview still required (methodology P4 catalog note).
                    $tpl = if ($lines.Count -le $script:SmallCatalogLines) { @('Overview') } else { $TemplateCatalog }
                }
            }
        }
        if ($tpl) {
            $err = Test-Template $headings $tpl $AliasesBySection
            if ($err) { Add-Issue $rel 'M4' "tier=$($fm['tier']): $err" }
        }
    }

    # M5: tier-content rules ------------------------------------------------
    if ($fm -and $fm['tier'] -and $role -ne 'distilled') {
        if ($fm['tier'] -eq 'decision' -and -not $isManifest) {
            foreach ($t in @(Get-Tables $lines)) {
                if ($t.Rows -gt 20) { Add-Issue $rel 'M5' "decision doc with $($t.Rows)-row table (complete flag listing?): $($t.Sample)" }
            }
        }
        if ($fm['tier'] -eq 'catalog') {
            foreach ($h in $headings) {
                if ($h -match '(?i)\bdecision\s*tree\b|决策树') {
                    Add-Issue $rel 'M5' "catalog contains a decision-tree section: '$h'"
                    break
                }
            }
        }
        if ($fm['tier'] -eq 'procedure') {
            if ($headings -contains 'Quick Index' -or $headings -contains 'Reference') { Add-Issue $rel 'M5' 'procedure contains a catalog-style section (Quick Index/Reference)' }
        }
    }

    # M6: line counts -------------------------------------------------------
    # The manifest is the only document that loads in full (methodology P1:
    # "SKILL.md <= 500 physical lines"), so it keeps a hard cap.  decision and
    # procedure references are read on demand: the methodology states a 500-line
    # *target* for them, not a machine gate, and turning that target into a hard
    # failure made a 4-line overflow a red build 24 times in 100 runs — always on
    # a document, never on code.  Over target is therefore an advisory here
    # (visible, counted, non-failing); past 700 lines the document is a split
    # candidate rather than a style nit, and that stays hard.  `catalog` documents
    # are read on demand and unbounded.  There is no lower bound — a short
    # document that answers its tier's questions is conformant.
    if ($fm -and $fm['tier'] -and $role -ne 'distilled') {
        $n = $lines.Count
        if ($isManifest -and $n -gt $script:ManifestCap) {
            Add-Issue $rel 'M6' ("SKILL.md is $n lines (cap $($script:ManifestCap)) — move " +
                "$($n - $script:ManifestCap) line(s) into references/ and link back (methodology P1 overflow procedure)")
        }
        elseif (-not $isManifest -and $fm['tier'] -in @('decision', 'procedure') -and $n -gt $script:ReferenceTarget) {
            if ($n -gt $script:ReferenceCeiling) {
                Add-Issue $rel 'M6' ("$($fm['tier']) doc is $n lines (hard ceiling $($script:ReferenceCeiling), " +
                    "target $($script:ReferenceTarget)) — split the overflow into a catalog doc")
            }
            else {
                Add-Advisory $rel 'M6' ("$($fm['tier']) doc is $n lines (target $($script:ReferenceTarget), " +
                    "+$($n - $script:ReferenceTarget)) — trim or split when you next touch it; " +
                    "-Strict makes this a failure")
            }
        }

        # Context-cost budget (estimated tokens), per tier.
        if ($isManifest) {
            $tokTarget = $script:SkillTokenTarget; $tokCeiling = $script:SkillTokenCeiling
            $label = 'SKILL.md'
        }
        elseif ($fm['tier'] -eq 'catalog') {
            $tokTarget = $script:CatalogTokenTarget; $tokCeiling = $script:CatalogTokenCeiling
            $label = 'catalog doc'
        }
        else {
            $tokTarget = $script:RefTokenTarget; $tokCeiling = $script:RefTokenCeiling
            $label = "$($fm['tier']) doc"
        }
        $est = Get-EstimatedTokens $text
        if ($est -gt $tokCeiling) {
            Add-Issue $rel 'M6' ("$label is ~$est tokens (hard ceiling $tokCeiling, target $tokTarget) — " +
                "split it into focused documents or move lists into a catalog")
        }
        elseif ($est -gt $tokTarget) {
            Add-Advisory $rel 'M6' ("$label is ~$est tokens (target $tokTarget, +$($est - $tokTarget)) — " +
                "trim or split when you next touch it; -Strict makes this a failure")
        }
    }

    # M6: distilled copies have a hard character ceiling (they are embedded in
    # prompts).  Declared via x-role: distilled + source.
    if ($role -eq 'distilled' -and $text.Length -gt $script:DistilledCharCap) {
        Add-Issue $rel 'M6' ("distilled copy is $($text.Length) chars (hard ceiling $($script:DistilledCharCap)) — " +
            "compress it; it ships inside a model prompt")
    }

    # M7: links -------------------------------------------------------------
    if ($fm -and $role -ne 'distilled') {
        if ($isManifest -and -not $PathIsFile) { $script:Manifests[$f.DirectoryName] = $text }
        foreach ($link in @(Get-Links $lines)) {
            if ($link -match '^(https?://|mailto:|#|data:)') { continue }
            $target = ($link -split '#')[0]
            if (-not $target) { continue }
            $resolved = [System.IO.Path]::GetFullPath((Join-Path $f.DirectoryName $target))
            if (-not (Test-Path $resolved)) { Add-Issue $rel 'M7' "broken link: $link"; continue }
            if ($resolved -match '\.md$' -and $link -match '#(.+)$') {
                $rawAnchor = $Matches[1]
                $candidate = $rawAnchor
                try { $candidate = [System.Uri]::UnescapeDataString($rawAnchor) } catch { }
                $anchors = Get-AnchorsForFile $resolved
                if (-not $anchors.Contains($candidate.ToLowerInvariant()) -and
                    -not $anchors.Contains($rawAnchor.ToLowerInvariant())) {
                    Add-Issue $rel 'M7' "broken anchor: $link (no heading '#$rawAnchor' in $target)"
                }
            }
        }
        if ($isManifest) {
            foreach ($link in @(Get-Links $lines)) {
                if ($link -match '^(https?://|#|mailto:|data:)') { continue }
                $target = ($link -split '#')[0]
                if (-not $target) { continue }
                $t = Get-Content (Join-Path $f.DirectoryName $target) -TotalCount 30 -ErrorAction SilentlyContinue
                $tfm = if ($t) { Get-Frontmatter ($t -join "`n") } else { $null }
                if ($tfm -and $tfm['x-role'] -eq 'index') { Add-Issue $rel 'M7' 'SKILL.md links to an index document (P6: index must not sit on the critical path)' }
            }
        }
    }

    # M8: callout emoji + warning uniqueness --------------------------------
    if ($fm -and $role -ne 'distilled') {
        foreach ($c in @(Get-Callouts $lines)) {
            if ($c.Text -match $EmojiRe) { Add-Issue $rel 'M8' "emoji in $($c.Kind) callout (line $($c.LineNo))" }
        }
    }
    if ($isManifest) {
        $inSec5 = $false
        foreach ($line in $lines) {
            if ($line -match '^##\s') { $inSec5 = $line -match 'Critical Warnings' }
            if ($inSec5 -and $line -match '^>\s*\*\*Warning:\*\*\s*(.+)$') {
                $norm = ($Matches[1] -replace '[^a-zA-Z0-9 ]', '').ToLowerInvariant()
                if ($norm.Length -ge 25) {
                    for ($i = 0; $i -le $norm.Length - 25; $i++) { [void]$warningWindows.Add($norm.Substring($i, 25)) }
                }
            }
        }
    }

    # M11: SKILL.md and distilled copies describe the installed product only (P8).
    # Development-mode material (checkout wrappers, dev ports, dev-mode reference)
    # belongs in repository docs, not in the agent-facing skill.
    if ($isManifest -or $role -eq 'distilled') {
        $devModeRe = '(?i)(\bb4w\.(?:sh|ps1)\b|development-mode(?:\.md)?|\b8282\b|\bsource[- ]checkout\b)'
        foreach ($line in $lines) {
            if ($line -match $devModeRe) {
                Add-Issue $rel 'M11' ("development-mode content ('$($Matches[0])') — SKILL.md and distilled " +
                    "copies describe the installed product only (P8); move developer workflow to docs/")
                break
            }
        }
    }
}

# M7 discovery pass: every references/*.md must be linked directly from its skill's
# SKILL.md; a doc reachable only through another reference is invisible to the
# runtime reference index (which parses SKILL.md links only).
foreach ($skillDir in $script:Manifests.Keys) {
    $refDir = Join-Path $skillDir 'references'
    if (-not (Test-Path -LiteralPath $refDir -PathType Container)) { continue }
    $manifestText = $script:Manifests[$skillDir]
    foreach ($rf in @(Get-ChildItem -LiteralPath $refDir -Filter *.md | Sort-Object Name)) {
        if (-not $manifestText.Contains($rf.Name)) {
            $relRef = $rf.FullName.Substring($rootForRel.Length)
            Add-Advisory $relRef 'M7' ("reference doc not linked from SKILL.md — hidden from the runtime " +
                "reference index (SKILL.md links only); link it from the Reference Map")
        }
    }
}

# M10 (P2, advisory): identical prose lines (>= 60 chars) across documents.
# Skips code, tables, callouts, headings, link-only list items, frontmatter and
# x-role: distilled/index documents (sanctioned copies/indexes).  Advisory only —
# paraphrased duplication still needs human review (H2).
$proseMap = @{}
foreach ($f in $files) {
    $rel = if ($PathIsFile) { [System.IO.Path]::GetFileName($f.FullName) } else { $f.FullName.Substring($rootForRel.Length) }
    $rawText = [System.IO.File]::ReadAllText($f.FullName)
    $rfm = Get-Frontmatter $rawText
    if ($rfm -and $rfm['x-role'] -in @('distilled', 'index')) { continue }
    $inCode = $false; $inFm = $false; $lineNo = 0
    foreach ($line in (Get-Content -LiteralPath $f.FullName)) {
        $lineNo++
        if ($lineNo -eq 1 -and $line -match '^---\s*$') { $inFm = $true; continue }
        if ($inFm) { if ($line -match '^---\s*$') { $inFm = $false }; continue }
        if ($line -match '^```') { $inCode = -not $inCode; continue }
        if ($inCode) { continue }
        $s = ($line.Trim() -replace '\s+', ' ')
        if ($s.Length -lt 60) { continue }
        if ($s -match '^[|>]') { continue }
        if ($s -match '^[-*]\s*\[') { continue }
        if ($s -match '^#{1,6}\s') { continue }
        $k = $s.ToLowerInvariant()
        if (-not $proseMap.ContainsKey($k)) { $proseMap[$k] = [System.Collections.Generic.List[object]]::new() }
        $proseMap[$k].Add([pscustomobject]@{ Rel = $rel; Line = $lineNo; Text = $s })
    }
}
foreach ($k in $proseMap.Keys) {
    $entries = $proseMap[$k]
    $filesHit = @($entries | ForEach-Object { $_.Rel } | Select-Object -Unique)
    if ($filesHit.Count -gt 1) {
        $first = $entries[0]
        $others = (@($filesHit | Where-Object { $_ -ne $first.Rel } | Select-Object -First 3)) -join ', '
        $snippet = $first.Text
        if ($snippet.Length -gt 90) { $snippet = $snippet.Substring(0, 90) + '...' }
        Add-Advisory $first.Rel 'M10' ("duplicated prose wording (also in $others): `"$snippet`" — " +
            "keep the fact in one canonical file (P2)")
    }
}

# second pass: warning text must not recur outside the SKILL.md section 5 that owns it
if ($warningWindows.Count -gt 0) {
    foreach ($f in $files) {
        $rel = $f.FullName.Substring($Path.Length + 1)
        if ([System.IO.Path]::GetFileName($f.FullName) -eq 'SKILL.md') { continue }
        $lines = Get-Content $f.FullName
        $inCode = $false
        for ($i = 0; $i -lt $lines.Count; $i++) {
            if ($lines[$i] -match '^```') { $inCode = -not $inCode; continue }
            if ($inCode) { continue }
            if ($lines[$i] -match '^>\s*\*\*(Warning|Note|Tip):\*\*\s*(.+)$') {
                # one-line pointers back to a SKILL.md section 5 are the sanctioned form (P5)
                if ($lines[$i] -match '\[[^\]]*\]\([^)]*SKILL\.md[^)]*\)') { continue }
                $norm = ($Matches[2] -replace '[^a-zA-Z0-9 ]', '').ToLowerInvariant()
                if ($norm.Length -ge 25) {
                    for ($j = 0; $j -le $norm.Length - 25; $j++) {
                        if ($warningWindows.Contains($norm.Substring($j, 25))) {
                            Add-Issue $rel 'M8' "warning text duplicates SKILL.md section 5 (line $($i + 1)) — link back instead"
                            break
                        }
                    }
                }
            }
        }
    }
}

# --- report ----------------------------------------------------------------

# -Strict promotes advisories to failures (release gate / debt burn-down).
$failed = $issues.Count -gt 0 -or ($Strict -and $advisories.Count -gt 0)
$total = $files.Count
$summary = "checked $total files, $($issues.Count) issue(s)"
if ($advisories.Count -gt 0) { $summary += ", $($advisories.Count) advisory(ies)" }
if ($counts.Count -gt 0) {
    $byCheck = ($counts.GetEnumerator() | Sort-Object Name | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ', '
    $summary += " [$byCheck]"
}
Write-Host $summary
$issues | Sort-Object -Unique | ForEach-Object { Write-Host "  $_" }
$advisories | Sort-Object -Unique | ForEach-Object { Write-Host "  $_" -ForegroundColor DarkYellow }
if ($Strict -and $advisories.Count -gt 0) {
    Write-Host "  -Strict: $($advisories.Count) advisory(ies) counted as failure(s)." -ForegroundColor DarkYellow
}

if ($PassThru) {
    [pscustomobject]@{
        Files           = $total
        Issues          = $issues.Count
        ByCheck         = $counts
        Details         = @($issues | Sort-Object -Unique)
        Advisories      = $advisories.Count
        AdvisoryDetails = @($advisories | Sort-Object -Unique)
        Strict          = [bool]$Strict
    } | ConvertTo-Json -Depth 4
}

exit $(if ($failed) { 1 } else { 0 })
