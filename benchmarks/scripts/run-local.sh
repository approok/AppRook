#!/usr/bin/env bash
# Smoke test on one machine: one discovery JVM, N worker JVMs, one driver JVM, all on loopback.
# Numbers from this script only show that the harness works. They are not publishable: every
# JVM shares the same CPUs and there is no real network between them.
#
#   benchmarks/scripts/run-local.sh b1 [workers=2] [extra driver args...]
#   benchmarks/scripts/run-local.sh b3 [workers=2] [extra driver args...]   (needs mizan-gen first, see README)
set -euo pipefail
BENCH=${1:?b1 or b3}; shift
WORKERS=${1:-2}; [ $# -gt 0 ] && shift
HERE=$(cd "$(dirname "$0")/.." && pwd)
CP="$HERE/target/approok-benchmarks-0.2.1.jar:$HERE/target/dependency/*"
DATA=${DATA:-$HERE/target/mizan-data}
HTTP_PORT=${HTTP_PORT:-18080}
JAVA_OPTS=${JAVA_OPTS:--Xms512m -Xmx1g -XX:+UseG1GC}
LOGS="$HERE/target/local-logs"; mkdir -p "$LOGS"
DISC="http://127.0.0.1:$HTTP_PORT/discovery/"
export APPROOK_BENCH_COMMIT=${APPROOK_BENCH_COMMIT:-$(git -C "$HERE" rev-parse --short HEAD 2>/dev/null || echo unknown)}

pids=()
cleanup() { for p in "${pids[@]}"; do kill "$p" 2>/dev/null || true; done; wait 2>/dev/null || true; }
trap cleanup EXIT

wait_for() { # file pattern
  for _ in $(seq 1 120); do grep -q "$2" "$1" 2>/dev/null && return 0; sleep 0.5; done
  echo "Timed out waiting for '$2' in $1"; tail -20 "$1"; exit 1
}

java $JAVA_OPTS -cp "$CP" com.approok.bench.Bench discovery --http-port="$HTTP_PORT" --name=discovery >"$LOGS/discovery.log" 2>&1 &
pids+=($!)
wait_for "$LOGS/discovery.log" "DISCOVERY READY"
DISC=$(grep -o 'DISCOVERY READY .*' "$LOGS/discovery.log" | awk '{print $3}')

for i in $(seq 1 "$WORKERS"); do
  extra=()
  [ "$BENCH" = b3 ] && extra=(--data="$DATA" --parallel="${PARALLEL:-2}")
  java $JAVA_OPTS -cp "$CP" com.approok.bench.Bench worker --discovery="$DISC" --name="worker-$i" \
       --context-threads="${CONTEXT_THREADS:-2}" --worker-threads="${CONTEXT_THREADS:-2}" "${extra[@]}" >"$LOGS/worker-$i.log" 2>&1 &
  pids+=($!)
done
for i in $(seq 1 "$WORKERS"); do wait_for "$LOGS/worker-$i.log" "WORKER READY"; done

dextra=()
[ "$BENCH" = b3 ] && dextra=(--data="$DATA")
java $JAVA_OPTS -cp "$CP" com.approok.bench.Bench driver "$BENCH" --discovery="$DISC" --name=driver-1 \
     --expect-workers="$WORKERS" --results="$HERE/results/local" "${dextra[@]}" "$@" 2>&1 | tee "$LOGS/driver-$BENCH.log" \
     | grep -E "^(B1|B3|  t=|    chunks|RESULT|Exception|\tat |Caused)" || true
