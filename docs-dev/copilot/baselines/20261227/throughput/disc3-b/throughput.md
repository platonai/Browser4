# Swarm throughput comparison

site: `mock` | pages: 160 | concurrency: 160 | waves: 1
commit: `b262a84c3af183643ec13a8685926e9f81dec867` | dirty: False | chrome: 159.0.8154.113 | moli: moli 1.1.32 | java: java version "25.0.3" 2026-04-21 LTS
server opts: `-Dmoli.block-private-networks=false -Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true`

| Arm | Effective shape | In flight (declared / observed) | Wall clock (s) | Pages | Pages/min | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|---|---|---|---|
| chrome (product swarm) | 4 contexts x 8 tabs | 32 / 32 | 64.1 | 160 / 160 ok | 149.8 | 16956.1 | 12117.1 | 248 |
| moli (product swarm) | 4 contexts x 8 tabs (requested 4 x 8) | 32 / 32 | 79.5 | 160 / 160 ok, 0 failed, 0 pending, 0 unaccounted | 120.8 | 846.7 | 620.2 | 4 |

RSS is the summed working set of the engine processes this run owns (command line under `.browser4` or the run output dir), sampled every 2 s during the measured waves. The discarded warm-up is excluded, so the peak describes steady-state loading, not cold start.

| Arm | Scope | Peak MiB | Avg MiB | Peak procs |
|---|---|---|---|---|
| chrome | total | 16956.1 | 12117.1 | 248 |
| chrome | renderer (--type=renderer) | 14917.1 | 10157 | 228 |
| chrome | browser/UI (no --type=) | 837.9 | - | 4 |
| moli | total | 846.7 | 620.2 | 4 |
| moli | renderer (--type=renderer) |  |  | 0 |
| moli | browser/UI (no --type=) | 846.7 | - | 4 |

moli renders every tab inside its single per-context process, so it has no `--type=renderer` child: its renderer row stays 0 by design and its browser/UI row is the whole engine. Contrast the chrome *renderer* row with the moli *total* row for page-rendering memory, and the totals for whole-engine cost.

| Arm | CPU peak % | CPU avg % | Backend CPU peak % | Backend CPU avg % | MockSite p50 ms | MockSite p95 ms | MockSite max ms |
|---|---|---|---|---|---|---|---|
| chrome | 56 | 33.6 | 173 | 52.9 | 1.8 | 9 | 504 |
| moli | 51 | 26.9 | 128 | 40.6 | 2.2 | 6.9 | 482.6 |

CPU and probe latency share the 2 s sampler with RSS: CPU is Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime; backend CPU is the backend JVM process on the server port (PercentProcessorTime); MockSite latency is one HTTP GET to `-MockBase` per tick (only for `-Site mock`). The probe adds one request per tick and is an E-tier attribution input, not a throughput metric.

| Arm | jstat samples | GC window (s) | Young GC | Young GC time (s) | Full GC | Full GC time (s) | Concurrent GC | Concurrent time (s) | Total GC time (s) | GC % of arm | Heap used peak (MiB) | Old used peak (MiB) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| chrome | 33 | 64.9 | 18 | 0.063 | 0 | 0 | 12 | 0.018 | 0.081 | 0.13 | 295.3 | 189.4 |
| moli | 41 | 80.9 | 35 | 0.097 | 0 | 0 | 24 | 0.043 | 0.14 | 0.18 | 265.6 | 157.5 |

JVM GC is sampled by one `jstat -gc -t <backendPid> 2000` process per arm, started with the RSS sampler after the discarded warm-up and stopped with it; jstat reads the JVM hsperfdata counters from outside the process (no attach, no forced safepoint). Counts and times are the delta between the first and last sample; `GC % of arm` divides that delta by the arm wall clock. `jstat samples = 0` means jstat was unavailable or no backend pid could be resolved on the server port.

chrome waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak (sampled) | In-flight peak (task timestamps) | Starts/s | Median task (s) | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|---|---|---|
| wave-01 | 160 | 160 | 0 | 0 | 0 | 25 | 32 | 8 | 4 | 23 | 47 |

chrome task span 23 s (task timestamps) vs wall clock 64.1 s; in-flight peak 25 sampled / 32 from task timestamps, of requested 32; starts 8/s, median task 4 s.

Concurrency here is what the batch actually sustained, not what the shape declares: with a paced start each page's slot time is `start rate x page duration`, so a wave that admits fewer driver slots than the shape reports a lower in-flight peak. Runs below 80% of the effective shape are rejected by the harness (`-MinInFlightRatio`) rather than reported as an N-way load.

moli waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak (sampled) | In-flight peak (task timestamps) | Starts/s | Median task (s) | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|---|---|---|
| wave-01 | 160 | 160 | 0 | 0 | 0 | 32 | 32 | 5.52 | 6 | 33 | 62.5 |

moli task span 33 s (task timestamps) vs wall clock 79.5 s; in-flight peak 32 sampled / 32 from task timestamps, of requested 32; starts 5.52/s, median task 6 s.

Concurrency here is what the batch actually sustained, not what the shape declares: with a paced start each page's slot time is `start rate x page duration`, so a wave that admits fewer driver slots than the shape reports a lower in-flight peak. Runs below 80% of the effective shape are rejected by the harness (`-MinInFlightRatio`) rather than reported as an N-way load.

Page store HTML files (informational, not a completion check): before 0, after 0
