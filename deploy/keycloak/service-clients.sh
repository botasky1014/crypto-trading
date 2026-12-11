#!/usr/bin/env bash
# Service clients of realm crypto-trading (P4-T04, design.md 8.1), run inside a Keycloak image (kcadm.sh, no awk):
#   - Compose: scripts/keycloak-service-clients.sh pipes this file into the keycloak container;
#   - k3d (P9-T03): a Job of deploy/helm/infra runs it against the keycloak Service (KC_SERVER).
# Secrets come in through the environment, never as arguments: KC_ADMIN_PW, S_ACCOUNT, S_ORDER, S_STRATEGY, S_RISK.
# KC_SERVER defaults to http://localhost:8180 (inside the Compose container).
set -euo pipefail
K=/opt/keycloak/bin/kcadm.sh
R=crypto-trading
CONFIG=$(mktemp)
trap 'rm -f "$CONFIG"' EXIT
kc() { $K "$@" --config "$CONFIG"; }
kc config credentials --server "${KC_SERVER:-http://localhost:8180}" --realm master --user kc-admin --password "$KC_ADMIN_PW" >/dev/null

for scope in internal.ledger internal.order internal.strategy internal.market-data; do
  if ! grep -qx "$scope" <<<"$(kc get client-scopes -r $R --fields name --format csv --noquotes)"; then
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
  id=$(kc get clients -r $R -q clientId="$client" --fields id --format csv --noquotes)
  if [ -z "$id" ]; then
    id=$(kc create clients -r $R -i -s clientId="$client" -s name="$client (service account)" \
      -s protocol=openid-connect -s publicClient=false -s clientAuthenticatorType=client-secret \
      -s serviceAccountsEnabled=true -s standardFlowEnabled=false -s implicitFlowEnabled=false \
      -s directAccessGrantsEnabled=false -s 'attributes."client_credentials.use_refresh_token"=false')
    echo "client $client created"
  fi
  kc update clients/"$id" -r $R -s secret="$secret"
  for s in $(kc get clients/"$id"/default-client-scopes -r $R --fields name --format csv --noquotes); do
    kc delete clients/"$id"/default-client-scopes/"$(scope_id "$s")" -r $R
  done
  for s in $(kc get clients/"$id"/optional-client-scopes -r $R --fields name --format csv --noquotes); do
    kc delete clients/"$id"/optional-client-scopes/"$(scope_id "$s")" -r $R
  done
  for s in basic "$@"; do
    kc update clients/"$id"/default-client-scopes/"$(scope_id "$s")" -r $R
  done
  echo "client $client ready: default scopes basic $*"
}

# Grants (design.md 7.2): account calls ledger, order and strategy; order calls ledger; strategy places orders and
# reads market-data's bar history (P7-T05); risk reads ledger's portfolio summary (P7-T02).
setup_client svc-account "$S_ACCOUNT" internal.ledger internal.order internal.strategy
setup_client svc-order "$S_ORDER" internal.ledger
setup_client svc-strategy "$S_STRATEGY" internal.order internal.market-data internal.ledger
setup_client svc-risk "$S_RISK" internal.ledger

# Redirect URIs, web origins and post-logout redirect URIs of the browser client `web`, as in the realm file: a realm imported before an
# address was added gets it here (k3d entry point https://localhost:8443, P9-T06). Keep both lists in line with
# deploy/keycloak/realm-crypto-trading.json.
id=$(kc get clients -r $R -q clientId=web --fields id --format csv --noquotes)
kc update clients/"$id" -r $R \
  -s 'redirectUris=["http://localhost:8080/swagger-ui/*","http://localhost:12345/http-client/callback","http://localhost:5173/*","https://localhost:8443/*"]' \
  -s 'webOrigins=["http://localhost:8080","http://localhost:5173","https://localhost:8443"]' \
  -s 'attributes."post.logout.redirect.uris"=http://localhost:5173/*##http://localhost:8080/*##https://localhost:8443/*'
echo "client web ready: redirect URIs, web origins, post-logout redirect URIs"

# The same for Grafana's client `grafana`: Compose (localhost:3000) and k3d (https://localhost:8443/grafana, P9-T07).
id=$(kc get clients -r $R -q clientId=grafana --fields id --format csv --noquotes)
kc update clients/"$id" -r $R \
  -s 'redirectUris=["http://localhost:3000/login/generic_oauth","https://localhost:8443/grafana/login/generic_oauth"]' \
  -s 'webOrigins=["http://localhost:3000","https://localhost:8443"]' \
  -s 'attributes."post.logout.redirect.uris"=http://localhost:3000/*##https://localhost:8443/grafana/*'
echo "client grafana ready: redirect URIs, web origins, post-logout redirect URIs"
