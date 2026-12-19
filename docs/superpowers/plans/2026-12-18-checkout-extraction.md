# Apple Pay Review Fixes + Checkout Extraction Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix the Apple Pay review findings, then move checkout out of `OrderService` without changing behaviour.

**Architecture:** Task 1 changes behaviour in place, test-first. Task 2 is a pure move into `CheckoutService` (orchestration) and `CheckoutPricing` (price maths), with no existing test edited.

**Tech Stack:** Java 21, Spring Boot 4.1.3, Mollie SDK 1.5.4, JUnit 5, Mockito, Testcontainers.

**Spec:** `docs/superpowers/specs/2026-12-18-checkout-extraction-design.md`

## Global Constraints

- Never `git add`, `commit`, `push` or `stash`. Everything stays uncommitted.
- Never run `mvnw clean`. Never read `.env*` or `.secrets`. Never add or edit a Flyway migration.
- Only this worktree; never touch the main checkout.
- The webhook stays the only path that marks an order PAID. Prices, discounts, shipping, commission and VAT do not change.
- `createOrder` is NOT `@Transactional`; the Mollie call holds no transaction.
- `previewOrder` stays `@Transactional(readOnly = true)`; both keep `@PreAuthorize("hasRole('CUSTOMER')")`.
- Log markers `PAYMENT_LINK_FAILURE` and `APPLE_PAY_AMBIGUOUS` keep their text.
- Customer decline text, exact: `Apple Pay payment was declined. Please try again or choose another payment method.`
- `PaymentRetryLaterException` (429) extends `PaymentRejectedException`: 429 is never a decline.
- Ponytail (full): shortest diff that works, reuse first, no new dependency, no speculative abstraction.

## Review Focus

1. Wrong Mollie key (401) with Apple Pay: customer sees "Could not initiate payment", order PENDING, not "card declined".
2. Webhook or admin changed the order before the decline cancel runs: that state is kept.
3. Frontend sends `"paymentMethod": null`: hosted checkout, as before this feature.
4. Mollie's error text in any checkout or session response: never visible.
5. Discount code used on a declined order: released exactly once, usable again.

---

### Task 1: Review fixes, in place

**Files** (under `backend/src/main/java/com/enunas/backend/`):
- Modify: `payment/MolliePaymentService.java`, `payment/CheckoutPaymentMethod.java`, `payment/ApplePaySessionController.java`, `payment/mock/MockPaymentService.java`, `order/OrderService.java`, `order/dto/CreateOrderDto.java`
- Test: `order/integration/ApplePayCheckoutIntegrationTest.java`, `payment/MolliePaymentServiceCreatePaymentTest.java`, `payment/ApplePaySessionControllerTest.java`; create `payment/MollieWebhookControllerTest.java`

**Interfaces:**
- Produces: `enum CheckoutPaymentMethod { HOSTED, APPLE_PAY, PAYPAL }`; `CreateOrderDto.getPaymentMethod()` is never null; `PaymentDeclinedException` message is always the fixed decline text when thrown by a provider.

- [ ] **Step 1: Write the failing tests**
  - `MolliePaymentServiceCreatePaymentTest`
    - `applePay_422_throwsDeclined_withFixedMessage`: 422 with Mollie text "nope" gives `PaymentDeclinedException` whose message equals the exact decline text; the `ClientError` is the cause. Replaces `applePay_4xx_throwsDeclined`.
    - `applePay_failedStatus_throwsDeclined`: extend with the same message assertion.
    - `applePay_401_isRejectedButNotDeclined`: is `PaymentRejectedException`, is not `PaymentDeclinedException`.
    - `applePay_429_isRetryLaterNotDeclined`: is `PaymentRetryLaterException`, is not `PaymentDeclinedException`.
    - `hosted_*` and any `null` method in this class become `CheckoutPaymentMethod.HOSTED`; assert `request.method()` is empty for HOSTED.
  - `ApplePayCheckoutIntegrationTest`
    - `explicitNullMethod_isHosted`: body has the key `paymentMethod` with value `null`; 201 and `payment_method = 'HOSTED'`.
    - `applePayRejectedByConfiguration_leavesOrderPending_andHidesProviderText`: provider throws `PaymentRejectedException("Mollie rejected createPayment (HTTP 401): secret detail", null)`; 400, `message` equals `Could not initiate payment. Please try again.`, `code` is not `PAYMENT_DECLINED`, order PENDING.
    - `declineLeavesNonPendingOrderAlone`: `createPayment` is stubbed with an Answer that first runs `jdbc.update("UPDATE orders SET status = 'PAID'")` and then throws `PaymentDeclinedException`; response code is still `PAYMENT_DECLINED`; order stays PAID, `cancellation_note` null, payment status unchanged, discount usage still reserved (use a discount code).
  - `ApplePaySessionControllerTest`
    - `providerFailure_hidesProviderText`: provider throws `PaymentRejectedException("Mollie rejected requestApplePaySession (HTTP 422): secret detail", null)`; 400 and `message` equals `Apple Pay is currently unavailable. Please choose another payment method.`
  - Move `webhookForUnknownPaymentIdAnswers404SoMollieRetries` unchanged (imports instead of inline class names) into `MollieWebhookControllerTest`.
- [ ] **Step 2: Run them and record the failures.** `./mvnw -q test -Dtest=MolliePaymentServiceCreatePaymentTest,ApplePayCheckoutIntegrationTest,ApplePaySessionControllerTest,MollieWebhookControllerTest`. The moved webhook test passes already; say so.
- [ ] **Step 3: Implement**
  - `CheckoutPaymentMethod`: add `HOSTED`; javadoc says HOSTED lets the customer pick on Mollie's page.
  - `CreateOrderDto.paymentMethod`: defaults to `HOSTED`; explicit JSON `null` is skipped so the default stays (`@JsonSetter(nulls = Nulls.SKIP)`; confirm it works with this project's Jackson version, the test decides).
  - `MolliePaymentService.createPayment`: method mapping is an exhaustive `switch` without `default`. In the `ClientError` branch: an Apple Pay 422 is a decline, everything else is `throw mapClientError("createPayment", e)`. Both decline paths log the order description plus Mollie's reason at `warn`, and throw the fixed text from one constant.
  - `ApplePaySessionController.session`: a `PaymentRetryLaterException` passes through (its handler already sends a fixed text; verify); every other `PaymentException` is logged as error and rethrown as `PaymentException` with the fixed session text and the cause.
  - `OrderService.createOrder`: the decline catch is two statements: cancel, rethrow. The generic catch logs `APPLE_PAY_AMBIGUOUS` only for APPLE_PAY and only when the exception is not a `PaymentRejectedException` (a 4xx answer means nothing was created). The existing "Payment creation failed" log stays.
  - `OrderService.cancelDeclinedOrder(Order order, Long paymentId)` owns the transaction and the swallow-and-log of a cancel failure. Inside the transaction: `orderLock.lockFresh` first, return if status is not PENDING, then load the payment row and set FAILED, set CANCELLED, prepend the note, release the discount once.
  - `persistPendingOrder`: `.paymentMethod(dto.getPaymentMethod().name())`.
  - `createOrder` javadoc: steps 2 and 3 say what is true for Apple Pay (the card may already be charged; a decline is cancelled inline; an unclear failure or failed link leaves a possible charge, found through the two log markers).
  - Replace inline fully qualified class names added by this feature with imports.
- [ ] **Step 4: Run the Step 2 command again.** All pass.
- [ ] **Step 5: Run the full suite once** (`./mvnw -q test`). 0 failures.

---

### Task 2: Extract checkout, a pure move

**Files** (package `com.enunas.backend.order` unless noted):
- Create: `CheckoutService.java`, `CheckoutPricing.java`, `OrderNumbers.java`, `OrderLinks.java`
- Modify: `OrderService.java`, `OrderController.java`, `Order.java`, `dto/ShippingSnapshotDto.java`, javadoc links in `OrderPricingDraft.java`, `Order.java` and `discount/DiscountService.java`
- Test: none created or edited. If an existing test has to change, STOP and report BLOCKED.

**Interfaces:**
- Consumes: Task 1's `createOrder` and `cancelDeclinedOrder`.
- Produces:
  - `@Slf4j @Service public class CheckoutService`: `OrderResponseDto createOrder(CreateOrderDto, User)`, `OrderPreviewResponseDto previewOrder(CreateOrderDto, User)`; private `persistPendingOrder`, `attachProviderPayment`, `cancelDeclinedOrder`, record `PendingOrder`.
  - `@Component class CheckoutPricing` (package-private): `OrderPricingDraft buildPricingDraft(CreateOrderDto dto, User buyer, boolean applyDiscount)`; private `resolveAndValidateListings`, `getBrandCommissionRate`, `resolveShippingAddress`, `resolveThumbnailKey`, `pickCover`.
  - `final class OrderNumbers` (package-private): `static String generate(String prefix, Predicate<String> taken)` with its javadoc, `RANDOM` and the alphabet.
  - `@Component class OrderLinks` (package-private): `String confirmationPage(Order order)`, owns `app.frontend.base-url`.
  - `Order.prependCancellationNote(String text)` and the truncation `OrderService` also needs at the refund note; one maximum-length constant.
  - `ShippingSnapshotDto.listFrom(Order order, List<OrderShippingSnapshot> snapshots)`.

- [ ] **Step 1: Move the shared helpers** to the homes above and point all callers at them. `releaseDiscountUsageOnce`: first check whether the extra `orderRepository.save(order)` does anything for a managed entity inside a transaction. Keep behaviour identical at both call sites. Compile.
- [ ] **Step 2: Move the checkout methods with their javadoc and comments, unchanged.** Only the helper calls named above may differ.
- [ ] **Step 3: Point `OrderController` at `CheckoutService`** for create and preview. No forwarding methods remain in `OrderService`.
- [ ] **Step 4: Remove fields, `@Value`s and imports from `OrderService` that nothing there uses any more.** Fix the `{@link OrderService#createOrder}` / `#previewOrder` references.
- [ ] **Step 5: Prove the move.** For every moved method, diff the old body against the new one and put the differences in the report. Report the line counts of all files.
- [ ] **Step 6: Run the full suite** (`./mvnw -q test`). 0 failures, same number of tests as after Task 1, and `git status` shows no test file changed by this task.
