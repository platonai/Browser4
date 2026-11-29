#!/usr/bin/env pwsh

# CROSS-PLATFORM: ps1-tests.yml runs this suite on ubuntu-latest.
# - No literal '\' or '/' separators: build paths with Join-Path.
# - No Windows-only env vars, no platform-specific executables.
# - The script under test is itself cross-platform for the same reason.

<#
.SYNOPSIS
    Tests for initialize_version.ps1, the generator behind Browser4.iss's
    version defines.

.DESCRIPTION
    The installer version has to track the version actually shipped, so the
    cases that matter are the version *sources* (pom.xml vs Cargo.toml vs an
    explicit -Version) and the split between the full version string and the
    numeric triple Inno Setup accepts.

    Run standalone:
        Invoke-Pester -Path cli/browser4-launcher/installer/initialize_version.tests.ps1
    Or via the repo gate:
        pwsh bin/test.ps1 ps
#>

BeforeAll {
    $script:ScriptUnderTest = Join-Path $PSScriptRoot 'initialize_version.ps1'

    if (-not (Test-Path -LiteralPath $script:ScriptUnderTest)) {
        throw "Script under test not found: $($script:ScriptUnderTest)"
    }

    # Every case pins -RepoRoot and -OutputPath, so nothing here can read the
    # real repository version or overwrite the real version.g.iss.
    function New-FakeRepo {
        param(
            [Parameter(Mandatory = $true)][string] $Root,
            [string] $PomVersion,
            [string] $CargoVersion
        )

        New-Item -ItemType Directory -Path $Root -Force | Out-Null

        if ($PomVersion) {
            # Mirrors the shape that broke a regex-based read: a parent version
            # appears before the project version.
            $pom = @"
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
    <modelVersion>4.0.0</modelVersion>
    <parent>
        <groupId>ai.platon</groupId>
        <artifactId>pulsar-parent</artifactId>
        <version>4.5.0</version>
    </parent>
    <groupId>ai.platon.pulsar</groupId>
    <artifactId>browser4</artifactId>
    <version>$PomVersion</version>
    <packaging>pom</packaging>
</project>
"@
            Set-Content -LiteralPath (Join-Path $Root 'pom.xml') -Value $pom -Encoding UTF8
        }

        if ($CargoVersion) {
            $cargoDir = Join-Path $Root 'cli/browser4-launcher'
            New-Item -ItemType Directory -Path $cargoDir -Force | Out-Null
            # A dependency version precedes [package] on purpose: a naive
            # whole-file match would pick 0.61 up instead of the package version.
            $cargo = @"
[workspace.dependencies]
windows-sys = { version = "0.61" }

[package]
name = "browser4-launcher"
version = "$CargoVersion"
edition = "2021"

[dependencies]
tray-icon = "0.27"
"@
            Set-Content -LiteralPath (Join-Path $cargoDir 'Cargo.toml') -Value $cargo -Encoding UTF8
        }
    }

    function Read-Define {
        param(
            [Parameter(Mandatory = $true)][string] $IncludePath,
            [Parameter(Mandatory = $true)][string] $Name
        )

        $line = Get-Content -LiteralPath $IncludePath |
            Where-Object { $_ -match "^#define\s+$Name\s+" }

        if (-not $line) { throw "Define $Name not found in $IncludePath" }

        return ($line -replace "^#define\s+$Name\s+", '').Trim().Trim('"')
    }
}

Describe 'initialize_version.ps1' {

    Context 'version resolution' {

        It 'reads the project version from pom.xml, not the parent version' {
            $repo = Join-Path $TestDrive 'pom-only'
            New-FakeRepo -Root $repo -PomVersion '4.17.0-SNAPSHOT'
            $include = Join-Path $TestDrive 'pom-only.g.iss'

            $result = & $script:ScriptUnderTest -RepoRoot $repo -OutputPath $include

            $result | Should -Be '4.17.0-SNAPSHOT'
            Read-Define -IncludePath $include -Name 'MyAppVersion' | Should -Be '4.17.0-SNAPSHOT'
        }

        It 'prefers pom.xml over Cargo.toml when both exist' {
            $repo = Join-Path $TestDrive 'both'
            New-FakeRepo -Root $repo -PomVersion '9.9.9' -CargoVersion '1.2.3'
            $include = Join-Path $TestDrive 'both.g.iss'

            $result = & $script:ScriptUnderTest -RepoRoot $repo -OutputPath $include

            $result | Should -Be '9.9.9'
        }

        It 'falls back to the launcher Cargo.toml package version when pom.xml is absent' {
            $repo = Join-Path $TestDrive 'cargo-only'
            New-FakeRepo -Root $repo -CargoVersion '4.18.1'
            $include = Join-Path $TestDrive 'cargo-only.g.iss'

            $result = & $script:ScriptUnderTest -RepoRoot $repo -OutputPath $include

            # Not 0.61 or 0.27 -- those are dependency versions in the fixture.
            $result | Should -Be '4.18.1'
        }

        It 'lets an explicit -Version override every file source' {
            $repo = Join-Path $TestDrive 'override'
            New-FakeRepo -Root $repo -PomVersion '4.17.0-SNAPSHOT' -CargoVersion '1.2.3'
            $include = Join-Path $TestDrive 'override.g.iss'

            $result = & $script:ScriptUnderTest -Version '5.0.0' -RepoRoot $repo -OutputPath $include

            $result | Should -Be '5.0.0'
            Read-Define -IncludePath $include -Name 'MyAppVersion' | Should -Be '5.0.0'
        }
    }

    Context 'AppVersion normalisation' {

        It 'strips a -SNAPSHOT suffix for the numeric define only' {
            $repo = Join-Path $TestDrive 'snapshot'
            New-FakeRepo -Root $repo -PomVersion '4.17.0-SNAPSHOT'
            $include = Join-Path $TestDrive 'snapshot.g.iss'

            & $script:ScriptUnderTest -RepoRoot $repo -OutputPath $include | Out-Null

            # Inno Setup rejects a non-numeric AppVersion, but the full string is
            # still what the output file name and the registry value use.
            Read-Define -IncludePath $include -Name 'MyAppVersionNumeric' | Should -Be '4.17.0'
            Read-Define -IncludePath $include -Name 'MyAppVersion' | Should -Be '4.17.0-SNAPSHOT'
        }

        It 'keeps a release candidate suffix out of the numeric define' {
            $repo = Join-Path $TestDrive 'rc'
            New-FakeRepo -Root $repo -PomVersion '4.17.0-rc.1'
            $include = Join-Path $TestDrive 'rc.g.iss'

            & $script:ScriptUnderTest -RepoRoot $repo -OutputPath $include | Out-Null

            Read-Define -IncludePath $include -Name 'MyAppVersionNumeric' | Should -Be '4.17.0'
            Read-Define -IncludePath $include -Name 'MyAppVersion' | Should -Be '4.17.0-rc.1'
        }

        It 'accepts a plain three-part version unchanged' {
            $repo = Join-Path $TestDrive 'plain'
            New-FakeRepo -Root $repo -PomVersion '4.17.0'
            $include = Join-Path $TestDrive 'plain.g.iss'

            & $script:ScriptUnderTest -RepoRoot $repo -OutputPath $include | Out-Null

            Read-Define -IncludePath $include -Name 'MyAppVersionNumeric' | Should -Be '4.17.0'
        }
    }

    Context 'failure modes' {

        It 'rejects a version that is not MAJOR.MINOR.PATCH' {
            $repo = Join-Path $TestDrive 'bad-version'
            New-FakeRepo -Root $repo -PomVersion 'latest'

            { & $script:ScriptUnderTest -RepoRoot $repo -OutputPath (Join-Path $TestDrive 'bad.g.iss') } |
                Should -Throw
        }

        It 'fails loudly instead of inventing a version when no source exists' {
            $empty = Join-Path $TestDrive 'empty-repo'
            New-Item -ItemType Directory -Path $empty -Force | Out-Null

            { & $script:ScriptUnderTest -RepoRoot $empty -OutputPath (Join-Path $TestDrive 'none.g.iss') } |
                Should -Throw
        }

        It 'writes nothing when the version is invalid' {
            $repo = Join-Path $TestDrive 'no-write'
            New-FakeRepo -Root $repo -PomVersion 'not-a-version'
            $include = Join-Path $TestDrive 'no-write.g.iss'

            { & $script:ScriptUnderTest -RepoRoot $repo -OutputPath $include } | Should -Throw
            Test-Path -LiteralPath $include | Should -BeFalse
        }
    }

    Context 'output contract' {

        It 'emits only the version on the success stream' {
            $repo = Join-Path $TestDrive 'stdout'
            New-FakeRepo -Root $repo -PomVersion '4.17.0'
            $include = Join-Path $TestDrive 'stdout.g.iss'

            # Diagnostics go to [Console]::Error so CI callers can capture stdout
            # with `$v = & ./initialize_version.ps1`.
            $result = & $script:ScriptUnderTest -RepoRoot $repo -OutputPath $include

            @($result).Count | Should -Be 1
            @($result)[0] | Should -Be '4.17.0'
        }

        It 'creates the output directory when it is missing' {
            $repo = Join-Path $TestDrive 'nested'
            New-FakeRepo -Root $repo -PomVersion '4.17.0'
            $include = Join-Path $TestDrive 'nested/a/b/version.g.iss'

            & $script:ScriptUnderTest -RepoRoot $repo -OutputPath $include | Out-Null

            Test-Path -LiteralPath $include | Should -BeTrue
        }

        It 'marks the generated file as generated, so nobody edits it by hand' {
            $repo = Join-Path $TestDrive 'marker'
            New-FakeRepo -Root $repo -PomVersion '4.17.0'
            $include = Join-Path $TestDrive 'marker.g.iss'

            & $script:ScriptUnderTest -RepoRoot $repo -OutputPath $include | Out-Null

            (Get-Content -LiteralPath $include -Raw) | Should -Match 'do not edit'
        }
    }
}
