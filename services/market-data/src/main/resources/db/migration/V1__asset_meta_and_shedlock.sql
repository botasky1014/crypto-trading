-- Tradable assets and their precision rules (design.md 2.1, 6.1), synced from Alpaca `GET /v2/assets`
-- by the asset sync job (P3-T03). Only USD pairs are kept: user accounts hold USD (design.md 3.1).
CREATE TABLE asset_meta (
    -- Alpaca format, e.g. BTC/USD.
    symbol             VARCHAR(32)    PRIMARY KEY,
    -- ACTIVE = Alpaca lists it as active and tradable; INACTIVE = not tradable or no longer listed.
    status             VARCHAR(16)    NOT NULL
        CONSTRAINT asset_meta_status_check CHECK (status IN ('ACTIVE', 'INACTIVE')),
    -- Smallest order quantity in the base asset; Alpaca adjusts it with the price (P2-T09).
    min_order_size     NUMERIC(38, 18) NOT NULL,
    -- Quantity step (Alpaca min_trade_increment).
    qty_increment      NUMERIC(38, 18) NOT NULL,
    -- Price step (Alpaca price_increment).
    price_increment    NUMERIC(38, 18) NOT NULL,
    -- Smallest buy order amount in USD. Not part of Alpaca's assets API; from market-data.yaml
    -- (10 USD, measured in P2-T09).
    min_order_notional NUMERIC(38, 18) NOT NULL,
    created_at         TIMESTAMPTZ    NOT NULL,
    created_by         VARCHAR(64)    NOT NULL,
    -- When the rules last changed.
    updated_at         TIMESTAMPTZ    NOT NULL,
    updated_by         VARCHAR(64)    NOT NULL,
    version            BIGINT         NOT NULL DEFAULT 0
);

-- ShedLock (design.md A.2): a scheduled job runs on one instance at a time.
CREATE TABLE shedlock (
    name       VARCHAR(64)  PRIMARY KEY,
    lock_until TIMESTAMPTZ  NOT NULL,
    locked_at  TIMESTAMPTZ  NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);
