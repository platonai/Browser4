# Swarm throughput comparison

site: `mock` | pages: 160 | concurrency: 160 | waves: 1
commit: `c79517a8b3596a87866a0382390ad7cb3ae3b474` | dirty: True | chrome: 159.0.8154.113 | moli: moli 1.1.32 | java: java version "25.0.3" 2026-04-21 LTS
server opts: `-Dmoli.block-private-networks=false -Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true`

| Arm | Effective shape | In flight | Wall clock (s) | Pages | Pages/min | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|---|---|---|---|
| chrome (product swarm) | 4 contexts x 2 tabs | 8 | 75.7 | 160 / 160 ok | 126.8 | 6480.4 | 5839.1 | 86 |
| moli (product swarm) | 4 contexts x 2 tabs (requested 4 x 2) | 8 | 83.8 | 160 / 160 ok, 0 failed, 0 pending, 0 unaccounted | 114.6 | 405.7 | 375.9 | 4 |

RSS is the summed working set of the engine processes this run owns (command line under `.browser4` or the run output dir), sampled every 2 s during the measured waves. The discarded warm-up is excluded, so the peak describes steady-state loading, not cold start.

| Arm | Scope | Peak MiB | Avg MiB | Peak procs |
|---|---|---|---|---|
| chrome | total | 6480.4 | 5839.1 | 86 |
| chrome | renderer (--type=renderer) | 4487.3 | 3901.9 | 66 |
| chrome | browser/UI (no --type=) | 701.6 | - | 4 |
| moli | total | 405.7 | 375.9 | 4 |
| moli | renderer (--type=renderer) |  |  | 0 |
| moli | browser/UI (no --type=) | 405.7 | - | 4 |

moli renders every tab inside its single per-context process, so it has no `--type=renderer` child: its renderer row stays 0 by design and its browser/UI row is the whole engine. Contrast the chrome *renderer* row with the moli *total* row for page-rendering memory, and the totals for whole-engine cost.

| Arm | CPU peak % | CPU avg % | Backend CPU peak % | Backend CPU avg % | MockSite p50 ms | MockSite p95 ms | MockSite max ms |
|---|---|---|---|---|---|---|---|
| chrome | 60 | 28.9 | 101 | 47.4 | 1 | 1.5 | 91.7 |
| moli | 45 | 25.6 | 123 | 49.4 | 1.1 | 2.4 | 62.2 |

CPU and probe latency share the 2 s sampler with RSS: CPU is Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime; backend CPU is the backend JVM process on the server port (PercentProcessorTime); MockSite latency is one HTTP GET to `-MockBase` per tick (only for `-Site mock`). The probe adds one request per tick and is an E-tier attribution input, not a throughput metric.

chrome waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 160 | 160 | 0 | 0 | 0 | 8 | 70 | 73.5 |

chrome task span 70 s (task timestamps) vs wall clock 75.7 s; in-flight peak 8 of requested 8.

moli waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 160 | 160 | 0 | 0 | 0 | 8 | 79 | 81.7 |

moli task span 79 s (task timestamps) vs wall clock 83.8 s; in-flight peak 8 of requested 8.

Page store HTML files (informational, not a completion check): before 1829, after 1829
