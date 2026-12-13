#!/usr/bin/env bash
# Rolling upgrade of every service under load (P9-T12, design.md 10.5): each application's Pods are replaced one after
# the other like a new release (a changed Pod annotation, chart value podAnnotations; the image stays), in the order
# below, waiting for each (order's canary Rollout includes its 5-minute analysis). Run it while the load test and
# ./gradlew :perf:pushProbe are running; then deploy/chaos/check-consistency.sh --from <START>.
# For the Helm releases of deploy/k3d/install-apps.sh (no Argo CD: its self heal would undo the annotation).
#
#   deploy/chaos/rolling-upgrade.sh [app...]   default: the 8 services
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
CONTEXT=k3d-crypto-trading
NAMESPACE=ct-app
apps=("$@")
[ "${#apps[@]}" -gt 0 ] || apps=(gateway account market-data order risk ledger strategy audit-service)
kc() { kubectl --context "$CONTEXT" "$@"; }
log() { echo "$(date -u +%H:%M:%S) $*"; }

stamp="$(date -u +%Y%m%dT%H%M%SZ)"
echo "START $(date -u +%Y-%m-%dT%H:%M:%SZ)"
for app in "${apps[@]}"; do
  log "$app: rolling"
  helm dependency build "$ROOT_DIR/deploy/helm/apps/$app" >/dev/null
  helm --kube-context "$CONTEXT" -n "$NAMESPACE" upgrade "$app" "$ROOT_DIR/deploy/helm/apps/$app" --reuse-values \
    --set-string "podAnnotations.crypto-trading/rolled-at=$stamp" >/dev/null
  if kc -n "$NAMESPACE" get "rollouts.argoproj.io/$app" >/dev/null 2>&1; then
    deadline=$((SECONDS + 900))
    while :; do
      read -r generation observed phase < <(kc -n "$NAMESPACE" get "rollouts.argoproj.io/$app" \
        -o jsonpath='{.metadata.generation} {.status.observedGeneration} {.status.phase}{"\n"}')
      [ "$generation" = "$observed" ] || phase=Pending
      [ "$phase" = Healthy ] && break
      if [ "$phase" = Degraded ] || [ "$SECONDS" -ge "$deadline" ]; then
        log "$app: $phase"; exit 1
      fi
      sleep 5
    done
  else
    kc -n "$NAMESPACE" rollout status "deployment/$app" --timeout=600s >/dev/null
  fi
  log "$app: done"
done
echo "END $(date -u +%Y-%m-%dT%H:%M:%SZ)"
