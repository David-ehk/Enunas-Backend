# Withdrawal Brand Answer Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The brand answers a withdrawal in its portal, the customer gets the matching email, and only the admin's click refunds.

**Architecture:** The answer is a timestamp on `order_items`. `OrderItem.isShippable()` (not cancelled, not confirmed as unshipped) replaces "active" wherever the code asks "does this still go into a parcel". Refunds keep running only through `OrderItemCancellationService`.

**Tech Stack:** Java 21, Spring Boot, Flyway, Testcontainers. Next.js 16, TypeScript, Vitest.

**Spec:** `docs/superpowers/specs/2026-12-23-withdrawal-emails-and-brand-answer-design.md` (backend repository). Its section "Change of 2026-12-23" wins over the rest.

## Global Constraints

- Only the admin's refund call moves money. The brand's answer never calls the payment provider.
- Never both: refund as "not shipped" and accepted tracking for the same item. Every write takes `OrderLock.lockFresh` first.
- One brand never sees or changes another brand's items.
- The "refunded" email goes out only after the refund is recorded (AFTER_COMMIT of `finalizeClaim`).
- Customer texts: German, "du", shared email layout. No em dashes in new texts. A failed email is logged as `EMAIL_DELIVERY_FAILURE type=… order=…` and never undoes the action.
- HTML in emails is escaped through the `EmailTemplates` helpers.
- State conflicts throw `IllegalStateException` (409).
- Exact labels: "Storniert (Widerruf)", "Nicht versendet", "Schon versendet", "Nicht versendet: kann erstattet werden", "Versendet: auf Rücksendung warten", "Wartet auf Antwort der Marke", "Erstatten".
- Shortest diff that passes the tests. No refactoring of code the task does not need.
- Never weaken or delete a test. Tests whose requirement the spec changed are named in the task.

- Spec section "Change of 2026-12-24" binds: Task 3 = G4, G5, G6. Task 4 = G1, G2, G3, G7. Task 5 = G12. Task 2B = G1, G2, G11.

## Review Focus

- Brand confirms item A, ships item B, order gets delivered: A must still be refundable, not returnable. (Task 3)
- Admin refunds brand A while brand B has not answered: B untouched. (Task 3)
- Brand double-clicks "Nicht versendet": second call 409, one email. (Task 1)
- Brand name or product name with `<` or `&` in an email: escaped. (Task 4)
- Admin marks the order SHIPPED while items are confirmed as unshipped: those items get no shipment and no shipping email. (Task 2)

---

### Task 1: Store the brand's "Nicht versendet" (backend)

**Files:**
- Create: `backend/src/main/resources/db/migration/V61__order_item_not_shipped_confirmed.sql`
- Modify: `order/OrderItem.java`, `order/Order.java`, `order/OrderShipmentRollup.java`, `order/OrderService.java`, `order/BrandPartnerOrderController.java`, `order/dto/OrderItemResponseDto.java`, `order/ReturnRefundService.java:352`
- Test: `order/integration/WithdrawalBrandAnswerIntegrationTest.java` (extends `AbstractReturnRefundIntegrationTest`)

**Interfaces (produces):**
- Column `order_items.not_shipped_confirmed_at TIMESTAMP NULL`, field `LocalDateTime notShippedConfirmedAt`
- `boolean OrderItem.isShippable()`: `!isCancelled() && notShippedConfirmedAt == null`
- `List<OrderItem> Order.shippableItemsOf(Long brandId)`
- `private List<OrderItem> OrderService.openWithdrawnItems(Order, Long brandId)`: shippable items of the brand that are in `WithdrawalDeclarationRepository.findWithdrawnItemIds`, empty if `brandShipped`
- `OrderResponseDto OrderService.confirmWithdrawnNotShipped(Long orderId, User brandPartner)`, `POST /brand/orders/{orderId}/withdrawal/not-shipped`, no body
- `record WithdrawalNotShippedEvent(String buyerEmail, String orderNumber, String brandName, List<OrderItemLine> items)` in package `order`, published by it (listener: Task 4)
- `OrderItemResponseDto`: `boolean withdrawn`, `boolean notShippedConfirmed`, filled in brand, customer and admin views

- [ ] Write tests, each through HTTP:
  - `notShipped_marksOnlyThisBrandsOpenItems_andMovesNoMoney`: withdraw a1 and b1, brand A answers: 200, a1 confirmed, b1 and a2 not, `paymentProvider` never refunds, a1 not cancelled, response shows a1 `withdrawn=true, notShippedConfirmed=true` and no item of brand B
  - `notShipped_twice_is409`, `notShipped_withoutWithdrawal_is409`, `notShipped_afterShipping_is409`
  - `notShipped_foreignBrand_isRefused` with the same status as the ship endpoint gives a brand without items, `notShipped_asCustomer_is403`
  - `allItemsConfirmed_shipIs409`, `restCanStillBeShipped`: after confirming a1, shipping works and the dispatch email lists a2, not a1
  - `confirmedBrandDoesNotHoldUpTheOrder`: brand A confirms all its items, B ships: order status SHIPPED
  - `confirmedItem_cannotBeReturned`: after delivery a return for it is 409 and a whole-order return leaves it out
- [ ] Run `./mvnw -B test -Dtest=WithdrawalBrandAnswerIntegrationTest`, expect failures (404 and missing column)
- [ ] Implement. Use `shippableItemsOf`/`isShippable` in `assertBrandHasActiveItems`, `brandsOnOrder`, `publishShipmentConfirmed`, `doRequestReturn` (both branches) and `ReturnRefundService:352`. Leave `activeItemsOf` in `OrderItemCancellationService`. Call `syncShipmentStatus` after confirming. Load withdrawn ids once per page, in `OrderRelations`.
- [ ] Run the new class plus `ShippingWithCancelledItemsIntegrationTest`, `WithdrawalSubmitIntegrationTest` and the return tests, expect PASS
- [ ] Commit `feat: brand confirms withdrawn items were not shipped`

### Task 2: "Schon versendet" and the shipping emails (backend)

**Files:**
- Modify: `order/dto/ShipmentConfirmationDto.java`, `order/OrderService.java` (`confirmShipment`, `bulkMarkAllBrandsShipped`, `publishShipmentConfirmed`)
- Create: `order/WithdrawnItemsShippedEvent.java`, `order/WithdrawnItemsShippedEmailListener.java`, `resources/email/templates/withdrawal-shipped.html`
- Test: `WithdrawalBrandAnswerIntegrationTest`, `user/EmailTemplatesTest.java` (sample)

**Interfaces:**
- Consumes: `openWithdrawnItems`, `shippableItemsOf` (Task 1)
- Produces: `ShipmentConfirmationDto.withdrawnItemsShipped` (`boolean`, default false)
- `record WithdrawnItemsShippedEvent(String buyerEmail, String orderNumber, String brandName, String carrier, String trackingNumber, List<OrderItemLine> items, String returnAddress)`; `returnAddress` is null when `BrandReturnAddress.of(brand).isRoutable()` is false

- [ ] Write tests:
  - `ship_withOpenWithdrawal_withoutFlag_is409`, no shipment row
  - `ship_withFlag_sendsReturnMailInsteadOfShippingMail`: exactly one customer mail after shipping, contains the tracking number and the brand's return address, subject does not contain "ist unterwegs"
  - `ship_mixedOrder_sendsBoth`: a1 withdrawn, a2 not: return mail names only a1, shipping mail only a2
  - `ship_brandWithoutReturnAddress_namesInfoAddress`: contains `info@enunas.com`, no address block
  - `adminMarksShipped_sendsReturnMail_andSkipsConfirmedItems`
- [ ] Run, expect FAIL. Implement. Subject: `Dein Paket zu Bestellung {n} war schon unterwegs`. Text: the parcel was already on its way when the withdrawal arrived; send it back after it arrives, to the address shown; money back once the brand has received it.
- [ ] Run the class and `EmailTemplatesTest`, expect PASS. Commit `feat: withdrawn items that already shipped get return instructions`

### Task 2B: Follow-ups of Tasks 1 and 2 (backend)

G numbers: spec section "Change of 2026-12-24".

- [ ] (a) `openWithdrawnItems` uses `orderShipmentRepository.brandShipped`
- [ ] (b) Test: brand B ships first, then A confirms all its items: order is SHIPPED
- [ ] (c) `FounderNoteService` (about line 155) uses `isShippable()`, with a test
- [ ] (d) `OrderItem`: `notShippedConfirmedAt` stands with the other columns
- [ ] (e) G1 and G2 in `withdrawal-shipped.html`, asserted in the integration test
- [ ] (f) G11: brand responses carry no buyer email, with tests

### Task 3: Refund only on the admin's click, per item (backend)

**Files:**
- Create: `withdrawal/WithdrawalRefundRequestDto.java`
- Modify: `withdrawal/WithdrawalController.java`, `WithdrawalService.java`, `WithdrawalItemDto.java`, `order/OrderItemCancellationService.java` (`claim`, `releaseClaim`), `order/ReturnOrderRepository.java`
- Test: `order/integration/WithdrawalRefundIntegrationTest.java`; adapt `WithdrawalSubmitIntegrationTest` `adminRefund_*` calls to the new body, because the spec changed the request

**Interfaces (produces):**
- `record WithdrawalRefundRequestDto(@NotEmpty Set<Long> itemIds, boolean withoutBrandAnswer)`
- `WithdrawalSummaryDto refund(Long declarationId, WithdrawalRefundRequestDto dto, User admin)`
- `WithdrawalItemDto` gains `Long brandId`, `boolean notShippedConfirmed`, `ReturnStatus returnStatus` (status of the newest return holding the item, else null)

- [ ] Write tests:
  - `refund_ofConfirmedItem_refundsOnce`: provider called once with the item's amount, second click 409
  - `refund_ofUnansweredItem_is409_unlessAdminInsists`: 409 and no provider call; with `withoutBrandAnswer=true` 200
  - `refund_ofBrandA_leavesSilentBrandBOpen`
  - `refund_itemOfAnotherDeclaration_is400`, `refund_emptyItemIds_is400`
  - `confirmedItem_isRefundable_afterBrandShippedTheRest`, and the same after the order is DELIVERED; the ledger reversal exists and `GET /admin/reconciliation` shows no drift
  - `unconfirmedItem_ofShippedBrand_isStillRefused` (409)
  - `shipAfterRefund_is409`, `notShippedAnswer_afterRefund_is409`
  - `mollieRejects_itemsStayOpen_andNoCustomerMail`, second click works
- [ ] Run, expect FAIL. Implement. In `claim`, when every target has `notShippedConfirmedAt`, skip the `brandShipped` refusal and also allow SHIPPED, DELIVERED and the return statuses. An item with `notShippedConfirmedAt` always has `Status.NOT_SHIPPED` in `itemsOf`. Check `withoutBrandAnswer` inside the claim path's lock or re-check there, so an answer given meanwhile is not bypassed.
- [ ] Run both withdrawal classes and all `*ItemCancellation*` tests, expect PASS. Commit `feat: refund withdrawn items per item after the brand's answer`

### Task 4: Withdrawal emails (backend)

**Files:**
- Modify: `withdrawal/WithdrawalEmailListener.java`, `WithdrawalReceivedEvent.java`, `WithdrawalService.submit`, `order/OrderItemsCancelledEvent.java`, `OrderItemsCancelledEmailListener.java`, `OrderItemCancellationService.finalizeClaim`
- Create: `order/WithdrawalNotShippedEmailListener.java`, templates `withdrawal-received.html`, `withdrawal-not-shipped.html`, `withdrawal-refunded.html`
- Test: `WithdrawalEmailListenerTest`, `EmailTemplatesTest`, `WithdrawalSubmitIntegrationTest` (receipt is now an HTML mail: read it through `sendHtmlEmail`, same assertions), `WithdrawalRefundIntegrationTest`

- [ ] Write tests:
  - receipt: Berlin time, order number, items grouped by state with the spec's three texts; delivered group shows return number and address; shipped group shows address; brand without address: `info@enunas.com`; a product named `<b>x</b>` arrives escaped
  - brand mail names "Nicht versendet" and "Schon versendet" and links to `/dashboard/vendor`; admin mail says the brand can answer itself and names "Erstatten"
  - not shipped: exactly one customer mail, says nothing was shipped and the refund is being processed, does not contain "erstattet haben" or an amount
  - refunded: exactly one customer mail with the amount and "5 bis 10 Werktage", no "storniert" mail to the customer, the brand mail unchanged; a cancellation without withdrawal keeps today's mail
- [ ] Run, expect FAIL. Implement. `OrderItemsCancelledEvent` gains `boolean withdrawal`: every item of the claim is withdrawn. Subjects: `Eingangsbestätigung deines Widerrufs` (unchanged), `Bestellung {n}: Es wurde nichts versendet`, `Erstattung zu deinem Widerruf, Bestellung {n}`.
- [ ] Run, expect PASS. Commit `feat: designed withdrawal emails`

### Task 5: Open the return on delivery (backend)

**Files:** Modify `order/OrderService.updateOrderStatus`. Test: `WithdrawalBrandAnswerIntegrationTest`.

- [ ] Write tests: `delivered_opensOneReturnPerBrandForWithdrawnShippedItems` (reason WITHDRAWAL, only withdrawn items, `delivered_at` set, order RETURN_REQUESTED, response shows it), `delivered_withoutWithdrawal_opensNone`, `delivered_leavesConfirmedAndCancelledItemsOut`, `delivered_twice_opensNoSecondReturn`
- [ ] Run, expect FAIL. Implement with `requestWithdrawalReturns` after the status is saved, only on the first move to DELIVERED
- [ ] Run the class, then the full suite, expect PASS. Commit `feat: open the return for withdrawn items on delivery`

### Task 6: Admin dashboard (frontend)

**Files:**
- Modify: `lib/api/modules/withdrawalApi.ts`, `lib/withdrawal.ts`, `lib/withdrawalCopy.ts`, `app/(dashboard)/dashboard/admin/_components/Withdrawals.tsx`
- Test: `lib/withdrawal.test.ts`, `lib/api/modules/withdrawalApi.test.ts`

**Interfaces (consumes the Task 3 API):** `WithdrawalLookupItem` gains `brandId: number`, `notShippedConfirmed: boolean`, `returnStatus: string | null`; `adminRefund(id, itemIds: number[], withoutBrandAnswer: boolean)`

**Produces:** `refundGroups(items): { key: string; brandName: string; itemIds: number[]; answered: boolean }[]` (open items only, grouped by brand and answered)

- [ ] Write tests: `adminItemStatusText` returns "erstattet" for CANCELLED or returnStatus REFUNDED, "Nicht versendet: kann erstattet werden", "Wartet auf Antwort der Marke", "Versendet: auf Rücksendung warten" for SHIPPED and DELIVERED, "Rücksendung erhalten: unter Rückgaben erstatten" for returnStatus RECEIVED; `refundGroups` separates brands and answered from unanswered; `adminRefund` sends the exact body
- [ ] Run `pnpm run test:run lib/withdrawal.test.ts lib/api/modules/withdrawalApi.test.ts`, expect FAIL
- [ ] Implement: one "Erstatten" button per group, filled for answered groups, outlined for unanswered ones. Dialog text answered: "Die Marke hat bestätigt, dass nichts versendet wurde. Jetzt erstatten?" Unanswered: "Die Marke hat noch nicht geantwortet. Wenn das Paket schon unterwegs ist, verlierst du Ware und Geld. Trotzdem erstatten?" Row highlight when an answered group exists. Customer texts in `withdrawalCopy`: NOT_SHIPPED "noch nicht versendet, wir fragen bei der Marke nach".
- [ ] Run the tests and `pnpm run build`, expect PASS. Commit `feat: refund withdrawals by the brand's answer`

### Task 7: Brand portal (frontend)

**Files:**
- Create: `lib/brandWithdrawal.ts`, `lib/brandWithdrawal.test.ts`
- Modify: `types/api.ts` (`ApiOrderItem.withdrawn?`, `notShippedConfirmed?`), `lib/api/modules/brandApi.ts`, `app/(dashboard)/dashboard/vendor/_components/Fulfillment.tsx`

**Interfaces (consumes):** `POST /brand/orders/{id}/withdrawal/not-shipped`; `ship` body field `withdrawnItemsShipped`

**Produces:** `openWithdrawnItems(order, brandId): ApiOrderItem[]`, `canShipNormally(order, brandId): boolean`, `withdrawnItemLabel(item, brandShipped: boolean): string | null`, `brandApi.orders.confirmNotShipped(orderId)`

- [ ] Write tests: open means withdrawn, active, not confirmed, brand not shipped; `canShipNormally` is false while items are open and when every remaining item is confirmed, true for a mixed order after the answer; labels "Storniert (Widerruf)" (open), "Storniert, Erstattung läuft" (confirmed), "Storniert, erstattet" (CANCELLED), "Versendet, Rücksendung erwartet" (shipped), null when not withdrawn
- [ ] Run, expect FAIL. Implement: in the row, open items replace "Versenden" with the two buttons and show the badge "Storniert (Widerruf)" without expanding. "Nicht versendet" opens a confirmation dialog: "Du bestätigst, dass diese Artikel nicht versendet wurden. Danach kannst du sie nicht mehr versenden." listing the items. "Schon versendet" opens the existing `ShipModal`, sending `withdrawnItemsShipped: true`. `ShipModal` lists only items that go into the parcel. "Versandbereit" counts only orders where the brand still has something to ship or answer. On 409 show the message and reload. Usable at 390 px.
- [ ] Run the tests, `pnpm run test:run` and `pnpm run build`, expect PASS. Commit `feat: brand answers a withdrawal in its portal`

Tasks 6 and 7 touch another repository and no backend file, so they may run beside Tasks 1 to 5. Deploy backend first, frontend directly after.
