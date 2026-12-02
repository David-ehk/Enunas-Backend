# Business dashboard: costs, income, ROAS and cost per new customer

Date: 2026-11-25, revised 2026-11-29 after two grilling rounds. Status: awaiting approval.
Size: project, delivered in three phases (see "Phases"). Class: production.

Markers: **(agreed)** was settled in the grilling round. **(my call)** was not discussed,
check those. **(open)** waits for the owner.

## Intent

The admin dashboard shows money going out next to money coming in, so the owner can
understand the business, find relations between costs and sales, and see what was made
since the beginning. Official bookkeeping happens elsewhere. This is an orientation view and
a backup trail: if the bookkeeping goes wrong, there are roughly right records here.

## Goals

- Type any cost into the dashboard: hosting (Vercel, AWS), Google API, PostHog, ads,
  payments to creators and freelancers, and one-off purchases such as a laptop.
- Type income that is not commission: brand contributions, grants, selling old equipment.
- Each entry stores its date, the month it counts in, whether it is recurring, and its VAT.
- An overview per month: sales, commission, costs, left over, ROAS, cost per new customer.
- A detail view by channel and campaign, including creator discount codes.
- Whether customers pay off: what a customer brought in so far versus what they cost.
- All-time totals: how much was made since the beginning.
- Figures that admit when they are incomplete or can still change.
- Everything is in plain database tables, exportable, with a copy kept outside the database.

## Non-goals

Provider API imports, month closing or snapshots, receipt uploads, depreciation, VAT
returns, multi-touch journeys, a PostHog integration (only its cost is recorded), budgets,
splitting overhead onto individual customers, automatic creator percentage payouts, and the
dashboard UI itself (handoff document instead).

## Anti-goals

- Checkout failing, or an order being rejected, because of tracking data.
- A second calculation of sales or commission that can drift from the ledger.
- Figures that look more certain than they are: guessed attribution, unconfirmed costs,
  months that can still change, or missing data that is not marked.
- Presenting these records as GoBD-compliant. They are not, and they replace neither the
  original receipts nor proper books. Ask the tax advisor.

## Approaches

| Approach | Trade-off | Result |
|---|---|---|
| 1. One entry table, totals computed when read | Typed by hand. Past months change when an entry is corrected. | **Chosen** |
| 2. Same, plus a saved copy of each closed month | Shows what was known at the time, but adds closing and correction handling. | Not chosen |
| 3. Automatic imports from providers | Less typing, but each provider needs credentials and upkeep. | Not chosen. Can feed the same table later. |

## Prerequisite: chargebacks and refunds made in Mollie (agreed, separate fix)

Finding from reading the code (not tested): once a payment is `PAID`,
`MollieWebhookController` only polls refunds the app itself started for returns.
`PaymentDetails` carries only `isPaid` and `amount`. A chargeback, or a refund made directly
in the Mollie dashboard, is therefore never seen: the ledger keeps the sale, commission stays
too high, and the brand's balance is not reduced.

- **Implemented 2026-11-30** (`payment/alert`, `V45__payment_alerts.sql`): the webhook
  lists the payment's refunds and chargebacks, and flags every chargeback and every refund id
  the app never stored. `GET /admin/payment-alerts` lists open ones,
  `POST /admin/payment-alerts/{id}/resolve` (`note` required) closes one. Not yet verified
  against real Mollie. Who pays for a chargeback is a separate business rule, not decided here.
- Detection books nothing and does **not** hold the brand's payout. An open alert means:
  check before approving that brand's payout.
- Typing a chargeback in as a cost is not the fix: it would not correct the brand balance.
- **It ships before Phase 1 (agreed, D1).** It touches brand payouts, which is money leaving
  the account.

## Constraints

- Sales and commission come only from `ledger_entries`.
- Months are Europe/Berlin months converted to UTC bounds, as in
  `SettlementAccountingReportService`. Unlike it, the running month is allowed and flagged
  `inProgress`.
- Mollie fees come from `settlement_accounting_inputs.mollie_fees` and are not typed again.
  There is no payment-fee cost category.
- New Flyway migrations only. V45 is the latest after the chargeback fix. Check
  `db/migration` for the next free number before creating one.
- All new endpoints sit under `/admin/business/**` (already ADMIN only).
- No scheduled job, so the database can still suspend when idle.
- The ledger, orders and payouts are never changed by this feature. Exclusions and channel
  mappings are applied when reports are read.
- New code lives in `com.enunas.backend.business` **(my call)**.

## Entries (costs and other income)

One row per actual bill, payment or income. A `type` of `COST` or `INCOME` **(agreed)**.

| Field | Notes |
|---|---|
| type | `COST` or `INCOME`. |
| category | Costs: `HOSTING`, `SOFTWARE`, `ADS`, `CREATORS`, `EQUIPMENT`, `WRITE_OFF`, `OTHER`. Income: `BRAND_CONTRIBUTION`, `GRANT`, `ASSET_SALE`, `OTHER` **(my call)**. |
| supplier / counterparty | Free text, trimmed. "Vercel", "AWS", "Meta", a person, a brand. The API lists used names for suggestions. |
| description, note | Free text, optional. |
| entry date | Invoice or payment date. |
| month it counts in | Defaults to the entry date's month. Ads: the month the spend happened, per the platform's report **(agreed)**. |
| amount (EUR) | What moved. A cost may be negative for a provider credit. A credit that only lowers a bill stays a cost reduction, not income **(agreed)**. |
| original amount and currency | Optional, for USD bills. No exchange-rate lookup: type the EUR amount the bank charged. |
| VAT treatment, rate, VAT amount | See below. |
| channel, campaign | Channel required for `ADS` and `CREATORS`, campaign optional. Not allowed elsewhere. |
| invoice number, receipt location | Optional. Several entries may share one invoice number, to split a bill across months **(agreed)**. |
| paid privately | Boolean: paid from a private account. Full amount still counts; private use goes in the note. The tax treatment is the tax advisor's call, so this figure may differ from the books **(agreed)**. |
| recurring cost link | Set when it confirms a monthly cost. |
| voided at, by, reason | Set instead of deleting. |

- A yearly bill or a laptop counts in full in its one month **(my call)**.
- **Possible duplicates** are warned about in the create/edit response, never blocked: same
  invoice number on another entry with the same supplier, or same supplier, amount and month
  **(agreed)**. The handoff tells the owner to enter either monthly ad spend or the card
  charges, never both.
- **Creator payments** of any kind (flat fee, percentage paid out, products bought for
  them) are each entered as a `CREATORS` cost on that creator's channel **(agreed)**.
- **Write-offs**: a brand debt given up on is entered as a `WRITE_OFF` cost. This does not
  clear the brand's balance in `brand_economics` **(agreed)**.

### VAT

The user enters the amount, the treatment and the rate. The backend computes the VAT amount
(rounded to cents, HALF_UP). For the two treatments where VAT was on the invoice, the user may
overwrite the computed amount, for receipts with mixed rates. It must have the same sign as
the amount and not exceed it in size. `NO_VAT` always stores rate and VAT as 0.

| Treatment | Example | VAT amount | Counted amount |
|---|---|---|---|
| `GERMAN_VAT` | Laptop receipt with 19% | amount − amount / (1 + rate) | amount − VAT |
| `REVERSE_CHARGE` | Foreign provider invoicing without VAT | amount × rate, informational | amount |
| `VAT_NOT_DEDUCTIBLE` | VAT charged that cannot be reclaimed | amount − amount / (1 + rate) | amount |
| `NO_VAT` | Private person who charges none | 0 | amount |

For income, `GERMAN_VAT` means VAT was charged on it and is owed; the counted amount is net.
"Counted amount" is what all totals and ratios use. It assumes Enunas can reclaim German input
VAT, which fits the fact that Enunas charges VAT on its commission **(my call, confirm with
the tax advisor)**. Which treatment applies to a given supplier is a tax-advisor question.

### History

Every create, edit and void writes a change row: time, admin email, action, and the full
previous values. There is no delete endpoint. A voided entry stays visible on request and
counts nowhere. It cannot be edited or restored; enter a new one **(my call)**. This is an
application rule only: anyone with direct database access can still change rows, which is one
reason for the external export below.

## Monthly costs

A recurring cost holds: supplier, category, expected amount, VAT treatment and rate, channel
and campaign if needed, first month, optional last month. Monthly only.

- A month shows an **expected** item for each active recurring cost with no confirming entry.
  Expected items are computed when read; no rows are generated.
- Confirming creates a normal entry with the real amount. Zero is allowed.
- At most one non-voided entry per recurring cost and month. Voiding it brings the expected
  item back.
- Totals include expected amounts and report them separately as `unconfirmed`.
- Only the current and past months have expected items **(my call)**.
- Unconfirmed past months use the recurring cost's current values. For a price change, set a
  last month on the old one and create a new one **(my call)**.

## Excluded orders (agreed)

The admin can mark an order as **test or internal**, with a reason (own orders, team orders,
test purchases). Stored in its own table; the order itself is not changed.

- Excluded orders are left out of sales, commission, customer counts, attribution and cohorts.
- The excluded amount per month is shown separately (`excludedSales`), so nothing disappears
  silently.
- Ledger, payouts and the settlement report are unaffected.
- Real costs caused by them (payment fees) still count.
- A customer whose first order is excluded becomes "new" with their first non-excluded order
  **(my call)**.
- Un-excluding is allowed and logged **(my call)**.

## Attribution

- Checkout (`CreateOrderDto`) gets an optional `attribution` object: `source`, `medium`,
  `campaign`, `content`, `clickedAt`, taken from UTM tags.
- Stored in its own table, one row per order **(my call)**.
- **It never fails an order.** No rejecting validation: the backend trims, lowercases source,
  truncates, and strips unexpected characters. No usable source, a click older than 30 days,
  in the future, or without `clickedAt` means no row. A wrongly typed `attribution` value
  must not fail the request either.
- Rule: the last tagged click within 30 days **(my call)**. The frontend remembers it.
- **The frontend uses PostHog for this (agreed).** PostHog's cookie holds the UTM tags of the
  click, and the frontend copies them into `attribution` at checkout. The backend does not
  call PostHog and does not depend on it; the contract is only the `attribution` object.
  PostHog's cookie is non-essential, so it needs consent, and an EU-hosted PostHog project
  keeps the data in the EU. Confirm both with the privacy policy.
- The values come from the browser and can be forged. Good enough for orientation.
- No backfill. Orders from before this ships are "Direct / unknown".
- Storing the tags in the browser probably needs consent (§25 TDDDG), and the privacy policy
  should mention it. Confirm both. Without stored tags the order is simply unknown.

### Channels

A channel has a name, a kind (`AD_PLATFORM`, `CREATOR`, `OTHER`), a list of UTM source values
and a list of discount codes **(agreed)**. A source value or code belongs to one channel.
Mapping happens when reports are read, so adding a source or code later also fixes past
months. Channels are managed from the dashboard; each creator is a channel. None are
pre-seeded **(my call)**.

- An order's channel comes from its discount code snapshot (`orders.discount_code`) or from
  its click. **When both point to channels, the code wins (agreed, D2)**: a buyer who used
  Anna's code is credited to Anna, even if they arrived through a Meta ad.
- Reports say which method credited each order (`CODE` or `CLICK`), so the rule's effect is
  visible. A code shared publicly (a deal site) still credits its creator; the handoff warns.
- Campaigns match between costs and orders ignoring case and surrounding spaces.
- Unpaid traffic carrying the same source lands in that channel; use a different source for
  unpaid links. `medium` and `content` are stored for later queries, not used in reports
  **(my call)**.

## Figures

| Figure | Definition |
|---|---|
| Sales | Sum of `totalAmount` over `ORDER_PAYMENT`, `SHIPPING_REVENUE` and `REFUND_REVERSAL` entries created in the month, excluded orders left out. What customers paid, **including VAT** and shipping, after discounts and refunds. |
| Commission | Sum of `commissionNet` over the same entries. Excludes VAT. Pre-V5 payment rows have none and count as zero, so months involving pre-V5 orders can be off **(my call)**. |
| Other income | Counted amount of non-voided `INCOME` entries. |
| All costs | Counted amount of non-voided `COST` entries, plus expected items, plus Mollie fees. |
| Left over | Commission + other income − all costs. Not accounting or taxable profit. |
| Marketing spend | Counted cost in `ADS` and `CREATORS`, including expected. |
| ROAS on sales / on commission | Sales / marketing spend, commission / marketing spend. Other income never counts. |
| New customers | Buyers whose first non-excluded `ORDER_PAYMENT` falls in the month. A later refund does not remove them **(my call)**. |
| Cost per new customer | Marketing spend / new customers. |
| All costs per ordering customer | All costs / distinct buyers with a non-excluded `ORDER_PAYMENT` in the month **(my call)**. An average, not what any one customer cost. |
| Platform-funded discounts | Sum of `platformDiscountAmount` on orders first paid in the month. **Information only**: it already lowers commission **(my call)**. |

- A ratio with a zero or negative divisor is `null`, shown as "–".
- ROAS on sales compares an amount with VAT to a spend mostly without it. The dashboard labels
  this. In the overview it covers all sales, including sales no ad caused.
- If a finished month has sales and no Mollie fee entered, the response says
  `mollieFeesMissing` and counts zero. The running month never raises the flag.
- **Can still change** **(agreed)**: a month carries `canStillChange` while it is less than
  the return period plus 14 days old, or while any of its orders has an open return or an
  unsettled refund claim. The return period comes from existing configuration, not a new
  constant. Older months can still change after a goodwill return; the handoff says so.

### Business health (agreed, D4)

All four come from the same rows as the overview; none is a new money calculation.

| Figure | Definition | Phase |
|---|---|---|
| Break-even | Fixed monthly costs = the current month's recurring costs (expected or confirmed). Commission needed = fixed costs − recurring other income. Sales needed = commission needed / the month's effective commission rate (commission / sales, or the configured default rate when there are no sales). | 1 |
| Money per order | Average commission per order − average Mollie fee per order (Mollie fees / paid orders), per month. Shows whether small orders lose money. Null while Mollie fees are missing. | 1 |
| Return rate | Refunded amount / gross sales (before refunds) per month. A refund counts in the month it was booked. | 1 (overview), 2 (per channel) |
| Per brand | The overview's sales query grouped by brand: sales, commission, refunds, return rate, orders, per month, current month included, excluded orders left out. | 1 |

The per-brand breakdown fills what the settlement report lacks (running month, month-to-month
trend, return rate, test-order exclusion). The settlement report itself is **not changed**:
it is an accounting document. Test: for a finished month without excluded orders, each
brand's commission equals the settlement report's.

### All-time totals

"How much have I made since the beginning?" One figure set from the start to today.

- It starts at the earliest of: first ledger entry, first non-voided entry's month, first
  recurring cost's first month. With none of these, all amounts are zero and the start is
  `null`.
- Same definitions as the month overview, so for any range it equals the sum of the months.
  Customer counts and ratios are computed over the whole range, not added from months.
- The headline is **left over**, with commission, other income and sales beside it. Sales is
  mostly the brands' money and is never labelled as what Enunas made.
- Pre-V5 `platformFee` is gross and must not be added to `commissionNet`. It is returned
  separately as `legacyCommissionGross`, not part of left over **(my call)**.
- **Unrecovered brand debt** **(agreed)**: the current sum of `brand_economics.outstanding_debt`
  is shown beside the totals and not subtracted. It is money that may or may not come back.
- Costs from the past count only once typed in. The response lists `monthsWithoutCosts` and
  the finished months with `mollieFeesMissing`, so an incomplete total is visible. A month
  with only some costs entered cannot be detected.
- `openPaymentAlerts`: the number of unresolved payment alerts. While it is above zero, sales
  and commission may be too high, because alerts book nothing.

### Detail view

For one month: a row per channel, with campaign rows inside it, plus rows for
**"Unmapped source: x"**, **"Unmapped code: x"** **(my call)** and **"Direct / unknown"**.
Each row has marketing spend, sales, commission, new customers, both ROAS figures and cost
per new customer, plus how many orders were credited by code and by click.

- A sale, including a later refund, belongs to its order's channel. A refund lands in the
  month it was booked, so a row can be negative.
- A new customer belongs to the channel of their first paid non-excluded order.
- Spend or orders without a campaign, or with a campaign only one side knows, still count in
  the channel; campaigns are never guessed.
- **Rule that must be tested:** sales, commission, new customers and marketing spend, summed
  over all rows, equal the overview exactly.

### Customer payback (agreed)

Customers grouped by the month and channel of their first paid non-excluded order.

| Column | Definition |
|---|---|
| Customers | Count in the group. |
| Acquisition cost | That month's marketing spend for that channel / its new customers (the detail view's cost per new customer). |
| Commission to date per customer | All their non-excluded commission so far, any later order included, / customers. |
| Returned to buy again | Share with at least one later paid non-excluded order. |

- Not profit: overhead is not included.
- Younger groups have had less time; each row shows months since its first month.
- "Direct / unknown" groups are shown, with no acquisition cost.

## Backup trail (agreed)

- `GET /admin/business/export?month=YYYY-MM` returns one ZIP (stdlib `java.util.zip`) of CSVs
  for the month: the overview figures, entries (voided included), their change history,
  recurring costs, excluded orders, and attribution rows. All text cells are escaped against
  spreadsheet formulas (`= + - @`).
- Version 1 is a manual monthly download, stored by the owner outside the database provider.
- Owner action, not code: check the database provider's backup settings and retention, and
  test one restore. Not visible from the repository.

## API

Under `/admin/business`:

| Endpoint | Purpose |
|---|---|
| `POST`, `GET`, `PATCH /entries` | Create, list (filter by type, month range, category, supplier, channel, paid privately, include voided), edit. Create/edit responses carry duplicate warnings. |
| `POST /entries/{id}/void` | Void, reason required |
| `GET /entries/{id}/history` | Change rows |
| `GET /entries.csv` | CSV with the same filters, formula-escaped |
| `GET /suppliers` | Used names |
| `POST`, `GET`, `PATCH /recurring-costs` | Manage monthly costs |
| `POST /recurring-costs/{id}/confirm` | Confirm one month |
| `POST`, `GET`, `PATCH /channels` | Channels with their sources and codes. No delete **(my call)**. |
| `POST`, `GET /excluded-orders`, `DELETE /excluded-orders/{orderId}` | Mark and unmark test/internal orders |
| `GET /overview?from=YYYY-MM&to=YYYY-MM` | Per month, at most 24, with costs by category and supplier, `unconfirmed`, expected items, `excludedSales`, `canStillChange` |
| `GET /totals` | All-time totals |
| `GET /attribution?month=YYYY-MM` | Detail view |
| `GET /payback?from=YYYY-MM&to=YYYY-MM` | Customer payback |
| `GET /export?month=YYYY-MM` | Monthly ZIP |

## Testing

Unit tests: the four VAT treatments for cost and income, attribution cleaning, code-versus-
click priority, duplicate warnings, ratio edge cases.

Integration tests (existing Testcontainers setup): rows-equal-overview with a refund in a
later month; all-time totals equalling the summed months; expected, confirm and void; change
history; Berlin month boundaries; excluded orders leaving every figure and appearing in
`excludedSales`; `canStillChange` with an open return; payback with a repeat buyer; an order
with garbage attribution still being created; export ZIP contents; ADMIN-only access.

## Deliverables

Backend, migrations, tests, and `docs/frontend-handoff-business-dashboard.md` covering the
screens, the API, the labels above, UTM capture with consent, how to tag ad and creator links,
how to set up creator codes, and the "spend or charges, never both" rule.

## Phases (agreed, D3)

Order: chargeback fix (own spec) → Phase 1 → Phase 2 → Phase 3. Each phase gets its own plan
and ships on its own.

| Phase | Contents | Usable when |
|---|---|---|
| 1 | Entries (cost and income), VAT, history, recurring costs, excluded orders, overview with per-brand breakdown, break-even, money per order, return rate, all-time totals, brand debt, `canStillChange`, monthly export. | It ships. |
| 2 | Channels, checkout `attribution`, creator codes, detail view, return rate per channel. Needs frontend work (PostHog) and a consent check. | Tagged traffic exists. |
| 3 | Customer payback. | Phase 2 has a few months of data. |

### Context for fresh agents

Each phase is built by fresh implementer subagents that do not see this conversation. Every
phase plan must therefore carry, in its header, the context a task needs, not a pointer to
"the earlier discussion":

- This spec's path and the sections that phase implements.
- Files to read first: `LedgerRepository` (period aggregates), `SettlementAccountingReportService`
  (Berlin→UTC month bounds, Mollie fee input), `OrderStatus.PAID_ORDER_STATUSES`, the
  integration-test base setup, and `backend/CLAUDE.md` (Flyway rules).
- House rules: never edit an applied migration; take the next free `V` number; money is
  `BigDecimal` with scale 2 and HALF_UP; the JVM runs in UTC; reports never write to the
  ledger; no commits by agents (the owner commits); `ponytail` governs solution shape.
- Integration test conventions (profiles `test` + `mock-payments`, Testcontainers, how a
  payment is confirmed deterministically), copied into the plan, not referenced.
- For Phase 2 and 3: what the previous phase actually shipped (tables, endpoints, names), read
  from the code at plan time, since names are left to the builder.

### Final deliverable: frontend rebuild prompt (requested 2026-11-30)

After all phases are done, write one copy-paste prompt for the agent that builds the frontend.
It must work on its own, in the frontend repository, without this conversation or this repo:

- Every screen and flow: payment alerts, entries, recurring costs, excluded orders, overview,
  all-time totals, channels, detail view, payback, export.
- Endpoints with request and response examples, taken from the code as shipped, not from this
  spec.
- The labels, warnings and "–" rules from this spec.
- PostHog UTM capture with consent, and sending `attribution` at checkout.

Write it as `docs/frontend-rebuild-prompt-business-dashboard.md`.

## Left to the builder

Table and class names, DTO shapes, error messages, and how the report queries are split.
