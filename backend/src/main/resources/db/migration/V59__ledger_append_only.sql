-- ledger_entries is append-only: rows are never deleted. Corrections are booked as new rows.
-- Only status and moved_to_available may change (releasing a pending balance); every other
-- column, including future ones, is frozen.
CREATE FUNCTION ledger_entries_append_only() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE'
       OR to_jsonb(OLD) - 'status' - 'moved_to_available' IS DISTINCT FROM to_jsonb(NEW) - 'status' - 'moved_to_available' THEN
        RAISE EXCEPTION 'ledger_entries ist append-only: Korrektur als neue Zeile buchen';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER ledger_entries_append_only BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION ledger_entries_append_only();
