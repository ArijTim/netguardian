#!/usr/bin/env bash
# Persistent development stack for working on the frontend against the REAL backend.
# Starts (and keeps running until Ctrl-C):
#   - a Docker lab network 192.168.77.0/24 you own, with net-snmp agents:
#       lab-router-1 .10 (UP), lab-linux-1 .20 (180 ms netem → WARNING), lab-switch-1 .30 (UP); .250 is a dead address (DOWN)
#   - the Python collector (container, port 18000), PostgreSQL (container, port 55433, named volume → data survives restarts)
#   - the 7 Java services as local JVMs, gateway on port 18080
# On first start it seeds the inventory through the public API (credential, devices, authorized lab network,
# topology links). Secrets are generated once into .dev-stack.env (gitignored) so the encrypted SNMP credential
# stays readable across restarts.
#
# Prerequisite: `cd backend && ./mvnw -DskipTests install`
# Then: frontend/.env.development.local → VITE_USE_MOCKS=false and VITE_GATEWAY_URL=http://localhost:18080
# Options:  --demo-history  inject 24 h of SIMULATED history (CPU / memory) so charts and anomaly analysis have data
#           --reset         drop the database volume first
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BE="$ROOT/backend"
NET="ng-dev-lab"
PG="ng-dev-pg"
PG_VOLUME="ng-dev-pgdata"
PG_PORT="${DEV_PG_PORT:-55433}"
GW_PORT="${DEV_GATEWAY_PORT:-18080}"
COLLECTOR_PORT="${DEV_COLLECTOR_PORT:-18000}"
LOGS="$BE/target/dev-stack-logs"
ENV_FILE="$ROOT/.dev-stack.env"
DEMO_HISTORY=false
for a in "$@"; do
  case "$a" in
    --demo-history) DEMO_HISTORY=true ;;
    --reset) RESET=true ;;
    *) echo "unknown option $a"; exit 2 ;;
  esac
done
mkdir -p "$LOGS"
PIDS=()

if [ ! -f "$ENV_FILE" ]; then
  echo "== Generating local dev secrets → $ENV_FILE"
  cat > "$ENV_FILE" <<EOF
DBPW=dev-$(head -c 12 /dev/urandom | base64 | tr -dc 'a-zA-Z0-9')
COMMUNITY=dev-community-$(head -c 6 /dev/urandom | base64 | tr -dc 'a-zA-Z0-9')
JWT_SECRET=dev-jwt-$(head -c 32 /dev/urandom | base64 | tr -dc 'a-zA-Z0-9')
INTERNAL_API_TOKEN=dev-internal-$(head -c 16 /dev/urandom | base64 | tr -dc 'a-zA-Z0-9')
CREDENTIALS_ENCRYPTION_KEY=$(head -c 32 /dev/urandom | base64)
ADMIN_PASSWORD=dev-admin-2026
EOF
fi
set -a; . "$ENV_FILE"; set +a
export EUREKA_URL="http://localhost:8761/eureka"
export DB_URL="jdbc:postgresql://localhost:$PG_PORT/netguardian"
export COLLECTOR_URL="http://localhost:$COLLECTOR_PORT"

cleanup() {
  echo; echo "== Stopping (database volume $PG_VOLUME is kept; use --reset to drop it)"
  for pid in "${PIDS[@]}"; do
    # Git Bash on Windows: `kill` does not reach the JVM behind the java.exe launcher — kill the Windows process tree.
    wp=$(cat "/proc/$pid/winpid" 2>/dev/null || true)
    if [ -n "$wp" ] && command -v taskkill >/dev/null 2>&1; then taskkill //F //T //PID "$wp" >/dev/null 2>&1 || true; fi
    kill "$pid" 2>/dev/null || true
  done
  docker rm -f "$PG" lab-router-1 lab-linux-1 lab-switch-1 ng-dev-collector >/dev/null 2>&1 || true
  docker network rm "$NET" >/dev/null 2>&1 || true
}

for port in 8761 8081 8082 8083 8084 8085 "$GW_PORT"; do
  if curl -s -m 2 -o /dev/null "http://localhost:$port/actuator/health"; then
    echo "Port $port already answers: a previous stack (or another program) is still running. Stop it first."; exit 1
  fi
done
trap cleanup EXIT INT TERM

docker info >/dev/null 2>&1 || { echo "Docker is not running"; exit 1; }
docker rm -f "$PG" lab-router-1 lab-linux-1 lab-switch-1 ng-dev-collector >/dev/null 2>&1 || true
docker network rm "$NET" >/dev/null 2>&1 || true
[ "${RESET:-false}" = true ] && docker volume rm "$PG_VOLUME" >/dev/null 2>&1 && echo "== Database volume dropped"

echo "== Images"
docker build -q -t netguardian-lab-snmpd "$ROOT/infra/simulation/snmpd" >/dev/null
docker build -q --target runtime -t netguardian-python-monitoring "$ROOT/python-monitoring" >/dev/null

echo "== Lab network 192.168.77.0/24"
docker network create --subnet 192.168.77.0/24 "$NET" >/dev/null
agent() { # name ip [extra docker args...]
  local name="$1" ip="$2"; shift 2
  MSYS_NO_PATHCONV=1 docker run -d --name "$name" --network "$NET" --ip "$ip" -e LAB_COMMUNITY="$COMMUNITY" \
    -e LAB_SYS_NAME="$name" -e LAB_SYS_LOCATION="Docker lab" "$@" netguardian-lab-snmpd >/dev/null
}
agent lab-router-1 192.168.77.10 -e "LAB_SYS_DESCR=Linux lab-router-1 router (net-snmp lab agent)"
agent lab-linux-1 192.168.77.20 --cap-add NET_ADMIN -e LAB_LATENCY_MS=180
agent lab-switch-1 192.168.77.30 -e "LAB_SYS_DESCR=Linux lab-switch-1 switch (net-snmp lab agent)"
MSYS_NO_PATHCONV=1 docker run -d --name ng-dev-collector --network "$NET" --ip 192.168.77.5 -p "$COLLECTOR_PORT:8000" \
  --sysctl net.ipv4.ping_group_range="0 2147483647" -e INTERNAL_API_TOKEN="$INTERNAL_API_TOKEN" netguardian-python-monitoring >/dev/null

echo "== PostgreSQL (volume $PG_VOLUME)"
MSYS_NO_PATHCONV=1 docker run -d --name "$PG" -p "$PG_PORT:5432" -v "$PG_VOLUME:/var/lib/postgresql/data" \
  -e POSTGRES_DB=netguardian -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD="$DBPW" \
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
echo "== Java services (logs: $LOGS)"
start discovery discovery-service; wait_health discovery 8761
start auth auth-service auth_svc; start device device-service inventory_svc; start monitoring monitoring-service monitoring_svc
start incident incident-service incident_svc; start analytics analytics-service analytics_svc; start gateway api-gateway "" "$GW_PORT"
for s in "auth 8081" "device 8082" "monitoring 8083" "incident 8084" "analytics 8085" "gateway $GW_PORT"; do wait_health $s; done
for _ in $(seq 1 30); do curl -fsS "http://localhost:$COLLECTOR_PORT/health" >/dev/null 2>&1 && break; sleep 1; done

GW="http://localhost:$GW_PORT/api"
BODY="$LOGS/body.json"
req() { curl -s -o "$BODY" -w '%{http_code}' "$@"; }
jget() { python -c "import json,sys; d=json.load(open(sys.argv[1])); print(eval(sys.argv[2]))" "$BODY" "$1"; }

echo "== Waiting for the gateway routes (Eureka registration)"
. "$ROOT/scripts/lib/wait-gateway.sh"
wait_gateway "$GW" "$ADMIN_PASSWORD"
req -X POST $GW/auth/login -H 'Content-Type: application/json' -d "{\"username\":\"admin\",\"password\":\"$ADMIN_PASSWORD\"}" >/dev/null
TOKEN=$(jget "d['accessToken']")
A=(-H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json')

req "$GW/devices?size=1" "${A[@]}" >/dev/null
if [ "$(jget "d['totalElements']")" = 0 ]; then
  echo "== Seeding the inventory through the API"
  req -X POST $GW/credentials "${A[@]}" -d "{\"name\":\"lab-v2c\",\"snmpVersion\":\"V2C\",\"community\":\"$COMMUNITY\"}" >/dev/null; CRED=$(jget "d['id']")
  mk() { req -X POST $GW/devices "${A[@]}" -d "$1" >/dev/null; jget "d['id']"; }
  ROUTER=$(mk "{\"name\":\"lab-router-1\",\"ipAddress\":\"192.168.77.10\",\"type\":\"ROUTER\",\"environment\":\"LAB\",\"monitoringEnabled\":true,\"credentialId\":\"$CRED\"}")
  SWITCH=$(mk "{\"name\":\"lab-switch-1\",\"ipAddress\":\"192.168.77.30\",\"type\":\"SWITCH\",\"environment\":\"LAB\",\"monitoringEnabled\":true,\"credentialId\":\"$CRED\"}")
  # no SNMP credential on purpose: its CPU/memory history is the SIMULATED demo series (--demo-history), never mixed with real samples
  LINUX=$(mk '{"name":"lab-linux-1","ipAddress":"192.168.77.20","type":"LINUX_HOST","environment":"LAB","monitoringEnabled":true}')
  DEAD=$(mk '{"name":"lab-dead","ipAddress":"192.168.77.250","type":"SERVER","environment":"PRODUCTION","monitoringEnabled":true}')
  for id in $ROUTER $SWITCH $LINUX $DEAD; do
    req -X PUT "$GW/monitoring/devices/$id/config" "${A[@]}" -d '{"icmpEnabled":true,"icmpIntervalS":15,"icmpTimeoutMs":800,"icmpPacketCount":3,"snmpEnabled":true,"snmpIntervalS":60,"snmpTimeoutMs":2000,"snmpRetries":1,"failureThreshold":3,"recoveryThreshold":2,"latencyWarningMs":150,"lossWarningPct":5,"version":0}' >/dev/null
  done
  req -X POST $GW/authorized-networks "${A[@]}" -d '{"cidr":"192.168.77.0/24","description":"Docker lab network (dev-stack)"}' >/dev/null
  link() { req -X POST $GW/topology/links "${A[@]}" -d "{\"sourceDeviceId\":\"$1\",\"targetDeviceId\":\"$2\",\"linkType\":\"ETHERNET\",\"bandwidthBps\":1000000000,\"description\":\"$3\"}" >/dev/null; }
  link "$ROUTER" "$SWITCH" "uplink"; link "$SWITCH" "$LINUX" "access"; link "$SWITCH" "$DEAD" "access"
  echo "   4 devices, 1 credential, 1 authorized network, 3 links"
else
  echo "== Inventory already present ($(jget "d['totalElements']") devices) — seeding skipped"
fi

if [ "$DEMO_HISTORY" = true ]; then
  echo "== Injecting 24 h of SIMULATED history (source=SIMULATED, shown as such in the UI)"
  docker exec -i "$PG" psql -U postgres -d netguardian -v ON_ERROR_STOP=1 -q <<'SQL'
WITH d AS (SELECT id FROM inventory.network_device WHERE name = 'lab-linux-1' AND credential_id IS NULL), -- only where no REAL series competes
     k(metric_key, unit, base, amp) AS (VALUES ('cpu.util_pct', '%', 6.0, 4.0), ('mem.util_pct', '%', 25.0, 3.0)),
     m AS (
       INSERT INTO monitoring.metric (device_id, metric_key, unit, source)
       SELECT d.id, k.metric_key, k.unit, 'SIMULATED' FROM d, k
       ON CONFLICT DO NOTHING
       RETURNING id, device_id, metric_key)
INSERT INTO monitoring.metric_history (metric_id, ts, value)
SELECT m.id, now() - make_interval(mins => 5 * g),
       CASE WHEN g <= 3 AND m.metric_key = 'cpu.util_pct' AND nd.name = 'lab-linux-1'
            THEN 88 + random() * 6                                    -- simulated CPU spike: anomaly-detection demo
            ELSE k.base + k.amp * sin(2 * pi() * g / 288.0) + random() * 3 END
FROM m JOIN k USING (metric_key) JOIN inventory.network_device nd ON nd.id = m.device_id, generate_series(1, 288) g;
SQL
  echo "   done: lab-linux-1 CPU/memory baselines + a CPU spike (last 15 min) — run an analysis from the Anomalies page"
  echo "   (re-running adds nothing for metrics that already exist; use --reset to regenerate)"
fi

echo
echo "== NetGuardian dev stack ready"
echo "   gateway   http://localhost:$GW_PORT/api   (admin / password in $ENV_FILE)"
echo "   collector http://localhost:$COLLECTOR_PORT/health"
echo "   frontend  cd frontend && npm run dev:live   (.env.live → VITE_USE_MOCKS=false, gateway :18080)"
echo "   Ctrl-C to stop."
wait
