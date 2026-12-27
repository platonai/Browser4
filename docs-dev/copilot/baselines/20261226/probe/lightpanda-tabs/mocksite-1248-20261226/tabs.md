# lightpanda concurrent tab probe

page: `http://localhost:18080/ec/dp/B0E000001` | timeout: 120 s | selector: `#productTitle` | connection: `single-root-connection`

| N tabs | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) |
|---|---|---|---|---|---|---|
| 1248 | 1248 | 0 | 11.14 | 11.49 | 11.57 | 27.8 |
