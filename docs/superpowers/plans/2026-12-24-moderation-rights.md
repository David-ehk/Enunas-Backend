# Moderation rights and netSpent Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A suspended brand cannot change its shop content, a brand cannot undo the admin's moderation, and the admin sees what each customer really spent.
**Architecture:** One new component decides whether a user may edit a product; it replaces four copies of the ownership check (ProductService:577, ProductListingService:249, ProductVariantService:118, MediaService:244-251). The customer's amount comes from the ledger, like the platform figures.
**Tech Stack:** Spring Boot, JPA, PostgreSQL (Testcontainers), JUnit 5, Mockito.
**Spec:** brief-moderation.md in this folder; owner decision in progress.md line 72.
Read from backend 031169e; line numbers may move. Copy this file to docs/superpowers/plans/2026-12-24-moderation-rights.md in the first commit. Base package: com.enunas.backend.

## Global Constraints
- A suspended brand may still: ship open orders, report a shipping problem, answer withdrawals, handle returns, read everything of its own, and edit its profile and return address (needed for returns).
- Only SUSPENDED is new. PENDING_REVIEW and REJECTED keep today's rights; report it if they look wrong.
- Refusals use IllegalStateException; check in GlobalExceptionHandler that this is answered with 409. Foreign products keep SecurityException. Check ownership first, so nobody learns the state of a foreign brand.
- Message for the brand, exactly: `Deine Marke ist gesperrt. Produkte und Rabattcodes kannst du gerade nicht ändern.`
- No migration. Existing tests stay unchanged.

## Review Focus
- The brand is suspended while a product form is open: saving is refused and nothing is half saved (Task 1).
- A brand reactivated by the admin can edit again at once (Task 1).
- A detour over INACTIVE or ARCHIVED (Task 2).
- A cancelled item that also refunds shipping (Task 3).
- A customer without any paid order gets 0.00, not null (Task 3).

### Task 1: A suspended brand cannot change shop content
**Files:** Create `product/ProductEditAccess.java`. Modify the four services above, `discount/DiscountService.java`, the services behind `sizechart/SizeChartController`, `ai/ProductSuggestionController`, `ai/SizeChartExtractionController`. Test: `product/integration/SuspendedBrandEditIntegrationTest.java`.
**Interfaces, produces:** component `ProductEditAccess` with `Product requireEditable(Long productId, User user)`, `void requireEditable(Product product, User user)`, `void requireNotSuspended(BrandPartner brand)`. brief-admin-media.md later adds the admin only here.
- [ ] Step 1: failing tests through the HTTP layer: `suspendedBrand_cannotCreateProduct`, `..._cannotUpdateOrDeleteProduct`, `..._cannotChangeListings`, `..._cannotChangeVariants`, `..._cannotChangeMedia` (upload-url, images, videos), `..._cannotCreateOrChangeDiscountCode`, `..._cannotChangeSizeCharts`: each 409 with the message, database unchanged. `suspendedBrand_canStillShipAndHandleReturns`, `suspendedBrand_canStillEditReturnAddress`: 200. `reactivatedBrand_canEditAgain`: 200. `foreignProductOfSuspendedBrand_isRefusedAsForeign`: same answer as today for a foreign product.
- [ ] Step 2: run the class, expect FAIL.
- [ ] Step 3: implement; the four private ownership methods disappear. ProductService.createProduct and DiscountService create and update call requireNotSuspended on the caller's brand.
- [ ] Step 4: list every brand write endpoint in the report as refused or allowed. Run the class plus all product, media, discount and sizechart tests, expect PASS. Commit `feat: a suspended brand cannot change products or discount codes`.

### Task 2: A brand cannot undo the admin's moderation
**Files:** Modify `product/ProductService.java` (applyBrandStatusChange). Test: extend the existing test class of the brand's status change, or create `product/integration/ModerationStatusIntegrationTest.java`.
- [ ] Step 1: failing tests: a product in SUSPENDED and one in REJECTED refuse the brand's change to INACTIVE, ARCHIVED and ACTIVE (409, status unchanged). `admin_canReactivateHiddenProduct`: ACTIVE. `brand_canStillPauseAndResumeOwnProduct`: ACTIVE to INACTIVE to ACTIVE.
- [ ] Step 2: run, expect FAIL for INACTIVE and ARCHIVED.
- [ ] Step 3: refuse every target while the current status is in MODERATION_STATUSES. The other fields of the update keep today's behaviour. If an existing test expects ARCHIVED to work from a moderation status, stop and report it.
- [ ] Step 4: run, expect PASS. Commit `fix: a brand cannot undo the admin's moderation by a detour`.

### Task 3: netSpent per customer
**Files:** Modify `customer/dto/CustomerResponseDto.java`, `CustomerOrderStatsDto.java`, `CustomerOrderStatsRow.java`, `customer/CustomerService.java`, and the query OrderRepository.getOrderStatsByBuyer or a sibling in the ledger repository. Test: `customer/integration/CustomerNetSpentIntegrationTest.java`.
**Interfaces, produces:** `BigDecimal netSpent` in CustomerResponseDto: ORDER_PAYMENT plus SHIPPING_REVENUE minus REFUND_REVERSAL of the customer's orders, scale 2. First check in the query of GET /admin/business/totals which sign the reversals carry and whether shipping has its own reversal, and follow the same rule. PAYOUT_TRANSFER never counts. Excluded test orders DO count here, as on the page today.
- [ ] Step 1: failing tests: `paidOrder_countsInFull`; `cancelledItemWithShippingRefund_54_90`: brand A 50.00 + 4.90 shipping, brand B 30.00 + 4.90, admin cancels B's only item, netSpent 54.90; `fullRefund_isZero`; `noOrders_isZero`; `twoCustomers_areNotMixed`; the list and the single customer show the same amount; the list uses a fixed number of queries for 1 and for 3 customers.
- [ ] Step 2: run, expect FAIL. Step 3: implement. totalOrders and totalSpent stay as they are.
- [ ] Step 4: run, expect PASS, then the full suite in one-fork batches. Commit `feat: the admin sees what a customer really spent`.

After each task: report, fresh reviewer, thermo pass. Website follow-up (separate, after this is live): lib/customerSpending.ts reads netSpent and its own calculation disappears.

### Task 4: Small points from review-be-e.md (after Task 3, one commit each)
- [ ] C1 and Q1: a foreign return number answers like an unknown one ("Return not found") on receive and label, through one ownership method. The requirement changed, so `otherBrandCannotConfirm` changes from 403 to the unknown-number answer; say so in the report.
- [ ] Q2: the simpler `somethingLeftToShip` and the comment at the bare `false` (review-5.md, pass 2, points 1 and 3). Q3: rename the placeholder so that the footer special case in EmailTemplates.render disappears.
