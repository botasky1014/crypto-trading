#!/usr/bin/env bash
# Deletes the local k3d cluster `crypto-trading` (P9-T02) with everything in it: every database, topic and
# volume inside the cluster is lost. Asks for confirmation unless --yes is given.
#
#   deploy/k3d/delete-cluster.sh [--yes]
set -euo pipefail

CLUSTER=crypto-trading

command -v k3d >/dev/null || { echo "error: k3d is not installed" >&2; exit 1; }
if ! k3d cluster get "$CLUSTER" >/dev/null 2>&1; then
  echo "Cluster $CLUSTER does not exist."
  exit 0
fi

if [ "${1:-}" != "--yes" ]; then
  read -r -p "Delete cluster $CLUSTER and all data in it? Type 'delete' to confirm: " answer
  [ "$answer" = delete ] || { echo "Aborted."; exit 1; }
fi

k3d cluster delete "$CLUSTER"
