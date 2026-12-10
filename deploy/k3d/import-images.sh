#!/usr/bin/env bash
# Copies locally built images into the k3d cluster `crypto-trading` (P9-T02), for trying out a change before CI
# pushes it to GHCR. Build them first: ./gradlew jibDockerBuild (services, alpaca-mock) and
# docker build -t crypto-trading/web:dev web.
#
#   deploy/k3d/import-images.sh                  every crypto-trading/<module>:dev image found locally
#   deploy/k3d/import-images.sh order web        only these modules
#
# In the cluster the images are crypto-trading/<module>:dev; Pods using them need imagePullPolicy IfNotPresent.
set -euo pipefail

CLUSTER=crypto-trading

command -v k3d >/dev/null || { echo "error: k3d is not installed" >&2; exit 1; }
k3d cluster get "$CLUSTER" >/dev/null 2>&1 || { echo "error: cluster $CLUSTER does not exist" >&2; exit 1; }

images=()
if [ "$#" -gt 0 ]; then
  for module in "$@"; do
    image="crypto-trading/$module:dev"
    docker image inspect "$image" >/dev/null 2>&1 || { echo "error: no local image $image" >&2; exit 1; }
    images+=("$image")
  done
else
  while IFS= read -r image; do images+=("$image"); done < <(
    docker images --format '{{.Repository}}:{{.Tag}}' | grep -E '^crypto-trading/[a-z0-9-]+:dev$' | sort)
  [ "${#images[@]}" -gt 0 ] || { echo "error: no crypto-trading/*:dev images; run ./gradlew jibDockerBuild" >&2; exit 1; }
fi

echo "Importing into $CLUSTER: ${images[*]}"
k3d image import --cluster "$CLUSTER" "${images[@]}"
