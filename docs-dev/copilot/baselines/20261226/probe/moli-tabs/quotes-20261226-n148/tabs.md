# moli concurrent tab probe

page: `https://quotes.toscrape.com/js/` | timeout: 45 s | selector: `div.quote`

| N tabs | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) |
|---|---|---|---|---|---|---|
| 1 | 1 | 0 | 1.6 | 1.6 | 1.6 | 59 |
| 2 | 2 | 0 | 0.81 | 0.81 | 0.81 | 65.5 |
| 4 | 4 | 0 | 0.79 | 1.06 | 1.06 | 76.3 |
| 8 | 8 | 0 | 1.07 | 1.08 | 1.08 | 96.9 |
