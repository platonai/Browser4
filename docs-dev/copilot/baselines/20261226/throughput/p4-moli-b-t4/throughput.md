# Swarm throughput comparison

site: `mock` | pages: 160 | concurrency: 160 | waves: 1
commit: `c79517a8b3596a87866a0382390ad7cb3ae3b474` | dirty: True | chrome: 159.0.8154.113 | moli: moli 1.1.32 | java: java version "25.0.3" 2026-04-21 LTS
server opts: `-Dmoli.block-private-networks=false -Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true`

| Arm | Effective shape | In flight | Wall clock (s) | Pages | Pages/min | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|---|---|---|---|
| chrome (product swarm) | 4 contexts x 4 tabs | 16 | 44.5 | 160 / 160 ok | 215.7 | 10494.6 | 8385.9 | 151 |
| moli (product swarm) | 4 contexts x 4 tabs (requested 4 x 4) | 16 | 48.7 | 160 / 160 ok, 0 failed, 0 pending, 0 unaccounted | 197.1 | 588.8 | 530.9 | 4 |

RSS is the summed working set of the engine processes this run owns (command line under `.browser4` or the run output dir), sampled every 2 s during the measured waves. The discarded warm-up is excluded, so the peak describes steady-state loading, not cold start.

| Arm | Scope | Peak MiB | Avg MiB | Peak procs |
|---|---|---|---|---|
| chrome | total | 10494.6 | 8385.9 | 151 |
| chrome | renderer (--type=renderer) | 8479 | 6452.1 | 131 |
| chrome | browser/UI (no --type=) | 715.9 | - | 4 |
| moli | total | 588.8 | 530.9 | 4 |
| moli | renderer (--type=renderer) |  |  | 0 |
| moli | browser/UI (no --type=) | 588.8 | - | 4 |

moli renders every tab inside its single per-context process, so it has no `--type=renderer` child: its renderer row stays 0 by design and its browser/UI row is the whole engine. Contrast the chrome *renderer* row with the moli *total* row for page-rendering memory, and the totals for whole-engine cost.

| Arm | CPU peak % | CPU avg % | Backend CPU peak % | Backend CPU avg % | MockSite p50 ms | MockSite p95 ms | MockSite max ms |
|---|---|---|---|---|---|---|---|
| chrome | 69 | 41.4 | 106 | 45.6 | 1.5 | 1.9 | 78.2 |
| moli | 57 | 35.4 | 149 | 82.5 | 1.1 | 2 | 85.3 |

CPU and probe latency share the 2 s sampler with RSS: CPU is Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime; backend CPU is the backend JVM process on the server port (PercentProcessorTime); MockSite latency is one HTTP GET to `-MockBase` per tick (only for `-Site mock`). The probe adds one request per tick and is an E-tier attribution input, not a throughput metric.

chrome waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 160 | 160 | 0 | 0 | 0 | 16 | 38 | 42.1 |

chrome task span 38 s (task timestamps) vs wall clock 44.5 s; in-flight peak 16 of requested 16.

moli waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 160 | 160 | 0 | 0 | 0 | 16 | 42 | 46.7 |

moli task span 42 s (task timestamps) vs wall clock 48.7 s; in-flight peak 16 of requested 16.

Page store HTML files (informational, not a completion check): before 1817, after 1829
