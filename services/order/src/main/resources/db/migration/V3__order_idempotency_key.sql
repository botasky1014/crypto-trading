-- P7-T06: the Idempotency-Key of each order on the order itself, so order.events can carry it (a strategy finds the
-- fills of its own signals by it). Orders placed before have theirs in order_idempotency.
ALTER TABLE orders ADD COLUMN idempotency_key UUID;

UPDATE orders o
SET idempotency_key = i.idempotency_key
FROM order_idempotency i
WHERE i.order_id = o.id;
