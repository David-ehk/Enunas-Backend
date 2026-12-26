-- Set while the refund of a whole-order cancellation is on its way or its result is unknown. The
-- decision itself is stored in the existing cancellation_* columns at the same moment.
ALTER TABLE orders ADD COLUMN cancel_claimed_at TIMESTAMP(6);
