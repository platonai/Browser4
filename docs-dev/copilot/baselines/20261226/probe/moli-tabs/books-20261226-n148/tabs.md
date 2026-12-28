# moli concurrent tab probe

page: `https://books.toscrape.com/` | timeout: 45 s | selector: `.product_pod`

| N tabs | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) |
|---|---|---|---|---|---|---|
| 1 | 1 | 0 | 0.79 | 0.79 | 0.79 | 51 |
| 2 | 2 | 0 | 0.34 | 0.34 | 0.34 | 56.9 |
| 4 | 4 | 0 | 0.37 | 0.41 | 0.41 | 64.7 |
| 8 | 8 | 0 | 0.44 | 0.55 | 0.55 | 81.9 |
