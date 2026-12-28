# lightpanda concurrent tab probe

page: `https://scrapeme.live/shop/` | timeout: 45 s | selector: `li.product`

| N tabs | with content | empty | p50 (s) | p90 (s) | max (s) | RSS (MiB) |
|---|---|---|---|---|---|---|
| 1 | 1 | 0 | 2.95 | 2.95 | 2.95 | 33.2 |
| 2 | 2 | 0 | 3.71 | 3.71 | 3.71 | 34.6 |
| 4 | 4 | 0 | 4.53 | 5.59 | 5.59 | 36.5 |
| 8 | 8 | 0 | 8.64 | 10.22 | 10.22 | 39.7 |
