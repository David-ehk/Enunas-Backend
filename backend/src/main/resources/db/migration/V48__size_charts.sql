-- Brand-maintained size charts (values in cm), their attachment to products, and the per-brand
-- daily counter that caps paid AI calls.
CREATE TABLE size_charts (
    id               BIGSERIAL PRIMARY KEY,
    brand_id         BIGINT       NOT NULL REFERENCES brand_partners (id) ON DELETE CASCADE,
    name             VARCHAR(100) NOT NULL,
    gender           VARCHAR(10)  NOT NULL,
    kind             VARCHAR(10)  NOT NULL,
    measurement_type VARCHAR(10)  NOT NULL DEFAULT 'BODY',
    is_default       BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at       TIMESTAMP    NOT NULL,
    updated_at       TIMESTAMP    NOT NULL
);

CREATE INDEX idx_size_charts_brand_id ON size_charts (brand_id);
CREATE UNIQUE INDEX uq_size_chart_default ON size_charts (brand_id, gender, kind) WHERE is_default;

CREATE TABLE size_chart_rows (
    id        BIGSERIAL PRIMARY KEY,
    chart_id  BIGINT      NOT NULL REFERENCES size_charts (id) ON DELETE CASCADE,
    size      VARCHAR(20) NOT NULL,
    position  INT         NOT NULL,
    chest_min NUMERIC(5, 1),
    chest_max NUMERIC(5, 1),
    waist_min NUMERIC(5, 1),
    waist_max NUMERIC(5, 1),
    hips_min  NUMERIC(5, 1),
    hips_max  NUMERIC(5, 1),
    shoulders NUMERIC(5, 1),
    sleeve    NUMERIC(5, 1),
    inseam    NUMERIC(5, 1),
    -- Deferred: replacing a chart's rows inserts the new ones before deleting the old ones.
    CONSTRAINT uq_size_chart_row_size UNIQUE (chart_id, size) DEFERRABLE INITIALLY DEFERRED
);

ALTER TABLE products ADD COLUMN size_chart_id BIGINT REFERENCES size_charts (id);
ALTER TABLE products ADD COLUMN garment_kind VARCHAR(10);
ALTER TABLE products ADD COLUMN fit VARCHAR(12) NOT NULL DEFAULT 'REGULAR';
CREATE INDEX idx_products_size_chart_id ON products (size_chart_id);

CREATE TABLE ai_usage (
    brand_id BIGINT      NOT NULL REFERENCES brand_partners (id) ON DELETE CASCADE,
    feature  VARCHAR(40) NOT NULL,
    used_on  DATE        NOT NULL,
    uses     INT         NOT NULL,
    PRIMARY KEY (brand_id, feature, used_on)
);
