CREATE TABLE storefront_curation_items (
    section     VARCHAR(40) NOT NULL,
    position    INT         NOT NULL,
    product_id  BIGINT      NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    PRIMARY KEY (section, position),
    UNIQUE (section, product_id)
);
CREATE INDEX idx_storefront_curation_product ON storefront_curation_items (product_id);
