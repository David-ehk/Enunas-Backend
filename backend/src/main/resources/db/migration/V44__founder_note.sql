-- Personal thank-you mail from the founder, the day after a customer's first paid order.
-- One row per buyer: the primary key is what guarantees a customer never gets a second one.
-- A row is created when that order is paid, so nobody who ordered before this shipped gets one.
--   due_at      next time a send may be attempted; pushed back after a failed send
--   expires_at  give-up time, never moved by retries
--   claimed_at  set (and committed) BEFORE the mail leaves, cleared again if sending fails
--   sent_at     set once the mail went out
-- claimed_at set with sent_at NULL means the outcome was not saved (the app stopped mid-send, or a
-- database write failed). It is deliberately not retried: better to miss a thank-you than to send it
-- twice.
-- Kept apart from orders so that sending never touches (or conflicts with) an order row.
-- Deliberately not linked to one order: which order the mail is about is decided when it is sent.
CREATE TABLE founder_notes (
    buyer_id   BIGINT    PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    due_at     TIMESTAMP NOT NULL,
    expires_at TIMESTAMP NOT NULL,
    claimed_at TIMESTAMP,
    sent_at    TIMESTAMP
);
