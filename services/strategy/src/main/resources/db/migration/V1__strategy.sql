-- strategy (design.md 5.7, P7-T04): strategy definitions, the users' instances and their signals; the outboxes of
-- events and audit records and the consumed events (copied from the common-mybatis / common-audit fragments).

-- Built-in strategy types and the JSON Schema of their parameters (draft 2020-12). Decimal values are strings, like
-- every amount of the API. Rules a schema cannot express (fast < slow, lower < upper, the pair's minimums, at most
-- 200,000 USD) are checked in code (strategy/StrategyParams).
CREATE TABLE strategy_def (
    type          VARCHAR(32)  PRIMARY KEY,
    params_schema TEXT         NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    created_by    VARCHAR(64)  NOT NULL DEFAULT 'system:flyway',
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by    VARCHAR(64)  NOT NULL DEFAULT 'system:flyway',
    version       BIGINT       NOT NULL DEFAULT 0
);

INSERT INTO strategy_def (type, params_schema) VALUES ('MA_CROSS', '{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "additionalProperties": false,
  "required": [
    "timeframe",
    "fastPeriod",
    "slowPeriod",
    "amount"
  ],
  "properties": {
    "timeframe": {
      "type": "string",
      "enum": [
        "1m",
        "5m",
        "15m",
        "1h",
        "1d"
      ]
    },
    "fastPeriod": {
      "type": "integer",
      "minimum": 2,
      "maximum": 50
    },
    "slowPeriod": {
      "type": "integer",
      "minimum": 3,
      "maximum": 200
    },
    "amount": {
      "type": "string",
      "pattern": "^(0|[1-9][0-9]{0,11})(\\.[0-9]{1,18})?$"
    }
  }
}');

INSERT INTO strategy_def (type, params_schema) VALUES ('GRID', '{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "additionalProperties": false,
  "required": [
    "lowerPrice",
    "upperPrice",
    "gridCount",
    "qtyPerGrid"
  ],
  "properties": {
    "lowerPrice": {
      "type": "string",
      "pattern": "^(0|[1-9][0-9]{0,11})(\\.[0-9]{1,18})?$"
    },
    "upperPrice": {
      "type": "string",
      "pattern": "^(0|[1-9][0-9]{0,11})(\\.[0-9]{1,18})?$"
    },
    "gridCount": {
      "type": "integer",
      "minimum": 2,
      "maximum": 50
    },
    "qtyPerGrid": {
      "type": "string",
      "pattern": "^(0|[1-9][0-9]{0,11})(\\.[0-9]{1,18})?$"
    }
  }
}');

INSERT INTO strategy_def (type, params_schema) VALUES ('DCA', '{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "additionalProperties": false,
  "required": [
    "interval",
    "amount"
  ],
  "properties": {
    "interval": {
      "type": "string",
      "enum": [
        "1h",
        "1d",
        "1w"
      ]
    },
    "amount": {
      "type": "string",
      "pattern": "^(0|[1-9][0-9]{0,11})(\\.[0-9]{1,18})?$"
    }
  }
}');

-- One strategy of a user on one pair. Created PAUSED; started and paused by the user (at most
-- strategy.max-running-per-user RUNNING per user). Edited and deleted only while PAUSED; deleting keeps the row
-- (DELETED) so its signals and the orders they placed keep their instance (user decisions 2026-12-09).
CREATE TABLE strategy_instance (
    id          BIGSERIAL    PRIMARY KEY,
    user_id     VARCHAR(64)  NOT NULL,
    type        VARCHAR(32)  NOT NULL REFERENCES strategy_def (type),
    symbol      VARCHAR(32)  NOT NULL,
    -- JSON object valid against the type's params_schema.
    params      TEXT         NOT NULL,
    status      VARCHAR(16)  NOT NULL
        CONSTRAINT strategy_instance_status_check CHECK (status IN ('RUNNING', 'PAUSED', 'DELETED')),
    -- Time-driven strategies (DCA, P7-T07): when the next run is due.
    next_run_at TIMESTAMPTZ,
    started_at  TIMESTAMPTZ,
    paused_at   TIMESTAMPTZ,
    deleted_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ  NOT NULL,
    created_by  VARCHAR(64)  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL,
    updated_by  VARCHAR(64)  NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0
);

CREATE INDEX strategy_instance_user_idx ON strategy_instance (user_id, id) WHERE status <> 'DELETED';
CREATE INDEX strategy_instance_running_idx ON strategy_instance (id) WHERE status = 'RUNNING';

-- A trading decision of an instance (design.md 5.7.2). The ID is deterministic (instance ID + trigger time +
-- action), so a repeated decision is the same row; it is the Idempotency-Key of the order (P7-T09).
CREATE TABLE signal (
    id           VARCHAR(128) PRIMARY KEY,
    instance_id  BIGINT       NOT NULL REFERENCES strategy_instance (id),
    user_id      VARCHAR(64)  NOT NULL,
    symbol       VARCHAR(32)  NOT NULL,
    -- What the strategy decided, e.g. BUY, SELL, PLACE, CANCEL.
    action       VARCHAR(16)  NOT NULL,
    side         VARCHAR(8)
        CONSTRAINT signal_side_check CHECK (side IN ('BUY', 'SELL')),
    order_type   VARCHAR(16)
        CONSTRAINT signal_order_type_check CHECK (order_type IN ('MARKET', 'LIMIT')),
    qty          NUMERIC(38, 18),
    notional     NUMERIC(38, 18),
    limit_price  NUMERIC(38, 18),
    -- Why (e.g. "fast crossed above slow"), English.
    reason       TEXT,
    triggered_at TIMESTAMPTZ  NOT NULL,
    -- The order placed for it (P7-T09) and its latest status.
    order_id     BIGINT,
    order_status VARCHAR(32),
    created_at   TIMESTAMPTZ  NOT NULL,
    created_by   VARCHAR(64)  NOT NULL,
    updated_at   TIMESTAMPTZ  NOT NULL,
    updated_by   VARCHAR(64)  NOT NULL,
    version      BIGINT       NOT NULL DEFAULT 0
);

CREATE INDEX signal_instance_idx ON signal (instance_id, triggered_at DESC);

-- Events (signals to strategy.signals, P7-T09): copied from common-mybatis db/fragments/outbox.sql.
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

-- Audit records (STRATEGY_*): copied from common-audit db/fragments/audit_outbox.sql.
-- audit_outbox: audit records written in the business transaction (design.md 5.9.3, P6-T02) and delivered to
-- topic audit.events (key = resourceType:resourceId) by common-audit's outbox dispatcher. Same structure as
-- common-mybatis db/fragments/outbox.sql. Copy into the Flyway migration of every service that uses @Audited;
-- the dispatcher starts by itself once the table exists.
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

-- Idempotent consumers (order.events, P7-T05): copied from common-mybatis db/fragments/consumed_event.sql.
-- consumed_event: events a Kafka consumer has handled (design.md 5.3.3, 6.1).
-- Copy into the Flyway migration of every service that consumes Kafka idempotently; the mark is
-- inserted in the business transaction by common-kafka ConsumedEvents (INSERT ... ON CONFLICT DO NOTHING).
CREATE TABLE consumed_event (
    consumer    VARCHAR(100) NOT NULL,
    event_id    UUID         NOT NULL,
    consumed_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);
