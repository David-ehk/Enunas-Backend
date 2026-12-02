-- Chargebacks and refunds made outside the app, flagged for an admin. Detection only: nothing here
-- is booked to the ledger. provider_reference (chb_… / re_…) is unique so redelivered webhooks
-- cannot flag the same money twice.
CREATE TABLE payment_alerts (
    id                      BIGSERIAL PRIMARY KEY,
    order_id                BIGINT         NOT NULL REFERENCES orders (id),
    type                    VARCHAR(20)    NOT NULL,
    provider_reference      VARCHAR(100)   NOT NULL,
    amount                  NUMERIC(10, 2) NOT NULL,
    detected_at             TIMESTAMP      NOT NULL,
    resolved_at             TIMESTAMP,
    resolved_by_admin_email VARCHAR(255),
    resolution_note         VARCHAR(500),
    CONSTRAINT uq_payment_alert_reference UNIQUE (provider_reference)
);

CREATE INDEX idx_payment_alerts_order_id ON payment_alerts (order_id);
