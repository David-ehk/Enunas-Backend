# Listing prices and manufacturer-data status: one source of truth

Status: approved 2026-12-13. Repos: backend (this one) and frontend (`C:\dev\enunas`).

## Problem

The review of commit 03b9e62 and the frontend changes since 88087b0 found four bugs:

1. **A stored sale price of 0 breaks things.** New listings reject `discountPrice: 0`, but rows from
   before that rule can still hold 0. The frontend copies 0 into the listing for a new size (rejected)
   and shows 0 in the edit form, which it then refuses to save.
2. **VAT can be added twice.** For a legacy listing with no stored net price, the frontend sends the
   gross figure with mode NET, and the backend adds VAT on top.
3. **Two rules for "manufacturer data complete".** The backend takes the brand's country from
   `addressCountry`, falling back to `country`. The frontend copy has no such fallback, so it can block
   an EU brand that the backend would accept.
4. **A network error counts as "data missing"** and blocks the create wizard.

## Principles

- **The server owns the rule; the client shows it.** A derived fact the server enforces is sent to the
  client, and the client does not work it out a second time.
- **Every layer guards its own boundary.** The database forbids invalid values, the API validates them,
  and the client cleans up whatever it reads before it uses it again.
- **"Unknown" is a state of its own.** A failed or missing check is unknown, not "failed". A client
  check that only advises fails open; the server still enforces the rule.

## Design

### 1. Sale price 0 (both repos)

- Migration `V56__no_zero_sale_price.sql` clears every sale price where `discount_price <= 0` or
  `discount_price_net <= 0` (both columns set to null, meaning no sale). It then adds the check
  `discount_price IS NULL OR discount_price > 0`, and the same for `discount_price_net`. V55 is not
  edited.
- Frontend `listingPrices`: treats a sale price ≤ 0 as no sale.

### 2. Price basis (frontend)

`listingPrices(listing, preferredMode)` returns the figures and also the mode they are in. If NET is
asked for but no net price is stored, it returns the gross figures with mode GROSS. Both callers (the
template for a new size, and the edit form) use the mode that comes back, so a figure is never sent
with the wrong basis.

### 3. Manufacturer-data status (both repos)

- Backend: `BrandPartner.missingSafetyDefaults()` uses the same rule as `Product.missingSafetyFields`
  (normalise the defaults, then check by country of establishment). `Product` now calls it through
  `BrandPartner.isEuEstablished()`, so the rule exists only once.
- `BrandPartnerResponseDto.missingSafetyDefaults: List<String>`, sent on every brand response.
- Frontend: `safetyDefaultsStatus(brand)` returns `'complete' | 'missing' | 'unknown'`:
  - `unknown` when the brand is not loaded, or the backend is older and does not send the field;
  - otherwise read from `missingSafetyDefaults`.

  The client copy of the rule is deleted.

### 4. Failed load (frontend)

The wizard and the dashboard banner block or warn only on `missing`. A failed load gives `unknown`:
there is no block and no banner, and the backend's 409 on create is still handled as before.

## Out of scope

Price-history issues (a deleted and recreated listing, concurrent updates), the structure findings
(the Settings form sync, the shipping profile shape) and legacy rows where the sale price is not below
the price.

## Tests (written first)

- Backend: the DB rejects a 0 sale price; `GET /brandpartner/me` sends `missingSafetyDefaults`, and
  the `country` fallback for an EU brand gives an empty list.
- Frontend: `listingPrices` with a 0 sale, and with a missing net price in NET mode;
  `safetyDefaultsStatus` returns each of its three states.

## Deploy order

Backend first. The frontend treats a missing `missingSafetyDefaults` as unknown, so either order is
safe, but the struck-through price text needs 03b9e62 to be live.
