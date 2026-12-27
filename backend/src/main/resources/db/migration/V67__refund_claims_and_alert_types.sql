-- Set in the same transaction as paid_at while the automatic refund of late money is on its way or its
-- result is unknown. NULL again once the refund is recorded or an alert has handed it to the admin.
ALTER TABLE payments ADD COLUMN refund_claim_key VARCHAR(100);

-- The key of an open whole-order cancellation is stored, not built again in SQL. Claims that are open
-- while this runs get theirs here, otherwise their own refund would be reported as an external one.
ALTER TABLE orders ADD COLUMN cancel_claim_key VARCHAR(100);
UPDATE orders SET cancel_claim_key = 'order-cancel-' || order_number WHERE cancel_claimed_at IS NOT NULL;

-- One type for three cases so far, told apart by the note and by what the reference points at.
UPDATE payment_alerts a SET type = CASE
        WHEN a.booking_note IS NOT NULL THEN 'REFUND_UNCLEAR'
        WHEN EXISTS (SELECT 1 FROM orders o WHERE o.id = a.order_id AND o.refund_transaction_id = a.provider_reference)
          OR EXISTS (SELECT 1 FROM payments p WHERE p.order_id = a.order_id AND p.transaction_id = a.provider_reference)
            THEN 'ORDER_REFUND_FAILED'
        ELSE a.type END
WHERE a.type = 'ITEM_REFUND_FAILED';
