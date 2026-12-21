# Apple Pay inline + PayPal pre-selected — design

Date: 2026-12-18 · Size: small change · Classification: production

## Intent

Cut checkout drop-off at the Mollie redirect. Apple Pay should complete inside the
Enunas checkout page (Apple's sheet, no redirect). PayPal still redirects (Mollie
cannot embed it) but skips Mollie's method-picker page. Shown only at checkout.

## Goals / non-goals

- Goal: Apple Pay paid in-page on Safari/Apple devices; PayPal one hop shorter.
- Goal: webhook, ledger, refunds, settlement unchanged; Mollie stays the only provider.
- Non-goal: inline card fields (Mollie Components), Apple Pay on product pages,
  PayPal's own SDK/account.
- Anti-goal: any second source of truth for "paid" — the Mollie webhook stays it.

## Approaches considered

- **A (picked):** Apple Pay direct via Mollie + `method` pre-selection for PayPal.
  Smallest change, all money paths untouched.
- B: A + inline cards via Mollie Components — more frontend work, deferred.
- C: PayPal via PayPal's own JS SDK — in-page, but a second provider, webhook and
  refund path. Rejected (MVP: money correctness first).

## Design

**Backend**
1. `POST /checkout/apple-pay/session` (CUSTOMER, covered by `/checkout/**`) — body `{validationUrl}`; calls
   Mollie `wallets.requestApplePayPaymentSession` with `domain` from config
   (`MOLLIE_APPLE_PAY_DOMAIN`, e.g. `enunas.com`) and returns Mollie's session
   JSON verbatim. Validate `validationUrl` host ends in `.apple.com` (SSRF guard
   recommended by Apple/Mollie).
2. `CreateOrderDto` gains optional `paymentMethod` (`APPLE_PAY` | `PAYPAL`, null =
   today's hosted checkout) and optional `applePayPaymentToken` (required iff
   `APPLE_PAY`).
3. `CreatePaymentCommand` gains `method` + `applePayPaymentToken`;
   `MolliePaymentService` sets `method` and the token on `PaymentRequest`.
   `MockPaymentService` accepts them.
4. Apple Pay payments come back without a checkout URL (Mollie settles them
   immediately, status `paid` or `failed` in the create response).
   `checkoutUrl` is null for Apple Pay. Success = 201; decline = 400 with
   `code: PAYMENT_DECLINED` (see 5) — that is how the frontend closes the Apple
   sheet with SUCCESS/FAILURE. No `paymentStatus` field needed.
   *My call:* the order is NOT confirmed inline. `MollieWebhookController.handleWebhook`
   (amount check, `OrderService.confirmPaymentByWebhook`, late/sold-out auto-refund,
   reversal detection) stays the only path that marks an order PAID. Mollie posts
   the webhook within seconds; the order page shows "Zahlung wird bestätigt" until
   the order is PAID (frontend re-fetches the order a few times). Reason: an inline
   confirm would need the webhook body extracted from the controller into a shared
   service — a refactor of a money path for a few seconds of UX.
5. Declined Apple Pay (grilled 2026-12-18): a create response with status
   `failed`, or a Mollie 4xx `ClientError` on an Apple Pay create, means
   "declined". The order is cancelled immediately — same steps as
   `OrderExpiryService` (status CANCELLED, note "Apple Pay payment declined",
   release discount usage once) but no email. Response: 400 with
   `code: PAYMENT_DECLINED` (new `PaymentDeclinedException`); frontend closes the sheet with FAILURE.
   5xx / network errors keep today's behaviour (order left PENDING for expiry),
   because we cannot know whether a payment exists. PENDING orders hold no stock
   (stock is decremented at PAID), so only the discount reservation matters.
6. Missing webhook after Apple SUCCESS: accepted risk (same as hosted checkout).
   Frontend waiting page falls back to "Wir schicken dir eine E-Mail" after ~30 s.
   A late webhook on an expired order is already auto-refunded.
7. Domain: one value, `MOLLIE_APPLE_PAY_DOMAIN=enunas.com`; `www` must redirect
   to the apex (frontend/hosting concern).
8. `Payment.paymentMethod` (existing, unused column) is written: `APPLE_PAY`,
   `PAYPAL` or `HOSTED`. No migration.
9. `MockPaymentService` mirrors Mollie: Apple Pay → no checkout URL, status
   `paid`, mock webhook fires; token `"decline"` → status `failed`.
10. Scope: this repo/plan is backend only. The frontend section below is the API
    contract for whoever builds the frontend (repo not in this workspace).

**Frontend** (`enunas` repo)
- Checkout shows method choices. Apple Pay button only when
  `window.ApplePaySession?.canMakePayments()`.
- Sheet total from the existing `POST /orders/preview`.
- `onvalidatemerchant` → backend session endpoint → `completeMerchantValidation`.
- `onpaymentauthorized` → `POST /orders` with `APPLE_PAY` + `JSON.stringify(payment.token)`
  → `completePayment(SUCCESS|FAILURE)` → order page.
- PayPal → `POST /orders` with `PAYPAL` → redirect to returned `checkoutUrl`.
- Serve `/.well-known/apple-developer-merchantid-domain-association` (file from Mollie).

**Ops (outside code)**
- Register the domain for Apple Pay in the Mollie dashboard (profile → Apple Pay).
- Apple Pay and PayPal enabled on the Mollie profile.
- Testing needs HTTPS on the registered domain; localhost cannot work.

## Left to the builder

- Error code/shape for a failed Apple Pay payment (follow existing `PaymentException` handling).
