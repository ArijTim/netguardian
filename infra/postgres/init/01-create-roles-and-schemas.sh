#!/bin/sh
# NetGuardian — runs once, on first start of an empty PostgreSQL volume.
# One database, one schema per service, one login role per service (least privilege).
# analytics_svc gets READ-ONLY access to the monitoring and incident schemas it reports on.
set -eu

require() { eval "v=\${$1:-}"; [ -n "$v" ] || { echo "Missing env var $1" >&2; exit 1; }; }
for var in AUTH_DB_PASSWORD INVENTORY_DB_PASSWORD MONITORING_DB_PASSWORD INCIDENT_DB_PASSWORD ANALYTICS_DB_PASSWORD; do
  require "$var"
done

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  -v auth_pw="$AUTH_DB_PASSWORD" \
  -v inventory_pw="$INVENTORY_DB_PASSWORD" \
  -v monitoring_pw="$MONITORING_DB_PASSWORD" \
  -v incident_pw="$INCIDENT_DB_PASSWORD" \
  -v analytics_pw="$ANALYTICS_DB_PASSWORD" <<'SQL'
REVOKE CREATE ON SCHEMA public FROM PUBLIC;

CREATE ROLE auth_svc       LOGIN PASSWORD :'auth_pw';
CREATE ROLE inventory_svc  LOGIN PASSWORD :'inventory_pw';
CREATE ROLE monitoring_svc LOGIN PASSWORD :'monitoring_pw';
CREATE ROLE incident_svc   LOGIN PASSWORD :'incident_pw';
CREATE ROLE analytics_svc  LOGIN PASSWORD :'analytics_pw';

CREATE SCHEMA auth       AUTHORIZATION auth_svc;
CREATE SCHEMA inventory  AUTHORIZATION inventory_svc;
CREATE SCHEMA monitoring AUTHORIZATION monitoring_svc;
CREATE SCHEMA incident   AUTHORIZATION incident_svc;

ALTER ROLE auth_svc       SET search_path = auth;
ALTER ROLE inventory_svc  SET search_path = inventory;
ALTER ROLE monitoring_svc SET search_path = monitoring;
ALTER ROLE incident_svc   SET search_path = incident;

-- Analytics read model: SELECT only, including tables created later by Flyway.
GRANT USAGE ON SCHEMA monitoring, incident, inventory TO analytics_svc;
ALTER DEFAULT PRIVILEGES FOR ROLE monitoring_svc IN SCHEMA monitoring GRANT SELECT ON TABLES TO analytics_svc;
ALTER DEFAULT PRIVILEGES FOR ROLE incident_svc   IN SCHEMA incident   GRANT SELECT ON TABLES TO analytics_svc;
ALTER DEFAULT PRIVILEGES FOR ROLE inventory_svc  IN SCHEMA inventory  GRANT SELECT ON TABLES TO analytics_svc;
SQL
