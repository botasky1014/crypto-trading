-- Portfolio read model (design.md 5.4.7, P7-T01): positions, cost and profit, built only from ledger.events
-- (projection/), separate from the ledger's own tables. Derived data: no audit columns, rebuilt from ledger_entry
-- by POST /api/admin/portfolio/rebuild. PLATFORM ('0') has no rows.

-- One row per (user, asset) the user has held, USD included (avg_cost 1).
CREATE TABLE position (
    user_id         VARCHAR(64)     NOT NULL,
    asset           VARCHAR(16)     NOT NULL,
    -- available + frozen, as in the last applied event.
    qty             NUMERIC(38, 18) NOT NULL,
    -- USD paid for qty (moving weighted average; fees taken from the asset raise the average).
    cost            NUMERIC(38, 18) NOT NULL,
    -- cost / qty, 0 without a holding.
    avg_cost        NUMERIC(38, 18) NOT NULL,
    -- balanceVersion of the last applied event of this balance: older or repeated events are skipped.
    balance_version BIGINT          NOT NULL,
    updated_at      TIMESTAMPTZ     NOT NULL,
    PRIMARY KEY (user_id, asset)
);

-- Realized profit (negative: loss) per user and UTC day, fees included (user decision 2026-12-09: UTC days).
CREATE TABLE pnl_daily (
    user_id      VARCHAR(64)     NOT NULL,
    day          DATE            NOT NULL,
    realized_pnl NUMERIC(38, 18) NOT NULL,
    updated_at   TIMESTAMPTZ     NOT NULL,
    PRIMARY KEY (user_id, day)
);

-- Hourly valuation of each user's holdings in USD (equity curve). Not rebuilt: it needs the prices of that hour.
CREATE TABLE equity_snapshot (
    user_id  VARCHAR(64)     NOT NULL,
    taken_at TIMESTAMPTZ     NOT NULL,
    equity   NUMERIC(38, 18) NOT NULL,
    PRIMARY KEY (user_id, taken_at)
);
CREATE INDEX equity_snapshot_taken_at_idx ON equity_snapshot (taken_at);

-- First leg of a TRADE posting waiting for its other leg (both events of a fill share the txId; user decision
-- 2026-12-09: pair them instead of adding the price to the event). Normally gone within milliseconds.
CREATE TABLE position_pending_leg (
    tx_id           UUID            NOT NULL,
    user_id         VARCHAR(64)     NOT NULL,
    asset           VARCHAR(16)     NOT NULL,
    qty_delta       NUMERIC(38, 18) NOT NULL,
    qty_after       NUMERIC(38, 18) NOT NULL,
    balance_version BIGINT          NOT NULL,
    occurred_at     TIMESTAMPTZ     NOT NULL,
    PRIMARY KEY (tx_id, user_id, asset)
);
