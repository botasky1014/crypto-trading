# shellcheck shell=bash
# Secrets of the k3d cluster from .env.local (P9-T03 / P9-T04 / P9-T05); sourced by the deploy/k3d scripts. The values
# go through a mode-600 temporary file, never through command-line arguments, and never into Git.
#
# Needs from the caller: ROOT_DIR, ENV_FILE, functions die and kc (kubectl with the cluster's context).
#
# Each Secret carries the annotation crypto-trading/checksum (first 16 hex digits of the SHA-256 of its values):
# the install scripts pass it to the charts (a changed value restarts Pods / re-runs init Jobs), and under Argo CD
# bootstrap-argocd.sh compares it to see whether anything changed.

secrets_env_value() { sed -n "s/^$1=//p" "$ENV_FILE" | tail -1; }

# apply_secret <namespace> <name> <file with KEY=value lines> [type]; prints the checksum.
apply_secret() {
  local namespace="$1" name="$2" file="$3" type="${4:-Opaque}" checksum
  checksum="$(shasum -a 256 <"$file" | cut -c1-16)"
  kc create namespace "$namespace" --dry-run=client -o yaml | kc apply -f - >/dev/null
  kc -n "$namespace" create secret generic "$name" --type="$type" --from-env-file="$file" --dry-run=client -o yaml \
    | kc annotate --local -f - "crypto-trading/checksum=$checksum" -o yaml | kc apply -f - >/dev/null
  printf '%s' "$checksum"
}

# Checksum annotation of an existing Secret (empty when the Secret does not exist).
secret_checksum() {
  kc -n "$1" get secret "$2" -o jsonpath='{.metadata.annotations.crypto-trading/checksum}' 2>/dev/null || true
}

# infra-secrets (ct-infra): every key of .env.example except GHCR_*; Alpaca keys may be empty. Prints the checksum.
apply_infra_secrets() {
  local file key value missing=() checksum
  file="$(umask 077; mktemp)"
  while IFS= read -r key; do
    case "$key" in GHCR_*) continue ;; esac
    value="$(secrets_env_value "$key")"
    if [ -z "$value" ]; then
      case "$key" in ALPACA_*) ;; *) missing+=("$key") ;; esac
    fi
    printf '%s=%s\n' "$key" "$value" >>"$file"
  done < <(sed -n 's/^\([A-Z][A-Z0-9_]*\)=.*/\1/p' "$ROOT_DIR/.env.example")
  if [ "${#missing[@]}" -gt 0 ]; then
    rm -f "$file"
    die "empty in .env.local (run scripts/dev.sh up core once to generate): ${missing[*]}"
  fi
  checksum="$(apply_secret ct-infra infra-secrets "$file")"
  printf 'username=postgres\npassword=%s\n' "$(secrets_env_value POSTGRES_PASSWORD)" >"$file"
  apply_secret ct-infra postgres-superuser "$file" kubernetes.io/basic-auth >/dev/null
  rm -f "$file"
  printf '%s' "$checksum"
}

# app-secrets (ct-app): every key listed under secretEnv in an application chart. Prints the checksum.
apply_app_secrets() {
  local file key value missing=() checksum
  file="$(umask 077; mktemp)"
  while IFS= read -r key; do
    value="$(secrets_env_value "$key")"
    [ -n "$value" ] || missing+=("$key")
    printf '%s=%s\n' "$key" "$value" >>"$file"
  done < <(awk '/^secretEnv:/ { s = 1; next } s && /^  - / { print $2; next } { s = 0 }' \
    "$ROOT_DIR"/deploy/helm/apps/*/values.yaml | sort -u)
  if [ "${#missing[@]}" -gt 0 ]; then
    rm -f "$file"
    die "empty in .env.local (run scripts/dev.sh up core once to generate): ${missing[*]}"
  fi
  checksum="$(apply_secret ct-app app-secrets "$file")"
  rm -f "$file"
  printf '%s' "$checksum"
}

# obs-secrets (ct-obs, P9-T07): Grafana (built-in admin, Keycloak client, audit data source) and the exporters of
# PostgreSQL and Redis. Prints the checksum.
apply_obs_secrets() {
  local file key value missing=() checksum
  file="$(umask 077; mktemp)"
  printf 'GRAFANA_ADMIN_USER=grafana-admin\n' >"$file"
  for key in GRAFANA_ADMIN_PASSWORD GRAFANA_OAUTH_CLIENT_SECRET DB_PASSWORD_GRAFANA_AUDIT DB_PASSWORD_PG_EXPORTER \
    REDIS_PASSWORD; do
    value="$(secrets_env_value "$key")"
    [ -n "$value" ] || missing+=("$key")
    printf '%s=%s\n' "$key" "$value" >>"$file"
  done
  if [ "${#missing[@]}" -gt 0 ]; then
    rm -f "$file"
    die "empty in .env.local (run scripts/dev.sh up core once to generate): ${missing[*]}"
  fi
  checksum="$(apply_secret ct-obs obs-secrets "$file")"
  rm -f "$file"
  printf '%s' "$checksum"
}

# Under Argo CD the cluster is managed from Git; the Helm-based install scripts must not run.
refuse_under_argocd() {
  if kc -n argocd get applications.argoproj.io root >/dev/null 2>&1; then
    die "Argo CD manages this cluster (Application root): change the GitOps repository instead; secrets: deploy/k3d/bootstrap-argocd.sh"
  fi
}
