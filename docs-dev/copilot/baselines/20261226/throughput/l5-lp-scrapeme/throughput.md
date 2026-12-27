# Swarm throughput comparison

site: `custom` | pages: 4 | concurrency: 4 | waves: 1
seeds: `target/seeds/scrapeme-4.txt`
commit: `c79517a8b3596a87866a0382390ad7cb3ae3b474` | dirty: True | chrome: 159.0.8154.113 | lightpanda: 1.1.0-nightly.13032+a60b8407e | java: java version "25.0.3" 2026-04-21 LTS

| Arm | Effective shape | In flight | Wall clock (s) | Pages | Pages/min | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|---|---|---|---|
| chrome (product swarm) | 4 contexts x 8 tabs | 32 | 31.3 | 4 / 4 ok | 7.7 | 2290.1 | 2006.9 | 29 |
| lightpanda (product swarm) | 4 contexts x 8 tabs (requested 4 x 8) | 32 | 27.5 | 4 / 4 ok, 0 failed, 0 pending, 0 unaccounted | 8.7 | 79.1 | 72.9 | 1 |

RSS is the summed working set of the engine processes this run owns (command line under `.browser4` or the run output dir), sampled every 2 s during the measured waves. The discarded warm-up is excluded, so the peak describes steady-state loading, not cold start.

| Arm | Scope | Peak MiB | Avg MiB | Peak procs |
|---|---|---|---|---|
| chrome | total | 2290.1 | 2006.9 | 29 |
| chrome | renderer (--type=renderer) | 1415.6 | 1141.1 | 19 |
| chrome | browser/UI (no --type=) | 350.2 | - | 2 |
| lightpanda | total | 79.1 | 72.9 | 1 |
| lightpanda | renderer (--type=renderer) |  |  | 0 |
| lightpanda | browser/UI (no --type=) | 79.1 | - | 1 |

lightpanda renders every tab inside its single per-context process, so it has no `--type=renderer` child: its renderer row stays 0 by design and its browser/UI row is the whole engine. Contrast the chrome *renderer* row with the lightpanda *total* row for page-rendering memory, and the totals for whole-engine cost.

| Arm | CPU peak % | CPU avg % | Backend CPU peak % | Backend CPU avg % | MockSite p50 ms | MockSite p95 ms | MockSite max ms |
|---|---|---|---|---|---|---|---|
| chrome | 45 | 25.2 | 18 | 2.4 |  |  |  |
| lightpanda | 44 | 20.4 | 23 | 3.6 |  |  |  |

CPU and probe latency share the 2 s sampler with RSS: CPU is Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime; backend CPU is the backend JVM process on the server port (PercentProcessorTime); MockSite latency is one HTTP GET to `-MockBase` per tick (only for `-Site mock`). The probe adds one request per tick and is an E-tier attribution input, not a throughput metric.

chrome waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 4 | 4 | 0 | 0 | 0 | 4 | 25 | 28.9 |

chrome task span 25 s (task timestamps) vs wall clock 31.3 s; in-flight peak 4 of requested 32.

lightpanda waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 4 | 4 | 0 | 0 | 0 | 4 | 20 | 25.9 |

lightpanda task span 20 s (task timestamps) vs wall clock 27.5 s; in-flight peak 4 of requested 32.

Page store HTML files (informational, not a completion check): before 1850, after 1850
