#!/usr/bin/env bash
# Creates the Kafka topics of design.md 6.2 and a dead letter topic (<topic>.DLT) for each one.
# Safe to run again: missing topics are created, the retention of existing topics is set back to
# the table below, and a topic with another partition count is reported (never changed: fewer
# partitions are impossible and more would move keys to other partitions).
#
#   scripts/kafka-topics.sh           create / update the topics (needs `scripts/dev.sh up mq`)
#   scripts/kafka-topics.sh --check   only compare, exit 1 if anything differs
#
# The Kafka CLI runs inside the kafka container (each call starts a small JVM).
set -euo pipefail

CONTAINER=crypto-trading-kafka-1
BOOTSTRAP=kafka:19092
PARTITIONS=6
DLT_RETENTION_MS=$((14 * 24 * 3600 * 1000))

HOUR_MS=$((3600 * 1000))
DAY_MS=$((24 * HOUR_MS))
# topic|retention.ms (design.md 6.2)
TOPICS=(
  "md.trades|$((1 * DAY_MS))"
  "md.quotes|$((1 * DAY_MS))"
  "md.orderbook|$((1 * HOUR_MS))"
  "md.bars.1m|$((7 * DAY_MS))"
  "md.bars.agg|$((7 * DAY_MS))"
  "order.events|$((7 * DAY_MS))"
  "ledger.events|$((7 * DAY_MS))"
  "strategy.signals|$((3 * DAY_MS))"
  "audit.events|$((30 * DAY_MS))"
)

die() { echo "error: $*" >&2; exit 1; }

check_only=false
case "${1:-}" in
  "") ;;
  --check) check_only=true ;;
  -h|--help) sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
  *) die "unknown argument: $1" ;;
esac

docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null | grep -q true \
  || die "container $CONTAINER is not running (scripts/dev.sh up mq)"

# Small heap for the CLI tools (the container's KAFKA_HEAP_OPTS is the broker's 512 MB).
kafka() {
  local tool=$1; shift
  docker exec -e KAFKA_HEAP_OPTS="-Xmx64m" -e KAFKA_OPTS="-XX:TieredStopAtLevel=1" \
    "$CONTAINER" "/opt/kafka/bin/$tool" --bootstrap-server "$BOOTSTRAP" "$@"
}

# Wanted state: "topic retention" per line, including the dead letter topics.
wanted=()
for entry in "${TOPICS[@]}"; do
  IFS='|' read -r topic retention <<<"$entry"
  wanted+=("$topic $retention" "$topic.DLT $DLT_RETENTION_MS")
done

# Current state in one call: "topic partitions retention" per line (retention empty if not set).
current="$(kafka kafka-topics.sh --describe --exclude-internal 2>/dev/null | awk '
  /^Topic: / && /PartitionCount:/ {
    t = ""; p = ""; r = ""
    for (i = 1; i <= NF; i++) {
      if ($i == "Topic:") t = $(i + 1)
      if ($i == "PartitionCount:") p = $(i + 1)
    }
    if (match($0, /retention\.ms=[0-9]+/)) r = substr($0, RSTART + 13, RLENGTH - 13)
    print t, p, r
  }')"

created=0 updated=0 ok=0 problems=0
for line in "${wanted[@]}"; do
  read -r topic retention <<<"$line"
  existing="$(printf '%s\n' "$current" | awk -v t="$topic" '$1 == t { print $2, $3 }')"
  if [ -z "$existing" ]; then
    if $check_only; then
      echo "missing:   $topic"; problems=$((problems + 1)); continue
    fi
    kafka kafka-topics.sh --create --if-not-exists --topic "$topic" --partitions "$PARTITIONS" \
      --replication-factor 1 --config "retention.ms=$retention" --config cleanup.policy=delete >/dev/null
    echo "created:   $topic (partitions $PARTITIONS, retention.ms $retention)"
    created=$((created + 1))
    continue
  fi
  read -r partitions current_retention <<<"$existing"
  if [ "$partitions" != "$PARTITIONS" ]; then
    echo "warning:   $topic has $partitions partitions, expected $PARTITIONS (not changed; delete and re-create it by hand)" >&2
    problems=$((problems + 1))
  fi
  if [ "${current_retention:-}" != "$retention" ]; then
    if $check_only; then
      echo "differs:   $topic retention.ms ${current_retention:-<default>}, expected $retention"
      problems=$((problems + 1)); continue
    fi
    kafka kafka-configs.sh --alter --entity-type topics --entity-name "$topic" \
      --add-config "retention.ms=$retention" >/dev/null
    echo "updated:   $topic retention.ms ${current_retention:-<default>} -> $retention"
    updated=$((updated + 1))
  else
    ok=$((ok + 1))
  fi
done

echo "topics: ${#wanted[@]} wanted, $created created, $updated updated, $ok unchanged, $problems problem(s)"
[ "$problems" -eq 0 ]
