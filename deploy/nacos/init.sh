#!/usr/bin/env bash
# Nacos initialization, idempotent (moved out of scripts/dev.sh in P9-T03 so k3d runs the same steps):
#   - admin user `nacos`: password NACOS_ADMIN_PASSWORD, set once (Nacos 3 has no default password);
#   - namespaces and initial configs of <config dir>/<namespace>/<Data ID> (group DEFAULT_GROUP); configs that
#     exist already are never overwritten (after the first start they are edited in Nacos);
#   - service accounts of NACOS_ACCOUNTS (below), their roles and permissions; permissions no longer listed are removed.
#
# Compose: `scripts/dev.sh up core` runs it with NACOS_ENV_FILE=.env.local (values read from that file).
# k3d: a Job of deploy/helm/infra runs it with the values in environment variables of the same names.
#
#   NACOS_API         default http://127.0.0.1:8848/nacos
#   NACOS_CONFIG_DIR  default deploy/nacos (next to this script)
#   NACOS_ENV_FILE    read the passwords from this file instead of the environment
set -euo pipefail

NACOS_API="${NACOS_API:-http://127.0.0.1:8848/nacos}"
NACOS_CONFIG_DIR="${NACOS_CONFIG_DIR:-$(cd "$(dirname "$0")" && pwd)}"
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

if [ -n "${NACOS_ENV_FILE:-}" ]; then
  env_value() { sed -n "s/^$1=//p" "$NACOS_ENV_FILE" | tail -1; }
else
  env_value() { printenv "$1" || true; }
fi

# Nacos 3 has no default admin password: set it once from .env.local.
init_nacos_admin() {
  local password body code
  password="$(env_value NACOS_ADMIN_PASSWORD)"
  # The HTTP status is always 200; the result code is in the JSON body.
  body="$(curl -s -X POST --data-urlencode "password=${password}" \
    "$NACOS_API/v3/auth/user/admin")"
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
  for dir in "$NACOS_CONFIG_DIR"/*/; do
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

command -v jq >/dev/null || { echo "error: jq is not installed" >&2; exit 1; }
init_nacos_admin
init_nacos_configs
init_nacos_accounts
