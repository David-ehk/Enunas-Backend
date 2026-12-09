# Return Shipment Tracking & Faulty-Goods Postage Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Customers record carrier + tracking (+ postage for faulty goods) on their return; the admin can refund that postage on top when releasing the refund.

**Architecture:** Five nullable columns on `returns` (V49). A domain method on `ReturnOrder` owns the edit rules; a customer endpoint in `OrderController`/`OrderService` calls it under the order lock. `ReturnRefundService.claim` adds the postage to `refundAmount` (what Mollie, the payment-status rule and resends already use) but **not** to the `RefundQuote`, so the ledger, and with it the brand payout, never sees postage.

**Tech Stack:** Java 21, Spring Boot 4, JPA + Flyway, JUnit 5 + Testcontainers integration tests (`AbstractReturnRefundIntegrationTest`).

**Spec:** `docs/superpowers/specs/2026-12-04-return-shipment-postage-handoff.md`

## Global Constraints

- Paths below are relative to `backend/`. Run tests from `backend/` with `./mvnw test -Dtest=...`.
- Faulty reasons are exactly `DAMAGED`, `DEFECTIVE`, `NOT_AS_DESCRIBED`.
- Postage bounds: > 0, ≤ 100.00, at most 2 decimals. Tracking number ≤ 64 chars.
- Cap-exceeded message, verbatim: `Rücksendekosten übersteigen den erstattbaren Betrag` (409).
- Postage is never passed to `LedgerService` — `RefundQuote` stays postage-free.
- New migration is `V49__return_customer_shipment.sql`; never edit V0–V48.
- **No git commands.** The user stages and commits themselves; tasks end at green tests.
- Every implementer runs under `ponytail` (shortest diff, reuse existing helpers, no new dependencies).

## Review Focus

1. **Claim in flight:** a release claim sets `refundClaimKey` while `refundState` is still null. The shipment edit must 409 then, too — guard on `refundClaimKey != null`, not on `refundState` (Task 1 test).
2. **Provider rejects the postage refund:** `abandon` → `clearClaim` must also null `refundPostageAmount`, or a later release without postage reports a stale postage amount (Task 3 test).
3. **Resend after FAILED** reuses `refundAmount` incl. postage; the flag in the resend request is ignored (Task 3 test).
4. **Postage starves a later return:** on a multi-brand order, refunding postage on brand A's return eats into the cap left for brand B's goods. The spec accepts this (admin decides with the preview); the 409 must fire only when goods alone would fit (Task 3 test).
5. **Someone else's order → 404, not the existing 403** (`assertOwnership` throws `SecurityException`); don't reuse it here (Task 2 test).

---

### Task 1: Schema, entity fields, edit rule

**Files:**
- Create: `src/main/resources/db/migration/V49__return_customer_shipment.sql`
- Modify: `src/main/java/com/enunas/backend/order/ReturnReason.java`
- Modify: `src/main/java/com/enunas/backend/order/ReturnOrder.java`
- Test: `src/test/java/com/enunas/backend/order/ReturnOrderCustomerShipmentTest.java` (plain JUnit, no Spring)

**Interfaces:**
- Produces: `ReturnReason.isFaulty(): boolean`
- Produces on `ReturnOrder` (Lombok getters/setters like neighbouring fields): `customerCarrier: String`, `customerTrackingNumber: String`, `customerPostageCost: BigDecimal`, `customerShipmentAt: LocalDateTime`, `refundPostageAmount: BigDecimal`
- Produces: `ReturnOrder.recordCustomerShipment(String carrier, String trackingNumber, BigDecimal postageCost): void` — throws `IllegalStateException` (→ 409) when `status` is not `REQUESTED`/`APPROVED` or `refundClaimKey != null`; otherwise overwrites all three fields (postage stored only when `reason != null && reason.isFaulty()`, else null) and sets `customerShipmentAt = LocalDateTime.now()`.

- [ ] **Step 1: Write the failing tests** — build returns with `ReturnOrder.create("R-1", null, null, null, reason, null)`:
  - `faultyReasonStoresPostage`: DAMAGED, `record("DHL","0034", new BigDecimal("5.49"))` → carrier, tracking, postage `5.49`, `customerShipmentAt` not null.
  - `nonFaultyReasonDropsPostage`: NO_LONGER_WANTED → postage null, carrier/tracking stored.
  - `secondCallOverwritesAllThree`: DEFECTIVE, record with 5.49 then `record("UPS","X", null)` → postage null, carrier `UPS`.
  - `allowedWhileApproved`: `setStatus(APPROVED)` → no throw.
  - `rejectedOnceReceived`: `setStatus(RECEIVED)` → `IllegalStateException`.
  - `rejectedWhileClaimInFlight`: status APPROVED, `setRefundClaimKey("k")`, `refundState` null → `IllegalStateException`.
  - `isFaulty`: true for exactly DAMAGED, DEFECTIVE, NOT_AS_DESCRIBED (loop over `values()`).

- [ ] **Step 2: Run, expect compile failure / FAIL**
  Run: `./mvnw test -Dtest=ReturnOrderCustomerShipmentTest`

- [ ] **Step 3: Implement**
  - V49: `ALTER TABLE returns ADD COLUMN customer_carrier varchar(64), ADD COLUMN customer_tracking_number varchar(64), ADD COLUMN customer_postage_cost numeric(10,2), ADD COLUMN customer_shipment_at timestamp(6), ADD COLUMN refund_postage_amount numeric(10,2);` with a header comment pointing at the spec.
  - Entity fields with matching `@Column(name=..., precision=10, scale=2)` for the two money columns; group the four `customer*` fields under a `// ===== Customer's own shipment (V49) =====` banner; put `refundPostageAmount` with the V37 refund fields.
  - `isFaulty()` on the enum; `recordCustomerShipment` as specified above.

- [ ] **Step 4: Run, expect PASS**
  Run: `./mvnw test -Dtest=ReturnOrderCustomerShipmentTest`

---

### Task 2: Customer endpoint + `ReturnSummaryDto` fields

**Files:**
- Create: `src/main/java/com/enunas/backend/order/dto/SaveReturnShipmentDto.java`
- Modify: `src/main/java/com/enunas/backend/order/dto/ReturnSummaryDto.java` (fields + `from`)
- Modify: `src/main/java/com/enunas/backend/order/OrderService.java` (new method near `requestReturn`)
- Modify: `src/main/java/com/enunas/backend/order/OrderController.java`
- Test: `src/test/java/com/enunas/backend/order/integration/ReturnShipmentIntegrationTest.java` extends `AbstractReturnRefundIntegrationTest`

**Interfaces:**
- Consumes: Task 1's `recordCustomerShipment`, entity getters.
- Produces: `record SaveReturnShipmentDto(@NotBlank @Size(max=64) @NoHtml String carrier, @NotBlank @Size(max=64) @NoHtml String trackingNumber, @DecimalMin(value="0.00", inclusive=false) @DecimalMax("100.00") @Digits(integer=3, fraction=2) BigDecimal postageCost)`
- Produces: `OrderService.saveReturnShipment(Long orderId, String returnNumber, SaveReturnShipmentDto dto, User buyer): OrderResponseDto` — `@PreAuthorize("hasRole('CUSTOMER')") @Transactional`; `orderLock.lockFresh(orderId)`; if the order's buyer is not `buyer`, or the return (by number) is not on this order → `OrderNotFoundException` (404); calls `recordCustomerShipment`; returns `forCustomer(toDto(order))`.
- Produces: `PUT /orders/{orderId}/returns/{returnNumber}/shipment`, `@PreAuthorize("hasRole('CUSTOMER')")`, `@Valid @RequestBody`.
- Produces on `ReturnSummaryDto`: `customerCarrier`, `customerTrackingNumber`, `customerPostageCost`, `customerShipmentAt`, `refundPostageAmount` — all mapped in `from`, shown in every view (brand view keeps `customerPostageCost`; spec allows either).

- [ ] **Step 1: Write the failing tests** — add a test helper `ResponseEntity<Map> saveShipment(String token, long orderId, String rn, Map<String,Object> body)`; set a faulty reason with `jdbc.update("UPDATE returns SET reason = 'DAMAGED' WHERE return_number = ?", rn)`:
  - `savesAndShowsInCustomerView`: DAMAGED return, body `{carrier:"DHL", trackingNumber:"003404341234", postageCost:5.49}` → 200; the response's `returns[0]` has `customerCarrier` `DHL`, `customerTrackingNumber` `003404341234`, `customerPostageCost` 5.49, `customerShipmentAt` non-null.
  - `postageIgnoredForNonFaultyReason`: fixture reason NO_LONGER_WANTED, postage 5.49 → 200, `customer_postage_cost` column null.
  - `visibleToBrandAndAdmin`: after a save, `/brand/orders` and `/admin/orders/{id}` both show `customerTrackingNumber`.
  - `validation400`: each of — carrier `""`; trackingNumber `""`; trackingNumber 65 chars; postage `0`; postage `100.01`; postage `5.499` → 400.
  - `otherCustomersOrder404`: a second customer (register like the fixture does) → 404; return number from another order of the same customer → 404.
  - `afterReceive409`: `brandReceive` first → 409.
  - `afterRelease409`: received + `releaseRefund` → 409.

- [ ] **Step 2: Run, expect FAIL** — `./mvnw test -Dtest=ReturnShipmentIntegrationTest`

- [ ] **Step 3: Implement** per the Interfaces block.

- [ ] **Step 4: Run, expect PASS** — `./mvnw test -Dtest=ReturnShipmentIntegrationTest`

---

### Task 3: Preview fields + release with `reimbursePostage`

**Files:**
- Modify: `src/main/java/com/enunas/backend/order/dto/ReleaseRefundDto.java`
- Modify: `src/main/java/com/enunas/backend/order/dto/RefundPreviewDto.java`
- Modify: `src/main/java/com/enunas/backend/admin/AdminRefundController.java`
- Modify: `src/main/java/com/enunas/backend/order/ReturnRefundService.java` (`release`, `claim`, `clearClaim`, `finalizeRefund`, `preview`)
- Modify: `src/test/java/com/enunas/backend/order/integration/AbstractReturnRefundIntegrationTest.java` (helper overload)
- Test: `src/test/java/com/enunas/backend/order/integration/ReturnPostageRefundIntegrationTest.java`

**Interfaces:**
- Consumes: Task 1 fields; Task 2's endpoint (tests set postage through it).
- Produces: `record ReleaseRefundDto(@Size(max=500) @NoHtml String overrideReason, Boolean reimbursePostage)`; the controller passes `dto != null && Boolean.TRUE.equals(dto.reimbursePostage())`.
- Produces: `ReturnRefundService.release(String returnNumber, String overrideReason, boolean reimbursePostage, User admin)` (its only caller is `AdminRefundController`).
- Produces: `RefundPreviewDto` gains trailing components `BigDecimal postageClaimed, BigDecimal postageAmount`: not stored → `(customerPostageCost, null)`, `total` unchanged; stored → `(null, refundPostageAmount)`, `total` = stored `refundAmount`.
- Produces test helper: `releaseRefund(String adminToken, String rn, String overrideReason, boolean reimbursePostage)` — always sends a body map.

Money rules inside `claim` (new-claim path only; the FAILED-resend branch is untouched and returns before reading the flag):
- `postage = reimbursePostage ? ret.getCustomerPostageCost() : null` (null when no claim).
- Keep the existing over-total check on `quote.total()` with its message. Then, if `postage != null` and `claimedSoFar + quote.total() + postage > payment.getAmount()`, log and throw `IllegalStateException("Rücksendekosten übersteigen den erstattbaren Betrag")` — before any field is written.
- `refundAmount = quote.total() + (postage or 0)`, `refundPostageAmount = postage`.
- `finalizeRefund`'s recompute check compares `quote.total() + (refundPostageAmount or 0)` with `refundAmount`. `recordReturnReversal` still receives the plain quote.
- `clearClaim` (fresh-claim branch) also nulls `refundPostageAmount`.

- [ ] **Step 1: Write the failing tests** — fixture: `receivedReturn(f, f.a1(), 1)`, set DAMAGED via jdbc, `saveShipment` with postage 5.49:
  - `previewShowsClaimedPostageOutsideTotal`: `GET /admin/returns/{rn}/refund-preview` → `postageClaimed` 5.49, `postageAmount` null, `total` = goods total (compare with the same preview's `itemsAmount + shippingAmount`).
  - `releaseWithFlagAddsPostage`: release with `reimbursePostage=true` → 200; `refund_amount` = goods + 5.49, `refund_postage_amount` 5.49; preview now `stored`, `postageAmount` 5.49, `postageClaimed` null, `total` = `refund_amount`.
  - `ledgerExcludesPostage`: after the release above, the `REFUND_REVERSAL` ledger row's `total_amount` (negated) equals goods only — `SELECT total_amount FROM ledger_entries WHERE external_reference_id = ? AND entry_type = 'REFUND_REVERSAL'` with the return's `refund_transaction_id`.
  - `releaseWithoutFlagIgnoresClaim`: release with `false` → `refund_postage_amount` null, `refund_amount` = goods.
  - `flagWithoutClaimIsIgnored`: non-faulty return, flag true → 200, `refund_postage_amount` null.
  - `capExceeded409SendsNothing`: whole-order return (`receivedReturn(f, null, null)`); release brand B's return without postage; set DAMAGED + postage on brand A's return and release with the flag → 409, body message contains `Rücksendekosten übersteigen den erstattbaren Betrag`, `refund_claim_key` null; releasing again with `false` → 200 (goods alone fit).
  - `rejectedProviderClearsPostage`: `doThrow(new PaymentRejectedException(...)).when(...)` the same way `ReturnRefundReleaseIntegrationTest` does → release with flag fails; `refund_postage_amount` and `refund_claim_key` null.
  - `resendReusesPostage`: release with flag; force the refund status to FAILED via `mockPaymentStore.setRefundStatus(..., FAILED)` + `confirmRefunds`; release again with `reimbursePostage=false` → 200, `refund_amount` still goods + 5.49, `refund_postage_amount` 5.49.
  - `customerCannotEditAfterRelease`: covered by Task 2's `afterRelease409` — do not duplicate.

- [ ] **Step 2: Run, expect FAIL** — `./mvnw test -Dtest=ReturnPostageRefundIntegrationTest`

- [ ] **Step 3: Implement** per the Interfaces block and money rules.

- [ ] **Step 4: Run, expect PASS, then the regression suites that share this code**
  Run: `./mvnw test -Dtest='ReturnPostageRefundIntegrationTest,ReturnRefund*IntegrationTest,RefundPreviewIntegrationTest,RefundOverviewIntegrationTest,ReturnShipmentIntegrationTest,ReturnOrderCustomerShipmentTest'`
  Expected: all PASS.

---

## Open for finance (not a task)

Postage refunds are an Enunas cost that appears in no ledger row and no business-dashboard figure; the only record is `returns.refund_postage_amount`. The spec says "flag for review" — surface this to the user at handoff, don't build anything for it.
