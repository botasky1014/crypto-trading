#!/usr/bin/env bash
# Installs the middleware into namespace ct-infra of the k3d cluster (P9-T03, design.md 10.3) and waits until every
# Pod is ready and every init Job has finished. Safe to run again (helm upgrade --install).
#
#   deploy/k3d/install-infra.sh [--env local|ec2]     default local (deploy/helm/values-<env>.yaml)
#
# Steps:
#   1. operators: CloudNativePG (namespace cnpg-system) and Strimzi (watches ct-infra), official Helm charts;
#   2. Secrets: infra-secrets (the keys of .env.example, values from .env.local; GHCR keys left out) and
#      postgres-superuser (POSTGRES_PASSWORD). Values never leave the machine and never go to Git;
#   3. image crypto-trading/postgres:<deploy/postgres/VERSION> (deploy/postgres/Dockerfile): built and imported into the cluster when the
#      cluster does not have this build yet;
#   4. chart deploy/helm/infra (middleware + init Jobs), then wait.
# Needs: the cluster (deploy/k3d/create-cluster.sh), and .env.local with all keys (scripts/dev.sh fills them in).
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
ENV_FILE="$ROOT_DIR/.env.local"
ENV_EXAMPLE="$ROOT_DIR/.env.example"
CONTEXT=k3d-crypto-trading
CLUSTER=crypto-trading
NAMESPACE=ct-infra
POSTGRES_IMAGE="crypto-trading/postgres:$(tr -d '[:space:]' <"$ROOT_DIR/deploy/postgres/VERSION")"
# Operator charts (sources: https://cloudnative-pg.github.io/charts index, https://github.com/strimzi/strimzi-kafka-operator
# releases; checked 2026-12-10). Strimzi 1.3.1 supports Kafka 4.3.x (Kafka version in the chart's values).
CNPG_CHART_VERSION=0.29.2        # CloudNativePG 1.30.2
STRIMZI_CHART_VERSION=1.3.1
WAIT_TIMEOUT=900s

die() { echo "error: $*" >&2; exit 1; }

environment=local
while [ $# -gt 0 ]; do
  case "$1" in
    --env) [ $# -ge 2 ] || die "--env needs a value"; environment="$2"; shift ;;
    -h|--help) sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) die "unknown argument: $1" ;;
  esac
  shift
done
VALUES_FILE="$ROOT_DIR/deploy/helm/values-$environment.yaml"
[ -f "$VALUES_FILE" ] || die "$VALUES_FILE not found"

for tool in kubectl helm k3d docker shasum; do
  command -v "$tool" >/dev/null || die "$tool is not installed"
done
[ -f "$ENV_FILE" ] || die ".env.local not found (scripts/dev.sh up core creates it)"
kubectl config get-contexts "$CONTEXT" >/dev/null 2>&1 || die "no kubectl context $CONTEXT (deploy/k3d/create-cluster.sh)"
kc() { kubectl --context "$CONTEXT" "$@"; }

env_value() { sed -n "s/^$1=//p" "$ENV_FILE" | tail -1; }

echo "==> Operators"
helm --kube-context "$CONTEXT" upgrade --install cnpg cloudnative-pg \
  --repo https://cloudnative-pg.github.io/charts --version "$CNPG_CHART_VERSION" \
  --namespace cnpg-system --create-namespace --wait --timeout 5m >/dev/null
kc create namespace "$NAMESPACE" --dry-run=client -o yaml | kc apply -f - >/dev/null
helm --kube-context "$CONTEXT" upgrade --install strimzi oci://quay.io/strimzi-helm/strimzi-kafka-operator \
  --version "$STRIMZI_CHART_VERSION" --namespace "$NAMESPACE" --wait --timeout 5m >/dev/null
echo "CloudNativePG $CNPG_CHART_VERSION (chart), Strimzi $STRIMZI_CHART_VERSION ready"

echo "==> Secrets"
secrets_file="$(umask 077; mktemp)"
trap 'rm -f "$secrets_file"' EXIT
missing=()
while IFS= read -r key; do
  case "$key" in GHCR_*) continue ;; esac
  value="$(env_value "$key")"
  # Alpaca keys may be empty (Vault then has no Alpaca secret, as in Compose); everything else is required.
  if [ -z "$value" ]; then
    case "$key" in ALPACA_*) ;; *) missing+=("$key") ;; esac
  fi
  printf '%s=%s\n' "$key" "$value" >>"$secrets_file"
done < <(sed -n 's/^\([A-Z][A-Z0-9_]*\)=.*/\1/p' "$ENV_EXAMPLE")
[ "${#missing[@]}" -eq 0 ] || die "empty in .env.local (run scripts/dev.sh up core once to generate): ${missing[*]}"
kc -n "$NAMESPACE" create secret generic infra-secrets --from-env-file="$secrets_file" \
  --dry-run=client -o yaml | kc apply -f - >/dev/null
# The values go through a file, never through command-line arguments.
printf 'username=postgres\npassword=%s\n' "$(env_value POSTGRES_PASSWORD)" >"$secrets_file.pg"
kc -n "$NAMESPACE" create secret generic postgres-superuser --type=kubernetes.io/basic-auth \
  --from-env-file="$secrets_file.pg" --dry-run=client -o yaml | kc apply -f - >/dev/null
rm -f "$secrets_file.pg"
secrets_checksum="$(shasum -a 256 <"$secrets_file" | cut -c1-16)"
echo "infra-secrets ($(wc -l <"$secrets_file" | tr -d ' ') keys) and postgres-superuser applied"

echo "==> PostgreSQL image"
docker build -q -t "$POSTGRES_IMAGE" "$ROOT_DIR/deploy/postgres" >/dev/null
# Same build = same layers (the image IDs differ: Docker's containerd store reports the index digest).
local_layers="$(docker image inspect -f '{{range .RootFS.Layers}}{{.}} {{end}}' "$POSTGRES_IMAGE" | xargs)"
node_layers="$(docker exec "k3d-$CLUSTER-server-0" crictl inspecti -o go-template \
  --template '{{range .info.imageSpec.rootfs.diff_ids}}{{.}} {{end}}' "docker.io/$POSTGRES_IMAGE" 2>/dev/null | xargs || true)"
if [ "$local_layers" != "$node_layers" ]; then
  k3d image import --cluster "$CLUSTER" "$POSTGRES_IMAGE" >/dev/null
  echo "$POSTGRES_IMAGE imported"
else
  echo "$POSTGRES_IMAGE already in the cluster"
fi

echo "==> Chart deploy/helm/infra ($environment)"
helm --kube-context "$CONTEXT" upgrade --install infra "$ROOT_DIR/deploy/helm/infra" \
  --namespace "$NAMESPACE" --values "$VALUES_FILE" \
  --set "infra.secretsChecksum=$secrets_checksum" --set "infra.postgres.image=$POSTGRES_IMAGE" 2>&1 | grep -v 'found symbolic link' | sed -n '1,3p'

# Init Jobs of an earlier, failed upgrade are not in the release and Helm does not remove them.
current_jobs="$(helm --kube-context "$CONTEXT" -n "$NAMESPACE" get manifest infra 2>/dev/null \
  | awk '/^kind: Job$/ { job = 1 } job && /^  name: / { print $2; job = 0 }')"
for job in $(kc -n "$NAMESPACE" get jobs -l app.kubernetes.io/part-of=crypto-trading -o name); do
  grep -qx "${job#job.batch/}" <<<"$current_jobs" || kc -n "$NAMESPACE" delete "$job" --wait=false >/dev/null
done

echo "==> Waiting (up to $WAIT_TIMEOUT)"
kc -n "$NAMESPACE" wait cluster.postgresql.cnpg.io/postgres --for=condition=Ready --timeout="$WAIT_TIMEOUT"
kc -n "$NAMESPACE" wait kafka.kafka.strimzi.io/kafka --for=condition=Ready --timeout="$WAIT_TIMEOUT"
kc -n "$NAMESPACE" wait job -l app.kubernetes.io/part-of=crypto-trading --for=condition=Complete --timeout="$WAIT_TIMEOUT"
kc -n "$NAMESPACE" wait pod -l app.kubernetes.io/part-of=crypto-trading --field-selector=status.phase=Running \
  --for=condition=Ready --timeout="$WAIT_TIMEOUT"
kc -n "$NAMESPACE" wait kafkatopic -l strimzi.io/cluster=kafka --for=condition=Ready --timeout="$WAIT_TIMEOUT" >/dev/null
echo
kc -n "$NAMESPACE" get pods
