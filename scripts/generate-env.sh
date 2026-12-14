#!/usr/bin/env bash
# Writes a .env from .env.example with a fresh random value for every empty REQUIRED secret.
#   scripts/generate-env.sh            # → .env (refuses to overwrite an existing file)
#   scripts/generate-env.sh path/.env  # → another path
# Other settings keep their .env.example defaults; edit the file afterwards (ports, TLS_DOMAIN, …).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${1:-$ROOT/.env}"
[ -e "$OUT" ] && { echo "$OUT already exists — not overwriting it" >&2; exit 1; }
command -v openssl >/dev/null || { echo "openssl is required" >&2; exit 2; }

hex() { openssl rand -hex "$1"; }
declare -A VALUES=(
  [POSTGRES_PASSWORD]="$(hex 24)"
  [AUTH_DB_PASSWORD]="$(hex 24)"
  [INVENTORY_DB_PASSWORD]="$(hex 24)"
  [MONITORING_DB_PASSWORD]="$(hex 24)"
  [INCIDENT_DB_PASSWORD]="$(hex 24)"
  [ANALYTICS_DB_PASSWORD]="$(hex 24)"
  [JWT_SECRET]="$(hex 48)"
  [CREDENTIALS_ENCRYPTION_KEY]="$(openssl rand -base64 32)"
  [INTERNAL_API_TOKEN]="$(hex 32)"
  [ADMIN_PASSWORD]="Ng-$(hex 12)"
  [LAB_COMMUNITY]="lab$(hex 8)"
)

umask 077
while IFS= read -r line || [ -n "$line" ]; do
  key="${line%%=*}"
  if [[ "$line" == *= && -n "${VALUES[$key]+set}" ]]; then
    printf '%s=%s\n' "$key" "${VALUES[$key]}"
  else
    printf '%s\n' "$line"
  fi
done < "$ROOT/.env.example" > "$OUT"

echo "wrote $OUT (mode 600) — the admin password is ADMIN_PASSWORD in that file" >&2
