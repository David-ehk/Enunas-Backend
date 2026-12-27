# Refund Core Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans (the user's standing choice, do not ask). Steps use checkbox (`- [ ]`) syntax. The `ponytail` skill governs the shape of the code. **No git add/commit/push, no deploy.**

**Goal:** One refund process, a stored claim for the automatic refund, and `OrderService` split into sensible classes, with no lost logic.

**Architecture:** `RefundExecutor` (package `payment`) is the only caller of `PaymentProvider.refundPayment` and answers with a sealed result. `RefundGuard` (package `order`) asks Mollie first and later, under the order lock, works out the limit itself. Each kind of refund keeps its own claim, finalize and release. There is no generic claim framework.

**Tech Stack:** Java 21, Spring Boot 4.1.3, JPA, Flyway, PostgreSQL 16 (Testcontainers), JUnit, Mockito.

**Spec:** `docs/superpowers/plans/2026-12-27-refund-core-handoff.md`. Read it with this plan; its "What must survive" list applies to every task.

## State on 2026-12-27 (end of session 2) - start here
- Done and green: Task 0, 1, 2. Task 3 is half done. Nothing is committed; all changes are in the working tree.
- **Next step:** Task 3, the two callers left in `OrderService`: `refundCancellation` (RetryLater is handled like
  Rejected: 400, claim released) and `sendAutomaticRefund`. Both still call `paymentProvider.refundPayment` with their own
  catch blocks. Copy the `switch` from `OrderItemCancellationService.refund`. Then the grep of Task 3, then Task 4 to 8.
- The three age checks and the RECORD / RELEASE checks already use `RefundClaims.isStuck`, `RefundVerifier.requireRefundId`
  and `RefundVerifier.check` in all three services.
- Last full suite: the baseline below. Since then only the refund tests of each task ran, so run the full suite after Task 3.
- V67 holds the parts of Task 1 and 2. The alert rows (Task 5) go into the same file; extend `RefundClaimMigrationTest`.
- Ledger with rulings, a patch after each task and the helpers: `.superpowers/sdd/2026-12-26-refund-core-implementation/`
  (git-ignored). `t.sh '<Tests>' a` copies the backend and runs tests, `p.sh '<group 1>' '<group 2>'` runs two groups at the
  same time, `ed.py` does exact replacements in CRLF files. `t.sh` and `p.sh` contain the scratchpad path of session 2: change it first.
- Edited tests so far: `refundNeverRecorded_isOneAlertAfterTenMinutes` became `refundNeverRecorded_isRecordedByALaterWebhook`
  (Decision 3); `lostAnswer_keepsTheClaim_untilTheRefundIsRecorded` also checks the stored key. Everything else is new.
- The vault is not updated yet (Task 8): ISS-0085 is fixed in code, not deployed.

## State on 2026-12-26 (end of session 1)
- Step 0: all main classes and most of the tests listed in the handoff were read. **No production or test code has been changed.** See "Baseline" at the end for the test run.
- The website was checked read-only at `origin/main` 3c04d53 in `C:\dev\enunas` (the local `main` there is 214 commits behind, do not read the working copy).

## Global Constraints
- API paths, JSON fields, HTTP codes and German messages stay the same. The English messages of the admin calls stay the same too.
- Never edit V1 to V66. New migration: V67; check the number again before finishing.
- A test changes only where a class moved or an allowed change says so. Every such edit is listed in the final report.
- Known and left open: ISS-0072, 0074, 0075, 0080, 0081, 0082, 0084. The cancel race still writes no ledger row.

## How to run tests
- OneDrive locks `target`, so run on a copy: tar `backend` without `target` to a scratchpad folder, then
  `MAVEN_OPTS=-Xmx384m ./mvnw -o -q test "-DargLine=-Duser.timezone=UTC -Xmx1g"` there. No `clean`.
- Split the suite into independent groups with `-Dtest=...`, one copy of the folder per group, started at the same time. Measure free memory first: the computer has 16 GB and Docker takes up to 7.6 GB of it. Every test class must be in exactly one group: compare the list of `*Test.java` files with the reports.

## Decisions
Grilled with the user on 2026-12-26, confirmed on 2026-12-27 ("all as recommended"). Changed against the first version: 3 and 5. Added: 7.

1. **Late refund claim:** one new column `payments.refund_claim_key` (`late-refund-<order number>`), set in the same transaction as `paidAt`. The age of the claim is `paidAt`, so there is no second column. The key becomes NULL when the refund is recorded or handed to the admin with an alert.
2. **A repeated webhook with an open late claim:** `detect` runs first (a chargeback is flagged at once). Younger than 5 minutes: throw, the webhook answers 500, and Mollie sends it again. This also covers a server that died *before* the Mollie call, which is the gap in ISS-0085. Older: look for our key at Mollie. Found: record it. Not found: one "unclear" alert, the admin refunds by hand. No second refund call is ever made (sending again with the same key was considered and refused).
3. **A stuck late refund that is found at Mollie is recorded silently, without an alert.** The text of EXTERNAL_REFUND (leave open, hold back the payout, inform the developer) would be wrong for our own refund. An open late claim therefore always counts as "known" in `isRefundKnownToApp`, without a time parameter. The user allowed the edit of `refundNeverRecorded_isOneAlertAfterTenMinutes`: it now expects a recorded refund and no alert.
4. **Alert types:** `ITEM_REFUND_FAILED`, `ORDER_REFUND_FAILED`, `REFUND_UNCLEAR` in Java and in the database (VARCHAR(20) is enough). The JSON keeps `ITEM_REFUND_FAILED` for all three, because the website picks its text and the unclear note by that value. V67 converts old rows. Consequence, accepted: after V67 the old version cannot list alerts of a new type. A rollback is a new deploy anyway (only the image tag `latest` exists); it needs `UPDATE payment_alerts SET type = 'ITEM_REFUND_FAILED' WHERE type IN ('ORDER_REFUND_FAILED','REFUND_UNCLEAR')` and the V67 file must stay in the repo. Put this in the report.
5. **Rate limit in the whole-order cancel stays 400**, claim released; allowed change 2 is dropped. With 503 the website would say that cancel and refund may already have happened, which is false. The 400 text ("wurde NICHT storniert") is right.
6. **Mail block:** a static helper outside `EmailService`, because the tests replace `EmailService` with a mock. Log lines stay byte for byte. `FounderNoteService`, `EmailService.retry` and the monthly payout mail stay as they are. Last step.
7. **Only a repeated webhook settles a stuck late claim, no scheduled job.** Accepted gap: the expiry job or the customer's status check confirms a sold-out order, the server dies right then, and no webhook ever follows. Write it into ISS-0085.

## Files
| File | Content |
|---|---|
| Create `payment/RefundExecutor.java` | the only refund call, sealed `Result` |
| Create `payment/RefundClaims.java` | `STUCK_AFTER` (5 min), `isStuck(claimedAt, now)` |
| Modify `payment/RefundVerifier.java` | one entry for RECORD / RELEASE |
| Create `order/RefundGuard.java` | ask first, limit under the lock |
| Create `order/OrderDtoMapper.java` | `OrderRelations`, `loadRelations`, `toDto`, `toBrandScopedDto`, `withPaymentId`, `forCustomer` |
| Create `order/OrderCancellationService.java` | whole order: cancel and reconcile |
| Create `order/PaymentConfirmationService.java` | webhook, late money, late claim |
| Create `order/ReturnService.java` | ISS-0064, also `syncOrderStatus`, `lockedReturn`, `openWithdrawalReturns` |
| Create `order/ShipmentService.java` | brand shipping, `bulkMarkAllBrandsShipped` |
| Create `order/OrderFulfilment.java` | value object: withdrawn / shipped / still to ship |
| Create `user/BestEffortMail.java` | static catch and log |
| Create `db/migration/V67__refund_claims_and_alert_types.sql` | see Task 1, 2 and 5 |

Allowed directions: controllers -> services; `OrderService` -> `ReturnService`, `ShipmentService`; `OrderItemCancellationService` and `ReturnRefundService` -> `ReturnService`; everything -> mapper, guard, executor. Nothing calls back into `OrderService`.

## Review Focus
1. Server dies after the commit and before the Mollie call: the repeated webhook answers 500, later one alert (Task 1).
2. A whole-order claim opened by the old version is settled after V67, RECORD and RELEASE (Task 2, migration test).
3. A webhook arrives while our own refund is in flight, for all four kinds: no external alert (Tasks 1 and 3).
4. Two repeated webhooks at the same time on a stuck late claim: one alert, no 500 from the unique index (Task 1).
5. Alerts written before V67 still show the unclear note on the website (Task 5, DTO test).

---

### Task 0: Coverage list
- [x] Get a complete green baseline (see "Baseline").
- [x] Add `docs/superpowers/plans/2026-12-26-refund-core-coverage.md`: one row per point in "What must survive" with the test that covers it.
- [x] Write the missing tests first, green against the old code. Not found so far, check with grep: `lockFresh` really clears the session; the check order in the limit when several reasons apply (only the open alert before over-payment is covered); RECORD refused for a refund id already in the ledger on a whole-order cancel; a forward-only `syncShipmentStatus` on an escalated order.

### Task 1: Claim for late money (finding 2, ISS-0085)
**Files:** V67, `Payment.java`, `OrderService.java` (:565-755), `PaymentAlertService.java`, `PaymentAlertRepository.java`, `MollieWebhookController.java`; test `LatePaymentAutoRefundIntegrationTest`.

**Produces:** `Payment.refundClaimKey`; `void settleLateRefund(Long orderId)` (moves to `PaymentConfirmationService` in Task 4); `isRefundKnownToApp(refundId, claimKey)` (signature unchanged).

- [x] Failing tests: `serverDiesBeforeTheRefundCall_repeatedWebhook_isOneAlert` (refundPayment throws `Error` without calling the real method; webhook again = 500 and no alert; `paid_at` 11 minutes back; webhook twice = 200, one unclear alert, claim key NULL, `refundPayment` called once) and `serverDiesAfterTheRefund_isRecordedByALaterWebhook` (payment REFUNDED, refund id on the order, note AUTO_REFUNDED).
- [x] V67: `ALTER TABLE payments ADD COLUMN refund_claim_key VARCHAR(100);`
- [x] Set the key in both places that return REFUND_REQUIRED (sold out, already cancelled).
- [x] Clear it in the transaction that records the refund, and in one transaction with the alert (rejected, unclear). Re-check the key under `lockFresh` so that two callers write one alert.
- [x] Repository: add `OR EXISTS (SELECT 1 FROM payments WHERE refund_claim_key = CAST(:claimKey AS varchar))`. Keep it one statement.
- [x] `detect`: remove `notRecordedYet` and the 10 minutes. Keep "already shown as unclear".
- [x] Controller `checkReversals`: `detect`, then `settleLateRefund(orderId)`; an exception answers 500 as today.
- [x] No code reads its state from the note text. All tests of the class green; only `refundNeverRecorded_...` is edited (Decision 3).

### Task 2: `RefundGuard` and the stored key (findings 4 and 7)
**Produces:** `void askMollie(Long orderId)`; `void assertWithinPayment(Order order, Payment payment, BigDecimal newRefund, BigDecimal postage, Long exceptReturnId)`.

- [x] Move `askBeforeRefund`, `assertNoUnclearMoney` and `assertWithinPayment` out of `PaymentAlertService`. The guard loads the claimed returns and calls `PaymentRefundStatus.refundedSoFar` itself.
- [x] Callers: item cancel `newRefund` = 0 (the claim is already on the items); whole order = payment amount; return = its total, with its own id excluded, also on a resend.
- [x] Check order: open cancel claim, open alert, whole order refunded, over payment.
- [x] V67: `orders.cancel_claim_key VARCHAR(100)`, backfill `'order-cancel-' || order_number` where `cancel_claimed_at IS NOT NULL`. `claimCancellation` stores it, release and finalize clear it. The key value never changes, so a retry can never pay twice. The SQL compares the column.
- [x] Migration test (pattern: `ShipmentBackfillReviewMigrationTest`): to V66, an order with an open claim, to V67, key filled.

### Task 3: `RefundExecutor` (finding 1), one caller at a time
**Produces:** `Result send(String paymentId, BigDecimal amount, String description, String claimKey, String idempotencyKey, Map<String, Object> extraMetadata)`; `sealed interface Result { Sent(String refundId); Rejected(PaymentRejectedException cause); RetryLater(PaymentRetryLaterException cause); Unknown(RuntimeException cause) }`.

- [x] Unit test: id = Sent; null or blank id = Unknown; retry-later before rejected; other rejected = Rejected; any other RuntimeException = Unknown; `Error` passes through; `claimKey` is always in the metadata.
- [ ] Callers in this order, the refund tests after each: item cancel, return (`returnNumber` metadata, `-r<n>` key, resend back to FAILED), whole order, late money.
- [ ] Whole order: `RetryLater` is handled like `Rejected` (400, Decision 5). Test `rateLimit_is400_andFreesTheOrder`, green before and after.
- [ ] `RefundClaims.isStuck` replaces the three age checks. `RefundVerifier` gets one method for "RECORD needs an id, then verify / assert none exists"; each service still re-checks its claim under the lock.
- [ ] `grep -rn "refundPayment(" src/main`: one caller, plus the interface and its two implementations.

### Task 4: Split `OrderService` (finding 3), pure moves
- [ ] One class per step: mapper, `ReturnService`, `ShipmentService`, `OrderCancellationService`, `PaymentConfirmationService`. Move the comments too. Compare every moved method with `git show 159ec10:...`.
- [ ] Keep `@Transactional` and `@PreAuthorize` on every entry point. The two deprecated order-scoped calls (`approveReturnByOrder`, `receiveReturnByOrder`) need their own `@Transactional`.
- [ ] Callers to change: `AdminController`, both brand controllers, `OrderController`, `OrderExpiryService`, `MockWebhookController`, `WithdrawalService`, `ReturnRefundService`, `OrderItemCancellationService`. In the tests only the class name changes (`AbstractDiscountIntegrationTest.confirmPaid` and direct calls of `cancelOrder`, `requestWithdrawalReturns`).

### Task 5: Alert types (finding 5)
- [ ] Failing test on the DTO: all three types give `ITEM_REFUND_FAILED` in the JSON, the unclear one keeps its `bookingNote`.
- [ ] V67 for old rows of type ITEM_REFUND_FAILED: `booking_note` not null -> REFUND_UNCLEAR; else the reference is the order's refund id or the payment id -> ORDER_REFUND_FAILED; else unchanged. Cover it in the migration test.
- [ ] `detect`: "shown as unclear" = the order has an alert of type REFUND_UNCLEAR, no longer a lookup by payment id. `detectFailedRefunds` picks the type by comparing with `order.refundTransactionId`.
- [ ] Change the database assertions on `type` in `LatePaymentAutoRefundIntegrationTest` and `WholeOrderCancelClaimIntegrationTest` (allowed change 3). Tests that read the JSON stay unchanged.

### Task 6: `OrderFulfilment` (finding 6)
- [ ] Unit test, then replace the four hand-made derivations: `openWithdrawn(brandId)` (empty once the brand shipped), `leftToShip()`, `withdrawnNotReturned(returnedUnits)`, and the items not withdrawn for `FounderNoteService`.
- [ ] `confirmShipment` needs two instances: the withdrawn items are read BEFORE the shipment is saved, "left to ship" AFTER it.
- [ ] `FounderNoteService` also skips brands with status PROBLEM, not only SHIPPED. Keep that filter there.

### Task 7: Mail block (finding 8)
- [ ] `static void send(Logger log, String type, String reference, Runnable mail)`; `reference` is the finished text, for example `order=ENS-1 return=RET-2`. Unit test for the exact log line.
- [ ] Use it in every listener with this block. Building the text stays inside the Runnable, because a failure there is swallowed today as well. Leave the exceptions named in Decision 6.

### Task 8: Finish
- [ ] Full suite, then `/code-review` on the branch, then fix what is real.
- [ ] Vault: update ISS-0085 and ISS-0064 (they stay open until the deploy, with their state). Read the vault's `Issues.md` "How it works" first.
- [ ] Report: decisions 3, 4, 5 and 7, every edited test, and what to check before the deploy: open whole-order claims (`cancel_claimed_at IS NOT NULL`); cancelled orders with a PAID payment, note `REFUND_REQUIRED` and no alert (V67 does not repair these old cases); the rollback note.

## Baseline
Green on 2026-12-26, unchanged code of 159ec10: 229 test classes, 1894 tests, 0 failures, 0 errors, 0 skipped.
Two groups at the same time: `order` (77 classes) and all other packages (152). Every `*Test`/`*Tests` class ran in exactly one group.
Scratchpad with the reports (can be cleaned up by the system): `C:\Users\david\AppData\Local\Temp\claude\s\912944138269\scratchpad`.
