-- Upsell offer clean-up, after V41 dropped the product_id foreign key (product_id and listing_id are
-- snapshot references, so an offer never blocks deleting a product).

-- Only served the foreign key V41 removed; nothing queries upsell_offer by product.
DROP INDEX idx_upsell_offer_product;

-- eligible always equalled status <> 'NOT_ELIGIBLE'; status is the single source of truth.
ALTER TABLE upsell_offer DROP COLUMN eligible;

-- "Expired" is derived from expires_at when read and is no longer stored.
UPDATE upsell_offer SET status = 'OFFERED' WHERE status = 'EXPIRED';
