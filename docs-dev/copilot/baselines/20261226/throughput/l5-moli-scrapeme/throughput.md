# Swarm throughput comparison

site: `custom` | pages: 4 | concurrency: 4 | waves: 1
seeds: `target/seeds/scrapeme-4.txt`
commit: `c79517a8b3596a87866a0382390ad7cb3ae3b474` | dirty: True | chrome: 159.0.8154.113 | moli: moli 1.1.32 | java: java version "25.0.3" 2026-04-21 LTS
server opts: `-Dmoli.block-private-networks=false`

| Arm | Effective shape | In flight | Wall clock (s) | Pages | Pages/min | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|---|---|---|---|
| chrome (product swarm) | 4 contexts x 8 tabs | 32 | 31 | 4 / 4 ok | 7.7 | 1564.3 | 1337.2 | 19 |
| moli (product swarm) | 4 contexts x 8 tabs (requested 4 x 8) | 32 | 33.4 | 4 / 4 ok, 0 failed, 0 pending, 0 unaccounted | 7.2 | 255.8 | 240.8 | 2 |

RSS is the summed working set of the engine processes this run owns (command line under `.browser4` or the run output dir), sampled every 2 s during the measured waves. The discarded warm-up is excluded, so the peak describes steady-state loading, not cold start.

| Arm | Scope | Peak MiB | Avg MiB | Peak procs |
|---|---|---|---|---|
| chrome | total | 1564.3 | 1337.2 | 19 |
| chrome | renderer (--type=renderer) | 1109.4 | 871.6 | 14 |
| chrome | browser/UI (no --type=) | 193.6 | - | 1 |
| moli | total | 255.8 | 240.8 | 2 |
| moli | renderer (--type=renderer) |  |  | 0 |
| moli | browser/UI (no --type=) | 255.8 | - | 2 |

moli renders every tab inside its single per-context process, so it has no `--type=renderer` child: its renderer row stays 0 by design and its browser/UI row is the whole engine. Contrast the chrome *renderer* row with the moli *total* row for page-rendering memory, and the totals for whole-engine cost.

| Arm | CPU peak % | CPU avg % | Backend CPU peak % | Backend CPU avg % | MockSite p50 ms | MockSite p95 ms | MockSite max ms |
|---|---|---|---|---|---|---|---|
| chrome | 37 | 18.6 | 14 | 4 |  |  |  |
| moli | 36 | 24.7 | 27 | 4.5 |  |  |  |

CPU and probe latency share the 2 s sampler with RSS: CPU is Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime; backend CPU is the backend JVM process on the server port (PercentProcessorTime); MockSite latency is one HTTP GET to `-MockBase` per tick (only for `-Site mock`). The probe adds one request per tick and is an E-tier attribution input, not a throughput metric.

chrome waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 4 | 4 | 0 | 0 | 0 | 4 | 24 | 28.8 |

chrome task span 24 s (task timestamps) vs wall clock 31 s; in-flight peak 4 of requested 32.

moli waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 4 | 4 | 0 | 0 | 0 | 4 | 26 | 31.7 |

moli task span 26 s (task timestamps) vs wall clock 33.4 s; in-flight peak 4 of requested 32.

Page store HTML files (informational, not a completion check): before 1840, after 1850
