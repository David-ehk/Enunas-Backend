# Business Dashboard Phase 1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Admin can type costs and other income, set monthly recurring costs, exclude test orders, and read a per-month overview, all-time totals and a monthly backup ZIP, all derived from the ledger plus the typed entries.

**Architecture:** New package `com.enunas.backend.business`. Typed entries live in their own tables (with a history table). Sales and commission are read from `ledger_entries` by SQL grouped on the Berlin month, minus excluded orders. Nothing writes to the ledger, orders or payouts. Totals are computed on read; no scheduler.

**Tech Stack:** Java 21, Spring Boot 4.0.5, Spring Data JPA, Spring `JdbcClient` for report queries, Flyway, PostgreSQL, Lombok, JUnit 5 + Testcontainers.

**Spec:** `docs/superpowers/specs/2026-11-25-business-dashboard-costs-design.md`. Phase 1 implements: Entries, VAT, History, Monthly costs, Excluded orders, Figures, Business health (break-even, money per order, return rate, per-brand), All-time totals, Backup trail, and the API rows for those. Out of scope here: channels, attribution, detail view, per-channel return rate (Phase 2), payback (Phase 3). The spec wins over this plan on any conflict; report the conflict instead of guessing.

## Context for fresh agents (you do not see the earlier conversation)

**Read first:** `backend/CLAUDE.md`; `ledger/LedgerRepository.java` (period aggregates, `commissionNet` nullable on pre-V5 rows); `settlement/accounting/SettlementAccountingReportService.java` (Berlin→UTC bounds, `settlement_accounting_inputs.mollie_fees` keyed by period `"YYYY-MM"`); `order/OrderStatus.java` (`PAID_ORDER_STATUSES`); `payment/alert/PaymentAlertController.java` (controller style: `@PreAuthorize("hasRole('ADMIN')")`, `@AuthenticationPrincipal User admin`, records for request bodies); `exception/GlobalExceptionHandler.java` (`IllegalArgumentException` → 400, `IllegalStateException` → 409); `discount/integration/AbstractDiscountIntegrationTest.java`.

**Facts about the data:**
- `ledger_entries` has one `ORDER_PAYMENT` row **per order item** and one `SHIPPING_REVENUE` row per brand shipping snapshot, so count orders with `COUNT(DISTINCT order_id)`. `REFUND_REVERSAL` rows are stored negative. `PAYOUT_TRANSFER` rows have no `order_id` and are never part of any figure here. `created_at` is a UTC `timestamp` without zone.
- `orders.buyer_id` → users, `orders.discount_code`, `orders.platform_discount_amount`; `returns(order_id, status, refund_state)`, `ReturnStatus` = REQUESTED|APPROVED|RECEIVED|REFUNDED, `ReturnRefundState` = PENDING|REFUNDED|FAILED (stored as strings). `payments.paid_at`. `brand_economics.outstanding_debt`. `payment_alerts.resolved_at IS NULL` = open alert (`PaymentAlertRepository`).
- Default commission rate: `@Value("${enunas.platform.commission-rate:0.18}")`.

**House rules:** never edit an applied migration; take the next free `V` number (V46 (articles) is the latest at execution time, so use **V47**; check `db/migration` again before creating it, another plan may have taken it). Money is `BigDecimal` scale 2, `RoundingMode.HALF_UP`. The JVM runs in UTC. Reports never write to the ledger. **Agents never run `git add`/`commit`/`push`; the owner commits.** `ponytail` (laziest solution that works) governs solution shape: reuse before writing, stdlib before dependency. TDD: failing test first, watch it fail for the right reason, then minimal code.

**Integration test conventions (written out; do not look elsewhere for them):**
- Extend `AbstractBusinessIntegrationTest` (Task 1), which extends `AbstractDiscountIntegrationTest` (`@SpringBootTest` random port, profiles `test` + `mock-payments`, Testcontainers PostgreSQL 16, Docker is running). Helpers inherited: `seedAdmin()`, `seedCustomer()` (one customer, email `customer@it.local`), `seedBrand(name, slug, rate)` → `BrandFixture(brand(), user())`, `seedListing(brand, user, "price", stock)` → listing id, `login(email, pw)`, `auth(token)`, `postOrder(token, discountCodeOrNull, List.of(item(listingId, qty)))`, `orderId(response)`, `confirmPaid(orderId)` (deterministic payment confirmation through `orderService.confirmPaymentByWebhook`, which writes the ledger rows), `jdbc` (`JdbcTemplate`), `rest` (`TestRestTemplate`). The admin password is `Admin123!`, the seeded email `admin@it.local`.
- To place an order in a past month: `confirmPaid`, then `jdbc.update("UPDATE ledger_entries SET created_at = ? WHERE order_id = ?", ts, orderId)` (UTC timestamp). To get a refund booking use the same admin cancel/refund path as `AdminCancelRefundIntegrationTest`, then backdate its `REFUND_REVERSAL` row the same way.
- The base class truncates only the old tables; `AbstractBusinessIntegrationTest` adds its own `@AfterEach` truncating the new business tables (a subclass `@AfterEach` runs first).
- Run from `backend/`: `./mvnw test -Dtest=ClassName` (never `clean`: OneDrive locks files). The full suite takes more than 10 minutes: run it in the background at the end.

## Global Constraints

- All new endpoints under `/admin/business/**` (already ADMIN-only; add one integration test that a customer gets 403).
- Months are Europe/Berlin calendar months. Request params are `YYYY-MM`; overview range is at most 24 months (`from` after `to` or longer than 24 → `IllegalArgumentException`).
- A ratio with a zero or negative divisor is `null` (frontend shows "–").
- No delete endpoints. Voiding sets `voided_at/by/reason`; a voided entry counts nowhere, cannot be edited or restored.
- Duplicate warnings never block.
- Excluded orders are left out of sales, commission, customer counts; `excludedSales` is reported separately.
- Never present the numbers as GoBD-compliant or as profit ("left over" is not taxable profit).
- No scheduled job.

## Review Focus (input classes the spec implies; each has a test in the owning task)

1. Empty database (no orders, no entries): overview and totals return zeros and `null` ratios, `start = null`, no exception. (Task 7, Task 9)
2. A month whose only ledger rows are refunds (negative sales): ratios stay defined, `returnRate` computed from gross-before-refunds, not divide-by-zero. (Task 7)
3. Ledger rows at Berlin month edges, including the DST change (e.g. `2026-03-31T22:00:00Z` is 1 April 00:00 Berlin summer time): bucketed into the right month. (Task 7)
4. A cost entry edited from `ADS` to `HOSTING` while a channel is set: rejected (channel not allowed outside ADS/CREATORS); editing an `ADS` entry to blank channel: rejected. (Task 2)
5. A recurring cost whose first month is in the future, or whose last month is before the requested month, shows no expected item. (Task 4)

---

## File structure (all under `backend/src/main/java/com/enunas/backend/business/` unless stated)

| File | Responsibility |
|---|---|
| `entry/EntryType`, `EntryCategory`, `VatTreatment` | enums |
| `entry/VatCalculator` | pure VAT arithmetic |
| `entry/BusinessEntry`, `BusinessEntryRepository`, `EntryHistory`, `EntryHistoryRepository` | persistence |
| `entry/BusinessEntryService`, `BusinessEntryController`, `entry/dto/*` | create, edit, void, history, list, suppliers, CSV |
| `recurring/RecurringCost`, `RecurringCostRepository`, `RecurringCostService`, `RecurringCostController` | monthly costs, expected items, confirm |
| `excluded/ExcludedOrder`, `ExcludedOrderRepository`, `ExcludedOrderService`, `ExcludedOrderController` | test/internal orders |
| `report/BerlinMonths` | month parsing and Berlin⇄UTC |
| `report/LedgerFigures` | `JdbcClient` SQL over `ledger_entries` (month × brand), excluded sales, customers, discounts, change flags |
| `report/OverviewService`, `OverviewController`, `report/dto/*` | monthly overview, health figures |
| `report/TotalsService` | all-time totals |
| `export/MonthlyExportService`, `export/CsvCells` | ZIP of CSVs, formula escaping |
| `src/main/resources/db/migration/V47__business_entries.sql` | all Phase 1 tables |
| `src/test/java/com/enunas/backend/business/*` | tests (mirror packages) |
| `docs/frontend-handoff-business-dashboard.md` | Task 11 |

---

### Task 1: Migration, enums, VAT calculator, test base

**Files:**
- Create: `V47__business_entries.sql`, `entry/EntryType.java`, `entry/EntryCategory.java`, `entry/VatTreatment.java`, `entry/VatCalculator.java`
- Create (test): `business/entry/VatCalculatorTest.java`, `business/AbstractBusinessIntegrationTest.java`

**Interfaces — Produces:**
```java
enum EntryType { COST, INCOME }
enum EntryCategory { HOSTING, SOFTWARE, ADS, CREATORS, EQUIPMENT, WRITE_OFF, OTHER,   // cost
                     BRAND_CONTRIBUTION, GRANT, ASSET_SALE }                          // income (OTHER is shared)
  // boolean allowedFor(EntryType t): COST → HOSTING..OTHER; INCOME → BRAND_CONTRIBUTION, GRANT, ASSET_SALE, OTHER
enum VatTreatment { GERMAN_VAT, REVERSE_CHARGE, VAT_NOT_DEDUCTIBLE, NO_VAT }
record VatResult(BigDecimal rate, BigDecimal vatAmount, BigDecimal countedAmount) {}
final class VatCalculator {
  static VatResult compute(BigDecimal amount, VatTreatment t, BigDecimal ratePercent, BigDecimal vatOverride) // throws IllegalArgumentException
}
```
Tables in V47 (columns, all `NOT NULL` unless noted):
- `business_entries`: `id BIGSERIAL PK, type VARCHAR(10), category VARCHAR(30), supplier VARCHAR(200), description VARCHAR(500) null, note VARCHAR(1000) null, entry_date DATE, counting_month DATE` (first day of month), `amount NUMERIC(12,2), original_amount NUMERIC(12,2) null, original_currency CHAR(3) null, vat_treatment VARCHAR(20), vat_rate NUMERIC(5,2), vat_amount NUMERIC(12,2), counted_amount NUMERIC(12,2), channel VARCHAR(100) null, campaign VARCHAR(200) null, invoice_number VARCHAR(100) null, receipt_location VARCHAR(500) null, paid_privately BOOLEAN DEFAULT false, recurring_cost_id BIGINT null FK, voided_at TIMESTAMP null, voided_by VARCHAR(255) null, void_reason VARCHAR(500) null, created_at TIMESTAMP, created_by VARCHAR(255), updated_at TIMESTAMP`. Indexes on `counting_month`, `lower(supplier)`. Partial unique index on `(recurring_cost_id, counting_month) WHERE recurring_cost_id IS NOT NULL AND voided_at IS NULL`.
- `business_entry_history`: `id, entry_id FK, changed_at TIMESTAMP, admin_email, action VARCHAR(10)` (CREATE|EDIT|VOID), `previous_values TEXT null` (JSON of the previous row; null for CREATE).
- `recurring_costs`: `id, supplier, category VARCHAR(30), expected_amount NUMERIC(12,2), vat_treatment, vat_rate NUMERIC(5,2), channel null, campaign null, description null, first_month DATE, last_month DATE null, active BOOLEAN DEFAULT true, created_at, created_by`.
- `excluded_orders`: `order_id BIGINT PK REFERENCES orders(id), reason VARCHAR(500), excluded_by VARCHAR(255), excluded_at TIMESTAMP`.
- `excluded_order_log`: `id, order_id BIGINT, action VARCHAR(10)` (EXCLUDE|RESTORE), `reason null, admin_email, at TIMESTAMP`.

VAT rules (spec "VAT"): rate is a percent (19 = 19%). `GERMAN_VAT`/`VAT_NOT_DEDUCTIBLE`: vat = amount − amount/(1+rate/100) rounded HALF_UP to cents; `GERMAN_VAT` counted = amount − vat; `VAT_NOT_DEDUCTIBLE` counted = amount. `REVERSE_CHARGE`: vat = amount × rate/100 (informational), counted = amount. `NO_VAT`: rate 0, vat 0, counted = amount. `vatOverride` is allowed only for `GERMAN_VAT` and `VAT_NOT_DEDUCTIBLE`; it must have the same sign as `amount` (zero amount → zero only) and `|override| ≤ |amount|`, else `IllegalArgumentException`. Rate must be 0–100 for the three VAT treatments.

- [ ] **Step 1: Write `VatCalculatorTest`** (plain JUnit, no Spring). Assertions: `compute(119.00, GERMAN_VAT, 19, null)` → vat `19.00`, counted `100.00`; `compute(119.00, VAT_NOT_DEDUCTIBLE, 19, null)` → vat `19.00`, counted `119.00`; `compute(100.00, REVERSE_CHARGE, 19, null)` → vat `19.00` (informational), counted `100.00`; `compute(50.00, NO_VAT, 19, null)` → rate `0.00`, vat `0.00`, counted `50.00`; negative credit `compute(-119.00, GERMAN_VAT, 19, null)` → vat `-19.00`, counted `-100.00`; override `compute(119.00, GERMAN_VAT, 19, 12.00)` → vat `12.00`, counted `107.00`; override with wrong sign, larger than amount, or on `NO_VAT`/`REVERSE_CHARGE` → `IllegalArgumentException`; rounding `compute(10.00, GERMAN_VAT, 19, null)` → vat `1.60`.
- [ ] **Step 2:** Run `./mvnw test -Dtest=VatCalculatorTest`. Expected: compile failure / FAIL (classes missing).
- [ ] **Step 3:** Create the three enums and `VatCalculator` with the signature above.
- [ ] **Step 4:** Run the test. Expected: PASS.
- [ ] **Step 5:** Create `V47__business_entries.sql` (re-check the next free number first). Create `AbstractBusinessIntegrationTest extends AbstractDiscountIntegrationTest` with an `@AfterEach` that runs `TRUNCATE TABLE business_entry_history, business_entries, recurring_costs, excluded_order_log, excluded_orders RESTART IDENTITY CASCADE`, plus a helper `protected HttpEntity<?> admin(Object body)` returning an entity with the admin bearer token (log in once per call with `login("admin@it.local","Admin123!")` after `seedAdmin()`), and `protected void backdateLedger(long orderId, LocalDateTime utc)`.
- [ ] **Step 6:** Create `MigrationSmokeIntegrationTest extends AbstractBusinessIntegrationTest` with one test asserting all five tables exist (`jdbc.queryForObject("SELECT to_regclass('business_entries') IS NOT NULL", Boolean.class)` for each name). Run it: PASS (this proves Flyway applies V47). Entity/schema agreement (`ddl-auto: validate`) is proven by Task 2's tests. Do not commit.

---

### Task 2: Entries: create, edit, void, history, duplicate warnings

**Files:**
- Create: `entry/BusinessEntry.java`, `BusinessEntryRepository.java`, `EntryHistory.java`, `EntryHistoryRepository.java`, `BusinessEntryService.java`, `entry/dto/EntryRequest.java`, `EntryResponse.java`, `EntryHistoryDto.java`
- Test: `business/entry/BusinessEntryServiceIntegrationTest.java` (extends `AbstractBusinessIntegrationTest`, calls the service directly with `"admin@it.local"`)

**Interfaces — Consumes:** `VatCalculator.compute`, enums (Task 1).
**Produces:**
```java
record EntryRequest(EntryType type, EntryCategory category, String supplier, String description, String note,
                    LocalDate entryDate, YearMonth countingMonth /*null → month of entryDate*/, BigDecimal amount,
                    BigDecimal originalAmount, String originalCurrency, VatTreatment vatTreatment,
                    BigDecimal vatRate, BigDecimal vatAmount /*optional override*/, String channel, String campaign,
                    String invoiceNumber, String receiptLocation, Boolean paidPrivately) {}
record EntryResponse(Long id, /* all request fields + */ BigDecimal vatAmount, BigDecimal countedAmount,
                     Long recurringCostId, LocalDateTime voidedAt, String voidedBy, String voidReason,
                     LocalDateTime createdAt, String createdBy, List<String> duplicateWarnings) {}
class BusinessEntryService {
  EntryResponse create(EntryRequest r, String adminEmail);
  EntryResponse edit(Long id, EntryRequest r, String adminEmail);   // full replacement of editable fields
  EntryResponse voidEntry(Long id, String reason, String adminEmail);
  List<EntryHistoryDto> history(Long id);   // newest first: changedAt, adminEmail, action, previousValues (JSON string)
}
```
Validation (all `IllegalArgumentException`, trimmed text; supplier required): `category.allowedFor(type)`; `channel` required and non-blank for `ADS` and `CREATORS`, must be null/blank for every other category; `amount` required (negative allowed only for `COST`; zero allowed); `vatTreatment` required; `counted_amount/vat_amount/vat_rate` come from `VatCalculator`. `INCOME` + `GERMAN_VAT` stores counted = net. Editing a voided entry → `IllegalStateException` (409). Voiding twice → `IllegalStateException`; void reason required.
History: every create/edit/void inserts an `EntryHistory` row in the same transaction; `previous_values` is the JSON (Jackson `ObjectMapper`) of the entry's fields **before** the change (null on CREATE).
Duplicate warnings (never block, only non-voided other entries): same non-blank `invoiceNumber` + same supplier (case-insensitive) → `"Same invoice number already entered for this supplier"`; same supplier (case-insensitive) + same `amount` + same counting month → `"Same supplier, amount and month already entered"`.

- [ ] **Step 1: Write failing tests** in `BusinessEntryServiceIntegrationTest`: `createLaptopWithGermanVat_storesVatAndCounted` (119.00 EQUIPMENT 19% → vat 19.00, counted 100.00, countingMonth = entry month); `countingMonthOverride_isKept`; `adsWithoutChannel_rejected`; `hostingWithChannel_rejected`; `editAdsToHostingWhileChannelSet_rejected` (Review Focus 4); `incomeCategoryOnCost_rejected`; `negativeCostCredit_allowed`; `negativeIncome_rejected`; `edit_writesHistoryWithPreviousValues` (previous amount visible in history JSON, action `EDIT`); `void_marksEntryAndWritesHistory`; `editVoided_throwsIllegalState`; `voidTwice_throwsIllegalState`; `sameInvoiceSameSupplier_warnsButSaves`; `sameSupplierAmountMonth_warns`; `voidedEntry_doesNotTriggerWarning`.
- [ ] **Step 2:** Run `./mvnw test -Dtest=BusinessEntryServiceIntegrationTest`. Expected: compile FAIL.
- [ ] **Step 3:** Implement entity (Lombok like `LedgerEntry`; `@Table(name = "business_entries")`), repositories (derived queries for the two duplicate checks), DTOs and `BusinessEntryService` (`@Transactional`). Store `counting_month` as the first day of the month; `created_at/updated_at` set by the service.
- [ ] **Step 4:** Run the test class. Expected: all PASS (this also proves `ddl-auto: validate` matches V47).

---

### Task 3: Entries API: list, filters, CSV, suppliers

**Files:**
- Create: `entry/BusinessEntryController.java`, `export/CsvCells.java`
- Modify: `BusinessEntryService.java` (add `list`, `suppliers`, `csv`), `BusinessEntryRepository.java` (filter query)
- Test: `business/entry/BusinessEntryControllerIntegrationTest.java`, `business/export/CsvCellsTest.java`

**Interfaces — Produces:**
```java
record EntryFilter(EntryType type, YearMonth from, YearMonth to, EntryCategory category, String supplier,
                   String channel, Boolean paidPrivately, boolean includeVoided) {}
List<EntryResponse> BusinessEntryService.list(EntryFilter f);       // newest counting month first, then id desc
List<String> BusinessEntryService.suppliers();                      // distinct trimmed names from non-voided entries and recurring costs, alphabetical, case-insensitive distinct
String BusinessEntryService.csv(EntryFilter f);                     // header + rows, formula-escaped
final class CsvCells { static String cell(String text) }            // quote/escape; prefix ' when text starts with = + - @ (or tab/CR)
```
Endpoints (all `@PreAuthorize("hasRole('ADMIN')")`, base `/admin/business`): `POST /entries` (201 with `EntryResponse`), `GET /entries` (query params = filter, `from`/`to` as `YYYY-MM`), `PATCH /entries/{id}` (body `EntryRequest`, full replacement), `POST /entries/{id}/void` (body `{reason}` required, max 500), `GET /entries/{id}/history`, `GET /entries.csv` (`text/csv; charset=UTF-8`, `Content-Disposition: attachment; filename="entries.csv"`), `GET /suppliers`. Unknown id → `IllegalArgumentException` (400), as `PaymentAlertService` does.

- [ ] **Step 1: Write failing tests.** `CsvCellsTest`: `cell("=SUM(A1)")` → starts with `'`; `cell("+49")`, `cell("-1")`, `cell("@x")` likewise; text with comma, quote or newline is wrapped in quotes with inner quotes doubled; null → empty. `BusinessEntryControllerIntegrationTest` (real HTTP with admin token): `createThenList_returnsEntry`; `listHidesVoidedUnlessRequested`; `filterByCategoryAndMonthRange`; `csvEscapesFormulaInDescription` (description `=cmd|' /C calc'!A0` appears prefixed by `'`); `suppliersAreDistinctAndTrimmed` (" Vercel" and "vercel" → one name); `customerGets403` on `GET /admin/business/entries`; `unauthenticatedGets401or403`.
- [ ] **Step 2:** Run both classes. Expected: FAIL (missing).
- [ ] **Step 3:** Implement `CsvCells`, filter query (`@Query` with nullable params using `(:x IS NULL OR …)`; if that is awkward for the lower-case supplier compare, filter the supplier in Java: entry volume is tiny), service methods, controller.
- [ ] **Step 4:** Run both classes. Expected: PASS.

---

### Task 4: Recurring costs: manage, expected items, confirm

**Files:**
- Create: `recurring/RecurringCost.java`, `RecurringCostRepository.java`, `RecurringCostService.java`, `RecurringCostController.java`, `recurring/dto/*`
- Modify: `BusinessEntryService.java` (add `public EntryResponse createConfirming(EntryRequest r, Long recurringCostId, String adminEmail)`: same as `create` but sets `recurringCostId`; public because `recurring` is another package)
- Test: `business/recurring/RecurringCostIntegrationTest.java`

**Interfaces — Consumes:** `BusinessEntryService`, `VatCalculator`. **Produces:**
```java
record RecurringCostRequest(String supplier, EntryCategory category /*cost categories only*/, BigDecimal expectedAmount,
                            VatTreatment vatTreatment, BigDecimal vatRate, String channel, String campaign,
                            String description, YearMonth firstMonth, YearMonth lastMonth /*nullable*/, Boolean active) {}
record ExpectedItem(Long recurringCostId, String supplier, EntryCategory category, YearMonth month,
                    BigDecimal expectedAmount, BigDecimal vatAmount, BigDecimal countedAmount,
                    String channel, String campaign) {}
record ConfirmRequest(YearMonth month, BigDecimal amount /*real amount, zero allowed*/, LocalDate entryDate,
                      BigDecimal vatAmount /*optional override*/, String invoiceNumber, String note) {}
class RecurringCostService {
  RecurringCost create(RecurringCostRequest r, String adminEmail);
  RecurringCost update(Long id, RecurringCostRequest r);             // PATCH semantics: non-null fields replace
  List<RecurringCost> list();
  List<ExpectedItem> expectedFor(YearMonth month);                   // see rules; also used by the overview
  EntryResponse confirm(Long id, ConfirmRequest r, String adminEmail);
}
```
Endpoints: `POST /recurring-costs`, `GET /recurring-costs`, `PATCH /recurring-costs/{id}`, `POST /recurring-costs/{id}/confirm`.
Rules (spec "Monthly costs"): an item is expected for `month` when the recurring cost is `active`, `firstMonth ≤ month`, (`lastMonth` null or `≥ month`), `month ≤ current Berlin month`, and no non-voided entry exists with that `recurring_cost_id` and counting month. Expected amounts use the same VAT treatment as the template (`VatCalculator`, no override). `confirm` creates a normal `COST` entry (supplier/category/VAT/channel/campaign copied from the template, `countingMonth = request.month`, `entryDate` default = first day of that month) with `recurring_cost_id` set; confirming a month that already has a non-voided confirming entry → `IllegalStateException`; confirming a month that is not expected (future, outside first/last month, inactive) → `IllegalArgumentException`. Voiding the entry makes the expected item reappear (nothing to code: it falls out of the rule). Channel rule (required for ADS/CREATORS, else forbidden) applies to templates too.

- [ ] **Step 1: Write failing tests** in `RecurringCostIntegrationTest` (service-level): `monthShowsExpectedItemUntilConfirmed`; `confirmCreatesEntryWithRealAmountAndRemovesExpectedItem` (amount differs from template, entry has `recurringCostId`); `confirmWithZeroAmount_allowed`; `confirmTwice_throwsIllegalState`; `voidConfirmingEntry_bringsExpectedItemBack`; `futureMonth_noExpectedItem` and `firstMonthInFuture_noExpectedItem`; `monthAfterLastMonth_noExpectedItem` (Review Focus 5); `inactive_noExpectedItem`; `expectedAmountUsesGermanVatCountedAmount` (119 @19% → counted 100.00); `adsTemplateWithoutChannel_rejected`; plus one HTTP test `confirmEndpoint_returns201AndEntry`.
- [ ] **Step 2:** Run `./mvnw test -Dtest=RecurringCostIntegrationTest`. Expected: compile FAIL.
- [ ] **Step 3:** Implement. Reuse `BusinessEntryService` validation by having `confirm` build an `EntryRequest` and call a package-visible `createConfirming(…)` that sets `recurringCostId` and writes the usual CREATE history row. Use `BerlinMonths` (Task 6) is not available yet: use `YearMonth.now(ZoneId.of("Europe/Berlin"))` here, and Task 6 replaces it only if it simplifies (do not add a dependency on Task 6).
- [ ] **Step 4:** Run the class. Expected: PASS.

---

### Task 5: Excluded orders

**Files:**
- Create: `excluded/ExcludedOrder.java`, `ExcludedOrderRepository.java`, `ExcludedOrderService.java`, `ExcludedOrderController.java`
- Test: `business/excluded/ExcludedOrderIntegrationTest.java`

**Interfaces — Produces:**
```java
record ExcludedOrderDto(Long orderId, String orderNumber, String reason, String excludedBy, LocalDateTime excludedAt) {}
class ExcludedOrderService {
  ExcludedOrderDto exclude(Long orderId, String reason, String adminEmail);   // reason required ≤ 500
  void restore(Long orderId, String adminEmail);
  List<ExcludedOrderDto> list();
}
```
Endpoints: `POST /excluded-orders` body `{orderId, reason}` (201), `GET /excluded-orders`, `DELETE /excluded-orders/{orderId}` (204). Excluding an unknown order or an already excluded one → `IllegalArgumentException`/`IllegalStateException`; restoring a non-excluded one → `IllegalArgumentException`. Each exclude/restore also inserts an `excluded_order_log` row (action, reason, admin, time). Order, ledger and payouts are never touched.

- [ ] **Step 1: Write failing tests:** `excludeOrder_listsItWithOrderNumber`; `excludeTwice_conflict`; `excludeUnknownOrder_badRequest`; `restore_removesFromListAndLogsBoth` (log has EXCLUDE then RESTORE rows); `excludeLeavesLedgerAndOrderUntouched` (ledger row count and order status identical before/after); `customerGets403`.
- [ ] **Step 2:** Run `./mvnw test -Dtest=ExcludedOrderIntegrationTest`. Expected: FAIL.
- [ ] **Step 3:** Implement (reuse `OrderRepository.findById`).
- [ ] **Step 4:** Run the class. Expected: PASS.

---

### Task 6: Month helper and ledger figures (sales, commission, refunds, per brand, excluded)

**Files:**
- Create: `report/BerlinMonths.java`, `report/LedgerFigures.java`
- Test: `business/report/BerlinMonthsTest.java`, `business/report/LedgerFiguresIntegrationTest.java`

**Interfaces — Produces:**
```java
final class BerlinMonths {
  static YearMonth parse(String yyyyMm);                    // IllegalArgumentException on bad input
  static YearMonth current();                               // Berlin
  static List<YearMonth> range(YearMonth from, YearMonth to); // inclusive; from>to → IAE
  static LocalDateTime startUtc(YearMonth m); static LocalDateTime endUtc(YearMonth m); // end exclusive
}
record MonthBrandFigures(YearMonth month, Long brandId, String brandName, BigDecimal grossSales /*payments+shipping, before refunds*/,
     BigDecimal refunds /*negative or zero*/, BigDecimal sales /*gross+refunds*/, BigDecimal commission /*sum commissionNet, null→0*/,
     long orders /*COUNT DISTINCT order_id of ORDER_PAYMENT*/) {}
record MonthExcluded(YearMonth month, BigDecimal excludedSales) {}
@Component class LedgerFigures(JdbcClient jdbc) {
  List<MonthBrandFigures> salesByMonthAndBrand(YearMonth from, YearMonth to);
  List<MonthExcluded> excludedSalesByMonth(YearMonth from, YearMonth to);
  YearMonth firstLedgerMonth();   // null when the ledger has no ORDER_PAYMENT/SHIPPING_REVENUE/REFUND_REVERSAL row
}
```
Query contract: rows from `ledger_entries` with `entry_type IN ('ORDER_PAYMENT','SHIPPING_REVENUE','REFUND_REVERSAL')`; month key `to_char((created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Berlin', 'YYYY-MM')`; range filter on `created_at >= startUtc(from) AND < endUtc(to)`; ordinary figures use `order_id NOT IN (SELECT order_id FROM excluded_orders)`; `excludedSalesByMonth` sums `total_amount` of the same entry types for orders that **are** excluded (refunds netted). Brand name joined from `brand_partners`.

- [ ] **Step 1: Write failing tests.** `BerlinMonthsTest`: `parse("2026-02")`; `parse("2026-13")` and `parse("x")` → IAE; `range` inclusive; `startUtc(2026-04)` = `2026-03-31T22:00`, `startUtc(2026-01)` = `2025-12-31T23:00`, `endUtc(2026-10)` = `2026-10-31T23:00` (DST). `LedgerFiguresIntegrationTest` (real paid orders via `confirmPaid`): `salesAndCommissionPerBrandAndMonth` (two brands, two months by backdating; assert gross, commission, orders counts — an order with two items counts as ONE order); `refundInLaterMonthNetsInThatMonth` (sales that month negative, earlier month untouched); `berlinMonthEdge_dstBoundary` (backdate to `2026-03-31T21:59:59` → March, `22:00:00` → April) (Review Focus 3); `excludedOrderLeavesSalesAndAppearsInExcludedSales`; `preV5RowWithNullCommission_countsZero` (set `commission_net = NULL` via jdbc); `firstLedgerMonth_nullWhenEmpty`.
- [ ] **Step 2:** Run both classes. Expected: FAIL.
- [ ] **Step 3:** Implement with `JdbcClient` named params. Orders count: `COUNT(DISTINCT CASE WHEN entry_type='ORDER_PAYMENT' THEN order_id END)`.
- [ ] **Step 4:** Run both. Expected: PASS.

---

### Task 7: Overview: costs, income, ratios, left over, health figures

**Files:**
- Create: `report/OverviewService.java`, `report/OverviewController.java`, `report/dto/MonthOverview.java`, `OverviewResponse.java`, `BrandMonth.java`, `CategoryAmount.java`, `SupplierAmount.java`
- Modify: `LedgerFigures.java` (customers, discounts, change flags — see Task 8), `BusinessEntryRepository.java` (sum queries by month/category/supplier)
- Test: `business/report/OverviewIntegrationTest.java`

**Interfaces — Consumes:** `LedgerFigures`, `RecurringCostService.expectedFor`, `BusinessEntryRepository`, `SettlementAccountingInputRepository.findByPeriod`, `BerlinMonths`. **Produces:**
```java
record MonthOverview(String month /*YYYY-MM*/, boolean inProgress, boolean canStillChange,
    BigDecimal sales, BigDecimal commission, BigDecimal otherIncome, BigDecimal allCosts, BigDecimal leftOver,
    BigDecimal marketingSpend, BigDecimal roasOnSales /*nullable*/, BigDecimal roasOnCommission /*nullable*/,
    long orders, long newCustomers, BigDecimal costPerNewCustomer /*nullable*/,
    long orderingCustomers, BigDecimal allCostsPerOrderingCustomer /*nullable*/,
    BigDecimal platformDiscounts, BigDecimal excludedSales,
    BigDecimal mollieFees /*null when not entered*/, boolean mollieFeesMissing,
    BigDecimal unconfirmed /*counted amount of expected items*/, List<ExpectedItem> expectedItems,
    List<CategoryAmount> costsByCategory, List<SupplierAmount> costsBySupplier,
    BigDecimal returnRate /*nullable*/, BigDecimal moneyPerOrder /*nullable*/, BigDecimal commissionRate /*nullable*/,
    List<BrandMonth> brands) {}
record BrandMonth(Long brandId, String brandName, BigDecimal sales, BigDecimal commission, BigDecimal refunds,
                  BigDecimal returnRate /*nullable*/, long orders) {}
record OverviewResponse(String from, String to, List<MonthOverview> months, BreakEven breakEven /*current month*/) {}
record BreakEven(String month, BigDecimal fixedCosts, BigDecimal recurringOtherIncome, BigDecimal commissionNeeded,
                 BigDecimal effectiveCommissionRate, BigDecimal salesNeeded /*nullable*/) {}
class OverviewService {
  OverviewResponse overview(YearMonth from, YearMonth to);              // ≤ 24 months else IAE
  List<MonthOverview> months(YearMonth from, YearMonth to);             // no cap; used by TotalsService
}
```
Endpoint: `GET /admin/business/overview?from=YYYY-MM&to=YYYY-MM`.
Definitions (spec "Figures", "Business health"): `sales` = Σ `sales` of brands; `commission` = Σ commission; `otherIncome` = Σ counted of non-voided `INCOME` entries counting in that month; `allCosts` = Σ counted of non-voided `COST` entries + `unconfirmed` + Mollie fees (`settlement_accounting_inputs.mollie_fees` for that `YYYY-MM`, null → 0); `leftOver = commission + otherIncome − allCosts`; `marketingSpend` = counted cost in `ADS` + `CREATORS` plus expected items of those categories; `roasOnSales = sales / marketingSpend`, `roasOnCommission = commission / marketingSpend`, each `null` when `marketingSpend ≤ 0`; `costPerNewCustomer = marketingSpend / newCustomers` (null when 0); `allCostsPerOrderingCustomer = allCosts / orderingCustomers` (null when 0); `inProgress` = month equals current Berlin month; `mollieFeesMissing` = finished month AND `sales ≠ 0` AND no mollie fee entered. `returnRate = −refunds / grossSales` (null when `grossSales ≤ 0`); per brand the same. `moneyPerOrder = commission/orders − mollieFees/orders` (null when `orders = 0` or `mollieFeesMissing`; when the running month has no fee entered use null as well). `commissionRate = commission / sales` (null when sales ≤ 0). `BreakEven` for the current month: `fixedCosts` = Σ counted of that month's recurring costs, expected or confirmed (entries with `recurring_cost_id` + expected items) restricted to COST; `recurringOtherIncome` = 0 in Phase 1 (recurring costs are cost-only; keep the field for the spec's formula); `commissionNeeded = fixedCosts − recurringOtherIncome`; `effectiveCommissionRate` = the month's `commissionRate`, else `${enunas.platform.commission-rate:0.18}` when the month has no sales; `salesNeeded = commissionNeeded / effectiveCommissionRate` (null when rate ≤ 0). All money scale 2 HALF_UP; ratios scale 2 (ROAS) / 4 (rates) HALF_UP.

- [ ] **Step 1: Write failing tests** in `OverviewIntegrationTest` (service-level unless noted): `leftOverIsCommissionPlusIncomeMinusCosts` (one paid order, one 100.00 cost, one 40.00 income); `roasIsNullWithoutMarketingSpend`; `roasUsesAdsAndCreatorsOnly` (HOSTING excluded); `expectedItemsCountInCostsAndUnconfirmed`; `mollieFeeIsAddedToCostsAndMissingFlagWhenAbsent` (finished month with sales, no input → `mollieFeesMissing`, fees null; running month never flags); `emptyDatabase_zerosAndNullRatios` (Review Focus 1); `refundOnlyMonth_negativeSalesRatiosDefined` (Review Focus 2: gross 0 → `returnRate` null, no exception); `returnRateIsRefundOverGrossBeforeRefunds` (100 gross, 25 refunded → 0.2500); `moneyPerOrder_commissionMinusMollieFeePerOrder`; `perBrandBreakdownMatchesSettlementReport` (finished month without excluded orders: for each brand, `BrandMonth.commission` equals `SettlementAccountingReportService.generateReport("SET-yyyy-MM").brands[].commissionNet`; backdate the order into a past month first); `breakEven_usesCurrentMonthRecurringCosts` (template 100.00 counted, rate 0.18 → commissionNeeded 100.00, salesNeeded 555.56); `rangeLongerThan24Months_badRequest`; `fromAfterTo_badRequest`; one HTTP test `overviewEndpoint_returnsJson_adminOnly` (admin 200, customer 403).
- [ ] **Step 2:** Run `./mvnw test -Dtest=OverviewIntegrationTest`. Expected: FAIL (customer-related fields stay zero until Task 8: for this task stub `newCustomers/orderingCustomers/platformDiscounts` from `LedgerFigures` returning zero, replaced in Task 8).
- [ ] **Step 3:** Implement. One `LedgerFigures` call and one entry-sum call per request (group by month), then assemble per month in Java.
- [ ] **Step 4:** Run the class. Expected: PASS.

---

### Task 8: Customer figures, platform discounts, `canStillChange`

**Files:**
- Modify: `report/LedgerFigures.java`, `report/OverviewService.java`
- Test: `business/report/OverviewCustomersIntegrationTest.java`

**Interfaces — Produces (on `LedgerFigures`):**
```java
record MonthCustomers(YearMonth month, long orderingCustomers, long newCustomers) {}
List<MonthCustomers> customersByMonth(YearMonth from, YearMonth to);
Map<YearMonth, BigDecimal> platformDiscountsByMonth(YearMonth from, YearMonth to);   // Σ orders.platform_discount_amount for orders whose first ORDER_PAYMENT ledger row falls in the month
Set<YearMonth> monthsThatCanStillChange(YearMonth from, YearMonth to, int returnPeriodDays);
```
Definitions: a buyer is `orders.buyer_id` of an order that has an `ORDER_PAYMENT` ledger row and is not excluded. `orderingCustomers(month)` = distinct buyers with such a row created in the month. `newCustomers(month)` = buyers whose **earliest** such row (over all time, not excluded orders) falls in the month; a later refund does not remove them. `monthsThatCanStillChange`: a month is flagged when `now (Berlin) < endOfMonth + returnPeriodDays + 14 days`, OR any order with an `ORDER_PAYMENT` row in that month has a `returns` row with `status IN ('REQUESTED','APPROVED','RECEIVED')` or `refund_state = 'PENDING'`. `returnPeriodDays` comes from `@Value("${enunas.business.return-period-days:14}")` in `OverviewService` (**my call**: the code has no single existing return-period setting, only a hard-coded 14 in `CustomerService` and a per-product field that defaults to 14; one property keeps it changeable).

- [ ] **Step 1: Write failing tests** in `OverviewCustomersIntegrationTest`: `repeatBuyerIsNewOnlyInFirstMonth` (same customer orders in month A and B → new in A, not in B, ordering in both); `excludedFirstOrder_makesLaterOrderTheNewCustomerMonth`; `refundDoesNotRemoveNewCustomer`; `allCostsPerOrderingCustomer` (200.00 costs, 2 distinct buyers → 100.00); `platformDiscountsCountedInMonthOfFirstPayment` (order with a platform-funded discount code: use the discount setup from `AbstractDiscountIntegrationTest` subclasses, e.g. a platform-funded `DiscountCode`; assert the sum equals `orders.platform_discount_amount`); `canStillChange_trueForRecentMonth_falseForOldMonthWithoutReturns` (backdate an order 6 months, assert false; running month true); `canStillChange_trueForOldMonthWithOpenReturn` (create a return in REQUESTED on an old order via the existing return flow or a direct `jdbc` insert into `returns` with required columns copied from `AbstractReturnRefundIntegrationTest`).
- [ ] **Step 2:** Run `./mvnw test -Dtest=OverviewCustomersIntegrationTest`. Expected: FAIL.
- [ ] **Step 3:** Implement the four methods with `JdbcClient` and wire them into `OverviewService`, replacing the Task 7 stubs.
- [ ] **Step 4:** Run `OverviewCustomersIntegrationTest` and `OverviewIntegrationTest`. Expected: PASS.

---

### Task 9: All-time totals

**Files:**
- Create: `report/TotalsService.java`, `report/TotalsController.java`, `report/dto/TotalsResponse.java`
- Test: `business/report/TotalsIntegrationTest.java`

**Interfaces — Consumes:** `OverviewService.months`, `LedgerFigures`, `BrandEconomicsRepository`, `PaymentAlertRepository`. **Produces:**
```java
record TotalsResponse(String start /*YYYY-MM, null when nothing exists*/, String through /*current month*/,
    BigDecimal leftOver, BigDecimal commission, BigDecimal otherIncome, BigDecimal allCosts, BigDecimal sales,
    BigDecimal marketingSpend, BigDecimal roasOnSales, BigDecimal roasOnCommission,
    long newCustomers, BigDecimal costPerNewCustomer, long orderingCustomers, BigDecimal allCostsPerOrderingCustomer,
    BigDecimal legacyCommissionGross /*pre-V5 platform_fee, separate, not in leftOver*/,
    BigDecimal unrecoveredBrandDebt /*Σ brand_economics.outstanding_debt, not subtracted*/,
    List<String> monthsWithoutCosts, List<String> monthsWithMollieFeesMissing, long openPaymentAlerts) {}
class TotalsService { TotalsResponse totals(); }
```
Endpoint `GET /admin/business/totals`. `start` = earliest of `LedgerFigures.firstLedgerMonth()`, the earliest counting month of any non-voided entry, the earliest `first_month` of any recurring cost; none → all amounts zero and `start = null`. Amounts are the **sum of `months(start, current)`** (so totals equal the summed months by construction); customer counts and ratios are computed over the whole range (distinct buyers across all months, not summed per month): add `LedgerFigures.customersOverall()` returning `{orderingCustomers, newCustomers}` for all time (new customers overall = distinct buyers with a non-excluded paid order). `legacyCommissionGross` = Σ `platform_fee` of `ORDER_PAYMENT`/`REFUND_REVERSAL` rows where `commission_net IS NULL`. `monthsWithoutCosts` = months in range with no non-voided `COST` entry and no confirmed/expected recurring items; `monthsWithMollieFeesMissing` = months with `mollieFeesMissing`.

- [ ] **Step 1: Write failing tests** in `TotalsIntegrationTest`: `emptyDatabase_zerosAndNullStart` (Review Focus 1); `totalsEqualSumOfMonths` (orders in two past months + entries; compare `leftOver`, `commission`, `allCosts`, `sales` with the summed `OverviewService.months` result); `customerCountsAreDistinctOverWholeRange` (one repeat buyer counted once, not once per month); `legacyCommissionIsSeparateAndNotInLeftOver` (set `commission_net = NULL, platform_fee = 18.00` on one row via jdbc); `unrecoveredBrandDebtIsShownNotSubtracted` (set `brand_economics.outstanding_debt = 30.00`; `leftOver` unchanged); `listsMonthsWithoutCosts`; `startUsesEarliestOfLedgerEntryAndRecurring`; `openPaymentAlertsCountsUnresolvedOnly` (insert two alerts via jdbc, resolve one); HTTP `totalsEndpoint_adminOnly`.
- [ ] **Step 2:** Run `./mvnw test -Dtest=TotalsIntegrationTest`. Expected: FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run the class. Expected: PASS.

---

### Task 10: Monthly backup export (ZIP of CSVs)

**Files:**
- Create: `export/MonthlyExportService.java`, `export/ExportController.java`
- Test: `business/export/MonthlyExportIntegrationTest.java`

**Interfaces — Consumes:** `OverviewService`, `BusinessEntryService`/repositories, `CsvCells.cell`. **Produces:** `byte[] MonthlyExportService.zip(YearMonth month)`; endpoint `GET /admin/business/export?month=YYYY-MM` → `application/zip`, `Content-Disposition: attachment; filename="business-YYYY-MM.zip"`.
ZIP (`java.util.zip.ZipOutputStream`, UTF-8) contains exactly: `overview.csv` (one row of the month's figures: every scalar field of `MonthOverview`), `entries.csv` (all entries counting in the month, **voided included**, with a `voided` column), `entry-history.csv` (history rows of those entries), `recurring-costs.csv` (all templates), `excluded-orders.csv` (all currently excluded orders). Every text cell goes through `CsvCells.cell`. (`attribution.csv` is added in Phase 2.)

- [ ] **Step 1: Write failing tests:** `zipContainsFiveCsvFiles` (open with `ZipInputStream`, assert names); `entriesCsvIncludesVoidedEntry`; `historyCsvHasRowsForEditedEntry`; `textCellsAreFormulaEscaped` (supplier `=HYPERLINK("x")` appears with leading `'`); `overviewCsvHasMonthAndLeftOver`; `badMonth_badRequest`; `customerGets403`.
- [ ] **Step 2:** Run `./mvnw test -Dtest=MonthlyExportIntegrationTest`. Expected: FAIL.
- [ ] **Step 3:** Implement. One small private `csv(List<String> header, List<List<String>> rows)` helper in the service.
- [ ] **Step 4:** Run the class. Expected: PASS.

---

### Task 11: Frontend handoff document and final verification

**Files:**
- Create: `docs/frontend-handoff-business-dashboard.md`

Contents (written from the code as shipped, not from this plan): screens (entries list/form with VAT preview and duplicate warnings, recurring costs with confirm, excluded orders, monthly overview with per-brand table, all-time totals), every Phase 1 endpoint with a real request/response JSON example, the labels and "–" rule, the cautions (Sales includes VAT and is mostly the brands' money; "Left over" is not profit or taxable; ROAS on sales mixes gross with net; `canStillChange`, `mollieFeesMissing`, `unconfirmed`, `openPaymentAlerts` warnings; unrecovered brand debt shown, not subtracted; months without costs listed; the "enter monthly ad spend or the card charges, never both" rule; refunds can make a month negative; not GoBD-compliant, ask the tax advisor), and the owner actions (check DB provider backups and test a restore; download the monthly ZIP and store it outside the database provider). Channel and campaign are free text in Phase 1; Phase 2 maps them to channels by name, so use consistent names.

- [ ] **Step 1:** Write the document by reading the shipped controllers and DTOs and calling each endpoint once in a test run to copy real JSON (use the integration tests' responses; do not invent fields).
- [ ] **Step 2:** Run the whole suite in the background: `./mvnw test` from `backend/`. Expected: BUILD SUCCESS, 871 prior tests plus the new ones, 0 failures. Report any failure by name, even if it looks unrelated.
- [ ] **Step 3:** Report the final list of new migration number, endpoints and class names for the Phase 2 plan header. Do not commit.

---

## Self-review notes

- **Spec coverage:** Entries (Tasks 1–3), VAT (1), history and void (2), recurring (4), excluded orders (5), figures and health (6–8), per-brand and settlement-equality test (7), `canStillChange` (8), all-time totals incl. brand debt, legacy commission, alerts (9), backup (10), handoff (11). Deferred to later phases by the spec: channels, attribution, detail view, per-channel return rate, payback, `attribution.csv`.
- **My calls beyond the spec:** one migration V47 for all Phase 1 tables; stored `counted_amount` and `vat_amount` columns (recomputed on every write, simpler SUMs); `excluded_order_log` table for "un-excluding is logged"; `enunas.business.return-period-days` property (default 14); `recurringOtherIncome` fixed at 0 in Phase 1; month bucketing in SQL via `AT TIME ZONE 'Europe/Berlin'`, which is equivalent to the Berlin→UTC bounds and handles DST.
- **Type check:** `ExpectedItem`, `EntryRequest/Response`, `MonthBrandFigures`, `MonthOverview`, `LedgerFigures` methods are defined once and referenced by the same names in later tasks.
