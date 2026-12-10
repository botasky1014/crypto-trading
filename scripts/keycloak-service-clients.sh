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

# The steps run inside the container (deploy/keycloak/service-clients.sh, shared with the k3d Job of P9-T03).
docker exec -i \
  -e KC_ADMIN_PW="$(env_value KEYCLOAK_ADMIN_PASSWORD)" \
  -e S_ACCOUNT="$(env_value KEYCLOAK_CLIENT_SECRET_SVC_ACCOUNT)" \
  -e S_ORDER="$(env_value KEYCLOAK_CLIENT_SECRET_SVC_ORDER)" \
  -e S_STRATEGY="$(env_value KEYCLOAK_CLIENT_SECRET_SVC_STRATEGY)" \
  -e S_RISK="$(env_value KEYCLOAK_CLIENT_SECRET_SVC_RISK)" \
  "$CONTAINER" bash -s <"$ROOT_DIR/deploy/keycloak/service-clients.sh"
