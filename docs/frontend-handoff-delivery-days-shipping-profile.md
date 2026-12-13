# Frontend handoff: delivery days belong to the brand, one `shippingProfile` field

Applies to the staged frontend change "show expected delivery date and fix pricing, shipping and
settings bugs". The backend moved two things after that code was written:

1. **Delivery days are the brand's.** Only `PATCH /brandpartner/me` sets them. The admin
   shipping-profile save ignores `avgShippingDays` (it is accepted, not refused, so the released
   admin form keeps working) and never clears it.
2. **No top-level `avgShippingDays` on brand responses any more.** The brand's own profile carries
   the same `shippingProfile` object the admin list does.

## API contract

### Brand (role BRAND_PARTNER)

`GET /brandpartner/me` and `PATCH /brandpartner/me` respond with:

```json
"shippingProfile": {
  "shippingCost": 4.90,           // null = platform default, 0 = free shipping (admin sets it)
  "freeShippingThreshold": 80.00, // null = none (admin sets it)
  "originCountry": "DE",          // admin sets it
  "avgShippingDays": 3            // null = not set yet; the brand sets it
}
```

Always present on these two endpoints; all four fields null when the brand has no profile yet.

`PATCH /brandpartner/me` body `{ "avgShippingDays": 5 }`: whole number 1 to 60, otherwise 400.
Omitted or null keeps the current value (it cannot be cleared).

### Admin (role ADMIN)

- `GET /admin/brands`: every brand has `shippingProfile` (same shape, never absent).
- `PATCH /admin/brands/{id}/shipping-profile` body `{ shippingCost, freeShippingThreshold, originCountry }`.
  Still full-replace: send all three, an omitted field is cleared. `avgShippingDays` is ignored.
  **The response now includes `shippingProfile`** with the stored values, including the brand's
  delivery days. Use it instead of building the patch from what was sent.
- Other brand responses (approve, reject, master data …) do not include `shippingProfile`. Do not
  overwrite a brand's stored profile with a missing one.

### Unchanged

- Public `GET /brands/{id}/public-profile` and `/brands/slug/{slug}/public-profile`:
  `shipping: { cost, freeShippingThreshold, deliveryDays }`, `deliveryDays` null = do not show an
  arrival date.
- `missingSafetyDefaults: string[]` on every brand response; `[]` = complete.

## Edits

### `types/api.ts`

- `ApiBrandPartner`: delete `avgShippingDays`, add `shippingProfile?: ShippingProfile`.
- `AdminBrand`: use the same `ShippingProfile` type; update the comment ("sent by GET /admin/brands,
  the shipping-profile PATCH and the brand's own profile; avgShippingDays is set by the brand").
- Extract the shape once:

```ts
// null shippingCost = platform default, 0 = free shipping, > 0 = flat rate.
export interface ShippingProfile {
  shippingCost: number | null
  freeShippingThreshold: number | null
  originCountry: string | null
  avgShippingDays: number | null // set by the brand, read-only for admins
}
```

### `lib/api/modules/adminApi.ts` → `setShippingProfile`

- Drop `avgShippingDays` from the `dto` type.
- Comment: "all three" instead of "all four"; delete "The response does not echo these fields
  back"; it now returns `shippingProfile`.

### `app/(dashboard)/dashboard/admin/_components/BrandShippingProfile.tsx`

- Remove `avgShippingDays` from `ShippingDraft`, the initial draft, `startEditing`, the
  `parseDeliveryDays` check (and its import) and the days input in the edit grid
  (`sm:grid-cols-4` → `sm:grid-cols-3`).
- Save with the response:

```ts
const updated = await adminApi.brands.setShippingProfile(brand.id, { shippingCost, freeShippingThreshold, originCountry: country })
onSaved(brand.id, { shippingProfile: updated.shippingProfile })
```

- Keep the read-only "Ø Versandtage" cell; label it as the brand's value, e.g.
  "Ø Versandtage (von der Marke)".

### `app/(dashboard)/dashboard/admin/_components/BrandShippingProfile.test.tsx`

- First test: expect `['5', '80', 'AT']`.
- Replace "rejects more than 60 delivery days" with: saving sends no `avgShippingDays` and hands
  the response's `shippingProfile` to `onSaved`.

### `app/(dashboard)/dashboard/vendor/_components/Settings.tsx`

```ts
const [days, setDays] = useState(brand?.shippingProfile?.avgShippingDays != null ? String(brand.shippingProfile.avgShippingDays) : '')
// in saveDays, after updateMe:
const stored = updated.shippingProfile?.avgShippingDays
setDays(stored != null ? String(stored) : '')
```

`brandApi.updateMe({ avgShippingDays: value })` and `UpdateBrandPartnerDto.avgShippingDays` stay.

### `app/(dashboard)/dashboard/vendor/_components/Settings.test.tsx`

Fixture and mock: `shippingProfile: { shippingCost: null, freeShippingThreshold: null, originCountry: null, avgShippingDays: 3 }`
(and `5` in the mocked `updateMe` response) instead of top-level `avgShippingDays`.

## Deploy order

Backend first, or both together. The released admin form keeps saving against the new backend
(its `avgShippingDays` is ignored). The staged vendor Settings card reads the new shape, so it
needs this backend.
