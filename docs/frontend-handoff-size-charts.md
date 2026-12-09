# Frontend handoff: size charts and AI pre-fill

JSON is camelCase. Errors keep the usual shape `{timestamp, status, error, code?, message, path}`.

## Enums

| Name | Values |
|---|---|
| chart `gender` | `MEN`, `WOMEN`, `UNISEX` |
| `kind` / product `garmentKind` | `TOP`, `BOTTOM` |
| `measurementType` | `BODY` (wearer's measurements, default), `GARMENT` (the piece itself) |
| product `fit` | `SLIM`, `REGULAR` (default), `OVERSIZED` |
| draft `confidence` | `high`, `medium`, `low` |

## Size charts (role BRAND_PARTNER, own charts only)

| Method | Path | Body | Response |
|---|---|---|---|
| GET | `/brandpartner/size-charts` | | list of charts |
| GET | `/brandpartner/size-charts/{id}` | | chart |
| POST | `/brandpartner/size-charts` | chart request | chart (200) |
| PUT | `/brandpartner/size-charts/{id}` | chart request, replaces everything | chart |
| DELETE | `/brandpartner/size-charts/{id}` | | 204 |
| GET | `/admin/size-charts?brandId=&page=&size=50` (ADMIN) | | page of charts |

Request: `{name, gender, kind, measurementType?, isDefault?, rows[]}`. Response adds `id`, `brandId`.
Row: `{size, position, chestMin, chestMax, waistMin, waistMax, hipsMin, hipsMax, shoulders, sleeve, inseam}`, cm.

- 1 to 15 rows, `size` required, unique (case-insensitive), max 20 characters.
- Values 20 to 250; min <= max. TOP needs chest on every row, BOTTOM needs waist.
- `position` is assigned from the order you send (0, 1, 2…); a sent value is ignored.
- `isDefault: true` replaces the previous default for the same gender and kind. On PUT, omitting it means false.

## Products

`POST /products/create` and `PUT /products/update/{id}` accept `sizeChartId`, `garmentKind`, `fit`.
Update also accepts `clearSizeChart: true` to detach (a missing `sizeChartId` means "unchanged").

Product responses carry `garmentKind`, `fit`, `sizeChartId`, `sizeChart`:

- `sizeChartId`: only the chart attached to this product.
- `sizeChart`: the chart that applies (attached, else brand default, else men's default for unisex).
  Filled on `/products/{id}`, `/sku/{sku}`, `/slug/{slug}`, create and update. **Null in lists.**
- `sizeChart: null` on a detail page: use the built-in generic chart.

## AI pre-fill (role BRAND_PARTNER). Nothing is saved.

### Size guide → draft
`POST /brandpartner/size-charts/extract`, either multipart (`file`: PNG/JPG/WebP/PDF up to 10 MB, or
`text`) or JSON `{text}` (max 20 000 characters). Send exactly one.

Response: `{name, gender, kind, measurementType, rows[], warnings[], confidence}`. `name`, `gender`
and `kind` can be null. Show the warnings, let the brand correct the draft, then POST it as a chart.
Takes up to 60 s: show a spinner. 20 per brand per day.

### Product name and description type-ahead
`POST /brandpartner/product-suggestions`
`{query (3-200 chars), category?, gender?, language? "de"|"en" (default de)}`
→ `{suggestions: [{name, description}]}` (0 to 3).

Use it like address autocomplete, with these two differences because every call costs money:

- Call only after the brand **stops typing for about 800 ms** and has at least 3 characters.
  Never one call per keystroke. Cancel or ignore a stale response when the text changed.
- 200 per brand per day. Answers take a few seconds, not milliseconds.

Picking a suggestion fills the name and description fields, which stay editable.

## Errors

| Status | `code` | When |
|---|---|---|
| 400 | | invalid chart or input; foreign or unknown `sizeChartId`; wrong file type or too large |
| 403 | | not a brand partner |
| 404 | | chart does not exist or belongs to another brand |
| 409 | `SIZE_CHART_IN_USE` | delete while products use it (message holds the count) |
| 422 | `SIZE_CHART_DRAFT_INVALID` | the AI result breaks the chart rules (message lists why) |
| 429 | `AI_DAILY_LIMIT` | daily limit reached |
| 502 | | AI provider failed or is not configured |
| 504 | | AI took too long |
