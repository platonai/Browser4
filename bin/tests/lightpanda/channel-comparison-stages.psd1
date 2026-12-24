# Stage catalogue for bin/tests/lightpanda/run-channel-comparison.ps1.
# Same test stages as bin/tests/moli/channel-comparison-stages.psd1, so the two
# non-Chromium engines are measured against the same assertions.
#
# Each stage names one or more Maven suites. A suite is identified by its module
# path and the Surefire class patterns to run in it. `RestTests = $true` adds
# -DrunRestTests=true (the REST/integration gate property); plugin and library
# modules leave it false.
#
# Only stages whose tests already exist are listed here. The diagnostics,
# emulation and resource stages from
# docs-dev/copilot/moli/moli-vs-chrome-comparison-test-plan-2026-12-11.md are added
# once their test classes land (ConsoleAndCdpE2ETest, ...).
@{
    smoke = @{
        Description = 'Non-Chromium launch / close / process reclamation'
        Suites      = @(
            @{
                Module    = 'browser4-plugins/browser4-browser-moli'
                RestTests = $false
                Tests     = @('NonChromiumBrowserSmokeTest')
            }
        )
    }

    core = @{
        Description = 'Core extraction path: crawl, X-SQL, HTML snapshot and cookie path'
        Suites      = @(
            @{
                Module    = 'browser4-tests/browser4-rest-tests'
                RestTests = $true
                Tests     = @(
                    'CrawlXSqlE2ETest'
                    'CommandXSqlTest'
                    'CrawlLinkDiscoveryTest'
                    'HtmlSnapshotScenariosE2ETest'
                    'StorageStateCookiePathE2ETest'
                )
            }
        )
    }

    interaction = @{
        Description = 'MCP tool interaction: upload, screenshot, mouse/dialog, tabs, frames'
        Suites      = @(
            @{
                Module    = 'browser4-tests/browser4-rest-tests'
                RestTests = $true
                Tests     = @('MCPToolControllerE2ETest')
            }
        )
    }

    swarm = @{
        Description = 'Swarm serial batches and fixture page loading'
        Suites      = @(
            @{
                Module    = 'browser4-tests/browser4-rest-tests'
                RestTests = $true
                Tests     = @('SwarmCrawlFixtureTest', 'SwarmControllerE2ETest')
            }
        )
    }

    boundary = @{
        Description = 'Capabilities that only Chrome provides; a lightpanda failure here must be explicit'
        Suites      = @(
            @{
                Module    = 'browser4-tests/browser4-rest-tests'
                RestTests = $true
                Tests     = @('CaptureIgnoreDomFeaturesE2ETest')
            }
        )
    }

    fair = @{
        Description = 'Fair single-page comparison: one page/session per case, no multi-page concurrency'
        Suites      = @(
            @{
                Module    = 'browser4-tests/browser4-rest-tests'
                RestTests = $true
                Tests     = @(
                    'CommandXSqlTest'
                    'HtmlSnapshotScenariosE2ETest'
                    'StorageStateCookiePathE2ETest'
                    'MCPToolControllerE2ETest'
                )
            }
        )
    }

    throughput = @{
        Description = 'Multi-page crawl throughput; report separately from single-page cases'
        Suites      = @(
            @{
                Module    = 'browser4-tests/browser4-rest-tests'
                RestTests = $true
                Tests     = @('CrawlLinkDiscoveryTest', 'CrawlXSqlE2ETest')
            }
        )
    }
}