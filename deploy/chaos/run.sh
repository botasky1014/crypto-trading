#!/usr/bin/env bash
# Runs one chaos experiment of P9-T12 against the k3d cluster (Chaos Mesh from deploy/k3d/install-chaos.sh) and
# prints its timeline; then check the result with deploy/chaos/check-consistency.sh --from <START>.
#
#   deploy/chaos/run.sh leader-kill market-data|order   SIGKILL the Pod that holds the Leader role, time the takeover
#   deploy/chaos/run.sh kafka-failure                   the Kafka broker fails for 60 s
#   deploy/chaos/run.sh order-alpaca-delay              6 s delay from order to alpaca-mock for 2 minutes
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
CONTEXT=k3d-crypto-trading
die() { echo "error: $*" >&2; exit 1; }
kc() { kubectl --context "$CONTEXT" "$@"; }
psql_db() { kc -n ct-infra exec -i postgres-1 -c postgres -- psql -U postgres -d crypto -AtX -c "$1"; }
now() { date -u +%Y-%m-%dT%H:%M:%SZ; }
log() { echo "$(date -u +%H:%M:%S) $*"; }

experiment="${1:-}"
case "$experiment" in
  leader-kill)
    app="${2:-}"
    case "$app" in
      market-data) schema=market; role=market-data ;;
      order) schema=order; role=order-trade-updates ;;
      *) die "leader-kill needs market-data or order" ;;
    esac
    read -r epoch holder < <(psql_db "SELECT epoch, split_part(leader_id, ':', 1) FROM \"$schema\".leader_epoch WHERE role = '$role'" | tr '|' ' ')
    [ -n "$holder" ] || die "no leader for $role"
    replicas="$(kc -n ct-app get pods -l "app.kubernetes.io/name=$app" --field-selector=status.phase=Running -o name | wc -l | tr -d ' ')"
    [ "$replicas" -ge 2 ] || die "$app has $replicas running Pod(s); raise its minReplicas to 2 first (design.md 10.4)"
    echo "START $(now)"
    log "leader of $role: $holder (epoch $epoch), $replicas replicas; killing it"
    sed -e "s/LEADER_POD/$holder/" -e "s/leader-kill-APP/leader-kill-$app/" "$ROOT_DIR/deploy/chaos/leader-kill.yaml" | kc apply -f - >/dev/null
    killed=$SECONDS
    for _ in $(seq 1 120); do
      read -r new_epoch new_holder granted < <(psql_db "SELECT epoch, split_part(leader_id, ':', 1), to_char(granted_at AT TIME ZONE 'UTC', 'HH24:MI:SS.MS') FROM \"$schema\".leader_epoch WHERE role = '$role'" | tr '|' ' ')
      [ "$new_epoch" -gt "$epoch" ] && break
      sleep 1
    done
    [ "$new_epoch" -gt "$epoch" ] || die "no new leader within 120 s"
    log "new leader $new_holder (epoch $new_epoch) granted at $granted, about $((SECONDS - killed)) s after the kill (limit 30 s)"
    kc -n ct-app delete podchaos "leader-kill-$app" >/dev/null
    ;;
  kafka-failure)
    echo "START $(now)"
    log "Kafka broker fails for 60 s"
    kc apply -f "$ROOT_DIR/deploy/chaos/kafka-failure.yaml" >/dev/null
    sleep 65
    kc -n ct-infra wait --for=condition=Ready pod -l strimzi.io/broker-role=true --timeout=300s >/dev/null
    log "Kafka broker ready again"
    kc -n ct-infra delete podchaos kafka-failure >/dev/null
    ;;
  order-alpaca-delay)
    echo "START $(now)"
    log "6 s delay from order to alpaca-mock for 2 minutes"
    mock_ip="$(kc -n ct-app get service alpaca-mock -o jsonpath='{.spec.clusterIP}')"
    sed "s/ALPACA_MOCK_IP/$mock_ip/" "$ROOT_DIR/deploy/chaos/order-alpaca-delay.yaml" | kc apply -f - >/dev/null
    injected=""
    for _ in $(seq 1 30); do
      injected="$(kc -n ct-app get networkchaos order-alpaca-delay \
        -o jsonpath='{.status.conditions[?(@.type=="AllInjected")].status}')"
      [ "$injected" = True ] && break
      sleep 1
    done
    if [ "$injected" != True ]; then
      kc -n ct-app delete networkchaos order-alpaca-delay --wait=false >/dev/null
      die "the delay was not injected (kubectl -n ct-app describe networkchaos order-alpaca-delay; chaos-daemon's log)"
    fi
    log "delay injected"
    sleep 120
    kc -n ct-app delete networkchaos order-alpaca-delay >/dev/null
    log "delay removed"
    ;;
  *) sed -n '2,9p' "$0" | sed 's/^# \{0,1\}//'; exit 1 ;;
esac
echo "END $(now)"
