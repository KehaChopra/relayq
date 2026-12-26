# Design

## Overview

```mermaid
flowchart LR
  C[Client] -->|POST /jobs| A[API]
  A -->|insert| P[(PostgreSQL)]
  W1[Worker 1] <-->|claim, renew, finish| P
  W2[Worker 2] <-->|claim, renew, finish| P
  W3[Worker N] <-->|claim, renew, finish| P
  W1 & W2 & W3 -->|signed POST| R[Receiver]
```

The API and workers are the same program with different settings. Workers never talk to each other.
PostgreSQL is the only shared state, and every state change is one SQL statement in
[JobRepository](../src/main/java/io/github/kehachopra/relayq/job/JobRepository.java).

## Job states

```mermaid
stateDiagram-v2
  [*] --> QUEUED: submitted
  QUEUED --> RUNNING: claimed (attempts + 1, lease_token + 1)
  RUNNING --> SUCCEEDED: 2xx
  RUNNING --> QUEUED: temporary failure, or lease expired
  RUNNING --> DEAD: permanent failure, or no attempts left
  DEAD --> QUEUED: manual retry
```

## Guarantees

**A job is delivered at least once while it has attempts left.** It is not exactly once. A worker can
deliver a webhook and crash before recording it, and nobody can tell that apart from never having
delivered it. The job runs again, so receivers should ignore an `X-RelayQ-Job-Id` they have already seen.

**A submission with the same idempotency key creates one job.** The unique constraint decides the winner,
so this holds even for simultaneous requests. It lasts until the job is cleaned up. Reusing a key with a different request returns 409.

**Only the latest claim can record a result.** See "Stale workers" below.

Ordering is not guaranteed. Jobs start roughly in `run_at` order but run in parallel.

## Key decisions

### Claiming with `FOR UPDATE SKIP LOCKED`

With plain `FOR UPDATE`, workers would queue up behind each other for the same first rows.
`SKIP LOCKED` lets each step past rows being claimed by someone else. The row locks last only for the
short claim statement, not while the job runs.

### Leases instead of long transactions

Holding a transaction open while a job runs would also release the job on a crash. But it would tie up a
database connection per running job and hold back PostgreSQL's vacuum. A lease is just a timestamp:

- A claim sets `lease_until` 30 seconds ahead, and the worker renews it every 10 seconds.
- If a worker dies, renewals stop. Any other worker's sweep then puts the job back in the queue.
- All times come from PostgreSQL's clock, so worker clocks do not have to agree.

A shorter lease recovers faster, but makes it easier for a brief pause to look like a crash.

### Stale workers

A worker can freeze, lose its lease, and wake up after another worker has taken over. `lease_token` goes
up on every claim, and a result is recorded only if the token still matches. This is a fencing token.

Checking `attempts` instead would nearly work, but a manual retry resets it to zero, so an old claim could
match again. `LeaseTest.manualRetryDoesNotMakeAnOldClaimValidAgain` covers this.

The token protects RelayQ's own records. It cannot take back a webhook the stale worker already sent.

### Retries

Timeouts, connection errors, 408, 429 and 5xx are retried. Other responses would fail the same way again,
so the job is dead at once. Waits use exponential backoff with full jitter, so jobs that failed together
do not all return together. A crash counts as an attempt, so a job that keeps killing its worker stops.

### Partial indexes

Most rows are finished jobs. The ready, lease and dead indexes each cover only rows in that state, so they
stay small as history grows. The cleanup index covers succeeded jobs, so it is as large as the kept history. The effect is measured in [results/index.md](results/index.md).

### Cleanup

Succeeded jobs are deleted after 7 days, 1,000 at a time, with a commit after each batch. Dead jobs are kept,
because someone may want to inspect or retry them.

One large delete finishes sooner, but it is a single long transaction. That holds back vacuum, and a failure
near the end undoes all of it. Batches take longer in total, but an interrupted run keeps its progress. See
[results/cleanup.md](results/cleanup.md).

Deleting a job also frees its idempotency key, so **the retention period is how long duplicates are blocked**.
It must be longer than any client keeps retrying a submission.


- API requests need a key, compared in constant time. The API will not start without one.
- Webhooks go only to allowlisted hosts and redirects are not followed, so a job cannot be used to reach
  internal services such as the cloud metadata address (SSRF).
- Deliveries are signed with HMAC-SHA256 over the timestamp and body.
- Metrics are on a separate port, which Compose does not publish.

## Limits

- **PostgreSQL is a single point of failure** and, eventually, the bottleneck. Every job costs at least
  three writes: insert, claim and finish.
- **Cleanup deletes rows one batch at a time.** At very high volume, dropping whole partitions is cheaper.
- **One slow receiver can fill every slot.** There are no per-receiver limits or priorities.
- **One API key for everyone.** There are no separate users or tenants.
- **Polling adds delay.** An idle worker checks every 200 ms. `LISTEN/NOTIFY` would reduce this.

## Why not Kafka or SQS?

For high volume or many consumers, use one. PostgreSQL fits when the volume is moderate and the app already
has a database: there is one less system to run, and each job's state can be queried with SQL.
