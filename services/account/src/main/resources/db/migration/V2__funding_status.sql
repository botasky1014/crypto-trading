-- Whether the user got the opening USD from ledger (design.md 5.1.1, P4-T05).
-- PENDING: not asked yet, or the call to ledger failed (asked again on the next GET /api/me);
-- FUNDED: ledger allocated it; INSUFFICIENT_PLATFORM_FUNDS: PLATFORM was short of USD (not asked again; an admin
-- top-up resolves it, P4-T06). Existing profiles start as PENDING and are funded on their next visit.
ALTER TABLE user_profile
    ADD COLUMN funding_status VARCHAR(32) NOT NULL DEFAULT 'PENDING'
        CONSTRAINT user_profile_funding_status_check
            CHECK (funding_status IN ('PENDING', 'FUNDED', 'INSUFFICIENT_PLATFORM_FUNDS'));
