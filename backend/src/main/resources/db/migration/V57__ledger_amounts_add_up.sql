-- ISS-0041: the small version of "debit equals credit". A row without a net split (pre-V5 rows,
-- payout transfers) is exempt. NOT VALID: existing rows are not scanned, but any later insert or
-- update is checked, so see the pre-deploy query in docs/handoff-2026-12-13-launch-blockers.md.
ALTER TABLE ledger_entries
    ADD CONSTRAINT chk_ledger_amounts_add_up
    CHECK (commission_net IS NULL
        OR total_amount = commission_net + COALESCE(commission_vat, 0) + brand_payout)
    NOT VALID;
