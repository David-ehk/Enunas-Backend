# Frontend handoff: storefront curation and recommendations

## Endpoints

| Method | Path | Auth | Notes |
|---|---|---|---|
| GET | `/storefront/curation` | public | Curated lists, only storefront-visible products, admin order. |
| GET | `/storefront/recommendations?size=8&excludeProductId={id}` | optional | "Das könnte dir auch gefallen" rail. `size` default 8, clamped 1..24. |
| GET | `/admin/storefront/curation` | ADMIN | All stored ids, visible or not. |
| PUT | `/admin/storefront/curation` | ADMIN | Replaces all lists. Dedupes (first wins), unknown product id or segment key -> 400. Missing list = empty, **except `cartUpsell`: missing or `null` keeps the saved list, `[]` clears it**. |

## Shapes

Curation (GET public, GET/PUT admin). All ids are **strings**; segment keys are **lowercase**:

```json
{ "trendy": ["12","7"], "drops": ["3"],
  "recommendations": { "streetwear": [], "cultural": [], "athleisure": [], "experimental": [], "star": [] },
  "cartUpsell": ["15","4"] }
```

`cartUpsell` holds the cart add-on picks in admin order. It is always present in responses, has no length limit and no server-side fallback, and the recommendations endpoint does not read it.

Recommendations:

```json
{ "personalized": true, "primarySegment": "streetwear", "products": [ /* same as GET /products/{id} */ ] }
```

- `primarySegment` is a lowercase string, or `null` when nothing is curated (rail is then the newest products).
- `products` are full `ProductResponseDto`s in display order. Never contains the `excludeProductId` or anything the customer already bought.
- Preview ("Coming Soon") products can appear; render them like in `/products`.

## Auth

Auth is optional. Send the customer's Bearer token to get a personalized rail; anonymous, admin and brand tokens get the generic rail. As with `/products/**`, an **expired or invalid token returns 401**, so drop the token and retry anonymously.

## Caching

Personalized responses send `Cache-Control: private, no-store`. Anonymous responses are micro-cached server side (also `/storefront/curation`).
