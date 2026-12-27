# Swarm throughput comparison

site: `mock` | pages: 160 | concurrency: 160 | waves: 1
commit: `c79517a8b3596a87866a0382390ad7cb3ae3b474` | dirty: True | chrome: 159.0.8154.113 | lightpanda: 1.1.0-nightly.13032+a60b8407e | java: java version "25.0.3" 2026-04-21 LTS
server opts: `-Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true`

| Arm | Effective shape | In flight | Wall clock (s) | Pages | Pages/min | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|---|---|---|---|
| chrome (product swarm) | 4 contexts x 8 tabs | 32 | 34.2 | 160 / 160 ok | 280.7 | 17040.5 | 12165.2 | 248 |
| lightpanda (product swarm) | 4 contexts x 8 tabs (requested 4 x 8) | 32 | 27.1 | 160 / 160 ok, 0 failed, 0 pending, 0 unaccounted | 354.2 | 335.6 | 319.3 | 4 |

RSS is the summed working set of the engine processes this run owns (command line under `.browser4` or the run output dir), sampled every 2 s during the measured waves. The discarded warm-up is excluded, so the peak describes steady-state loading, not cold start.

| Arm | Scope | Peak MiB | Avg MiB | Peak procs |
|---|---|---|---|---|
| chrome | total | 17040.5 | 12165.2 | 248 |
| chrome | renderer (--type=renderer) | 14874.6 | 10153.8 | 228 |
| chrome | browser/UI (no --type=) | 841.3 | - | 4 |
| lightpanda | total | 335.6 | 319.3 | 4 |
| lightpanda | renderer (--type=renderer) |  |  | 0 |
| lightpanda | browser/UI (no --type=) | 335.6 | - | 4 |

lightpanda renders every tab inside its single per-context process, so it has no `--type=renderer` child: its renderer row stays 0 by design and its browser/UI row is the whole engine. Contrast the chrome *renderer* row with the lightpanda *total* row for page-rendering memory, and the totals for whole-engine cost.

| Arm | CPU peak % | CPU avg % | Backend CPU peak % | Backend CPU avg % | MockSite p50 ms | MockSite p95 ms | MockSite max ms |
|---|---|---|---|---|---|---|---|
| chrome | 68 | 53 | 133 | 76.4 | 1.4 | 2.2 | 68.4 |
| lightpanda | 61 | 39.8 | 169 | 76.4 | 1.3 | 1.9 | 86.3 |

CPU and probe latency share the 2 s sampler with RSS: CPU is Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime; backend CPU is the backend JVM process on the server port (PercentProcessorTime); MockSite latency is one HTTP GET to `-MockBase` per tick (only for `-Site mock`). The probe adds one request per tick and is an E-tier attribution input, not a throughput metric.

chrome waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 160 | 160 | 0 | 0 | 0 | 32 | 26 | 31.9 |

chrome task span 26 s (task timestamps) vs wall clock 34.2 s; in-flight peak 32 of requested 32.

lightpanda waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 160 | 160 | 0 | 0 | 0 | 32 | 20 | 24.7 |

lightpanda task span 20 s (task timestamps) vs wall clock 27.1 s; in-flight peak 32 of requested 32.

Page store HTML files (informational, not a completion check): before 1814, after 1816
