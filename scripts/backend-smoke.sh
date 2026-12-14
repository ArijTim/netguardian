#!/usr/bin/env bash
# End-to-end smoke test of the Java backend WITHOUT Docker Compose:
# PostgreSQL 16 (container, real per-service roles) + Eureka + gateway + the 5 services as local JVMs.
# Every call goes through the gateway exactly like the frontend does. Cleans up everything on exit.
# Prerequisite: `cd backend && ./mvnw -DskipTests install` (jars in */target/app.jar).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BE="$ROOT/backend"
PG_NAME="netguardian-smoke-$$"
PG_PORT=55432
GW_PORT="${SMOKE_GATEWAY_PORT:-18080}"   # 8080 is often taken on dev machines
LOGS="$BE/target/smoke-logs"
mkdir -p "$LOGS"
PIDS=()

# Throwaway secrets for this run only.
DBPW="smoke-$(date +%s)"
export JWT_SECRET="smoke-jwt-secret-$(date +%s)-0123456789abcdef"
export INTERNAL_API_TOKEN="smoke-internal-$(date +%s)"
export CREDENTIALS_ENCRYPTION_KEY="$(head -c 32 /dev/urandom | base64)"
export ADMIN_PASSWORD="smoke-admin-2026"
export EUREKA_URL="http://localhost:8761/eureka"
export DB_URL="jdbc:postgresql://localhost:$PG_PORT/netguardian"

cleanup() {
  for pid in "${PIDS[@]}"; do kill "$pid" 2>/dev/null || true; done
  docker rm -f "$PG_NAME" >/dev/null 2>&1 || true
}
trap cleanup EXIT

echo "== PostgreSQL with per-service roles"
MSYS_NO_PATHCONV=1 docker run -d --name "$PG_NAME" -p "$PG_PORT:5432" \
  -e POSTGRES_DB=netguardian -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD="$DBPW" \
  -e AUTH_DB_PASSWORD="$DBPW" -e INVENTORY_DB_PASSWORD="$DBPW" -e MONITORING_DB_PASSWORD="$DBPW" \
  -e INCIDENT_DB_PASSWORD="$DBPW" -e ANALYTICS_DB_PASSWORD="$DBPW" \
  -v "$ROOT/infra/postgres/init:/docker-entrypoint-initdb.d:ro" postgres:16-alpine >/dev/null
for _ in $(seq 1 60); do
  docker exec "$PG_NAME" psql -U postgres -d netguardian -tAc "SELECT 1 FROM pg_roles WHERE rolname='analytics_svc'" 2>/dev/null | grep -q 1 && break
  sleep 1
done
sleep 2

start() { # name dir db_user [port]
  local name="$1" dir="$2" user="${3:-}" port="${4:-}"
  ( if [ -n "$user" ]; then export DB_USERNAME="$user" DB_PASSWORD="$DBPW"; fi
    if [ -n "$port" ]; then export PORT="$port"; fi
    exec java -Xmx256m -jar "$BE/$dir/target/app.jar" ) > "$LOGS/$name.log" 2>&1 &
  PIDS+=($!)
}
wait_health() { # name port
  for _ in $(seq 1 90); do
    curl -fsS "http://localhost:$2/actuator/health" >/dev/null 2>&1 && { echo "   $1 up"; return 0; }
    sleep 2
  done
  echo "!! $1 did not start — see $LOGS/$1.log"; tail -30 "$LOGS/$1.log"; exit 1
}

echo "== Starting services"
start discovery discovery-service; wait_health discovery 8761
start auth auth-service auth_svc
start device device-service inventory_svc
start monitoring monitoring-service monitoring_svc
start incident incident-service incident_svc
start analytics analytics-service analytics_svc
start gateway api-gateway "" "$GW_PORT"
for s in "auth 8081" "device 8082" "monitoring 8083" "incident 8084" "analytics 8085" "gateway $GW_PORT"; do wait_health $s; done

echo "== Waiting for Eureka registrations and gateway routes"
. "$ROOT/scripts/lib/wait-gateway.sh"
wait_gateway "http://localhost:$GW_PORT/api" "$ADMIN_PASSWORD"

GW=http://localhost:$GW_PORT/api
pass=0; fail=0
expect() { # description expected_status actual_status
  if [ "$2" = "$3" ]; then echo "   ok   $1 ($3)"; pass=$((pass+1)); else echo "   FAIL $1: expected $2 got $3"; fail=$((fail+1)); fi
}
code() { curl -s -o /tmp/ng-body.$$ -w '%{http_code}' "$@"; }

echo "== Scenario through the gateway"
expect "API without token is rejected" 401 "$(code $GW/devices)"
expect "/internal is never exposed" 404 "$(code $GW/internal/devices/monitorable)"
expect "login with wrong password" 401 "$(code -X POST $GW/auth/login -H 'Content-Type: application/json' -d '{"username":"admin","password":"nope-nope"}')"
expect "admin login" 200 "$(code -X POST $GW/auth/login -H 'Content-Type: application/json' -d "{\"username\":\"admin\",\"password\":\"$ADMIN_PASSWORD\"}")"
TOKEN=$(sed -E 's/.*"accessToken":"([^"]+)".*/\1/' /tmp/ng-body.$$)
A=(-H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json')
expect "create device" 201 "$(code -X POST $GW/devices "${A[@]}" -d '{"name":"smoke-rt-01","ipAddress":"10.99.0.1","type":"ROUTER","environment":"LAB","monitoringEnabled":true}')"
DEV=$(sed -E 's/.*"id":"([^"]+)".*/\1/' /tmp/ng-body.$$)
expect "list devices" 200 "$(code "$GW/devices?q=smoke" "${A[@]}")"
expect "credential secrets stay hidden" 201 "$(code -X POST $GW/credentials "${A[@]}" -d '{"name":"smoke-v2c","snmpVersion":"V2C","community":"smoke-community-1"}')"
grep -q smoke-community-1 /tmp/ng-body.$$ && { echo "   FAIL secret leaked"; fail=$((fail+1)); } || { echo "   ok   community not in response"; pass=$((pass+1)); }
expect "public range refused" 422 "$(code -X POST $GW/authorized-networks "${A[@]}" -d '{"cidr":"8.8.8.0/24","description":"x"}')"
expect "topology (device→monitoring via Eureka)" 200 "$(code $GW/topology "${A[@]}")"
expect "monitoring config" 200 "$(code $GW/monitoring/devices/$DEV/config "${A[@]}")"
expect "overview KPIs (monitoring→device+incident via Eureka)" 200 "$(code "$GW/monitoring/overview" "${A[@]}")"
expect "create incident" 201 "$(code -X POST $GW/incidents "${A[@]}" -d "{\"title\":\"Smoke incident\",\"severity\":\"WARNING\",\"deviceId\":\"$DEV\"}")"
INC=$(sed -E 's/.*"id":"([^"]+)".*/\1/' /tmp/ng-body.$$)
ADMIN_ID=$(curl -s "$GW/auth/me" "${A[@]}" | sed -E 's/.*"id":"([^"]+)".*/\1/')
# 502 "Directory unavailable" = incident-service's Eureka cache does not list auth-service yet (refreshed every 30 s)
for _ in $(seq 1 10); do
  st=$(code -X POST $GW/incidents/$INC/assign "${A[@]}" -d "{\"assigneeId\":\"$ADMIN_ID\"}"); [ "$st" = 502 ] || break; sleep 4
done
expect "assign incident (incident→auth directory via Eureka)" 200 "$st"
expect "device detail shows open incident count" 200 "$(code $GW/devices/$DEV "${A[@]}")"
grep -q '"openIncidentCount":1' /tmp/ng-body.$$ && { echo "   ok   openIncidentCount = 1 (device→incident)"; pass=$((pass+1)); } || { echo "   FAIL openIncidentCount"; fail=$((fail+1)); }
expect "analytics availability (read-only role)" 200 "$(code "$GW/analytics/availability" "${A[@]}")"
expect "CSV report" 200 "$(code "$GW/reports/incidents.csv" "${A[@]}")"
expect "merged audit log (auth→device/monitoring/incident)" 200 "$(code "$GW/audit" "${A[@]}")"
for svc in inventory monitoring incident; do
  grep -q "\"service\":\"$svc\"" /tmp/ng-body.$$ && { echo "   ok   audit contains $svc events"; pass=$((pass+1)); } || echo "   note audit has no $svc events yet"
done
expect "delete device (device→monitoring purge)" 204 "$(code -X DELETE $GW/devices/$DEV "${A[@]}")"
rm -f /tmp/ng-body.$$

echo "== Result: $pass passed, $fail failed (logs: $LOGS)"
[ "$fail" -eq 0 ]
