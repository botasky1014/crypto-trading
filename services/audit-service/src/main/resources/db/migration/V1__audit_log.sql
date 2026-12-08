-- audit-service (design.md 5.9.4, P6-T03). Runs as the schema owner "audit" (Flyway); the service itself connects
-- as ${appUser} (user decision 2026-12-08), which only gets the privileges granted below.
--
-- Hash chains: one per Kafka partition of audit.events ("partition" below). A record's
--   hash = SHA-256(prev_hash || canonical content)
-- (canonical content: AuditHashes in the service). The chain head holds the last seq / hash of every chain and is
-- locked (SELECT ... FOR UPDATE) while a record is appended, so a chain never forks.

-- audit_log: append-only, partitioned by month of recorded_at (when audit-service stored the record; the current
-- month always exists). PostgreSQL only allows UNIQUE constraints on a partitioned table that contain the partition
-- key, so (partition, seq) is made unique by audit_chain_seq and eventId by consumed_event (user decision
-- 2026-12-08).
CREATE TABLE audit_log (
    partition     INT          NOT NULL,
    seq           BIGINT       NOT NULL,
    prev_hash     CHAR(64)     NOT NULL,
    hash          CHAR(64)     NOT NULL,
    event_id      UUID         NOT NULL,
    occurred_at   TIMESTAMPTZ  NOT NULL,
    recorded_at   TIMESTAMPTZ  NOT NULL,
    service       VARCHAR(64)  NOT NULL,
    action        VARCHAR(64)  NOT NULL,
    resource_type VARCHAR(64)  NOT NULL,
    resource_id   VARCHAR(512) NOT NULL,
    actor_type    VARCHAR(16)  NOT NULL,
    actor_id      VARCHAR(128) NOT NULL,
    on_behalf_of  VARCHAR(128),
    client_ip     VARCHAR(64),
    user_agent    VARCHAR(512),
    trace_id      VARCHAR(64),
    result        VARCHAR(16)  NOT NULL,
    error_code    VARCHAR(64),
    -- Exactly as received (text, not jsonb: jsonb would reformat it and change the hash).
    before        TEXT,
    after         TEXT,
    reason        VARCHAR(1000)
) PARTITION BY RANGE (recorded_at);

CREATE INDEX audit_log_chain_idx ON audit_log (partition, seq);
CREATE INDEX audit_log_occurred_idx ON audit_log (occurred_at DESC);
CREATE INDEX audit_log_actor_idx ON audit_log (actor_id, occurred_at DESC);
CREATE INDEX audit_log_on_behalf_of_idx ON audit_log (on_behalf_of, occurred_at DESC) WHERE on_behalf_of IS NOT NULL;
CREATE INDEX audit_log_action_idx ON audit_log (action, occurred_at DESC);
CREATE INDEX audit_log_resource_idx ON audit_log (resource_type, resource_id, occurred_at DESC);

-- One row per appended record: (partition, seq) unique across all months.
CREATE TABLE audit_chain_seq (
    partition   INT         NOT NULL,
    seq         BIGINT      NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (partition, seq)
);

CREATE TABLE audit_chain_head (
    partition INT      PRIMARY KEY,
    last_seq  BIGINT   NOT NULL,
    last_hash CHAR(64) NOT NULL
);

-- Where the check of a chain starts: written by scripts/audit-archive.sh when it removes old partitions (the last
-- archived record of each chain). Without a row the chain starts at seq 1 with 64 zeros as prev_hash.
CREATE TABLE audit_chain_anchor (
    partition INT      PRIMARY KEY,
    seq       BIGINT   NOT NULL,
    hash      CHAR(64) NOT NULL
);

-- Results of the chain check (daily job or POST /api/admin/audit-chain/check), one row per chain and run.
CREATE TABLE audit_chain_check (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id          UUID         NOT NULL,
    partition       INT          NOT NULL,
    checked_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    ok              BOOLEAN      NOT NULL,
    records_checked BIGINT       NOT NULL,
    last_seq        BIGINT       NOT NULL,
    broken_seq      BIGINT,
    detail          VARCHAR(1000)
);
CREATE INDEX audit_chain_check_latest_idx ON audit_chain_check (partition, id DESC);

-- Append-only: no UPDATE / DELETE / TRUNCATE, not even for the owner (a superuser has to switch triggers off,
-- which the chain check detects as a broken chain). Row triggers of the partitioned table are cloned to every
-- partition; the TRUNCATE trigger is added to each partition by ensure_audit_log_partition.
CREATE FUNCTION audit_reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'table % is append-only (% rejected)', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'insufficient_privilege';
END
$$;

CREATE TRIGGER audit_log_append_only BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_reject_change();
CREATE TRIGGER audit_chain_seq_append_only BEFORE UPDATE OR DELETE ON audit_chain_seq
    FOR EACH ROW EXECUTE FUNCTION audit_reject_change();
CREATE TRIGGER audit_chain_seq_no_truncate BEFORE TRUNCATE ON audit_chain_seq
    FOR EACH STATEMENT EXECUTE FUNCTION audit_reject_change();

-- Monthly partition containing p_at (UTC months), created when missing; returns its name. SECURITY DEFINER: the
-- service may create partitions without owning (and so being able to change) them.
CREATE FUNCTION ensure_audit_log_partition(p_at TIMESTAMPTZ) RETURNS TEXT
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = audit, pg_temp AS $$
DECLARE
    month_start TIMESTAMPTZ := date_trunc('month', p_at AT TIME ZONE 'UTC') AT TIME ZONE 'UTC';
    month_end   TIMESTAMPTZ := (date_trunc('month', p_at AT TIME ZONE 'UTC') + INTERVAL '1 month') AT TIME ZONE 'UTC';
    name        TEXT := 'audit_log_' || to_char(p_at AT TIME ZONE 'UTC', 'YYYY_MM');
BEGIN
    IF to_regclass('audit.' || name) IS NULL THEN
        EXECUTE format('CREATE TABLE audit.%I PARTITION OF audit.audit_log FOR VALUES FROM (%L) TO (%L)',
                       name, month_start, month_end);
        EXECUTE format('CREATE TRIGGER audit_log_no_truncate BEFORE TRUNCATE ON audit.%I'
                       ' FOR EACH STATEMENT EXECUTE FUNCTION audit.audit_reject_change()', name);
    END IF;
    RETURN name;
END
$$;
REVOKE ALL ON FUNCTION ensure_audit_log_partition(TIMESTAMPTZ) FROM PUBLIC;

SELECT ensure_audit_log_partition(now());
SELECT ensure_audit_log_partition(now() + INTERVAL '1 month');

-- From libs/common-mybatis db/fragments/consumed_event.sql (eventId dedupe, consumer "audit-log").
CREATE TABLE consumed_event (
    consumer    VARCHAR(100) NOT NULL,
    event_id    UUID         NOT NULL,
    consumed_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);

-- From libs/common-audit db/fragments/audit_outbox.sql: the admin search records AUDIT_QUERY (design.md 5.9.5).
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

-- ShedLock (chain check, partitions).
CREATE TABLE shedlock (
    name       VARCHAR(64)  PRIMARY KEY,
    lock_until TIMESTAMPTZ  NOT NULL,
    locked_at  TIMESTAMPTZ  NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);

-- Privileges of the runtime role (P6-T03): audit_log and audit_chain_seq INSERT / SELECT only; the chain head also
-- UPDATE. Partitions created later are reached through audit_log (privileges are checked on the parent).
GRANT USAGE ON SCHEMA audit TO ${appUser};
GRANT SELECT, INSERT ON audit_log, audit_chain_seq TO ${appUser};
GRANT SELECT, INSERT, UPDATE ON audit_chain_head TO ${appUser};
GRANT SELECT ON audit_chain_anchor TO ${appUser};
GRANT SELECT, INSERT ON audit_chain_check TO ${appUser};
GRANT SELECT, INSERT ON consumed_event TO ${appUser};
GRANT SELECT, INSERT, UPDATE, DELETE ON audit_outbox, shedlock TO ${appUser};
GRANT EXECUTE ON FUNCTION ensure_audit_log_partition(TIMESTAMPTZ) TO ${appUser};
