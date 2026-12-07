-- Platform reconciliation (design.md 5.4.6, P4-T08; decided 2026-12-07).

-- One OPEN difference per asset: a later run updates it (latest totals, last_seen_at) instead of adding rows.
-- RESOLVED: a later run found the asset within tolerance again; closed without a posting.
ALTER TABLE reconcile_diff
    ADD COLUMN last_seen_at TIMESTAMPTZ,
    ADD COLUMN resolved_at  TIMESTAMPTZ;
UPDATE reconcile_diff SET last_seen_at = detected_at;
ALTER TABLE reconcile_diff
    ALTER COLUMN last_seen_at SET NOT NULL,
    DROP CONSTRAINT reconcile_diff_status_check,
    ADD CONSTRAINT reconcile_diff_status_check CHECK (status IN ('OPEN', 'CONFIRMED', 'RESOLVED'));
CREATE UNIQUE INDEX reconcile_diff_open_asset_idx ON reconcile_diff (asset) WHERE status = 'OPEN';
CREATE INDEX reconcile_diff_list_idx ON reconcile_diff (status, id);

-- Every reconciliation run, also those without differences (the admin's platform view shows the last one).
CREATE TABLE reconcile_run (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    started_at   TIMESTAMPTZ  NOT NULL,
    finished_at  TIMESTAMPTZ  NOT NULL,
    -- SCHEDULED (hourly job) or MANUAL (POST /api/admin/reconcile/run).
    trigger_type VARCHAR(16)  NOT NULL,
    -- Admin sub, or system:ledger-reconcile.
    triggered_by VARCHAR(64)  NOT NULL,
    -- OK: every asset within tolerance; DIFF: at least one OPEN difference; FAILED: Alpaca or the database failed.
    result       VARCHAR(16)  NOT NULL,
    -- Assets out of tolerance in this run.
    diffs        INT          NOT NULL DEFAULT 0,
    error        TEXT,
    CONSTRAINT reconcile_run_trigger_check CHECK (trigger_type IN ('SCHEDULED', 'MANUAL')),
    CONSTRAINT reconcile_run_result_check CHECK (result IN ('OK', 'DIFF', 'FAILED'))
);

CREATE INDEX reconcile_run_finished_idx ON reconcile_run (finished_at);
