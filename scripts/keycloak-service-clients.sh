#!/usr/bin/env bash
# Create or update the service clients of realm crypto-trading in the running Keycloak (P4-T04, design.md 8.1):
#
#   scripts/keycloak-service-clients.sh
#
# A new environment gets them from deploy/keycloak/realm-crypto-trading.json, but the realm file is only imported
# when the realm does not exist yet. Run this for a realm created before P4-T04, or after a
# KEYCLOAK_CLIENT_SECRET_SVC_* value in .env.local changed (the secret in Keycloak must equal the one in Vault).
# Idempotent:
#   - client scopes internal.ledger / internal.order / internal.strategy / internal.market-data (P7-T05);
#   - confidential clients svc-account / svc-order / svc-strategy / svc-risk (client_credentials only), secret from
#     .env.local;
#   - default client scopes of each client: `basic` (the sub claim) and the internal scopes it is granted, nothing
#     else (no realm roles in its tokens).
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
ENV_FILE="$ROOT_DIR/.env.local"
CONTAINER=crypto-trading-keycloak-1

die() { echo "error: $*" >&2; exit 1; }
[ -f "$ENV_FILE" ] || die ".env.local not found (run scripts/dev.sh up core first)"
docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null | grep -q true \
  || die "$CONTAINER is not running (scripts/dev.sh up core)"

env_value() { sed -n "s/^$1=//p" "$ENV_FILE" | tail -1; }
for key in KEYCLOAK_ADMIN_PASSWORD KEYCLOAK_CLIENT_SECRET_SVC_ACCOUNT KEYCLOAK_CLIENT_SECRET_SVC_ORDER \
    KEYCLOAK_CLIENT_SECRET_SVC_STRATEGY KEYCLOAK_CLIENT_SECRET_SVC_RISK; do
  [ -n "$(env_value "$key")" ] || die "$key is empty in .env.local (run scripts/dev.sh up core)"
done

# Runs inside the container (no awk there). Secrets come in through the environment, never as arguments.
read -r -d '' IN_CONTAINER <<'SCRIPT' || true
set -euo pipefail
K=/opt/keycloak/bin/kcadm.sh
R=crypto-trading
CONFIG=$(mktemp)
trap 'rm -f "$CONFIG"' EXIT
kc() { $K "$@" --config "$CONFIG"; }
kc config credentials --server http://localhost:8180 --realm master --user kc-admin --password "$KC_ADMIN_PW" >/dev/null

for scope in internal.ledger internal.order internal.strategy internal.market-data; do
  if ! kc get client-scopes -r $R --fields name --format csv --noquotes | grep -qx "$scope"; then
    kc create client-scopes -r $R -s name=$scope -s protocol=openid-connect \
      -s description="Internal API of ${scope#internal.} (service accounts only, design.md 8.1)" \
      -s 'attributes."include.in.token.scope"=true' -s 'attributes."display.on.consent.screen"=false' >/dev/null
    echo "client scope $scope created"
  fi
done

scope_id() {
  local id name
  while IFS=, read -r id name; do
    if [ "$name" = "$1" ]; then echo "$id"; fi
  done < <(kc get client-scopes -r $R --fields id,name --format csv --noquotes)
}

setup_client() {
  local client=$1 secret=$2 id s
  shift 2
  id=$(kc get clients -r $R -q clientId=$client --fields id --format csv --noquotes)
  if [ -z "$id" ]; then
    id=$(kc create clients -r $R -i -s clientId=$client -s name="$client (service account)" \
      -s protocol=openid-connect -s publicClient=false -s clientAuthenticatorType=client-secret \
      -s serviceAccountsEnabled=true -s standardFlowEnabled=false -s implicitFlowEnabled=false \
      -s directAccessGrantsEnabled=false -s 'attributes."client_credentials.use_refresh_token"=false')
    echo "client $client created"
  fi
  kc update clients/$id -r $R -s secret="$secret"
  for s in $(kc get clients/$id/default-client-scopes -r $R --fields name --format csv --noquotes); do
    kc delete clients/$id/default-client-scopes/$(scope_id $s) -r $R
  done
  for s in $(kc get clients/$id/optional-client-scopes -r $R --fields name --format csv --noquotes); do
    kc delete clients/$id/optional-client-scopes/$(scope_id $s) -r $R
  done
  for s in basic "$@"; do
    kc update clients/$id/default-client-scopes/$(scope_id $s) -r $R
  done
  echo "client $client ready: default scopes basic $*"
}

# Grants (design.md 7.2): account calls ledger, order and strategy; order calls ledger; strategy places orders and
# reads market-data's bar history (P7-T05); risk reads ledger's portfolio summary (P7-T02).
setup_client svc-account "$S_ACCOUNT" internal.ledger internal.order internal.strategy
setup_client svc-order "$S_ORDER" internal.ledger
setup_client svc-strategy "$S_STRATEGY" internal.order internal.market-data internal.ledger
setup_client svc-risk "$S_RISK" internal.ledger
SCRIPT

docker exec -i \
  -e KC_ADMIN_PW="$(env_value KEYCLOAK_ADMIN_PASSWORD)" \
  -e S_ACCOUNT="$(env_value KEYCLOAK_CLIENT_SECRET_SVC_ACCOUNT)" \
  -e S_ORDER="$(env_value KEYCLOAK_CLIENT_SECRET_SVC_ORDER)" \
  -e S_STRATEGY="$(env_value KEYCLOAK_CLIENT_SECRET_SVC_STRATEGY)" \
  -e S_RISK="$(env_value KEYCLOAK_CLIENT_SECRET_SVC_RISK)" \
  "$CONTAINER" bash -s <<<"$IN_CONTAINER"
