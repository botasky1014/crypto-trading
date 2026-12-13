#!/usr/bin/env bash
# Installs Chaos Mesh into the k3d cluster for the chaos experiments of P9-T12 (namespace chaos-mesh, values
# deploy/chaos/values.yaml), or removes it again. Not part of GitOps: install it before the experiments, remove it
# afterwards (user decision, 2026-12-13).
#
#   deploy/k3d/install-chaos.sh [--delete]
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
CONTEXT=k3d-crypto-trading
NAMESPACE=chaos-mesh
CHART_VERSION=2.8.9

die() { echo "error: $*" >&2; exit 1; }
for tool in kubectl helm; do
  command -v "$tool" >/dev/null || die "$tool is not installed"
done
kubectl config get-contexts "$CONTEXT" >/dev/null 2>&1 || die "no kubectl context $CONTEXT (deploy/k3d/create-cluster.sh)"

if [ "${1:-}" = "--delete" ]; then
  # Experiments first: their finalizers need the controller to recover the targets.
  kubectl --context "$CONTEXT" delete podchaos,networkchaos --all -A --ignore-not-found --wait=true >/dev/null 2>&1 || true
  helm --kube-context "$CONTEXT" uninstall chaos-mesh --namespace "$NAMESPACE" --ignore-not-found
  # The chart leaves its CRDs behind; remove them so nothing of Chaos Mesh stays in the cluster.
  kubectl --context "$CONTEXT" get crd -o name | grep 'chaos-mesh.org' | xargs -r kubectl --context "$CONTEXT" delete
  kubectl --context "$CONTEXT" delete namespace "$NAMESPACE" --ignore-not-found
  exit 0
fi
[ $# -eq 0 ] || die "unknown argument: $1"

helm --kube-context "$CONTEXT" upgrade --install chaos-mesh chaos-mesh \
  --repo https://charts.chaos-mesh.org --version "$CHART_VERSION" \
  --namespace "$NAMESPACE" --create-namespace \
  --values "$ROOT_DIR/deploy/chaos/values.yaml" --wait --timeout 5m

# chaos-daemon runs iptables in the target Pod's network namespace with its image's default, the legacy backend;
# kernels without the legacy ip_tables module (only nf_tables, e.g. Ubuntu's 7.0) then fail every NetworkChaos with
# "can't initialize iptables table `filter'" (and its recovery too, which blocks deleting the experiment). The image
# also has the nft backend: switch to it when the container starts. The chart has no setting for this, so it is a
# patch on the DaemonSet (kept by later upgrades of this release, which never set the field).
kubectl --context "$CONTEXT" -n "$NAMESPACE" patch daemonset chaos-daemon --type strategic -p '{
  "spec": {"template": {"spec": {"containers": [{"name": "chaos-daemon", "lifecycle": {"postStart": {"exec": {"command": [
    "sh", "-c",
    "update-alternatives --set iptables /usr/sbin/iptables-nft && update-alternatives --set ip6tables /usr/sbin/ip6tables-nft"
  ]}}}}]}}}}' >/dev/null
kubectl --context "$CONTEXT" -n "$NAMESPACE" rollout status daemonset/chaos-daemon --timeout=180s >/dev/null
kubectl --context "$CONTEXT" -n "$NAMESPACE" exec daemonset/chaos-daemon -- iptables --version
kubectl --context "$CONTEXT" -n "$NAMESPACE" get pods
