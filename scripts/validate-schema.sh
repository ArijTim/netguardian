#!/usr/bin/env bash
# Applies every Flyway migration to a throwaway PostgreSQL 16 container, through the same
# init script and per-service roles used in Docker Compose. Exits non-zero on any SQL error.
# Usage: scripts/validate-schema.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NAME="netguardian-schema-check-$$"
PW="schema-check-only"

cleanup() { docker rm -f "$NAME" >/dev/null 2>&1 || true; }
trap cleanup EXIT

MSYS_NO_PATHCONV=1 docker run -d --name "$NAME" \
  -e POSTGRES_DB=netguardian -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD="$PW" \
  -e AUTH_DB_PASSWORD="$PW" -e INVENTORY_DB_PASSWORD="$PW" -e MONITORING_DB_PASSWORD="$PW" \
  -e INCIDENT_DB_PASSWORD="$PW" -e ANALYTICS_DB_PASSWORD="$PW" \
  -v "$ROOT/infra/postgres/init:/docker-entrypoint-initdb.d:ro" \
  postgres:16-alpine >/dev/null

echo "Waiting for PostgreSQL..."
for _ in $(seq 1 60); do
  if docker exec "$NAME" pg_isready -U postgres -d netguardian >/dev/null 2>&1 \
     && docker exec "$NAME" psql -U postgres -d netguardian -tAc "SELECT 1 FROM pg_roles WHERE rolname='analytics_svc'" 2>/dev/null | grep -q 1; then
    break
  fi
  sleep 1
done

apply() { # role dir
  local role="$1" dir="$2"
  for f in $(ls "$ROOT/$dir"/V*__*.sql | sort -V); do
    echo "  [$role] $(basename "$f")"
    docker exec -i -e PGPASSWORD="$PW" "$NAME" \
      psql -h 127.0.0.1 -U "$role" -d netguardian -v ON_ERROR_STOP=1 -q < "$f" >/dev/null
  done
}

M=src/main/resources/db/migration
apply auth_svc       "backend/auth-service/$M"
apply inventory_svc  "backend/device-service/$M"
apply monitoring_svc "backend/monitoring-service/$M"
apply incident_svc   "backend/incident-service/$M"

echo "Smoke checks..."
docker exec -i -e PGPASSWORD="$PW" "$NAME" psql -h 127.0.0.1 -U analytics_svc -d netguardian -v ON_ERROR_STOP=1 -qtA <<'SQL'
SELECT 'tables=' || count(*) FROM information_schema.tables
 WHERE table_schema IN ('auth','inventory','monitoring','incident') AND table_type = 'BASE TABLE';
SELECT 'analytics can read incident: ' || count(*) FROM incident.incident;
SELECT 'analytics can read metric_history: ' || count(*) FROM monitoring.metric_history;
SQL

# Analytics must NOT read credentials.
if docker exec -i -e PGPASSWORD="$PW" "$NAME" psql -h 127.0.0.1 -U analytics_svc -d netguardian -qtA \
     -c "SELECT 1 FROM inventory.device_credential" >/dev/null 2>&1; then
  echo "FAIL: analytics_svc can read inventory.device_credential" >&2; exit 1
fi
echo "analytics denied on device_credential: OK"

# Partition maintenance round-trip.
docker exec -i -e PGPASSWORD="$PW" "$NAME" psql -h 127.0.0.1 -U monitoring_svc -d netguardian -v ON_ERROR_STOP=1 -qtA <<'SQL'
INSERT INTO metric (device_id, metric_key, unit, source) VALUES (gen_random_uuid(), 'icmp.rtt_avg_ms', 'ms', 'SIMULATED');
INSERT INTO metric_history (metric_id, ts, value) SELECT id, now(), 12.5 FROM metric;
SELECT 'rows in default partition (expect 0): ' || count(*) FROM ONLY metric_history_default;
SELECT 'partitions created again (expect 0): ' || ensure_daily_partitions('metric_history', 3);
SELECT 'partitions dropped with future cutoff: ' || drop_partitions_before('metric_history', now() + interval '10 days');
SQL
echo "Schema validation passed."
