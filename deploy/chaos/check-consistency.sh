#!/usr/bin/env bash
# Consistency after a chaos experiment or a rolling upgrade (P9-T12, design.md 10.5, key scenarios 3 and 10) for the
# orders and K-lines since a point in time, against the k3d cluster:
#
#   1. orders: none left in a non-final state (waits up to --wait seconds for them to finish);
#   2. alpaca-mock: every order the system sent exists there once (by client_order_id) with the same filled quantity,
#      and every order it has as filled is filled here (FILLED / CANCELED / REJECTED compared with its status);
#   3. ledger: entries sum to 0 per asset; balances equal their entries; each order's filled quantity equals what the
#      ledger settled for it; no freeze still active for a finished order; no Outbox message pending for over a minute;
#   4. K-lines: every 1-minute bar alpaca-mock produced in the window (BTC/USD, ETH/USD, ...) is in market.bar_1m.
#
# It also prints, without judging it, the reconciliation difference per asset as ledger computes it (design.md 5.4.4:
# alpaca-mock's cash and positions minus every account's available + frozen): alpaca-mock keeps its account in memory,
# so after a restart the difference is a constant offset; compare it with a reconciliation run from before the
# experiment (ledger's log "Reconciliation run ... found ...") when nothing is in flight, i.e. after the load.
#
#   deploy/chaos/check-consistency.sh --from <UTC time, e.g. 2026-12-13T02:00:00Z> [--to <UTC time>] [--wait <seconds>]
#
# The window is [--from, --to) (default --to: now); under continuous load give --to, the orders placed after it are
# still on their way. --wait (default 300) is how long to wait for the window's orders to finish.
#
# Prints a summary and exits with 1 when a check fails. Reads the database as postgres in the CNPG Pod and alpaca-mock
# through a port-forward (no NetworkPolicy applies to either).
set -euo pipefail

CONTEXT=k3d-crypto-trading
MOCK_PORT=18099
die() { echo "error: $*" >&2; exit 1; }

from=""
to=""
wait_seconds=300
while [ $# -gt 0 ]; do
  case "$1" in
    --from) [ $# -ge 2 ] || die "--from needs a value"; from="$2"; shift ;;
    --to) [ $# -ge 2 ] || die "--to needs a value"; to="$2"; shift ;;
    --wait) [ $# -ge 2 ] || die "--wait needs a value"; wait_seconds="$2"; shift ;;
    -h|--help) sed -n '2,19p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) die "unknown argument: $1" ;;
  esac
  shift
done
[ -n "$from" ] || die "--from is required"
[ -n "$to" ] || to="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
for tool in kubectl curl jq; do
  command -v "$tool" >/dev/null || die "$tool is not installed"
done

psql_db() { kubectl --context "$CONTEXT" -n ct-infra exec -i postgres-1 -c postgres -- psql -U postgres -d crypto -v ON_ERROR_STOP=1 -AtX "$@"; }

# 1. Wait until the orders of the window are final (recovery and trade updates may still be at work).
open_orders() {
  psql_db -c "SELECT count(*) FROM \"order\".orders WHERE created_at >= '$from' AND created_at < '$to' AND status_rank < 7"
}
deadline=$((SECONDS + wait_seconds))
while [ "$(open_orders)" != 0 ] && [ "$SECONDS" -lt "$deadline" ]; do
  sleep 5
done

kubectl --context "$CONTEXT" -n ct-app port-forward svc/alpaca-mock "$MOCK_PORT:8099" >/dev/null 2>&1 &
pf=$!
trap 'kill $pf 2>/dev/null || true' EXIT
for _ in $(seq 1 30); do curl -s -o /dev/null "localhost:$MOCK_PORT/v2/clock" && break; sleep 1; done

# 2. alpaca-mock's view of every order of the window that may have reached it (all but REJECTED_LOCAL).
mock_orders="$(mktemp)"
mock_bars="$(mktemp)"
trap 'kill $pf 2>/dev/null || true; rm -f "$mock_orders" "$mock_bars"' EXIT
psql_db -c "SELECT client_order_id FROM \"order\".orders WHERE created_at >= '$from' AND created_at < '$to' AND status <> 'REJECTED_LOCAL'" |
  while read -r cid; do
    body="$(curl -s -w '\n%{http_code}' "localhost:$MOCK_PORT/v2/orders:by_client_order_id?client_order_id=$cid")"
    code="$(tail -n1 <<<"$body")"
    if [ "$code" = 200 ]; then
      head -n -1 <<<"$body" | jq -r '[.client_order_id, .status, .filled_qty] | @tsv'
    else
      printf '%s\t%s\t0\n' "$cid" "absent"
    fi
  done >"$mock_orders"

# Reconciliation: alpaca-mock's holdings now (USD = cash, other assets = position quantities).
mock_holdings="$(mktemp)"
trap 'kill $pf 2>/dev/null || true; rm -f "$mock_orders" "$mock_bars" "$mock_holdings"' EXIT
{
  curl -s "localhost:$MOCK_PORT/v2/account" | jq -r '["USD", .cash] | @tsv'
  curl -s "localhost:$MOCK_PORT/v2/positions" | jq -r '.[] | [(.symbol | sub("/?USD$"; "")), .qty] | @tsv'
} >"$mock_holdings"

# 4. alpaca-mock's 1-minute bars of the window, up to two minutes ago at most (the current minute is not closed yet).
bars_to="$(date -u -d '-2 minutes' +%Y-%m-%dT%H:%M:00Z 2>/dev/null || date -u -v-2M +%Y-%m-%dT%H:%M:00Z)"
[[ "$to" < "$bars_to" ]] && bars_to="$to"
symbols="$(psql_db -c "SELECT string_agg(DISTINCT symbol, ',') FROM market.bar_1m WHERE start_time >= now() - interval '1 day'")"
token=""
while :; do
  page="$(curl -s "localhost:$MOCK_PORT/v1beta3/crypto/us/bars?symbols=$symbols&timeframe=1Min&start=$from&end=$bars_to&limit=10000${token:+&page_token=$token}")"
  jq -r '.bars | to_entries[] | .key as $s | .value[] | [$s, .t] | @tsv' <<<"$page" >>"$mock_bars"
  token="$(jq -r '.next_page_token // empty' <<<"$page")"
  [ -n "$token" ] || break
done

{
  cat <<SQL
CREATE TEMP TABLE mock_order (client_order_id text, status text, filled_qty numeric);
COPY mock_order FROM STDIN;
$(cat "$mock_orders")
\\.
CREATE TEMP TABLE mock_bar (symbol text, start_time timestamptz);
COPY mock_bar FROM STDIN;
$(cat "$mock_bars")
\\.
CREATE TEMP TABLE mock_holding (asset text, qty numeric);
COPY mock_holding FROM STDIN;
$(cat "$mock_holdings")
\\.
CREATE TEMP TABLE result (name text, failures bigint, detail text);
-- 1. Orders of the window by status; open ones are failures.
INSERT INTO result SELECT 'orders still open', count(*), coalesce(string_agg(id || ' ' || status, ', '), '')
  FROM "order".orders WHERE created_at >= '$from' AND created_at < '$to' AND status_rank < 7;
-- 2. Against alpaca-mock.
INSERT INTO result SELECT 'sent but not at alpaca-mock', count(*), coalesce(string_agg(o.id || ' ' || o.status, ', '), '')
  FROM "order".orders o JOIN mock_order m USING (client_order_id)
  WHERE m.status = 'absent' AND o.status NOT IN ('REJECTED');
INSERT INTO result SELECT 'filled quantity differs from alpaca-mock', count(*),
       coalesce(string_agg(o.id || ' ' || o.filled_qty || ' vs ' || m.filled_qty, ', '), '')
  FROM "order".orders o JOIN mock_order m USING (client_order_id)
  WHERE m.status <> 'absent' AND o.filled_qty <> m.filled_qty;
INSERT INTO result SELECT 'final status differs from alpaca-mock', count(*),
       coalesce(string_agg(o.id || ' ' || o.status || ' vs ' || m.status, ', '), '')
  FROM "order".orders o JOIN mock_order m USING (client_order_id)
  WHERE m.status <> 'absent' AND NOT (
        (o.status = 'FILLED' AND m.status = 'filled')
     OR (o.status = 'CANCELED' AND m.status IN ('canceled', 'expired'))
     OR (o.status = 'EXPIRED' AND m.status = 'expired')
     OR (o.status = 'REJECTED' AND m.status = 'rejected'));
-- 3. Ledger invariants (design.md 5.4: entries per asset sum to 0; balances equal their entries).
INSERT INTO result SELECT 'ledger entries do not sum to 0', count(*), coalesce(string_agg(asset || ' ' || s, ', '), '')
  FROM (SELECT asset, sum(amount) s FROM ledger.ledger_entry GROUP BY asset HAVING sum(amount) <> 0) x;
INSERT INTO result SELECT 'balances differ from their entries', count(*), coalesce(string_agg(user_id || '/' || asset, ', '), '')
  FROM ledger.account_balance b
  LEFT JOIN (SELECT user_id, asset,
                    sum(amount) FILTER (WHERE account_type = 'AVAILABLE') a,
                    sum(amount) FILTER (WHERE account_type = 'FROZEN') f
               FROM ledger.ledger_entry GROUP BY user_id, asset) e USING (user_id, asset)
  WHERE b.available <> coalesce(e.a, 0) OR b.frozen <> coalesce(e.f, 0);
INSERT INTO result SELECT 'filled quantity differs from the ledger', count(*),
       coalesce(string_agg(o.id || ' ' || o.filled_qty || ' vs ' || coalesce(t.q, 0), ', '), '')
  FROM "order".orders o
  LEFT JOIN (SELECT ref_id, user_id, asset, abs(sum(amount)) q FROM ledger.ledger_entry
              WHERE ref_type = 'ORDER' AND entry_type = 'TRADE' AND account_type = 'EXTERNAL'
              GROUP BY ref_id, user_id, asset) t
         ON t.ref_id = o.id::text AND t.user_id = o.user_id AND t.asset = split_part(o.symbol, '/', 1)
  WHERE o.created_at >= '$from' AND o.created_at < '$to' AND o.filled_qty <> coalesce(t.q, 0);
INSERT INTO result SELECT 'freeze still active for a finished order', count(*), coalesce(string_agg(o.id::text, ', '), '')
  FROM "order".orders o JOIN ledger.balance_freeze f ON f.order_id = o.id
  WHERE o.created_at >= '$from' AND o.created_at < '$to' AND o.status_rank = 7 AND f.status = 'ACTIVE';
-- Older than a minute: under continuous load a few messages are always on their way.
INSERT INTO result SELECT 'Outbox messages not sent after a minute', count(*), '' FROM (
  SELECT created_at FROM "order".outbox WHERE status = 'PENDING'
  UNION ALL SELECT created_at FROM ledger.outbox WHERE status = 'PENDING'
  UNION ALL SELECT created_at FROM strategy.outbox WHERE status = 'PENDING') x
  WHERE created_at < now() - interval '1 minute';
-- 4. K-lines.
INSERT INTO result SELECT 'K-lines missing (alpaca-mock has them)', count(*),
       coalesce(string_agg(m.symbol || ' ' || to_char(m.start_time AT TIME ZONE 'UTC', 'HH24:MI'), ', '), '')
  FROM mock_bar m LEFT JOIN market.bar_1m b ON b.symbol = m.symbol AND b.start_time = m.start_time
  WHERE b.symbol IS NULL;
SELECT 'window: orders by status: ' || coalesce(string_agg(status || ' ' || n, ', '), 'none') FROM
  (SELECT status, count(*) n FROM "order".orders WHERE created_at >= '$from' AND created_at < '$to' GROUP BY status ORDER BY status) x;
SELECT 'window: K-lines from alpaca-mock: ' || count(*) FROM mock_bar;
SELECT 'reconciliation difference (alpaca-mock - ledger): ' || string_agg(asset || ' ' || d, ', ' ORDER BY asset) FROM (
  SELECT coalesce(m.asset, l.asset) asset, coalesce(m.q, 0) - coalesce(l.q, 0) d
  FROM (SELECT asset, sum(qty) q FROM mock_holding GROUP BY asset) m
  FULL JOIN (SELECT asset, sum(available + frozen) q FROM ledger.account_balance GROUP BY asset) l USING (asset)) x;
SELECT (CASE WHEN failures = 0 THEN 'OK    ' ELSE 'FAILED' END) || ' ' || name || ': ' || failures
       || CASE WHEN failures > 0 THEN ' (' || left(detail, 300) || ')' ELSE '' END FROM result;
SELECT 'RESULT ' || CASE WHEN sum(failures) = 0 THEN 'PASSED' ELSE 'FAILED' END FROM result;
SQL
} | psql_db -q | tee /dev/stderr | tail -n1 | grep -q 'RESULT PASSED'
