# Chrome concurrent tab probe

page: `http://localhost:18080/ec/dp/B0E000001` | timeout: 45 s | selector: `#productTitle` | connection: `browser-ws-plus-per-tab-page-ws`

| N tabs | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) | procs |
|---|---|---|---|---|---|---|---|
| 1 | 1 | 0 | 0.2 | 0.2 | 0.2 | 487 | 11 |
| 2 | 2 | 0 | 0.1 | 0.1 | 0.1 | 492.2 | 11 |
| 4 | 4 | 0 | 0.1 | 0.1 | 0.1 | 502.4 | 11 |
| 8 | 8 | 0 | 0.17 | 0.2 | 0.2 | 512.5 | 11 |
