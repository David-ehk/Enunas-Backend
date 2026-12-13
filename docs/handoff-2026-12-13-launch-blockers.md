# Session handoff: launch blockers (2026-12-13)

Read this first in the next session. Nothing from this session is committed: the user stages
and commits themselves, so never `git add` or commit on their behalf.

## Follow-up session (later on 2026-12-13): read this before the sections below
- The reversal refactor **is in place** (its report was never written). The full backend suite was run again with everything below.
- **Added, uncommitted:**
  - ISS-0041: `DriftAlertJob` (02:30, mails the admin on drift) and `V57__ledger_amounts_add_up.sql`.
  - ISS-0042: `euBrand` on settlement rows and brand responses; frontend tax screens reworked; VAT ID required for EU brands at registration.
  - ISS-0050: `product_view`, `begin_checkout`, `purchase` events; PostHog now starts at import; privacy text lists five events.
  - `.claude/settings.local.json` added to `.gitignore` (still tracked until you run `git rm --cached .claude/settings.local.json`).
  - Frontend `CLAUDE.md`: frontend sessions now update vault issues.
- **Extra check before deploying (V57),** on production; expected: no rows. A row here would block that row's next update:
  ```sql
  SELECT id FROM ledger_entries WHERE commission_net IS NOT NULL
    AND total_amount <> commission_net + COALESCE(commission_vat, 0) + brand_payout;
  ```

## Where things stand

| Work | State | Evidence |
|---|---|---|
| ISS-0040 refunds during the payout hold (backend) | built, reviewed, uncommitted | full suite 1259/1259 green before the last refactor |
| Payout split counts shipping refunds as shipping (backend) | built, reviewed, uncommitted | `LedgerRepositoryAccountingAggregateTest` |
| VAT ID check refuses instead of skipping; deploy passes `ENUNAS_VAT_ID` | built, reviewed, uncommitted | `VatIdVerificationServiceTest` |
| Newsletter forms hidden, privacy text corrected (frontend `C:\dev\enunas`) | built, reviewed, uncommitted | `ComingSoonNewsletter.test.tsx` |
| Fake settlement data removed (frontend) | built, reviewed, uncommitted | `Settlements.test.tsx`, `npm run build` ok |
| **Reversal-module refactor** (architecture review decision, see below) | done, uncommitted | ledger and refund suites 142/142; payment and shipping builders checked identical to HEAD; report at `.superpowers/sdd/2026-12-13-launch-blockers/deepening-report.md` |

### First thing to do
1. Run the full backend suite once: `cd backend && ./mvnw -B test` (Docker needed, about 15 minutes). Expect 1260 or more tests, 0 failures. It last ran in full before the refactor.
   - **A possible flaky test:** during the refactor, one run had 3 HTTP 500s on order creation in `AdminItemCancellationIntegrationTest` and `ReturnRefundReleaseIntegrationTest`. They passed on rerun.
   - **If it repeats:** debug it rather than rerunning until it passes, and file it in the vault.
2. Then tell the user it is ready to commit. Suggested split:
   - Backend: ledger fix plus tests; VAT ID plus `deploy.yml`; `CONTEXT.md`; docs.
   - Frontend: newsletter; settlements.
   - The frontend also has **another session's uncommitted files** (`ProductDetails.tsx`, `Settings.tsx`, `Settings.test.tsx`, `lib/shippingNote*`, `lib/productEdit*`, `types/api.ts`, admin `Products.tsx`). They are not ours, so don't stage them with ours.

### The refactor that was in flight
`LedgerService.saveReversal(Order order, Long brandId, LedgerEntryBuilder b)` now sets every field a
reversal always has:
- `orderId`, `brandPartnerId`, `currency`, `entryType=REFUND_REVERSAL`, `movedToAvailable=false`
- status and date from the hold lookup

It saves once and debits from the saved row. The four callers pass only what differs. Behaviour
is unchanged. In the same run:
- a comment at `shippingRef()` naming the 3 queries that depend on the `:SHIPPING` suffix
- `VatIdVerificationService` has a single `enabled` field
- a "remove after first deploy" comment on the legacy-key cleanup in `Settlements.tsx`

## The ISS-0040 design in one paragraph
- **During the hold:** a refund reversal written while the order's revenue for that brand is still held becomes a `PENDING_RELEASE` row. It gets the originals' (latest) `payoutEligibleAt`, so the unchanged nightly `releasePendingBalances` nets it. The debit comes from `pendingBalance`.
- **After the release:** the reversal is `REVERSED`, and the debit comes from `payoutBalance`, then `outstandingDebt`. It never comes from other orders' pending money.

Full reasoning, rejected approaches and checked side effects are in `docs/superpowers/specs/2026-12-13-launch-blockers-design.md`. Terms are in `CONTEXT.md` → "Money".

## Steps only the user can do (before or at deploy)
1. Create the GitHub secret `ENUNAS_VAT_ID` (Enunas' USt-IdNr.).
2. Before deploying the ledger change, run the SQL check in the spec's "Deploy steps" on production. It should return no rows.
3. Do the manual AWS part of ISS-0038:
   - bucket policy, and `POST /admin/media/reprocess` once
   - an RDS restore test
   - an uptime check on `/actuator/health`
4. **The real test order** (pay, cancel, return, refund) on the deployed site. Afterwards check `GET /admin/reconciliation`, which should show no drift. This is the natural next session.

## Vault (already updated this session)
- **State notes, open until commit and deploy:** ISS-0040, ISS-0002, ISS-0038, ISS-0043, ISS-0044.
- **New issues:**
  - ISS-0052: payouts are not linked to ledger rows; don't press "rebuild"; the `:SHIPPING` suffix to be replaced by an explicit type later.
  - ISS-0053: the settled-settlements list lives only in the admin's browser.
- **When deployed and verified:** resolve ISS-0040 and the before-launch part of ISS-0002 following `docs/agents/issue-tracker.md`.

## Decisions made for the user (may be revisited)
- **Scope:** linking payouts to ledger rows is out of scope (ISS-0052).
- **Settlements screen:**
  - The settled tab keeps a browser-only archive of real settles, with a note.
  - The commission trend chart is removed.
  - "YTD Provision" was replaced by "Ausgezahlt gesamt", using backend totals.
- **Deferred:** an explicit shipping-reversal type, which needs a migration (see ISS-0052).
- **Accepted edge case:** product and shipping originals are written milliseconds apart, so in theory a nightly release could fall between them. Accepted; a WARN is logged if the pending floor ever clips.
- **Reviewers:** all ran on Sonnet, at the user's request.

## Pointers
- Plan: `docs/superpowers/plans/2026-12-13-launch-blockers.md`
- Frontend handoff: `docs/frontend-handoff-launch-fixes.md`
- Ledger with every ruling: `.superpowers/sdd/2026-12-13-launch-blockers/progress.md` (git-ignored; delete the folder after the commit)
- Architecture report: `C:\Users\david\AppData\Local\Temp\architecture-review-202612132239.html`
