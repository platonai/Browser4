# lightpanda concurrent tab probe

page: `https://quotes.toscrape.com/js/` | timeout: 45 s | selector: `div.quote`

| N tabs | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) |
|---|---|---|---|---|---|---|
| 1 | 1 | 0 | 1.61 | 1.61 | 1.61 | 29.4 |
| 2 | 2 | 0 | 2.1 | 2.1 | 2.1 | 30.1 |
| 4 | 4 | 0 | 3.21 | 3.78 | 3.78 | 32.4 |
| 8 | 8 | 0 | 6.56 | 7.1 | 7.1 | 32.9 |
