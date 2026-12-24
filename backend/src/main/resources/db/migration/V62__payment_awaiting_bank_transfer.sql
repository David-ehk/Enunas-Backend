-- The customer chose bank transfer at Mollie and the money is not here yet. Follows Mollie's last answer:
-- until it is paid the customer can still switch the method. The mail about it is sent once per order.
ALTER TABLE payments ADD COLUMN awaiting_bank_transfer BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE payments ADD COLUMN bank_transfer_mail_sent BOOLEAN NOT NULL DEFAULT FALSE;
