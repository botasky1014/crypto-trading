-- Bars (design.md 5.2.1, 6.1; P3-T07). Time-series market data, not business records: no audit columns
-- (decided 2026-12-07, design.md 6.1). Amounts NUMERIC(38,18), times TIMESTAMPTZ (UTC). TimescaleDB lives in
-- schema public, so its functions are schema-qualified.

-- Minute bars from md.bars.1m (live and backfilled); written idempotently (upsert on the primary key).
CREATE TABLE bar_1m (
    symbol      VARCHAR(32)     NOT NULL,
    -- Start of the minute (inclusive).
    start_time  TIMESTAMPTZ     NOT NULL,
    open        NUMERIC(38, 18) NOT NULL,
    high        NUMERIC(38, 18) NOT NULL,
    low         NUMERIC(38, 18) NOT NULL,
    close       NUMERIC(38, 18) NOT NULL,
    volume      NUMERIC(38, 18) NOT NULL,
    vwap        NUMERIC(38, 18),
    trade_count BIGINT,
    PRIMARY KEY (symbol, start_time)
);
SELECT public.create_hypertable('bar_1m', public.by_range('start_time', INTERVAL '7 days'));

-- 5m / 15m / 1h bars aggregated by Kafka Streams from the minute bars (md.bars.agg). The current bar is
-- updated while its window is open, so writes are upserts too. 1d bars: continuous aggregate bar_1d (V4).
CREATE TABLE bar_agg (
    symbol      VARCHAR(32)     NOT NULL,
    timeframe   VARCHAR(8)      NOT NULL
        CONSTRAINT bar_agg_timeframe_check CHECK (timeframe IN ('5m', '15m', '1h')),
    start_time  TIMESTAMPTZ     NOT NULL,
    open        NUMERIC(38, 18) NOT NULL,
    high        NUMERIC(38, 18) NOT NULL,
    low         NUMERIC(38, 18) NOT NULL,
    close       NUMERIC(38, 18) NOT NULL,
    volume      NUMERIC(38, 18) NOT NULL,
    vwap        NUMERIC(38, 18),
    trade_count BIGINT,
    PRIMARY KEY (symbol, timeframe, start_time)
);
SELECT public.create_hypertable('bar_agg', public.by_range('start_time', INTERVAL '30 days'));
