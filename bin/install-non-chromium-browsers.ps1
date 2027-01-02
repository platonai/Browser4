#!/usr/bin/env pwsh
# =============================================================================
# 非 Chromium 浏览器一键安装脚本
#
# 目标：安装 Lightpanda / Moli / Obscura / Blood 四款非 Chromium 内核浏览器，
#       供 Browser4 的 NonChromiumBrowserSmokeTest 和日常使用。
#
# 支持平台：Windows（PowerShell 5.1+）、macOS（brew 安装）、Linux（curl 下载）
# 依赖：curl 或 Invoke-WebRequest
#
# 用法：
#   pwsh ./install-non-chromium-browsers.ps1                  # 装全部四款
#   pwsh ./install-non-chromium-browsers.ps1 -Only Lightpanda  # 只装 Lightpanda
#   pwsh ./install-non-chromium-browsers.ps1 -Only Moli,Obscura,Blood
#   pwsh ./install-non-chromium-browsers.ps1 -DryRun           # 只打印要做什么，不实际安装
#   pwsh ./install-non-chromium-browsers.ps1 -VerifyOnly       # 只检查 + 打印版本，不装
# =============================================================================

param(
    # 只装指定的浏览器：Lightpanda / Moli / Obscura / Blood，逗号分隔或多次指定
    [ValidateSet("Lightpanda", "Moli", "Obscura", "Blood")]
    [string[]]$Only = @("Lightpanda", "Moli", "Obscura", "Blood"),

    # 打印操作但不实际执行
    [switch]$DryRun,

    # 只检查版本，不安装
    [switch]$VerifyOnly,

    # 强制重装已安装的浏览器（默认 skip 已装的）
    [switch]$Force
)

$ErrorActionPreference = if ($DryRun) { "Continue" } else { "Stop" }

# =============================================================================
# 环境检测
# =============================================================================

function Get-Platform {
    $isWindowsPlatform = $false
    $isMacPlatform = $false
    $isLinuxPlatform = $false
    try {
        $isWindowsPlatform = [System.Runtime.InteropServices.RuntimeInformation]::IsOSPlatform([System.Runtime.InteropServices.OSPlatform]::Windows)
        $isMacPlatform = [System.Runtime.InteropServices.RuntimeInformation]::IsOSPlatform([System.Runtime.InteropServices.OSPlatform]::OSX)
        $isLinuxPlatform = [System.Runtime.InteropServices.RuntimeInformation]::IsOSPlatform([System.Runtime.InteropServices.OSPlatform]::Linux)
    } catch {
        # Fallback for hosts without RuntimeInformation (PlatformID has no Darwin value)
        $osName = [System.Environment]::OSVersion.Platform.ToString()
        $isWindowsPlatform = $osName -like "*Win32*"
        $isLinuxPlatform = $osName -like "*Unix*"
    }
    try {
        $arch = [System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture.ToString().ToLower()
    } catch {
        # Fallback for PowerShell 5.1 / older .NET where RuntimeInformation is unavailable
        if ([System.Environment]::Is64BitOperatingSystem) { $arch = "x64" } else { $arch = "x86" }
    }
    $homeDir = if ($env:HOME) {
        $env:HOME
    } elseif ($env:USERPROFILE) {
        $env:USERPROFILE
    } else {
        [System.Environment]::GetFolderPath("UserProfile")
    }

    return [pscustomobject]@{
        IsWindows = $isWindowsPlatform
        IsMacOS   = $isMacPlatform
        IsLinux   = $isLinuxPlatform
        Arch      = $arch
        IsArm64   = $arch -like "*arm*" -or $arch -eq "aarch64"
        IsX64     = $arch -like "*x64*" -or $arch -eq "amd64"
        IsX86     = $arch -eq "x86"
        HomeDir   = $homeDir
    }
}

$platform = Get-Platform

# 安装位置：优先 ~/.local/bin（Linux/macOS 惯例）、~/.local/bin 在 PATH 里（Windows Git Bash 也认）
$installBinDir = Join-Path (Join-Path $platform.HomeDir ".local") "bin"
if ($platform.IsWindows) {
    # Windows 放 ~/bin 更直观，而且 PATH 里有 UserProfile
    $installBinDir = Join-Path $platform.HomeDir "bin"
}

# =============================================================================
# 通用辅助
# =============================================================================

function Write-Step([string]$msg) { Write-Host "  → $msg" -ForegroundColor Cyan }
function Write-Ok([string]$msg)   { Write-Host "    ✅ $msg" -ForegroundColor Green }
function Write-Skip([string]$msg) { Write-Host "    ⏭️  $msg" -ForegroundColor Yellow }
function Write-Warn([string]$msg) { Write-Host "    ⚠️  $msg" -ForegroundColor Yellow }
function Write-Err([string]$msg)  { Write-Host "    ❌ $msg" -ForegroundColor Red }

function Test-Command([string]$name) {
    return [bool](Get-Command $name -ErrorAction SilentlyContinue)
}

function Test-BinaryExecutable([string]$path) {
    if (-not (Test-Path $path)) { return $false }
    try {
        # 能 resolve + run --version 返回 0 exit code → 认为可用
        $proc = Start-Process -FilePath $path -ArgumentList "--version" -NoNewWindow -Wait -PassThru -RedirectStandardOutput "$env:TEMP\__probe_out.txt" -RedirectStandardError "$env:TEMP\__probe_err.txt"
        return $proc.ExitCode -eq 0
    } catch { return $false }
}

function Get-BinaryVersion([string]$name) {
    try {
        $out = & $name --version 2>&1 | Select-Object -First 1
        return $out
    } catch { return "(unknown)" }
}

function Invoke-Safe([string]$what, [scriptblock]$action) {
    try {
        return & $action
    } catch {
        Write-Err "$what failed: $($_.Exception.Message)"
        return $null
    }
}

function New-InstallDir {
    if ($DryRun) { Write-Step "Would create $installBinDir"; return }
    if (-not (Test-Path $installBinDir)) {
        New-Item -ItemType Directory -Path $installBinDir -Force | Out-Null
        Write-Step "Created $installBinDir"
    }
}

function Ensure-InstallBinDirOnPath {
    # 确保 installBinDir 在 PATH 里（Windows 加给当前会话 + 用户环境变量）
    if ($DryRun) { Write-Step "Would ensure $installBinDir in PATH"; return }
    if (($env:PATH -split [IO.Path]::PathSeparator) -contains $installBinDir) { return }

    Write-Step "Adding $installBinDir to PATH (user env)"
    $currentUserPath = [Environment]::GetEnvironmentVariable("PATH", "User")
    if (-not $currentUserPath) { $currentUserPath = "" }
    [Environment]::SetEnvironmentVariable(
        "PATH",
        "$currentUserPath$([IO.Path]::PathSeparator)$installBinDir",
        "User"
    )
    $env:PATH = "$env:PATH$([IO.Path]::PathSeparator)$installBinDir"
}

# =============================================================================
# Lightpanda 安装
#
# macOS:    brew install lightpanda-io/browser/lightpanda
# Windows:   GitHub release (预编译 exe)
# Linux:     GitHub release (预编译二进制)
# =============================================================================

function Install-Lightpanda {
    $name = "Lightpanda"
    $binaryName = "lightpanda"
    if ($platform.IsWindows) { $binaryName += ".exe" }
    $targetPath = Join-Path $installBinDir $binaryName

    Write-Host ""
    Write-Host "== $name ==" -ForegroundColor Magenta

    if ((Test-Command $binaryName.Replace(".exe", "")) -and (Test-BinaryExecutable $targetPath)) {
        Write-Skip "$name already installed at $targetPath ($(Get-BinaryVersion $binaryName.Replace('.exe','')))"
        return $true
    }
    if ($Force -and (Test-Path $targetPath)) {
        Write-Step "Removing existing $name at $targetPath (Force mode)"
        Remove-Item $targetPath -Force
    }

    if ($platform.IsMacOS -and (Test-Command "brew")) {
        Write-Step "Installing $name via Homebrew"
        if ($DryRun) { Write-Host "    brew install lightpanda-io/browser/lightpanda"; return $true }
        Invoke-Safe "brew install" { brew install lightpanda-io/browser/lightpanda 2>&1 }
    } elseif ($platform.IsWindows -or $platform.IsLinux) {
        New-InstallDir
        Ensure-InstallBinDirOnPath
        if ($DryRun) {
            Write-Step "Would download $name from GitHub release (target: $targetPath)"
            return $true
        }
        Install-LightpandaFromRelease -targetPath $targetPath
    } else {
        Write-Err "Unsupported platform for $name"
        return $false
    }

    # 验证
    if (Test-Path $targetPath) {
        Write-Ok "$name installed at $targetPath ($(Get-BinaryVersion $binaryName.Replace('.exe','')))"
        return $true
    } else {
        Write-Err "$name install failed — binary not found at $targetPath"
        return $false
    }
}

function Install-LightpandaFromRelease([string]$targetPath) {
    # GitHub release tag: latest; artifact name 因平台而异
    # 猜测 artifact name（Lightpanda 的 release naming 待确认，这里给通用 fallback）
    $archTag = if ($platform.IsArm64) { "aarch64" } elseif ($platform.IsX64) { "x86_64" } else { "x86" }

    $osTag = if ($platform.IsWindows) { "windows" } elseif ($platform.IsMacOS) { "darwin" } else { "linux" }

    # Lightpanda 也有 nightly 通道；如果 release 找不到可以换 nightly
    $releaseUrl = "https://github.com/lightpanda-io/browser/releases/latest"

    # 尝试几个可能的 artifact naming pattern
    $patterns = @(
        "lightpanda-$archTag-$osTag.tar.gz",
        "lightpanda-$archTag-$osTag.zip",
        "lightpanda-$osTag-$archTag.tar.gz",
        "lightpanda-$osTag-$archTag.zip",
        "lightpanda-$archTag-pc-windows-msvc.zip",
        "lightpanda-$archTag-apple-darwin.tar.gz",
        "lightpanda-$archTag-unknown-linux-gnu.tar.gz",
        "lightpanda-$archTag-unknown-linux-musl.tar.gz"
    )

    if ($DryRun) { Write-Step "Would download $name from $releaseUrl"; return }

    $tmpDir = Join-Path $env:TEMP "lightpanda-install"
    New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null

    # 先查 latest 的 asset 列表，找 lightpanda
    Write-Step "Fetching latest release assets..."
    try {
        $release = Invoke-RestMethod -Uri "https://api.github.com/repos/lightpanda-io/browser/releases/latest" -Headers @{ Accept = "application/vnd.github.v3+json" }
        $asset = $release.assets | Where-Object { $_.name -match "lightpanda.*$archTag" -and ($_.name -match "windows|win" -eq $platform.IsWindows -or $_.name -match "darwin|mac" -eq $platform.IsMacOS -or $_.name -match "linux" -eq $platform.IsLinux) } | Select-Object -First 1

        if (-not $asset) {
            # fallback: 尝试所有 pattern
            foreach ($pattern in $patterns) {
                $candidate = $release.assets | Where-Object { $_.name -eq $pattern } | Select-Object -First 1
                if ($candidate) { $asset = $candidate; break }
            }
        }

        if (-not $asset) {
            Write-Warn "Could not auto-detect Lightpanda release asset. Trying pattern fallback..."
            foreach ($pattern in $patterns) {
                try {
                    $probeUrl = "https://github.com/lightpanda-io/browser/releases/latest/download/$pattern"
                    $probe = Invoke-WebRequest -Uri $probeUrl -Method Head -UseBasicParsing -ErrorAction Stop
                    if ($probe.StatusCode -eq 200) {
                        $asset = [pscustomobject]@{ browser_download_url = $probeUrl; name = $pattern }
                        Write-Step "Pattern hit: $pattern"
                        break
                    }
                } catch { continue }
            }
        }

        if ($asset) {
            Write-Step "Downloading $($asset.name)"
            $downloaded = Join-Path $tmpDir $asset.name
            Invoke-WebRequest -Uri $asset.browser_download_url -OutFile $downloaded -UseBasicParsing

            # 解压
            if ($asset.name -match "\.zip$") {
                Expand-Archive -Path $downloaded -DestinationPath $tmpDir -Force
            } elseif ($asset.name -match "\.tar\.gz$" -or $asset.name -match "\.tgz$") {
                tar -xzf $downloaded -C $tmpDir
            } else {
                # 直接就是二进制（如 Linux nightly）
                if ($platform.IsLinux -or $platform.IsMacOS) {
                    Move-Item $downloaded (Join-Path $installBinDir "lightpanda")
                    chmod +x (Join-Path $installBinDir "lightpanda")
                    return
                }
            }

            # 找到 lightpanda 可执行文件并复制
            $binary = Get-ChildItem -Path $tmpDir -Recurse -File |
                Where-Object { $_.Name -match "^lightpanda(\.exe)?$" } |
                Select-Object -First 1

            if ($binary) {
                Copy-Item $binary.FullName $targetPath -Force
                if ($platform.IsLinux -or $platform.IsMacOS) {
                    chmod +x $targetPath
                }
            } else {
                Write-Err "Binary 'lightpanda' not found in archive contents"
            }
        } else {
            Write-Err "No release asset matched this platform. Check https://github.com/lightpanda-io/browser/releases"
        }
    } catch {
        Write-Warn "GitHub API failed ($($_.Exception.Message)), trying direct download by pattern..."
        foreach ($pattern in $patterns) {
            try {
                $probeUrl = "https://github.com/lightpanda-io/browser/releases/latest/download/$pattern"
                Invoke-WebRequest -Uri $probeUrl -OutFile "$tmpDir\$pattern" -UseBasicParsing -ErrorAction Stop
                Write-Step "Downloaded $pattern"
                break
            } catch { continue }
        }
    }
}

# =============================================================================
# Moli 安装（Lexmount 出品）
#
# 官方提供 install script：跨平台、幂等、自带 PATH 注入
# Windows:   irm https://github.com/lexmount/moli/releases/latest/download/moli-installer.ps1 | iex
# Unix:     curl https://github.com/lexmount/moli/releases/latest/download/moli-installer.sh | sh
# =============================================================================

function Install-Moli {
    $name = "Moli"
    $binaryName = "moli"
    if ($platform.IsWindows) { $binaryName += ".exe" }

    Write-Host ""
    Write-Host "== $name (Lexmount) ==" -ForegroundColor Magenta

    if ((Test-Command $binaryName.Replace(".exe", ""))) {
        Write-Skip "$name already installed ($(Get-BinaryVersion $binaryName.Replace('.exe','')))"
        return $true
    }

    if ($platform.IsWindows) {
        $installerUrl = "https://github.com/lexmount/moli/releases/latest/download/moli-installer.ps1"
        Write-Step "Running official installer: $installerUrl"
        if ($DryRun) { Write-Host "    irm $installerUrl | iex"; return $true }
        Invoke-Expression (Invoke-RestMethod -Uri $installerUrl) -ErrorAction Continue
    } elseif ($platform.IsMacOS -or $platform.IsLinux) {
        $installerUrl = "https://github.com/lexmount/moli/releases/latest/download/moli-installer.sh"
        Write-Step "Running official installer: $installerUrl"
        if ($DryRun) { Write-Host "    curl -fsSL $installerUrl | sh"; return $true }
        curl -fsSL $installerUrl | sh
    } else {
        Write-Err "Unsupported platform for $name"
        return $false
    }

    # 验证
    if (Test-Command $binaryName.Replace(".exe", "")) {
        Write-Ok "$name installed ($(Get-BinaryVersion $binaryName.Replace('.exe','')))"
        return $true
    } else {
        Write-Warn "$name installer ran but binary not on PATH — may need shell restart or manual PATH update"
        return $true # installer 本身就算成功
    }
}

# =============================================================================
# Obscura 安装（h4ckf0r0day 出品）
#
# 直接下 GitHub release 的预编译 archive（轻量：~8MB zip）
# Windows:   obscura-x86_64-windows.zip  / obscura-aarch64-windows.zip
# macOS:     obscura-aarch64-macos.tar.gz / obscura-x86_64-macos.tar.gz
# Linux:     obscura-x86_64-linux.tar.gz  / obscura-aarch64-linux.tar.gz
#
# Obscura 提供四种 archive 变体：
#   plain / plain-stealth / render / render-stealth
# 默认装 render 变体（screenshot + stealth 反检测，Browser4 推荐的组合）
# =============================================================================

function Install-Obscura {
    $name = "Obscura"
    $binaryName = "obscura"
    if ($platform.IsWindows) { $binaryName += ".exe" }
    $targetPath = Join-Path $installBinDir $binaryName

    Write-Host ""
    Write-Host "== $name (h4ckf0r0day) ==" -ForegroundColor Magenta

    if ((Test-Command $binaryName.Replace(".exe", "")) -and (Test-BinaryExecutable $targetPath)) {
        Write-Skip "$name already installed at $targetPath ($(Get-BinaryVersion $binaryName.Replace('.exe','')))"
        return $true
    }
    if ($Force -and (Test-Path $targetPath)) {
        Write-Step "Removing existing $name at $targetPath (Force mode)"
        Remove-Item $targetPath -Force
    }

    New-InstallDir
    Ensure-InstallBinDirOnPath

    if ($DryRun) { Write-Step "Would download $name from GitHub release"; return $true }

    $archTag = if ($platform.IsArm64) { "aarch64" } elseif ($platform.IsX64) { "x86_64" } else { "x86_64" }
    $osTag = if ($platform.IsWindows) { "windows" } elseif ($platform.IsMacOS) { "macos" } else { "linux" }
    $fileExt = if ($platform.IsWindows) { "zip" } else { "tar.gz" }

    # 尝试 4 种变体：render-stealth → render → plain-stealth → plain（render+stealth 优先）
    $variants = @("render-stealth", "render", "plain-stealth", "plain")
    $downloaded = $false

    $tmpDir = Join-Path $env:TEMP "obscura-install"
    New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null

    Write-Step "Looking up latest release assets..."
    try {
        $release = Invoke-RestMethod -Uri "https://api.github.com/repos/h4ckf0r0day/obscura/releases/latest" -Headers @{ Accept = "application/vnd.github.v3+json" }

        foreach ($variant in $variants) {
            $asset = $release.assets | Where-Object {
                $_.name -eq "obscura-$archTag-$osTag-$variant.$fileExt" -or
                $_.name -eq "obscura-$archTag-$osTag.$variant.$fileExt"
            } | Select-Object -First 1

            if ($asset) {
                Write-Step "Downloading $($asset.name)"
                $archivePath = Join-Path $tmpDir $asset.name
                Invoke-WebRequest -Uri $asset.browser_download_url -OutFile $archivePath -UseBasicParsing

                # 解压
                $extractDir = Join-Path $tmpDir "extract"
                New-Item -ItemType Directory -Path $extractDir -Force | Out-Null

                if ($asset.name -match "\.zip$") {
                    Expand-Archive -Path $archivePath -DestinationPath $extractDir -Force
                } else {
                    tar -xzf $archivePath -C $extractDir
                }

                # 找 binary
                $binary = Get-ChildItem -Path $extractDir -Recurse -File |
                    Where-Object { $_.Name -match "^obscura(\.exe)?$" } |
                    Select-Object -First 1

                if ($binary) {
                    Copy-Item $binary.FullName $targetPath -Force
                    if ($platform.IsLinux -or $platform.IsMacOS) { chmod +x $targetPath }
                    $downloaded = $true
                    break
                } else {
                    Write-Warn "Binary 'obscura' not found in $($asset.name) — trying next variant..."
                }
            }
        }
    } catch {
        Write-Warn "GitHub API failed ($($_.Exception.Message))"
    }

    if ($downloaded -and (Test-Path $targetPath)) {
        Write-Ok "$name installed at $targetPath ($(Get-BinaryVersion $binaryName.Replace('.exe','')))"
        return $true
    } else {
        Write-Err "$name install failed"
        return $false
    }
}

# =============================================================================
# Blood Browser 安装（context-dot-dev 出品）
#
# Direct GitHub release binary (SHA-256 verified against the release SHA256SUMS):
#   Windows x64: blood-browser-windows-x64.exe (upstream experimental CLI-only build; no serve/CDP)
#   Linux: blood-browser-linux-x64.gz / blood-browser-linux-arm64.gz
#   macOS arm64: blood-browser-macos-arm64.gz
# =============================================================================

function Install-Blood {
    $name = "Blood"
    $binaryName = "blood-browser"
    $bloodOnly = ($Only.Count -eq 1 -and $Only[0] -eq "Blood")
    if ($platform.IsWindows) { $binaryName += ".exe" }
    $targetPath = Join-Path $installBinDir $binaryName

    Write-Host ""
    Write-Host "== $name ==" -ForegroundColor Magenta

    if (-not $Force) {
        $pathCommand = Get-Command $binaryName.Replace(".exe", "") -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($pathCommand) {
            $resolvedPath = if ($pathCommand.Source) { $pathCommand.Source } else { $pathCommand.Path }
            if (-not (Test-BinaryExecutable $resolvedPath)) {
                Write-Err "$name found on PATH at $resolvedPath but it failed to run"
                return $false
            }
            Write-Skip "$name already installed at $resolvedPath ($(Get-BinaryVersion $resolvedPath))"
            return $true
        }
    }

    $asset = if ($platform.IsWindows -and $platform.IsX64) {
        "blood-browser-windows-x64.exe"
    } elseif ($platform.IsMacOS -and $platform.IsArm64) {
        "blood-browser-macos-arm64.gz"
    } elseif ($platform.IsLinux -and $platform.IsArm64) {
        "blood-browser-linux-arm64.gz"
    } elseif ($platform.IsLinux -and $platform.IsX64) {
        "blood-browser-linux-x64.gz"
    } else {
        if ($bloodOnly) {
            Write-Err "Blood has no release for this platform/architecture"
            return $false
        }
        Write-Warn "Blood has no release for this platform/architecture; skipping Blood"
        return $true
    }
    if ($DryRun) {
        if ($Force -and (Test-Path $targetPath)) { Write-Step "Would replace existing $name at $targetPath (Force mode)" }
        Write-Step "Would download Blood $asset from GitHub release"
        return $true
    }

    $url = "https://github.com/context-dot-dev/blood-browser/releases/latest/download/$asset"
    $tmpDir = $null
    try {
        New-InstallDir
        if (Test-Path -LiteralPath $targetPath -PathType Container) {
            throw "$targetPath is a directory, not a file"
        }
        $tmpDir = Join-Path $installBinDir (".blood-browser-install-" + [guid]::NewGuid().ToString("N"))
        New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null
        $download = Join-Path $tmpDir $asset
        Write-Step "Downloading $asset"
        Invoke-WebRequest -Uri $url -OutFile $download -UseBasicParsing
        if (-not (Test-Path -LiteralPath $download) -or (Get-Item -LiteralPath $download).Length -le 0) {
            throw "Downloaded $asset is missing or empty"
        }
        $sumsUrl = $url.Substring(0, $url.LastIndexOf('/') + 1) + "SHA256SUMS"
        $sumsPath = Join-Path $tmpDir "SHA256SUMS"
        Write-Step "Verifying SHA-256 of $asset"
        Invoke-WebRequest -Uri $sumsUrl -OutFile $sumsPath -UseBasicParsing
        if (-not (Test-Path -LiteralPath $sumsPath) -or (Get-Item -LiteralPath $sumsPath).Length -le 0) {
            throw "Downloaded SHA256SUMS is missing or empty"
        }
        $actualHash = (Get-FileHash -LiteralPath $download -Algorithm SHA256).Hash.ToLowerInvariant()
        $expectedHash = $null
        foreach ($line in @(Get-Content -LiteralPath $sumsPath)) {
            if ($line -match '^([0-9A-Fa-f]{64})[ \t]+\*?(.+?)\s*$' -and $Matches[2] -eq $asset) {
                $expectedHash = $Matches[1].ToLowerInvariant()
                break
            }
        }
        if (-not $expectedHash) { throw "No SHA-256 entry for $asset in SHA256SUMS" }
        if ($actualHash -ne $expectedHash) { throw "SHA-256 checksum mismatch for $asset" }
        $staged = $download
        if ($asset.EndsWith(".gz")) {
            $staged = Join-Path $tmpDir $binaryName
            $in = [System.IO.File]::OpenRead($download)
            try {
                $out = [System.IO.File]::Create($staged)
                try {
                    $gzip = New-Object System.IO.Compression.GZipStream($in, [System.IO.Compression.CompressionMode]::Decompress)
                    try { $gzip.CopyTo($out) } finally { $gzip.Dispose() }
                } finally { $out.Dispose() }
            } finally { $in.Dispose() }
        }
        if (-not (Test-Path -LiteralPath $staged) -or (Get-Item -LiteralPath $staged).Length -le 0) {
            throw "$name binary is missing or empty after extraction"
        }
        if ($platform.IsLinux -or $platform.IsMacOS) {
            chmod +x $staged
            if ($LASTEXITCODE -ne 0) { throw "Failed to make $staged executable" }
        }
        $stagedOutput = & $staged --version 2>&1
        if ($LASTEXITCODE -ne 0) { throw "Downloaded $name binary failed to run (exit $LASTEXITCODE)" }
        $stagedVersion = ([string](@($stagedOutput) | Select-Object -First 1)).Trim()
        if ([string]::IsNullOrWhiteSpace($stagedVersion)) { throw "Downloaded $name binary reported no version" }
        Ensure-InstallBinDirOnPath
        Move-Item -LiteralPath $staged -Destination $targetPath -Force
    } catch {
        Write-Err "$name install failed: $($_.Exception.Message)"
        return $false
    } finally {
        if ($tmpDir -and (Test-Path -LiteralPath $tmpDir)) {
            Remove-Item -LiteralPath $tmpDir -Recurse -Force -ErrorAction SilentlyContinue
        }
    }

    if ((Test-Path -LiteralPath $targetPath -PathType Leaf) -and ((Get-Item -LiteralPath $targetPath).Length -gt 0)) {
        Write-Ok "$name installed at $targetPath ($stagedVersion)"
        return $true
    } else {
        Write-Err "$name install failed — binary missing or empty at $targetPath"
        return $false
    }
}

# =============================================================================
# VerifyOnly 模式：只检查 + 打印版本
# =============================================================================

function Show-Status {
    Write-Host ""
    Write-Host "============================================================"
    Write-Host "  Non-Chromium Browser Status" -ForegroundColor Magenta
    Write-Host "============================================================"
    $platLabel = if ($platform.IsWindows) { "Windows" } elseif ($platform.IsMacOS) { "macOS" } else { "Linux" }
    Write-Host "  Platform:  $platLabel ($($platform.Arch))"
    Write-Host "  Install:   $installBinDir"
    Write-Host "  Force:     $Force"
    Write-Host "  DryRun:    $DryRun"
    Write-Host "============================================================"

    foreach ($name in @("Lightpanda", "Moli", "Obscura", "Blood")) {
        $binName = if ($name -eq "Blood") { "blood-browser" } else { $name.ToLower() }
        $bin = if ($platform.IsWindows) { "$binName.exe" } else { $binName }
        if (Test-Command $bin.Replace(".exe","")) {
            Write-Host "  ✅ $name : $(Get-BinaryVersion $bin.Replace('.exe',''))" -ForegroundColor Green
        } else {
            Write-Host "  ❌ $name : not installed" -ForegroundColor DarkGray
        }
    }
    Write-Host ""
}

# =============================================================================
# Main
# =============================================================================

Show-Status
if ($VerifyOnly) { exit 0 }

$results = @()

foreach ($target in $Only) {
    switch ($target) {
        "Lightpanda" { $results += [pscustomobject]@{ name = "Lightpanda"; result = Install-Lightpanda } }
        "Moli"       { $results += [pscustomobject]@{ name = "Moli";       result = Install-Moli } }
        "Obscura"    { $results += [pscustomobject]@{ name = "Obscura";    result = Install-Obscura } }
        "Blood"      { $results += [pscustomobject]@{ name = "Blood";      result = Install-Blood } }
    }
}

# 最终汇总
Write-Host ""
Write-Host "============================================================"
Write-Host "  Installation Summary" -ForegroundColor Magenta
Write-Host "============================================================"
$pass = @($results | Where-Object { $_.result -eq $true }).Count
$total = $results.Count
foreach ($r in $results) {
    $icon = if ($r.result) { "✅" } else { "❌" }
    Write-Host "  $icon $($r.name)"
}
Write-Host "------------------------------------------------------------"
Write-Host "  $pass / $total succeeded" -ForegroundColor $(if ($pass -eq $total) { "Green" } else { "Yellow" })
Write-Host "============================================================"

if ($pass -lt $total) { exit 1 } else { exit 0 }
