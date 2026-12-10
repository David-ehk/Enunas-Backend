# Open Issues (Backend Handoff 2026-12-10) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship the backend part of the 2026-12-10 open-issues handoff (§1–§9): reset-code hardening, health endpoint, withdrawal function, product safety + warranty, per-brand free shipping, tax preparation, upsell fixes, image resize, housekeeping.

**Architecture:** Additive changes on the existing Spring Boot modular packages. New features with their own lifecycle get their own package (`withdrawal/`, `tax/`, `media/processing/`); everything else is a field/query/branch on existing code. Flyway migrations V51–V54.

**Tech Stack:** Java 21, Spring Boot 4.1.3, JPA/Flyway/Postgres, Testcontainers integration tests, AWS SDK v2 S3, JavaMail via `EmailService`.

**Spec:** handoff text (pasted into the session; copy of the backend section is the source of truth) + design `C:\dev\enunas\docs\superpowers\specs\2026-12-10-open-issues-design.md`.

## Global Constraints

- **No git commits.** The owner commits everything at the end. Every "Commit" step in the TDD skill is skipped.
- Every implementer runs under the `ponytail` skill (full): reuse before writing, no single-implementation interfaces, shortest diff. TDD order: failing test → minimal code → green.
- Tests: `cd backend && ./mvnw test -Dtest=<Class>`; Docker must be running (Testcontainers). Integration test infra: see existing `*IntegrationTest` classes (profiles `test`,`mock-payments`); copy their setup, don't invent one.
- Never edit an applied migration (V1–V50). New ones: **V51** withdrawal, **V52** product safety, **V53** free-shipping threshold, **V54** seller identity.
- Every new DTO field is additive (old frontends keep working). Nullable unless stated.
- Customer/brand-facing text is German; code comments English.
- Emails: `EmailService.sendPlainTextEmail(to, subject, body)` from an `@TransactionalEventListener(phase = AFTER_COMMIT)` listener, failure logged as `EMAIL_DELIVERY_FAILURE type=... ` and swallowed (copy `OrderItemsCancelledEmailListener`). Admin address: `@Value("${admin.email}")`.
- Berlin time for anything a human reads (`ZoneId.of("Europe/Berlin")`); JVM is UTC.
- New `OrderService` code only where unavoidable (it is >2,000 lines); new behaviour lives in its own service.

## Decisions from grilling (owner, 2026-12-10)

- D1 Withdrawal runs in two steps: declaration + returns + emails commit first; refunds of unshipped items after. A failed refund never loses the declaration (ERROR log with declaration id).
- D2 Shipped-but-not-delivered items: declaration only, brand/admin mail says "Retoure nach Zustellung anlegen"; no automatic return.
- D3 Duplicate emails accepted: the existing cancellation mail (refund amount) and the withdrawal receipt both go out.
- D4 `ip_hash` = SHA-256(ip + `${jwt.secret-key}`); no new env var.
- D5 PStTG `consideration` includes shipping paid to the brand (adviser to confirm; say so in code comment).
- D6 PNG without alpha and WebP become JPEG under the same key (Content-Type set correctly).
- D7 Full-replace shipping-profile DTO: omitted `freeShippingThreshold` clears it; documented, no code.
- D8 Partially returned item: withdrawable for its remaining units; only "all units on returns" = `ALREADY_RETURNED`.

## Review Focus

1. **Withdrawal refund fails at Mollie** after the declaration is stored: the declaration must stay (it is the legal record), the customer still gets the receipt, and the failure is logged at ERROR with the declaration id so the admin can finish it. Test in Task 5.
2. **Withdrawal of an item whose brand shipped but order not yet DELIVERED** (`SHIPPED`/`PARTIALLY_SHIPPED`): declaration recorded, no return yet (the return path needs DELIVERED), brand+admin told. Test in Task 5.
3. **Mixed-brand order with one brand shipped, one not:** unshipped brand's items cancelled+refunded, shipped brand's items go to return, one declaration. Test in Task 5.
4. **Admin shipping-profile PATCH from an old admin frontend** omits `freeShippingThreshold` → it is cleared (full-replace DTO). Documented in the DTO javadoc; no code. Called out in the report.
5. **Image job on a CMYK JPEG / unreadable file:** served original untouched, WARN with key. Test in Task 13 ("failure leaves the original").

---

### Task 1: ISS-0029 finish — missing tests

**Files:**
- Test: `backend/src/test/java/com/enunas/backend/user/integration/AuthenticationPasswordFlowIntegrationTest.java`

The implementation is in the working tree already (`AuthenticationService.forgotPassword/resetPassword`, `ResetPasswordDto.email`, `V50`). Do not change it unless a test proves a bug.

- [ ] **Step 1: Add two tests** (same helpers as the file: `seedCustomer()`, `requestResetCode()`):
  - `forgotPassword_forAnUnknownEmail_answers200_andSendsNothing`: POST `/auth/forgot-password` `{email:"nobody@example.de"}` → 200; no reset email captured (use the file's existing email capture/mock).
  - `forgotPassword_again_replacesTheCode_oldCodeNoLongerWorks`: request code A, request code B (assert `A != B` or retry until different), reset with A → 400/rejected; reset with B → 200; `passwordResetAttempts` of the user is 0 after the second request (assert via repository before resetting).
- [ ] **Step 2: Run** `./mvnw test -Dtest='AuthenticationPasswordFlowIntegrationTest,AuthenticationEmailResilienceTest,AuthenticationServiceGoogleTest'` → all PASS.

### Task 2: ISS-0017/0016 — actuator health

**Files:**
- Modify: `backend/pom.xml` (add `spring-boot-starter-actuator`, no version)
- Modify: `backend/src/main/resources/application.yaml` (`management.endpoints.web.exposure.include: health`, `management.endpoint.health.show-details: never`)
- Test: `backend/src/test/java/com/enunas/backend/config/RateLimitIntegrationTest.java` (or a new `HealthEndpointIntegrationTest` if simpler)

`SecurityConfiguration` already permits `/actuator/health` and `RateLimitFilter.shouldNotFilter` already skips it — nothing to change there.

- [ ] **Step 1: Failing test** `health_isPublic_up_andHasNoDetails`: anonymous GET `/actuator/health` → 200, body contains `"status":"UP"`, body does not contain `components`. GET `/actuator/env` → not 200.
- [ ] **Step 2:** add dependency + config. Run the test → PASS. Run the full suite once at the end of this task (`./mvnw test`) because of the 4.1.3 bump; report the counts.

### Task 3: Withdrawal prerequisites in existing order code

**Files:**
- Modify: `order/Order.java` — add `public LocalDateTime withdrawalDeadline()` = `deliveredAt == null ? null : deliveredAt.plusDays(14)`; use it in `OrderService.doRequestReturn` instead of the inline `plusDays(14)` (one calculation, two callers).
- Modify: `order/ReturnReason.java` — add `WITHDRAWAL` (not faulty).
- Modify: `order/OrderItemCancellationService.java` — extract the body of `cancelItems` into `public void cancelItemsAsSystem(Long orderId, CancelOrderItemsDto dto, String actor)` (no `@PreAuthorize`); `cancelItems(..., User admin)` delegates with `admin.getEmail()`. `claim(...)` takes `String actor` instead of `User admin`.
- Modify: `order/OrderService.java` — add `@Transactional(propagation = MANDATORY) public List<String> requestWithdrawalReturns(Order order, List<Long> orderItemIds)`: for each id calls `doRequestReturn(order, new ReturnRequestDto(id, null, ReturnReason.WITHDRAWAL, null), false)` (merge logic puts same-brand items in one REQUESTED return), returns the distinct return numbers touched. Requires the order to be DELIVERED or RETURN_* (doRequestReturn's existing guard).
- Test: existing return/cancellation test classes + one new test each.

**Interfaces — Produces:** `Order.withdrawalDeadline()`, `ReturnReason.WITHDRAWAL`, `OrderItemCancellationService.cancelItemsAsSystem(Long, CancelOrderItemsDto, String)`, `OrderService.requestWithdrawalReturns(Order, List<Long>) -> List<String>`.

- [ ] **Step 1: Failing tests:** `cancelItemsAsSystem_cancelsAndRefunds_withoutAnAdmin` (no security context; item cancelled, refund recorded, `cancelledBy` = the actor string); `requestWithdrawalReturns_twoItemsSameBrand_oneRequestedReturnWithReasonWithdrawal`.
- [ ] **Step 2:** implement. Run the new tests + existing `*Return*`/`*Cancel*` test classes → PASS.

### Task 4: Withdrawal schema + lookup endpoint

**Files:**
- Create: `db/migration/V51__withdrawal_declaration.sql` — `withdrawal_declaration(id bigserial pk, order_id bigint not null references orders(id), email text not null, received_at timestamptz not null, ip_hash text not null, note text)`, `withdrawal_declaration_item(declaration_id bigint not null references withdrawal_declaration(id), order_item_id bigint not null references order_items(id) UNIQUE, primary key(declaration_id, order_item_id))`. Check real table names of orders/order items in earlier migrations. The UNIQUE on `order_item_id` is the DB guard behind `ALREADY_WITHDRAWN`.
- Create package `withdrawal/`: `WithdrawalDeclaration` (entity, `@ElementCollection` of `orderItemIds` on the item table), `WithdrawalDeclarationRepository` (`boolean existsItem(orderItemId)` / `Set<Long> findWithdrawnItemIds(orderId)`), `WithdrawalService`, `WithdrawalController` (`/public/withdrawals`), DTOs `WithdrawalLookupRequestDto(@NotBlank orderNumber, @NotBlank @Email email)`, `WithdrawalLookupDto`, `WithdrawalItemDto`.
- Modify: `config/RateLimitRule.java` — `WITHDRAWAL(POST, false, "/public/withdrawals/lookup")` and `WITHDRAWAL_SUBMIT(POST, false, "/public/withdrawals")` before `GLOBAL`; `application.yaml`: `withdrawal: { limit: 10, window: 15m }`, `withdrawal-submit: { limit: 5, window: 1h }` (also in the test config if the test profile overrides rules).

**Rules (`WithdrawalService.lookup(dto)`):**
- Order by `orderNumber`; missing, or `EmailNormalizer.normalize(dto.email) != order.buyer.email` → `OrderNotFoundException` (404) with the **same** message for both.
- No payment with `paidAt != null` → 409 `"Diese Bestellung ist noch nicht bezahlt."` (use the exception type the GlobalExceptionHandler maps to 409).
- Per item: `status` = `NOT_SHIPPED` if `!orderShipmentRepository.brandShipped(orderId, brandId)`, else `DELIVERED` if `order.getDeliveredAt() != null`, else `SHIPPED`. `deadline` = `order.withdrawalDeadline()` as Berlin `LocalDate` (null before delivery). `reasonNotWithdrawable` first match of: item cancelled → `CANCELLED`; in `findWithdrawnItemIds` → `ALREADY_WITHDRAWN`; all units on returns (`returnOrderRepository.returnedUnits`) → `ALREADY_RETURNED`; deadline passed → `DEADLINE_PASSED`; else null. `withdrawable = reason == null`.
- Item fields: `itemId, productName, brandName, size, color, quantity` from the order item/variant (reuse what `OrderResponseDto` mapping reads).

- [ ] **Step 1: Failing integration tests** `WithdrawalLookupIntegrationTest`: unknown order and wrong email → identical 404 status+body; unpaid → 409 with the German text; paid unshipped → item `NOT_SHIPPED`, withdrawable, deadline null; delivered 15 days ago → `DEADLINE_PASSED`; 11th lookup from one IP within 15 min → 429.
- [ ] **Step 2:** implement; run → PASS.

### Task 5: Withdrawal submit, emails, admin list

**Files:** `withdrawal/WithdrawalService.java` (add `submit`), `WithdrawalRequestDto(orderNumber, email, @NotEmpty List<Long> itemIds, @Size(max=1000) @NoHtml note)`, `WithdrawalReceiptDto(declarationId, receivedAt (Instant), orderNumber, cancelledItemIds, returnNumbers)`, `WithdrawalReceivedEvent` + `WithdrawalEmailListener`, admin `GET /admin/withdrawals?page&size=50` (newest first; put it in `WithdrawalController` under `/admin/withdrawals`, admin role comes from the existing `/admin/**` rule).

**Interfaces — Consumes:** Task 3 methods, Task 4 lookup.

**`submit(dto, String clientIp)` flow — not one transaction** (the refund is an external call between its own transactions in `OrderItemCancellationService`; the declaration must never be lost because a refund failed):
1. Tx 1 (`TransactionTemplate`, order locked with `OrderLock.lockFresh`): run the lookup rules; unknown id → 400; any requested item not withdrawable → 409 with body listing `{itemId, reasonNotWithdrawable}`; save the declaration (`received_at = now`, `ip_hash = sha256Hex(clientIp + jwt secret)` — reuse `${jwt.secret-key}`); for items with status `DELIVERED` call `orderService.requestWithdrawalReturns`; publish `WithdrawalReceivedEvent` (customer email, order number, item descriptions, receivedAt, per brand: brand email, item descriptions, `anyNotShipped`).
2. After commit: group `NOT_SHIPPED` items by brand; per brand `cancellationService.cancelItemsAsSystem(orderId, dto(reason CUSTOMER_REQUEST, note "Widerruf #<declarationId>"), "withdrawal")`. On exception: log `ERROR WITHDRAWAL_CANCEL_FAILED declaration=<id> order=<n> items=<ids>` and continue; those ids are not in `cancelledItemIds`.
3. `SHIPPED` (not yet delivered) items: only recorded on the declaration; no return (the return path needs DELIVERED). Admin email lists them as "Retoure nach Zustellung anlegen".
4. 201 with the receipt.

**Emails (listener, AFTER_COMMIT of Tx 1):** customer subject `"Eingangsbestätigung deines Widerrufs"`, body: order number, item list, `received_at` formatted `dd.MM.yyyy HH:mm 'Uhr'` Europe/Berlin. Brand per brand: subject `"Nicht versenden: Widerruf zu Bestellung <n>"` if `anyNotShipped`, else `"Widerruf zu Bestellung <n>"`. Admin: `"Widerruf eingegangen: Bestellung <n>"`. Wording is marked for the lawyer (comment).

- [ ] **Step 1: Failing tests** `WithdrawalSubmitIntegrationTest`: not-shipped item → cancelled + refunded, in `cancelledItemIds`; delivered item → return `REQUESTED` reason `WITHDRAWAL`, number in `returnNumbers`; second withdrawal of same item → 409 `ALREADY_WITHDRAWN`; deadline passed → 409; id not on order → 400; receipt email body contains the Berlin-formatted `received_at`; brand email subject starts `Nicht versenden:` for an unshipped item; refund provider throws → 201, declaration row exists, item not cancelled; shipped-not-delivered item → declaration only, no return; 6th submit in 1h from one IP → 429; admin list returns newest first.
- [ ] **Step 2:** implement; run → PASS.

### Task 6: Product safety fields + resolved DTO block

**Files:**
- Create: `V52__product_safety.sql` — six nullable text columns on `brand_partner` and `product` (`manufacturer_name, manufacturer_address, manufacturer_email, eu_responsible_name, eu_responsible_address, eu_responsible_email`); `product.safety_information text`, `product.producer_guarantee_years smallint check (between 1 and 30)`; `brand_partner.safety_reminder_sent_at timestamptz`. Check real table names.
- Modify: `BrandPartner`, `Product` (fields); `UpdateBrandPartnerDto` + admin brand update DTO (six brand fields); `CreateProductDto`, `UpdateProductDto`, admin product PATCH DTO (eight product fields). Validation: emails `@Email`, text `@Size(max=500)`, `safetyInformation @Size(max=4000)`, `producerGuaranteeYears @Min(1) @Max(30)`; `@NoHtml` like neighbouring fields.
- Create: `product/ProductSafety.java` — `record ProductSafetyDto(..7 fields.., boolean complete, List<String> missingFields)` with `static ProductSafetyDto resolve(Product p)` (product value if non-blank else brand value; `complete` = manufacturer name+address+email present, plus all three EU fields when `!EuCountries.isEu(brand.country)`). `missingFields` uses the JSON field names. Put `EuCountries` (27 ISO codes, `static boolean isEu(String)`) in `common/`.
- Modify: `ProductResponseDto` — `productSafety` (set only on the single-product path, like `sizeChart`), `producerGuaranteeYears` (always).

**Interfaces — Produces:** `ProductSafetyDto.resolve(Product)`, `ProductSafetyDto.complete()`, `.missingFields()`.

- [ ] **Step 1: Failing tests:** unit `ProductSafetyDtoTest` (override wins; brand fallback; DE brand complete without EU person; CN brand incomplete without EU person; missing email listed). Integration: GET single product has `productSafety`, list path does not; brand PATCH `/brandpartner/me` with an invalid email → 400; product create with `producerGuaranteeYears: 31` → 400.
- [ ] **Step 2:** implement; run → PASS.

### Task 7: Safety approval gate, incomplete list, reminder, warranty placeholder

**Files:** `admin/AdminService.java` (`approveProduct`), `AdminController`, new `product/ProductSafetyReminderEvent` + listener (or reuse a plain-text listener), `OrderConfirmationEmailListener`/`email/templates/order-confirmation.html`.

- `approveProduct`: if `!ProductSafetyDto.resolve(p).complete()` → 409, message `"Produktsicherheitsangaben unvollständig"`, body includes `missingFields` (use/extend the error body the handler builds; if it can't carry a list, append `": " + String.join(", ", missing)` to the message).
- `GET /admin/products/safety-incomplete` → list of `{productId, productName, brandId, brandName, missingFields, safetyReminderSentAt}` for APPROVED/ACTIVE products (check the product status enum for "approved") with `complete == false`.
- `POST /admin/brands/{brandId}/safety-reminder` → one email to the brand listing its incomplete products, deadline `today(Berlin)+14` as `dd.MM.yyyy`; set `safety_reminder_sent_at = now`; 404 unknown brand; 409 if the brand has no incomplete products.
- Order confirmation email: add the block `<!-- TODO(ISS-0026): harmonised warranty notice, Implementing Regulation (EU) 2025/1960, official German template — supplied by owner. Do not invent. -->` with a visible-in-template placeholder comment only (no customer-visible invented text).

- [ ] **Step 1: Failing tests:** approve incomplete → 409 with missing names; approve complete → 200; list shows an approved incomplete product and not a complete one; reminder sends one mail containing the deadline date and sets `safetyReminderSentAt`.
- [ ] **Step 2:** implement; run → PASS.

### Task 8: ISS-0021 per-brand free-shipping threshold

**Files:** `V53__free_shipping_threshold.sql` (`brand_shipping_profile.free_shipping_threshold numeric(10,2)`), `BrandShippingProfile`, `SetShippingProfileDto` (`@DecimalMin("0.01") BigDecimal freeShippingThreshold`, javadoc: full-replace, omitting clears), `AdminService.setBrandShippingProfile`, `ShippingCalculationMethod.BRAND_FREE_SHIPPING_THRESHOLD`, `FlatRateShippingCostService` (`RULE_VERSION = "flat-v2"`), public brand DTO used by `GET /brands/**`.

- `calculate`: subtotal = Σ `item.getCustomerGrossAfterDiscount()` over `brandItems` (line totals after discounts; already set before shipping in `OrderService` pricing). Threshold set and subtotal ≥ threshold → 0 with the new method. Else existing logic unchanged.
- Public brand payload: `shipping: { cost, freeShippingThreshold }` — `cost` = profile `shippingCost` if set else the service's `defaultRate`; expose that via a small public method on `FlatRateShippingCostService` (`BigDecimal flatRateFor(BrandShippingProfile p)`) rather than duplicating the property.
- Returns: no code change; add the test that proves it.

- [ ] **Step 1: Failing tests** (unit on the service + one integration): below → flat rate; equal → 0 + new method; above → 0; discount pushes below → flat rate; no profile → global default, method `GLOBAL_DEFAULT`; return of one item that drops the brand below the threshold → refund amount equals the item's `customerGrossAfterDiscount` (no shipping deducted); `GET /brands/{slug}` has `shipping.cost` and `shipping.freeShippingThreshold`.
- [ ] **Step 2:** implement; run → PASS.

### Task 9: ISS-0023 seller identity fields

**Files:** `V54__seller_identity.sql` (`brand_partner`: `seller_type text check in ('INDIVIDUAL','ENTITY')`, `date_of_birth date`, `tax_identification_number text`, `business_registration_number text`, `vat_id_verified_at timestamptz`, `vat_id_verification_result text`), `brandpartner/SellerType.java`, `BrandPartner`, onboarding DTO + `UpdateBrandPartnerDto`, admin brand response DTO (all fields incl. verification), `application.yaml` `app.tax.seller-identity-required: false`.

- When the property is `true`: onboarding and `PATCH /brandpartner/me` reject (400, list of missing fields) unless the resulting brand has `sellerType`, `legalName`, address (street, postal code, city, country), `taxIdentificationNumber` or `taxNumber`, and `dateOfBirth` (INDIVIDUAL) or `businessRegistrationNumber` (ENTITY). One private check method in `BrandPartnerService`, applied to the merged state.

- [ ] **Step 1: Failing tests:** flag off → PATCH without identity fields 200; flag on (`@TestPropertySource`) → 400 naming the missing fields; flag on + complete INDIVIDUAL → 200; admin brand DTO shows `vatIdVerifiedAt`.
- [ ] **Step 2:** implement; run → PASS.

### Task 10: ISS-0024 eVatR VAT-ID verification

**Files:** `tax/VatIdVerificationService.java`, `AdminController` (`POST /admin/brands/{brandId}/verify-vat-id`), hooks in `AdminService.approveBrand` and wherever `vatId` changes (`BrandPartnerService` update / admin update), `application.yaml` `app.tax.own-vat-id: ${ENUNAS_VAT_ID:}` and the eVatR base URL.

- Implementer first looks up the **current official BZSt eVatR REST interface** (changed 2025) and writes the version/doc URL in the class javadoc. Qualified request: own VAT id, brand `vatId`, company name (`legalName`), city, postal code, street.
- `verify(BrandPartner)`: blank own VAT id or blank brand `vatId` → skip with INFO log. Success → store `vatIdVerifiedAt = now` and the raw response body. Network/5xx/timeout → store nothing, log WARN, throw an exception mapped to **502** (check GlobalExceptionHandler for an existing 502 mapping — the AI gateway already answers 502; reuse it).
- On approval and vatId change: call it, catch the failure (log only) — never block approval.
- HTTP via Spring `RestClient` (already on the classpath); tests use `MockRestServiceServer` or `@MockitoBean` on the service — no real network.

- [ ] **Step 1: Failing tests:** admin verify → stores timestamp + raw answer; upstream 503 → admin call 502, nothing stored; approve brand with upstream down → approval still 200.
- [ ] **Step 2:** implement; run → PASS.

### Task 11: ISS-0024 PStTG report export

**Files:** `tax/PsttgReportService.java`, `tax/PsttgReportController.java` (`GET /admin/tax/pstg-report?year=&format=csv|json`), `tax/PsttgReportRowDto.java`, `LedgerRepository` (one new query).

- Per quarter q of `year`: Berlin-local quarter start/end → UTC bounds (same conversion as `Vat22fExportService`/settlement). Reuse `aggregateAccountingByBrandForPeriod(startUtc, endUtc)`: `consideration = totalAmount` (payments + shipping minus refunds in that quarter), `feesWithheld = commissionNet + commissionVat`. New query `countPaidOrdersByBrandForPeriod(startUtc,endUtc)` → `COUNT(DISTINCT le.orderId)` of `ORDER_PAYMENT` rows per brand = `numberOfSales`. Code comment + report: **assumption: one paid order per brand = one relevant activity; tax adviser to confirm.**
- Row: identity fields (`brandId, legalName, sellerType, addressStreet, addressPostalCode, addressCity, addressCountry, country, taxIdentificationNumber, taxNumber, vatId, businessRegistrationNumber, dateOfBirth`), `iban`, `bankAccountHolder` (payout profile, as 22f export reads it), `q1..q4` each `{consideration, numberOfSales, feesWithheld}`, `totalConsideration, totalSales, totalFees`, `exempt = totalSales < 30 && totalConsideration < 2000.00`, `missingFields[]` (identity fields that are null). Only brands with ≥1 `ORDER_PAYMENT` in the year.
- CSV: flatten quarters into columns; reuse the escaping from `Vat22fExportController` (make its `esc` package-visible/static shared if it is in another package, else copy-free: move to a tiny `common/Csv` util used by both).

- [ ] **Step 1: Failing tests:** two paid orders in Q1 and one refund in Q2 for brand A → Q1 consideration/sales/fees right, Q2 consideration negative refund; brand without sales in the year absent; `exempt` true for small brand; CSV has header + one row per brand; missing `taxIdentificationNumber` listed in `missingFields`.
- [ ] **Step 2:** implement; run → PASS.

### Task 12: ISS-0031/0032 upsell

**Files:** `upsell/UpsellOfferRepository.java`, `UpsellOfferService.java`, `UpsellOfferResponseDto.java`.

- `@Query("SELECT DISTINCT o.productId FROM UpsellOffer o WHERE o.customerId = :buyerId AND o.productId IS NOT NULL") List<Long> findOfferedProductIds(Long buyerId)`; `pickListing` excludes bought ∪ offered.
- `offeredAt` (Instant) = `offer.getCreatedAt()` converted like `expiresAt`. Ensure `createdAt` is set from the same truncated `now` that computes `expiresAt` (if it comes from `@PrePersist`/`@CreationTimestamp`, set it explicitly in the builder instead).

- [ ] **Step 1: Failing tests:** expired offer for product X + new paid order → offer not X; only X offerable → no offer; response `expiresAt − offeredAt == window-minutes`.
- [ ] **Step 2:** implement; run → PASS.

### Task 13: ISS-0033 image processing after upload

**Files:** `backend/pom.xml` (`com.twelvemonkeys.imageio:imageio-webp`, current 3.x), `media/processing/ImageUploadedEvent.java` (record `key, MediaPurpose purpose`), `media/processing/ImageProcessingService.java` (`@Async @TransactionalEventListener(AFTER_COMMIT, fallbackExecution = true)` listener + `public boolean process(String key, MediaPurpose purpose)`), `MediaStorageService.verifyUploaded` (publish the event for `PRODUCT_IMAGE, BRAND_HERO, ARTICLE_COVER, ARTICLE_IMAGE, BRAND_LOGO`). Check `@EnableAsync` exists; reuse the configured executor.

`process`:
1. `bucket = properties.bucketFor(purpose.scope())` (never `bucketForKey` — `originals/` has no known prefix). CopyObject `key` → `originals/<key>` in the same bucket, no tagging.
2. GetObject, `ImageIO.read`; null → WARN, return false. Scale so long edge ≤ 2560 (never upscale) with `Graphics2D` + bilinear/bicubic. Alpha present (`getColorModel().hasAlpha()`) → PNG, else JPEG quality 0.85 via `ImageWriteParam`. Writing a fresh `BufferedImage` drops all metadata.
3. PutObject to `key`, content-type `image/png` or `image/jpeg`.
4. Any exception → WARN `IMAGE_PROCESSING_FAILED key=...`, served object untouched (the put is the last step), return false.

Bucket notes for the report (owner): bucket policy must not grant public read on `originals/*`; the abandoned-upload lifecycle rule targets the pending tag, which `originals/` copies never carry. Update `docs/aws-media-setup.md`.

- [ ] **Step 1: Failing tests** (S3Mock/LocalStack as existing media integration tests use): 4000×3000 JPEG with EXIF → served ≤ 2560 long edge, no EXIF (`ImageIO` metadata / no `Exif` bytes), `originals/<key>` equals the upload; PNG with alpha → still PNG with alpha; 800×600 → 800×600; garbage bytes → served object unchanged, returns false.
- [ ] **Step 2:** implement; run → PASS.

### Task 14: Image backfill endpoint

**Files:** `ImageProcessingService` (`ReprocessResult reprocessAll()`), `AdminController` or `MediaController` admin route `POST /admin/media/reprocess`.

- Collect served image keys from the DB (product image storage keys, brand logo/hero keys, article cover/image keys — use the existing repositories), skip keys whose `originals/<key>` exists (HeadObject), process the rest in batches of 50, return `{processed, skipped, failed}`. Synchronous is fine (one-off). ponytail: no job table.

- [ ] **Step 1: Failing test:** two product images, one already with an `originals/` copy → `{processed:1, skipped:1, failed:0}`; non-admin → 403.
- [ ] **Step 2:** implement; run → PASS.

### Task 15: ISS-0034 RefundVerifier + ISS-0011 docs + final verification

**Files:** move `ReturnRefundService.verifyAtProvider` into `payment/RefundVerifier.java` (static method or `@Component`, whichever keeps call sites shortest; both callers: `ReturnRefundService`, `OrderItemCancellationService`). Docs: `system-documentation/` — articles, business dashboard, size charts, upsell, per-brand returns, and every endpoint/field from this plan.

- [ ] **Step 1:** move; run `*Refund*`, `*Cancel*`, `*Return*` tests → PASS (pure refactor, no new test).
- [ ] **Step 2:** docs.
- [ ] **Step 3:** full suite `./mvnw test` with Docker → all PASS; report counts.
