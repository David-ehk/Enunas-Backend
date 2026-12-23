-- The brand's answer "Nicht versendet" to a withdrawal. Set once; the item can never be shipped afterwards.
ALTER TABLE order_items ADD COLUMN not_shipped_confirmed_at TIMESTAMP NULL;
