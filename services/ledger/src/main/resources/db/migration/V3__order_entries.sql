-- The entries of one order (P5-T06): a final order's freeze is released only after all its fills are booked,
-- which sums the order's TRADE entries (design.md 5.4.4).
CREATE INDEX ledger_entry_order_idx ON ledger_entry (ref_id) WHERE ref_type = 'ORDER';
