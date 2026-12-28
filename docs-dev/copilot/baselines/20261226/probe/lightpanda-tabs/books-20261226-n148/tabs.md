# lightpanda concurrent tab probe

page: `https://books.toscrape.com/` | timeout: 45 s | selector: `.product_pod`

| N tabs | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) |
|---|---|---|---|---|---|---|
| 1 | 1 | 0 | 17.75 | 17.75 | 17.75 | 25.7 |
| 2 | 2 | 0 | 17.95 | 17.95 | 17.95 | 30.9 |
| 4 | 4 | 0 | 20.38 | 20.38 | 20.38 | 32 |
| 8 | 8 | 0 | 22.83 | 25.35 | 25.35 | 33.8 |
