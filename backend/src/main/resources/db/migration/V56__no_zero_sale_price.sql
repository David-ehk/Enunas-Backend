-- "No sale" is NULL only. A legacy 0 got copied into new listings (rejected there) and could not be
-- saved from the edit form. Clear such rows, then keep 0 out for good.
UPDATE listings
SET discount_price = NULL, discount_price_net = NULL
WHERE discount_price <= 0 OR discount_price_net <= 0;

ALTER TABLE listings
    ADD CONSTRAINT listings_discount_price_positive CHECK (discount_price IS NULL OR discount_price > 0),
    ADD CONSTRAINT listings_discount_price_net_positive CHECK (discount_price_net IS NULL OR discount_price_net > 0);
