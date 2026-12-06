-- Daily bars as a TimescaleDB continuous aggregate of bar_1m (design.md 6.1; P3-T07). Runs outside a
-- transaction (V4__bar_1d.sql.conf): a continuous aggregate cannot be created inside one.
-- Real-time aggregation (materialized_only = false): the current day is computed from bar_1m on read.
-- Days are UTC days. VWAP is weighted by volume over the minutes that have one.
CREATE MATERIALIZED VIEW bar_1d
WITH (timescaledb.continuous, timescaledb.materialized_only = false) AS
SELECT symbol,
       public.time_bucket(INTERVAL '1 day', start_time) AS start_time,
       public.first(open, start_time)                   AS open,
       max(high)                                        AS high,
       min(low)                                         AS low,
       public.last(close, start_time)                   AS close,
       sum(volume)                                      AS volume,
       sum(vwap * volume) FILTER (WHERE vwap IS NOT NULL)
           / NULLIF(sum(volume) FILTER (WHERE vwap IS NOT NULL), 0) AS vwap,
       sum(trade_count)                                 AS trade_count
FROM bar_1m
GROUP BY symbol, public.time_bucket(INTERVAL '1 day', start_time)
WITH NO DATA;

-- Materialize the last three days every 10 minutes (backfilled minutes up to three days back are included).
SELECT public.add_continuous_aggregate_policy('bar_1d',
    start_offset      => INTERVAL '3 days',
    end_offset        => INTERVAL '1 hour',
    schedule_interval => INTERVAL '10 minutes');
