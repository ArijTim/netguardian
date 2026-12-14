# Sourced by the stack scripts. Waits until the gateway can route to every service (Eureka registration + the
# gateway's load-balancer cache), instead of a fixed sleep. Usage: wait_gateway <api base url> <admin password>
#
# The login endpoint has a strict per-IP rate limit (10/min by default), so readiness of auth-service is probed with an
# empty registration request (400 once routed, 503 before) and the admin logs in only once that route is up.
# monitoring/overview also needs monitoring-service to reach device- and incident-service: their Eureka client caches
# fill a few seconds after the gateway's, and a scenario started earlier sees 502/500 on service-to-service calls.
wait_gateway() {
  local gw="$1" pw="$2" token="" code route ok
  for _ in $(seq 1 90); do
    code=$(curl -s -m 5 -o /dev/null -w '%{http_code}' -X POST "$gw/auth/register" -H 'Content-Type: application/json' -d '{}' || true)
    [ "$code" = 400 ] && break
    sleep 3
  done
  [ "$code" = 400 ] || { echo "!! auth-service not routable through the gateway (last status $code)"; return 1; }
  for _ in 1 2 3; do
    token=$(curl -s -m 5 -X POST "$gw/auth/login" -H 'Content-Type: application/json' \
      -d "{\"username\":\"admin\",\"password\":\"$pw\"}" | sed -n 's/.*"accessToken":"\([^"]*\)".*/\1/p' || true)
    [ -n "$token" ] && break
    sleep 10
  done
  [ -n "$token" ] || { echo "!! admin login failed"; return 1; }
  for _ in $(seq 1 90); do
    ok=1
    for route in "devices?size=1" "monitoring/rules" "incidents?size=1" "analytics/uptime-summary" "monitoring/overview"; do
      code=$(curl -s -m 5 -o /dev/null -w '%{http_code}' "$gw/$route" -H "Authorization: Bearer $token" || true)
      case "$code" in 2??) ;; *) ok=0 ;; esac
    done
    [ "$ok" = 1 ] && { echo "   gateway routes ready"; return 0; }
    sleep 3
  done
  echo "!! gateway routes not ready after 270 s"; return 1
}
