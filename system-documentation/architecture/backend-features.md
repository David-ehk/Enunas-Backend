# Enunas — Backend Feature Reference

Factual notes on features added after the original architecture docs. Each section names the package, endpoints, migration and the non-obvious rules. Frontend contracts live in `docs/frontend-handoff-*.md`.

---

## Articles (blog / brand stories) — `article/`, V46

- Admin authoring: `/admin/articles` (list, get, create, `PUT /{id}` full replace, `publish`, `unpublish`, `media/upload-url`, `media/confirm`, `DELETE`). Public: `GET /articles` (filter `brandSlug`), `GET /articles/sitemap`, `GET /articles/{slug}`.
- `PUT` is a full replace: omitting `coverStorageKey` deletes the cover image.
- Images go to the `S3_BUCKET_ARTICLES` bucket (`articles/*` keys, global-namespace bucket `enunas-article-images`). Deletes run after commit (`MediaStorageService.deleteAfterCommit`).
- Timestamps are UTC `LocalDateTime` without `Z`.

## Business dashboard — `business/`, V47

- All under `/admin/business` (ADMIN only): `entries` (create, list, `PATCH`, `void`, `history`), `entries.csv`, `export` (monthly), `excluded-orders`, `recurring-costs` (+ `confirm`), `suppliers`, `overview`, `totals`.
- Manual cost entries are voided, never deleted; every change has history. Orders can be excluded from the figures. `overview` and `totals` report costs and ROAS.
- Chargeback / external-reversal detection feeds `payment/alert/`.

## Size charts and AI assistance — `sizechart/`, `ai/`, V48

- Brand: `/brandpartner/size-charts` (CRUD). Admin: `GET /admin/size-charts`. `SizeChartService.resolveFor` picks the chart a product shows (`ProductResponseDto.sizeChart`).
- AI drafts (nothing is saved): `POST /brandpartner/size-charts/extract` (multipart PDF/image or JSON), `POST /brandpartner/product-suggestions` (name/description type-ahead).
- `ai/OpenAiGateway` is the only OpenAI caller (openai-java SDK, no retries, per-brand daily cap in `ai_usage`). Blank `OPENAI_API_KEY` = app starts, AI endpoints answer 502. Not yet verified against the real OpenAI API.

## Upsell offer — `upsell/`

- `POST` (roll, idempotent) and `GET` `/orders/{orderNumber}/upsell-offer`, CUSTOMER and order owner only. On/off (default off) and frequency: `GET`/`PUT /admin/upsell/settings`, ADMIN.
- One roll per paid order (`chancePercent`, default 20), 10-minute window, 10 % discount. Result stored as `OFFERED | EXPIRED | REDEEMED | NOT_ELIGIBLE`.
- Never-twice rule: the product is never one the customer bought (any paid order, including returned/refunded) **and never one already offered to them before** (`UpsellOfferRepository.findOfferedProductIds(buyerId)`); the product is never on sale and in stock.
- `offeredAt` (UTC instant, = offer creation time) is returned beside `expiresAt` and `serverNow` on eligible offers.

## Returns split per brand — `order/`

- A return request covers one brand: a whole-order request on a multi-brand order creates one `ReturnOrder` per brand. Asking again while a brand's return is `REQUESTED` adds units to it; a brand whose return is already past `REQUESTED` is skipped.
- The brand confirms goods received (`POST /brand/returns/{n}/receive`); the admin sees the exact refund (`RefundQuote`) before releasing. Brand shipping is refunded only with the last remaining unit of that brand. Details: `docs/frontend-handoff-returns-refunds.md`.
- Refund verification at the provider (`payment/RefundVerifier.verify`) is shared by return and item-cancellation reconcile.

---

## Password reset code bound to the account — V50

- The 6-digit code is stored BCrypt-hashed on `users` with an attempt counter `password_reset_attempts`. After 5 wrong tries the code is burned; requesting a new code replaces it and resets the counter. `forgot-password` answers 200 for unknown emails and sends nothing.
- V50 cleared existing plain-text codes (users request a new one).

## Actuator health

- `spring-boot-starter-actuator`; only `/actuator/health` is exposed, public, `show-details: never`. The mail health indicator is disabled (SMTP being down must not fail liveness).

## Right of withdrawal (§356a BGB) — `withdrawal/`, V51

- Public: `POST /public/withdrawals/lookup` (order number + email → items with status, deadline, `withdrawable`, reason) and `POST /public/withdrawals` (`orderNumber, email, itemIds[], note?` → 201 receipt). Admin: `GET /admin/withdrawals` (paged, newest first).
- Not-withdrawable reasons include `ALREADY_WITHDRAWN`, `ALREADY_RETURNED` (all units on returns; a partly returned item stays withdrawable for the rest), `DEADLINE_PASSED`; submit answers 409 with `code` and per-item reasons.
- One transaction stores the declaration, creates `WITHDRAWAL` returns for DELIVERED items and publishes the event (customer receipt, brand and admin mails). **Nothing is refunded at submit.**
- Not shipped (per the system): declaration only. A brand may have shipped without entering it yet, so an automatic refund could lose both item and money. The brand mail says "do not ship; if already shipped, enter the tracking number now". The admin mail says to check with the brand, then click refund: `POST /admin/withdrawals/{id}/refund` cancels every withdrawn item that is still not shipped and not cancelled, one `cancelItems` call per brand (Mollie refund and ledger reversal). It answers 409 when nothing is open. `GET /admin/withdrawals` shows per-item state and `refundOpen`.
- Shipped but not yet delivered: declaration only; the brand/admin mail asks to create the return after delivery.
- Mail wording is a placeholder (`TODO(lawyer)`).
- `withdrawal_declaration` stores `ip_hash = SHA-256(ip + security.jwt.secret-key)`; a UNIQUE index on item ids is the double-submit guard.
- Rate limits (per IP): lookup 10 per 15 min, submit 5 per hour.
- V51 also widens `returns_reason_check` for `WITHDRAWAL`.

## Product safety / GPSR — V52

- `EconomicOperators` (embedded, six text columns: manufacturer name/address/email, EU responsible name/address/email) exists on `BrandPartner` (default) and `Product` (override). Blank override = inherit the brand's. `ProductResponseDto.productSafety` (single-product path) shows the resolved values plus `safetyInformation` and `complete`; `producerGuaranteeYears` (1..30) is always returned. `missingFields` is not public.
- A brand in the EU (by `addressCountry`, fallback `country`) needs a manufacturer; a non-EU brand also needs an EU responsible person.
- Approval gate: approving a product with missing safety data answers 409 (`Produktsicherheitsangaben unvollständig: …`). "Approved" = `ProductStatus.ACTIVE`.
- Admin: `GET /admin/products/safety-incomplete`; `POST /admin/brands/{id}/safety-reminder` (204; mail with a deadline of today + 14 days Berlin; sets `safety_reminder_sent_at`; 409 if nothing is incomplete).
- Warranty notice text is a placeholder pending the owner (ISS-0026; `TODO` in `order-confirmation.html`).

## Free-shipping threshold — V53

- `brand_shipping_profiles.free_shipping_threshold` (nullable, ≥ 0.01). A brand's shipping is 0 when the brand's items' `customer_gross_after_discount` sum reaches it; method `BRAND_FREE_SHIPPING_THRESHOLD`, rule version `flat-v2`. A later return does not recompute shipping.
- Public: `GET /brands/{id}/public-profile` and `/brands/slug/{slug}/public-profile` carry `shipping: {cost, freeShippingThreshold}`.
- The admin shipping-profile PATCH DTO is full-replace: omitting `freeShippingThreshold` clears it.

## Seller identity and eVatR — V54

- Brand identity for PStTG (`SellerType` INDIVIDUAL/ENTITY, legal name, address, tax identification number, IBAN, date of birth or business registration number, optional tax number and VAT id) on `BrandPartner`, registered and updated via `PATCH /brandpartner/me`; admin master-data PATCH does not accept them.
- `app.tax.seller-identity-required` (default false): when true, onboarding and PATCH require the identity fields.
- eVatR: `POST /admin/brands/{id}/verify-vat-id` and a hook on brand approval call the BZSt eVatR API (`app.tax.evatr-base-url`). Needs Enunas's own VAT id from env `ENUNAS_VAT_ID`; blank disables verification. Upstream failure = 502 (`AiException`). Endpoint verified from the OpenAPI doc only (`TODO(verify-evatr)`), no live call yet.

## PStTG report — `tax/`

- `GET /admin/tax/pstg-report?year=YYYY&format=json|csv` (ADMIN). One row per brand with quarterly consideration, number of sales, fees withheld, plus `missingFields` (identity data still missing).
- Assumptions, to be confirmed by the tax adviser: one paid order per brand = one sale (distinct paid orders from `ORDER_PAYMENT` ledger entries); consideration includes shipping paid to the brand; fees = commission net + commission VAT. Brands with only refunds in the year are excluded; no year validation.

## Image processing — `media/processing/`

- After `verifyUploaded`, an async job (`@EnableAsync`) re-encodes product, brand and article images: max 2560 px, EXIF stripped, never upscaled. PNG with alpha stays PNG; PNG without alpha and WebP (TwelveMonkeys `imageio-webp`) become JPEG under the same key with the right Content-Type.
- The untouched upload is first copied to `originals/<key>`. An unreadable file (e.g. CMYK JPEG) is left as is, logged `IMAGE_PROCESSING_FAILED` with the key, and has no originals copy so the backfill retries it.
- Backfill: `POST /admin/media/reprocess` (ADMIN) lists the image buckets (50 per page) and processes everything not yet under `originals/`; call once after deploy.
- IAM: Get/Put on the image prefixes and `originals/*`, plus `s3:ListBucket` on the three buckets (backfill). `originals/*` must not be public. See `docs/aws-media-setup.md` §10.
