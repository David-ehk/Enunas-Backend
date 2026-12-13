-- PAngV §11: a sale is shown against the lowest price of the 30 days before it began.
CREATE TABLE listing_price_history (
    id         BIGSERIAL PRIMARY KEY,
    listing_id BIGINT         NOT NULL REFERENCES listings (id) ON DELETE CASCADE,
    price      NUMERIC(10, 2) NOT NULL,
    on_sale    BOOLEAN        NOT NULL,
    valid_from TIMESTAMP      NOT NULL
);

CREATE INDEX idx_listing_price_history_listing ON listing_price_history (listing_id, valid_from);

ALTER TABLE listings ADD COLUMN reference_price NUMERIC(10, 2);

-- Start the history with what is charged today. Sales already running get no reference price,
-- because the price before them was never recorded, so they show no strikethrough.
INSERT INTO listing_price_history (listing_id, price, on_sale, valid_from)
SELECT id,
       CASE WHEN discount_price > 0 THEN discount_price ELSE price END,
       COALESCE(discount_price > 0 AND discount_price < price, FALSE),
       CURRENT_TIMESTAMP
FROM listings;
