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
#
# Secrets come from .env.local in the repository root. `up` generates a random value for
# every key of .env.example that is missing from .env.local (except the Alpaca key, which you
# fill in yourself); existing values are never changed.
# `up core` also creates the Nacos namespaces, publishes missing initial configs (deploy/nacos/),
# sets up the Nacos service accounts (svc-dev, config-admin), creates the extra database login roles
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
NACOS_API=http://127.0.0.1:8848/nacos
# Nacos accounts with least privilege (namespace `dev`); the admin user `nacos` is for the console only.
#   svc-dev       all services: read config, register / discover services
#   config-admin  only the account service (admin config API, design.md 5.10, P6-T05): read and write the
#                 business configs it manages (the Data IDs below), nothing else
#   ops           people, for emergencies in the Nacos console (P6-T05): read and write every config of the namespace
# Permissions of these roles that are no longer listed here are removed (narrowed config-admin in P6-T05).
# Passwords come from .env.local and are re-applied on every run, so they always match the file.
# A resource is "<namespace>:<group>:<type>/<name>"; actions are r, w, rw.
NACOS_NS=dev
NACOS_ACCOUNTS=(
  "svc-dev|NACOS_SERVICE_PASSWORD|${NACOS_NS}:*:config/*|r"
  "svc-dev|NACOS_SERVICE_PASSWORD|${NACOS_NS}:*:naming/*|rw"
  "config-admin|NACOS_CONFIG_ADMIN_PASSWORD|${NACOS_NS}:DEFAULT_GROUP:config/risk.yaml|rw"
  "config-admin|NACOS_CONFIG_ADMIN_PASSWORD|${NACOS_NS}:DEFAULT_GROUP:config/order.yaml|rw"
  "config-admin|NACOS_CONFIG_ADMIN_PASSWORD|${NACOS_NS}:DEFAULT_GROUP:config/ledger.yaml|rw"
  "config-admin|NACOS_CONFIG_ADMIN_PASSWORD|${NACOS_NS}:DEFAULT_GROUP:config/account.yaml|rw"
  "config-admin|NACOS_CONFIG_ADMIN_PASSWORD|${NACOS_NS}:DEFAULT_GROUP:config/strategy.yaml|rw"
  "config-admin|NACOS_CONFIG_ADMIN_PASSWORD|${NACOS_NS}:DEFAULT_GROUP:config/market-data.yaml|rw"
  "ops|NACOS_OPS_PASSWORD|${NACOS_NS}:*:config/*|rw"
)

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
  sed -n '2,19p' "$0" | sed 's/^# \{0,1\}//'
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
      sed -i '' "/^${key}=\$/d" "$ENV_FILE"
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

# Nacos 3 has no default admin password: set it once from .env.local.
init_nacos_admin() {
  local password body code
  password="$(env_value NACOS_ADMIN_PASSWORD)"
  # The HTTP status is always 200; the result code is in the JSON body.
  body="$(curl -s -X POST --data-urlencode "password=${password}" \
    http://127.0.0.1:8848/nacos/v3/auth/user/admin)"
  code="$(printf '%s' "$body" | jq -r '.code // empty' 2>/dev/null)"
  case "$code" in
    0|200) echo "Nacos admin user 'nacos' initialized (password: NACOS_ADMIN_PASSWORD in .env.local)" ;;
    409) ;;  # already initialized
    *) echo "warning: could not initialize the Nacos admin user: $body" >&2 ;;
  esac
}

nacos_admin_token() {
  curl -s -X POST --data-urlencode username=nacos \
    --data-urlencode "password=$(env_value NACOS_ADMIN_PASSWORD)" \
    "$NACOS_API/v3/auth/user/login" | jq -r '.accessToken // empty' 2>/dev/null
}

init_nacos_accounts() {
  local token entry user key resource action password body done_users=" "
  token="$(nacos_admin_token)"
  if [ -z "$token" ]; then
    echo "warning: could not log in to Nacos; service accounts were not set up" >&2
    return
  fi
  local auth=(-H "accessToken: $token")
  for entry in "${NACOS_ACCOUNTS[@]}"; do
    IFS='|' read -r user key resource action <<<"$entry"
    # The role has the same name as the user.
    if [[ "$done_users" != *" $user "* ]]; then
      password="$(env_value "$key")"
      if curl -s "${auth[@]}" "$NACOS_API/v3/auth/user/list?pageNo=1&pageSize=100&search=accurate&username=$user" \
          | jq -e --arg u "$user" '.data.pageItems[] | select(.username == $u)' >/dev/null; then
        body="$(curl -s -X PUT "${auth[@]}" --data-urlencode "username=$user" \
          --data-urlencode "newPassword=$password" "$NACOS_API/v3/auth/user")"
      else
        body="$(curl -s -X POST "${auth[@]}" --data-urlencode "username=$user" \
          --data-urlencode "password=$password" "$NACOS_API/v3/auth/user")"
        echo "Nacos user '$user' created (password: $key in .env.local)"
      fi
      [ "$(printf '%s' "$body" | jq -r '.code // empty' 2>/dev/null)" = 0 ] \
        || echo "warning: could not set up Nacos user '$user': $body" >&2
      if ! curl -s "${auth[@]}" "$NACOS_API/v3/auth/role/list?pageNo=1&pageSize=100&search=accurate&username=$user&role=$user" \
          | jq -e --arg u "$user" '.data.pageItems[] | select(.role == $u and .username == $u)' >/dev/null; then
        body="$(curl -s -X POST "${auth[@]}" --data-urlencode "role=$user" \
          --data-urlencode "username=$user" "$NACOS_API/v3/auth/role")"
        [ "$(printf '%s' "$body" | jq -r '.code // empty' 2>/dev/null)" = 0 ] \
          || echo "warning: could not add Nacos role '$user': $body" >&2
      fi
      done_users+="$user "
    fi
    if ! curl -s "${auth[@]}" "$NACOS_API/v3/auth/permission/list?pageNo=1&pageSize=100&role=$user" \
        | jq -e --arg r "$resource" --arg a "$action" \
          '.data.pageItems[] | select(.resource == $r and .action == $a)' >/dev/null; then
      body="$(curl -s -X POST "${auth[@]}" --data-urlencode "role=$user" \
        --data-urlencode "resource=$resource" --data-urlencode "action=$action" \
        "$NACOS_API/v3/auth/permission")"
      if [ "$(printf '%s' "$body" | jq -r '.code // empty' 2>/dev/null)" = 0 ]; then
        echo "Nacos permission granted: $user $action $resource"
      else
        echo "warning: could not grant Nacos permission '$user $action $resource': $body" >&2
      fi
    fi
  done
  prune_nacos_permissions "$token"
}

# Removes the permissions of the NACOS_ACCOUNTS roles that the list no longer contains.
prune_nacos_permissions() {
  local token="$1" user listed body resource action
  local auth=(-H "accessToken: $token")
  for user in $(printf '%s\n' "${NACOS_ACCOUNTS[@]}" | cut -d'|' -f1 | sort -u); do
    listed="$(printf '%s\n' "${NACOS_ACCOUNTS[@]}" | awk -F'|' -v u="$user" '$1 == u { print $3 "|" $4 }')"
    while IFS='|' read -r resource action; do
      [ -n "$resource" ] || continue
      if ! grep -qxF "$resource|$action" <<<"$listed"; then
        body="$(curl -s -X DELETE "${auth[@]}" "$NACOS_API/v3/auth/permission?role=$(jq -rn --arg v "$user" '$v|@uri')&resource=$(jq -rn --arg v "$resource" '$v|@uri')&action=$action")"
        if [ "$(printf '%s' "$body" | jq -r '.code // empty' 2>/dev/null)" = 0 ]; then
          echo "Nacos permission removed: $user $action $resource"
        else
          echo "warning: could not remove Nacos permission '$user $action $resource': $body" >&2
        fi
      fi
    done < <(curl -s "${auth[@]}" "$NACOS_API/v3/auth/permission/list?pageNo=1&pageSize=100&role=$user" \
      | jq -r '.data.pageItems[] | .resource + "|" + .action')
  done
}

# Create the namespaces and publish the initial configs of deploy/nacos/<namespace>/<dataId>.
# Existing configs are never overwritten: after the first start they are edited in Nacos.
init_nacos_configs() {
  local token dir ns file data_id body code
  token="$(nacos_admin_token)"
  if [ -z "$token" ]; then
    echo "warning: could not log in to Nacos; initial configs were not published" >&2
    return
  fi
  for dir in "$ROOT_DIR"/deploy/nacos/*/; do
    [ -d "$dir" ] || continue
    ns="$(basename "$dir")"
    if ! curl -s -H "accessToken: $token" "$NACOS_API/v3/admin/core/namespace/list" \
        | jq -e --arg ns "$ns" '.data[] | select(.namespace == $ns)' >/dev/null; then
      body="$(curl -s -X POST -H "accessToken: $token" --data-urlencode "namespaceId=$ns" \
        --data-urlencode "namespaceName=$ns" "$NACOS_API/v3/admin/core/namespace")"
      code="$(printf '%s' "$body" | jq -r '.code // empty' 2>/dev/null)"
      if [ "$code" != 0 ]; then
        echo "warning: could not create Nacos namespace '$ns': $body" >&2
        continue
      fi
      echo "Nacos namespace '$ns' created"
    fi
    for file in "$dir"*; do
      [ -f "$file" ] || continue
      data_id="$(basename "$file")"
      code="$(curl -s -G -H "accessToken: $token" --data-urlencode "dataId=$data_id" \
        --data-urlencode groupName=DEFAULT_GROUP --data-urlencode "namespaceId=$ns" \
        "$NACOS_API/v3/admin/cs/config" | jq -r '.code // empty' 2>/dev/null)"
      [ "$code" = 0 ] && continue  # already exists: keep what is in Nacos
      body="$(curl -s -X POST -H "accessToken: $token" --data-urlencode "dataId=$data_id" \
        --data-urlencode groupName=DEFAULT_GROUP --data-urlencode "namespaceId=$ns" \
        --data-urlencode type=yaml --data-urlencode "content@$file" \
        "$NACOS_API/v3/admin/cs/config")"
      code="$(printf '%s' "$body" | jq -r '.code // empty' 2>/dev/null)"
      if [ "$code" = 0 ]; then
        echo "Nacos config '$ns/$data_id' published"
      else
        echo "warning: could not publish Nacos config '$ns/$data_id': $body" >&2
      fi
    done
  done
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
      init_nacos_admin; init_nacos_configs; init_nacos_accounts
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
  -h|--help|help|"") usage 0 ;;
  *) echo "unknown command: $1" >&2; usage 1 ;;
esac
