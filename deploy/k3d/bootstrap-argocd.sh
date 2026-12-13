#!/usr/bin/env bash
# Hands the k3d cluster over to Argo CD (P9-T05, design.md 10.3): installs Argo CD (namespace argocd), writes the
# Secrets from .env.local and applies the root Application of the GitOps repository, which deploys the operators,
# the middleware and every application (App of Apps). Safe to run again; run it again after changing .env.local.
#
#   deploy/k3d/bootstrap-argocd.sh [--env local|ec2]
#
# The GitOps repository (GITOPS_REPO below; initial content in deploy/gitops) must exist and have a revision in
# envs/<env>.yaml, which CI sets after pushing the images of a commit of main.
#
# Secrets never go to Git: they stay cluster Secrets written by this script (deploy/k3d/lib/secrets.sh). When their
# values changed, the init Jobs of ct-infra are deleted (Argo CD creates and runs them again) and the Pods that read
# them are restarted.
#
# A cluster set up with install-infra.sh / install-apps.sh is adopted: their Helm release records are removed (the
# resources stay, Argo CD takes them over). From then on those scripts refuse to run.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
ENV_FILE="$ROOT_DIR/.env.local"
CONTEXT=k3d-crypto-trading
GITOPS_REPO=botasky1014/crypto-trading-gitops
# Source: https://argoproj.github.io/argo-helm/index.yaml (checked 2026-12-10): chart 10.20.9 = Argo CD v3.6.6.
ARGOCD_CHART_VERSION=10.20.9
WAIT_TIMEOUT=1200s

die() { echo "error: $*" >&2; exit 1; }

environment=local
while [ $# -gt 0 ]; do
  case "$1" in
    --env) [ $# -ge 2 ] || die "--env needs a value"; environment="$2"; shift ;;
    -h|--help) sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) die "unknown argument: $1" ;;
  esac
  shift
done
ROOT_APP_URL="https://raw.githubusercontent.com/$GITOPS_REPO/main/bootstrap/root-$environment.yaml"

for tool in kubectl helm curl shasum; do
  command -v "$tool" >/dev/null || die "$tool is not installed"
done
[ -f "$ENV_FILE" ] || die ".env.local not found (scripts/dev.sh up core creates it)"
kubectl config get-contexts "$CONTEXT" >/dev/null 2>&1 || die "no kubectl context $CONTEXT (deploy/k3d/create-cluster.sh)"
kc() { kubectl --context "$CONTEXT" "$@"; }
# shellcheck source=deploy/k3d/lib/secrets.sh
. "$ROOT_DIR/deploy/k3d/lib/secrets.sh"

root_app="$(curl -fsSL "$ROOT_APP_URL")" || die "cannot read $ROOT_APP_URL (create the GitOps repository from deploy/gitops first)"
# The Alpaca target of the environment (P9-T14): paper needs the key, which goes to Vault through infra-secrets.
ENV_VALUES_URL="https://raw.githubusercontent.com/$GITOPS_REPO/main/envs/$environment.yaml"
alpaca_target="$(curl -fsSL "$ENV_VALUES_URL" | sed -n 's/^alpacaTarget: *"\{0,1\}\([a-z]*\)"\{0,1\} *$/\1/p' | head -1)" \
  || die "cannot read $ENV_VALUES_URL"
alpaca_target="${alpaca_target:-mock}"
if [ "$alpaca_target" = paper ]; then
  for key in ALPACA_KEY_ID ALPACA_SECRET_KEY; do
    grep -qE "^$key=.+" "$ENV_FILE" || die "envs/$environment.yaml has alpacaTarget: paper but $key is empty in .env.local"
  done
  echo "Alpaca target: paper (the real paper account). Make sure no other environment uses it (docs/operations/ec2.md section 6)."
fi
managed=false
kc -n argocd get applications.argoproj.io root >/dev/null 2>&1 && managed=true

echo "==> Argo CD $ARGOCD_CHART_VERSION (chart)"
helm --kube-context "$CONTEXT" upgrade --install argocd argo-cd \
  --repo https://argoproj.github.io/argo-helm --version "$ARGOCD_CHART_VERSION" \
  --namespace argocd --create-namespace --values "$ROOT_DIR/deploy/argocd/values.yaml" --wait --timeout 10m >/dev/null
echo "Argo CD ready"

echo "==> Secrets"
old_infra="$(secret_checksum ct-infra infra-secrets)"
old_app="$(secret_checksum ct-app app-secrets)"
old_obs="$(secret_checksum ct-obs obs-secrets)"
new_infra="$(apply_infra_secrets)"
new_app="$(apply_app_secrets)"
new_obs="$(apply_obs_secrets)"
echo "infra-secrets, postgres-superuser, app-secrets, obs-secrets applied"
if $managed; then
  if [ "$old_infra" != "$new_infra" ]; then
    echo "infra secrets changed: re-running the init Jobs, restarting the middleware"
    kc -n ct-infra delete jobs -l app.kubernetes.io/part-of=crypto-trading --wait=false >/dev/null
    kc -n ct-infra rollout restart deployment,statefulset -l app.kubernetes.io/part-of=crypto-trading >/dev/null
  fi
  if [ "$old_app" != "$new_app" ]; then
    echo "app secrets changed: restarting the applications"
    kc -n ct-app rollout restart deployment -l app.kubernetes.io/part-of=crypto-trading >/dev/null
  fi
  if [ "$old_obs" != "$new_obs" ] && [ -n "$old_obs" ]; then
    echo "observability secrets changed: restarting Grafana and the exporters"
    kc -n ct-obs rollout restart deployment grafana postgres-exporter redis-exporter >/dev/null 2>&1 || true
  fi
fi

# Releases of install-infra.sh / install-apps.sh: drop the Helm records, keep the resources for Argo CD.
releases="$(kc get secrets -A -l owner=helm -o jsonpath='{range .items[*]}{.metadata.namespace}/{.metadata.name}{"\n"}{end}' \
  | grep -vE '^argocd/' || true)"
if [ -n "$releases" ]; then
  echo "==> Handing over Helm releases to Argo CD"
  while IFS=/ read -r namespace name; do
    kc -n "$namespace" delete secret "$name" >/dev/null
  done <<<"$releases"
  echo "$(wc -l <<<"$releases" | tr -d ' ') Helm release records removed (resources kept)"
fi

echo "==> Root Application ($GITOPS_REPO, envs/$environment.yaml)"
printf '%s\n' "$root_app" | kc apply -f - >/dev/null
# The root renders its children only once it has synced; then every child has to become healthy.
kc -n argocd wait applications.argoproj.io/root --for=jsonpath='{.status.sync.status}'=Synced --timeout="$WAIT_TIMEOUT"
kc -n argocd get applications.argoproj.io -o name | grep -v '/root$' | while read -r app; do
  kc -n argocd wait "$app" --for=jsonpath='{.status.health.status}'=Healthy --timeout="$WAIT_TIMEOUT"
done
echo
kc -n argocd get applications.argoproj.io
echo
echo "Grafana: https://localhost:8443/grafana (Keycloak account with role admin, P9-T07)"
echo "Argo CD UI: https://localhost:8443/argocd (Envoy Gateway, P9-T06), user admin, password:"
echo "  kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}' | base64 -d"
