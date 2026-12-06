#!/usr/bin/env bash
# alpaca-probe (P2-T08): talk to alpaca-mock or the Alpaca paper account from the command line.
#
#   scripts/alpaca-probe.sh [--target=mock|paper] [command ...]
#
#   scripts/alpaca-probe.sh --target=mock                    interactive shell (help lists the commands)
#   scripts/alpaca-probe.sh --target=mock account            one command, then exit (exit code 1 on error)
#   echo yes | scripts/alpaca-probe.sh --target=mock order-limit BTC/USD buy 0.001 50000 gtc
#
# The default target is mock (localhost:8099 / 8098, `scripts/dev.sh up mock`). --target=paper uses the
# paper account; the key comes from Vault (`scripts/dev.sh up core`) through the AppRole `probe`. Only one
# environment may be connected to the paper account at a time. Orders always ask for "yes" first.
# Docs: docs/alpaca-mock/alpaca-probe.md
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
ENV_FILE="$ROOT_DIR/.env.local"
LAUNCH_INFO="$ROOT_DIR/tools/alpaca-probe/build/alpaca-probe-launch.txt"

case "${1:-}" in
  -h|--help) sed -n '2,13p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
esac

# Builds the jar when the sources changed (quick when up to date).
"$ROOT_DIR/gradlew" -p "$ROOT_DIR" -q :tools:alpaca-probe:launchInfo
JAVA="$(sed -n 1p "$LAUNCH_INFO")"
JAR="$(sed -n 2p "$LAUNCH_INFO")"

# Only the probe's Vault AppRole is taken from .env.local (for --target=paper); variables already set win.
if [ -f "$ENV_FILE" ]; then
  for key in VAULT_ROLE_ID_PROBE VAULT_SECRET_ID_PROBE; do
    if [ -z "${!key:-}" ]; then
      value="$(sed -n "s/^$key=//p" "$ENV_FILE" | tail -1)"
      [ -n "$value" ] && export "$key=$value"
    fi
  done
fi

# --enable-native-access: JLine's terminal uses the FFM API (the JDK warns otherwise).
exec "$JAVA" -Xmx256m -XX:+UseSerialGC --enable-native-access=ALL-UNNAMED -jar "$JAR" "$@"
