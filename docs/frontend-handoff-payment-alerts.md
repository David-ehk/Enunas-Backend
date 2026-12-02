# Frontend handoff: payment alerts (admin dashboard)

The backend flags money that went back to a customer without the app doing it: a **chargeback**,
or a **refund made directly in the Mollie dashboard**.

An alert books nothing. Sales, commission and the brand's balance are unchanged, and the brand's
payout is **not** blocked. Show open alerts prominently, and next to payout approval.

## Endpoints (admin token)

`GET /admin/payment-alerts` returns open alerts, newest first:

```json
[
  {
    "id": 1,
    "orderId": 42,
    "orderNumber": "ENS-2026-ABC123",
    "type": "CHARGEBACK",
    "providerReference": "chb_xxx",
    "amount": 119.00,
    "detectedAt": "2026-11-30T09:15:00",
    "resolvedAt": null,
    "resolvedByAdminEmail": null,
    "resolutionNote": null
  }
]
```

- `type`: `CHARGEBACK` or `EXTERNAL_REFUND`.
- `detectedAt` is UTC.

`POST /admin/payment-alerts/{id}/resolve` with `{"note": "what was done"}` (required, max 500)
closes the alert and returns it. It moves no money. Unknown id: 400. Already resolved: 409.

## Suggested texts

- `CHARGEBACK`: "The customer's bank took the money back. Check the order and the brand's
  payout before approving it."
- `EXTERNAL_REFUND`: "A refund was made outside the dashboard. The order and brand balance do
  not know about it."
- Resolve button: "Mark as handled" (not "Fix": it changes no money).
