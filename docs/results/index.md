# Partial index on ready jobs

200 claims of 10 jobs each, from a table holding 1,000,000 finished and 10,000 waiting jobs.

| | p50 | p95 |
|---|---|---|
| With `jobs_ready_idx` | 3.92 ms | 5.41 ms |
| Without it | 94.89 ms | 169.68 ms |

Machine: Mac OS X aarch64, 8 cores, Java 25. Everything ran on this one machine.
