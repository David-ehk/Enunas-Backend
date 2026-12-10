-- GPSR product-safety data: brand-level defaults, optional per-product overrides.
ALTER TABLE brand_partners
    ADD COLUMN manufacturer_name       text,
    ADD COLUMN manufacturer_address    text,
    ADD COLUMN manufacturer_email      text,
    ADD COLUMN eu_responsible_name     text,
    ADD COLUMN eu_responsible_address  text,
    ADD COLUMN eu_responsible_email    text,
    ADD COLUMN safety_reminder_sent_at timestamptz;

ALTER TABLE products
    ADD COLUMN manufacturer_name         text,
    ADD COLUMN manufacturer_address      text,
    ADD COLUMN manufacturer_email        text,
    ADD COLUMN eu_responsible_name       text,
    ADD COLUMN eu_responsible_address    text,
    ADD COLUMN eu_responsible_email      text,
    ADD COLUMN safety_information        text,
    ADD COLUMN producer_guarantee_years  integer CHECK (producer_guarantee_years BETWEEN 1 AND 30);
