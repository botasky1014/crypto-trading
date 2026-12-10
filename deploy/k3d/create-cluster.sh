#!/usr/bin/env bash
# Creates the local k3d cluster `crypto-trading` (design.md 10.3, P9-T02) from deploy/k3d/cluster.yaml.
#
#   deploy/k3d/create-cluster.sh            create the cluster (fails if it already exists)
#   deploy/k3d/delete-cluster.sh            delete it again
#
# Image pulls from GHCR use a read-only token from .env.local (GHCR_USERNAME, GHCR_READ_TOKEN): it goes into the
# node's containerd registry configuration (k3s registries.yaml), so no Pod needs an imagePullSecret. Without the
# token the cluster is still created, but private images in ghcr.io cannot be pulled.
#
# Stop Compose first (scripts/dev.sh down): this machine cannot run both (design.md 10.2).
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
CONFIG="$ROOT_DIR/deploy/k3d/cluster.yaml"
ENV_FILE="$ROOT_DIR/.env.local"
CLUSTER=crypto-trading

die() { echo "error: $*" >&2; exit 1; }

for tool in docker k3d kubectl; do
  command -v "$tool" >/dev/null || die "$tool is not installed (see docs/setup/macos.md, P9 tools)"
done
docker info >/dev/null 2>&1 || die "cannot connect to the Docker engine; start Docker Desktop"

if k3d cluster get "$CLUSTER" >/dev/null 2>&1; then
  die "cluster $CLUSTER already exists (deploy/k3d/delete-cluster.sh deletes it)"
fi
if [ -n "$(docker ps -q --filter label=com.docker.compose.project=crypto-trading)" ]; then
  die "Compose containers are running; stop them first: scripts/dev.sh down"
fi

# Reads KEY from .env.local; an empty value counts as missing.
env_value() {
  [ -f "$ENV_FILE" ] || return 0
  sed -n "s/^$1=//p" "$ENV_FILE" | tail -1
}

args=(cluster create --config "$CONFIG" --wait)

GHCR_USERNAME="$(env_value GHCR_USERNAME)"
GHCR_READ_TOKEN="$(env_value GHCR_READ_TOKEN)"
registry_config=""
cleanup() { [ -z "$registry_config" ] || rm -f "$registry_config"; }
trap cleanup EXIT
if [ -n "$GHCR_USERNAME" ] && [ -n "$GHCR_READ_TOKEN" ]; then
  # k3d copies this file into the node (/etc/rancher/k3s/registries.yaml); the local copy is removed on exit.
  registry_config="$(umask 077; mktemp "${TMPDIR:-/tmp}/k3d-registries.XXXXXX")"
  cat >"$registry_config" <<EOF
configs:
  ghcr.io:
    auth:
      username: "$GHCR_USERNAME"
      password: "$GHCR_READ_TOKEN"
EOF
  args+=(--registry-config "$registry_config")
  echo "GHCR: pulls authenticate as $GHCR_USERNAME (read-only token from .env.local)"
else
  echo "warning: GHCR_USERNAME / GHCR_READ_TOKEN are empty in .env.local; private ghcr.io images cannot be pulled" >&2
fi

k3d "${args[@]}"

echo
kubectl config current-context
kubectl get nodes -o wide
echo
echo "Cluster $CLUSTER is ready: ingress https://localhost:8443 (from P9-T06), API server https://127.0.0.1:6550."
echo "Local images: deploy/k3d/import-images.sh (after ./gradlew jibDockerBuild)."
