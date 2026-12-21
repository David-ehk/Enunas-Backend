# Apple Pay review fixes + checkout extraction — design

Date: 2026-12-18 · Classification: production (money path) · Status: approved 2026-12-18 (grilled)
Builds on `2026-12-18-apple-pay-inline-design.md`, same worktree, still uncommitted.

## Intent

Make the Apple Pay change clean enough to merge, then move checkout out of
`OrderService` (2,158 lines) so the code that takes money can be read on its own.

## Goals / non-goals

- Goal: fix the review findings below (Stage A).
- Goal: checkout lives in its own class, behaviour unchanged (Stage B).
- Non-goal: splitting returns, shipping, webhook confirmation or admin cancel out
  of `OrderService`. It ends at roughly 1,700 lines, still large.
- Anti-goal: any change to prices, discounts, shipping, commission, VAT, or to what
  marks an order PAID.

## Facts checked in the code

- `createOrder` and `previewOrder` have one caller: `OrderController`. Tests reach
  them over HTTP, so they need no edits for the move.
- Nothing in checkout calls the rest of `OrderService` except five small helpers
  (listed in Stage B). The new class never needs `OrderService`: no circular dependency.
- The other agents' uncommitted work in the main checkout does not touch
  `OrderService` or `OrderController` (compared 2026-12-18).

## Stage A — review fixes, in place

1. **No Mollie text to customers.** `PaymentDeclinedException` from Mollie carries a
   fixed message; Mollie's detail goes to the log and the exception cause. The same
   applies to the Apple Pay session endpoint.
2. **Decline means 422 or status `failed`.** Any other 4xx (wrong key, missing
   permission) is our configuration problem: logged as error, generic "Could not
   initiate payment", order left PENDING as for hosted checkout today. 429, 5xx and
   timeouts are unchanged. `APPLE_PAY_AMBIGUOUS` is logged only when a charge is
   possible, so not for a definite 4xx rejection.
3. **One place for Mollie's 4xx/429 rules.** `createPayment` uses `mapClientError`
   instead of its own range check. Caution: `PaymentRetryLaterException` extends
   `PaymentRejectedException`, so 429 must be excluded explicitly.
4. **Decline cancel takes the order lock.** `orderLock.lockFresh` first, then act only
   if the order is still PENDING; otherwise change nothing. The payment row is loaded
   after the lock, because `lockFresh` clears the session.
5. **`HOSTED` becomes an enum value** and the default of `CreateOrderDto.paymentMethod`.
   Absent or explicit `null` both mean `HOSTED`. Removes the `"HOSTED"` string and the
   null checks; the Mollie mapping becomes an exhaustive `switch`.
6. **Simpler `createOrder`.** The nested try/catch moves into `cancelDeclinedOrder`.
7. **Correct the `createOrder` javadoc** for steps 2 and 3: with Apple Pay the card may
   already be charged; say what happens on a decline, an unclear failure and a failed link.
8. Minor: imports instead of inline class names; the webhook 404 test moves to a
   webhook test class.

## Stage B — extraction, a pure move

| New class (package `order`) | Takes over | About |
|---|---|---|
| `CheckoutService` | `createOrder`, `previewOrder`, `persistPendingOrder`, `attachProviderPayment`, `cancelDeclinedOrder`, `PendingOrder` | 250 lines |
| `CheckoutPricing` | `buildPricingDraft`, listing checks, address resolution, commission rate, thumbnail choice | 280 lines |

Helpers used on both sides get one home, never a copy:

| Helper | New home |
|---|---|
| `prependCancellationNote` + truncation | method on `Order` |
| `mapShippingSnapshots` | static method on `ShippingSnapshotDto` |
| `generateUniqueNumber` | package-private `OrderNumbers` |
| `orderLink` | package-private `OrderLinks` component |
| `releaseDiscountUsageOnce` | call `DiscountService.releaseUsageOnce` directly |

Must survive the move exactly:
- `createOrder` is NOT `@Transactional`; the Mollie call holds no transaction.
- `previewOrder` stays `@Transactional(readOnly = true)`.
- Both keep `@PreAuthorize("hasRole('CUSTOMER')")`.
- `CheckoutPricing` opens no transaction; it runs inside its caller's.
- Log markers `PAYMENT_LINK_FAILURE` and `APPLE_PAY_AMBIGUOUS` keep their text.

`OrderController` calls `CheckoutService` directly. `OrderService` keeps no forwarding
methods, and drops constructor dependencies it no longer uses.

## Approaches considered

- **A (picked):** two classes, orchestration and pricing. Preview needs only
  pricing, and `OrderPricingDraft` already marks that seam.
- B: one `CheckoutService` of about 520 lines. Fewer files, but mixes money maths with
  payment orchestration again.
- C: Stage A only. Least risk, `OrderService` stays at about 2,150 lines.

## Safety

1. Full suite green before starting; result recorded.
2. Stage A test-first, full suite, independent review.
3. Snapshot of the diff (no commits). Then Stage B, with **no existing test edited**.
   If a test must change, the move changed behaviour: stop and report.
4. Moved method bodies are compared with the originals; only the helper calls listed
   above may differ.
5. Full suite again, then a final review of both stages.

New tests (Stage A): the response hides Mollie's text; 401 is not a decline; 429 is not
a decline; the decline cancel leaves a non-PENDING order alone; explicit `null` method
means hosted.

Execution: one Opus implementer per stage, one Opus reviewer per stage, one final Opus
review. Everything stays uncommitted.

## Decisions (user, 2026-12-18)

1. Two classes: `CheckoutService` + `CheckoutPricing`.
2. Only checkout moves now; `OrderService` stays at about 1,700 lines. Returns are
   filed as a vault issue.
3. Decline = 422 or status `failed`. Every decline is logged with Mollie's reason,
   because Mollie may also answer 422 for a setup mistake.
4. Customer text, fixed: "Apple Pay payment was declined. Please try again or choose
   another payment method."
5. The move happens now; nobody else edits `OrderService` until this branch is merged.
6. Frontend: handoff document, no frontend code here (that repo is being changed by
   another session).
