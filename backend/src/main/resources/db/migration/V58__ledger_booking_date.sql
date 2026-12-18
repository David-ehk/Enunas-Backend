-- Accounting day of each ledger entry, in Europe/Berlin.
-- Existing rows: created_at is treated as UTC, like business/report/LedgerFigures.
ALTER TABLE ledger_entries ADD COLUMN booking_date DATE;
UPDATE ledger_entries SET booking_date = ((created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Berlin')::date;
ALTER TABLE ledger_entries ALTER COLUMN booking_date SET NOT NULL;
