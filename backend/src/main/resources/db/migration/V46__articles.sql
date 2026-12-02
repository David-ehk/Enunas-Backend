-- Admin-authored blog articles (brand stories + general guides) for SEO / AI-search visibility.
-- status DRAFT|PUBLISHED. first_published_at is set once and never cleared: it locks the slug, because
-- a published URL must never change. Timestamps are UTC.
-- article_faqs / article_brands / article_products are ordered lists (position = list order).
CREATE TABLE articles (
    id                 BIGSERIAL    PRIMARY KEY,
    slug               VARCHAR(160) NOT NULL UNIQUE,
    title              VARCHAR(200) NOT NULL,
    summary            VARCHAR(500) NOT NULL DEFAULT '',
    body_markdown      TEXT         NOT NULL DEFAULT '',
    cover_storage_key  VARCHAR(512),
    cover_alt          VARCHAR(300),
    meta_title         VARCHAR(70),
    meta_description   VARCHAR(160),
    author_name        VARCHAR(120) NOT NULL DEFAULT 'Enunas Redaktion',
    status             VARCHAR(20)  NOT NULL,
    first_published_at TIMESTAMP,
    published_at       TIMESTAMP,
    updated_at         TIMESTAMP    NOT NULL,
    created_at         TIMESTAMP    NOT NULL
);
CREATE INDEX idx_articles_status_published_at ON articles (status, published_at DESC);

CREATE TABLE article_faqs (
    article_id BIGINT       NOT NULL REFERENCES articles (id) ON DELETE CASCADE,
    position   INT          NOT NULL,
    question   VARCHAR(300) NOT NULL,
    answer     TEXT         NOT NULL,
    PRIMARY KEY (article_id, position)
);

CREATE TABLE article_brands (
    article_id       BIGINT NOT NULL REFERENCES articles (id) ON DELETE CASCADE,
    position         INT    NOT NULL,
    brand_partner_id BIGINT NOT NULL REFERENCES brand_partners (id) ON DELETE CASCADE,
    PRIMARY KEY (article_id, position),
    UNIQUE (article_id, brand_partner_id)
);
CREATE INDEX idx_article_brands_brand ON article_brands (brand_partner_id);

CREATE TABLE article_products (
    article_id BIGINT NOT NULL REFERENCES articles (id) ON DELETE CASCADE,
    position   INT    NOT NULL,
    product_id BIGINT NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    PRIMARY KEY (article_id, position),
    UNIQUE (article_id, product_id)
);
CREATE INDEX idx_article_products_product ON article_products (product_id);
