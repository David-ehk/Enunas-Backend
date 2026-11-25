# Business dashboard: costs, ROAS and cost per new customer

Date: 2026-11-25. Status: awaiting approval. Size: project. Class: production.

Items marked **(my call)** were not discussed. Check those first.

## Intent

The admin dashboard shows money going out next to money coming in, so the owner can
understand the business and find relations between costs and sales. Official bookkeeping
happens elsewhere. This is an orientation view and a backup trail: if the bookkeeping goes
wrong, there are roughly right records here.

## Goals

- Type any cost into the dashboard: hosting (Vercel, AWS), Google API, PostHog, ads,
  payments to people for marketing, and one-off purchases such as a laptop.
- Each cost stores its date, the month it counts in, whether it is recurring, and its VAT.
- An overview per month: sales, commission, costs, left over, ROAS, cost per new customer.
- A detail view by channel and campaign.
- All-time totals: how much was made since the beginning.
- Everything is in plain database tables that can be queried and exported.

## Non-goals

Provider API imports, month closing or snapshots, receipt uploads, depreciation, VAT
returns, multi-touch journeys, a PostHog integration (only its cost is recorded), budgets,
splitting overhead onto individual customers, and the dashboard UI itself (handoff
document instead).

## Anti-goals

- Checkout failing, or an order being rejected, because of tracking data.
- A second calculation of sales or commission that can drift from the ledger.
- Figures that look more certain than they are: guessed attribution, or unconfirmed costs
  that are not marked.
- Presenting these records as GoBD-compliant. They are not, and they replace neither the
  original receipts nor proper books. Ask the tax advisor.

## Approaches

| Approach | Trade-off | Result |
|---|---|---|
| 1. One cost table, totals computed when read | Typed by hand. Past months change when an entry is corrected. | **Chosen** |
| 2. Same, plus a saved copy of each closed month | Shows what was known at the time, but adds closing and correction handling. | Not chosen |
| 3. Automatic imports from providers | Less typing, but each provider needs credentials and upkeep. | Not chosen. Can feed the same table later. |

## Constraints

- Sales and commission come only from `ledger_entries`.
- Months are Europe/Berlin months converted to UTC bounds, as in
  `SettlementAccountingReportService`. Unlike it, the running month is allowed and flagged
  `inProgress`.
- Mollie fees come from `settlement_accounting_inputs.mollie_fees` and are not typed again.
  There is no payment-fee cost category.
- New Flyway migration only, starting at V43 (V38 to V42 exist, uncommitted; V41 and V42 are
  upsell clean-ups). Check `db/migration` for the next free number before creating it.
- All new endpoints sit under `/admin/business/**` (already ADMIN only).
- No scheduled job, so the database can still suspend when idle.
- New code lives in `com.enunas.backend.business` **(my call)**.

## Costs

One row per actual bill or payment.

| Field | Notes |
|---|---|
| category | `HOSTING`, `SOFTWARE`, `ADS`, `CREATORS`, `EQUIPMENT`, `OTHER` **(my call)** |
| supplier | Free text, trimmed. Who was paid: "Vercel", "AWS", "Meta", a person. The API lists used suppliers so the dashboard can suggest them. |
| description, note | Free text, optional. |
| cost date | Invoice or payment date. |
| month it counts in | Defaults to the cost date's month. October's AWS bill arriving in November counts in October. |
| amount paid (EUR) | What left the account. May be negative for a provider credit **(my call)**. |
| original amount and currency | Optional, for USD bills. No exchange-rate lookup: type the EUR amount the bank charged **(my call)**. |
| VAT treatment, rate, VAT amount | See below. |
| channel, campaign | Channel required for `ADS` and `CREATORS`, campaign optional. Not allowed on other categories. |
| invoice number, receipt location | Optional free text. |
| recurring cost link | Set when it confirms a monthly cost. |
| voided at, by, reason | Set instead of deleting. |

A yearly bill or a laptop counts in full in its one month **(my call)**.

### VAT

The user enters the amount paid, the treatment and the rate. The backend computes the VAT
amount (rounded to cents, HALF_UP). For the two treatments where VAT was on the invoice,
the user may overwrite the computed amount, for receipts with mixed rates. It must have the
same sign as the amount paid and not exceed it in size. `NO_VAT` always stores rate and VAT
as 0.

| Treatment | Example | VAT amount | Counted cost |
|---|---|---|---|
| `GERMAN_VAT` | Laptop receipt with 19% | paid − paid / (1 + rate) | paid − VAT |
| `REVERSE_CHARGE` | Foreign provider invoicing without VAT | paid × rate, informational | paid |
| `VAT_NOT_DEDUCTIBLE` | VAT charged that cannot be reclaimed | paid − paid / (1 + rate) | paid |
| `NO_VAT` | Private person who charges none | 0 | paid |

"Counted cost" is what all totals and ratios use. It assumes Enunas can reclaim German
input VAT **(my call, confirm with the tax advisor)**. Which treatment applies to a given
supplier is also a tax-advisor question; the system does not decide it.

### History

Every create, edit and void writes a change row: time, admin email, action, and the full
previous values. There is no delete endpoint. A voided entry stays visible on request and
counts nowhere. It cannot be edited or restored; enter a new one **(my call)**. This is an
application rule only: anyone with direct database access can still change rows.

## Monthly costs

A recurring cost holds: supplier, category, expected amount, VAT treatment and rate,
channel and campaign if needed, first month, optional last month. Monthly only.

- A month shows an **expected** item for each active recurring cost that has no
  confirming entry. Expected items are computed when read; no rows are generated.
- Confirming creates a normal cost entry with the real amount. Zero is allowed for a month
  with no bill.
- At most one non-voided entry per recurring cost and month. Voiding it brings the
  expected item back.
- Totals include expected amounts and report them separately as `unconfirmed`.
- Only the current and past months have expected items **(my call)**.
- Unconfirmed past months use the recurring cost's current values. For a price change, set
  a last month on the old one and create a new one **(my call)**.

## Attribution

- Checkout (`CreateOrderDto`) gets an optional `attribution` object: `source`, `medium`,
  `campaign`, `content`, `clickedAt`, taken from UTM tags.
- It is stored in its own table, one row per order **(my call)**.
- **It never fails an order.** No rejecting validation: the backend trims, lowercases
  source, truncates, and strips unexpected characters. No usable source, or a click older
  than 30 days or in the future, means no row. A missing `clickedAt` is treated the same
  way **(my call)**. A wrongly typed `attribution` value must not fail the request either.
- Rule: the last tagged click within 30 days **(my call)**. The frontend remembers it.
- The values come from the browser and can be forged. Good enough for orientation.
- No backfill. Orders from before this ships are "Direct / unknown".
- Storing the tags in the browser probably needs consent (§25 TDDDG), and the privacy
  policy should mention it. Confirm both. Without stored tags the order is simply unknown.

### Channels

A channel has a name, a kind (`AD_PLATFORM`, `CREATOR`, `OTHER`) and a list of UTM source
values, for example Meta = `meta`, `facebook`, `instagram`, `fb`, `ig`. A source value
belongs to one channel. Mapping happens when the report is read, so adding a source later
also fixes past months. Channels are managed from the dashboard, and each creator is a
channel. None are pre-seeded **(my call)**.

Campaigns match between costs and orders ignoring case and surrounding spaces.

A channel is the source only. Unpaid traffic carrying the same source, such as an
untagged-medium Instagram bio link, lands in that channel; use a different source for
unpaid links. `medium` and `content` are stored for later queries and not used in reports
**(my call)**.

## Figures

| Figure | Definition |
|---|---|
| Sales | Sum of `totalAmount` over `ORDER_PAYMENT`, `SHIPPING_REVENUE` and `REFUND_REVERSAL` entries created in the month. What customers paid, **including VAT** and shipping, after discounts and refunds. |
| Commission | Sum of `commissionNet` over the same entries. Excludes VAT. Pre-V5 payment rows have none and count as zero, as in the settlement report, so months involving pre-V5 orders (including later refunds of them) can be off **(my call)**. |
| All costs | Counted cost of non-voided entries for the month, plus expected items, plus Mollie fees. |
| Left over | Commission − all costs. Not accounting or taxable profit. |
| Marketing spend | Counted cost in `ADS` and `CREATORS`, including expected. |
| ROAS on sales | Sales / marketing spend. |
| ROAS on commission | Commission / marketing spend. |
| New customers | Buyers whose first-ever `ORDER_PAYMENT` entry falls in the month. A later refund does not remove them **(my call)**. |
| Cost per new customer | Marketing spend / new customers. |
| All costs per ordering customer | All costs / distinct buyers with an `ORDER_PAYMENT` in the month **(my call)**. An average, not what any one customer cost. |
| Platform-funded discounts | Sum of `platformDiscountAmount` on orders first paid in the month. **Information only**: it already lowers commission, so it is not added to costs **(my call)**. It is not reduced for refunds. |

- A ratio with a zero or negative divisor is `null`, shown as "–".
- ROAS on sales compares an amount with VAT to a spend mostly without it. The dashboard
  labels this.
- ROAS covers all sales in the overview, including sales no ad caused.
- If a finished month has sales and no Mollie fee entered, the response says
  `mollieFeesMissing` and counts zero. The running month counts an entered fee but never
  raises the flag.

### All-time totals

"How much have I made since the beginning?" One figure set from the start to today.

- It starts at the earliest of: first ledger entry, first non-voided cost's month, first
  recurring cost's first month. With none of these, all amounts are zero and the start is
  `null`.
- It uses the same definitions as the month overview, so for any range both cover it equals
  the sum of the months. Customer counts and ratios are computed over the whole range, not
  added or averaged from months.
- The headline is **left over** (commission − all costs), with sales and commission beside
  it. Sales is mostly the brands' money and is never labelled as what Enunas made.
- Pre-V5 `platformFee` is on a gross basis and must not be added to `commissionNet`. The
  net amount of `platformFee` on rows without `commissionNet` is returned separately as
  `legacyCommissionGross`, shown next to the totals and not part of left over
  **(my call)**.
- Costs from the past count only once typed in. Entries can be backdated, and a recurring
  cost with an earlier first month produces expected items to confirm. The response lists
  `monthsWithoutCosts` (no entry and no expected item) and the finished months with
  `mollieFeesMissing`, so an incomplete total is visible.
- Test orders left in the database would be counted **(my call: no filtering)**.

### Detail view

For one month: a row per channel, with campaign rows inside it, plus rows for
**"Unmapped source: x"** and **"Direct / unknown"**. Each row has marketing spend, sales,
commission, new customers, both ROAS figures and cost per new customer.

- A sale, including a later refund, belongs to its order's channel. A refund lands in the
  month it was booked, so a row can be negative.
- A new customer belongs to the channel of their first paid order.
- Spend or orders without a campaign, or with a campaign only one side knows, still count
  in the channel; campaigns are never guessed.
- **Rule that must be tested:** sales, commission, new customers and marketing spend,
  summed over all rows, equal the overview exactly.

## API

Under `/admin/business`:

| Endpoint | Purpose |
|---|---|
| `POST`, `GET`, `PATCH /costs` | Create, list (filter by month range, category, supplier, channel, include voided), edit |
| `POST /costs/{id}/void` | Void, reason required |
| `GET /costs/{id}/history` | Change rows |
| `GET /costs.csv` | CSV export with the same filters. Text cells starting with `= + - @` are escaped against spreadsheet formulas. |
| `GET /suppliers` | Used supplier names |
| `POST`, `GET`, `PATCH /recurring-costs` | Manage monthly costs |
| `POST /recurring-costs/{id}/confirm` | Confirm one month |
| `POST`, `GET`, `PATCH /channels` | Channels and their sources. No delete **(my call)**. |
| `GET /overview?from=YYYY-MM&to=YYYY-MM` | One figure set per month, at most 24, with costs broken down by category and supplier, `unconfirmed`, and the expected items |
| `GET /totals` | All-time totals, with the same cost breakdown as the overview. Not limited to 24 months. |
| `GET /attribution?month=YYYY-MM` | Detail view |

The per-month list with breakdowns is what lets the owner compare months and spot
relations. Anything deeper is a direct database query.

## Testing

Unit tests for the four VAT treatments, attribution cleaning and ratio edge cases.
Integration tests (existing Testcontainers setup) for: the rows-equal-overview rule with a
refund in a later month; all-time totals equalling the summed months; expected, confirm and void; change history; Berlin month
boundaries; an order with garbage attribution still being created; and ADMIN-only access.

## Deliverables

Backend, migration, tests, and `docs/frontend-handoff-business-dashboard.md` covering the
screens, the API, the labels above, UTM capture with consent, and how to tag ad and
creator links.

## Left to the builder

Table and class names, DTO shapes, error messages, and how the report queries are split.
