# No lost Apple Pay charges (ISS-0059) - design

Date: 2026-12-20 - production (money path) - approved by the user as the four fixes of ISS-0059

## Intent

Apple Pay charges the card while `POST /orders` runs. If Mollie's answer is lost, we never store the
payment id, the webhook can't find the order, the order expires and nobody refunds. This must be
closed before the Apple Pay button goes live.

## Design

1. **Linking.** Every Mollie payment is created with metadata `{"orderNumber": "ENS-..."}`. When the
   webhook gets a payment id we don't know, it fetches the payment, reads the order number, checks the
   amount, stores the id on that order's payment row and continues with today's confirmation. The
   existing code then marks the order PAID, or refunds automatically if it was already cancelled.
2. **`PAYMENT_UNCLEAR`.** An Apple Pay failure that may have charged the card gets this error code and
   its own text, so the frontend doesn't invite a second payment.
3. **`canceled` and `expired`** in an Apple Pay create response count as declined, like `failed`.
4. **20 second timeout** per Mollie HTTP request, so a hanging call ends and is logged.

Webhook rules for an unknown payment id:

| Mollie says | Answer |
|---|---|
| Payment can't be fetched, or it carries no order number we know | 404, Mollie retries (as today) |
| Not paid | 200, store nothing. Mollie calls again when the status changes. |
| Paid, amount differs | 400 and the existing AMOUNT MISMATCH error log; store nothing |
| Paid, our row has no payment id | store the id, then the normal confirmation |
| Paid, our row has a different payment id | error log `UNLINKED_PAYMENT`, 200; a person must refund it |

Checkout (step 3) and webhook may store the id at the same time. Both use one conditional update,
"set it if it is still empty", which also raises the entity version. Finding the same id already
stored is success. No order lock in checkout: `lockFresh` would clear the session the response needs.

## Considered and rejected

- Scheduled reconciliation job over Mollie's payment list: more code, slower, same result.
- Only alerting on the log markers: the customer stays charged until someone looks.
- Different expiry mail for Apple Pay: the late webhook now refunds and sends its own mail.

## Not changed

The webhook stays the only path that marks an order PAID. Prices, ledger, refunds, stock and the
hosted checkout behaviour stay as they are. No migration.

## Open risk

A payment id we don't know now costs one Mollie lookup per webhook call. The endpoint is public, as
before. Nothing here is verified against real Mollie.
