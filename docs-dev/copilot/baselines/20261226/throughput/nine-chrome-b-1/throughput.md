# Swarm throughput comparison

site: `mock` | pages: 160 | concurrency: 160 | waves: 1
commit: `d4e08cf2b6857907bd724ff913bcb0745dd9980f` | dirty: True | chrome: 159.0.8154.113 | moli: moli 1.1.32 | java: java version "25.0.3" 2026-04-21 LTS
server opts: `-Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true`

| Arm | Effective shape | In flight | Wall clock (s) | Pages | Pages/min | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|---|---|---|---|
| chrome (product swarm) | 4 contexts x 8 tabs | 32 | 34.7 | 160 / 160 ok | 276.7 | 17056.8 | 12509.9 | 248 |

RSS is the summed working set of the engine processes this run owns (command line under `.browser4` or the run output dir), sampled every 2 s during the measured waves. The discarded warm-up is excluded, so the peak describes steady-state loading, not cold start.

| Arm | Scope | Peak MiB | Avg MiB | Peak procs |
|---|---|---|---|---|
| chrome | total | 17056.8 | 12509.9 | 248 |
| chrome | renderer (--type=renderer) | 14895.9 | 10470.9 | 228 |
| chrome | browser/UI (no --type=) | 857.7 | - | 4 |

moli renders every tab inside its single per-context process, so it has no `--type=renderer` child: its renderer row stays 0 by design and its browser/UI row is the whole engine. Contrast the chrome *renderer* row with the moli *total* row for page-rendering memory, and the totals for whole-engine cost.

| Arm | CPU peak % | CPU avg % | Backend CPU peak % | Backend CPU avg % | MockSite p50 ms | MockSite p95 ms | MockSite max ms |
|---|---|---|---|---|---|---|---|
| chrome | 74 | 56.4 | 285 | 127.8 | 1.4 | 2.7 | 97.6 |

CPU and probe latency share the 2 s sampler with RSS: CPU is Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime; backend CPU is the backend JVM process on the server port (PercentProcessorTime); MockSite latency is one HTTP GET to `-MockBase` per tick (only for `-Site mock`). The probe adds one request per tick and is an E-tier attribution input, not a throughput metric.

chrome waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 160 | 160 | 0 | 0 | 0 | 30 | 29 | 31.7 |

chrome task span 29 s (task timestamps) vs wall clock 34.7 s; in-flight peak 30 of requested 32.

Page store HTML files (informational, not a completion check): before 1858, after 1858
