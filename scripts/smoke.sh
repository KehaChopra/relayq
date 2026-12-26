#!/usr/bin/env bash
# End-to-end check of the Docker Compose stack: submits jobs, kills a worker, expects every job delivered.
set -euo pipefail
cd "$(dirname "$0")/.."
set -a; source .env; set +a
JOBS=200
RUN="smoke-$(date +%s)"
delivered() { curl -sf localhost:9000/stats | sed -E 's/.*"unique":([0-9]+).*/\1/'; }

for _ in $(seq 60); do
  curl -sf -H "X-Api-Key: $RELAYQ_API_KEY" "localhost:8080/jobs?status=DEAD" >/dev/null && break
  sleep 2
done
before=$(delivered)
for i in $(seq $JOBS); do
  curl -sf -o /dev/null localhost:8080/jobs -H "X-Api-Key: $RELAYQ_API_KEY" -H "Idempotency-Key: $RUN-$i" \
    -H 'Content-Type: application/json' \
    -d "{\"targetUrl\":\"http://receiver:9000/hook\",\"payload\":{\"n\":$i},\"maxAttempts\":20}"
  if [ "$i" -eq 100 ]; then docker kill "$(docker compose ps -q worker | head -1)" >/dev/null; fi
done
for _ in $(seq 90); do
  now=$(( $(delivered) - before ))
  if [ "$now" -eq "$JOBS" ]; then echo "OK: all $JOBS jobs delivered, one worker killed"; exit 0; fi
  sleep 2
done
echo "FAILED: only $now of $JOBS jobs delivered" >&2
exit 1
