# Chrome concurrent tab probe

page: `data-url (hermetic)` | timeout: 45 s | selector: `` | connection: `browser-ws-plus-per-tab-page-ws`

| N tabs | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) | procs |
|---|---|---|---|---|---|---|---|
| 1 | 1 | 0 | 0.03 | 0.03 | 0.03 | 480.4 | 11 |
| 2 | 2 | 0 | 0.04 | 0.04 | 0.04 | 485.6 | 11 |
| 4 | 4 | 0 | 0.05 | 0.05 | 0.05 | 491.5 | 11 |
