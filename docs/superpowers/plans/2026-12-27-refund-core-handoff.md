# Handoff: one refund process, smaller OrderService

Written 2026-12-27 from a full read and a strict quality review of `8fd0c1f..159ec10` (live in production).
Base of this branch: `159ec10`. Line numbers refer to that commit.
Paths are under `backend/src/main/java/com/enunas/backend/` unless noted.

## What the user asked for
Fix all eight review findings without losing logic or edge cases. Combine the refund versions into one, without
gaps. Create new classes for `OrderService` where they make sense. Use best practices. The user accepted the
restructuring although the review had suggested to do most of it after the launch.

## Rules
- Worktree `.claude/worktrees/refund-core`, branch `refactor/refund-core`. Do not touch other worktrees or `master`.
- **Never push to `master`: a push deploys to production.** The user commits, pushes and merges; the standing rule is
  no git add/commit/push on the user's behalf. If a skill wants commits per task, ask the user once first.
- Read `CLAUDE.md` and `backend/CLAUDE.md`. Production workflow: plan, then TDD, `ponytail` for the shape of the code.
- Never edit an applied migration (V1 to V66). New ones start at V67; check the number again before finishing.
- A refactor step changes no behaviour. Behaviour changes are only the ones listed under "Allowed changes".
- Do not weaken or delete a test to get green. A test may change only where a class moved or an allowed change says so.
- API paths, JSON fields, HTTP codes and German messages stay the same: the website on `main` depends on them.
- OneDrive can lock build files. A mass `NoClassDefFoundError` is that, not a regression. Avoid `mvn clean`.
- Testcontainers needs Docker. Run independent test groups at the same time where the computer allows it.
- After a fix, update the vault issue (see `docs/agents/issue-tracker.md`). Not deployed = issue stays open, with its state.

## Findings to fix
1. **The claim/refund/finalize process exists three times**: `OrderService.cancelOrder` (:910),
   `OrderItemCancellationService.cancelItems` (:86), `ReturnRefundService.release` (:71). A fourth refund, the automatic
   one for late money (`OrderService` :560-755), has no claim at all.
2. **The automatic refund has no claim** (cause of ISS-0085: a restart between commit and Mollie call loses it, and
   the repeated webhook is a no-op). Its state is the text `REFUND_REQUIRED` in the cancellation note.
3. **`OrderService` has 1,787 lines.**
4. **`PaymentAlertService.assertWithinPayment` decides whether money may leave**, and each caller sums the outgoing
   money itself.
5. **`PaymentAlert.Type.ITEM_REFUND_FAILED` means three things**: item refund failed, whole-order refund failed,
   result unclear. `providerReference` is a refund id or a payment id; `detect` relies on that.
6. **"Withdrawn" is derived by hand** in `OrderService` :182, :436, :442 and `FounderNoteService` :160.
7. **The key `order-cancel-<number>` is built twice**: `Order.cancelClaimKey()` and the SQL in
   `PaymentAlertRepository.isRefundKnownToApp`.
8. **The mail catch/log block is repeated**: the `EMAIL_DELIVERY_FAILURE` marker is in 24 files.

## Suggested target (verify it, a better one is welcome)
- `RefundExecutor`: the only caller of `PaymentProvider.refundPayment`. Input: payment id, amount, description,
  claim key, idempotency key, extra metadata. Answer: a sealed result `Sent(id)`, `Rejected`, `RetryLater`, `Unknown`.
  A blank or missing refund id is `Unknown`. It opens no transaction and knows no order.
- `RefundGuard` (package `order`): ask Mollie first, then under the order lock work out the outgoing sum itself and refuse.
- One rule for "stuck after 5 minutes", one place that reconciles (RECORD / RELEASE) through `RefundVerifier`.
- The kinds of refund keep only what differs: what is claimed, how it is finalized, how it is released.
  No generic claim framework with callbacks for everything: the claims live on different tables on purpose.
- `OrderCancellationService` (whole order), `PaymentConfirmationService` (webhook and late money), `ReturnService`
  (ISS-0064), `ShipmentService` (brand shipping). `OrderService` keeps reading and simple status changes.
  Watch for circular dependencies: `OrderItemCancellationService` and `ReturnRefundService` call
  `OrderService.syncOrderStatus`, `lockedReturn` and `openWithdrawalReturns`.
- `OrderFulfilment` (value object per order): `openWithdrawn(brand)`, `leftToShip()`, withdrawn-but-not-returned.

## What must survive (check each one after every step)

### Every refund
- Order of steps: ask Mollie (outside a transaction) -> claim committed under `OrderLock.lockFresh` -> Mollie call
  without a transaction or database connection -> finalize in a new transaction.
- `lockFresh` clears the session: load payment, returns and so on after it, never before.
- If Mollie cannot be asked before a refund, nothing is sent (`RefundVerifier.NO_ANSWER`). A rate limit there keeps its type.
- The refund call is never repeated by the SDK (`RetryConfig.noRetries()`): a repeat's 4xx would hide a refund that worked.
- 429 and other 4xx: nothing was created, release the claim. Anything else is unknown: keep the claim, no second call.
- `PaymentRetryLaterException` extends the rejected type: catch it first.
- If finalize fails after Mollie accepted, the claim stays and the log names the refund id.
- `claimKey` goes into Mollie's metadata. `isRefundKnownToApp` uses it so that our own refund in flight is not reported as
  an external one. The check is one SQL statement on purpose (a claim that finishes meanwhile is seen either way).
- Mollie idempotency keys live for one hour; same key with other parameters is a 400.
- Reconcile only after 5 minutes. RECORD checks payment, amount and that the refund did not fail, and refuses an id
  already in the ledger. RELEASE only after Mollie confirms that no refund with this key exists. Both re-check under the lock.

### Refund limit
- Refused when: a whole-order cancel is open; an unresolved EXTERNAL_REFUND or CHARGEBACK alert exists; the whole order
  is already refunded; refunds + claims (stuck ones too) + chargebacks > payment. The order of these checks decides
  which text the admin sees. Chargebacks count also when their alert is resolved; external refunds do not.
- If the excess is not more than the postage, the text is the one about return postage.
- The money rule for `Payment.REFUNDED` counts other states than the limit does (PENDING and REFUNDED returns only).

### Whole-order cancel
- Not allowed after any brand shipped, with an item claim open, with any cancelled item, with a refunded payment, when
  the payment differs from the total, or when a non-PENDING order has no captured payment.
- Unpaid orders are cancelled without a claim or a refund; if money arrived meanwhile, throw before any write.
- Its key is always the same, so a retry can never pay twice.
- An open cancel never blocks shipping. If the order was shipped, or got an item claim or a cancelled item, while the
  refund was on its way: record the refund, do NOT cancel, and throw the 409 only AFTER the commit.
  That this case writes no ledger row is ISS-0072 (owner's decision there); do not change it silently.
- Finalize: stock back, ledger reversal, payment REFUNDED, discount use released once, mail. Then check at once
  whether the refund is already dead at Mollie.

### Item cancel
- One brand per call. Also allowed on SHIPPED, DELIVERED and RETURN_* orders when every chosen item was confirmed as
  not shipped. Legacy items without a price snapshot are refused.
- Shipping goes back once: only when the claim empties the brand and no earlier item cancel took it.
- All items settled -> CANCELLED. Rest came back as returns -> REFUNDED. Both release the discount use once.

### Return refund
- The amount is stored at the claim and re-computed at finalize; a difference is an error.
- RECEIVED, or APPROVED with a reason. FAILED can be sent again: same claim key, idempotency key `-r<n>`, no second
  ledger row, and a refused resend goes back to FAILED.
- Finalize gives PENDING. Only Mollie's answer makes it REFUNDED or FAILED; one poll follows at once because the webhook
  can be earlier than our commit. FAILED can set the payment back from REFUNDED to PAID.
- Shipping goes back when every *shippable* unit of the brand is on a return, unless already reversed or claimed.
- After REFUNDED, waiting withdrawn items get their return. The unit check there matters: an exception would roll back
  the record of money that is already paid.

### Late or sold-out payment
- The payment is recorded as PAID with `paidAt`, the order stays or becomes CANCELLED, no ledger row, no stock change left over.
- Exactly one refund for repeated webhooks. Never let the webhook fail because of the refund.
- Lost answer: look for our key in Mollie; found = recorded, not found or no answer = "unclear" alert.
- The customer mail goes out once. Mollie's test for a repeated webhook must now also pick up a claim left by a restart.
- Keep `REFUND_REQUIRED` / `AUTO_REFUNDED` in the note as text for the admin, but no code may read its state from it.

### Shipping and withdrawal
- A brand with an unanswered withdrawal must answer first ("Nicht versendet" / "Schon versendet").
- Items confirmed as not shipped are neither shippable nor returnable, but still owe a refund: `ReturnCoverage` must not
  count them as covered until their cancellation is settled.
- `syncShipmentStatus` only moves forward and never touches escalation, return or final states.
- A brand sees only orders that were really paid, and a foreign order answers like an unknown one.

### Mails (finding 8)
- Sent after the commit; a failure never breaks the business step. Keep the marker, `type=` and `order=` in the log.
- `@Async` does not work on a call through `this`. Do not make the monthly payout mail or legal mails less reliable.

## Allowed changes in behaviour
1. The automatic refund gets a stored claim in the same transaction as the payment, and a stuck one is noticed and can be
   settled (ISS-0085). Then the 10-minute special case in `PaymentAlertService.detect` can go, if its tests stay green.
2. Whole-order cancel passes on "try again later" (503) like the other two. Check the website's text for it first.
3. New alert types. The website reads `ITEM_REFUND_FAILED` (`paymentAlertsApi.ts` in `C:\dev\enunas`): an unknown type
   must not break it, so either change the website first or keep the old value in the JSON. Old rows need a plan.

Anything else that looks wrong: write it down and tell the user, do not fix it on the side. Known and left open on
purpose: ISS-0072, 0074, 0075, 0080, 0081, 0082, 0084.

## Order of work
0. Run the full suite and note the result. Read the tests listed below. For every point under "What must survive" name the
   test that covers it; write the missing ones first, green against the old code.
1. Finding 2 (claim for late money) with a failing test: stop after step one, repeat the webhook, one refund or one alert.
2. `RefundGuard` (4) and the stored key (7).
3. `RefundExecutor` (1), one caller at a time, full refund tests after each.
4. Split `OrderService` (3): pure moves, one class per step, no edits in the same step.
5. Alert types (5), `OrderFulfilment` (6), mails (8).
6. Full suite, then `/code-review` on the branch. Search for `refundPayment(`: one production caller is left.

Tests to know (`backend/src/test/java/com/enunas/backend/order/integration/`): WholeOrderCancelClaim, RefundGuard,
LatePaymentAutoRefund, ExternalReversalDetection, AdminCancelRefund, AdminItemCancellation (+Failure, +Concurrency),
ReturnRefundRelease, ReturnRefundStatus, ReturnRefundReconcile, ReturnPostageRefund, WithdrawalRefund,
WithdrawalBrandAnswer, ReturnsWithCancelledItems, ShippingWithCancelledItems. Also `payment/MolliePaymentServiceHttpTest`.

## Migration safety
The live database has orders in every state. The new version starts while old claims can be open: an open whole-order
claim from V65 must still be settled after the deploy. Backfill the stored key in the migration.

## Done when
All eight findings are fixed or the user decided against one, the suite is green with the result shown, every point under
"What must survive" has a named test, and the vault notes are updated. Then tell the user what to check before the deploy.
