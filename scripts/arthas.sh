#!/usr/bin/env bash
# Arthas (P8-T10): attach to a service running on this machine (bootRun or IntelliJ).
#
#   scripts/arthas.sh <service|pid>                       interactive console (needs a terminal)
#   scripts/arthas.sh order -c 'thread -n 3'              commands, then exit (separate them with ;)
#   scripts/arthas.sh order -c 'dashboard -n 1;stop'      `stop` detaches Arthas and undoes watch/trace
#
# <service> is the name in docs/plan.md section 4 (gateway, account, market-data, order, risk, ledger,
# strategy, audit-service, observability-probe); the process is the one listening on that HTTP port.
# The first run downloads arthas-packaging-$ARTHAS_VERSION-bin.zip (about 17 MB) from Maven Central, checks
# the SHA-1 published next to it, and unpacks it to ~/.arthas/lib/$ARTHAS_VERSION/arthas (outside the repo).
# Arthas runs on the target's own java. Arthas stays in the target until `stop`; its telnet / HTTP ports are
# 3658 / 8563, so stop it before attaching to another service. Docs: docs/operations/diagnostics.md
set -euo pipefail

# Source: https://repo1.maven.org/maven2/com/taobao/arthas/arthas-packaging/maven-metadata.xml
# (checked 2026-12-10; release 4.3.6).
ARTHAS_VERSION="4.3.6"
ARTHAS_HOME="$HOME/.arthas/lib/$ARTHAS_VERSION/arthas"
BASE_URL="https://repo1.maven.org/maven2/com/taobao/arthas/arthas-packaging/$ARTHAS_VERSION"
ZIP="arthas-packaging-$ARTHAS_VERSION-bin.zip"

usage() { sed -n '2,13p' "$0" | sed 's/^# \{0,1\}//'; }

case "${1:-}" in
  ""|-h|--help) usage; exit 0 ;;
esac
TARGET="$1"
shift

port_of() {
  case "$1" in
    gateway) echo 8080 ;;
    account) echo 8081 ;;
    market-data) echo 8082 ;;
    order) echo 8083 ;;
    risk) echo 8084 ;;
    ledger) echo 8085 ;;
    strategy) echo 8086 ;;
    audit-service) echo 8087 ;;
    observability-probe) echo 8090 ;;
    *) return 1 ;;
  esac
}

if [[ "$TARGET" =~ ^[0-9]+$ ]]; then
  PID="$TARGET"
else
  if ! PORT="$(port_of "$TARGET")"; then
    echo "Unknown service: $TARGET (or pass a pid)" >&2
    exit 2
  fi
  PID="$(lsof -nP -tiTCP:"$PORT" -sTCP:LISTEN | head -1 || true)"
  if [ -z "$PID" ]; then
    echo "Nothing listens on port $PORT: start $TARGET first" >&2
    exit 1
  fi
fi

JAVA="$(ps -o command= -p "$PID" | awk '{print $1}')"
if [ -z "$JAVA" ] || [ ! -x "$JAVA" ]; then
  echo "Process $PID is not a java process started with an absolute path" >&2
  exit 1
fi

if [ ! -f "$ARTHAS_HOME/arthas-boot.jar" ]; then
  echo "Downloading $ZIP from Maven Central ..." >&2
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  curl -fsSL -o "$tmp/$ZIP" "$BASE_URL/$ZIP"
  expected="$(curl -fsSL "$BASE_URL/$ZIP.sha1" | awk '{print $1}')"
  actual="$(shasum -a 1 "$tmp/$ZIP" | awk '{print $1}')"
  if [ "$expected" != "$actual" ]; then
    echo "SHA-1 mismatch for $ZIP: expected $expected, got $actual" >&2
    exit 1
  fi
  mkdir -p "$ARTHAS_HOME"
  unzip -q -o "$tmp/$ZIP" -d "$ARTHAS_HOME"
fi

exec "$JAVA" -jar "$ARTHAS_HOME/arthas-boot.jar" --arthas-home "$ARTHAS_HOME" "$PID" "$@"
