# Frontend handoff: business dashboard, Phase 1 (admin)

Shows money going out next to money coming in: costs you type in, other income, the platform's
commission, and what is left over. It is an **orientation view and a backup trail**, not
accounting. Phase 1 has entries, recurring costs, excluded (test) orders, a monthly overview
with a per-brand table, all-time totals and a monthly export. Channels, attribution, a detail
view and payback come in Phase 2 and 3.

All endpoints are under `/admin/business`, admin token only.

## Cautions (show them, in plain words)

- **Sales includes VAT and is mostly the brands' money.** Never label it "what we earned". The
  headline figures are *Left over* and *Commission*.
- **Left over is not profit and not taxable profit.** It is commission + other income - all costs.
- **ROAS on sales compares an amount with VAT to spend that is mostly without VAT.** Label it,
  and note that in the overview it covers all sales, including sales no ad caused.
- **These records are NOT GoBD-compliant.** They replace neither the receipts nor the books.
  Ask the tax advisor. Put one standing note on the page.
- The history and "void instead of delete" are application rules only. Someone with direct
  database access can change rows, which is why the monthly export exists.

## Conventions

- Money is a JSON number with 2 decimals (`119.00`). Ratios (`roasOnSales`, `roasOnCommission`)
  have 2 decimals; `returnRate` and `commissionRate` are fractions with 4 decimals
  (`0.0833` = 8.33 %, `0.1800` = 18 %). `vatRate` is a percent (`19.00`).
- Months are strings `"YYYY-MM"`, in Europe/Berlin. Query params `from`, `to`, `month`
  use the same format.
- **`null` ratio or per-customer figure: show "–".** Never show 0 or NaN.
- Timestamps (`createdAt`, `voidedAt`, `changedAt`, `excludedAt`) are UTC, no zone suffix.
- Errors: **400** validation (including over-length text and oversized amounts) or unknown id (message in the body), **409** already voided,
  already confirmed or already excluded. A non-admin gets the usual 401/403.

## Formats

- Months: `"YYYY-MM"` strings. Dates: `"YYYY-MM-DD"`.
- Timestamps: ISO without zone (UTC) with a **variable-length** fractional part, for example
  `2026-12-02T20:54:43.8678761`. Parse them leniently (do not assume 3 or 6 digits).
- Money: JSON numbers, possibly rendered `119.0` or `119.00`. Parse as numbers and format in the UI.
- Null ratios are JSON `null`: show "–".

## Screens

### 1. Entries (list + form)

List: `GET /entries` with filters (type, month range, category, supplier, channel, paid
privately, "show voided"). Voided rows are hidden by default; show them greyed with the void
reason. Supplier field: autocomplete from `GET /suppliers`. Buttons: edit, void (asks for a
reason), history (drawer from `GET /entries/{id}/history`), "Download CSV".

Form fields (all names are the request fields):

- `type` `COST` or `INCOME`. Categories depend on it:
  - COST: `HOSTING`, `SOFTWARE`, `ADS`, `CREATORS`, `EQUIPMENT`, `WRITE_OFF`, `OTHER`
  - INCOME: `BRAND_CONTRIBUTION`, `GRANT`, `ASSET_SALE`, `OTHER`
- `supplier` (required, counterparty for income), `description`, `note`.
- `entryDate` (required, `YYYY-MM-DD`). `countingMonth` optional (`YYYY-MM`), defaults to the
  entry date's month. For ads: the month the spend happened.
- `amount` in EUR (required). A cost may be negative (provider credit). Income may not.
  Optional `originalAmount` + `originalCurrency` (3 letters) for USD bills: both or neither.
  There is no exchange rate lookup: type the EUR the bank charged.
- `channel`: **required for `ADS` and `CREATORS`, not allowed for anything else.** Optional
  `campaign`. Free text in Phase 1 (see Rules).
- `invoiceNumber`, `receiptLocation` (optional). Several entries may share an invoice number
  to split one bill across months.
- `paidPrivately` (checkbox): paid from a private account. The full amount still counts; the tax
  treatment is the tax advisor's call.
- **VAT treatment** (required dropdown) with `vatRate` (percent) and an optional `vatAmount`
  override:

| Option (`vatTreatment`) | Meaning | Counted amount |
|---|---|---|
| `GERMAN_VAT` | VAT is on the invoice and reclaimable (e.g. laptop receipt with 19 %). For income: VAT was charged and is owed. | amount - VAT |
| `REVERSE_CHARGE` | Foreign provider invoicing without VAT. VAT is informational. | amount |
| `VAT_NOT_DEDUCTIBLE` | VAT charged that cannot be reclaimed. | amount |
| `NO_VAT` | Private person who charges none. Rate and VAT are stored as 0. | amount |

  Show a **preview line** "Counted: 100.00 (VAT 19.00 of 119.00)" while typing. The backend
  has no preview endpoint, so compute it in the UI the same way: VAT = amount - amount / (1 + rate/100),
  rounded to cents half-up; `GERMAN_VAT` counts amount - VAT, the others count the amount;
  `REVERSE_CHARGE` VAT = amount x rate / 100. The response's `countedAmount` is the truth. `vatRate` is required
  for every treatment except `NO_VAT` (0 to 100). The `vatAmount` override is only allowed for
  `GERMAN_VAT` and `VAT_NOT_DEDUCTIBLE` (mixed-rate receipts); it must be zero or have the sign
  of the amount and not exceed it. Which treatment applies to which supplier is a question for
  the tax advisor.

**Duplicate warnings** come back in the create/edit response as `duplicateWarnings` (strings).
Show them as a yellow notice after saving. **Never block**; the entry is already saved.
Suggested: show the string, plus "Void it if this was a mistake."

**No delete.** Use void with a reason. A voided entry cannot be edited or restored; enter a new
one.

### 2. Recurring costs

List of monthly costs (`GET /recurring-costs`), create/edit form (cost categories only, same
channel rule). Each month in the overview lists **expected items** (see `expectedItems`) for
active recurring costs with no confirming entry, for the current and past months only. Show
them as "Expected: Vercel 20.00, not confirmed yet" with a **Confirm** button that asks for the
real amount (0 is allowed) and posts to `/recurring-costs/{id}/confirm`. Expected amounts are
already included in costs and totals and are reported separately as `unconfirmed`. Voiding the
confirming entry brings the expected item back. For a price change, give the old cost a last
month and create a new one (unconfirmed past months use the current values).

### 3. Excluded orders

Mark an order as test or internal (own orders, team orders, test purchases) with a reason. It
leaves sales, commission and customer counts in every figure here, but not the ledger, payouts
or the settlement report. The amount appears in the month as `excludedSales`. Un-excluding is
allowed (and logged). The endpoint takes `orderId`, so the UI needs an order picker or an
"Exclude from dashboard" action on the order detail.

Use this only for test and internal orders. The settlement report still counts an excluded
order, so excluding a real customer order makes the dashboard and the brand payout disagree.
Label the action accordingly ("Test or internal order only"). A real refund goes through the
normal cancel/return flow, never through exclusion.

### 4. Monthly overview

One card per month (`GET /overview`, at most 24 months). Per card, in this order:

- Headline: **Left over**, then Commission, Other income, All costs, **Sales (incl. VAT, mostly
  the brands' money)** in lighter type.
- Marketing spend, ROAS on sales (labelled: "sales incl. VAT / spend"), ROAS on commission,
  new customers, cost per new customer, ordering customers, all costs per ordering customer
  ("an average, not what one customer cost").
- Costs by category and by supplier. `costsByCategory` has a synthetic `MOLLIE_FEES` category
  (from the settlement input; not typed again).
- Money per order (commission per order minus Mollie fee per order; shows whether small orders
  lose money), return rate (refunds / gross sales), `platformDiscounts` (information only, it
  already lowers commission).
- **Per-brand table** (`brands`): brand, sales, commission, refunds (negative or zero), return
  rate, orders.
- **Break-even** is one block for the **current month** at the top of the page (`breakEven`),
  not per card.
- Warnings (see below).

### 5. All-time totals

`GET /totals`. Headline **Left over** with Commission, Other income and Sales beside it (sales
smaller, labelled "incl. VAT, mostly the brands' money"). Beside, not subtracted: **Unrecovered
brand debt** ("money brands owe that may or may not come back"). `legacyCommissionGross` is shown
separately and is **not** part of left over ("commission from before the net model, gross
including VAT").

### 6. Export

A "Download monthly backup" button with a month picker, calling `GET /export?month=YYYY-MM`.
Fetch with the admin token and save the blob; a plain link will not send the token.

## Endpoints

### Entries

`POST /entries` (201), `PATCH /entries/{id}` (200), same body. `PATCH` replaces all fields (send
the whole entry, it is validated like a create); there is no partial update. Request:

```json
{
  "type": "COST",
  "category": "SOFTWARE",
  "supplier": "Shopify",
  "description": "Basic plan",
  "note": null,
  "entryDate": "2026-12-01",
  "countingMonth": "2026-12",
  "amount": 119.00,
  "originalAmount": null,
  "originalCurrency": null,
  "vatTreatment": "GERMAN_VAT",
  "vatRate": 19,
  "vatAmount": null,
  "channel": null,
  "campaign": null,
  "invoiceNumber": "INV-1001",
  "receiptLocation": "Drive/Receipts/2026-12",
  "paidPrivately": false
}
```

Response (the same shape from create, edit, void, list items and confirm; `duplicateWarnings` is
only filled on create, edit and confirm, and is always `[]` on void and in lists):

```json
{
  "id": 7,
  "type": "COST",
  "category": "SOFTWARE",
  "supplier": "Shopify",
  "description": "Basic plan",
  "note": null,
  "entryDate": "2026-12-01",
  "countingMonth": "2026-12",
  "amount": 119.00,
  "originalAmount": null,
  "originalCurrency": null,
  "vatTreatment": "GERMAN_VAT",
  "vatRate": 19.00,
  "vatAmount": 19.00,
  "countedAmount": 100.00,
  "channel": null,
  "campaign": null,
  "invoiceNumber": "INV-1001",
  "receiptLocation": "Drive/Receipts/2026-12",
  "paidPrivately": false,
  "recurringCostId": null,
  "voidedAt": null,
  "voidedBy": null,
  "voidReason": null,
  "createdAt": "2026-12-02T09:15:00",
  "createdBy": "admin@enunas.com",
  "duplicateWarnings": ["Same invoice number already entered for this supplier"]
}
```

The two possible warnings are exactly "Same invoice number already entered for this supplier" and
"Same supplier, amount and month already entered".

An ads entry needs a channel:

```json
{ "type": "COST", "category": "ADS", "supplier": "Meta", "entryDate": "2026-12-01",
  "amount": 500.00, "vatTreatment": "REVERSE_CHARGE", "vatRate": 19,
  "channel": "meta", "campaign": "winter-sale", "paidPrivately": false }
```

`GET /entries` query params (all optional): `type` (`COST`|`INCOME`), `from`, `to` (`YYYY-MM`,
on the counting month), `category`, `supplier` (case-insensitive exact), `channel` (case-insensitive
exact), `paidPrivately` (true/false), `includeVoided` (default false). Returns an array, newest
counting month first. `GET /entries.csv` takes the same params and downloads `entries.csv`
(fetch with the token).

`POST /entries/{id}/void` with `{"reason": "Entered twice"}` (required, max 500) returns the
entry with `voidedAt`, `voidedBy`, `voidReason` set. Already voided: 409. Editing a voided entry:
409.

`GET /entries/{id}/history`, newest first. `previousValues` is a JSON string of the entry as it
was before the change, and `null` for `CREATE`:

```json
[
  { "changedAt": "2026-12-02T10:00:00", "adminEmail": "admin@enunas.com",
    "action": "VOID", "previousValues": "{\"id\":7,\"type\":\"COST\", ...}" },
  { "changedAt": "2026-12-02T09:15:00", "adminEmail": "admin@enunas.com",
    "action": "CREATE", "previousValues": null }
]
```

`action` is `CREATE`, `EDIT` or `VOID`. Parse `previousValues` and show it as a before/after diff.

`GET /suppliers` returns `["AWS", "Meta", "Shopify"]` (names from non-voided entries and
recurring costs, alphabetical).

### Recurring costs

`POST /recurring-costs` (201) and `PATCH /recurring-costs/{id}`. On PATCH only non-null fields
are replaced (to clear `channel`, `campaign` or `description`, send an empty string; there is no
way to clear `lastMonth` once set). Request:

```json
{
  "supplier": "Vercel",
  "category": "SOFTWARE",
  "expectedAmount": 20.00,
  "vatTreatment": "REVERSE_CHARGE",
  "vatRate": 19,
  "channel": null,
  "campaign": null,
  "description": "Pro plan",
  "firstMonth": "2026-12",
  "lastMonth": null,
  "active": true
}
```

Cost categories only; channel is required for `ADS`/`CREATORS` and not allowed otherwise;
`lastMonth` must not be before `firstMonth`. Response (also the items of `GET /recurring-costs`):

```json
{
  "id": 3, "supplier": "Vercel", "category": "SOFTWARE", "expectedAmount": 20.00,
  "vatTreatment": "REVERSE_CHARGE", "vatRate": 19.00, "channel": null, "campaign": null,
  "description": "Pro plan", "firstMonth": "2026-12", "lastMonth": null, "active": true
}
```

`POST /recurring-costs/{id}/confirm` (201) creates a normal COST entry and returns the entry
shape from above, with `recurringCostId` set. Only `month` and `amount` are needed:

```json
{
  "month": "2026-12",
  "amount": 22.00,
  "entryDate": null,
  "vatAmount": null,
  "invoiceNumber": "V-8891",
  "note": null
}
```

`entryDate` defaults to the first of the month. 400 if the month has no expected item (before
the first month, after the last, inactive, or in the future). 409 if that month is already
confirmed.

### Excluded orders

`POST /excluded-orders` (201), body `{"orderId": 42, "reason": "Own test purchase"}`
(reason required, max 500). 400 unknown order. 409 already excluded.

```json
{ "orderId": 42, "orderNumber": "ENS-2026-ABC123", "reason": "Own test purchase",
  "excludedBy": "admin@enunas.com", "excludedAt": "2026-12-02T09:15:00" }
```

`GET /excluded-orders` returns an array of that shape. `DELETE /excluded-orders/{orderId}`
returns 204 and un-excludes (400 if the order is not excluded).

### Overview

`GET /overview?from=2026-11&to=2026-12`. Both required. `from` after `to`, or more than 24
months: 400. Months without data still appear with zeros and null ratios.

```json
{
  "from": "2026-11",
  "to": "2026-12",
  "months": [
    {
      "month": "2026-12",
      "inProgress": true,
      "canStillChange": true,
      "sales": 1190.00,
      "commission": 150.00,
      "otherIncome": 0.00,
      "allCosts": 120.00,
      "leftOver": 30.00,
      "marketingSpend": 100.00,
      "roasOnSales": 11.90,
      "roasOnCommission": 1.50,
      "orders": 10,
      "newCustomers": 8,
      "costPerNewCustomer": 12.50,
      "orderingCustomers": 9,
      "allCostsPerOrderingCustomer": 13.33,
      "platformDiscounts": 0.00,
      "excludedSales": 59.00,
      "mollieFees": null,
      "mollieFeesMissing": false,
      "unconfirmed": 20.00,
      "expectedItems": [
        { "recurringCostId": 3, "supplier": "Vercel", "category": "SOFTWARE", "month": "2026-12",
          "expectedAmount": 20.00, "vatAmount": 3.80, "countedAmount": 20.00,
          "channel": null, "campaign": null }
      ],
      "costsByCategory": [ { "category": "ADS", "amount": 100.00 },
                           { "category": "SOFTWARE", "amount": 20.00 } ],
      "costsBySupplier": [ { "supplier": "Meta", "amount": 100.00 },
                           { "supplier": "Vercel", "amount": 20.00 } ],
      "returnRate": 0.0775,
      "moneyPerOrder": null,
      "commissionRate": 0.1261,
      "brands": [
        { "brandId": 5, "brandName": "Nordic Wear", "sales": 1190.00, "commission": 150.00,
          "refunds": -100.00, "returnRate": 0.0775, "orders": 10 }
      ]
    }
  ],
  "breakEven": {
    "month": "2026-12",
    "fixedCosts": 20.00,
    "recurringOtherIncome": 0.00,
    "commissionNeeded": 20.00,
    "effectiveCommissionRate": 0.1261,
    "salesNeeded": 158.60
  }
}
```

(Values are illustrative but internally consistent: gross sales before refunds are 1290.00, so `returnRate` = 100 / 1290 = 0.0775, `commissionRate` = 150 / 1190 = 0.1261, `salesNeeded` = 20 / 0.1261 = 158.60. Field names are the shipped ones.)

Field notes:

- `allCosts` = typed costs + expected (unconfirmed) items + Mollie fees. `leftOver` =
  `commission + otherIncome - allCosts`; it can be negative (a refund can make a month negative).
- `marketingSpend` = counted `ADS` + `CREATORS` costs, expected items included.
- `roasOnSales`, `roasOnCommission`, `costPerNewCustomer`, `allCostsPerOrderingCustomer`,
  `returnRate`, `moneyPerOrder`, `commissionRate`, `BrandMonth.returnRate` can be `null`: show "–".
- `mollieFees` is `null` when nothing was entered for that month (settlement report input).
- `excludedSales`: sales of test/internal orders left out of every figure. Show "Left out:
  59.00 test/internal orders" when above 0.
- `breakEven` always refers to the **current** month, whatever range was requested: fixed
  costs = this month's recurring costs (confirmed or expected), `salesNeeded` = commission needed
  / `effectiveCommissionRate` (falls back to the configured default rate when there are no
  sales). Label: "To cover fixed costs this month you need about X in sales (incl. VAT)".
- Brand `refunds` is negative or zero. A brand row (or month) can be negative after refunds.

### Totals

`GET /totals`, no params. From the earliest of the first ledger entry, first entry month and
first recurring cost, through the current month.

```json
{
  "start": "2026-09",
  "through": "2026-12",
  "leftOver": 840.50,
  "commission": 2100.00,
  "otherIncome": 300.00,
  "allCosts": 1559.50,
  "sales": 14500.00,
  "marketingSpend": 900.00,
  "roasOnSales": 16.11,
  "roasOnCommission": 2.33,
  "newCustomers": 120,
  "costPerNewCustomer": 7.50,
  "orderingCustomers": 135,
  "allCostsPerOrderingCustomer": 11.55,
  "legacyCommissionGross": 80.00,
  "unrecoveredBrandDebt": 250.00,
  "monthsWithoutCosts": ["2026-09"],
  "monthsWithMollieFeesMissing": ["2026-10", "2026-11"],
  "openPaymentAlerts": 1
}
```

- With no data at all, `start` is `null` and all amounts are 0.
- **`start` can be after `through`** when only a future recurring cost exists (its first month
  is ahead). Then the figures cover only up to today and are zero or tiny; do not render a
  negative range, show "Starts 2027-02" instead.
- Customer counts and ratios are computed over the whole range, not added up from months.
- `legacyCommissionGross` (pre-V5, includes VAT) and `unrecoveredBrandDebt` are never part of
  `leftOver`.

### Export

`GET /export?month=2026-11` returns `application/zip`, file name `business-2026-11.zip`. Six
CSV files, UTF-8, text cells escaped against spreadsheet formulas (a leading `= + - @` is
neutralised):

| File | Contents |
|---|---|
| `overview.csv` | One row with the month's figures: month, inProgress, canStillChange, sales, commission, otherIncome, allCosts, leftOver, marketingSpend, roasOnSales, roasOnCommission, orders, newCustomers, costPerNewCustomer, orderingCustomers, allCostsPerOrderingCustomer, platformDiscounts, excludedSales, mollieFees, mollieFeesMissing, unconfirmed, returnRate, moneyPerOrder, commissionRate |
| `overview-breakdown.csv` | Long format: section (`CATEGORY`, `SUPPLIER`, `EXPECTED`, `BRAND`), name, amount, sales, commission, refunds, returnRate, orders, brandId |
| `entries.csv` | All entries of the month **including voided** (column `voided`): id, type, category, supplier, description, note, entryDate, countingMonth, amount, originalAmount, originalCurrency, vatTreatment, vatRate, vatAmount, countedAmount, channel, campaign, invoiceNumber, receiptLocation, paidPrivately, voided |
| `entry-history.csv` | Change rows of those entries: entryId, changedAt, adminEmail, action, previousValues |
| `recurring-costs.csv` | All recurring costs (not only this month): id, supplier, category, description, expectedAmount, vatTreatment, vatRate, channel, campaign, firstMonth, lastMonth, active |
| `excluded-orders.csv` | All excluded orders: orderId, orderNumber, reason, excludedBy, excludedAt |

## Warnings to display

| Field | Where | Show |
|---|---|---|
| `inProgress` | month | Badge "Month still running". Figures are partial; `mollieFeesMissing` is never raised for it. |
| `canStillChange` | month | Badge "Can still change" (returns window or an open return/refund). Even older months can change after a goodwill return. The window is the shop's 14-day return period plus a 14-day settlement grace, set in the backend (`enunas.business.return-period-days`); do not hard-code 14 in the frontend. |
| `mollieFeesMissing` | month, and `monthsWithMollieFeesMissing` in totals | "Mollie fees not entered for this month; counted as 0, costs are too low." Link to the settlement report input. |
| `unconfirmed` > 0 / `expectedItems` | month | "20.00 of the costs are expected, not confirmed" and the Confirm buttons. |
| `openPaymentAlerts` > 0 | totals | "N payment alerts are open (chargeback or refund made outside the app). Sales and commission may be too high." Link to the alerts screen, see [frontend-handoff-payment-alerts.md](frontend-handoff-payment-alerts.md). |
| `monthsWithoutCosts` | totals | "No costs entered for: 2026-09. Totals are too high until you add them." A month with only some costs entered cannot be detected. |
| `excludedSales` > 0 | month | "Left out: X test/internal orders". |
| `legacyCommissionGross` > 0 | totals | Separate line, "not included in Left over". |
| `unrecoveredBrandDebt` | totals | Beside, "not subtracted". |
| `start` after `through` | totals | See Totals. |

## Rules to show in the UI

- **Enter either the monthly ad spend or the card charges, never both.** Put this under the
  ADS entry form. The duplicate warning does not catch it when amounts differ.
- A refund can make a month negative (it lands in the month it was booked).
- A month can still change after goodwill returns, also long after `canStillChange` is false.
- **Channel and campaign are free text in Phase 1.** Phase 2 maps them to channels by name
  (case and surrounding spaces ignored), so use consistent names: "meta", not "Meta" one month
  and "facebook ads" the next. Offer the names already used as suggestions.
- Creator payments (flat fee, percentage paid out, products bought for them) are each a
  `CREATORS` cost on that creator's channel.
- A brand debt given up on is a `WRITE_OFF` cost. It does **not** clear the brand's balance.
- A yearly bill or a laptop counts in full in its one month.
- Counted amounts assume Enunas can reclaim German input VAT (it charges VAT on its
  commission). Confirm with the tax advisor.

## Suggested texts

- Standing note: "Orientation view only. Not GoBD-compliant; does not replace receipts or the
  books. Ask the tax advisor."
- Sales label: "Sales (incl. VAT, mostly the brands' money)". Headline label: "Left over"
  with the hint "Commission + other income - costs. Not profit, not taxable."
- ROAS label: "ROAS on sales (sales incl. VAT / spend)".
- Void button: "Void" with a required reason; no "Delete".

## Owner actions (not code)

1. Check the database provider's backup settings and retention, and **test one restore**.
2. Download the monthly ZIP (`/export`) once a month and keep it **outside the database
   provider**.
3. Ask the tax advisor which VAT treatment applies per supplier.
