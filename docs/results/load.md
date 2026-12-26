# Live load

k6 submitted 500 jobs/sec for 30 s while 4 workers delivered them to a receiver taking 50 ms.

| Measure | Result |
|---|---|
| Jobs submitted and delivered | 15001 |
| Submit to delivered, p50 | 100 ms |
| Submit to delivered, p95 | 198 ms |

k6's own view of the submit API:

```text
checks_succeeded...: 100.00% 15001 out of 15001
http_req_duration..............: med=495µs    p(95)=6.44ms p(99)=42.82ms
http_req_failed................: 0.00%  0 out of 15001
http_reqs......................: 15001  500.027583/s
```

Machine: Mac OS X aarch64, 8 cores, Java 25. Everything ran on this one machine.
