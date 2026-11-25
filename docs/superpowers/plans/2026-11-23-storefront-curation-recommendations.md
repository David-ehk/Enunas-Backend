# Storefront Curation + Personalized Recommendations Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Persist the admin Schaufenster curation server-side and serve a per-customer "Empfehlungen" rail from `GET /storefront/recommendations`.

**Architecture:** New package `com.enunas.backend.storefront`. Two pure, unit-tested functions (`AffinityCalculator`, `RecommendationRanker`) carry all scoring/slotting logic; a thin service loads data (curation rows, one order-history query, one batched visibility+mapping call into `ProductService`) and feeds them. Curation is a row-per-pick table with `ON DELETE CASCADE` to products.

**Tech Stack:** Java 21, Spring Boot 4.0.5, Spring Data JPA, PostgreSQL, Flyway, JUnit 5 + AssertJ, Testcontainers (`test` + `mock-payments` profiles).

**Spec:** `docs/superpowers/specs/2026-11-23-storefront-curation-recommendations-design.md` — read it before your task; it is the source of truth for behaviour.

## Global Constraints

- Work on `master` in place (no worktree). **Never `git add` / `git commit` / `git push`** — the user commits. Leave changes in the working tree.
- Every implementer runs under the `ponytail` skill (full): shortest working diff, reuse existing code, no new dependencies.
- TDD: write the test, run it, see it fail, then implement.
- Never edit an applied Flyway migration; the new one is `V39__storefront_curation.sql`.
- No change to existing endpoints/DTOs except additive. Reuse `ProductRepository.STOREFRONT_BROWSABLE_LISTING` — no second copy of the visibility rule.
- Segment JSON values lowercase: `streetwear | cultural | athleisure | experimental | star`. Product IDs in curation JSON are strings.
- Defaults: `app.recommendations.half-life-days: 90`, `app.recommendations.last-purchase-bonus: 0.5`. `size` default 8, clamp 1..24.
- No STAR tier for customers; no affinity cache; no `/admin/customers/{id}/affinity`.
- Run tests from `backend/`: `./mvnw -q test -Dtest=<Class>`. If you see mass `NoClassDefFoundError`, that's OneDrive/IDE file locks, not a regression — rerun.

## Review Focus

1. Curated product later SUSPENDED / listing deactivated → silently dropped from the public curation and the rail, never a 404 or a broken card. (Task 3, Task 5 tests)
2. Customer whose only purchases are non-clothing / no catalogue category → treated as no history (anonymous path), not a divide-by-zero / NaN scores. (Task 1 test)
3. Every curated pool empty or fully filtered out (all already bought) → rail still filled from newest visible products. (Task 5 test)
4. `excludeProductId` pointing at a product that is also in a pool and in "newest" → appears nowhere. (Task 5 test)
5. Admin deletes a product that's curated → next admin GET omits it and PUT of that GET body succeeds. (Task 3 test)

---

### Task 1: Segment model + `AffinityCalculator` (pure)

**Files:**
- Create: `backend/src/main/java/com/enunas/backend/storefront/Segment.java`
- Create: `backend/src/main/java/com/enunas/backend/storefront/QualifyingLine.java`
- Create: `backend/src/main/java/com/enunas/backend/storefront/CustomerAffinity.java`
- Create: `backend/src/main/java/com/enunas/backend/storefront/RecommendationProperties.java`
- Create: `backend/src/main/java/com/enunas/backend/storefront/AffinityCalculator.java`
- Modify: `backend/src/main/resources/application.yaml` (add `app.recommendations` block next to `app.micro-cache`)
- Test: `backend/src/test/java/com/enunas/backend/storefront/AffinityCalculatorTest.java`

**Interfaces — Produces:**
- `enum Segment { STREETWEAR, CULTURAL, ATHLEISURE, EXPERIMENTAL, STAR }` with `@JsonValue String key()` → lowercase name; `static Optional<Segment> fromKey(String)`; `static Segment of(ProductCatalogueCategory)`; `static final List<Segment> PRIORITY = [STAR, STREETWEAR, CULTURAL, ATHLEISURE, EXPERIMENTAL]`; `static final List<Segment> SCORED = [STREETWEAR, CULTURAL, ATHLEISURE, EXPERIMENTAL]`.
- `record QualifyingLine(long productId, Set<Segment> segments, BigDecimal amount, LocalDateTime paidAt)` — `segments` never contains STAR (caller strips it).
- `record CustomerAffinity(Map<Segment, Double> scores, Segment primary)` with `static final CustomerAffinity NONE = new CustomerAffinity(Map.of(), null)` and `boolean isEmpty()`.
- `@ConfigurationProperties("app.recommendations") record RecommendationProperties(double halfLifeDays, double lastPurchaseBonus)` — register via `@EnableConfigurationProperties` on the storefront service/controller config (not on `SecurityConfiguration`).
- `final class AffinityCalculator { static CustomerAffinity computeAffinity(List<QualifyingLine> lines, LocalDateTime now, RecommendationProperties cfg) }`

- [ ] **Step 1: Write failing tests** (`cfg = new RecommendationProperties(90, 0.5)`, `now = 2026-11-23T12:00`)
  - `singlePurchase_givesAllWeightToItsSegment`: one STREETWEAR line → `scores == {STREETWEAR:1.0}`, `primary == STREETWEAR`.
  - `multiCategoryProduct_splitsEqually`: one line {STREETWEAR, CULTURAL} → each 0.5 (within 1e-9).
  - `olderPurchaseDecays`: STREETWEAR 100€ paid `now-90d`, CULTURAL 100€ paid `now` → before bonus raw = 50 vs 100; with bonus (CULTURAL is latest, +0.5×100) → CULTURAL 150 / STREETWEAR 50 → `scores.get(CULTURAL) == 0.75`, primary CULTURAL.
  - `lastPurchaseBonus_flipsPrimary`: STREETWEAR 100€ `now-10d`, CULTURAL 60€ `now` → raw S≈92.6, C=60; bonus 0.5×92.6≈46.3 → C≈106.3 > S → `primary == CULTURAL`.
  - `noSegmentLines_areNoHistory`: lines with empty `segments` only → `isEmpty()`; also `List.of()` → `isEmpty()`; no NaN anywhere.
  - `tieBreak_usesPriorityOrder`: equal ATHLEISURE and STREETWEAR scores → primary STREETWEAR.
  - `Segment_jsonKeyIsLowercase`: `Segment.STREETWEAR.key()` → `"streetwear"`; `fromKey("star")` → STAR; `fromKey("x")` empty.
- [ ] **Step 2: Run** `./mvnw -q test -Dtest=AffinityCalculatorTest` → FAIL (classes missing).
- [ ] **Step 3: Implement** per spec Part 2: weight = `amount × 0.5^(days/halfLife)` (days fractional, from `Duration.between(paidAt, now)`), split over segments; bonus = `lastPurchaseBonus × max(raw)` split over the most recent line-with-segments' segments; normalize; primary = max with ties by `SCORED` order. Add yaml block:
  ```yaml
  recommendations:
    half-life-days: 90
    last-purchase-bonus: 0.5
  ```
- [ ] **Step 4: Run** same command → PASS.

---

### Task 2: `RecommendationRanker` (pure slotting/interleave/backfill)

**Files:**
- Create: `backend/src/main/java/com/enunas/backend/storefront/RecommendationRanker.java`
- Test: `backend/src/test/java/com/enunas/backend/storefront/RecommendationRankerTest.java`

**Interfaces:**
- Consumes: `Segment`, `CustomerAffinity` (Task 1).
- Produces: `record Ranking(List<Long> productIds, Segment primarySegment)` (nested in `RecommendationRanker` or own file) and
  `static Ranking rank(Map<Segment, List<Long>> pools, CustomerAffinity affinity, List<Long> newest, int size)`.
  Contract: `pools` and `newest` are **already filtered** (visible, not excluded, not purchased) and in admin / newest order; the ranker only dedupes across them. `affinity.isEmpty()` → anonymous path.

- [ ] **Step 1: Write failing tests** (product ids as small longs)
  - `anonymous_takesFirstNonEmptyPoolInPriorityOrder`: STAR empty, STREETWEAR [1,2], CULTURAL [3] , size 2 → `[1,2]`, primary STREETWEAR.
  - `anonymous_backfillsFromLaterPoolsThenNewest`: STREETWEAR [1], CULTURAL [2], newest [9,1,8], size 4 → `[1,2,9,8]`.
  - `personalized_largestRemainderAndInterleave`: scores {STREETWEAR 0.6, CULTURAL 0.3, ATHLEISURE 0.1}, pools S[1..10], C[11..20], A[21..30], size 8 → quotas 4.8/2.4/0.8 → floors 4/2/0, remainders give +1 to S (0.8) and +1 to A (0.8 tie with S → priority order S first, then A) → S5,C2,A1 → interleaved `[1,11,21,2,12,3,4,5]`, primary STREETWEAR.
  - `personalized_topSegmentGetsAtLeastOneSlot`: scores {STREETWEAR 0.05, CULTURAL 0.95}, size 1 → `[firstOf CULTURAL]`.
  - `personalized_keepsAdminOrderWithinSegment`: S pool [5,3,9] → S items appear in order 5,3,9.
  - `personalized_shortPoolBackfillsByScoreThenPriorityThenNewest`: S [1] (score .7), C [] (.3), STAR [7], newest [8,9], size 4 → `[1,7,8,9]`.
  - `dedupesAcrossPoolsAndNewest`: id 1 in S, C and newest → appears once.
  - `emptyEverything_returnsNewest`: all pools empty, newest [9,8], size 2 → `[9,8]`, primary `null`.
- [ ] **Step 2: Run** `./mvnw -q test -Dtest=RecommendationRankerTest` → FAIL.
- [ ] **Step 3: Implement** `rank` per spec Part 3. Allocation over segments with score > 0 using `SCORED` order for remainder ties; interleave round-robin in descending-score order; backfill order: leftover items of scored segments by score desc → every pool in `Segment.PRIORITY` order → `newest`. Primary: `affinity.primary()` when personalized; the first contributing pool's segment when anonymous; `null` when only newest was used.
- [ ] **Step 4: Run** → PASS.

---

### Task 3: Curation persistence + admin/public curation endpoints

**Files:**
- Create: `backend/src/main/resources/db/migration/V39__storefront_curation.sql` (DDL exactly as spec Part 1; V38 is taken by the upsell migration)
- Create: `backend/src/main/java/com/enunas/backend/storefront/CurationItem.java` (entity, table `storefront_curation_items`, composite PK `(section, position)`, `@ManyToOne(fetch=LAZY) product` or plain `productId` — builder's choice)
- Create: `backend/src/main/java/com/enunas/backend/storefront/CurationItemRepository.java`
- Create: `backend/src/main/java/com/enunas/backend/storefront/dto/CurationData.java` — `record CurationData(List<String> trendy, List<String> drops, Map<String, List<String>> recommendations)`
- Create: `backend/src/main/java/com/enunas/backend/storefront/CurationService.java`
- Create: `backend/src/main/java/com/enunas/backend/storefront/StorefrontController.java` (`/storefront`) and `AdminStorefrontController.java` (`/admin/storefront`)
- Modify: `backend/src/main/java/com/enunas/backend/product/ProductRepository.java` — add visible-by-ids query
- Modify: `backend/src/main/java/com/enunas/backend/product/ProductService.java` — add batch method
- Modify: `backend/src/main/java/com/enunas/backend/config/SecurityConfiguration.java` — `GET /storefront/**` permitAll (next to the `/brands/**` rule)
- Modify: `backend/src/main/java/com/enunas/backend/config/MicroCacheFilter.java` — add `"/storefront/**"` to `PATHS`
- Test: `backend/src/test/java/com/enunas/backend/storefront/CurationIntegrationTest.java` (extends `AbstractDiscountIntegrationTest`; its TRUNCATE … products CASCADE already clears the new table)

**Interfaces — Produces:**
- `ProductRepository`: `@Query("SELECT p FROM Product p WHERE p.id IN :ids AND p.status = 'ACTIVE' AND " + STOREFRONT_BROWSABLE_LISTING) List<Product> findStorefrontVisibleByIdIn(@Param("ids") Collection<Long> ids)`
- `ProductService`: `@Transactional(readOnly = true) public List<ProductResponseDto> getVisibleInOrder(List<Long> ids)` — visible only, input order preserved, uses the existing batched `lowestActivePrices(priceLookupIds(...))` + `toResponse(product, prices)` path. Empty input → empty list, no query.
- `CurationService`:
  - `CurationData get()` — admin view, all stored ids.
  - `CurationData getPublic()` — each list filtered via `getVisibleInOrder` (one call over the union of ids).
  - `CurationData replace(CurationData data)` — `@Transactional`; deletes all rows, inserts in order.
  - `Map<Segment, List<Long>> recommendationPools()` — raw ids per segment, admin order (Task 5 consumes).
- Section keys: `"trendy"`, `"drops"`, `"recommendations:" + segment.key()`.

- [ ] **Step 1: Write failing integration tests** (seed products with `seedListing`; add catalogue categories via `jdbc.update("INSERT INTO product_catalogue_categories (product_id, category) VALUES (?, ?)", …)` where needed)
  - `put_preservesOrderAndDedupes`: PUT trendy `["3","1","3","2"]` → response and subsequent admin GET trendy `["3","1","2"]`; every segment key present as `[]`.
  - `put_unknownProductId_400`: trendy `["999999"]` → 400; prior state unchanged.
  - `put_unknownSegmentKey_400`: `recommendations: {"streetwar": ["1"]}` → 400.
  - `put_unknownTopLevelKey_400`: body with `"trendyy": []` → 400.
  - `put_nonNumericId_400`: `["abc"]` → 400.
  - `put_asCustomer_403` and `put_anonymous_401`.
  - `missingLists_areEmptyNotNull`: PUT `{}` → GET returns `trendy: []`, `drops: []`, all 5 segment keys `[]`.
  - `publicGet_hidesNonVisible`: curate products A, B; set B `status='SUSPENDED'` via jdbc → public GET trendy `[A]`, admin GET `[A,B]`.
  - `deletedProduct_dropsOut_andAdminCanSaveAgain` (Review Focus 5): curate A, B; `jdbc.update("DELETE … products WHERE id=B")` (or `productService.purgeProduct`) → admin GET `[A]`; PUT that body → 200.
  - `publicGet_anonymous_200`.
- [ ] **Step 2: Run** `./mvnw -q test -Dtest=CurationIntegrationTest` → FAIL.
- [ ] **Step 3: Implement.** Validation in `replace`: unknown section keys / non-numeric ids / ids not in `productRepository.findAllById` → `IllegalArgumentException` naming them (already mapped to 400 by `GlobalExceptionHandler`). Reject unknown top-level JSON keys (e.g. `@JsonAnySetter` collecting extras → throw, or a per-DTO strict setting — whichever is shortest and passes the test). Null lists → empty.
- [ ] **Step 4: Run** → PASS. Also run `./mvnw -q test -Dtest='*StorefrontListingGate*,*MicroCache*'` → PASS (no regression in the touched gate/filter).

---

### Task 4: Customer purchase-history query

**Files:**
- Create: `backend/src/main/java/com/enunas/backend/order/PurchasedLineRow.java` — `record PurchasedLineRow(Long productId, BigDecimal lineTotal, Integer quantity, Long returnedQuantity, LocalDateTime paidAt)`
- Modify: `backend/src/main/java/com/enunas/backend/order/OrderItemRepository.java`
- Test: `backend/src/test/java/com/enunas/backend/order/integration/PurchasedLineRowsIntegrationTest.java` (extends `AbstractReturnRefundIntegrationTest` — package-private, so the test must live in `order.integration`)

**Interfaces — Produces:**
- `List<PurchasedLineRow> findPurchasedLineRows(@Param("buyerId") Long buyerId, @Param("statuses") Collection<OrderStatus> statuses)` — JPQL constructor expression. Rows: items of orders where `o.buyer.id = :buyerId`, `o.status IN :statuses`, a `Payment` for the order has `paidAt IS NOT NULL`, and `oi.cancelledAt IS NULL` (excludes PENDING and CANCELLED cancellation states). `productId` via `oi.variant.product.id` (NOT `listingIdSnapshot`). `returnedQuantity` = `COALESCE(SUM(ri.quantityReturned), 0)` over `ReturnItem ri` with `ri.orderItem = oi` and `ri.returnOrder.status IN (RECEIVED, REFUNDED)` (subquery). Fully-returned lines **are** returned (Task 5 needs them for the purchased set). Callers pass `OrderStatus.PAID_ORDER_STATUSES`.

- [ ] **Step 1: Write failing tests**
  - `paidLine_isReturned_withProductId`: `deliveredOrder(null)` fixture → one row per item, `productId` equals the item's variant's product id, `paidAt` non-null, `returnedQuantity == 0`.
  - `unpaidOrder_excluded`: order placed, never `confirmPaid` → no rows.
  - `cancelledItem_excluded`: `paidTwoBrandOrder` then `settleCancelledViaJdbc(item)` → that item absent; also `claimViaJdbc` (PENDING) → absent.
  - `receivedReturn_countsReturnedQuantity`: `receivedReturn(f, itemId, 1)` on a qty-2 line → `returnedQuantity == 1`.
  - `requestedReturn_notCounted`: `requestReturn(...)` only → `returnedQuantity == 0`.
  - `otherBuyersLines_excluded`.
- [ ] **Step 2: Run** `./mvnw -q test -Dtest=PurchasedLineRowsIntegrationTest` → FAIL.
- [ ] **Step 3: Implement** the query.
- [ ] **Step 4: Run** → PASS.

---

### Task 5: Recommendation endpoint

**Files:**
- Create: `backend/src/main/java/com/enunas/backend/storefront/RecommendationService.java`
- Create: `backend/src/main/java/com/enunas/backend/storefront/dto/RecommendationResponse.java` — `record RecommendationResponse(boolean personalized, Segment primarySegment, List<ProductResponseDto> products)`
- Modify: `StorefrontController.java` (Task 3) — add `GET /storefront/recommendations`
- Create: `docs/frontend-handoff-storefront-recommendations.md` (repo root `docs/`)
- Test: `backend/src/test/java/com/enunas/backend/storefront/RecommendationIntegrationTest.java` (extends `AbstractDiscountIntegrationTest`)

**Interfaces:**
- Consumes: `CurationService.recommendationPools()` (T3), `ProductService.getVisibleInOrder` (T3), `OrderItemRepository.findPurchasedLineRows` + `PurchasedLineRow` (T4), `AffinityCalculator.computeAffinity` + `RecommendationProperties` (T1), `RecommendationRanker.rank` (T2), `ProductService.getActiveProducts(Pageable)` for newest (sort `id` desc).
- Produces: `RecommendationResponse recommend(User viewer, int size, Long excludeProductId)`.

Flow: clamp size 1..24 → if `viewer != null && viewer.getRole() == Role.CUSTOMER` load rows; purchased set = all row productIds; qualifying lines = rows with `effectiveQty = quantity − returnedQuantity > 0`, `amount = lineTotal × effectiveQty / quantity`, segments = product's `catalogueCategory` mapped via `Segment.of`, minus STAR (load categories for the involved products in one go) → `computeAffinity(lines, LocalDateTime.now(clock), props)` (inject the existing `Clock` bean) → candidate ids = union of pools + newest page (`PageRequest.of(0, size + purchased.size() + 1, Sort.by(DESC, "id"))`) → `getVisibleInOrder(candidates)` once → drop `excludeProductId` and purchased → filtered pools/newest → `rank` → map ids to DTOs. `personalized = !affinity.isEmpty()`. Controller sets `Cache-Control: private, no-store` when personalized.

- [ ] **Step 1: Write failing tests**
  - `anonymous_usesFirstNonEmptyPoolInPriorityOrder`: curate streetwear [A,B], cultural [C] → `personalized=false`, `primarySegment="streetwear"`, products ids start `[A,B]`; each product has the `GET /products/{id}` shape (assert `id`, `name`, `price`, `catalogueCategory` keys).
  - `customer_personalizedFromPurchases`: customer buys (order + `confirmPaid`) a CULTURAL product P; curate cultural [P, C1, C2], streetwear [S1] → `personalized=true`, `primarySegment="cultural"`, P absent (already bought), C1 before S1, response header `Cache-Control` contains `private`.
  - `excludesExcludeProductId_everywhere` (Review Focus 4): X in streetwear pool and newest → `?excludeProductId=X` → X absent.
  - `nonVisibleCurated_skipped` (Review Focus 1): curated product's listing `active=false` → absent, no error.
  - `backfillsToSize_fromNewest` (Review Focus 3): empty curation, 5 visible products, `size=3` → 3 products, newest first, `primarySegment` null.
  - `customerWithOnlyNonClothing_isAnonymousPath` (Review Focus 2): purchase of a product with no catalogue category → `personalized=false`.
  - `adminToken_treatedAsAnonymous`.
  - `sizeClamped`: `size=100` → at most 24 products.
- [ ] **Step 2: Run** `./mvnw -q test -Dtest=RecommendationIntegrationTest` → FAIL.
- [ ] **Step 3: Implement** service, endpoint, and write the handoff doc (endpoints, JSON shapes from the spec, optional-auth incl. expired token → 401 like `/products/**`, cache headers, string IDs, lowercase segments, preview products may appear).
- [ ] **Step 4: Run** → PASS.

---

### Task 6: Full verification

- [ ] **Step 1:** `./mvnw -q test` from `backend/` → all green (report the summary line; flaky lock errors → rerun once and say so).
- [ ] **Step 2:** `git status` — confirm only the files listed in Tasks 1–5 changed; nothing committed.
