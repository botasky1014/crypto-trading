#!/usr/bin/env bash
# Archives and removes expired monthly partitions of audit.audit_log (design.md 5.9.4, retention 1 year).
# Manual only: nothing runs it automatically, and it asks for confirmation (no option skips the question).
#
#   scripts/audit-archive.sh [--keep-months=12] [--out=backups/audit] [--dry-run]
#                            [--container=crypto-trading-postgres-1] [--db-user=postgres] [--db-name=crypto]
#
# A partition expires when its whole month lies before the last --keep-months full months (default 12: in
# December 2026 the partitions up to 2025_11 expire). For each expired partition, oldest first:
#   1. pg_dump of the partition (custom format) to <out>/<partition>.dump, checked with pg_restore --list;
#   2. in one transaction as the database superuser (the append-only triggers are skipped with
#      session_replication_role = replica):
#      - audit_chain_anchor gets the last archived record of each chain (seq and hash), where the chain check
#        starts from now on;
#      - the rows of audit_chain_seq and consumed_event (consumer audit-log) of the archived records are deleted
#        (audit.events keeps messages for 30 days, so they cannot be redelivered after a year);
#      - the partition is detached and dropped.
# Before anything is changed the latest chain check must have passed for every chain
# (POST /api/admin/audit-chain/check or the daily job), so a broken chain is never archived away.
# Keep the dump files outside the machine; backups/ is ignored by git.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
KEEP_MONTHS=12
OUT_DIR="$ROOT_DIR/backups/audit"
DRY_RUN=false
CONTAINER=crypto-trading-postgres-1
DB_USER=postgres
DB_NAME=crypto

die() { echo "error: $*" >&2; exit 1; }

for arg in "$@"; do
  case "$arg" in
    --keep-months=*) KEEP_MONTHS="${arg#*=}" ;;
    --out=*) OUT_DIR="${arg#*=}" ;;
    --dry-run) DRY_RUN=true ;;
    --container=*) CONTAINER="${arg#*=}" ;;
    --db-user=*) DB_USER="${arg#*=}" ;;
    --db-name=*) DB_NAME="${arg#*=}" ;;
    -h | --help) sed -n '2,22p' "$0"; exit 0 ;;
    *) die "unknown argument '$arg' (see --help)" ;;
  esac
done
[[ "$KEEP_MONTHS" =~ ^[0-9]+$ ]] || die "--keep-months must be a number"

psql_exec() {
  docker exec -i "$CONTAINER" psql -v ON_ERROR_STOP=1 -X -q -A -t -U "$DB_USER" -d "$DB_NAME" "$@"
}

docker inspect "$CONTAINER" >/dev/null 2>&1 || die "container $CONTAINER is not running (scripts/dev.sh up core)"

# Expired partitions, oldest first (names audit_log_YYYY_MM, created by ensure_audit_log_partition).
# (A read loop instead of mapfile: macOS ships bash 3.2.)
PARTITIONS=()
while IFS= read -r line; do
  [ -n "$line" ] && PARTITIONS+=("$line")
done < <(psql_exec -v keep="$KEEP_MONTHS" <<'SQL'
SELECT c.relname
FROM pg_inherits i
JOIN pg_class c ON c.oid = i.inhrelid
WHERE i.inhparent = 'audit.audit_log'::regclass
  AND c.relname ~ '^audit_log_[0-9]{4}_[0-9]{2}$'
  AND to_date(substr(c.relname, 11), 'YYYY_MM') + INTERVAL '1 month'
      <= date_trunc('month', now() AT TIME ZONE 'UTC') - make_interval(months => :keep)
ORDER BY c.relname;
SQL
)

if [ ${#PARTITIONS[@]} -eq 0 ]; then
  echo "No partition of audit.audit_log is older than $KEEP_MONTHS full months."
  exit 0
fi

echo "Expired partitions (keeping the last $KEEP_MONTHS full months):"
for p in "${PARTITIONS[@]}"; do
  # </dev/null: docker exec -i would read the rest of stdin, where the confirmation comes from.
  echo "  $p: $(psql_exec -c "SELECT count(*) FROM audit.$p" </dev/null) records"
done
$DRY_RUN && exit 0

# The latest check of every chain must have passed.
BROKEN="$(psql_exec <<'SQL'
SELECT string_agg(h.partition::text, ',' ORDER BY h.partition)
FROM audit.audit_chain_head h
LEFT JOIN LATERAL (
  SELECT ok FROM audit.audit_chain_check c WHERE c.partition = h.partition ORDER BY c.id DESC LIMIT 1
) last ON true
WHERE last.ok IS NOT TRUE;
SQL
)"
[ -z "$BROKEN" ] || die "chains $BROKEN have no passed check yet; run POST /api/admin/audit-chain/check first"

echo "Dumps go to $OUT_DIR; the partitions are then DROPPED from the database."
read -r -p "Type 'archive' to continue: " answer
[ "$answer" = "archive" ] || die "aborted"

mkdir -p "$OUT_DIR"
for p in "${PARTITIONS[@]}"; do
  dump="$OUT_DIR/$p.dump"
  docker exec "$CONTAINER" pg_dump -U "$DB_USER" -d "$DB_NAME" -Fc -t "audit.$p" >"$dump"
  # Read the whole list first: with pipefail, `pg_restore | grep -q` fails when grep stops reading early (SIGPIPE).
  contents="$(docker exec -i "$CONTAINER" pg_restore --list <"$dump")" \
    || die "dump $dump cannot be read; nothing was removed"
  grep -q "TABLE DATA audit $p" <<<"$contents" \
    || die "dump $dump does not contain the data of $p; nothing was removed"

  psql_exec <<SQL
BEGIN;
SET LOCAL session_replication_role = replica;
INSERT INTO audit.audit_chain_anchor (partition, seq, hash)
SELECT DISTINCT ON (partition) partition, seq, hash FROM audit.$p ORDER BY partition, seq DESC
ON CONFLICT (partition) DO UPDATE SET seq = EXCLUDED.seq, hash = EXCLUDED.hash
WHERE EXCLUDED.seq > audit.audit_chain_anchor.seq;
DELETE FROM audit.audit_chain_seq s USING audit.$p l WHERE s.partition = l.partition AND s.seq = l.seq;
DELETE FROM audit.consumed_event c USING audit.$p l WHERE c.consumer = 'audit-log' AND c.event_id = l.event_id;
ALTER TABLE audit.audit_log DETACH PARTITION audit.$p;
DROP TABLE audit.$p;
COMMIT;
SQL
  echo "Archived $p to $dump and removed it"
done
echo "Done. Run POST /api/admin/audit-chain/check: the chains now start at audit_chain_anchor."
