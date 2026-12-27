-- The admin's settings for the post-purchase offer. One row; off until an admin turns it on.
CREATE TABLE upsell_settings (
    id             SMALLINT PRIMARY KEY CHECK (id = 1),
    enabled        BOOLEAN NOT NULL,
    chance_percent SMALLINT NOT NULL CHECK (chance_percent BETWEEN 1 AND 100)
);

INSERT INTO upsell_settings (id, enabled, chance_percent) VALUES (1, false, 20);
