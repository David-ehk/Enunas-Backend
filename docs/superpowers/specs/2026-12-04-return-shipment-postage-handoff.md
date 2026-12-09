# Backend handoff — customer return tracking number & return postage for faulty goods

Date: 2026-12-04 · Frontend: done (calls below are live in the UI and fail gracefully until shipped)

## Decisions (product owner)

- **No return labels.** Customers ship returns themselves to the brand's frozen `shipToAddress`.
- **Customer enters carrier + tracking number** after the return exists; editable until the refund is released.
- **Faulty goods** (`DAMAGED`, `DEFECTIVE`, `NOT_AS_DESCRIBED`): the customer may enter the postage they paid.
  The **admin decides** on release whether it is refunded on top (§439 Abs. 2 BGB). No photo upload (not MVP).
- Brand never decides on a return; brand only confirms receipt.

## 1. Customer: save shipment

`PUT /orders/{orderId}/returns/{returnNumber}/shipment` — CUSTOMER, must own the order.

```json
{ "carrier": "DHL", "trackingNumber": "003404341234", "postageCost": 5.49 }
```

| Rule | Response |
|---|---|
| return not on this order / not the caller's | 404 |
| return status not `REQUESTED`/`APPROVED`, or `refundState` not null | 409 |
| `carrier` blank, `trackingNumber` blank or > 64 chars | 400 |
| `postageCost` present but reason not faulty → **ignore it** (store null) | 200 |
| `postageCost` ≤ 0 or > 100.00, more than 2 decimals | 400 |
| ok — overwrite all three fields, set `customerShipmentAt = now` | 200 `OrderResponseDto` |

Frontend strips spaces from the tracking number and sends `postageCost` only for faulty reasons.

## 2. `ReturnSummaryDto` — new fields (customer, brand and admin views)

| Field | Type | Notes |
|---|---|---|
| `customerCarrier` | string \| null | |
| `customerTrackingNumber` | string \| null | |
| `customerPostageCost` | decimal \| null | claim, faulty reasons only. Brand view: may be omitted |
| `customerShipmentAt` | timestamp \| null | |
| `refundPostageAmount` | decimal \| null | what was actually refunded for postage |

Migration: five nullable columns on the return table. No backfill.

## 3. Refund preview — `GET /admin/returns/{n}/refund-preview` (and order-level preview entries)

| Field | Type | Notes |
|---|---|---|
| `postageClaimed` | decimal \| null | `customerPostageCost` when not yet stored; **not** included in `total` |
| `postageAmount` | decimal \| null | once `stored`: the postage part already **inside** `total` |

## 4. Release — `POST /admin/returns/{n}/release-refund`

Body gains optional `"reimbursePostage": true` (combinable with `overrideReason`).

- When true and `customerPostageCost` is set: Mollie amount = computed total + `customerPostageCost`;
  persist `refundPostageAmount`. When true and no claim: ignore.
- **Mollie cap:** a refund cannot exceed the payment's remaining refundable amount. If total + postage
  exceeds it → `409` with message `"Rücksendekosten übersteigen den erstattbaren Betrag"` and nothing is sent.
- **Resend (FAILED)** must reuse the stored amount including `refundPostageAmount`; the flag is ignored.
- Ledger/payout: postage is an **Enunas cost**, not deducted from the brand's payout
  (unless finance decides otherwise — flag for review).

## Frontend references

- `lib/returnShipment.ts` (+ tests) — validation, eligibility, release total
- `lib/api/modules/returnsApi.ts` → `updateShipment`
- `lib/api/modules/adminReturnsApi.ts` → `releaseRefund(n, reason, { reimbursePostage })`
- UI: `app/(root)/account/components/ReturnShipment.tsx`, admin `Returns.tsx` + `RefundReleaseDialog.tsx`, vendor `VendorReturns.tsx`
