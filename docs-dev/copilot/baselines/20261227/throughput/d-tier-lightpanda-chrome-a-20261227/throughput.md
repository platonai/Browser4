# Swarm throughput comparison

site: `mock` | pages: 32 | concurrency: 32 | waves: 1
commit: `ce95033503e4e52ac8d682b78888cf56a2f49c53` | dirty: True | chrome: 159.0.8154.113 | lightpanda: 1.1.0-nightly.13032+a60b8407e | java: openjdk version "17.0.14" 2025-01-21
server opts: `-Dbrowser4.diagnosis=true`

| Arm | Effective shape | In flight | Wall clock (s) | Pages | Pages/min | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|---|---|---|---|
| chrome (product swarm) | 4 contexts x 8 tabs | 32 | 31.5 | 32 / 32 ok | 61 | 8075 | 6756.6 | 124 |
| lightpanda (product swarm) | 4 contexts x 8 tabs (requested 4 x 8) | 32 | 30.4 | 32 / 32 ok, 0 failed, 0 pending, 0 unaccounted | 63.2 | 303 | 301 | 4 |

RSS is the summed working set of the engine processes this run owns (command line under `.browser4` or the run output dir), sampled every 2 s during the measured waves. The discarded warm-up is excluded, so the peak describes steady-state loading, not cold start.

| Arm | Scope | Peak MiB | Avg MiB | Peak procs |
|---|---|---|---|---|
| chrome | total | 8075 | 6756.6 | 124 |
| chrome | renderer (--type=renderer) | 6351.4 | 5037.1 | 104 |
| chrome | browser/UI (no --type=) | 726.8 | - | 4 |
| lightpanda | total | 303 | 301 | 4 |
| lightpanda | renderer (--type=renderer) |  |  | 0 |
| lightpanda | browser/UI (no --type=) | 303 | - | 4 |

lightpanda renders every tab inside its single per-context process, so it has no `--type=renderer` child: its renderer row stays 0 by design and its browser/UI row is the whole engine. Contrast the chrome *renderer* row with the lightpanda *total* row for page-rendering memory, and the totals for whole-engine cost.

| Arm | CPU peak % | CPU avg % | Backend CPU peak % | Backend CPU avg % | MockSite p50 ms | MockSite p95 ms | MockSite max ms |
|---|---|---|---|---|---|---|---|
| chrome | 28 | 18 | 85 | 24 | 1 | 2.2 | 50.8 |
| lightpanda | 23 | 16.4 | 121 | 25.6 | 1.2 | 1.9 | 73.9 |

CPU and probe latency share the 2 s sampler with RSS: CPU is Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime; backend CPU is the backend JVM process on the server port (PercentProcessorTime); MockSite latency is one HTTP GET to `-MockBase` per tick (only for `-Site mock`). The probe adds one request per tick and is an E-tier attribution input, not a throughput metric.

| Arm | jstat samples | GC window (s) | Young GC | Young GC time (s) | Full GC | Full GC time (s) | Concurrent GC | Concurrent time (s) | Total GC time (s) | GC % of arm | Heap used peak (MiB) | Old used peak (MiB) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| chrome | 17 | 33.6 | 6 | 0.015 | 0 | 0 | 4 | 0.014 | 0.029 | 0.09 | 204.2 | 121.6 |
| lightpanda | 17 | 32.4 | 10 | 0.022 | 0 | 0 | 8 | 0.023 | 0.045 | 0.15 | 182.3 | 117.6 |

JVM GC is sampled by one `jstat -gc -t <backendPid> 2000` process per arm, started with the RSS sampler after the discarded warm-up and stopped with it; jstat reads the JVM hsperfdata counters from outside the process (no attach, no forced safepoint). Counts and times are the delta between the first and last sample; `GC % of arm` divides that delta by the arm wall clock. `jstat samples = 0` means jstat was unavailable or no backend pid could be resolved on the server port.

chrome waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 32 | 32 | 0 | 0 | 0 | 32 | 27 | 29.4 |

chrome task span 27 s (task timestamps) vs wall clock 31.5 s; in-flight peak 32 of requested 32.

lightpanda waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 32 | 32 | 0 | 0 | 0 | 32 | 26 | 28.6 |

lightpanda task span 26 s (task timestamps) vs wall clock 30.4 s; in-flight peak 32 of requested 32.

Page store HTML files (informational, not a completion check): before 1859, after 1859
