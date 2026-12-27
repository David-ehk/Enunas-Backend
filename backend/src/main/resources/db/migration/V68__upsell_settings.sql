-- The admin's switch for the post-purchase offer. One row; off until an admin turns it on.
CREATE TABLE upsell_settings (
    id      SMALLINT PRIMARY KEY CHECK (id = 1),
    enabled BOOLEAN NOT NULL
);

INSERT INTO upsell_settings (id, enabled) VALUES (1, false);
