-- Customer's own return shipment (carrier, tracking, postage for faulty goods).
-- See docs/superpowers/specs/2026-12-04-return-shipment-postage-handoff.md
ALTER TABLE returns
    ADD COLUMN customer_carrier varchar(64),
    ADD COLUMN customer_tracking_number varchar(64),
    ADD COLUMN customer_postage_cost numeric(10,2),
    ADD COLUMN customer_shipment_at timestamp(6),
    ADD COLUMN refund_postage_amount numeric(10,2);
