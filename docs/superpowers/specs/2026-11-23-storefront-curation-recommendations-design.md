# Storefront curation + personalized "Empfehlungen" — design

Date: 2026-11-23 · Classification: **production** · Status: approved design (pending builder check)

## Intent

The admin "Schaufenster" panel curates ordered product lists — `trendy`, `drops`, and one
`recommendations` list per segment (`streetwear | cultural | athleisure | experimental | star`).
Today those lists live only in the admin's browser localStorage (frontend `lib/curation.ts`), so no
real visitor ever sees them. The "Das könnte dir auch gefallen" rail (homepage, catalogue, PDP)
also isn't personal: it takes the first non-empty segment list in a fixed order.

Goal:
1. Persist the curation server-side so every visitor gets it.
2. Serve each logged-in customer the segment pool(s) matching what they actually buy — driven by
   their most-purchased segment and their most recent purchase — with today's fixed-order
   behaviour as the fallback for anonymous / no-history visitors.

The frontend (separate repo) will switch `lib/curation.ts` and `CuratedRecommendations.tsx` to the
new endpoints once they exist. Replacing its one-GET-per-ID pattern with one call is part of the why.

## Goals / non-goals / anti-goals

Goals
- Admin can read and atomically replace all 7 lists; order is preserved.
- Public read of the curation.
- `GET /storefront/recommendations` returning full `ProductResponseDto`s in display order,
  personalized when a CUSTOMER bearer token is present.

Non-goals (deliberately cut — user decisions)
- **STAR tier for customers.** Not important yet. No customer is flagged STAR; the `star` pool is
  stored, curated, and used only in the anonymous priority order and in backfill. (If revived
  later: the agreed rule is a flat configurable threshold, default €1000 lifetime qualifying spend —
  no percentile.)
- **Per-customer affinity cache** (Caffeine + eviction on paid/cancelled/returned). One customer's
  order history is one small query; the cache would add eviction hooks across three services.
- **Part 4 admin affinity endpoint** (`/admin/customers/{id}/affinity`).

Anti-goals (would be a failure even if it "works")
- Showing a product the storefront wouldn't otherwise show (suspended, unlisted, deactivated).
- A second, drifting copy of the storefront visibility rule.
- A deleted product wedging the admin panel (stale ID → every save 400s).
- Changing any existing endpoint or DTO (additive only).
- An empty rail while visible products exist.

## Approaches considered (storage)

| | A. Row per picked product (**chosen**) | B. JSONB array per section |
|---|---|---|
| Shape | `storefront_curation_items(section, position, product_id FK → products ON DELETE CASCADE)` | `storefront_curation(section PK, product_ids JSONB)` |
| Deleted product | drops out of every list automatically | stale ID remains → admin GET returns it → next PUT 400s; needs cleanup in `purgeProduct` |
| Unknown-ID validation | one `findAllById` check (FK is the backstop) | same check, no backstop |
| Cost | a few more lines | slightly less code |

User picked **A**. Ranking computation has one sensible shape (below): one query + pure functions
in Java, not SQL.

## Data model facts this design relies on (verified in code)

- `OrderItem.variant → ProductVariant.product → Product.catalogueCategory` is a direct path.
  **Do not** go through `listingIdSnapshot` (null on pre-V28 rows).
- `Product.catalogueCategory` is `@ElementCollection` (`product_catalogue_categories`), enum
  `ProductCatalogueCategory { STREETWEAR, CULTURAL, EXPERIMENTAL, ATHLEISURE, STAR }`; CLOTHING only,
  1–3 values; non-clothing products have none.
- Paid-ness: `Payment.paidAt` (Payment is `@OneToOne` → `Order`); `OrderStatus.PAID_ORDER_STATUSES`
  (everything except PENDING/CANCELLED).
- Item cancellation: `OrderItem.cancellationState()` → ACTIVE / PENDING / CANCELLED.
- Returns: `ReturnOrder.status` REQUESTED → APPROVED → RECEIVED → REFUNDED; `ReturnItem(orderItem,
  quantityReturned)` — **partial** quantities possible.
- Storefront visibility: `ProductRepository.STOREFRONT_BROWSABLE_LISTING` + `status = ACTIVE`
  (list form) and `ProductService.assertBrowsable` (single form). Includes "Coming Soon" previews.
  There is no separate "hidden" flag; SUSPENDED is it.
- Newest visible products: `ProductService.getActiveProducts(Pageable)`.
- Optional auth already works on permitAll routes: `JwtAuthenticationFilter` sets the principal
  if a valid Bearer token is present; controllers take `@AuthenticationPrincipal User` (null when
  anonymous). An **invalid/expired** token currently yields 401 even on public routes — the new
  endpoints inherit that, same as `/products/**`.
- `MicroCacheFilter` caches anonymous GETs (skips any request with an `Authorization` header) for
  a configured path list.
- Latest Flyway migration is V38 (upsell) → new one is **V39**. Never edit an applied migration.

## Design

### Part 1 — curation persistence

Migration V39:
```sql
CREATE TABLE storefront_curation_items (
    section     VARCHAR(40) NOT NULL,   -- 'trendy' | 'drops' | 'recommendations:<segment>'
    position    INT         NOT NULL,
    product_id  BIGINT      NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    PRIMARY KEY (section, position),
    UNIQUE (section, product_id)
);
CREATE INDEX ON storefront_curation_items (product_id);
```
(`updated_at` / `updated_by` from the frontend sketch: dropped — nothing reads them. Builder may
add a single audit row if trivially cheap; not required.)

Endpoints:

| Method | Path | Auth | Behaviour |
|---|---|---|---|
| GET | `/admin/storefront/curation` | ADMIN (existing `/admin/**` rule) | Full `CurationData`, all stored IDs regardless of visibility |
| PUT | `/admin/storefront/curation` | ADMIN | Replace all 7 lists in one transaction. Dedupe within a list (first occurrence wins), preserve order. Any ID not in `products` → 400 naming the unknown IDs. Missing/null lists → treated as empty. Curating a non-visible product is allowed (admin may pre-curate). Returns the saved `CurationData`. |
| GET | `/storefront/curation` | Public | Same shape, **filtered to storefront-visible products**, order preserved. Anonymous micro-cache applies. |

`CurationData` JSON:
```json
{ "trendy": ["12","7"], "drops": ["3"],
  "recommendations": { "streetwear": [], "cultural": [], "athleisure": [], "experimental": [], "star": [] } }
```
IDs serialized as strings; every segment key always present, never null. Segment keys lowercase.

### Part 2 — customer segment affinity (pure function)

Inputs: the customer's **qualifying lines**, loaded by one JPQL query:
- order buyer = customer, `payment.paidAt IS NOT NULL`, `order.status IN PAID_ORDER_STATUSES`;
- item `cancellationState() == ACTIVE` (PENDING and CANCELLED excluded) — i.e. `cancelledAt IS NULL`;
- effective quantity = `quantity − Σ quantityReturned` over return items whose ReturnOrder is
  RECEIVED or REFUNDED; lines with effective quantity ≤ 0 are dropped;
- effective amount = `lineTotal × effectiveQty / quantity`.

`QualifyingLine(productId, Set<Segment> segments, BigDecimal amount, LocalDateTime paidAt)`
where `segments` = the product's catalogue categories minus STAR.

`computeAffinity(lines, now, config) → Map<Segment, Double> scores /*sum=1, empty = no history*/`:
1. For each line with ≥1 segment: weight = amount × 0.5^(daysSincePaid / halfLifeDays), split
   equally across its segments. Sum per segment.
2. Last-purchase bonus: take every line (with ≥1 segment) paid at the most recent moment; add
   `lastPurchaseBonus × (current top score)`, shared between those lines by amount (equally if
   they are all zero), then equally across each line's segments.
3. Normalize to sum 1. The ranking's primary segment = highest score (ties: priority order
   streetwear → cultural → athleisure → experimental).
4. No line with a segment → "no history" (empty affinity).

Config (`@ConfigurationProperties("app.recommendations")`): `half-life-days` (default 90),
`last-purchase-bonus` (default 0.5).

Segment enum: `STREETWEAR, CULTURAL, ATHLEISURE, EXPERIMENTAL, STAR`, serialized lowercase.

### Part 3 — `GET /storefront/recommendations?size=8&excludeProductId={id}`

Auth optional. Personalize only when the principal is a CUSTOMER with non-empty affinity;
any other role/anonymous → anonymous path. `size` default 8, clamped to 1..24.

Candidate filter (applied everywhere, before slotting): storefront-visible (one batched query
reusing `STOREFRONT_BROWSABLE_LISTING`), ≠ `excludeProductId`, not in the customer's
**purchased set**, deduped across the whole rail.
- Purchased set = every product with a paid, non-cancelled line, *including* returned ones
  (they've seen it; my call).

Personalized:
1. Allocate `size` slots across segments with score > 0, proportional to score,
   largest-remainder rounding; top segment gets ≥1.
2. Take each segment's filtered pool in **admin order**, up to its slots.
3. Interleave round-robin, top segment first, so segments mix rather than block.
4. Backfill (see below).

Anonymous / no history: first non-empty **filtered** pool in priority order
star → streetwear → cultural → athleisure → experimental, admin order, then backfill.

Backfill until `size`: remaining items of scored segments by score order → remaining pools in
priority order → newest visible products (`getActiveProducts`, newest first). Never empty while any
visible product exists.

Response:
```json
{ "personalized": true, "primarySegment": "streetwear", "products": [ /* ProductResponseDto */ ] }
```
`primarySegment`: top-scored segment when personalized; the pool used when anonymous; null when
everything came from newest. Products are full `ProductResponseDto`, same shape as
`GET /products/{id}`, via the existing `toResponse` mapping.

Caching: personalized responses `Cache-Control: private, no-store`; add `/storefront/**` to
`MicroCacheFilter` paths so anonymous responses get the existing short micro-cache (it already skips
requests with an `Authorization` header).

Security: add `GET /storefront/**` permitAll in `SecurityConfiguration` (above `anyRequest`).

### Docs

Frontend handoff note `docs/frontend-handoff-storefront-recommendations.md` (repo convention):
endpoints, shapes, optional-auth behaviour (incl. expired token → 401), cache headers. Also update
`system-documentation/roles/permissions-matrix.csv` / `platform-permissions.md` if they enumerate
routes.

## Tests (TDD, write first)

Unit (pure, no Spring):
- computeAffinity: single purchase → 100%; multi-category split; older decays vs newer; bonus flips
  primary when expected; STAR-only / no-category lines ignored; empty → no history.
- Slot allocation: largest remainder, top ≥1, interleave order, admin order within segment.

Integration (Testcontainers, existing `test` + `mock-payments` profiles):
- Qualifying-line query: unpaid, cancelled order, PENDING/CANCELLED item, partially and fully
  returned (RECEIVED/REFUNDED) handled; REQUESTED/APPROVED return still counts.
- Recommendations: anonymous priority order; personalized; excludes excludeProductId, purchased,
  non-visible; backfill to size; empty curation → newest; personalized has `Cache-Control: private`.
- Curation PUT: order preserved, dupes removed, unknown ID → 400, non-admin → 403, anonymous → 401;
  deleting a product removes it from lists; public GET hides non-visible.

## Left to the builder

Package placement (suggest a new `storefront` package), class names, DTO names, exact JPQL,
how the batched visibility query is phrased (as long as it reuses `STOREFRONT_BROWSABLE_LISTING`),
error-body shape for the 400 (use the existing `GlobalExceptionHandler` envelope).

## Builder-check answers

- **Money basis:** `lineTotal` (= `priceAtPurchase × quantity`, the post-discount gross the customer
  paid). Only relative weights matter; VAT/net distortion is irrelevant here.
- **Micro-cache:** both `/storefront/curation` and `/storefront/recommendations` are covered by
  `/storefront/**`; a per-`excludeProductId` cache key is fine.
- **PUT body:** unknown top-level or segment keys → 400 (strict DTO), so a typo can't silently wipe a
  list. Missing known keys → empty.
- **Non-CUSTOMER principals** (admin, brand) → anonymous path, their own orders ignored.
- **Previews:** included in the rail and public curation, as the frontend prompt states — the
  frontend renders them as "Coming Soon". No extra filter clause.
- **Mapping:** adding a public batch method to `ProductService` (e.g. visible-products-by-ids →
  `ProductResponseDto`, reusing `toResponse`) is fine; that's internal, not an API change.
- **Return quantities:** multiple ReturnOrders per item are possible; sum them, and clamp effective
  quantity at ≥ 0 defensively (partial-returns feature already bounds it).
- **Remainder ties** in slot allocation: priority order streetwear → cultural → athleisure → experimental.

## Calls I made (check these)

- Partial returns subtract returned quantity rather than dropping the whole line.
- Returned products still count as "already purchased" (excluded from the rail).
- Public curation GET filters to visible products; admin GET does not.
- Bonus is split across the last line's segments (same rule as weight).
- `size` clamped to 1..24.
- `updated_at/updated_by` dropped.
