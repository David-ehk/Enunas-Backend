-- Set in the same transaction as paid_at while the automatic refund of late money is on its way or its
-- result is unknown. NULL again once the refund is recorded or an alert has handed it to the admin.
ALTER TABLE payments ADD COLUMN refund_claim_key VARCHAR(100);

-- The key of an open whole-order cancellation is stored, not built again in SQL. Claims that are open
-- while this runs get theirs here, otherwise their own refund would be reported as an external one.
ALTER TABLE orders ADD COLUMN cancel_claim_key VARCHAR(100);
UPDATE orders SET cancel_claim_key = 'order-cancel-' || order_number WHERE cancel_claimed_at IS NOT NULL;
