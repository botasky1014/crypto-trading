#!/usr/bin/env bash
# Local middleware helper (Docker Compose).
#
#   scripts/dev.sh up <profile...>   start profiles (core, mq, obs, obs-extra, mock) and wait until healthy;
#                                    mq needs core (Apicurio stores its data in PostgreSQL); obs-extra (exporters
#                                    of PostgreSQL, Redis and Kafka) needs core, mq and obs, given or already running
#   scripts/dev.sh down              stop all containers (volumes are kept)
#   scripts/dev.sh ps                list containers and their health
#   scripts/dev.sh stats             one-off memory / CPU snapshot
#   scripts/dev.sh logs <service>    follow the logs of one service
#   scripts/dev.sh reset             stop everything and DELETE all volumes (asks first)
#   scripts/dev.sh env               only fill in .env.local (as `up` does), e.g. on a machine that runs k3d only
#                                    (deploy/ec2/bootstrap.sh)
#
# Secrets come from .env.local in the repository root. `up` generates a random value for
# every key of .env.example that is missing from .env.local (except the Alpaca key, which you
# fill in yourself); existing values are never changed.
# `up core` also runs deploy/nacos/init.sh (Nacos admin password, namespaces, missing initial configs of
# deploy/nacos/, service accounts svc-dev / config-admin / ops), creates the extra database login roles
# (DB_ROLES) and runs scripts/vault-init.sh and scripts/keycloak-service-clients.sh.
# `up mock` first builds the alpaca-mock image (./gradlew :tools:alpaca-mock:jibDockerBuild).
# `up core` / `up obs` create logs/ in the repository root first (JSON logs of the services and Keycloak, read by Alloy).
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
COMPOSE_FILE="$ROOT_DIR/deploy/compose/docker-compose.yml"
ENV_FILE="$ROOT_DIR/.env.local"
ENV_EXAMPLE="$ROOT_DIR/.env.example"
ALL_PROFILES=(core mq obs obs-extra mock)
# Keys of .env.example that you fill in yourself: never generated.
USER_PROVIDED_KEYS=(ALPACA_KEY_ID ALPACA_SECRET_KEY GHCR_USERNAME GHCR_READ_TOKEN)
# Database login roles without a schema of their own, created on every `up core` (also for a data volume that
# was initialized before the role existed); the password is re-applied from .env.local. The schema owner grants
# the privileges (Flyway). "<role>|<password key>|<search_path schema>[|readonly]"; readonly roles also default to
# read-only transactions.
#   audit_app      audit-service at runtime (P6-T03): role "audit" owns schema audit and runs Flyway
#   grafana_audit  Grafana's PostgreSQL data source (P6-T10): SELECT on audit metadata, granted by audit-service
#   metrics_exporter  PostgreSQL exporter (profile obs-extra, P8-T05); mode "monitor" = readonly + member of pg_monitor
#                     + USAGE on its schema (statistics views and pg_stat_statements, no table data)
DB_ROLES=(
  "audit_app|DB_PASSWORD_AUDIT_APP|audit"
  "grafana_audit|DB_PASSWORD_GRAFANA_AUDIT|audit|readonly"
  "metrics_exporter|DB_PASSWORD_PG_EXPORTER|public|monitor"
)

die() { echo "error: $*" >&2; exit 1; }

usage() {
  sed -n '2,21p' "$0" | sed 's/^# \{0,1\}//'
  exit "${1:-0}"
}

# Fill in missing keys of .env.local with random values.
ensure_env() {
  [ -f "$ENV_FILE" ] || { umask 077; : >"$ENV_FILE"; }
  local key generated=() missing=()
  while IFS= read -r key; do
    if [[ " ${USER_PROVIDED_KEYS[*]} " == *" $key "* ]]; then
      grep -qE "^${key}=" "$ENV_FILE" || printf '%s=\n' "$key" >>"$ENV_FILE"
      grep -qE "^${key}=.+" "$ENV_FILE" || missing+=("$key")
      continue
    fi
    if ! grep -qE "^${key}=.+" "$ENV_FILE"; then
      local value
      case "$key" in
        NACOS_AUTH_TOKEN) value="$(openssl rand -base64 32)" ;;
        *) value="$(openssl rand -hex 16)" ;;
      esac
      # Drop an empty "KEY=" line if present, then append the generated value.
      # "-i.bak" is the in-place form both BSD (macOS) and GNU sed accept.
      sed -i.bak "/^${key}=\$/d" "$ENV_FILE" && rm -f "$ENV_FILE.bak"
      printf '%s=%s\n' "$key" "$value" >>"$ENV_FILE"
      generated+=("$key")
    fi
  done < <(sed -n 's/^\([A-Z][A-Z0-9_]*\)=.*/\1/p' "$ENV_EXAMPLE")
  if [ "${#generated[@]}" -gt 0 ]; then
    echo "Generated random values in .env.local for: ${generated[*]}"
  fi
  if [ "${#missing[@]}" -gt 0 ]; then
    echo "note: fill in .env.local yourself (Alpaca from P2, GHCR from P9; see .env.example): ${missing[*]}"
  fi
}

env_value() { sed -n "s/^$1=//p" "$ENV_FILE" | tail -1; }

# Every compose call sees all profiles, so `down` / `ps` cover whatever is running.
compose() {
  local args=() p
  for p in "${ALL_PROFILES[@]}"; do args+=(--profile "$p"); done
  docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" "${args[@]}" "$@"
}

# Creates or updates the roles of DB_ROLES (idempotent).
init_db_roles() {
  local entry role key schema mode password readonly monitor
  for entry in "${DB_ROLES[@]}"; do
    IFS='|' read -r role key schema mode <<<"$entry"
    password="$(env_value "$key")"
    [ -n "$password" ] || die "$key is empty in .env.local"
    readonly=off monitor=off
    [ "$mode" = readonly ] && readonly=on
    [ "$mode" = monitor ] && readonly=on monitor=on
    compose exec -T postgres psql -v ON_ERROR_STOP=1 -q -U postgres -d crypto \
      -v role="$role" -v pw="$password" -v schema="$schema" -v readonly="$readonly" -v monitor="$monitor" \
      >/dev/null <<'SQL'
SELECT format('CREATE ROLE %I LOGIN', :'role')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'role') \gexec
ALTER ROLE :"role" WITH LOGIN PASSWORD :'pw';
GRANT CONNECT ON DATABASE crypto TO :"role";
ALTER ROLE :"role" SET search_path = :"schema";
ALTER ROLE :"role" SET default_transaction_read_only = :'readonly';
SELECT format('GRANT pg_monitor TO %I', :'role') WHERE :'monitor' = 'on' \gexec
-- The schema of pg_stat_statements (public is closed to other roles in this database); no table privileges.
SELECT format('GRANT USAGE ON SCHEMA %I TO %I', :'schema', :'role') WHERE :'monitor' = 'on' \gexec
SQL
  done
  # Query statistics for the PostgreSQL exporter (slow queries, design.md 9.1); the library is preloaded (Compose).
  compose exec -T postgres psql -v ON_ERROR_STOP=1 -q -U postgres -d crypto \
    -c 'CREATE EXTENSION IF NOT EXISTS pg_stat_statements' >/dev/null
}

# True when a Compose service is running (started by an earlier `up`).
running() {
  compose ps --status running --services 2>/dev/null | grep -qx "$1"
}

cmd_up() {
  [ $# -gt 0 ] || die "no profile given, e.g. scripts/dev.sh up core"
  local p valid
  for p in "$@"; do
    valid=false
    for v in "${ALL_PROFILES[@]}"; do [ "$p" = "$v" ] && valid=true; done
    $valid || die "unknown profile '$p' (expected: ${ALL_PROFILES[*]})"
  done
  # Apicurio (mq) stores its data in PostgreSQL (core).
  if [[ " $* " == *" mq "* && " $* " != *" core "* ]]; then
    die "profile mq needs core (Apicurio uses PostgreSQL): scripts/dev.sh up core mq"
  fi
  ensure_env
  # After ensure_env: `docker compose ps` refuses to run while a key the Compose file requires is missing.
  # The exporters scrape PostgreSQL / Redis (core) and Kafka (mq) and are scraped by Prometheus (obs).
  if [[ " $* " == *" obs-extra "* ]]; then
    local need svc
    for need in core:postgres mq:kafka obs:prometheus; do
      svc="${need#*:}"; need="${need%%:*}"
      [[ " $* " == *" $need "* ]] || running "$svc" \
        || die "profile obs-extra needs $need (given or running): scripts/dev.sh up core mq obs obs-extra"
    done
  fi
  local args=()
  for p in "$@"; do
    args+=(--profile "$p")
    if [ "$p" = mock ]; then
      echo "Building the alpaca-mock image (jibDockerBuild)..."
      # The Gradle daemon may have another PATH: give Jib the docker binary this shell uses.
      "$ROOT_DIR/gradlew" -p "$ROOT_DIR" -q :tools:alpaca-mock:jibDockerBuild \
        -Djib.dockerClient.executable="$(command -v docker)"
    fi
    # JSON logs: Keycloak (`core`) writes logs/keycloak.json, Alloy (`obs`) reads the directory (bind mounts);
    # create it as the current user before Docker would.
    case "$p" in core | obs) mkdir -p "$ROOT_DIR/logs" ;; esac
  done
  docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" "${args[@]}" up -d --wait --wait-timeout 300
  for p in "$@"; do
    if [ "$p" = core ]; then
      NACOS_ENV_FILE="$ENV_FILE" "$ROOT_DIR/deploy/nacos/init.sh" || echo "warning: deploy/nacos/init.sh failed" >&2
      init_db_roles
      # Vault dev mode loses everything on restart: re-create the secrets, policies and AppRoles.
      "$ROOT_DIR/scripts/vault-init.sh" || echo "warning: scripts/vault-init.sh failed" >&2
      # Service clients and their secrets also for a realm imported before P4-T04 (the file is not re-imported).
      "$ROOT_DIR/scripts/keycloak-service-clients.sh" >/dev/null \
        || echo "warning: scripts/keycloak-service-clients.sh failed" >&2
    fi
    # The exporter's role also when core was started before it existed (core is running, checked above).
    if [ "$p" = obs-extra ] && [[ " $* " != *" core "* ]]; then
      init_db_roles
    fi
  done
  compose ps --format 'table {{.Service}}\t{{.Status}}\t{{.Ports}}'
}

cmd_reset() {
  echo "This stops all containers and DELETES all volumes (database, Redis, Nacos data)."
  read -r -p "Type 'reset' to continue: " answer
  [ "$answer" = reset ] || { echo "Aborted."; exit 1; }
  compose down --volumes --remove-orphans
}

[ -f "$ENV_EXAMPLE" ] || die ".env.example not found"
command -v docker >/dev/null || die "docker is not installed"
command -v jq >/dev/null || die "jq is not installed (brew install jq)"

case "${1:-}" in
  up) shift; cmd_up "$@" ;;
  down) ensure_env; compose down --remove-orphans ;;
  ps) ensure_env; compose ps --format 'table {{.Service}}\t{{.Status}}\t{{.Ports}}' ;;
  stats) docker stats --no-stream --format 'table {{.Name}}\t{{.MemUsage}}\t{{.MemPerc}}\t{{.CPUPerc}}' \
           $(docker ps -q --filter label=com.docker.compose.project=crypto-trading) ;;
  logs) [ $# -eq 2 ] || die "usage: scripts/dev.sh logs <service>"; ensure_env; compose logs -f --tail 200 "$2" ;;
  reset) ensure_env; cmd_reset ;;
  env) ensure_env ;;
  -h|--help|help|"") usage 0 ;;
  *) echo "unknown command: $1" >&2; usage 1 ;;
esac
