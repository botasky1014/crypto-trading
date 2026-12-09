-- Audit records (P6-T04): copied from common-audit db/fragments/audit_outbox.sql.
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
