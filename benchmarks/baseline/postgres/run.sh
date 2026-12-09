#!/usr/bin/env bash
# B3 PostgreSQL baseline. Loads the mizan-gen data set, runs the mizan query and checksums the
# result with the same code the AppRook driver uses. Load and query times are reported separately:
# AppRook reads the chunk files on every run, PostgreSQL needs the load once.
#
#   PGURL=postgresql://user@host:5432/db benchmarks/baseline/postgres/run.sh <data-dir> [runs=3]
set -euo pipefail
DATA=$(cd "${1:?data dir}" && pwd); RUNS=${2:-3}
HERE=$(cd "$(dirname "$0")/../.." && pwd)
CP="$HERE/target/approok-benchmarks-0.2.1.jar:$HERE/target/dependency/*"
PSQL=(psql "${PGURL:?set PGURL}" -X -q -v ON_ERROR_STOP=1)
OUT="$HERE/results/postgres"; mkdir -p "$OUT"
now() { date +%s.%N; }

"${PSQL[@]}" -f "$HERE/baseline/postgres/schema.sql"
t0=$(now)
find "$DATA" -name 'part-*.csv' | sort | while read -r f; do
  "${PSQL[@]}" -c "\\copy journal FROM '$f' WITH (FORMAT csv)"
done
"${PSQL[@]}" -c "ANALYZE journal"
t1=$(now)
rows=$("${PSQL[@]}" -At -c "SELECT count(*) FROM journal")
settings=$("${PSQL[@]}" -At -c "SELECT string_agg(name || '=' || setting, ' ') FROM pg_settings WHERE name IN ('max_parallel_workers_per_gather','max_parallel_workers','work_mem','shared_buffers','jit')")
version=$("${PSQL[@]}" -At -c "SHOW server_version")
echo "loaded $rows rows in $(echo "$t1 - $t0" | bc) s"

for i in $(seq 1 "$RUNS"); do
  q0=$(now)
  "${PSQL[@]}" -c "\\copy ($(grep -v '^--' "$HERE/baseline/postgres/mizan.sql" | tr '\n' ' ')) TO '$OUT/mizan.csv' WITH (FORMAT csv)"
  q1=$(now)
  echo "run $i: query $(echo "$q1 - $q0" | bc) s"
done
sum=$(java -cp "$CP" com.approok.bench.Bench mizan-checksum --csv="$OUT/mizan.csv" 2>/dev/null)
echo "$sum"
cat > "$OUT/b3-postgres-$(date -u +%Y-%m-%dT%H-%M-%SZ).json" <<JSON
{"benchmark":"b3-postgres","rows":$rows,"loadSeconds":$(echo "$t1 - $t0" | bc),"lastQuerySeconds":$(echo "$q1 - $q0" | bc),
 "serverVersion":"$version","settings":"$settings","checksum":$sum}
JSON
