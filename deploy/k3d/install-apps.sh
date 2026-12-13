#!/usr/bin/env bash
# Installs the applications into namespace ct-app of the k3d cluster (P9-T04, design.md 10.3) with their charts
# (deploy/helm/apps/<name>, library chart deploy/helm/library) and waits until they are ready. Safe to run again.
# The middleware must be there first (deploy/k3d/install-infra.sh). From P9-T05 Argo CD does this instead.
#
#   deploy/k3d/install-apps.sh [--env local|ec2] [--tag <tag>] [--k8s-native] [app...]
#
#   app...      default: the 8 services, alpaca-mock and web (observability-probe only when named)
#   --env       deploy/helm/values-<env>.yaml, default local
#   --tag       images ghcr.io/<owner>/crypto-trading/<app>:<tag> pushed by CI (a commit SHA of main);
#               without it the local images crypto-trading/<app>:dev are used: ./gradlew jibDockerBuild and
#               docker build -t crypto-trading/web:dev web first. A local image is imported as
#               crypto-trading/<app>:dev-<hash of layers and config>, so a rebuilt image rolls the Deployment and an
#               unchanged one does not.
#   --k8s-native  the k8s-native experiment (P9-T08, docs/experiments/k8s-native.md): installs the ConfigMaps (chart
#               deploy/helm/k8s-native) and runs the 8 services with Spring profile k8s-native (no Nacos, lb:// through
#               Kubernetes Services, market-data's Leader through a Lease). Without it the services run on Nacos again
#               and the ConfigMaps are removed.
#
# Secret app-secrets: the keys the charts list under secretEnv, values from .env.local (never in Git).
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
ENV_FILE="$ROOT_DIR/.env.local"
APPS_DIR="$ROOT_DIR/deploy/helm/apps"
CONTEXT=k3d-crypto-trading
CLUSTER=crypto-trading
NAMESPACE=ct-app
DEFAULT_APPS=(alpaca-mock gateway account market-data order risk ledger strategy audit-service web)
WAIT_TIMEOUT=600s

die() { echo "error: $*" >&2; exit 1; }

environment=local
tag=""
k8s_native=false
apps=()
while [ $# -gt 0 ]; do
  case "$1" in
    --env) [ $# -ge 2 ] || die "--env needs a value"; environment="$2"; shift ;;
    --tag) [ $# -ge 2 ] || die "--tag needs a value"; tag="$2"; shift ;;
    --k8s-native) k8s_native=true ;;
    -h|--help) sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    -*) die "unknown argument: $1" ;;
    *) apps+=("$1") ;;
  esac
  shift
done
[ "${#apps[@]}" -gt 0 ] || apps=("${DEFAULT_APPS[@]}")
VALUES_FILE="$ROOT_DIR/deploy/helm/values-$environment.yaml"
[ -f "$VALUES_FILE" ] || die "$VALUES_FILE not found"
for app in "${apps[@]}"; do
  [ -f "$APPS_DIR/$app/Chart.yaml" ] || die "no chart $APPS_DIR/$app"
done

for tool in kubectl helm k3d docker shasum; do
  command -v "$tool" >/dev/null || die "$tool is not installed"
done
[ -f "$ENV_FILE" ] || die ".env.local not found (scripts/dev.sh up core creates it)"
kubectl config get-contexts "$CONTEXT" >/dev/null 2>&1 || die "no kubectl context $CONTEXT (deploy/k3d/create-cluster.sh)"
kc() { kubectl --context "$CONTEXT" "$@"; }
kc get namespace ct-infra >/dev/null 2>&1 || die "namespace ct-infra is missing (deploy/k3d/install-infra.sh)"
# shellcheck source=deploy/k3d/lib/secrets.sh
. "$ROOT_DIR/deploy/k3d/lib/secrets.sh"
refuse_under_argocd

echo "==> Secret app-secrets"
secrets_checksum="$(apply_app_secrets)"
echo "app-secrets applied"

image_args=()
if [ -n "$tag" ]; then
  image_args=(--set "image.tag=$tag")
else
  echo "==> Local images"
  image_args=(--set image.registry=crypto-trading)
  for app in "${apps[@]}"; do
    docker image inspect "crypto-trading/$app:dev" >/dev/null 2>&1 \
      || die "no local image crypto-trading/$app:dev (./gradlew jibDockerBuild; docker build -t crypto-trading/web:dev web)"
    # Docker reports the index digest and the node the config digest, so hash what both agree on: the layers and the
    # container config. The config matters on its own: a changed JVM flag (Jib jvmFlags) changes only the entrypoint,
    # and with the layers alone the node kept running the old image under the same tag (P9-T09).
    image_id="$(docker image inspect -f '{{range .RootFS.Layers}}{{.}} {{end}}{{json .Config}}' "crypto-trading/$app:dev")"
    local_tag="dev-$(printf '%s' "$image_id" | shasum -a 256 | cut -c1-12)"
    if ! docker exec "k3d-$CLUSTER-server-0" crictl inspecti "docker.io/crypto-trading/$app:$local_tag" >/dev/null 2>&1; then
      docker tag "crypto-trading/$app:dev" "crypto-trading/$app:$local_tag"
      k3d image import --cluster "$CLUSTER" "crypto-trading/$app:$local_tag" >/dev/null
      docker rmi "crypto-trading/$app:$local_tag" >/dev/null
      echo "crypto-trading/$app:$local_tag imported"
    fi
    image_args+=(--set "services.$app.image.tag=$local_tag")
  done
fi

if [ "$k8s_native" = true ]; then
  echo "==> ConfigMaps of the k8s-native experiment"
  helm --kube-context "$CONTEXT" upgrade --install k8s-native "$ROOT_DIR/deploy/helm/k8s-native" \
    --namespace "$NAMESPACE" >/dev/null
  echo "k8s-native: revision $(helm --kube-context "$CONTEXT" -n "$NAMESPACE" history k8s-native --max 1 -o json | sed 's/.*"revision":\([0-9]*\).*/\1/')"
fi

# Namespace-wide parts before the applications (P9-T11): default-deny NetworkPolicy and the internal CA of mTLS, as
# the environment file switches them; the applications' Certificates need the CA's Issuer.
echo "==> Namespace ct-app (network policies, internal CA)"
helm --kube-context "$CONTEXT" upgrade --install app-namespace "$ROOT_DIR/deploy/helm/app-namespace" \
  --namespace "$NAMESPACE" --create-namespace --values "$VALUES_FILE" >/dev/null
if kc -n "$NAMESPACE" get issuers.cert-manager.io internal-ca >/dev/null 2>&1; then
  kc -n "$NAMESPACE" wait --for=condition=Ready issuers.cert-manager.io/internal-ca --timeout=120s >/dev/null
  echo "internal CA ready"
fi

echo "==> Charts ($environment$([ "$k8s_native" = true ] && echo ", k8s-native"))"
for app in "${apps[@]}"; do
  helm dependency build "$APPS_DIR/$app" >/dev/null
  helm --kube-context "$CONTEXT" upgrade --install "$app" "$APPS_DIR/$app" --namespace "$NAMESPACE" \
    --values "$VALUES_FILE" --set "secretsChecksum=$secrets_checksum" --set "k8sNative.enabled=$k8s_native" \
    "${image_args[@]}" >/dev/null
  echo "$app: revision $(helm --kube-context "$CONTEXT" -n "$NAMESPACE" history "$app" --max 1 -o json | sed 's/.*"revision":\([0-9]*\).*/\1/')"
done

echo "==> Waiting (up to $WAIT_TIMEOUT each)"
for app in "${apps[@]}"; do
  if kc -n "$NAMESPACE" get "rollouts.argoproj.io/$app" >/dev/null 2>&1; then
    # Canary Rollout (P9-T10): Healthy once fully promoted (a new version waits for its analysis, about 5 minutes);
    # Degraded when the analysis failed and the Rollout went back to the stable version.
    echo "Waiting for rollout \"$app\" (canary and analysis)..."
    deadline=$((SECONDS + ${WAIT_TIMEOUT%s}))
    while :; do
      # The phase of the previous version until the controller has seen the new spec.
      read -r generation observed phase < <(kc -n "$NAMESPACE" get "rollouts.argoproj.io/$app" \
        -o jsonpath='{.metadata.generation} {.status.observedGeneration} {.status.phase}{"\n"}')
      [ "$generation" = "$observed" ] || phase=Pending
      [ "$phase" = Healthy ] && { echo "rollout \"$app\" promoted"; break; }
      if [ "$phase" = Degraded ] || [ "$SECONDS" -ge "$deadline" ]; then
        echo "rollout $app: $phase $(kc -n "$NAMESPACE" get "rollouts.argoproj.io/$app" -o jsonpath='{.status.message}')" >&2
        exit 1
      fi
      sleep 5
    done
  else
    kc -n "$NAMESPACE" rollout status "deployment/$app" --timeout="$WAIT_TIMEOUT"
  fi
done
if [ "$k8s_native" = false ] && helm --kube-context "$CONTEXT" -n "$NAMESPACE" status k8s-native >/dev/null 2>&1; then
  echo "==> Removing the ConfigMaps of the k8s-native experiment"
  helm --kube-context "$CONTEXT" -n "$NAMESPACE" uninstall k8s-native >/dev/null
fi
echo
kc -n "$NAMESPACE" get pods
