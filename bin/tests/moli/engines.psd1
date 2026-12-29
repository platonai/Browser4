# Engine descriptors for the comparison harnesses in this directory
# (run-channel-comparison.ps1, summarize-channel-comparison.ps1,
# run-fair-comparison.ps1, run-swarm-throughput.ps1).
#
# TEMPORARY HOME: kept in bin/tests/moli while open issues and external references
# point at these paths; migration to a generic multi-engine harness directory is
# planned - do not delete or move this file yet. The list itself is engine-agnostic.
#
# One entry per browser channel, keyed by the resolver id used in
# BrowserBinaryResolverRegistry (see browser4-plugins/browser4-browser-* and
# docs/browser-kernel-support.md). An arm that has no entry here still runs: it is
# treated as a generic Chromium channel with no extra properties and no binary probe,
# which keeps `-Arms vivaldi` working before anyone writes a descriptor.
#
# Keys per entry:
#   Aliases        channel names the resolver accepts (used to resolve an -Arms value)
#   Kind           chromium | native-cdp (informational, copied into the report)
#   BinaryCommand  command probed with Get-Command before the arm runs; '' = no probe
#   VersionCommand / VersionArgs
#                  how to record the engine version in comparison-meta.json
#   InstallHint    shown when BinaryCommand is missing
#   ProcessName    Windows process name the RSS samplers look for (e.g. 'moli.exe');
#                  '' means the engine has no host process the run can attribute
#                  memory to (an engine that only runs inside WSL).
#   MvnProps       extra -D properties passed to the Maven fork (channel plumbing)
#   WslFixture     $true when the engine runs inside WSL on Windows: the harness then
#                  starts the WSL relay and pins MockSite / the fixture server to the
#                  Windows host gateway so every arm loads the same URLs.
#   Capabilities   declared engine capabilities; the summarizer copies them into the
#                  report so expected differences can be reasoned about mechanically.
#                  $null means "no declared ceiling".
#   Note           free-form caveat printed with the arm table
@{
    chrome = @{
        Aliases        = @('chrome', 'google-chrome', 'google chrome')
        Kind           = 'chromium'
        BinaryCommand  = ''
        VersionCommand = ''
        VersionArgs    = @()
        InstallHint    = ''
        ProcessName    = 'chrome.exe'
        MvnProps       = @()
        Capabilities   = @{
            IsChromiumBased              = $true
            StealthInjectable            = $true
            MaxConcurrentPages           = $null
            MaxConcurrentPagesPerContext = $null
            Headed                       = $true
            Extensions                   = $true
            LoadsResourcesByDefault      = $true
        }
        Note           = 'Baseline: Chromium semantics come first (AGENTS.md).'
    }

    moli = @{
        Aliases        = @('moli', 'moli-engine', 'lexmount', 'moli browser')
        Kind           = 'native-cdp'
        BinaryCommand  = 'moli'
        VersionCommand = 'moli'
        VersionArgs    = @('--version')
        InstallHint    = 'bin/install-non-chromium-browsers.ps1 -Only Moli, or set moli.path'
        ProcessName    = 'moli.exe'
        # MockSite and the in-test fixture server listen on loopback; moli blocks private
        # networks unless this property is passed to the test JVM.
        MvnProps       = @('-Dmoli.block-private-networks=false')
        Capabilities   = @{
            IsChromiumBased              = $false
            StealthInjectable            = $true
            MaxConcurrentPages           = $null
            MaxConcurrentPagesPerContext = $null
            Headed                       = $false
            Extensions                   = $false
            LoadsResourcesByDefault      = $false
        }
        Note           = 'Headless only; images/fonts/media need moli.resource=true.'
    }

    lightpanda = @{
        Aliases        = @('lightpanda', 'lp', 'light-panda', 'light panda')
        Kind           = 'native-cdp'
        BinaryCommand  = 'lightpanda'
        VersionCommand = 'lightpanda'
        VersionArgs    = @('version')
        InstallHint    = 'bin/install-non-chromium-browsers.ps1 -Only Lightpanda, or set lightpanda.path'
        ProcessName    = ''
        MvnProps       = @()
        # On Windows lightpanda runs through WSL: the harness relays MockSite (18080)
        # and the fixture port (18081) into WSL and pins the fixture host.
        WslFixture     = $true
        Capabilities   = @{
            IsChromiumBased              = $false
            StealthInjectable            = $true
            MaxConcurrentPages           = $null
            MaxConcurrentPagesPerContext = $null
            Headed                       = $false
            Extensions                   = $false
            LoadsResourcesByDefault      = $false
        }
        Note           = 'On Windows it runs through WSL; the harness starts the relay and pins the fixture host.'
    }

    obscura = @{
        Aliases        = @('obscura', 'obscura-browser', 'obscura-headless')
        Kind           = 'native-cdp'
        BinaryCommand  = 'obscura'
        VersionCommand = 'obscura'
        VersionArgs    = @('--version')
        InstallHint    = 'bin/install-non-chromium-browsers.ps1 -Only Obscura, or set obscura.path'
        ProcessName    = 'obscura.exe'
        MvnProps       = @()
        Capabilities   = @{
            IsChromiumBased              = $false
            # Obscura ships its own anti-detection; Browser4 must not inject stealth.js.
            StealthInjectable            = $false
            MaxConcurrentPages           = $null
            MaxConcurrentPagesPerContext = $null
            Headed                       = $false
            Extensions                   = $false
            LoadsResourcesByDefault      = $false
        }
        Note           = 'Built-in stealth: do not expect Browser4 stealth.js injection.'
    }
}
