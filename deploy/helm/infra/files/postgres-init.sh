#!/usr/bin/env bash
# Database roles and schemas in k3d (P9-T03): what deploy/compose/postgres/init/10-service-schemas.sh (once, on an
# empty volume) and the DB_ROLES of scripts/dev.sh do for Compose, in one idempotent run. Runs as a Job with the
# superuser; passwords come from environment variables named like the .env.local keys. Keep the three in step.
set -euo pipefail

export PGHOST="${PGHOST:-postgres-rw}" PGUSER=postgres PGDATABASE=crypto
# PGPASSWORD is set by the Job (POSTGRES_PASSWORD).
until pg_isready -q; do echo "waiting for PostgreSQL at $PGHOST"; sleep 3; done

# "<role>|<password variable>|<search_path>|<mode>": owner = owns the schema of the same name; readonly = read-only
# transactions by default; monitor = readonly + pg_monitor + USAGE on its schema (statistics only).
ROLES=(
  "account|DB_PASSWORD_ACCOUNT|account|owner"
  "market|DB_PASSWORD_MARKET|market, public|owner"
  "order|DB_PASSWORD_ORDER|order|owner"
  "ledger|DB_PASSWORD_LEDGER|ledger|owner"
  "strategy|DB_PASSWORD_STRATEGY|strategy|owner"
  "audit|DB_PASSWORD_AUDIT|audit|owner"
  "keycloak|DB_PASSWORD_KEYCLOAK|keycloak|owner"
  "apicurio|DB_PASSWORD_APICURIO|apicurio|owner"
  "audit_app|DB_PASSWORD_AUDIT_APP|audit|"
  "grafana_audit|DB_PASSWORD_GRAFANA_AUDIT|audit|readonly"
  "metrics_exporter|DB_PASSWORD_PG_EXPORTER|public|monitor"
)

psql -v ON_ERROR_STOP=1 -q <<'SQL'
-- Nobody gets implicit access to the database or to the public schema.
REVOKE ALL ON DATABASE crypto FROM PUBLIC;
REVOKE CONNECT ON DATABASE postgres FROM PUBLIC;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
-- TimescaleDB lives in public (only market uses it); pg_stat_statements for the exporter (P8-T05).
CREATE EXTENSION IF NOT EXISTS timescaledb;
CREATE EXTENSION IF NOT EXISTS pg_stat_statements;
SQL

for entry in "${ROLES[@]}"; do
  IFS='|' read -r role key search_path mode <<<"$entry"
  password="${!key:-}"
  [ -n "$password" ] || { echo "error: $key is empty" >&2; exit 1; }
  readonly_default=off
  case "$mode" in readonly | monitor) readonly_default=on ;; esac
  psql -v ON_ERROR_STOP=1 -q -v role="$role" -v pw="$password" -v search_path="$search_path" \
    -v mode="$mode" -v readonly_default="$readonly_default" <<'SQL'
SELECT format('CREATE ROLE %I LOGIN', :'role')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'role') \gexec
ALTER ROLE :"role" WITH LOGIN PASSWORD :'pw';
GRANT CONNECT ON DATABASE crypto TO :"role";
SELECT format('ALTER ROLE %I SET search_path = %s', :'role',
  (SELECT string_agg(quote_ident(trim(s)), ', ') FROM unnest(string_to_array(:'search_path', ',')) AS s)) \gexec
ALTER ROLE :"role" SET default_transaction_read_only = :'readonly_default';
SELECT format('CREATE SCHEMA IF NOT EXISTS %I AUTHORIZATION %I', :'role', :'role') WHERE :'mode' = 'owner' \gexec
SELECT format('GRANT pg_monitor TO %I', :'role') WHERE :'mode' = 'monitor' \gexec
SELECT format('GRANT USAGE ON SCHEMA public TO %I', :'role') WHERE :'mode' = 'monitor' OR :'role' = 'market' \gexec
SQL
  echo "role $role ready"
done
