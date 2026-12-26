# Cleaning up old jobs

Deleting 500,000 finished jobs while another connection keeps claiming 10 jobs at a time.

| | Total time | Longest transaction | Claim p50 | Claim p95 | Slowest claim |
|---|---|---|---|---|---|
| All at once | 1.6 s | 1568 ms | 6.9 ms | 11.2 ms | 24 ms |
| Batches of 1,000 | 4.0 s | 24 ms | 3.7 ms | 5.4 ms | 18 ms |

Machine: Mac OS X aarch64, 8 cores, Java 25. Everything ran on this one machine.
