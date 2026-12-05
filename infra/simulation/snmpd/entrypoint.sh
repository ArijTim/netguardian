#!/bin/sh
# Writes snmpd.conf from environment variables, then runs snmpd in the foreground.
#   LAB_COMMUNITY        v2c read-only community (required)
#   LAB_V3_USER / LAB_V3_AUTH / LAB_V3_PRIV   optional SNMPv3 user (SHA-256 / AES-128, authPriv)
#   LAB_SYS_NAME / LAB_SYS_DESCR / LAB_SYS_OBJECT_ID / LAB_SYS_LOCATION
#   LAB_LATENCY_MS / LAB_LOSS_PCT  optional tc-netem impairment on eth0 (needs NET_ADMIN)
set -eu
: "${LAB_COMMUNITY:?LAB_COMMUNITY is required}"
CONF=/etc/snmp/snmpd.conf
{
  echo "agentaddress udp:161"
  echo "rocommunity ${LAB_COMMUNITY} default"
  echo "sysName ${LAB_SYS_NAME:-$(hostname)}"
  echo "sysLocation ${LAB_SYS_LOCATION:-Docker lab}"
  echo "sysContact lab@netguardian.local"
  [ -n "${LAB_SYS_DESCR:-}" ] && echo "sysDescr ${LAB_SYS_DESCR}"
  [ -n "${LAB_SYS_OBJECT_ID:-}" ] && echo "sysObjectID ${LAB_SYS_OBJECT_ID}"
  echo "view all included .1"
  if [ -n "${LAB_V3_USER:-}" ]; then
    echo "createUser ${LAB_V3_USER} SHA-256 \"${LAB_V3_AUTH:?}\" AES \"${LAB_V3_PRIV:?}\""
    echo "rouser ${LAB_V3_USER} priv"
  fi
} > "$CONF"
if [ -n "${LAB_LATENCY_MS:-}${LAB_LOSS_PCT:-}" ] && command -v tc >/dev/null; then
  tc qdisc add dev eth0 root netem delay "${LAB_LATENCY_MS:-0}ms" 5ms loss "${LAB_LOSS_PCT:-0}%" 2>/dev/null \
    || echo "netem unavailable (missing NET_ADMIN?) — continuing without impairment"
fi
exec /usr/sbin/snmpd -f -Lo -C -c "$CONF" -p /run/snmpd.pid
