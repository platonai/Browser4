#!/usr/bin/env pwsh
<#
.SYNOPSIS
    Generates the Inno Setup version include consumed by Browser4.iss.

.DESCRIPTION
    Resolves the product version and writes version.g.iss next to Browser4.iss,
    so the installer version can never drift from the version actually shipped.

    Resolution order:
      1. -Version parameter (CI passes the release tag here, e.g. "4.17.0")
      2. <version> of the root pom.xml project element (not the parent POM)
      3. [package] version of cli/browser4-launcher/Cargo.toml

    Inno Setup's AppVersion must look like MAJOR.MINOR.PATCH, but the Maven
    version carries a "-SNAPSHOT" suffix during development. The script therefore
    emits two defines:
      MyAppVersion         full version, used for the output filename
      MyAppVersionNumeric  leading numeric triple, used for AppVersion

    This script is intentionally ASCII-only: a BOM-less UTF-8 file with non-ASCII
    characters is decoded with the ANSI code page by Windows PowerShell 5.1, which
    is how build-runtime-bundle.ps1 broke before (see AGENTS.md).

.PARAMETER Version
    Explicit version override. Takes precedence over pom.xml and Cargo.toml.

.PARAMETER RepoRoot
    Repository root used to locate pom.xml / Cargo.toml. Defaults to three
    directories above this script (cli/browser4-launcher/installer).

.PARAMETER OutputPath
    Path of the generated ISPP include. Defaults to version.g.iss next to this
    script.

.EXAMPLE
    pwsh cli/browser4-launcher/installer/initialize_version.ps1
    4.17.0-SNAPSHOT

.EXAMPLE
    pwsh cli/browser4-launcher/installer/initialize_version.ps1 -Version 4.17.0
    4.17.0

.OUTPUTS
    The resolved full version string, on stdout. All diagnostics go to the host
    stream so `$v = & ./initialize_version.ps1` captures only the version.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $false)]
    [string] $Version,

    [Parameter(Mandatory = $false)]
    [string] $RepoRoot,

    [Parameter(Mandatory = $false)]
    [string] $OutputPath
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# $PSScriptRoot is empty while parameters are being bound under Windows
# PowerShell 5.1, so the defaults are resolved here instead of in the param
# block. `-File` invocation (the CI path) hits exactly that case.
$scriptDirectory = $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($scriptDirectory)) {
    $scriptDirectory = Split-Path -Parent $MyInvocation.MyCommand.Path
}

if ([string]::IsNullOrWhiteSpace($RepoRoot)) {
    # Forward slashes on purpose: PowerShell's provider and .NET both accept them
    # on Windows, and '..\..\..' would be a single literal file name on Linux,
    # where ps1-tests.yml runs this suite.
    $RepoRoot = Join-Path $scriptDirectory '../../..'
}

if ([string]::IsNullOrWhiteSpace($OutputPath)) {
    $OutputPath = Join-Path $scriptDirectory 'version.g.iss'
}

# A version we are willing to stamp into a distributable installer: three numeric
# components, optional SemVer pre-release / build metadata.
$FullVersionPattern = '^\d+\.\d+\.\d+(?:[-+][0-9A-Za-z.\-]+)?$'

function Get-PomProjectVersion {
    <#
    .SYNOPSIS
        Reads <project><version> from a POM, ignoring the <parent> version.
    #>
    param(
        [Parameter(Mandatory = $true)]
        [string] $Path
    )

    if (-not (Test-Path -LiteralPath $Path)) {
        throw "POM not found: $Path"
    }

    [xml] $pom = Get-Content -LiteralPath $Path -Raw
    $namespace = $pom.DocumentElement.NamespaceURI
    $manager = New-Object System.Xml.XmlNamespaceManager($pom.NameTable)
    if (-not [string]::IsNullOrWhiteSpace($namespace)) {
        $manager.AddNamespace('m', $namespace)
        $node = $pom.SelectSingleNode('/m:project/m:version', $manager)
    }
    else {
        $node = $pom.SelectSingleNode('/project/version')
    }

    if ($null -eq $node -or [string]::IsNullOrWhiteSpace($node.InnerText)) {
        throw "No <project><version> found in $Path"
    }

    return $node.InnerText.Trim()
}

function Get-CargoPackageVersion {
    <#
    .SYNOPSIS
        Reads [package] version from a Cargo.toml, ignoring dependency versions.
    #>
    param(
        [Parameter(Mandatory = $true)]
        [string] $Path
    )

    if (-not (Test-Path -LiteralPath $Path)) {
        throw "Cargo.toml not found: $Path"
    }

    $inPackageSection = $false
    foreach ($line in (Get-Content -LiteralPath $Path -Encoding UTF8)) {
        $trimmed = $line.Trim()

        if ($trimmed -match '^\[(?<section>[^\]]+)\]$') {
            $inPackageSection = ($Matches['section'].Trim() -eq 'package')
            continue
        }

        if (-not $inPackageSection) { continue }

        if ($trimmed -match '^version\s*=\s*"(?<version>[^"]+)"') {
            return $Matches['version'].Trim()
        }
    }

    throw "No [package] version found in $Path"
}

function ConvertTo-NumericVersion {
    <#
    .SYNOPSIS
        Strips pre-release / build metadata so Inno Setup accepts the value.
    #>
    param(
        [Parameter(Mandatory = $true)]
        [string] $FullVersion
    )

    $match = [regex]::Match($FullVersion, '^\d+\.\d+\.\d+')
    if (-not $match.Success) {
        throw "Version '$FullVersion' cannot be used as an Inno Setup AppVersion; expected a leading MAJOR.MINOR.PATCH."
    }

    return $match.Value
}

# --- Resolve ------------------------------------------------------------------

$resolvedVersion = $Version
$resolvedFrom = '-Version parameter'

if ([string]::IsNullOrWhiteSpace($resolvedVersion)) {
    $pomPath = Join-Path $RepoRoot 'pom.xml'
    $cargoPath = Join-Path $RepoRoot 'cli/browser4-launcher/Cargo.toml'

    if (Test-Path -LiteralPath $pomPath) {
        $resolvedVersion = Get-PomProjectVersion -Path $pomPath
        $resolvedFrom = $pomPath
    }
    elseif (Test-Path -LiteralPath $cargoPath) {
        $resolvedVersion = Get-CargoPackageVersion -Path $cargoPath
        $resolvedFrom = $cargoPath
    }
    else {
        throw "Cannot resolve a version: neither '$pomPath' nor '$cargoPath' exists. Pass -Version explicitly."
    }
}

$resolvedVersion = $resolvedVersion.Trim()

if ($resolvedVersion -notmatch $FullVersionPattern) {
    throw "Resolved version '$resolvedVersion' (from $resolvedFrom) is not a valid version; expected MAJOR.MINOR.PATCH with an optional -suffix."
}

$numericVersion = ConvertTo-NumericVersion -FullVersion $resolvedVersion

# --- Emit ---------------------------------------------------------------------

$sourceLabel = if ($resolvedFrom -eq '-Version parameter') {
    'the -Version parameter'
}
else {
    # Canonical path, so the generated file does not embed "..\..\.." segments.
    (Resolve-Path -LiteralPath $resolvedFrom).Path
}

$content = @(
    '; Generated by initialize_version.ps1 -- do not edit, do not commit.'
    "; Source: $sourceLabel"
    "#define MyAppVersion `"$resolvedVersion`""
    "#define MyAppVersionNumeric `"$numericVersion`""
    ''
) -join "`r`n"

$outputDirectory = Split-Path -Parent $OutputPath
if (-not [string]::IsNullOrWhiteSpace($outputDirectory) -and -not (Test-Path -LiteralPath $outputDirectory)) {
    New-Item -ItemType Directory -Path $outputDirectory -Force | Out-Null
}

# ASCII: every value above is ASCII by construction and the file must stay
# readable by Windows PowerShell 5.1 regardless of the console code page.
Set-Content -LiteralPath $OutputPath -Value $content -Encoding ASCII -NoNewline

# Diagnostics go to stderr, not the host stream: `pwsh -File` gives the child the
# parent's stdout, so Write-Host output would be captured along with the version
# and break `$v = & ./initialize_version.ps1` for CI callers.
[Console]::Error.WriteLine("Version:      $resolvedVersion ($sourceLabel)")
[Console]::Error.WriteLine("AppVersion:   $numericVersion")
[Console]::Error.WriteLine("Wrote:        $OutputPath")

# Only the version reaches stdout.
Write-Output $resolvedVersion
