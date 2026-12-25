# Refund Guard (M2) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development, one fresh agent per task, ponytail level full.

**Goal (owner):** money the admin already returned in Mollie's dashboard is never sent a second time, and a return that was paid back there leaves the open refunds by itself.
**Design:** the alert that exists today is the lock. Before the app sends a refund it asks Mollie (`detect`) and refuses while the order has an open EXTERNAL_REFUND or CHARGEBACK alert. The existing RECORD step also accepts a return that is due, without sending money. The webhook uses the same step by itself when the match is certain. Closing the alert (exists) is the answer "it was for something else".
**Source:** brief-money-m1-m2.md M2, audit-money-b.md B1. Read from backend 4a4017e and website 186d508; LEGAL, BT and JOB change these files first, so find methods by name. Nothing here was run. Copy to docs/superpowers/plans/2026-12-25-refund-guard.md in the first commit. Base path `backend/src/main/java/com/enunas/backend/`; tests only with `W/mvnt.sh <-Dtest value>`.

**Place in the build order:** GUARD 1, GUARD 2 after LEGAL 8 and **directly before LEDGER 1a**. Not after LEDGER 2 or 3: LEDGER's tests refund after an open chargeback, so building the guard later would mean changing committed tests. It needs only `PaymentAlertRecorder.settle` (JOB 1). Withdrawal Task 3 then needs no guard code, because it refunds through `cancelItems`. GUARD-WEB directly after JOB-WEB. No migration, no new endpoint, no new alert type.

## The proposal, point by point
| Point | Result |
|---|---|
| 1 match one return, record it | Kept, with stricter conditions (GUARD 2). The brief's rule would guess wrong when the refund was for a failed item refund, a withdrawn item, or came before the goods |
| 2 not certain: 409, admin decides | Kept. "For this return" = RECORD, "something else" = close the alert. Cut: a flag in the overview; the 409 text is shown in the release dialog |
| 3 open chargeback blocks | Kept: one more value in the same query. After the look the admin closes the alert and can refund, so the owner's decisions in LEDGER stay possible |
| 4 ask Mollie before the claim | Kept for returns and item cancels (so also withdrawals) |
| 5 RELEASE looks for the claimKey | Kept. Item cancels must send the key too; today only returns do |
| Whole-order cancel | Only the database check. Asking Mollie there would see the parallel cancel's own refund and break `concurrentCancels_refundOnceAndOneWins`. It asks for the full payment, and Mollie refuses more than the rest, except up to 25 EUR for some payments (docs.mollie.com/reference/create-refund) |
| Covered by LEDGER or JOB | Not the double refund. LEDGER 2 caps the brand's side only; JOB 1 shows failed refunds |

## Global constraints
- No Mollie call inside a transaction. Check and claim under the order's row lock (`lockFresh`).
- Mollie gives no answer: send nothing. Not certain: change nothing, the alert stays open.
- Recording never calls `refundPayment`. Existing tests stay unchanged; stop and report any that fails.

## Review Focus
- Two item cancels at once must both still answer 200 (`twoCallsThatTogetherEmptyABrand...`): the app's own refund in flight is not "unknown money".
- `lockFresh` clears the session without a flush: claim and finalize in ONE transaction lose the claim unless it is flushed between them.
- The alert is written between the question to Mollie and the claim: the second check under the lock stops it.
- One Mollie refund used for two returns, or for a return and an item: refused.
- The public webhook reaches `recordCertainRefund`: it takes only an order id and trusts only Mollie's answer.
- A dashboard refund that is pending, and one that fails later.

### Task GUARD 1: No refund while money is unclear
**Files:** Modify `payment/ProviderReversal.java`, `MolliePaymentService.java` (`listReversals`), `RefundVerifier.java`, `payment/mock/MockPaymentStore.java`, `MockPaymentService.java`, `payment/alert/PaymentAlertRepository.java`, `PaymentAlertService.java`, `order/ReturnRefundService.java` (`release`, `reconcile`), `OrderItemCancellationService.java` (`cancelItems`, `reconcile`, `refund`), `OrderService.java` (`validateCancellable`). Test: create `order/integration/RefundGuardIntegrationTest.java` (extends `AbstractReturnRefundIntegrationTest`); extend `MolliePaymentServiceHttpTest`.
**Produces:**
```java
public record ProviderReversal(Type type, String reference, BigDecimal amount, String claimKey) {}   // 3-argument constructor stays: claimKey = null
// PaymentAlertService
public void askBeforeRefund(Payment payment);          // no transaction: detect(), any failure = nothing may be sent
public void assertNoUnclearMoney(Long orderId);        // database only: open EXTERNAL_REFUND or CHARGEBACK -> IllegalStateException (409)
// RefundVerifier
public static void assertNoneExists(PaymentProvider provider, String transactionId, String claimKey);
```
**Numbers:** brand A and brand B each sell 2 units of 50.00. One unit of each goes back, so each return is exactly 50.00 and no shipping is refunded. "Sent" = calls of `refundPayment`.
- [ ] Step 1: failing tests.
  - `dashboardRefund_webhookNotHereYet_nothingIsSent`: return A received, 50.00 refunded in Mollie, no webhook. Release A: 409, sent 0, no claim, one open EXTERNAL_REFUND alert of 50.00.
  - `goodwill_blocksUntilTheAlertIsClosed`: 20.00 in Mollie: release A 409, sent 0. Alert closed with a note: release 200, sent once with 50.00 (customer has 70.00). The same for a CHARGEBACK of 50.00: 409, closed, 200.
  - `mollieDoesNotAnswer_nothingIsSent`: `listReversals` throws `PaymentException`: release and item cancel 409, sent 0, no claim. `PaymentRetryLaterException`: 503.
  - `itemCancel_isGuardedToo`: paid, unshipped order, 50.00 in Mollie, cancel one item: 409, sent 0, item active. `wholeOrderCancel_withOpenAlert_is409`: sent 0, order PAID.
  - `alertArrivesAfterTheQuestion_isSeenUnderTheLock`: a stubbed `listReversals` returns an empty list and inserts an alert: 409, sent 0, no claim.
  - `wrongRelease_isRefused`, for a return and for an item cancel: `refundPayment` runs for real and then throws a timeout; claim 10 minutes old. RELEASE: 409, text contains the refund id, claim stays. RECORD with this id: 200, one reversal of -50.00. Mollie silent on RELEASE: 409, claim stays.
  - `ownRefundInFlight_isNoAlert`: webhook inside the stubbed `refundPayment`, after the real call: no alert, release 200.
  - HTTP test: `metadata.claimKey` of a listed refund arrives; missing metadata or text instead of an object gives null; 429 gives `PaymentRetryLaterException`.
- [ ] Step 2: run, expect FAIL. Step 3: implement.
  - `detect` skips a refund whose `claimKey` still stands on a return or an item of the app (one native EXISTS on `returns.refund_claim_key` and `order_items.cancellation_claim_key`). A key without a claim is unknown money: alert.
  - The item cancel sends `Map.of("claimKey", claimKey)` like returns do. The mock keeps the key of `refundPayment`. `addExternalRefund` puts the refund into `refunds` (status REFUNDED) instead of the separate list, so `getRefundStatus` and `setRefundStatus` work for it; `reversals` returns the same as before.
  - `listReversals`: `catch (ClientError e)` with `mapClientError`, as LEDGER 1b planned.
  - `askBeforeRefund` returns at once without `paidAt` or transaction id. 429 passes through, everything else becomes the text below.
  - `release` and `cancelItems`: `askBeforeRefund`, then `claim(...)` and `assertNoUnclearMoney` in the same transaction (throwing rolls the claim back). `validateCancellable`: only `assertNoUnclearMoney`, only when `wasPaid`. Both `reconcile` methods: `assertNoneExists` before RELEASE, outside the transaction; the item service reads the payment through its `stuckClaim`.
- [ ] Step 4: run all `order`, `payment`, `ledger`, `withdrawal` tests, expect PASS. Commit `fix: no refund is sent while money returned in Mollie is unclear`.

Texts (no full stop at the end, the website adds it):
- Unclear money: `Für diese Bestellung ist schon Geld zurückgegangen, das noch nicht geklärt ist. Es wurde nichts erstattet. Bitte zuerst unter „Zahlungswarnungen“ klären`
- No answer: `Mollie konnte nicht geprüft werden. Es wurde nichts geändert und nichts erstattet. Bitte in einigen Minuten erneut versuchen`
- RELEASE: `In Mollie gibt es dazu schon die Erstattung <id>. Bitte diese Erstattung erfassen statt die Freigabe zurückzunehmen`

### Task GUARD 2: A refund made in Mollie finishes its return
**Files:** Modify `order/ReturnRefundService.java`, `order/OrderItemCancellationService.java` (`finalizeClaim`), `payment/RefundVerifier.java`, `payment/alert/PaymentAlertService.java`, `PaymentAlertRepository.java`, `payment/MollieWebhookController.java` (`checkReversals`). Test: extend `RefundGuardIntegrationTest`.
**Consumes:** `PaymentAlertRecorder.settle(reference, note)` and its `SYSTEM` (JOB 1). **Produces:**
```java
// ReturnRefundService
public void recordCertainRefund(Long orderId);   // webhook; logs, never throws; no @PreAuthorize, like onProviderRefundStatus
private void recordMollieRefund(String returnNumber, String refundId, String by);   // shared by the webhook and RECORD
// PaymentAlertService
public Optional<PaymentAlert> onlyExternalRefund(Long orderId);   // the order's single alert, open, EXTERNAL_REFUND; alerts closed by SYSTEM do not count
public boolean isRefundKnown(String refundId);                    // isRefundKnownToApp
```
- [ ] Step 1: failing tests, numbers as in GUARD 1.
  - `oneReturn_isFinishedByTheWebhook`: only return A, received, then 50.00 in Mollie, webhook twice: return REFUNDED, one reversal of -50.00, not in `GET /admin/refunds?state=DUE`, no open alert, one refund mail, reconciliation clean. Release: 409. Sent 0.
  - `lateWebhook_finishesTheReturn`: release first (409, alert), then the webhook: as above.
  - `postageIncluded_isRecognised`: A with 5.49 claimed postage, 55.49 in Mollie: REFUNDED, `refund_postage_amount` 5.49, reversal -50.00.
  - `twoReturns_nothingIsGuessed`: A and B received, one refund `re_1` of 50.00, webhook: both still due, release of each 409. RECORD A with `re_1`: 200, alert closed. RECORD B with `re_1`: 409, B has no claim. Release B: 200, sent once with 50.00; customer has 100.00, two reversals of -50.00.
  - `twoReturns_twoRefunds`: `re_1` and `re_2` of 50.00: nothing by itself. RECORD A and B: both REFUNDED, no open alert, sent 0.
  - `notCertain_changesNothing`, one parameter each, always: return due, one open alert, no reversal: 49.99 in Mollie; the refund was seen before the goods were received; an ITEM_REFUND_FAILED alert on the order; another claim in flight; a second return of 50.00 only APPROVED; an item with `not_shipped_confirmed_at` that is not cancelled.
  - `pending_thenDone_orFailed`: the dashboard refund is PROCESSING: return PENDING, one reversal. REFUNDED plus webhook: finished. FAILED plus webhook instead: return FAILED, still one reversal, "resend" sends 50.00 once.
  - `failedReturnRefund_repaidInMollie`: A's own refund FAILED, then 50.00 in Mollie, webhook: REFUNDED, still one reversal, sent only the first time.
  - `mollieSilentWhileRecording`: `getRefundStatus` throws: webhook 200, alert open, no claim; the next webhook finishes it.
  - `recordOfAWrongAmount_leavesNoClaim`: RECORD A with a refund of 20.00: 409, no claim, alert open. `twoWebhooksAtOnce_bookOnce`: 20 rounds: one reversal; a 500 is repaired by the next call.
- [ ] Step 2: run, expect FAIL. Step 3: implement.
  - `RefundVerifier.verify` takes the accepted amounts (`Collection<BigDecimal>`) and returns Mollie's amount.
  - `recordMollieRefund`: read `preview` in a short transaction; verify against `total` and, when postage is claimed, `total + postageClaimed`; then ONE transaction: `claim(...)`, 409 unless the claim's total equals Mollie's amount, `returnOrderRepository.flush()`, `finalizeRefund`; then `settleNow`. `claim` takes the name as text instead of `User`; the webhook passes `system`. A FAILED return goes through the resend branch, so it books no second reversal.
  - `reconcile` with RECORD: a claim in flight goes the old way (stuck after 5 minutes); every other return goes to `recordMollieRefund`. `claim` already refuses released returns and goods that are not confirmed.
  - `finalizeRefund` and `finalizeClaim`: `isRefundKnown` replaces `isRefundAlreadyRecorded` (it includes the ledger; after LEDGER 2 a capped refund may have no ledger row). Both close the alert in the same transaction: `settle(refundId, "Zugeordnet: Retoure <Nummer>")` or `"Zugeordnet: Artikelstorno"`.
  - `recordCertainRefund`, called in `checkReversals` after `detect` (read the order id before): certain only if ALL hold: `onlyExternalRefund` is present; no return or item claim is in flight; no item with `notShippedConfirmedAt` is uncancelled; among all returns that are unclaimed or FAILED exactly one has this amount (with or without postage); it is RECEIVED and the alert's `detectedAt` is after its `receivedAt`.
- [ ] Step 4: run all `order`, `payment`, `ledger`, `withdrawal`, `customer` tests, expect PASS. Commit `feat: a refund made in Mollie finishes its return`. Then reviewer and test check (money).

### Task GUARD-WEB (website, after JOB-WEB; deploy after the backend)
**Files:** Modify `app/(dashboard)/dashboard/admin/_components/Refunds.tsx`, `PaymentAlerts.tsx`, `lib/api/modules/paymentAlertsApi.ts`. Test: create `Refunds.test.tsx`; extend `PaymentAlerts.test.tsx`, `paymentAlertsApi.test.ts`. An old assertion may change only where it quotes a text replaced here.
- [ ] Failing tests, then code:
  - Tabs "Fällig" and "Fehlgeschlagen": second button `Schon in Mollie erstattet` (only when `total` is known). It opens the existing `ReconcileDialog` with RECORD fixed and no radio buttons, calls `reconcileRefund(returnNumber, 'RECORD', id)` and reloads the list. A 409 shows the server's text.
  - Dialog text: `Nur eintragen, wenn diese Erstattung in Mollie für genau diese Retoure war. Es wird kein Geld gesendet. Die ID (re_…) steht unter „Zahlungswarnungen“ als Mollie-Referenz.`
  - EXTERNAL_REFUND: `In Mollie wurde Geld erstattet, das keiner Retoure sicher zugeordnet werden konnte. Weitere Erstattungen dieser Bestellung sind gesperrt. War es für eine Retoure: unter „Erstattungen“ dort „Schon in Mollie erstattet“ wählen. War es für etwas anderes: hier als erledigt markieren.`
  - CHARGEBACK, added at the end: `Weitere Erstattungen dieser Bestellung sind gesperrt, bis diese Warnung erledigt ist.`
  - Close form of these two types, instead of "Bucht kein Geld um — schließt nur die Warnung.": `Danach kann für diese Bestellung wieder Geld gesendet werden. Nur schließen, wenn der Kunde nichts doppelt bekommt.`
- [ ] `pnpm run test:run <files>`, `pnpm run build`, look on localhost. Commit `feat: the admin assigns a refund made in Mollie`.

## Lines to change in other plans (not edited here)
- plan-bank-transfer.md, "Order:" and plan-ledger-gaps.md, "Place in the build order": GUARD 1, 2 between LEGAL 8 and LEDGER 1a; GUARD-WEB after JOB-WEB.
- plan-ledger-gaps.md 1b: `ProviderReversal(type, reference, amount, claimKey, won)`; the `ClientError` catch in `listReversals` exists already.
- plan-ledger-gaps.md tests that refund after a chargeback (`returnAfterAWonChargeback...`, all `chargebackThen...`, `fullChargebackThen...`, `negativeRelease...`): the admin closes the CHARGEBACK alert first. Amounts stay.
- plan-ledger-gaps.md, "Refunds made by hand in Mollie stay flag-only": now "except the certain refund of a return (plan-refund-guard.md)".
- plan-payment-job.md C3 Step 1: also measure `listReversals` before a release and an item cancel. JOB-WEB, row "CHARGEBACK, EXTERNAL_REFUND": GUARD-WEB changes them afterwards.
- task-3-brief.md: one line, "the guard is inside `cancelItems`; add none".

## Cut, and what stays
- No automatic finish on the release click (the webhook or RECORD does it), no database column, no new screen.
- Goodwill of exactly the return's amount, made after the goods arrived, on an order without other alerts counts as the return's refund. The customer gets the refund mail and the return is under "Erstattet".
- A part refund (48.00 for a return of 50.00) cannot finish the return; the order stays blocked. Rule for the admin: in Mollie refund exactly the dashboard's amount.
- An admin who closes the alert by mistake and then releases sends the money again. The new text warns.
- The admin refunds in Mollie in the seconds between our question and our own refund: not covered.
- After the server failed to save a whole-order cancel, the admin must close the alert before trying again.

## Owner decision (does not block the build)
A withdrawn or cancelled item refunded by hand in Mollie is blocked against a second refund, but does not finish by itself, and the brand's balance is not corrected. Recommendation: leave it for launch, with the rule "withdrawals are always refunded with „Erstatten“ in the dashboard".
