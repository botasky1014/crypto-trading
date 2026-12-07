-- order write model (design.md 5.3, 6.1). Amounts are NUMERIC(38,18); user_id is the Keycloak sub.
-- The schema is "order" (a reserved word): the role's search_path points to it, and the table names here are
-- unqualified.

-- One row per order. id is the platform's order id; client_order_id = 'ct-' || id is sent to Alpaca.
CREATE TABLE orders (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    client_order_id  VARCHAR(64)     NOT NULL,
    user_id          VARCHAR(64)     NOT NULL,
    -- Alpaca format, e.g. BTC/USD.
    symbol           VARCHAR(32)     NOT NULL,
    -- MANUAL / STRATEGY / RESET (design.md 5.3.1).
    source           VARCHAR(16)     NOT NULL,
    type             VARCHAR(16)     NOT NULL,
    side             VARCHAR(8)      NOT NULL,
    tif              VARCHAR(8)      NOT NULL,
    -- Exactly one of qty and notional; limit_price only for LIMIT.
    qty              NUMERIC(38, 18),
    notional         NUMERIC(38, 18),
    limit_price      NUMERIC(38, 18),
    status           VARCHAR(20)     NOT NULL,
    -- Position of status in the state machine (statemachine/OrderStatus.rank, kept equal by a test). Status
    -- updates only move forward: WHERE status_rank < <rank of the target>.
    status_rank      SMALLINT        GENERATED ALWAYS AS (
        CASE status
            WHEN 'NEW' THEN 0
            WHEN 'FUNDS_FROZEN' THEN 1
            WHEN 'SUBMITTING' THEN 2
            WHEN 'UNKNOWN' THEN 3
            WHEN 'ACCEPTED' THEN 4
            WHEN 'PARTIALLY_FILLED' THEN 5
            WHEN 'CANCEL_REQUESTED' THEN 6
            ELSE 7
        END) STORED,
    -- Cumulative, as reported by Alpaca (the largest value wins).
    filled_qty       NUMERIC(38, 18) NOT NULL DEFAULT 0,
    avg_fill_price   NUMERIC(38, 18),
    -- Alpaca's order id, once known.
    alpaca_order_id  VARCHAR(64),
    -- Why the order was rejected: a risk rule (R01 ...), a ledger error code or Alpaca's reason.
    reject_reason    VARCHAR(255),
    created_at       TIMESTAMPTZ     NOT NULL,
    created_by       VARCHAR(64)     NOT NULL,
    updated_at       TIMESTAMPTZ     NOT NULL,
    updated_by       VARCHAR(64)     NOT NULL,
    version          BIGINT          NOT NULL DEFAULT 0,
    CONSTRAINT orders_client_order_id_key UNIQUE (client_order_id),
    CONSTRAINT orders_source_check CHECK (source IN ('MANUAL', 'STRATEGY', 'RESET')),
    -- Only market and limit orders, only GTC and IOC (design.md 5.3.1).
    CONSTRAINT orders_type_check CHECK (type IN ('MARKET', 'LIMIT')),
    CONSTRAINT orders_side_check CHECK (side IN ('BUY', 'SELL')),
    CONSTRAINT orders_tif_check CHECK (tif IN ('GTC', 'IOC')),
    CONSTRAINT orders_status_check CHECK (status IN ('NEW', 'FUNDS_FROZEN', 'SUBMITTING', 'UNKNOWN', 'ACCEPTED',
        'PARTIALLY_FILLED', 'CANCEL_REQUESTED', 'REJECTED_LOCAL', 'REJECTED', 'FILLED', 'CANCELED', 'EXPIRED')),
    CONSTRAINT orders_amount_check CHECK ((qty IS NULL) <> (notional IS NULL)
        AND (qty IS NULL OR qty > 0) AND (notional IS NULL OR notional > 0)),
    -- IS NOT NULL is needed: a CHECK that evaluates to NULL passes.
    CONSTRAINT orders_limit_price_check CHECK (
        (type = 'LIMIT' AND limit_price IS NOT NULL AND limit_price > 0)
        OR (type = 'MARKET' AND limit_price IS NULL)),
    CONSTRAINT orders_filled_qty_check CHECK (filled_qty >= 0)
);

-- A user's orders, newest first (order list, P5-T08).
CREATE INDEX orders_user_idx ON orders (user_id, id DESC);
-- Orders that are not final: UNKNOWN recovery and the open-order poll (design.md 5.3.4, 5.3.5).
CREATE INDEX orders_open_idx ON orders (status, updated_at) WHERE status_rank < 7;

-- Executions of an order, from Alpaca's trade updates (append only).
CREATE TABLE order_fill (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id     BIGINT          NOT NULL REFERENCES orders (id),
    -- Alpaca's id of the execution: a repeated trade update is stored once.
    execution_id VARCHAR(64)     NOT NULL,
    qty          NUMERIC(38, 18) NOT NULL,
    price        NUMERIC(38, 18) NOT NULL,
    filled_at    TIMESTAMPTZ     NOT NULL,
    created_at   TIMESTAMPTZ     NOT NULL,
    created_by   VARCHAR(64)     NOT NULL,
    updated_at   TIMESTAMPTZ     NOT NULL,
    updated_by   VARCHAR(64)     NOT NULL,
    version      BIGINT          NOT NULL DEFAULT 0,
    CONSTRAINT order_fill_execution_id_key UNIQUE (execution_id),
    CONSTRAINT order_fill_amounts_check CHECK (qty > 0 AND price > 0)
);

CREATE INDEX order_fill_order_idx ON order_fill (order_id, filled_at);

-- Idempotency-Key of POST /api/orders (design.md 5.3.3): a repeated request gets the first request's order.
CREATE TABLE order_idempotency (
    user_id         VARCHAR(64) NOT NULL,
    idempotency_key UUID        NOT NULL,
    order_id        BIGINT      NOT NULL REFERENCES orders (id),
    created_at      TIMESTAMPTZ NOT NULL,
    created_by      VARCHAR(64) NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    updated_by      VARCHAR(64) NOT NULL,
    version         BIGINT      NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id, idempotency_key)
);

-- From libs/common-leader db/fragments/leader.sql (the Leader holds the trade update stream, design.md 5.3.5).
-- Leader election (design.md 5.2.2; libs/common-leader). Copy into the Flyway migration of every service
-- that uses common-leader.

-- Spring Integration's JDBC lock table, exactly as in spring-integration-jdbc 7.1.3
-- (org/springframework/integration/jdbc/schema-postgresql.sql). Its queries pass timestamps without time
-- zone in UTC (LocalDateTime.now(ZoneOffset.UTC)), so the column types stay as Spring Integration defines them.
CREATE TABLE INT_LOCK (
    LOCK_KEY      CHAR(36)     NOT NULL,
    REGION        VARCHAR(100) NOT NULL,
    CLIENT_ID     CHAR(36),
    CREATED_DATE  TIMESTAMP    NOT NULL,
    EXPIRED_AFTER TIMESTAMP    NOT NULL,
    CONSTRAINT INT_LOCK_PK PRIMARY KEY (LOCK_KEY, REGION)
);

-- Fencing epoch per role: incremented every time an instance becomes leader. Written into the messages the
-- leader sends (Kafka header x-leader-epoch); receivers drop messages of an older epoch.
CREATE TABLE leader_epoch (
    role       VARCHAR(64)  PRIMARY KEY,
    epoch      BIGINT       NOT NULL,
    -- Instance that holds this epoch: <host>:<pid>/<lock client id>.
    leader_id  VARCHAR(255) NOT NULL,
    granted_at TIMESTAMPTZ  NOT NULL
);

-- From libs/common-mybatis db/fragments/outbox.sql.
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
