# Swarm throughput comparison

site: `mock` | pages: 8 | concurrency: 8 | waves: 1
commit: `ce95033503e4e52ac8d682b78888cf56a2f49c53` | dirty: True | chrome: 159.0.8154.113 | moli: moli 1.1.32 | java: openjdk version "17.0.14" 2025-01-21

| Arm | Effective shape | In flight | Wall clock (s) | Pages | Pages/min | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|---|---|---|---|
| chrome (product swarm) | 2 contexts x 4 tabs | 8 | 11.9 | 8 / 8 ok | 40.3 | 2594.6 | 2301.6 | 38 |

RSS is the summed working set of the engine processes this run owns (command line under `.browser4` or the run output dir), sampled every 2 s during the measured waves. The discarded warm-up is excluded, so the peak describes steady-state loading, not cold start.

| Arm | Scope | Peak MiB | Avg MiB | Peak procs |
|---|---|---|---|---|
| chrome | total | 2594.6 | 2301.6 | 38 |
| chrome | renderer (--type=renderer) | 1713.9 | 1441.8 | 28 |
| chrome | browser/UI (no --type=) | 368.4 | - | 2 |

moli renders every tab inside its single per-context process, so it has no `--type=renderer` child: its renderer row stays 0 by design and its browser/UI row is the whole engine. Contrast the chrome *renderer* row with the moli *total* row for page-rendering memory, and the totals for whole-engine cost.

| Arm | CPU peak % | CPU avg % | Backend CPU peak % | Backend CPU avg % | MockSite p50 ms | MockSite p95 ms | MockSite max ms |
|---|---|---|---|---|---|---|---|
| chrome | 18 | 9 | 4 | 2 | 2.6 | 2.6 | 44.2 |

CPU and probe latency share the 2 s sampler with RSS: CPU is Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime; backend CPU is the backend JVM process on the server port (PercentProcessorTime); MockSite latency is one HTTP GET to `-MockBase` per tick (only for `-Site mock`). The probe adds one request per tick and is an E-tier attribution input, not a throughput metric.

| Arm | jstat samples | GC window (s) | Young GC | Young GC time (s) | Full GC | Full GC time (s) | Concurrent GC | Concurrent time (s) | Total GC time (s) | GC % of arm | Heap used peak (MiB) | Old used peak (MiB) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| chrome | 6 | 11.2 | 1 | 0.003 | 0 | 0 | 0 | 0 | 0.003 | 0.03 | 293.4 | 193.2 |

JVM GC is sampled by one `jstat -gc -t <backendPid> 2000` process per arm, started with the RSS sampler after the discarded warm-up and stopped with it; jstat reads the JVM hsperfdata counters from outside the process (no attach, no forced safepoint). Counts and times are the delta between the first and last sample; `GC % of arm` divides that delta by the arm wall clock. `jstat samples = 0` means jstat was unavailable or no backend pid could be resolved on the server port.

chrome waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 8 | 8 | 0 | 0 | 0 | 8 | 5 | 9.6 |

chrome task span 5 s (task timestamps) vs wall clock 11.9 s; in-flight peak 8 of requested 8.

Page store HTML files (informational, not a completion check): before 1859, after 1859
