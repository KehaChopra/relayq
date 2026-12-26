#!/usr/bin/env bash
# Runs one experiment and writes docs/results/<name>.md. Usage: scripts/experiments.sh scaling|crash|index|load|cleanup
# "load" needs k6 on the PATH, or its location in K6. Run one at a time: they compete for the CPU.
set -euo pipefail
cd "$(dirname "$0")/.."
./mvnw -q -B package -DskipTests
./mvnw -q -B dependency:build-classpath -Dmdep.outputFile=target/classpath.txt -Dmdep.includeScope=test
exec java -cp "target/test-classes:target/classes:$(cat target/classpath.txt)" \
  io.github.kehachopra.relayq.experiments.Experiments "$1"
