# Frontend handoff: post-purchase upsell offer

The backend now owns the whole "Exklusiv für dich" offer: whether a customer gets one, which
product, the 10-minute deadline, and the discount. The frontend only renders what it gets back.
Remove the client-side `Math.random() < 0.2`, the hardcoded listing, the browser countdown storage
and the `UPSELL10` handoff. The `UPSELL10` code is deactivated by migration V38.

Settings: `GET`/`PUT /admin/upsell/settings` with `{ "enabled": boolean, "chancePercent": 1-100 }` (ADMIN, default **false** and 20; `PUT` needs both). While it's off,
`POST` always answers `{ "eligible": false }`, so the frontend can ship before the flag is turned on.

All endpoints need a CUSTOMER token, and the customer must own the order.

## 1. Roll the offer (order confirmation page)

`POST /orders/{orderNumber}/upsell-offer` (no body)

Idempotent. The first call for a paid order rolls once (`chancePercent`) and stores the result, and every
later call returns that same result with the same `expiresAt`. Reloading never re-rolls and never
resets the timer, so it's safe to call on every render of the confirmation page.

```json
{
  "eligible": true,
  "offerId": 123,
  "status": "OFFERED",
  "percent": 10,
  "expiresAt": "2026-11-23T14:10:00Z",
  "serverNow": "2026-11-23T14:00:03Z",
  "product": { "...": "full ProductResponseDto" },
  "listingId": 456,
  "listPrice": 420.00,
  "offerPrice": 378.00
}
```

- `eligible: false`: show nothing. If the order isn't paid yet (webhook not in), the feature is
  off, or the order itself was an upsell purchase, nothing is stored and a later call may still
  roll. A lost roll is stored as `status: "NOT_ELIGIBLE"` and stays that way.
- `status`: `OFFERED | EXPIRED | REDEEMED | NOT_ELIGIBLE`. An offer past `expiresAt` comes back
  `EXPIRED`. Hide the card or show it as expired.
- **Countdown:** `remaining = expiresAt − serverNow`, counted down locally from the moment the
  response arrived. Don't compare `expiresAt` against the browser clock directly, because the
  client clock may be skewed.
- The offered product is never one this customer has ever bought (any paid order, including
  returned, refunded, or cancelled-after-payment ones), never on sale, and in stock. If no product
  qualifies, the customer simply gets no offer (`NOT_ELIGIBLE`).
- `product` is `null` if the product has since left the storefront. Hide the card in that case.
- `listPrice` / `offerPrice` are for one unit of `listingId`. The customer may pick another
  size (another listing of the same product) on `/angebot`; the discount still applies.

| Status | Meaning |
|---|---|
| 403 | Order belongs to another customer |
| 404 | Unknown order number |

## 2. Read the offer (reload, `/angebot/[brand]/[slug]`)

`GET /orders/{orderNumber}/upsell-offer` returns the same body as above, or **404** if the order
was never rolled. Use this on `/angebot` and on reload so the countdown continues.

## 3. Checkout: `upsellOfferId`

`POST /orders/preview` and `POST /orders` accept an optional `upsellOfferId` in the body.

- The discount applies to **one unit** of the first cart line of the offered product, rounded to
  cents (HALF_UP). The rest of the cart is untouched.
- **Can't be combined with `discountCode`.** Sending both returns **422** "Upsell-Angebot kann
  nicht mit einem Rabattcode kombiniert werden." from both endpoints.
- **Preview** with an offer that no longer applies (expired, redeemed, another customer's, the
  product isn't in the cart): **200** with `upsellError` set (German message) and figures
  *without* the discount. Show the message and don't present the offer price.
- **Order creation** with such an offer: **422** with the German message in `message`. Nothing
  is created.

New preview fields: `upsellOfferId`, `upsellDiscountAmount` (gross, included in
`discountAmount`), `upsellError`.

## 4. Order responses

`OrderResponseDto` has two new fields: `upsellOfferId` and `upsellDiscountAmount` (null when the
order didn't use an offer). For upsell orders, `discountCode` is null and `discountAmount` equals
`upsellDiscountAmount`.

The offer becomes `REDEEMED` only when the payment is confirmed by the webhook. If the payment
fails or is cancelled, the offer stays usable until `expiresAt`.

## Money model (backend only, for reference)

The 10 % is funded by the platform (same absorption as an ADMIN code): the brand payout is
computed on the undiscounted price. Products already on sale are never offered, so the 10 %
never stacks on a markdown.
