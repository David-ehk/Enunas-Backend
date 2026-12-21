# Frontend handoff: Apple Pay in the checkout, PayPal pre-selected

Goal: fewer customers lost at the Mollie redirect. Apple Pay completes on the Enunas checkout
page. PayPal still redirects, but straight to PayPal instead of Mollie's method list. Only the
checkout page changes: no button on product pages or in the cart.

Deploy the backend first. Without the new fields, `POST /orders` behaves exactly as today, so the
current frontend keeps working.

> **The backend is ready.** Before the Apple Pay button is switched on, it needs the Mollie setup in
> section 7 and one real test payment.

## 1. API

### `POST /orders`: two new optional fields

| Field | Values |
|---|---|
| `paymentMethod` | `"HOSTED"`, `"APPLE_PAY"` or `"PAYPAL"`. Missing or `null` means `HOSTED`, today's Mollie page. |
| `applePayPaymentToken` | `JSON.stringify(event.payment.token)`, at most 10,000 characters. Required with `APPLE_PAY`, rejected with anything else (400). |

| Result | What the frontend gets |
|---|---|
| HOSTED, PAYPAL | 201 with `checkoutUrl`. Redirect, as today. |
| APPLE_PAY accepted | 201 **without** `checkoutUrl`. The order is usually still `PENDING`: the webhook marks it paid, normally soon, but it can take until Mollie's next retry. |
| APPLE_PAY declined | 400 with `code: "PAYMENT_DECLINED"`. Nothing was charged, the order is already cancelled and the discount code is free again. The customer may retry. |
| APPLE_PAY unclear | 400 with `code: "PAYMENT_UNCLEAR"`. The card may have been charged. See section 4. |
| Any other payment error | 400 without one of these two codes. Nothing was charged. |

Branch on `code`, never on `message`.

### `POST /checkout/apple-pay/session` (CUSTOMER token)

Request: `{ "validationUrl": "<event.validationURL>" }`

Response: Apple's merchant session object. Pass it unchanged to `completeMerchantValidation`.
A 400 means Apple Pay is unavailable or the URL isn't an Apple URL, a 503 that Mollie is busy, and a
401 that the customer isn't signed in.

## 2. Files to change (`C:\dev\enunas`)

| File | Change |
|---|---|
| `lib/api/modules/orderApi.ts` | Add `paymentMethod` and `applePayPaymentToken` to `CreateOrderDto`; add `applePaySession(validationUrl)`. |
| `lib/orderRequest.ts` | No change. Spread the payment fields onto its result in the create call only; preview doesn't need them. |
| `app/(root)/checkout/page.tsx` | Method choice, Apple Pay button, and the split of `handleSubmit` described below. |
| `lib/applePay.ts` (new) | The Apple Pay session wiring, so the page stays readable and the logic can be tested. |
| `lib/api/errorCopy.ts` | Add `PAYMENT_DECLINED` and `PAYMENT_UNCLEAR` to `ApiErrorCode` and `ERROR_CODE_COPY` (with empty `remedies`). Declined: "Die Zahlung mit Apple Pay wurde abgelehnt. Bitte versuche es erneut oder wähle eine andere Zahlungsart." Unclear: "Wir konnten deine Zahlung nicht bestätigen. Bitte prüfe deine Bestellungen und deine E-Mails, bevor du es erneut versuchst." |
| `public/.well-known/apple-developer-merchantid-domain-association` (new) | File from the Mollie dashboard, no file extension. |

`handleSubmit` currently shows "Kein Zahlungslink erhalten" when `checkoutUrl` is missing. Keep that
for HOSTED and PAYPAL. For Apple Pay a missing `checkoutUrl` is the success case.

## 3. Apple Pay flow

Show the button only when this is true, checked in an effect after mount (it doesn't exist on the
server): `window.ApplePaySession?.canMakePayments()`. Everyone else sees PayPal and the normal
button.

**Before the sheet opens**, in the click handler, check what `handleSubmit` checks today: signed in,
address chosen, every item has a listing. Also require a current `preview`, with `previewLoading`
false. If one is missing, don't open the sheet; show the same message as today.

**Safari only opens the sheet directly from the click.** Create the session and call `begin()` in the
click handler without any `await` before it. That's why the total has to come from the preview that
is already loaded.

```ts
const session = new ApplePaySession(3, {
  countryCode: 'DE',
  currencyCode: preview.currency,
  supportedNetworks: ['amex', 'maestro', 'masterCard', 'visa', 'vPay'],
  merchantCapabilities: ['supports3DS'],
  total: { label: 'Enunas', amount: preview.total.toFixed(2) },
})

session.onvalidatemerchant = async (event) => {
  try {
    session.completeMerchantValidation(await orderApi.applePaySession(event.validationURL))
  } catch {
    session.abort()
    onError('Apple Pay ist gerade nicht verfügbar. Bitte wähle eine andere Zahlungsart.')
  }
}

session.onpaymentauthorized = async (event) => {
  try {
    const order = await orderApi.create({
      ...request, // buildOrderRequest(...) captured at click time, the same cart as the preview
      paymentMethod: 'APPLE_PAY',
      applePayPaymentToken: JSON.stringify(event.payment.token),
    })
    session.completePayment(ApplePaySession.STATUS_SUCCESS)
    onSuccess(order)
  } catch (err) {
    session.completePayment(ApplePaySession.STATUS_FAILURE)
    onFailure(err)
  }
}

session.oncancel = () => onCancel() // no order exists yet; just re-enable the buttons
session.begin()
```

On success: `rememberPendingCheckout(order.orderNumber ?? String(order.id))`, then go to
`/orders/{orderNumber}/confirmation`. That page already shows `PENDING` as "processing" and
clears the cart once the order is paid. Check that it keeps polling long enough for the webhook,
and don't write "bezahlt" yourself.

TypeScript needs the types: `pnpm add -D @types/applepayjs`.

## 4. Errors where the customer may already have paid

With Apple Pay the card is charged while `POST /orders` is running. If the answer is lost (network
error, client timeout, a 5xx) or it carries `code: "PAYMENT_UNCLEAR"`, the charge may have gone
through. Branch on the code: other 400s were not charged. Don't retry automatically and don't say "try again". Suggested text:

> "Wir konnten deine Zahlung nicht bestätigen. Bitte prüfe deine Bestellungen und deine E-Mails,
> bevor du es erneut versuchst."

Link it to the customer's orders. Keep the existing handling for the 409 (not yet released, out of
stock) and 422 (upsell offer): those happen before any charge.

Disable all pay buttons from the click until the flow ends, so that one cart can't create two orders.

## 5. PayPal

Same as today's submit with `paymentMethod: 'PAYPAL'`, then redirect to `checkoutUrl`. The normal
button stays as "other payment methods" (card, Klarna and so on) and sends no method.

## 6. Button

Use Apple's own button (`appearance: -apple-pay-button; -apple-pay-button-type: buy`). Apple's
guidelines don't allow a home-made one. Place Apple Pay and PayPal above the normal button.

German law requires an order button that clearly says the click costs money. Have the wording and
the price summary next to the new buttons checked before launch.

## 7. Setup before it can work

1. Mollie dashboard: enable Apple Pay and PayPal, and register the domain for Apple Pay.
2. Publish the `.well-known` file. `https://enunas.com/.well-known/apple-developer-merchantid-domain-association`
   has to return the file itself, not a redirect or a 404 page.
3. Backend secret `MOLLIE_APPLE_PAY_DOMAIN=enunas.com`.
4. The domain has to match the one in the browser's address bar, so `www.enunas.com` has to redirect
   to `enunas.com` (or register and configure the one you actually use).

`localhost` can't run Apple Pay. Test on the registered HTTPS domain with Safari and a card in
Apple Wallet.

## 8. Tests

- `lib/applePay.ts` with a fake `ApplePaySession`: success, `PAYMENT_DECLINED`, unclear error,
  failed merchant validation, cancel.
- The button is hidden when `ApplePaySession` is missing.
- HOSTED sends neither new field; PAYPAL sends only `paymentMethod`.
- By hand on an iPhone: pay, cancel the sheet, change the discount code and check the sheet total.

Nothing here has been tried against real Mollie or Apple yet: the backend tests use a mocked
payment provider.
