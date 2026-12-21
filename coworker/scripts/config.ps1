# ── Coworker configuration loader ─────────────────────────────────────────
# Dot-source this file to get all coworker utilities in scope.

$configDataPath = Join-Path $PSScriptRoot 'config.psd1'
$utilScriptPath = Join-Path $PSScriptRoot 'common\Util.ps1'
if (Test-Path -LiteralPath $utilScriptPath) {
    . $utilScriptPath
    Fix-Encoding-UTF8
}

if (-not (Test-Path $configDataPath)) {
    throw "Config data file not found: $configDataPath"
}

$script:configData = Import-PowerShellDataFile -Path $configDataPath

# Export the configured dsh permission mode before any agent process is
# started: dsh reads DSH_PERMISSION_MODE when it composes its profile.  Without
# it, headless runs fail closed on the first approval request, and the Windows
# workspace sandbox cannot repair its own ACLs.
if ($script:configData.ContainsKey('DSH_PERMISSION_MODE') -and $script:configData['DSH_PERMISSION_MODE']) {
    $env:DSH_PERMISSION_MODE = [string]$script:configData['DSH_PERMISSION_MODE']
}

# Scripts directory (used by Paths.ps1 for relative path resolution)
$script:__CoworkerScriptsRoot = $PSScriptRoot

# ── Shared datetime helper ─────────────────────────────────────────────────
# All coworker scripts MUST use this for timestamps written to file contents.
# Produces OffsetDateTime format: 2026-07-11T19:32:00+08:00
function Get-CoworkerTimestamp {
    [DateTimeOffset]::Now.ToString('yyyy-MM-ddTHH:mm:sszzz')
}

# ── Dot-source shared modules ─────────────────────────────────────────────
. (Join-Path $PSScriptRoot 'common\Paths.ps1')
. (Join-Path $PSScriptRoot 'common\Watchers.ps1')
. (Join-Path $PSScriptRoot 'common\Logging.ps1')
. (Join-Path $PSScriptRoot 'common\Locks.ps1')
. (Join-Path $PSScriptRoot 'common\StateMachine.ps1')
. (Join-Path $PSScriptRoot 'common\TaskRegistry.ps1')

# ── Ensure common tool directories are on PATH ────────────────────────────
# Scheduled tasks run with -NoProfile, so user-profile tool shims (scoop, etc.)
# are not automatically available. Prepend known tool directories to PATH.
if ($env:USERPROFILE) {
    $knownToolPaths = @(
        Join-Path $env:USERPROFILE 'scoop\shims'
        Join-Path $env:USERPROFILE 'AppData\Roaming\npm'
        'C:\Program Files\Git\cmd'
    )
    foreach ($toolPath in $knownToolPaths) {
        if ((Test-Path -LiteralPath $toolPath) -and ($env:PATH -notlike "*$toolPath*")) {
            $env:PATH = "$toolPath;$env:PATH"
        }
    }
}

$COPILOT = @($script:configData['COPILOT'])
if ($script:configData.ContainsKey('CLAUDE')) {
    $CLAUDE = @($script:configData['CLAUDE'])
}
if ($script:configData.ContainsKey('KIMI')) {
    $KIMI = @($script:configData['KIMI'])
}
if ($script:configData.ContainsKey('OPENCODE')) {
    $OPENCODE = @($script:configData['OPENCODE'])
}
if ($script:configData.ContainsKey('CODEX')) {
    $CODEX = @($script:configData['CODEX'])
}
if ($script:configData.ContainsKey('DSH')) {
    $DSH = @($script:configData['DSH'])
}

# ── Shared agent backend detection ───────────────────────────────────────────
# Single source of truth for all worker scripts (agent.ps1, prompt-utils.ps1,
# browser4-eval-prompt.ps1 dot-source this file).
#
# Priority (highest to lowest):
#   1. $env:BROWSER4_AGENT — global machine/user override
#   2. Config arrays in config.psd1: DSH > OPENCODE > CLAUDE > KIMI > CODEX
#   3. Fallback: copilot
#
# Valid env var values: dsh, opencode, claude, kimi, codex, copilot
#
# dsh (DeepSeek Harness) is the preferred external harness: it is first here and
# first in the real-world scenario PATH auto-detection (common.ps1).  opencode
# is the second choice.

$script:KnownAgentBackends = @('dsh', 'opencode', 'claude', 'kimi', 'codex', 'copilot')

function Get-AgentBackend {
    # ── $env:BROWSER4_AGENT takes precedence over everything ──────────────────
    if ($env:BROWSER4_AGENT) {
        $envAgent = $env:BROWSER4_AGENT.Trim()
        if ($envAgent -in $script:KnownAgentBackends) {
            return $envAgent
        }
        Write-Host "WARNING: BROWSER4_AGENT='$envAgent' is not a known agent backend." -ForegroundColor Yellow
        Write-Host "  Known values: $($script:KnownAgentBackends -join ', ')" -ForegroundColor DarkGray
    }

    if ($DSH) { return 'dsh' }
    if ($OPENCODE) { return 'opencode' }
    if ($CLAUDE) { return 'claude' }
    if ($KIMI) { return 'kimi' }
    if ($CODEX) { return 'codex' }
    return 'copilot'
}
