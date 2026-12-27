# moli concurrent tab probe

page: `https://scrapeme.live/shop/` | timeout: 45 s | selector: `li.product`

| N tabs | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) |
|---|---|---|---|---|---|---|
| 1 | 1 | 0 | 3.31 | 3.31 | 3.31 | 71.6 |
| 2 | 2 | 0 | 3.75 | 3.75 | 3.75 | 87.2 |
| 4 | 4 | 0 | 6.47 | 6.48 | 6.48 | 113.1 |
| 8 | 8 | 0 | 11.16 | 12.01 | 12.01 | 163.3 |
