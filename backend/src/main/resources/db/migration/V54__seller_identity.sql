ALTER TABLE brand_partners
    ADD COLUMN seller_type text CHECK (seller_type IN ('INDIVIDUAL', 'ENTITY')),
    ADD COLUMN date_of_birth date,
    ADD COLUMN tax_identification_number text,
    ADD COLUMN business_registration_number text,
    ADD COLUMN vat_id_verified_at timestamptz,
    ADD COLUMN vat_id_verification_result text;
