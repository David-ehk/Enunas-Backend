# No Lost Apple Pay Charges Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A charge whose answer got lost is confirmed or refunded automatically, and the customer is never told to pay again.

**Architecture:** The order number travels as Mollie metadata; the webhook uses it to link unknown payments through one conditional update shared with checkout.

**Tech Stack:** Java 21, Spring Boot 4.1.3, Mollie SDK 1.5.4, JUnit 5, Mockito, Testcontainers.

**Spec:** `docs/superpowers/specs/2026-12-20-apple-pay-unlinked-charge-design.md`

## Global Constraints

- Never `git add`, `commit`, `push`, `stash`, `checkout` or `restore`. Leave everything uncommitted.
- Never run `mvnw clean`. Never read `.env*` or `.secrets`. No Flyway migration. Work only in this worktree.
- The webhook stays the only path that marks an order PAID. `CheckoutService.createOrder` stays non-transactional.
- The id must never be overwritten once set: only "set if still empty".
- Mollie's own text never reaches a client. Log markers `APPLE_PAY_AMBIGUOUS` and `PAYMENT_LINK_FAILURE` keep their text.
- Never log a `ClientError` object itself (its toString holds the raw body).
- Ponytail (full): shortest diff that works, reuse first, no new dependency.
- TDD: failing test first, recorded. Testcontainers needs Docker, which is running. One Maven process at a time.

## Review Focus

1. Webhook and checkout store the id at the same time: both succeed, the customer gets 201.
2. Charge arrives after the order expired: refunded once, not confirmed.
3. Mollie sends the same webhook repeatedly: one confirmation, one refund.
4. A second paid payment for one order: never overwrites the first, loudly logged.
5. Metadata missing or in another shape: no exception, 404 as today.

---

### Task 1: Link a paid payment to its order through the webhook

**Files** (under `backend/src/main/java/com/enunas/backend/`):
- Modify: `payment/CreatePaymentCommand.java`, `payment/PaymentDetails.java`, `payment/PaymentRepository.java`, `payment/MolliePaymentService.java`, `payment/mock/MockPaymentService.java`, `payment/MollieWebhookController.java`, `order/CheckoutService.java`
- Test: `payment/MollieWebhookControllerTest.java`, `payment/MolliePaymentServiceHttpTest.java`; adapt constructor calls in other tests

**Interfaces:**
- `CreatePaymentCommand` gains `String orderNumber` as last component.
- `PaymentDetails(boolean isPaid, BigDecimal amount, String orderNumber)`; `orderNumber` is null when absent.
- `PaymentRepository.findByOrderOrderNumber(String orderNumber): Optional<Payment>`
- `PaymentRepository.attachTransactionId(Long id, String transactionId): int`: `@Modifying @Transactional` JPQL `update versioned Payment p set p.transactionId = :transactionId where p.id = :id and p.transactionId is null`. No clearAutomatically: checkout still needs its session.

- [ ] **Step 1: Failing tests**
  - `MolliePaymentServiceHttpTest`: `createPayment_sendsOrderNumberAsMetadata` (stub captures the request body: `metadata.orderNumber`); `getPaymentDetails_readsOrderNumber`; `getPaymentDetails_withoutOrStrangeMetadata_hasNullOrderNumber` (absent, a plain string, a map without the key).
  - `MollieWebhookControllerTest`, with a mocked `PaymentProvider`. Extend `AbstractDiscountIntegrationTest`; create orders over HTTP like `ApplePayCheckoutIntegrationTest`, with `createPayment` throwing `PaymentException("timeout")` so the row has no id:
    - `lostApplePayCharge_isLinkedAndPaid`: paid details, right amount and order number: 200, order PAID, `transaction_id` stored.
    - `lostChargeOnExpiredOrder_isRefundedAutomatically`: order set to CANCELLED first: `refundPayment` called once with that payment id, payment REFUNDED, order stays CANCELLED.
    - `repeatedWebhook_confirmsOnce`: the same call twice: one set of ledger rows.
    - `unknownPayment_notPaid_storesNothing`: 200, `transaction_id` null, order PENDING.
    - `unknownPayment_wrongAmount_storesNothing`: 400, `transaction_id` null, order PENDING.
    - `secondPaidPayment_neverReplacesTheFirst`: row already has `tr_1`, paid details for `tr_2`: 200, still `tr_1`, log contains `UNLINKED_PAYMENT`.
    - `unknownPayment_unknownOrderNumber_answers404`, plus the existing 404 test still passing.
  - `webhookBeforeCheckoutStoresTheId_stillAnswers201`: `createPayment` is stubbed with an Answer that first posts the paid webhook for `tr_ap` and then returns `PaymentResult("tr_ap", null)`: response 201, order PAID, `tr_ap` stored, no `PAYMENT_LINK_FAILURE` in the log.
- [ ] **Step 2: Run them, record the failures.**
- [ ] **Step 3: Implement** the webhook table of the spec. Unknown id: fetch, resolve the row by order number, check, attach, then fall through into the existing confirmation code so there is one confirmation path. Don't fetch from Mollie twice for one call. If `attachTransactionId` returns 0, re-read: same id means continue, a different id means `UNLINKED_PAYMENT`. `CheckoutService.attachProviderPayment` uses the same repository method: 0 rows with the same id stored is success; anything else throws as today. Beware stale entities: Spring's open-in-view keeps one session per request and a bulk update doesn't refresh loaded entities. Correct the `createOrder` javadoc and the comment in the webhook.
- [ ] **Step 4: Run** the focused tests plus `ApplePayCheckoutIntegrationTest,OrderCreationPaymentBoundaryTest,LatePaymentAutoRefundIntegrationTest,ConcurrentWebhookIdempotencyTest,MolliePaymentService*Test,MockApplePayTest`. All pass.

---

### Task 2: PAYMENT_UNCLEAR, cancelled payments, timeout

**Files** (under `backend/src/main/java/com/enunas/backend/`):
- Create: `exception/PaymentUnclearException.java`
- Modify: `exception/ErrorCode.java`, `order/CheckoutService.java`, `payment/MolliePaymentService.java`, `config/MollieConfig.java`, `docs/frontend-handoff-apple-pay.md` (repo root)
- Test: `order/integration/ApplePayCheckoutIntegrationTest.java`, `payment/MolliePaymentServiceCreatePaymentTest.java`, new `config/MollieConfigTest.java`

**Interfaces:**
- `PaymentUnclearException extends PaymentException implements ErrorCoded`, code `PAYMENT_UNCLEAR`, fixed message: `We could not confirm your payment. Please check your orders and emails before trying again.` Status stays 400 through the existing handler.

- [ ] **Step 1: Failing tests**
  - Apple Pay with `PaymentException("timeout")`: 400, code `PAYMENT_UNCLEAR`, exact message, order PENDING.
  - Apple Pay whose id can't be stored (spy on `PaymentRepository.attachTransactionId` throwing): code `PAYMENT_UNCLEAR`, log has `PAYMENT_LINK_FAILURE`.
  - Apple Pay with `PaymentRejectedException` (401) and `PaymentRetryLaterException` (429): no code, existing generic message.
  - HOSTED and PAYPAL with the same timeout: no code, existing generic message.
  - `MolliePaymentServiceCreatePaymentTest`: statuses `CANCELED` and `EXPIRED` throw `PaymentDeclinedException`; `OPEN`, `PENDING`, `AUTHORIZED` and `PAID` don't.
  - `MollieConfigTest`: the client built by `MollieConfig` against a local stub that never answers fails after the timeout, not later. Make the timeout a constructor or property value so the test can use a short one; default 20 seconds, property `mollie.timeout` (`20s`).
- [ ] **Step 2: Run them, record the failures.**
- [ ] **Step 3: Implement.** Timeout: wrap the SDK's HTTP client (`Client.builder().client(...)`, extend `SpeakeasyHTTPClient`) and copy each request with `HttpRequest.newBuilder(request, (n, v) -> true).timeout(...)`. Find out from the SDK whether it retries after a timeout and how long a HOSTED create, a refund and a status lookup can then take in total. Check that every refund call has an idempotency key, so a retried refund can't pay out twice. Report both; change nothing about refunds.
- [ ] **Step 4: Handoff.** Add `PAYMENT_UNCLEAR` to the result table and section 4 (branch on the code; other 400s were not charged), add it to the `errorCopy.ts` row with the German text already in section 4, and replace the "Don't switch the Apple Pay button on yet" note with: the backend is ready; the button needs the Mollie setup in section 7 and one real test payment first.
- [ ] **Step 5: Run** the focused tests, then the full suite once in the background, and wait for it. 0 failures.
