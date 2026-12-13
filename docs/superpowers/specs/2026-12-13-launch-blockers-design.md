# Launch blockers before the first brands: design

Date: 2026-12-13. Status: approved for build by the user ("use specs … fix them with subagents on sonnet after").
Frontend part: see `docs/frontend-handoff-launch-fixes.md`.

## Intent

Brands are about to start selling. Before that, two kinds of failure must be impossible:
a brand being paid money a customer got back (ISS-0040), and compliance checks that look
active but silently do nothing (VAT ID check, ISS-0023/0038). Everything else on the
user's launch list is either already done (product safety and price history: commits
03b9e62 and 1f9a67c; product page legal info: frontend d7baa64 and 4d56407), handled in the
frontend handoff, or a manual step outside the code (AWS bucket policy, RDS backup restore,
uptime check, the real test order).

**Goals:** correct brand balances for every refund path, before and after the 7-day hold;
an explicit, visible failure when the VAT ID check cannot run.
**Non-goals:** linking payouts to ledger rows and correcting the reconciliation rebuild
(ISS-0040 point 4). Only the manual admin "rebuild" button reads that. It gets its own issue.
**Anti-goals:** any change that edits or deletes existing ledger rows (the ledger is
append-only); any change to how money is calculated per item (the snapshot model in
`OrderItem.applyMoneySnapshot` stays the single source of amounts); a schema migration.

---

## Part A: ISS-0040, refunds during the hold

### Today (HEAD)

- Payment and shipping write `ORDER_PAYMENT` / `SHIPPING_REVENUE` rows, `status=PENDING_RELEASE`,
  `payoutEligibleAt = now + holdDays` (7), and credit `BrandEconomics.pendingBalance`.
- Four refund paths write a `REFUND_REVERSAL` row, `status=REVERSED`, `payoutEligibleAt=now`,
  then call `applyBrandDebit`:
  `recordRefund` (order-wide, pro-rata: `reverseProductEntries` + `reverseShippingEntries`),
  `recordReturnReversal` (exact quote), `recordItemCancellationReversal` (exact items),
  `reverseShippingForEmptiedBrand`.
- `applyBrandDebit` always takes from `pendingBalance` first, then `payoutBalance`, then adds
  to `outstandingDebt`.
- The nightly `releasePendingBalances` (02:00) picks only `PENDING_RELEASE` rows past their
  date and moves their **gross** `brandPayout` from pending to payout, with `max(0)` floor
  on pending.

### Bug 1 (the issue): refund inside the hold

Pay 86.99 €, cancel on day 2: pending goes 86.99 → 0. Day 7: the original row is still
`PENDING_RELEASE`, so 86.99 € moves to `payoutBalance`. The floor hides the negative
pending. Reproduced by `RefundDuringHoldReleaseIntegrationTest` (red at HEAD: payout
86.99, expected 0).

### Bug 2 (found while digging): refund after the release takes another order's held money

Order A (100 €) released → payout 100. Order B (50 €) still held → pending 50. A is
refunded in full: `applyBrandDebit` takes 50 from pending (B's money) and 50 from payout.
B's release then subtracts 50 from pending (floored at 0) and adds 50 to payout →
payout 100, true value 50. Same root cause: the debit ignores where the order's money is.

### Approaches considered

1. **Net at release time with a side lookup.** Keep reversals `REVERSED`; at release,
   group originals per order and brand, look up "unconsumed" reversals, subtract, flag
   them consumed. This was the first build. It works, but it adds a second "held" model
   next to the existing one: two new queries, a bulk update, one query per group each night,
   and a mutator on the entity. Rejected by the code-quality review.
2. **The reversal joins the hold (chosen).** A reversal written while the order's revenue
   is still held is itself a `PENDING_RELEASE` row with the originals' `payoutEligibleAt`.
   The existing release query picks it up on the same night, the existing per-brand sum
   nets it (its `brandPayout` is negative), and `markAsAvailable` marks it `AVAILABLE`.
   The release job does not change.
3. **Shrink or mark the originals.** Rejected: it edits ledger rows (anti-goal) and loses
   the audit trail.

### Design (approach 2)

One private method in `LedgerService` saves every reversal and debits the right balance.
All four refund paths call it instead of `ledgerRepository.save(...)` + `applyBrandDebit(...)`:

- Find `heldUntil` = the latest `payoutEligibleAt` of this order's and brand's
  `ORDER_PAYMENT`/`SHIPPING_REVENUE` rows that are `PENDING_RELEASE` and not
  `movedToAvailable`. That is one new repository query returning `Optional<LocalDateTime>`
  (JPQL `MAX`).
  - **Held (present):** the reversal gets `status=PENDING_RELEASE`,
    `payoutEligibleAt=heldUntil`, and the debit comes from `pendingBalance`.
    Fallback if pending is too low: payout, then debt, as today.
  - **Not held (empty):** the reversal keeps `status=REVERSED`, `payoutEligibleAt=now`, and
    the debit skips `pendingBalance` and comes from `payoutBalance`, then `outstandingDebt`.
- Why the **latest** date: the reversal must never be released before the money it
  reverses, or `payoutBalance` would briefly carry a negative amount. Product and shipping
  rows are written milliseconds apart, so in practice all rows release the same night.
- How the status and date get onto the reversal: the builder's choice. The entity has no
  setters. Either set them on the builder before `build()` (preferred: no new mutator),
  or add one package-private method. Do not add a general setter.
- `releasePendingBalances` stays as at HEAD. Leave the `max(0)` floor, but log a WARN when
  it actually clips, because with correct netting that now means something is wrong.

### Effects checked (and why they are safe)

- **Ledger `status` is read only in `LedgerRepository`.** Reports (`LedgerFigures`,
  settlement, §22f) read by `entry_type`, not status. So a reversal with status
  `PENDING_RELEASE`/`AVAILABLE` does not change any report.
- `findActivePaymentEntriesByOrderAndBrand` / `findActiveShippingEntriesByOrderAndBrand`
  filter `entryType` to originals, so the reversal's status doesn't matter there.
- **Drift check** (`ReconciliationService.buildReport`) sums by `entryType` and is
  unaffected. The **rebuild** sums by status. With this change, pending and available
  become net of held refunds, which is more correct.
- **Payout split** (`PayoutService`): `sumAvailableProductForBrand` already includes
  `REFUND_REVERSAL` with `AVAILABLE`, so released product refunds now reduce the product
  side as that query intended. Known leftover: a released *shipping* reversal is counted as
  product. This affects only the split between the two transfer rows, not the total.
  Follow-up issue, not this change.
- **Concurrency:** `BrandEconomics` has `@Version`. A refund racing the 02:00 release makes
  one of them fail and roll back. The release is retried the next night, and the refund
  path's existing error handling applies. No extra locking.
- **Existing data:** no real orders yet (confirmed 2026-12-10). Before deploying, run the
  check query in "Deploy steps" to confirm there are no held legacy reversals.

### Tests (test-first)

Integration (`RefundDuringHoldReleaseIntegrationTest`; Testcontainers, profiles test+mock-payments):
1. Brand fully cancelled during the hold, then release → payout 0, pending 0, debt 0, drift clean. *(exists)*
2. One item cancelled during the hold, then release → payout = ledger net for that order and brand. *(exists)*
3. Cancelled after release, second release run → payout = ledger net, pending 0. *(exists)*
4. **New:** whole-order admin cancel (`recordRefund` path, its only caller,
   `OrderService` admin cancel) during the hold, then release → payout 0 for both brands, drift clean.
5. **New (bug 2):** two orders for the same brand. Order A is released, order B is still
   held; a full refund of A; then B released → pending of B untouched by A's refund, final
   payout = ledger net of both, drift clean.
6. **New:** a return refund (`recordReturnReversal` path) during the hold, then release →
   payout = ledger net. Reuse the helpers in `ReturnRefundReleaseIntegrationTest`.

Unit (`LedgerService*Test`, Mockito): the three tests that broke under the first build
(`LedgerServiceSnapshotTest`, `LedgerServiceReturnReversalTest`, `LedgerServiceRefundSplitTest`)
stub the new query to "held", so their pending-debit expectations hold. Add one unit test
for the not-held path: pending untouched, payout debited, rest to debt.

### Undo the first build

Remove `existsHeldRevenue`, `findUnreleasedReversals`, `markReversalsReleased`
(`LedgerRepository`), `markMovedToAvailable` (`LedgerEntry`), and the grouping in
`releasePendingBalances`. Keep the shared save-and-debit method (renamed if useful) and the
`RefundDuringHoldReleaseIntegrationTest`.

---

## Part B: the VAT ID check must not skip silently

### Today
- `VatIdVerificationService.verify` returns without doing anything when `app.tax.own-vat-id`
  (`ENUNAS_VAT_ID`) or the brand's VAT ID is blank. `tryVerify` is used on approval and
  on brand edits. `verify` is behind the admin's explicit `POST /admin/brands/{id}/verify-vat-id`.
- `.github/workflows/deploy.yml` does not pass `ENUNAS_VAT_ID` to the container at all, so in
  production the check never runs.

### Design
1. `deploy.yml`: add `-e ENUNAS_VAT_ID="${{ secrets.ENUNAS_VAT_ID }}"` to `docker run`.
   The user creates the GitHub secret.
2. The explicit admin `verify` with a blank own VAT ID → `409` with a German message
   naming the missing setting. With a blank brand VAT ID → `409` "Brand hat keine USt-IdNr.".
   `tryVerify` keeps skipping (approval must never be blocked).
3. One WARN at startup when the own VAT ID is blank (constructor), so the logs show it.

Tests: `VatIdVerificationServiceTest`: explicit verify with a blank own ID throws 409 and
sends nothing; `tryVerify` with a blank own ID does not throw.

---

## Deploy steps (user, outside the code)

- **GitHub secret `ENUNAS_VAT_ID`** = Enunas' own USt-IdNr.
- **Before deploying Part A**, on production: there must be no held legacy reversals.
  ```sql
  SELECT r.id, r.order_id, r.brand_partner_id FROM ledger_entries r
  WHERE r.entry_type = 'REFUND_REVERSAL' AND r.status = 'REVERSED'
    AND EXISTS (SELECT 1 FROM ledger_entries o WHERE o.order_id = r.order_id
                AND o.brand_partner_id = r.brand_partner_id AND o.status = 'PENDING_RELEASE'
                AND o.entry_type IN ('ORDER_PAYMENT','SHIPPING_REVENUE'));
  ```
  Expected: no rows. Any row means that brand's next release is too high. Fix it by hand
  with an admin, before 02:00.
- **The rest of ISS-0038** (image bucket policy, `POST /admin/media/reprocess`, RDS restore
  test, uptime check on `/actuator/health`) stays manual.

## Left to the builder
Method names, whether the status and date are set on the builder or via one package-private
method, and the exact German wording of the 409 messages.
