-- Same as libs/common-mybatis src/main/resources/db/fragments/outbox.sql (what a service copies into its migration).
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
