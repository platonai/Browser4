# Swarm throughput comparison

site: `mock` | pages: 160 | concurrency: 160 | waves: 1
commit: `59fddce9212a8dccef70b562d2ea3fa58b7773c4` | dirty: True | chrome: 159.0.8154.113 | moli: moli 1.1.32 | java: java version "25.0.3" 2026-04-21 LTS
server opts: `-Dmoli.block-private-networks=false -Dbrowser4.diagnosis=true -Dbrowser4.diag.skipRpaWait=true`

| Arm | Effective shape | In flight (declared / observed) | Wall clock (s) | Pages | Pages/min | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|---|---|---|---|
| moli (product swarm) | 4 contexts x 8 tabs (requested 4 x 8) | 32 / 32 | 43 | 160 / 160 ok, 0 failed, 0 pending, 0 unaccounted | 223.3 | 865.6 | 785.5 | 4 |

RSS is the summed working set of the engine processes this run owns (command line under `.browser4` or the run output dir), sampled every 2 s during the measured waves. The discarded warm-up is excluded, so the peak describes steady-state loading, not cold start.

| Arm | Scope | Peak MiB | Avg MiB | Peak procs |
|---|---|---|---|---|
| moli | total | 865.6 | 785.5 | 4 |
| moli | renderer (--type=renderer) |  |  | 0 |
| moli | browser/UI (no --type=) | 865.6 | - | 4 |

moli renders every tab inside its single per-context process, so it has no `--type=renderer` child: its renderer row stays 0 by design and its browser/UI row is the whole engine. Contrast the chrome *renderer* row with the moli *total* row for page-rendering memory, and the totals for whole-engine cost.

| Arm | CPU peak % | CPU avg % | Backend CPU peak % | Backend CPU avg % | MockSite p50 ms | MockSite p95 ms | MockSite max ms |
|---|---|---|---|---|---|---|---|
| moli | 53 | 32.6 | 237 | 98.2 | 2.6 | 10.2 | 247.3 |

CPU and probe latency share the 2 s sampler with RSS: CPU is Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime; backend CPU is the backend JVM process on the server port (PercentProcessorTime); MockSite latency is one HTTP GET to `-MockBase` per tick (only for `-Site mock`). The probe adds one request per tick and is an E-tier attribution input, not a throughput metric.

| Arm | jstat samples | GC window (s) | Young GC | Young GC time (s) | Full GC | Full GC time (s) | Concurrent GC | Concurrent time (s) | Total GC time (s) | GC % of arm | Heap used peak (MiB) | Old used peak (MiB) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| moli | 22 | 43 | 36 | 0.091 | 0 | 0 | 24 | 0.03 | 0.121 | 0.28 | 255.6 | 155.7 |

JVM GC is sampled by one `jstat -gc -t <backendPid> 2000` process per arm, started with the RSS sampler after the discarded warm-up and stopped with it; jstat reads the JVM hsperfdata counters from outside the process (no attach, no forced safepoint). Counts and times are the delta between the first and last sample; `GC % of arm` divides that delta by the arm wall clock. `jstat samples = 0` means jstat was unavailable or no backend pid could be resolved on the server port.

moli waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak (sampled) | In-flight peak (task timestamps) | Starts/s | Median task (s) | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|---|---|---|
| wave-01 | 160 | 160 | 0 | 0 | 0 | 31 | 32 | 6.15 | 5 | 30 | 38.3 |

moli task span 30 s (task timestamps) vs wall clock 43 s; in-flight peak 31 sampled / 32 from task timestamps, of requested 32; starts 6.15/s, median task 5 s.

Concurrency here is what the batch actually sustained, not what the shape declares: with a paced start each page's slot time is `start rate x page duration`, so a wave that admits fewer driver slots than the shape reports a lower in-flight peak. Runs below 80% of the effective shape are rejected by the harness (`-MinInFlightRatio`) rather than reported as an N-way load.

Page store HTML files (informational, not a completion check): before 0, after 0
