-- Accounting day of each ledger entry, in Europe/Berlin.
-- Existing rows: created_at is treated as UTC, like business/report/LedgerFigures.
-- Filled by a column rewrite, not an UPDATE: an UPDATE would re-check chk_ledger_amounts_add_up (V57,
-- NOT VALID) on old rows, and one old row that breaks it would stop the backend from starting.
ALTER TABLE ledger_entries ADD COLUMN booking_date DATE;
ALTER TABLE ledger_entries ALTER COLUMN booking_date TYPE DATE
    USING ((created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Berlin')::date;
ALTER TABLE ledger_entries ALTER COLUMN booking_date SET NOT NULL;
