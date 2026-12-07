-- Ledger write model (design.md 5.4.1, 6.1). Amounts are NUMERIC(38,18). user_id is the Keycloak sub of the
-- user; PLATFORM, the money of the Alpaca account not allocated to any user, is user_id '0' (decided
-- 2026-12-07, P4-T02). The read model (position, pnl_daily, equity_snapshot) follows in P7.

-- Balance of every account and asset: one row per (user_id, asset).
CREATE TABLE account_balance (
    user_id    VARCHAR(64)     NOT NULL,
    -- USD / BTC / ETH / SOL / LTC / DOGE (the base asset of a pair, or USD).
    asset      VARCHAR(16)     NOT NULL,
    available  NUMERIC(38, 18) NOT NULL DEFAULT 0,
    frozen     NUMERIC(38, 18) NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ     NOT NULL,
    created_by VARCHAR(64)     NOT NULL,
    updated_at TIMESTAMPTZ     NOT NULL,
    updated_by VARCHAR(64)     NOT NULL,
    version    BIGINT          NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id, asset),
    -- Invariant 2: balances never go negative (also checked by the conditional updates).
    CONSTRAINT account_balance_non_negative CHECK (available >= 0 AND frozen >= 0)
);

-- One freeze per order (design.md 5.4.3, 5.4.4): amount = consumed (trades) + released (unfrozen) + still frozen.
-- design.md's `freeze`; FREEZE is a reserved word in PostgreSQL, so the table is balance_freeze.
CREATE TABLE balance_freeze (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id    VARCHAR(64)     NOT NULL,
    -- The order service's id (client_order_id = "ct-" + order_id).
    order_id   BIGINT          NOT NULL,
    asset      VARCHAR(16)     NOT NULL,
    amount     NUMERIC(38, 18) NOT NULL,
    consumed   NUMERIC(38, 18) NOT NULL DEFAULT 0,
    released   NUMERIC(38, 18) NOT NULL DEFAULT 0,
    -- ACTIVE: something is still frozen; CLOSED: consumed + released = amount (order in a final state).
    status     VARCHAR(16)     NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ     NOT NULL,
    created_by VARCHAR(64)     NOT NULL,
    updated_at TIMESTAMPTZ     NOT NULL,
    updated_by VARCHAR(64)     NOT NULL,
    version    BIGINT          NOT NULL DEFAULT 0,
    CONSTRAINT balance_freeze_order_id_key UNIQUE (order_id),
    CONSTRAINT balance_freeze_status_check CHECK (status IN ('ACTIVE', 'CLOSED')),
    CONSTRAINT balance_freeze_amounts_check CHECK (
        amount > 0 AND consumed >= 0 AND released >= 0 AND consumed + released <= amount)
);

CREATE INDEX balance_freeze_user_idx ON balance_freeze (user_id, status);

-- Double-entry ledger: append only. One posting = one tx_id; its entries sum to 0 per asset (invariant 1).
-- Amounts are debit positive, credit negative. For every account and asset, available + frozen of
-- account_balance equals the sum of its AVAILABLE and FROZEN entries (invariant 3).
CREATE TABLE ledger_entry (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tx_id        UUID            NOT NULL,
    user_id      VARCHAR(64)     NOT NULL,
    asset        VARCHAR(16)     NOT NULL,
    -- EXTERNAL: outside the platform (the Alpaca account's own history); FEE: fees collected by PLATFORM.
    account_type VARCHAR(16)     NOT NULL,
    amount       NUMERIC(38, 18) NOT NULL,
    -- BALANCE_INIT: PLATFORM's opening balance from the Alpaca account (added 2026-12-07, P4-T02).
    entry_type   VARCHAR(16)     NOT NULL,
    -- What caused the posting, e.g. ALPACA_ACCOUNT / ORDER / RECONCILE_DIFF with its id.
    ref_type     VARCHAR(32),
    ref_id       VARCHAR(64),
    created_at   TIMESTAMPTZ     NOT NULL,
    created_by   VARCHAR(64)     NOT NULL,
    CONSTRAINT ledger_entry_account_type_check CHECK (account_type IN ('AVAILABLE', 'FROZEN', 'EXTERNAL', 'FEE')),
    CONSTRAINT ledger_entry_entry_type_check CHECK (entry_type IN (
        'BALANCE_INIT', 'ALLOCATE', 'RECLAIM', 'FREEZE', 'UNFREEZE', 'TRADE', 'FEE', 'FEE_ADJUST', 'DUST',
        'RECONCILE'))
);

CREATE INDEX ledger_entry_tx_idx ON ledger_entry (tx_id);
CREATE INDEX ledger_entry_account_idx ON ledger_entry (user_id, asset, id);

-- Entries are never changed or removed.
CREATE FUNCTION ledger_entry_append_only() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'ledger_entry is append-only (% refused)', TG_OP;
END;
$$;

CREATE TRIGGER ledger_entry_append_only
    BEFORE UPDATE OR DELETE ON ledger_entry
    FOR EACH ROW EXECUTE FUNCTION ledger_entry_append_only();

-- Differences found by the platform reconciliation (design.md 5.4.6, P4-T08): never corrected automatically.
CREATE TABLE reconcile_diff (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    asset        VARCHAR(16)     NOT NULL,
    -- Sum of available + frozen of all accounts (PLATFORM included).
    local_total  NUMERIC(38, 18) NOT NULL,
    -- The Alpaca account's balance of the asset.
    remote_total NUMERIC(38, 18) NOT NULL,
    -- remote_total - local_total.
    diff         NUMERIC(38, 18) NOT NULL,
    detected_at  TIMESTAMPTZ     NOT NULL,
    -- OPEN: waiting for an admin; CONFIRMED: PLATFORM adjusted with a RECONCILE posting.
    status       VARCHAR(16)     NOT NULL DEFAULT 'OPEN',
    -- Required when confirming.
    reason       TEXT,
    confirmed_at TIMESTAMPTZ,
    created_at   TIMESTAMPTZ     NOT NULL,
    created_by   VARCHAR(64)     NOT NULL,
    updated_at   TIMESTAMPTZ     NOT NULL,
    updated_by   VARCHAR(64)     NOT NULL,
    version      BIGINT          NOT NULL DEFAULT 0,
    CONSTRAINT reconcile_diff_status_check CHECK (status IN ('OPEN', 'CONFIRMED'))
);

CREATE INDEX reconcile_diff_open_idx ON reconcile_diff (detected_at) WHERE status = 'OPEN';

-- From libs/common-mybatis db/fragments/outbox.sql (P4-T01).
-- outbox: messages written in the business transaction and delivered to Kafka afterwards (design.md 6.1,
-- P4-T01). Copy into the Flyway migration of every service that publishes events through common-kafka
-- EventOutbox; the dispatcher of common-kafka starts by itself once the table exists.
--
-- payload: Avro single-object encoding of the event (payload_type = its generated class).
-- headers: Kafka message headers as a JSON object of strings (trace context, x-backfill, ...).
-- Messages with the same (topic, msg_key) are delivered in id order: a dispatcher locks the first PENDING
-- message of a key (SKIP LOCKED: keys held by another instance are skipped) together with the ones after it;
-- a message whose key has an earlier PENDING one (held elsewhere, or waiting for its retry) waits.
CREATE TABLE outbox (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    topic           VARCHAR(255) NOT NULL,
    msg_key         VARCHAR(255) NOT NULL,
    payload_type    VARCHAR(255) NOT NULL,
    payload         BYTEA        NOT NULL,
    headers         JSONB        NOT NULL DEFAULT '{}'::jsonb,
    status          VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    attempts        INT          NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_error      TEXT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at         TIMESTAMPTZ,
    CONSTRAINT outbox_status_check CHECK (status IN ('PENDING', 'SENT'))
);

-- Polling: pending messages in id order.
CREATE INDEX outbox_pending_idx ON outbox (id) WHERE status = 'PENDING';
-- First pending message of a key, and the following ones.
CREATE INDEX outbox_pending_key_idx ON outbox (topic, msg_key, id) WHERE status = 'PENDING';
-- Cleanup of delivered messages (kept 3 days).
CREATE INDEX outbox_sent_idx ON outbox (sent_at) WHERE status = 'SENT';

-- audit_outbox: audit events (design.md 5.9.3) written with the business change, delivered to audit.events by
-- common-audit (P6). Same structure as outbox (decided 2026-12-07, P4-T02), key = resourceType:resourceId.
CREATE TABLE audit_outbox (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    topic           VARCHAR(255) NOT NULL,
    msg_key         VARCHAR(255) NOT NULL,
    payload_type    VARCHAR(255) NOT NULL,
    payload         BYTEA        NOT NULL,
    headers         JSONB        NOT NULL DEFAULT '{}'::jsonb,
    status          VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    attempts        INT          NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    last_error      TEXT,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at         TIMESTAMPTZ,
    CONSTRAINT audit_outbox_status_check CHECK (status IN ('PENDING', 'SENT'))
);

-- Polling: pending messages in id order.
CREATE INDEX audit_outbox_pending_idx ON audit_outbox (id) WHERE status = 'PENDING';
-- First pending message of a key, and the following ones.
CREATE INDEX audit_outbox_pending_key_idx ON audit_outbox (topic, msg_key, id) WHERE status = 'PENDING';
-- Cleanup of delivered messages (kept 3 days).
CREATE INDEX audit_outbox_sent_idx ON audit_outbox (sent_at) WHERE status = 'SENT';

-- From libs/common-mybatis db/fragments/consumed_event.sql.
-- consumed_event: events a Kafka consumer has handled (design.md 5.3.3, 6.1).
-- Copy into the Flyway migration of every service that consumes Kafka idempotently; the mark is
-- inserted in the business transaction by common-kafka ConsumedEvents (INSERT ... ON CONFLICT DO NOTHING).
CREATE TABLE consumed_event (
    consumer    VARCHAR(100) NOT NULL,
    event_id    UUID         NOT NULL,
    consumed_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);

-- ShedLock (design.md A.2): a scheduled job runs on one instance at a time.
CREATE TABLE shedlock (
    name       VARCHAR(64)  PRIMARY KEY,
    lock_until TIMESTAMPTZ  NOT NULL,
    locked_at  TIMESTAMPTZ  NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);
