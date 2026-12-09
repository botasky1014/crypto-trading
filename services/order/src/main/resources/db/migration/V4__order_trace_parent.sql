-- P8-T02: the W3C trace context (traceparent) of the request that created the order. The submission (submit_outbox
-- job), the Alpaca trade updates and the recovery job run later on other threads; they continue this trace, so one
-- trace shows placement, submission, fills and settlement (design.md 9.5). NULL for orders placed before.
ALTER TABLE orders ADD COLUMN trace_parent VARCHAR(55);
