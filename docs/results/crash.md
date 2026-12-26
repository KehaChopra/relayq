# Worker crashes

Three workers, 5 s lease, one worker killed with SIGKILL mid-run. 10 rounds of 3000 jobs.

| Measure | Result |
|---|---|
| Jobs submitted | 30000 |
| Jobs delivered at least once | 30000 |
| Jobs lost | 0 |
| Jobs the killed workers were running | 153 |
| Extra (duplicate) deliveries | 142 |
| Time until those jobs were finished by others | median 5.6 s, worst 6.2 s |

Duplicates are expected. A worker that dies after delivering but before recording it leaves
a job that has to be delivered again. Receivers should ignore job IDs they have already seen.

Machine: Mac OS X aarch64, 8 cores, Java 25. Everything ran on this one machine.
