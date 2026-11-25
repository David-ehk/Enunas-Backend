-- upsell_offer.product_id is a snapshot reference (see UpsellOffer): an offer must never block deleting a product.
ALTER TABLE upsell_offer DROP CONSTRAINT IF EXISTS upsell_offer_product_id_fkey;
