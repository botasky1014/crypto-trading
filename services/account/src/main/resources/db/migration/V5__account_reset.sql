-- Self-service reset (design.md 5.1.2, P6-T07): a saga orchestrated by account, one row per reset. Each step is
-- stored when it is done, so a reset continues where it stopped (on this instance or, after 5 minutes without a
-- heartbeat, through the recovery job on any instance).
CREATE TABLE account_reset (
    id              BIGSERIAL    PRIMARY KEY,
    user_id         VARCHAR(64)  NOT NULL REFERENCES user_profile (user_id),
    status          VARCHAR(16)  NOT NULL
        CONSTRAINT account_reset_status_check CHECK (status IN ('RUNNING', 'DONE')),
    -- The next step to run (DONE once finished).
    step            VARCHAR(32)  NOT NULL
        CONSTRAINT account_reset_step_check CHECK (step IN ('SET_STATUS', 'CANCEL_ORDERS', 'SELL_ASSETS',
            'LEDGER_RESET', 'PAUSE_STRATEGIES', 'FINISH', 'DONE')),
    -- Current round of market sells (at most account.reset.sell-rounds).
    sell_round      INT          NOT NULL DEFAULT 0,
    -- ledger's balances when the reset started (JSON array of {asset, available, frozen}).
    before_balances TEXT,
    -- What each step did (JSON object: step -> text).
    step_results    TEXT         NOT NULL DEFAULT '{}',
    -- ledger's answer to the reset: FUNDED or INSUFFICIENT_PLATFORM_FUNDS.
    funding_status  VARCHAR(32),
    last_error      TEXT,
    started_at      TIMESTAMPTZ  NOT NULL,
    -- Written by the instance running the reset at every step; older than 5 minutes = stuck.
    heartbeat_at    TIMESTAMPTZ  NOT NULL,
    finished_at     TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL,
    created_by      VARCHAR(64)  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL,
    updated_by      VARCHAR(64)  NOT NULL,
    version         BIGINT       NOT NULL DEFAULT 0
);

-- At most one running reset per user.
CREATE UNIQUE INDEX account_reset_running_uk ON account_reset (user_id) WHERE status = 'RUNNING';
CREATE INDEX account_reset_user_idx ON account_reset (user_id, id DESC);
CREATE INDEX account_reset_heartbeat_idx ON account_reset (heartbeat_at) WHERE status = 'RUNNING';

-- ShedLock (design.md A.2): the reset recovery job runs on one instance at a time.
CREATE TABLE shedlock (
    name       VARCHAR(64)  PRIMARY KEY,
    lock_until TIMESTAMPTZ  NOT NULL,
    locked_at  TIMESTAMPTZ  NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);
