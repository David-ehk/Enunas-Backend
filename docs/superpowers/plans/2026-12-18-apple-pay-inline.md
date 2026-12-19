# Apple Pay inline + PayPal pre-selected — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. Every implementer runs under `ponytail` (full). **No git add/commit/push** — the user commits.

**Goal:** Let checkout pay with Apple Pay without leaving the page and send PayPal straight to PayPal, all through Mollie.

**Architecture:** `CreateOrderDto` gets an optional payment method (+ Apple Pay token) that flows through `CreatePaymentCommand` into Mollie's `PaymentRequest.method/applePayPaymentToken`. A declined Apple Pay payment surfaces as a new `PaymentDeclinedException` (code `PAYMENT_DECLINED`); `OrderService.createOrder` cancels that order immediately. A new `POST /checkout/apple-pay/session` proxies Apple merchant validation through Mollie. The webhook stays the only path that marks an order PAID.

**Tech Stack:** Java 21, Spring Boot 4, Mollie Java SDK (`com.mollie.mollie`), JUnit 5 + Mockito, Testcontainers integration tests.

**Spec:** `docs/superpowers/specs/2026-12-18-apple-pay-inline-design.md`

## Global Constraints

- `paymentMethod` null ⇒ today's hosted-checkout behaviour, byte-for-byte (existing tests must stay green).
- `MollieWebhookController` is not modified; nothing outside it marks an order PAID.
- Apple Pay domain config: `mollie.apple-pay.domain: ${MOLLIE_APPLE_PAY_DOMAIN:}` (one value, e.g. `enunas.com`).
- `Payment.paymentMethod` values: `APPLE_PAY`, `PAYPAL`, `HOSTED`. No Flyway migration (column exists).
- Declined order: status `CANCELLED`, cancellation note `Apple Pay payment declined.`, discount usage released once, **no email**.
- 5xx / timeout / 429 on create keep today's behaviour (order left PENDING for `OrderExpiryService`).
- Mock token `"decline"` ⇒ declined; any other token ⇒ paid.

## Review Focus

1. `APPLE_PAY` without a token (or a token with no/other method) ⇒ 400 validation error, no order row created. Test in Task 2.
2. Mollie 4xx on an Apple Pay create ⇒ declined + cancelled; Mollie 4xx on a hosted/PayPal create ⇒ unchanged (PENDING, plain 400). Tests in Tasks 1 and 2.
3. Apple Pay create that returns no checkout link must not throw "No checkout URL". Test in Task 1.
4. Declined order with a discount code ⇒ the code is usable again right away. Test in Task 2.
5. `validationUrl` not `https://*.apple.com` (e.g. `https://evil.com/apple.com`, `http://apple-pay-gateway.apple.com`) ⇒ 400, Mollie never called. Test in Task 3.

---

### Task 1: Payment provider understands method, token and decline

**Files:**
- Create: `backend/src/main/java/com/enunas/backend/payment/CheckoutPaymentMethod.java` — `enum { APPLE_PAY, PAYPAL }`
- Create: `backend/src/main/java/com/enunas/backend/exception/PaymentDeclinedException.java`
- Modify: `exception/ErrorCode.java` (add `PAYMENT_DECLINED` with a javadoc line), `exception/GlobalExceptionHandler.java` (`handlePayment` passes `codeOf(ex)`), `payment/CreatePaymentCommand.java`, `payment/MolliePaymentService.java` (`createPayment`), `payment/mock/MockPaymentService.java` (`createPayment`), every existing `new CreatePaymentCommand(...)` caller (`OrderService` passes `null, null` for now)
- Test: `backend/src/test/java/com/enunas/backend/payment/MolliePaymentServiceCreatePaymentTest.java`, `backend/src/test/java/com/enunas/backend/payment/mock/MockApplePayTest.java`

**Interfaces:**
- Produces: `CreatePaymentCommand(BigDecimal amount, String currency, String description, String redirectUrl, CheckoutPaymentMethod method, String applePayPaymentToken)` — last two nullable.
- Produces: `PaymentResult(String paymentId, String checkoutUrl)` unchanged; `checkoutUrl` is `null` for Apple Pay.
- Produces: `PaymentDeclinedException extends PaymentRejectedException implements ErrorCoded` — `getErrorCode()` returns `ErrorCode.PAYMENT_DECLINED`; constructor `(String message, Throwable cause)`.

- [ ] **Step 1: Write failing tests** (`MolliePaymentServiceCreatePaymentTest`, deep-stubbed `Client` like `MolliePaymentServiceRefundClassificationTest`; capture the `PaymentRequest` passed to `client.payments().create().paymentRequest(...)`):
  - `applePay_setsMethodAndToken_andAllowsMissingCheckoutLink` — status `paid`, no checkout link ⇒ result `("tr_1", null)`; captured request has method APPLEPAY and token `"tok"`.
  - `applePay_failedStatus_throwsDeclined` — status `failed` ⇒ `PaymentDeclinedException`.
  - `applePay_4xx_throwsDeclined` — `ClientError` code 422 ⇒ `PaymentDeclinedException`.
  - `applePay_5xx_isAmbiguous` — code 503 ⇒ `PaymentException`, not `PaymentRejectedException`.
  - `paypal_setsMethod_andReturnsCheckoutLink` — method PAYPAL on the request, checkout href returned.
  - `hosted_4xx_isNotDeclined` — method null, 422 ⇒ `PaymentException` and **not** `PaymentDeclinedException`.
  - `MockApplePayTest`: Apple Pay token `"ok"` ⇒ `checkoutUrl` null and payment stored; token `"decline"` ⇒ `PaymentDeclinedException`, nothing dispatched.
- [ ] **Step 2: Run** `./mvnw test -Dtest='MolliePaymentServiceCreatePaymentTest,MockApplePayTest'` — expected: compilation failure / FAIL.
- [ ] **Step 3: Implement.** In `MolliePaymentService.createPayment`: map `APPLE_PAY`/`PAYPAL` to `PaymentRequestMethod` constants (check enum names in the SDK jar with `javap`), set `applePayPaymentToken` when present; for Apple Pay, `status()==FAILED` ⇒ throw declined and skip the checkout-link requirement; catch `ClientError` 4xx (not 429) only when method is `APPLE_PAY` ⇒ declined, otherwise keep the existing generic wrap. Mock: token `"decline"` ⇒ throw before saving; Apple Pay ⇒ return null URL (webhook still dispatched).
- [ ] **Step 4: Run** the same command plus `-Dtest='MolliePaymentService*,Mock*'` — expected: PASS.

### Task 2: Order creation takes a payment method; declined Apple Pay cancels the order

**Files:**
- Modify: `order/dto/CreateOrderDto.java` (fields `CheckoutPaymentMethod paymentMethod`, `@Size(max = 10000) String applePayPaymentToken`, plus an `@AssertTrue` method `isApplePayTokenConsistent()`: token present ⇔ method `APPLE_PAY`), `order/OrderService.java` (`createOrder`, `persistPendingOrder`)
- Test: `backend/src/test/java/com/enunas/backend/order/integration/ApplePayCheckoutIntegrationTest.java` (extends `AbstractDiscountIntegrationTest`, `@MockitoBean PaymentProvider`, pattern of `OrderCreationPaymentBoundaryTest`; add a `postOrder` overload that puts extra body fields)

**Interfaces:**
- Consumes: Task 1's `CreatePaymentCommand`, `CheckoutPaymentMethod`, `PaymentDeclinedException`.
- Produces: `POST /orders` body accepts `"paymentMethod": "APPLE_PAY"|"PAYPAL"` and `"applePayPaymentToken": "<JSON string of ApplePayPayment.token>"`. Success: 201, `checkoutUrl` null for Apple Pay. Decline: 400 with `"code": "PAYMENT_DECLINED"`.

- [ ] **Step 1: Write failing tests:**
  - `applePay_passesMethodAndToken_andReturnsNoCheckoutUrl` — provider returns `("tr_ap", null)`; 201, body `checkoutUrl` null, captured command has `APPLE_PAY` + token; `payments.payment_method = 'APPLE_PAY'`, `transaction_id = 'tr_ap'`.
  - `paypal_recordsMethod` — `payment_method = 'PAYPAL'`; hosted (no method) ⇒ `'HOSTED'`.
  - `applePayDecline_cancelsOrderImmediately_andReleasesDiscount` — provider throws `PaymentDeclinedException`; 400 with `code = PAYMENT_DECLINED`; order `CANCELLED`, note `Apple Pay payment declined.`; a single-use discount code used on it can be applied to a new order right away.
  - `applePayWithoutToken_isRejected_andCreatesNoOrder` and `tokenWithoutApplePay_isRejected` — 400, `SELECT count(*) FROM orders` = 0.
  - `applePayAmbiguousFailure_leavesOrderPending` — provider throws plain `PaymentException`; order stays `PENDING`.
- [ ] **Step 2: Run** `./mvnw test -Dtest=ApplePayCheckoutIntegrationTest` — expected: FAIL.
- [ ] **Step 3: Implement.** `persistPendingOrder` writes `paymentMethod` (`dto.getPaymentMethod()` name or `"HOSTED"`). `createOrder` passes method/token into the command; add a `catch (PaymentDeclinedException e)` **before** the generic catch that runs `cancelDeclinedOrder(saved.getId())` in `transactionTemplate` (set CANCELLED, note, `releaseDiscountUsageOnce`) and rethrows `e` unwrapped so the code reaches the client. No email.
- [ ] **Step 4: Run** `./mvnw test -Dtest='ApplePayCheckoutIntegrationTest,OrderCreationPaymentBoundaryTest,DiscountPaymentFlowIntegrationTest,OrderMolliePaymentIdIntegrationTest'` — expected: PASS.

### Task 3: Apple Pay merchant-validation endpoint

**Files:**
- Create: `backend/src/main/java/com/enunas/backend/payment/ApplePaySessionController.java` — `POST /checkout/apple-pay/session` (already CUSTOMER-only via `/checkout/**` in `SecurityConfiguration`), body record `ApplePaySessionRequest(@NotBlank String validationUrl)`, returns the session map verbatim.
- Modify: `payment/PaymentProvider.java` (add `Map<String, Object> requestApplePaySession(String validationUrl)`), `MolliePaymentService` (calls `mollieClient.wallets().requestApplePaySession()` with `RequestApplePayPaymentSessionRequestBody.builder().validationUrl(..).domain(appleDomain)`, returns `entitySession2()`; 4xx ⇒ `PaymentRejectedException` via existing `mapClientError`), `MockPaymentService` (returns `Map.of("mock", true)`), `application.yaml` (`mollie.apple-pay.domain: ${MOLLIE_APPLE_PAY_DOMAIN:}`), `.github/workflows/deploy.yml` (`-e MOLLIE_APPLE_PAY_DOMAIN="${{ secrets.MOLLIE_APPLE_PAY_DOMAIN }}"` beside the other Mollie vars), `backend/CLAUDE.md` env table (one row).
- Test: `backend/src/test/java/com/enunas/backend/payment/ApplePaySessionControllerTest.java` (integration, `@MockitoBean PaymentProvider`)

**Interfaces:**
- Produces: `POST /checkout/apple-pay/session {validationUrl}` ⇒ 200 with Mollie's session JSON (frontend passes it to `completeMerchantValidation`).

- [ ] **Step 1: Write failing tests:**
  - `validAppleUrl_returnsProviderSession` — `https://apple-pay-gateway.apple.com/paymentservices/startSession` ⇒ 200, body equals the stubbed map.
  - `nonAppleUrls_areRejected_withoutCallingProvider` — `https://evil.com/apple.com`, `http://apple-pay-gateway.apple.com/x`, `https://apple.com.evil.com/x`, `not a url` ⇒ 400; `verifyNoInteractions(paymentProvider)`.
  - `anonymous_isUnauthorized` — no token ⇒ 401.
- [ ] **Step 2: Run** `./mvnw test -Dtest=ApplePaySessionControllerTest` — expected: FAIL.
- [ ] **Step 3: Implement.** URL check: `URI` parse, scheme `https`, host equals `apple.com` or ends with `.apple.com`; else `IllegalArgumentException` (→ 400).
- [ ] **Step 4: Run** `./mvnw test` (full suite) — expected: BUILD SUCCESS. If many `NoClassDefFoundError`s appear, that's OneDrive file locks, not a regression: rerun without `clean`.

---

## After the plan (not tasks)

- Vault: file an issue for the frontend work (API contract = spec "Frontend" section + Task 2/3 Produces) and for the Mollie dashboard domain registration + `MOLLIE_APPLE_PAY_DOMAIN` secret.
- Follow-up idea from the conversation: email "pay now" link to an Enunas page with Apple Pay (separate issue).
