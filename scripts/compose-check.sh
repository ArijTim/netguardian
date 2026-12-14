#!/usr/bin/env bash
# Verifies a running `docker compose` deployment end to end, through the nginx front end (as a browser would).
#   docker compose --profile lab [--profile tls] up -d --build
#   scripts/compose-check.sh [--env-file .env]
# Checks: container health, static UI + SPA routing + security headers, every API route through nginx → gateway,
# the live event stream (SSE) through both proxies, and — when the `lab` profile is running — real ICMP/SNMP
# monitoring of the lab agents, and — when the `tls` profile is running — the HTTPS front end (redirect, headers,
# CORS for the HTTPS origin, SSE through three proxies). Seeds the lab devices once (only into an empty inventory).
# Read-only otherwise.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ENV_FILE="$ROOT/.env"
[ "${1:-}" = "--env-file" ] && ENV_FILE="$2"
[ -f "$ENV_FILE" ] || { echo "env file not found: $ENV_FILE"; exit 2; }
envval() { sed -n "s/^$1=\([^ #]*\).*/\1/p" "$ENV_FILE" | tail -1; }
ADMIN_PASSWORD=$(envval ADMIN_PASSWORD); COMMUNITY=$(envval LAB_COMMUNITY)
UI="http://localhost:$(envval FRONTEND_PORT || true)"; [ "$UI" = "http://localhost:" ] && UI="http://localhost:3000"
GW="$UI/api"
DC=(docker compose --env-file "$ENV_FILE" -f "$ROOT/docker-compose.yml")
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
BODY="$TMP/body.json"
PASS=0; FAIL=0
ok() { echo "  ✔ $1"; PASS=$((PASS+1)); }
ko() { echo "  ✘ $1"; FAIL=$((FAIL+1)); }
req() { curl -s -m 15 -o "$BODY" -w '%{http_code}' "$@"; }
jget() { python -c "import json,sys; d=json.load(open(sys.argv[1])); print(eval(sys.argv[2]))" "$BODY" "$1"; }

echo "== Containers"
for _ in $(seq 1 60); do
  states=$("${DC[@]}" ps --format '{{.Service}} {{.Health}}')
  echo "$states" | grep -Eq ' (starting|unhealthy)$' || break
  sleep 5
done
unhealthy=$(echo "$states" | awk '$2!="healthy" && $2!="" {print $1"="$2}')
[ -z "$unhealthy" ] && ok "every container with a health check is healthy ($(echo "$states" | grep -c ' healthy$'))" || ko "not healthy: $unhealthy"
LAB=0; echo "$states" | grep -q '^lab-router-1 ' && LAB=1

echo "== Front end (nginx)"
[ "$(req "$UI/")" = 200 ] && grep -q '<div id="root">' "$BODY" && ok "UI served" || ko "UI not served"
[ "$(req "$UI/devices/some-id")" = 200 ] && grep -q '<div id="root">' "$BODY" && ok "SPA route falls back to index.html" || ko "SPA fallback"
hdr=$(curl -s -m 5 -D - -o /dev/null "$UI/")
echo "$hdr" | grep -qi '^x-frame-options: DENY' && echo "$hdr" | grep -qi '^x-content-type-options: nosniff' \
  && ok "security headers set" || ko "security headers missing"
[ "$(req "$GW/devices")" = 401 ] && ok "API is proxied and protected (401 without a token)" || ko "unauthenticated /api/devices"

echo "== Gateway routes"
. "$ROOT/scripts/lib/wait-gateway.sh"
wait_gateway "$GW" "$ADMIN_PASSWORD" && ok "all services routable through nginx → gateway" || { ko "gateway routes"; exit 1; }
[ "$(req -X POST $GW/auth/login -H "Origin: $UI" -H 'Content-Type: application/json' -d "{\"username\":\"admin\",\"password\":\"$ADMIN_PASSWORD\"}")" = 200 ] \
  && ok "admin login from the UI origin (same-origin through nginx)" || { ko "admin login from the UI origin (403 = CORS: nginx must pass Host)"; exit 1; }
TOKEN=$(jget "d['accessToken']")
A=(-H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json')
[ "$(req "$GW/devices?size=1" "${A[@]}" -H 'Origin: http://evil.example')" = 403 ] && ok "foreign origin rejected (CORS)" || ko "foreign origin not rejected"

if [ "$LAB" = 1 ]; then
  echo "== Lab profile"
  req "$GW/devices?size=1" "${A[@]}" >/dev/null
  if [ "$(jget "d['totalElements']")" = 0 ]; then
    req -X POST $GW/authorized-networks "${A[@]}" -d '{"cidr":"172.31.77.0/24","description":"Docker compose lab"}' >/dev/null
    req -X POST $GW/credentials "${A[@]}" -d "{\"name\":\"lab-v2c\",\"snmpVersion\":\"V2C\",\"community\":\"$COMMUNITY\"}" >/dev/null; CRED=$(jget "d['id']")
    mk() { req -X POST $GW/devices "${A[@]}" -d "$1" >/dev/null; jget "d['id']"; }
    ids=$(mk "{\"name\":\"lab-router-1\",\"ipAddress\":\"172.31.77.10\",\"type\":\"ROUTER\",\"environment\":\"LAB\",\"monitoringEnabled\":true,\"credentialId\":\"$CRED\"}")
    ids="$ids $(mk "{\"name\":\"lab-linux-1\",\"ipAddress\":\"172.31.77.20\",\"type\":\"LINUX_HOST\",\"environment\":\"LAB\",\"monitoringEnabled\":true,\"credentialId\":\"$CRED\"}")"
    ids="$ids $(mk "{\"name\":\"lab-switch-1\",\"ipAddress\":\"172.31.77.30\",\"type\":\"SWITCH\",\"environment\":\"LAB\",\"monitoringEnabled\":true,\"credentialId\":\"$CRED\"}")"
    for id in $ids; do
      req -X PUT "$GW/monitoring/devices/$id/config" "${A[@]}" -d '{"icmpEnabled":true,"icmpIntervalS":15,"icmpTimeoutMs":800,"icmpPacketCount":3,"snmpEnabled":true,"snmpIntervalS":60,"snmpTimeoutMs":2000,"snmpRetries":1,"failureThreshold":3,"recoveryThreshold":2,"latencyWarningMs":150,"lossWarningPct":5,"version":0}' >/dev/null
    done
    echo "   seeded: authorized network 172.31.77.0/24, SNMP credential, 3 lab devices — waiting 60 s for polling"
    sleep 60
  fi
  req "$GW/devices?size=50" "${A[@]}" >/dev/null
  ROUTER=$(jget "[x['id'] for x in d['content'] if x['ipAddress']=='172.31.77.10'][0]")
  LINUX=$(jget "[x['id'] for x in d['content'] if x['ipAddress']=='172.31.77.20'][0]")
  req -X POST "$GW/devices/$ROUTER/connectivity-test" "${A[@]}" >/dev/null
  [ "$(jget "d['reachable'] and d['snmpOk'] and d['sysName']")" = lab-router-1 ] \
    && ok "connectivity test from the collector container: ICMP + SNMP ($(jget "d['rttAvgMs']") ms)" || ko "connectivity $(jget "d")"
  req "$GW/monitoring/devices/$ROUTER/state" "${A[@]}" >/dev/null
  [ "$(jget "d['status']")" = UP ] && ok "lab-router-1 UP from real polling" || ko "router status $(jget "d['status']")"
  req "$GW/monitoring/devices/$LINUX/state" "${A[@]}" >/dev/null
  [ "$(jget "d['status']")" = WARNING ] && ok "lab-linux-1 WARNING (tc-netem, RTT $(jget "d['lastRttMs']") ms)" || ko "linux status $(jget "d['status']") rtt $(jget "d['lastRttMs']")"

  echo "== Live events (SSE through nginx and the gateway)"
  curl -s -N -m 25 "$GW/monitoring/stream" -H "Authorization: Bearer $TOKEN" -H 'Accept: text/event-stream' > "$TMP/sse.txt" || true
  grep -q '"type":"check.completed"' "$TMP/sse.txt" \
    && ok "SSE delivered $(grep -c '"type":"check.completed"' "$TMP/sse.txt") check.completed events in 25 s (not buffered)" \
    || ko "no check.completed event in 25 s: $(head -c 300 "$TMP/sse.txt")"
else
  echo "== Lab profile not running — monitoring checks skipped (start with --profile lab to run them)"
fi

if echo "$states" | grep -q '^tls-proxy '; then
  echo "== HTTPS front end (tls profile)"
  DOMAIN=$(envval TLS_DOMAIN); DOMAIN=${DOMAIN:-localhost}
  HTTPS_PORT=$(envval HTTPS_PORT); HTTPS_PORT=${HTTPS_PORT:-443}
  HTTP_PORT=$(envval HTTP_PORT); HTTP_PORT=${HTTP_PORT:-80}
  ORIGIN="https://$DOMAIN"; [ "$HTTPS_PORT" = 443 ] || ORIGIN="$ORIGIN:$HTTPS_PORT"
  # -k: the default localhost certificate comes from Caddy's local CA, which this machine does not trust
  S=(-k --resolve "$DOMAIN:$HTTPS_PORT:127.0.0.1")
  [ "$(req "${S[@]}" "$ORIGIN/")" = 200 ] && grep -q '<div id="root">' "$BODY" && ok "UI served over HTTPS ($ORIGIN)" || ko "UI over HTTPS"
  loc=$(curl -s -m 5 -o /dev/null -w '%{http_code} %{redirect_url}' --resolve "$DOMAIN:$HTTP_PORT:127.0.0.1" "http://$DOMAIN:$HTTP_PORT/devices")
  case "$loc" in "308 https://$DOMAIN:$HTTPS_PORT/devices") ok "plain HTTP redirected to HTTPS ($loc)";; *) ko "HTTP → HTTPS redirect: $loc";; esac
  hdr=$(curl -s -m 5 -D - -o /dev/null "${S[@]}" "$ORIGIN/")
  echo "$hdr" | grep -qi '^strict-transport-security:' && echo "$hdr" | grep -qi '^x-frame-options: DENY' \
    && ! echo "$hdr" | grep -qi '^server:' && ok "HSTS + nginx security headers, no Server header" || ko "HTTPS headers: $hdr"
  [ "$(req "${S[@]}" -X POST "$ORIGIN/api/auth/login" -H "Origin: $ORIGIN" -H 'Content-Type: application/json' \
      -d "{\"username\":\"admin\",\"password\":\"$ADMIN_PASSWORD\"}")" = 200 ] \
    && ok "admin login from the HTTPS origin (CORS accepts $ORIGIN)" || ko "login from $ORIGIN: $(head -c 200 "$BODY")"
  TLS_TOKEN=$(jget "d.get('accessToken','')")
  if [ "$LAB" = 1 ]; then
    # the gateway sends the response headers with the first event: wait for real check events, as above
    curl -s -N -m 25 "${S[@]}" "$ORIGIN/api/monitoring/stream" -H "Authorization: Bearer $TLS_TOKEN" \
      -H 'Accept: text/event-stream' > "$TMP/sse-tls.txt" || true
    grep -q '"type":"check.completed"' "$TMP/sse-tls.txt" \
      && ok "SSE delivered $(grep -c '"type":"check.completed"' "$TMP/sse-tls.txt") check.completed events over HTTPS in 25 s" \
      || ko "no check.completed event over HTTPS in 25 s: $(head -c 300 "$TMP/sse-tls.txt")"
  fi
fi

echo
echo "Result: $PASS passed, $FAIL failed"
[ "$FAIL" = 0 ]
