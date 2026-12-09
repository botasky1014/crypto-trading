-- Initial funds of each user for risk rule R06 (design.md 5.5, P7-T02; user decision 2026-12-09): the USD allocated
-- since the last reset. ALLOCATE adds (opening, admin top-ups, the reset's new opening); RECLAIM (the reset taking all
-- USD back) starts again at 0. Read model: kept from ledger.events, rebuilt with the other projection tables.
CREATE TABLE portfolio_account (
    user_id       VARCHAR(64)     NOT NULL PRIMARY KEY,
    initial_funds NUMERIC(38, 18) NOT NULL,
    updated_at    TIMESTAMPTZ     NOT NULL
);
