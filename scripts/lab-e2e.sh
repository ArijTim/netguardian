#!/usr/bin/env bash
# Phase 4 end-to-end test on REAL network traffic, entirely inside Docker networks you own:
#   lab-router-1 192.168.77.10  net-snmp agent (v2c)            → expected UP, interfaces + rates via SNMP
#   lab-linux-1  192.168.77.20  agent + tc-netem 180 ms delay   → expected WARNING (latency > 150 ms)
#   192.168.77.250              nothing listens                 → expected DOWN after 3 failed checks + auto incident
# plus the Python collector (container), PostgreSQL (container) and the Java services (local JVMs).
# Prerequisite: `cd backend && ./mvnw -DskipTests install`. Cleans everything up on exit.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BE="$ROOT/backend"
TAG="$$"
NET="ng-lab-e2e-$TAG"
PG="ng-lab-pg-$TAG"
PG_PORT=55433
GW_PORT="${E2E_GATEWAY_PORT:-18080}"
COLLECTOR_PORT="${E2E_COLLECTOR_PORT:-18000}"
LOGS="$BE/target/lab-e2e-logs"
mkdir -p "$LOGS"
PIDS=()

DBPW="lab-$(date +%s)"
COMMUNITY="lab-community-$(date +%s)"
export JWT_SECRET="lab-jwt-secret-$(date +%s)-0123456789abcdef"
export INTERNAL_API_TOKEN="lab-internal-$(date +%s)"
export CREDENTIALS_ENCRYPTION_KEY="$(head -c 32 /dev/urandom | base64)"
export ADMIN_PASSWORD="lab-admin-2026"
export EUREKA_URL="http://localhost:8761/eureka"
export DB_URL="jdbc:postgresql://localhost:$PG_PORT/netguardian"
export COLLECTOR_URL="http://localhost:$COLLECTOR_PORT"
export POLLING_TICK_MS=2000 POLLING_DEVICE_REFRESH_SECONDS=5

cleanup() {
  for pid in "${PIDS[@]}"; do kill "$pid" 2>/dev/null || true; done
  docker rm -f "$PG" "lab-router-1-$TAG" "lab-linux-1-$TAG" "collector-$TAG" >/dev/null 2>&1 || true
  docker network rm "$NET" >/dev/null 2>&1 || true
}
trap cleanup EXIT

echo "== Images"
docker build -q -t netguardian-lab-snmpd "$ROOT/infra/simulation/snmpd" >/dev/null
docker build -q --target runtime -t netguardian-python-monitoring "$ROOT/python-monitoring" >/dev/null

echo "== Lab network 192.168.77.0/24"
docker network create --subnet 192.168.77.0/24 "$NET" >/dev/null
MSYS_NO_PATHCONV=1 docker run -d --name "lab-router-1-$TAG" --network "$NET" --ip 192.168.77.10 \
  -e LAB_COMMUNITY="$COMMUNITY" -e LAB_SYS_NAME=lab-router-1 -e "LAB_SYS_DESCR=Linux lab-router-1 router (net-snmp lab agent)" \
  netguardian-lab-snmpd >/dev/null
MSYS_NO_PATHCONV=1 docker run -d --name "lab-linux-1-$TAG" --network "$NET" --ip 192.168.77.20 --cap-add NET_ADMIN \
  -e LAB_COMMUNITY="$COMMUNITY" -e LAB_SYS_NAME=lab-linux-1 -e LAB_LATENCY_MS=180 netguardian-lab-snmpd >/dev/null
MSYS_NO_PATHCONV=1 docker run -d --name "collector-$TAG" --network "$NET" --ip 192.168.77.5 -p "$COLLECTOR_PORT:8000" \
  --sysctl net.ipv4.ping_group_range="0 2147483647" -e INTERNAL_API_TOKEN="$INTERNAL_API_TOKEN" netguardian-python-monitoring >/dev/null

echo "== PostgreSQL"
MSYS_NO_PATHCONV=1 docker run -d --name "$PG" -p "$PG_PORT:5432" -e POSTGRES_DB=netguardian -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD="$DBPW" \
  -e AUTH_DB_PASSWORD="$DBPW" -e INVENTORY_DB_PASSWORD="$DBPW" -e MONITORING_DB_PASSWORD="$DBPW" -e INCIDENT_DB_PASSWORD="$DBPW" \
  -e ANALYTICS_DB_PASSWORD="$DBPW" -v "$ROOT/infra/postgres/init:/docker-entrypoint-initdb.d:ro" postgres:16-alpine >/dev/null
for _ in $(seq 1 60); do
  docker exec "$PG" psql -U postgres -d netguardian -tAc "SELECT 1 FROM pg_roles WHERE rolname='analytics_svc'" 2>/dev/null | grep -q 1 && break; sleep 1
done
sleep 2

start() { # name dir db_user [port]
  local name="$1" dir="$2" user="${3:-}" port="${4:-}"
  ( if [ -n "$user" ]; then export DB_USERNAME="$user" DB_PASSWORD="$DBPW"; fi
    if [ -n "$port" ]; then export PORT="$port"; fi
    exec java -Xmx256m -jar "$BE/$dir/target/app.jar" ) > "$LOGS/$name.log" 2>&1 &
  PIDS+=($!)
}
wait_health() {
  for _ in $(seq 1 90); do curl -fsS "http://localhost:$2/actuator/health" >/dev/null 2>&1 && { echo "   $1 up"; return 0; }; sleep 2; done
  echo "!! $1 did not start — $LOGS/$1.log"; tail -30 "$LOGS/$1.log"; exit 1
}
echo "== Java services"
start discovery discovery-service; wait_health discovery 8761
start auth auth-service auth_svc; start device device-service inventory_svc; start monitoring monitoring-service monitoring_svc
start incident incident-service incident_svc; start analytics analytics-service analytics_svc; start gateway api-gateway "" "$GW_PORT"
for s in "auth 8081" "device 8082" "monitoring 8083" "incident 8084" "analytics 8085" "gateway $GW_PORT"; do wait_health $s; done
for _ in $(seq 1 30); do curl -fsS "http://localhost:$COLLECTOR_PORT/health" >/dev/null 2>&1 && break; sleep 1; done
echo "   collector: $(curl -s http://localhost:$COLLECTOR_PORT/health)"
. "$ROOT/scripts/lib/wait-gateway.sh"
wait_gateway "http://localhost:$GW_PORT/api" "$ADMIN_PASSWORD"

GW="http://localhost:$GW_PORT/api"
pass=0; fail=0
ok() { echo "   ok   $1"; pass=$((pass+1)); }
ko() { echo "   FAIL $1"; fail=$((fail+1)); }
BODY="$LOGS/body.json"
req() { curl -s -o "$BODY" -w '%{http_code}' "$@"; }
jget() { python -c "import json,sys; d=json.load(open(sys.argv[1])); print(eval(sys.argv[2]))" "$BODY" "$1"; }

echo "== Setup through the gateway"
[ "$(req -X POST $GW/auth/login -H 'Content-Type: application/json' -d "{\"username\":\"admin\",\"password\":\"$ADMIN_PASSWORD\"}")" = 200 ] || { echo "login failed"; exit 1; }
TOKEN=$(jget "d['accessToken']")
A=(-H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json')
req -X POST $GW/credentials "${A[@]}" -d "{\"name\":\"lab-v2c\",\"snmpVersion\":\"V2C\",\"community\":\"$COMMUNITY\"}" >/dev/null; CRED=$(jget "d['id']")
mk() { req -X POST $GW/devices "${A[@]}" -d "$1" >/dev/null; jget "d['id']"; }
ROUTER=$(mk "{\"name\":\"lab-router-1\",\"ipAddress\":\"192.168.77.10\",\"type\":\"ROUTER\",\"environment\":\"LAB\",\"monitoringEnabled\":true,\"credentialId\":\"$CRED\"}")
LINUX=$(mk '{"name":"lab-linux-1","ipAddress":"192.168.77.20","type":"LINUX_HOST","environment":"LAB","monitoringEnabled":true}')
DEAD=$(mk '{"name":"lab-dead","ipAddress":"192.168.77.250","type":"SERVER","environment":"PRODUCTION","monitoringEnabled":true}')
for id in $ROUTER $LINUX $DEAD; do
  req -X PUT "$GW/monitoring/devices/$id/config" "${A[@]}" -d '{"icmpEnabled":true,"icmpIntervalS":10,"icmpTimeoutMs":800,"icmpPacketCount":3,"snmpEnabled":true,"snmpIntervalS":30,"snmpTimeoutMs":2000,"snmpRetries":1,"failureThreshold":3,"recoveryThreshold":2,"latencyWarningMs":150,"lossWarningPct":5,"version":0}' >/dev/null
done
echo "   devices + credential created, polling every 10 s (ICMP) / 30 s (SNMP)"

echo "== Waiting for the polling engine (~75 s)"
sleep 75

echo "== Assertions"
req "$GW/monitoring/devices/$ROUTER/state" "${A[@]}" >/dev/null; [ "$(jget "d['status']")" = UP ] && ok "lab-router-1 UP (RTT $(jget "d['lastRttMs']") ms)" || ko "router status $(jget "d['status']")"
req "$GW/monitoring/devices/$LINUX/state" "${A[@]}" >/dev/null; [ "$(jget "d['status']")" = WARNING ] && ok "lab-linux-1 WARNING through tc-netem (RTT $(jget "d['lastRttMs']") ms)" || ko "linux status $(jget "d['status']") rtt $(jget "d['lastRttMs']")"
req "$GW/monitoring/devices/$DEAD/state" "${A[@]}" >/dev/null; [ "$(jget "d['status']")" = DOWN ] && ok "192.168.77.250 DOWN after $(jget "d['consecutiveFailures']") failed checks" || ko "dead status $(jget "d['status']")"
req "$GW/devices/$DEAD" "${A[@]}" >/dev/null; [ "$(jget "d['status']")" = DOWN ] && ok "inventory status pushed to device-service (DOWN)" || ko "device-service status $(jget "d['status']")"
[ "$(jget "d['openIncidentCount']")" -ge 1 ] && ok "automatic incident opened for the production device" || ko "no automatic incident"
req "$GW/devices/$ROUTER" "${A[@]}" >/dev/null; [ "$(jget "d['sysName']")" = lab-router-1 ] && ok "SNMP system group stored (sysName lab-router-1, $(jget "d['interfaceCount']") interfaces)" || ko "sysName $(jget "d['sysName']")"
req "$GW/monitoring/interfaces?deviceId=$ROUTER" "${A[@]}" >/dev/null
[ "$(jget "len([i for i in d if i['inBps'] is not None])")" -ge 1 ] && ok "interface rates computed from counters ($(jget "[(i['name'], round(i['inBps'] or 0)) for i in d if i['inBps'] is not None]") bps)" || ko "no interface rate yet: $(jget "[(i['name'], i['inBps']) for i in d]")"
FROM=$(date -u -d "-10 min" +%Y-%m-%dT%H:%M:%SZ)
req "$GW/monitoring/metrics?deviceId=$ROUTER&keys=icmp.rtt_avg_ms&from=$FROM" "${A[@]}" >/dev/null; [ "$(jget "len(d[0]['points'])")" -ge 2 ] && ok "RTT history: $(jget "len(d[0]['points'])") points, source $(jget "d[0]['source']")" || ko "rtt history"
req "$GW/alerts?status=FIRING" "${A[@]}" >/dev/null; [ "$(jget "len([a for a in d['content'] if a['source']=='STATUS'])")" -ge 2 ] && ok "status alerts firing: $(jget "[a['title'] for a in d['content']]")" || ko "alerts $(jget "[a['title'] for a in d['content']]")"
req "$GW/monitoring/overview" "${A[@]}" >/dev/null; [ "$(jget "d['devicesDown']['value']")" = 1.0 ] && ok "overview KPIs from real checks (down=1, warning=$(jget "d['devicesWarning']['value']"), avail=$(jget "d['avgAvailabilityPct']['value']") %)" || ko "overview $(jget "d['devicesDown']")"
req "$GW/monitoring/health" "${A[@]}" >/dev/null; [ "$(jget "d['status']")" = ok ] && ok "collector health ok ($(jget "d['pollingDevices']") devices)" || ko "health $(jget "d")"
[ "$(req -X POST $GW/monitoring/devices/$ROUTER/poll-now "${A[@]}")" = 202 ] && ok "poll-now accepted" || ko "poll-now"
req -X POST "$GW/devices/$ROUTER/connectivity-test" "${A[@]}" >/dev/null
[ "$(jget "d['reachable'] and d['snmpOk'] and d['sysName']")" = lab-router-1 ] && ok "connectivity test: ICMP + SNMP sysName ($(jget "d['rttAvgMs']") ms)" || ko "connectivity test $(jget "d")"
req -X POST "$GW/devices/$LINUX/connectivity-test" "${A[@]}" >/dev/null
[ "$(jget "d['snmpOk'] is None")" = True ] && ok "connectivity test without credential: SNMP not tested" || ko "linux connectivity $(jget "d")"

echo "== Authorized discovery on the lab"
req -X POST $GW/authorized-networks "${A[@]}" -d '{"cidr":"192.168.77.0/24","description":"Docker lab"}' >/dev/null
req -X POST $GW/discovery/jobs "${A[@]}" -d "{\"cidr\":\"192.168.77.0/27\",\"useSnmp\":true,\"credentialId\":\"$CRED\",\"timeoutMs\":500,\"rateLimitPps\":20}" >/dev/null
JOB=$(jget "d['id']")
for _ in $(seq 1 30); do req "$GW/discovery/jobs/$JOB" "${A[@]}" >/dev/null; [ "$(jget "d['status']")" != RUNNING ] && break; sleep 2; done
[ "$(jget "d['status']")" = COMPLETED ] && ok "discovery completed: $(jget "[(h['ipAddress'], h['sysName'], h['status']) for h in d['hosts']]")" || ko "discovery $(jget "d['status']") $(jget "d.get('errorMessage')")"
[ "$(jget "len([h for h in d['hosts'] if h['ipAddress']=='192.168.77.10' and h['status']=='ALREADY_KNOWN'])")" = 1 ] && ok "known device recognised" || ko "router not recognised"

echo "== Anomaly detection (Java → real Python model → DB → incident-service)"
# 24 h of CPU history cannot be produced in minutes: inject it, explicitly labelled SIMULATED, with a spike at the end.
docker exec -i "$PG" psql -U postgres -d netguardian -v ON_ERROR_STOP=1 -q <<SQL
WITH m AS (INSERT INTO monitoring.metric (device_id, metric_key, unit, source) VALUES ('$LINUX', 'cpu.util_pct', '%', 'SIMULATED') RETURNING id)
INSERT INTO monitoring.metric_history (metric_id, ts, value)
SELECT m.id, now() - make_interval(mins => 5 * g), CASE WHEN g < 3 THEN 96 ELSE 30 + 4 * sin(g / 20.0) + random() * 2 END
FROM m, generate_series(0, 287) g;
SQL
[ "$(req -X POST $GW/monitoring/anomalies/analyze "${A[@]}" -d "{\"deviceId\":\"$LINUX\"}")" = 200 ] && ok "analysis endpoint answered" || ko "analyze HTTP"
[ "$(jget "len([a for a in d if a['metricKey']=='cpu.util_pct'])")" -ge 1 ] && ok "CPU anomaly detected: $(jget "[(a['method'], a['severity'], a['explanation'][:90]) for a in d]")" || ko "no CPU anomaly: $(jget "d")"
req -X POST $GW/monitoring/anomalies/analyze "${A[@]}" -d "{\"deviceId\":\"$LINUX\"}" >/dev/null
req "$GW/monitoring/anomalies?deviceId=$LINUX" "${A[@]}" >/dev/null
[ "$(jget "len([a for a in d['content'] if a['metricKey']=='cpu.util_pct' and a['status']=='ACTIVE'])")" = 1 ] && ok "re-analysis updated the same anomaly (occurrences $(jget "[a['occurrenceCount'] for a in d['content'] if a['metricKey']=='cpu.util_pct']"), source $(jget "[a['source'] for a in d['content']][0]"))" || ko "duplicate or missing anomaly"
req "$GW/alerts?status=FIRING" "${A[@]}" >/dev/null
[ "$(jget "len([a for a in d['content'] if a['source']=='ANOMALY'])")" = 1 ] && ok "one ANOMALY alert in incident-service (no automatic incident)" || ko "anomaly alerts $(jget "[a['title'] for a in d['content'] if a['source']=='ANOMALY']")"

echo "== Result: $pass passed, $fail failed (logs: $LOGS)"
[ "$fail" -eq 0 ]
