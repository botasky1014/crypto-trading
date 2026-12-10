#!/usr/bin/env bash
# The whole backend for the E2E tests (P8-T11): the 8 services as jar processes on this machine.
#
#   scripts/e2e-stack.sh up       build the boot jars, start every service that is not running yet, wait until ready
#   scripts/e2e-stack.sh status   which services answer on their port
#   scripts/e2e-stack.sh down     stop the services this script started
#
# Needs the middleware and alpaca-mock first: scripts/dev.sh up core mq mock, scripts/kafka-topics.sh and
# scripts/schema-register.sh. Each service runs as `bootRun` would: secrets from .env.local (variables already
# set win), profile dev, ECS JSON log in logs/<service>.json, -Xmx256m and SerialGC; its console goes to
# logs/<service>.log. A service already listening on its port (bootRun, IntelliJ) is left alone. Used by the
# daily E2E workflow (.github/workflows/e2e.yml); then run `pnpm -C web e2e`.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
ENV_FILE="$ROOT_DIR/.env.local"
LOG_DIR="$ROOT_DIR/logs"
# Each service runs from a copy of its boot jar: a later build rewrites build/libs, and a JVM whose jar changes
# underneath fails to load the classes it has not loaded yet (NoClassDefFoundError, requests that never answer).
RUN_DIR="$ROOT_DIR/build/e2e-stack"
READY_TIMEOUT="${E2E_READY_TIMEOUT:-240}"

# Start order (README step 6): ledger before account (opening an account calls it), market-data before risk and
# strategy (trading rules and prices in Redis), risk and ledger before order, gateway last. name:http-port
SERVICES=(
  ledger:8085
  account:8081
  market-data:8082
  risk:8084
  order:8083
  audit-service:8087
  strategy:8086
  gateway:8080
)

usage() { sed -n '2,12p' "$0" | sed 's/^# \{0,1\}//'; }

die() { echo "error: $*" >&2; exit 1; }

listening() { lsof -nP -tiTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1; }

ready() { curl -fsS "http://localhost:$1/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; }

java_cmd() {
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    echo "$JAVA_HOME/bin/java"
  else
    command -v java || die "no java on the PATH and JAVA_HOME is not set (JDK 25 or later)"
  fi
}

# .env.local as environment variables for the services, like bootRun (variables already set win).
load_env() {
  [ -f "$ENV_FILE" ] || die ".env.local is missing: run scripts/dev.sh up core first"
  local line key
  while IFS= read -r line || [ -n "$line" ]; do
    [[ "$line" =~ ^([A-Za-z_][A-Za-z0-9_]*)=(.*)$ ]] || continue
    key="${BASH_REMATCH[1]}"
    if [ -z "${!key:-}" ]; then
      export "$key=${BASH_REMATCH[2]}"
    fi
  done < "$ENV_FILE"
  export SPRING_PROFILES_INCLUDE="${SPRING_PROFILES_INCLUDE:-dev}"
  export CRYPTO_TRADING_LOG_DIR="$LOG_DIR"
}

boot_jar() {
  local jar
  jar="$(find "$ROOT_DIR/services/$1/build/libs" -maxdepth 1 -name "$1-*.jar" \
    ! -name '*-plain.jar' ! -name '*-stubs.jar' 2>/dev/null | head -1)"
  [ -n "$jar" ] || die "no boot jar for $1 (./gradlew :services:$1:bootJar)"
  echo "$jar"
}

up() {
  local tasks=() entry name port java jar pid waited
  for entry in "${SERVICES[@]}"; do
    tasks+=(":services:${entry%%:*}:bootJar")
  done
  echo "Building the boot jars ..."
  "$ROOT_DIR/gradlew" -p "$ROOT_DIR" -q "${tasks[@]}"

  java="$(java_cmd)"
  load_env
  mkdir -p "$LOG_DIR" "$RUN_DIR"
  for entry in "${SERVICES[@]}"; do
    name="${entry%%:*}"
    port="${entry##*:}"
    if listening "$port"; then
      echo "$name: already running on $port"
    else
      jar="$RUN_DIR/$name.jar"
      cp "$(boot_jar "$name")" "$jar"
      nohup "$java" -Xmx256m -XX:+UseSerialGC -jar "$jar" > "$LOG_DIR/$name.log" 2>&1 &
      pid=$!
      echo "$pid" > "$LOG_DIR/$name.pid"
      echo "$name: started (pid $pid), waiting for port $port ..."
    fi
    waited=0
    until ready "$port"; do
      if [ -f "$LOG_DIR/$name.pid" ] && ! kill -0 "$(cat "$LOG_DIR/$name.pid")" 2>/dev/null; then
        tail -40 "$LOG_DIR/$name.log" >&2 || true
        die "$name exited during startup (logs/$name.log)"
      fi
      if [ "$waited" -ge "$READY_TIMEOUT" ]; then
        tail -40 "$LOG_DIR/$name.log" >&2 || true
        die "$name not ready after ${READY_TIMEOUT}s (logs/$name.log)"
      fi
      sleep 2
      waited=$((waited + 2))
    done
    echo "$name: ready"
  done
}

status() {
  local entry name port
  for entry in "${SERVICES[@]}"; do
    name="${entry%%:*}"
    port="${entry##*:}"
    if ready "$port"; then
      echo "$name ($port): UP"
    elif listening "$port"; then
      echo "$name ($port): listening, not ready"
    else
      echo "$name ($port): not running"
    fi
  done
}

down() {
  local entry name file pid
  for entry in "${SERVICES[@]}"; do
    name="${entry%%:*}"
    file="$LOG_DIR/$name.pid"
    [ -f "$file" ] || continue
    pid="$(cat "$file")"
    if kill "$pid" 2>/dev/null; then
      echo "$name: stopped (pid $pid)"
    fi
    rm -f "$file"
  done
}

case "${1:-}" in
  up) up ;;
  status) status ;;
  down) down ;;
  -h|--help|"") usage ;;
  *) usage; exit 2 ;;
esac
