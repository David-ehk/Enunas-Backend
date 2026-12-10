-- ReturnReason.WITHDRAWAL (Widerruf). The inline CHECK from the baseline is auto-named returns_reason_check.
ALTER TABLE returns DROP CONSTRAINT IF EXISTS returns_reason_check;
ALTER TABLE returns ADD CONSTRAINT returns_reason_check CHECK (reason IN
    ('WRONG_SIZE','WRONG_COLOR','DAMAGED','DEFECTIVE','NOT_AS_DESCRIBED','NO_LONGER_WANTED','OTHER','WITHDRAWAL'));

-- Widerruf declarations (§ 356a BGB): the legal record of what the customer declared and when.
CREATE TABLE withdrawal_declaration (
    id          BIGSERIAL PRIMARY KEY,
    order_id    BIGINT      NOT NULL REFERENCES orders (id),
    email       TEXT        NOT NULL,
    received_at TIMESTAMPTZ NOT NULL,
    ip_hash     TEXT        NOT NULL,
    note        TEXT
);
CREATE INDEX idx_withdrawal_declaration_order ON withdrawal_declaration (order_id);

-- UNIQUE order_item_id = the DB guard behind ALREADY_WITHDRAWN: an item can be declared only once.
CREATE TABLE withdrawal_declaration_item (
    declaration_id BIGINT NOT NULL REFERENCES withdrawal_declaration (id),
    order_item_id  BIGINT NOT NULL UNIQUE REFERENCES order_items (id),
    PRIMARY KEY (declaration_id, order_item_id)
);
