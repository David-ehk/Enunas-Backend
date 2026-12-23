# Withdrawal (Widerruf): brand answer and customer emails

Status: approved by the user on 2026-12-23, with the change below. Date: 2026-12-23. Repos: `EnunasBackend` and `C:\dev\enunas`.

## Change of 2026-12-23 (binding, overrides everything below that disagrees)

The user decided: **the brand's answer never moves money. Only the admin's click on "Erstatten" does.**

1. **Withdrawal received.** The brand sees "Storniert (Widerruf)" on the order at once and gets an email.
   The customer gets email 1.
2. **"Nicht versendet"** (own open items only). The answer is stored on the items, which can never be
   shipped afterwards. The customer gets email 2a: nothing was shipped, the refund is being processed.
   No amount and no "refunded" in it. The admin sees "Nicht versendet: kann erstattet werden" and an
   active "Erstatten" button.
3. **"Schon versendet"** (carrier and tracking number). The customer gets email 2b instead of the normal
   shipping mail. The admin sees "Versendet: auf Rücksendung warten". The refund runs through the return,
   after the brand confirmed receipt.
4. **No answer yet.** The admin sees "Wartet auf Antwort der Marke" and can still refund after a
   confirmation dialog.
5. **Email 3, "refunded"**, goes out only after Mollie accepted the refund and it is recorded. It replaces
   the general "Artikel storniert" mail to the customer for withdrawn items, also after a reconcile.

Consequences settled here:
- **The answer needs a column:** `order_items.not_shipped_confirmed_at` (V61). "No database change" below is void.
- **Refund per item, not per declaration.** `POST /admin/withdrawals/{id}/refund` takes
  `{ "itemIds": [..], "withoutBrandAnswer": false }`. An item whose brand has not answered is refused with
  409 unless `withoutBrandAnswer` is true. So refunding brand A never refunds a brand B that is silent.
- **Confirmed items stay refundable** when the brand later ships its other items, and after the order
  became SHIPPED or DELIVERED. They count as neither shipped nor returnable, and do not hold up the
  order status.
- The brand's confirmation dialog says that the items can no longer be shipped, not that money is refunded.
- Failure cases about Mollie apply to the admin's click, not to the brand's answer.

## Change of 2026-12-24, after grilling (binding, together with the change of 2026-12-23)

The user confirmed on 2026-12-24: the customer pays the return postage, the admin list shows the refund due date (14 days after receipt, no reminder mail).

- G1 (2B, Task 4) "Money back once the brand has received it" is too narrow. AGB (agbs/page.tsx:49) and § 357 BGB also count proven dispatch. Every mail that says it (withdrawal-shipped.html, withdrawal-received.html) must say: as soon as the brand has the goods back or you have shown that you sent them. The admin can already refund an APPROVED return early (ReturnRefundService:268).
- G2 (2B, Task 4) Mails 1 and 2b say that the customer pays the return postage, as in the AGB (page.tsx:48).
- G3 (Task 4) The admin mail line for shipped items, "Retoure nach Zustellung anlegen", becomes wrong with Task 5. New meaning: the return opens by itself when the order is set to delivered.
- G4 (Task 3) claim(): confirmed items also from SHIPPED, DELIVERED and the RETURN_ statuses, never from CANCELLED or REFUNDED. ITEM_CANCELLABLE itself stays unchanged for all other items.
- G5 (Task 3) finalizeClaim: with existing returns, run the return status sync afterwards. Test: brand B's return is refunded first, then confirmed item A is refunded: order becomes REFUNDED, not stuck in RETURN_RECEIVED.
- G6 (Task 3) releaseClaim logs ITEM_CANCEL_ABORTED_AFTER_SHIPMENT for a shipped brand. For confirmed items that is a false alarm: skip it.
- G7 (Task 4) `withdrawal` on the cancelled event is computed in finalizeClaim from the declarations, so the generic admin cancel and reconcile RECORD also send the right mail. A claim mixing withdrawn and other items keeps today's mail.
- G8 A wrong "Nicht versendet" cannot be undone. The refund reverses the brand's sale, so the brand carries the loss, not Enunas. The dialog already warns.
- G9 During an admin escalation (SHIPPING_PROBLEM, AWAITING_ADMIN, MANUAL_REVIEW) the brand's answer gets a 409. The admin moves the order back to PAID or refunds without the answer. Check the message in the browser gate.
- G10 A refused or lost parcel: the admin sets DELIVERED, which opens the return. No extra path.
- G11 (2B) toBrandScopedDto (OrderService about line 1575) must not return buyerEmail: with order number and email a brand can submit the public withdrawal in the customer's name, also for another brand's items. No vendor screen uses it. Test: GET /brand/orders and the ship and not-shipped responses contain no buyer email; the admin and customer views keep it.
- G12 (Task 5) requestWithdrawalReturns throws 409 when the brand already has a return past REQUESTED, so the whole withdrawal is refused and no declaration is stored. A withdrawal inside the period must always be stored. For withdrawals, skip the blocked brand instead of throwing; the customer's receipt goes out, and the admin mail says that the return for these items must be opened once the running one is finished. The customer's own return request keeps its 409. Same path on delivery: marking DELIVERED must never fail because of it. Tests: withdrawal with an APPROVED return of the same brand is stored and mailed; mixed brands open only the free one.

## Intent

When a customer uses "Vertrag widerrufen", they must know at every step what happens to their
money and their parcel. Today they get a plain receipt, and what follows depends on the brand telling
the admin by hand. If the brand enters a tracking number after the withdrawal, the customer gets the
normal "your order is on its way" mail, as if the withdrawal had been ignored.

## Goals

- The customer gets a designed confirmation as soon as the withdrawal is received.
- The brand sees the withdrawn items as **Storniert** and answers in its portal: not shipped, or
  already shipped with a tracking number.
- Each answer sends the customer the matching second email.
- "Not shipped" refunds at once, without the admin.

## Non-goals

- No reminder to brands that do not answer. The admin keeps the "Erstatten" button for them.
- No change to who approves a return, to partial-quantity withdrawal, or to the account page.
- No final legal wording. The mail texts stay marked for the lawyer's review.

## Must never happen

- Money refunded and tracking accepted for the same item.
- A refund mail before Mollie has accepted the refund.
- One brand's answer changing or revealing anything about another brand's items.

## Behaviour

"Withdrawn" below means: on a withdrawal declaration. "Open" means: withdrawn, this brand has not
shipped, and the item is not cancelled or being cancelled.

### 1. Customer submits the withdrawal: email 1

Designed template. Contains the order number, date and time (Berlin) and the withdrawn items, grouped
by what happens next:

| Item state | Text in the email |
|---|---|
| Not shipped | We are checking with the brand whether the parcel has left. You get another email. |
| Shipped | It is already on its way. Send it back after it arrives, to the address shown. You get your money back once the brand has received it. |
| Delivered | Send it back to the address shown, with the return number shown. You get your money back once the brand has received it. |

An item already shipped or delivered needs no brand answer, so email 1 is the only withdrawal email
for it. This also fixes a gap: the website says this email contains the return instructions, and
today it does not.

The mails to the brand and the admin keep their content. The brand mail links to `/dashboard/vendor`
and names the two buttons. The admin mail says that the brand can now answer itself.

### 2. What the brand sees

On the order in "Fulfillment", each open item shows **Storniert (Widerruf)**. The order offers:

```
Bestellung ENS-2026-ABC123                      Storniert (Widerruf)
  Wool Trench, Schwarz, M                        vom Kunden widerrufen
  Hast du diese Artikel schon versendet?
  [ Nicht versendet ]   [ Schon versendet: Sendungsnummer eintragen ]
```

The normal "Versenden" button is hidden until the brand has answered.

### 3. "Nicht versendet": email 2a

- A confirmation dialog says that the customer is refunded at once and that this cannot be undone.
- The brand's open items are cancelled and refunded through the existing item cancellation (Mollie
  refund, ledger reversal, shipping cost if the brand has nothing left on the order).
- Once the refund is recorded, the customer gets: the brand has not shipped, your withdrawal is
  complete, you get X EUR back, 5-10 working days depending on the bank. It replaces the general
  "Artikel storniert" mail for withdrawn items, also when the admin clicked "Erstatten".
- Afterwards the items show **Storniert, erstattet**. A tracking number is no longer accepted.
- The brand's other, not withdrawn items on the order can be shipped as usual.

### 4. "Schon versendet": email 2b

- The brand enters carrier and tracking number in the existing dialog. No refund happens.
- The customer gets: your parcel was already on its way when your withdrawal arrived. Tracking details.
  Please send it back after it arrives, to the address shown. You get your money back once the brand
  has received it.
- This replaces the normal shipping mail for the withdrawn items. If the parcel also holds items that
  were not withdrawn, the customer gets the normal shipping mail for those.
- The items show **Versendet, Rücksendung erwartet**.
- The same mail goes out when the admin marks the order as shipped (without tracking details).

### 5. Delivery and return

When the order becomes DELIVERED, a return is opened automatically for every withdrawn, shipped item
that has none yet. Today the admin has to remember this. From there everything is as today: the
admin approves, the brand confirms receipt, the refund follows.

The return is **not** opened earlier, because opening one moves the whole order to RETURN_REQUESTED.
Other brands could then no longer ship, and the delivery date that starts the 14 days would never be set.

### Several brands

Every brand answers only for its own items. The customer gets one second email per brand.

## Failure cases

| Case | Result |
|---|---|
| Mollie rejects the refund | Items stay open, the brand sees an error and can retry, no customer email |
| Refund outcome unknown | Existing stuck-claim handling: the admin reconciles, email 2a goes out then |
| Both buttons at the same time, or brand and admin together | The order lock lets one win, the other gets 409 |
| Brand uses the normal ship call while items are open | 409 that asks for the answer first |
| Brand has no complete return address | The email tells the customer to write to info@enunas.com, no half address |
| An email cannot be sent | Logged as `EMAIL_DELIVERY_FAILURE`, the action itself stays valid (ISS-0067) |

## Interface

- `POST /brand/orders/{orderId}/withdrawal/not-shipped`: no body, returns the brand's order view.
  409 if nothing is open. An order without own items is refused as on the other brand endpoints.
- `POST /brand/orders/{orderId}/ship`: new optional field `withdrawnItemsShipped`. It must be `true`
  while the brand has open items, otherwise 409.
- Brand order view: each item gets `withdrawn` (boolean). Shipment and cancellation state are already
  there, so the frontend can derive every label above.
- No database change: the state follows from the declaration, the shipment and the cancellation.

## Constraints

- Refunds go through the existing item cancellation only, no second path that moves money.
- Item cancellation is currently admin-only. Brands get access only through the new endpoint, which
  picks the items itself and accepts no item ids.
- Customer-facing text is German, uses "du" and the shared email layout.
- Every new template gets a sample in `EmailTemplatesTest`, and its links must be real frontend pages.

## Approaches

1. **Brand's answer refunds at once (chosen by the user).** No waiting for the admin. Cost: a wrong
   click gives the customer both money and goods, hence the confirmation dialog.
2. **Admin still clicks "Erstatten".** More control, but it delays refund and email, and the admin has
   no information the brand does not have.

For the return of a parcel on its way: opening it on delivery (chosen, see section 5) against opening
it at once, which would need the order status rules and the refund code to change.

## Tests

Backend integration tests: not shipped refunds only the brand's open items; ship without the flag is
409; ship with the flag sends email 2b and no normal mail; mixed order sends both; two brands stay
separate; tracking after a refund is refused; Mollie rejection sends no mail; delivery opens the return
once; the admin's "Erstatten" sends email 2a. Run the full backend suite, not only the email tests.
Frontend: labels and buttons per state, normal ship button hidden while open.

## Rollout

Backend first, then the frontend directly after. In between, a brand cannot ship an order with an open
withdrawal, everything else works.

## Left to the builder

Class and template names, exact German wording, how the frontend components are split.
