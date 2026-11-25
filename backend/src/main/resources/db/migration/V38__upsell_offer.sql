-- Server-side post-purchase upsell offer: one roll per order, backend-owned deadline and discount.
CREATE TABLE upsell_offer (
    id                BIGSERIAL PRIMARY KEY,
    order_id          BIGINT      NOT NULL UNIQUE REFERENCES orders (id),
    customer_id       BIGINT      NOT NULL REFERENCES users (id),
    eligible          BOOLEAN     NOT NULL,
    product_id        BIGINT      NULL REFERENCES products (id),
    listing_id        BIGINT      NULL,
    percent           SMALLINT    NOT NULL,
    status            VARCHAR(20) NOT NULL,
    created_at        TIMESTAMP   NOT NULL,
    expires_at        TIMESTAMP   NULL,
    redeemed_order_id BIGINT      NULL REFERENCES orders (id)
);

CREATE INDEX idx_upsell_offer_customer ON upsell_offer (customer_id);
CREATE INDEX idx_upsell_offer_product ON upsell_offer (product_id);
CREATE INDEX idx_upsell_offer_redeemed_order ON upsell_offer (redeemed_order_id);

-- The order that redeemed an offer. Its discount lives in the existing discount_amount /
-- platform_discount_amount columns (platform-funded, like an ADMIN code); this marks it as upsell.
ALTER TABLE orders ADD COLUMN upsell_offer_id BIGINT NULL REFERENCES upsell_offer (id);
CREATE INDEX idx_orders_upsell_offer ON orders (upsell_offer_id);

-- Retire the old shared client-side code: it discounted the whole cart and leaked into later orders.
UPDATE discount_codes SET active = false WHERE UPPER(code) = 'UPSELL10';
