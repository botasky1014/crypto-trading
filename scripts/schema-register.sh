#!/usr/bin/env bash
# Registers the Avro schemas of libs/events-schema in Apicurio Registry (design.md 6.2): one artifact per
# topic, `<topic>-value` in group `default` (what the serializer looks up), with a BACKWARD compatibility
# rule. Services never register schemas themselves (apicurio.registry.auto-register=false).
# Safe to run again: an unchanged schema finds its existing version; a changed one becomes a new version
# and is rejected when it is not backward compatible.
#
#   scripts/schema-register.sh              register (needs `scripts/dev.sh up core mq`)
#   scripts/schema-register.sh --dry-run    only check compatibility, change nothing; exit 1 if rejected
#   options: --url <registry v3 API>        default http://localhost:8088/apis/registry/v3
#            --dir <schema directory>       default libs/events-schema/src/main/avro
#
# Dead letter topics (<topic>.DLT) use the artifact of their source topic, so they need nothing here.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
URL=http://localhost:8088/apis/registry/v3
DIR="$ROOT_DIR/libs/events-schema/src/main/avro"
DRY_RUN=false
GROUP=default

# topic|schema file (relative to --dir). Add a line when a topic gets its schema.
TOPIC_SCHEMAS=(
  "md.trades|marketdata/MarketTrade.avsc"
  "md.quotes|marketdata/MarketQuote.avsc"
  "md.orderbook|marketdata/OrderBookSnapshot.avsc"
  "md.bars.1m|marketdata/Bar.avsc"
  "md.bars.agg|marketdata/Bar.avsc"
  "ledger.events|ledger/BalanceChanged.avsc"
  "order.events|order/OrderEvent.avsc"
  "audit.events|audit/AuditEvent.avsc"
  "strategy.signals|strategy/StrategySignal.avsc"
)

die() { echo "error: $*" >&2; exit 2; }

while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) DRY_RUN=true ;;
    --url) [ $# -ge 2 ] || die "--url needs a value"; URL="${2%/}"; shift ;;
    --dir) [ $# -ge 2 ] || die "--dir needs a value"; DIR="${2%/}"; shift ;;
    -h|--help) sed -n '2,14p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) die "unknown argument: $1" ;;
  esac
  shift
done

command -v jq >/dev/null || die "jq is not installed (brew install jq)"
curl -fs "$URL/system/info" >/dev/null || die "Apicurio is not reachable at $URL (scripts/dev.sh up core mq)"

# POST JSON; prints "<status> <body>".
post() {
  local path=$1 body=$2 out status
  out="$(curl -s -w '\n%{http_code}' -X POST -H 'Content-Type: application/json' --data-binary "$body" "$URL$path")"
  status="${out##*$'\n'}"
  printf '%s %s' "$status" "${out%$'\n'*}"
}

registered=0 skipped=0 rejected=0
for entry in "${TOPIC_SCHEMAS[@]}"; do
  IFS='|' read -r topic file <<<"$entry"
  artifact="$topic-value"
  if [ ! -f "$DIR/$file" ]; then
    echo "skipped:   $artifact ($file does not exist in $DIR)"
    skipped=$((skipped + 1)); continue
  fi
  schema="$(jq -c . "$DIR/$file")" || die "$DIR/$file is not valid JSON"
  request="$(jq -n --arg id "$artifact" --arg schema "$schema" \
    '{artifactId: $id, artifactType: "AVRO",
      firstVersion: {content: {content: $schema, contentType: "application/json"}}}')"

  # Creates the artifact, finds an identical (canonical) version, or adds a version; rules apply.
  out="$(post "/groups/$GROUP/artifacts?ifExists=FIND_OR_CREATE_VERSION&canonical=true&dryRun=$DRY_RUN" "$request")"
  status="${out%% *}" body="${out#* }"
  if [ "$status" != 200 ]; then
    # Apicurio 3 answers a rule violation with 400 RuleViolationException.
    echo "rejected:  $artifact ($file): $(printf '%s' "$body" | jq -r '.detail // .title // .' 2>/dev/null || printf '%s' "$body")" >&2
    rejected=$((rejected + 1)); continue
  fi
  version="$(printf '%s' "$body" | jq -r '.version.version // "?"')"

  if $DRY_RUN; then
    echo "ok:        $artifact ($file) is compatible"
  else
    # BACKWARD rule on every artifact (409 = already there: set it again in case it was changed).
    out="$(post "/groups/$GROUP/artifacts/$artifact/rules" '{"ruleType":"COMPATIBILITY","config":"BACKWARD"}')"
    status="${out%% *}"
    if [ "$status" = 409 ]; then
      status="$(curl -s -o /dev/null -w '%{http_code}' -X PUT -H 'Content-Type: application/json' \
        --data '{"ruleType":"COMPATIBILITY","config":"BACKWARD"}' "$URL/groups/$GROUP/artifacts/$artifact/rules/COMPATIBILITY")"
    fi
    case "$status" in
      200|204) ;;
      *) echo "error:     could not set the BACKWARD rule on $artifact (HTTP $status)" >&2; rejected=$((rejected + 1)); continue ;;
    esac
    echo "ok:        $artifact ($file) version $version, rule BACKWARD"
  fi
  registered=$((registered + 1))
done

echo "schemas: ${#TOPIC_SCHEMAS[@]} topics, $registered ok, $skipped skipped, $rejected rejected$($DRY_RUN && echo ' (dry run)')"
[ "$rejected" -eq 0 ] || exit 1
