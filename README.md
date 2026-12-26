# RelayQ

[![CI](https://github.com/KehaChopra/relayq/actions/workflows/ci.yml/badge.svg)](https://github.com/KehaChopra/relayq/actions/workflows/ci.yml)

A fault-tolerant distributed job queue in Java and PostgreSQL. Apps hand it slow or unreliable work, here
delivering webhooks, and several workers complete it in parallel. If a worker crashes, others finish its jobs.

```mermaid
flowchart LR
  C[Client] -->|POST /jobs| A[API]
  A --> P[(PostgreSQL)]
  P <--> W1[Worker 1]
  P <--> W2[Worker 2]
  P <--> W3[Worker N]
  W1 & W2 & W3 -->|signed POST| R[Receiver]
```

## What it does

- **Parallel workers:** jobs are claimed with `FOR UPDATE SKIP LOCKED`, so workers do not block each other
- **Crash recovery:** running jobs hold a lease that must be renewed; expired jobs go back in the queue
- **Stale-worker protection:** a fencing token rejects results from a worker that has lost its lease
- **Retries:** exponential backoff with full jitter, then a dead state with manual retry
- **Safe resubmission:** repeating a request with the same idempotency key creates only one job
- **Secure delivery:** HMAC-signed requests, sent only to allowlisted hosts
- **Cleanup:** old succeeded jobs are deleted in small batches; dead jobs are kept for inspection
- **Monitoring:** Prometheus metrics and a Grafana dashboard

Delivery is **at least once**, not exactly once. [DESIGN.md](docs/DESIGN.md) explains why, along with the
other decisions and the known limits.

## Results

Measured on one 8-core Apple M1 laptop that also ran the database and a test receiver taking 50 ms per request.

| Experiment | Result |
|---|---|
| [Crashes](docs/results/crash.md): a busy worker killed in each of 10 rounds | 0 of 30,000 jobs lost, 142 delivered more than once |
| [Recovery](docs/results/crash.md): 5 s lease | Abandoned jobs finished in 5.6 s (median) |
| [Scaling](docs/results/scaling.md): 1 to 8 workers | 276 to 1,638 jobs/sec |
| [Live load](docs/results/load.md): 500 jobs/sec, 4 workers | 198 ms p95 from submission to delivery |
| [Partial index](docs/results/index.md): 1 million finished jobs | p95 claim time 169.7 ms to 5.4 ms |
| [Cleanup](docs/results/cleanup.md): 500,000 old jobs deleted in batches, not all at once | Longest transaction 1568 ms to 24 ms |

Run them yourself with `./scripts/experiments.sh scaling`, `crash`, `index`, `load` or `cleanup`.

## Run it

You need Docker with Compose. Copy the settings file and fill in all four values:

```bash
cp .env.example .env
```

Start the API, three workers, the database, a test receiver that fails 10% of requests, and monitoring:

```bash
docker compose up -d --build
```

Submit a job, using the API key from your `.env`:

```bash
curl localhost:8080/jobs \
  -H "X-Api-Key: YOUR_API_KEY" \
  -H "Idempotency-Key: order-42-paid" \
  -H "Content-Type: application/json" \
  -d '{"targetUrl": "http://receiver:9000/hook", "payload": {"order": 42, "event": "paid"}}'
```

Then open Grafana at <http://localhost:3000>, or run `./scripts/smoke.sh` to submit 200 jobs and kill a worker
partway through. To run it on EC2, see [AWS.md](docs/AWS.md).

## API

Every request needs an `X-Api-Key` header.

| Request | Purpose |
|---|---|
| `POST /jobs` | Submit a job. Needs `Idempotency-Key`. Optional: `maxAttempts` (default 5), `delaySeconds` |
| `GET /jobs/{id}` | See a job's status, attempts and last error |
| `GET /jobs?status=DEAD` | List jobs by status |
| `POST /jobs/{id}/retry` | Run a dead job again |

## Tests

```bash
./mvnw test
```

Needs a JDK, version 21 or later, but not Docker: the tests start their own PostgreSQL server.

## Built with

Java 21, Spring Boot, PostgreSQL, Flyway, Micrometer, Prometheus, Grafana, JUnit, k6, Docker Compose and GitHub Actions
