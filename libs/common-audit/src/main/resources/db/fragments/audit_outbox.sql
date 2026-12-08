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
