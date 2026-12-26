# Scaling

16 slots per worker, 50 ms receiver latency. Median of 3 runs, after a warm-up.
"Ceiling" is slots / latency: the most that many workers could do with no overhead at all.

| Workers | Jobs per run | Jobs/sec | Ceiling | Speed-up |
|---|---|---|---|---|
| 1 | 1500 | 276 | 320 | 1.0x |
| 2 | 3000 | 540 | 640 | 2.0x |
| 4 | 6000 | 996 | 1280 | 3.6x |
| 8 | 12000 | 1638 | 2560 | 5.9x |

Machine: Mac OS X aarch64, 8 cores, Java 25. Everything ran on this one machine.
