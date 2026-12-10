#!/usr/bin/env bash
# Key scenario 11 (P8-T07, design.md 9.2): a new service shows up in the observability stack by itself.
#
#   scripts/check-observability.sh [application] [port]     defaults: observability-probe 8090
#
# Needs `scripts/dev.sh up core obs` and the service running, e.g.
#   ./gradlew :tools:observability-probe:bootRun
# The service must be in deploy/compose/prometheus/targets/*.json (with the label `application`) and depend on
# libs:common-observability; nothing else. Checks, waiting up to TIMEOUT seconds (default 120) for each:
#   1. Prometheus: up{application="<application>"} == 1
#   2. Grafana: the Service Instances dashboard's service variable lists it (the variable's own query, evaluated by
#      Grafana through its Prometheus data source; Basic auth as grafana-admin, GRAFANA_ADMIN_PASSWORD in .env.local)
#   3. Tempo: a trace with spans of service.name = <application>
#   4. Loki: log lines with service_name = <application>
# For 3 and 4 the script calls GET /ping?delayMs=1200 on the service (observability-probe has it): a trace slower
# than one second is always kept by the Collector's tail sampling. Another service needs an endpoint like it, or
# traffic of its own. PROMETHEUS_URL, GRAFANA_URL, TEMPO_URL, LOKI_URL override the Compose addresses.
# Exit code 0 when all checks pass.
set -euo pipefail

APP="${1:-observability-probe}"
PORT="${2:-8090}"
TIMEOUT="${TIMEOUT:-120}"
ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
ENV_FILE="$ROOT_DIR/.env.local"
DASHBOARD="$ROOT_DIR/deploy/grafana/dashboards/service-instances.json"
# Compose addresses; override for another environment (k3d through port-forwards, P9-T07).
PROMETHEUS="${PROMETHEUS_URL:-http://localhost:9090}"
GRAFANA="${GRAFANA_URL:-http://localhost:3000}"
TEMPO="${TEMPO_URL:-http://localhost:3200}"
LOKI="${LOKI_URL:-http://localhost:3100}"

command -v jq >/dev/null || { echo "error: jq is not installed (brew install jq)" >&2; exit 1; }

env_value() { sed -n "s/^$1=//p" "$ENV_FILE" | tail -1; }

failed=0
pass() { printf '  PASS  %s\n' "$1"; }
fail() { printf '  FAIL  %s\n' "$1"; failed=1; }

# Retries "$@" (a command that succeeds once the condition holds) until TIMEOUT.
wait_for() {
  local deadline=$((SECONDS + TIMEOUT))
  until "$@"; do
    [ "$SECONDS" -lt "$deadline" ] || return 1
    sleep 3
  done
}

echo "Scenario 11: $APP (port $PORT)"

if ! curl -fsS -m 3 "http://localhost:$PORT/actuator/health/readiness" | grep -q '"UP"'; then
  echo "error: $APP is not ready on port $PORT (start it, e.g. ./gradlew :tools:$APP:bootRun)" >&2
  exit 1
fi
START_NS="$(($(date +%s) - 60))000000000"

# Traffic for Tempo and Loki: two slow requests (always kept by tail sampling) and a few fast ones.
for delay in 1200 1200 0 0 0; do
  curl -fsS -m 10 -o /dev/null "http://localhost:$PORT/ping?delayMs=$delay" \
    || { echo "error: GET /ping failed on $APP" >&2; exit 1; }
done

# 1. Prometheus target and `up`.
prometheus_up() {
  curl -fsS -G "$PROMETHEUS/api/v1/query" --data-urlencode "query=up{application=\"$APP\"} == 1" \
    | jq -e '.data.result | length > 0' >/dev/null
}
if wait_for prometheus_up; then pass "Prometheus: up{application=\"$APP\"} == 1"
else fail "Prometheus: no up{application=\"$APP\"} == 1 (target in deploy/compose/prometheus/targets/*.json?)"; fi

# 2. The dashboard variable, evaluated by Grafana. The variable is label_values(<selector>, application).
VARIABLE_QUERY="$(jq -r '.templating.list[] | select(.name == "application") | .definition' "$DASHBOARD")"
SELECTOR="$(sed -E 's/^label_values\((.*), *application\)$/\1/' <<<"$VARIABLE_QUERY")"
GRAFANA_PASSWORD="$(env_value GRAFANA_ADMIN_PASSWORD)"
grafana_variable() {
  curl -fsS -G -u "grafana-admin:$GRAFANA_PASSWORD" \
    "$GRAFANA/api/datasources/proxy/uid/prometheus/api/v1/label/application/values" \
    --data-urlencode "match[]=$SELECTOR" --data-urlencode "start=$(($(date +%s) - 600))" \
    | jq -e --arg app "$APP" '.data | index($app) != null' >/dev/null
}
if [ -z "$GRAFANA_PASSWORD" ]; then
  fail "Grafana: GRAFANA_ADMIN_PASSWORD is not set in .env.local"
elif wait_for grafana_variable; then
  pass "Grafana: Service Instances variable ($VARIABLE_QUERY) lists $APP"
else
  fail "Grafana: Service Instances variable does not list $APP"
fi

# 3. Tempo (TraceQL search; the Collector decides after 10 s, Tempo then needs a few seconds).
tempo_trace() {
  curl -fsS -G "$TEMPO/api/search" --data-urlencode "q={resource.service.name=\"$APP\"}" \
    --data-urlencode "start=$(($(date +%s) - 900))" --data-urlencode "end=$(($(date +%s) + 60))" \
    | jq -e '.traces | length > 0' >/dev/null
}
if wait_for tempo_trace; then pass "Tempo: traces of service.name=\"$APP\""
else fail "Tempo: no trace of service.name=\"$APP\" (OTLP endpoint, Collector running?)"; fi

# 4. Loki (logs/<application>.json, written in the `dev` profile, shipped by Alloy).
loki_logs() {
  curl -fsS -G "$LOKI/loki/api/v1/query_range" --data-urlencode "query={service_name=\"$APP\"}" \
    --data-urlencode "start=$START_NS" --data-urlencode "limit=5" \
    | jq -e '[.data.result[].values[]] | length > 0' >/dev/null
}
if wait_for loki_logs; then pass "Loki: log lines with service_name=\"$APP\""
else fail "Loki: no logs of service_name=\"$APP\" (started with bootRun, i.e. profile dev? Alloy running?)"; fi

if [ "$failed" -eq 0 ]; then echo "Scenario 11 passed"; else echo "Scenario 11 FAILED"; fi
exit "$failed"
