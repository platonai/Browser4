# Swarm throughput comparison

site: `mock` | pages: 32 | concurrency: 32 | waves: 1
commit: `ce95033503e4e52ac8d682b78888cf56a2f49c53` | dirty: True | chrome: 159.0.8154.113 | moli: moli 1.1.32 | java: openjdk version "17.0.14" 2025-01-21
server opts: `-Dmoli.block-private-networks=false -Dbrowser4.diagnosis=true`

| Arm | Effective shape | In flight | Wall clock (s) | Pages | Pages/min | Peak RSS (MiB) | Avg RSS (MiB) | Peak procs |
|---|---|---|---|---|---|---|---|---|
| chrome (product swarm) | 4 contexts x 8 tabs | 32 | 34 | 32 / 32 ok | 56.5 | 8093.1 | 6914.1 | 124 |
| moli (product swarm) | 4 contexts x 8 tabs (requested 4 x 8) | 32 | 33.1 | 32 / 32 ok, 0 failed, 0 pending, 0 unaccounted | 58 | 700.5 | 638.2 | 4 |

RSS is the summed working set of the engine processes this run owns (command line under `.browser4` or the run output dir), sampled every 2 s during the measured waves. The discarded warm-up is excluded, so the peak describes steady-state loading, not cold start.

| Arm | Scope | Peak MiB | Avg MiB | Peak procs |
|---|---|---|---|---|
| chrome | total | 8093.1 | 6914.1 | 124 |
| chrome | renderer (--type=renderer) | 6355.2 | 5197.6 | 104 |
| chrome | browser/UI (no --type=) | 729.7 | - | 4 |
| moli | total | 700.5 | 638.2 | 4 |
| moli | renderer (--type=renderer) |  |  | 0 |
| moli | browser/UI (no --type=) | 700.5 | - | 4 |

moli renders every tab inside its single per-context process, so it has no `--type=renderer` child: its renderer row stays 0 by design and its browser/UI row is the whole engine. Contrast the chrome *renderer* row with the moli *total* row for page-rendering memory, and the totals for whole-engine cost.

| Arm | CPU peak % | CPU avg % | Backend CPU peak % | Backend CPU avg % | MockSite p50 ms | MockSite p95 ms | MockSite max ms |
|---|---|---|---|---|---|---|---|
| chrome | 27 | 17.2 | 31 | 8.8 | 1.5 | 2.7 | 43.7 |
| moli | 35 | 16.1 | 67 | 16.9 | 2 | 2.4 | 47.8 |

CPU and probe latency share the 2 s sampler with RSS: CPU is Win32_PerfFormattedData_PerfOS_Processor(_Total).PercentProcessorTime; backend CPU is the backend JVM process on the server port (PercentProcessorTime); MockSite latency is one HTTP GET to `-MockBase` per tick (only for `-Site mock`). The probe adds one request per tick and is an E-tier attribution input, not a throughput metric.

| Arm | jstat samples | GC window (s) | Young GC | Young GC time (s) | Full GC | Full GC time (s) | Concurrent GC | Concurrent time (s) | Total GC time (s) | GC % of arm | Heap used peak (MiB) | Old used peak (MiB) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| chrome | 19 | 36.3 | 5 | 0.013 | 0 | 0 | 2 | 0.006 | 0.021 | 0.06 | 245.9 | 128.8 |
| moli | 18 | 35.4 | 7 | 0.018 | 0 | 0 | 6 | 0.015 | 0.034 | 0.1 | 205.4 | 111.3 |

JVM GC is sampled by one `jstat -gc -t <backendPid> 2000` process per arm, started with the RSS sampler after the discarded warm-up and stopped with it; jstat reads the JVM hsperfdata counters from outside the process (no attach, no forced safepoint). Counts and times are the delta between the first and last sample; `GC % of arm` divides that delta by the arm wall clock. `jstat samples = 0` means jstat was unavailable or no backend pid could be resolved on the server port.

chrome waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 32 | 32 | 0 | 0 | 0 | 32 | 27 | 31.9 |

chrome task span 27 s (task timestamps) vs wall clock 34 s; in-flight peak 32 of requested 32.

moli waves:

| Wave | Pages | OK | Failed | Pending | Unaccounted | In-flight peak | Task span (s) | Wall clock (s) |
|---|---|---|---|---|---|---|---|---|
| wave-01 | 32 | 32 | 0 | 0 | 0 | 32 | 27 | 31.6 |

moli task span 27 s (task timestamps) vs wall clock 33.1 s; in-flight peak 32 of requested 32.

Page store HTML files (informational, not a completion check): before 1859, after 1859
