# Task: Blog ("Stories & Guides") for Enunas, built for SEO and AI-search visibility

The backend is finished and deployed. Build the storefront and the admin UI against it.
The visual design is described in the separate design handoff ("Blog — Frontend Design Handoff");
follow it for layout, components and states.

**Why this exists:** Enunas should be cited by AI search (ChatGPT, Perplexity, Google AI Overviews)
and rank in Google. Crawlers and LLMs must get the full content in the initial HTML, so use server
rendering (SSR/SSG/ISR) for every public blog page. No client-only fetching for content.

## Public API (no auth)

Timestamps are ISO strings **without a zone and are UTC**. Append `Z` before using them in JSON-LD,
`<time datetime>` or `sitemap.xml`.

- `GET /articles?brandSlug=&page=0&size=12`: a Spring `Page` (`content`, `totalPages`, `totalElements`, `number`, `size`). Size is capped at 50.
  Items: `{slug, title, summary, coverUrl, coverAlt, publishedAt, updatedAt, brands:[{name, slug}]}`.
  An unknown or inactive `brandSlug` returns an empty page, not an error.
- `GET /articles/{slug}`: 404 means not published or not found. Fields:
  `slug, title, summary, bodyMarkdown, coverUrl, coverAlt, metaTitle, metaDescription, authorName,
  publishedAt, updatedAt, faqs:[{question, answer}],
  brands:[{name, slug, logoUrl, websiteUrl, instagramHandle, tiktokHandle}], productIds:[...]`.
  `productIds` are already filtered to visible products and in display order. Load the cards
  through the existing product endpoints, the way the curation rails do.
- `GET /articles/sitemap` returns `[{slug, updatedAt}]` for every published article.

## Routes (decided, do not change)

- `/blog`: article list with real `<a>` pagination links.
- `/blog/{slug}`: **flat, no brand in the path.** A published URL never changes; the backend
  enforces this (see ADR 0001). Brand context goes into breadcrumbs, schema markup and links.
- On the existing brand page `/marken/{brandSlug}`, add a "Stories" section from
  `GET /articles?brandSlug={slug}&size=3`. Hide it if empty.

## Article page `/blog/{slug}`

- `<h1>` title, then the **summary visibly** as the lead paragraph (AI engines quote it), the cover,
  the byline with `authorName` and `<time>` of the published date, plus "Aktualisiert" if `updatedAt`
  is more than a day later.
- Body: render `bodyMarkdown` with **raw HTML disabled** (XSS). Headings, lists, blockquotes, images
  and links are enough. External links keep `rel="noopener"` and stay **followed** (the backlink to
  partner brands is intentional). Inline images lazy-loaded.
- **FAQ rendered visibly** (not only in JSON-LD). Collapsible is fine, but every answer must be in the
  DOM (`<details>` or similar).
- "Über die Marke(n)": logo, name linking to `/marken/{slug}`, website / Instagram / TikTok links
  (hide empty ones, hide the block when there are no brands).
- "Passend zur Geschichte": existing product cards from `productIds`, in that order (hide if empty).
- Metadata: `<title>` = `metaTitle || title`, description = `metaDescription || summary`,
  canonical `https://enunas.com/blog/{slug}`, Open Graph + Twitter tags (image = cover).
  Unknown slug renders a real 404 status.

## JSON-LD (inline `<script type="application/ld+json">` in the SSR HTML)

- `Article`: headline, description (summary), image, datePublished, dateModified, author (from
  `authorName`), publisher (Enunas with logo), `mainEntityOfPage`, and `about`/`mentions` = linked
  brands as `Brand`/`Organization` with `url` and `sameAs` [websiteUrl, Instagram URL, TikTok URL].
- `FAQPage` from `faqs` (omit when empty).
- `BreadcrumbList`: Home › Blog › Article (insert the brand when there is exactly one).

## SEO plumbing

- Add `/blog` and every entry of `/articles/sitemap` to `sitemap.xml` (`lastmod` = `updatedAt` + `Z`).
- `robots.txt` allows `/blog` and AI crawlers (GPTBot, PerplexityBot, ClaudeBot, Google-Extended).
- Revalidate (ISR) every few minutes so edits and unpublishing show up quickly.

## Admin UI (ROLE_ADMIN, JWT, existing admin area)

Endpoints under `/admin/articles`:

- `GET /`: all articles incl. drafts, newest change first (full objects; show title, status, updatedAt).
- `GET /{id}`, `POST /` (body `{title, ...}` creates a DRAFT, returns 201 with the article incl. `id`),
  `PUT /{id}`, `DELETE /{id}` (204), `POST /{id}/publish`, `POST /{id}/unpublish`.
- Article fields returned: `id, slug, title, summary, bodyMarkdown, coverStorageKey, coverUrl, coverAlt,
  metaTitle, metaDescription, authorName, status (DRAFT|PUBLISHED), firstPublishedAt, publishedAt,
  updatedAt, createdAt, faqs, brandIds, productIds`.
- PUT/POST body: `{slug?, title*, summary, bodyMarkdown, coverStorageKey, coverAlt, metaTitle (≤70),
  metaDescription (≤160), authorName, faqs:[{question*, answer*}], brandIds:[], productIds:[]}`.
  Order of `faqs`, `brandIds` and `productIds` is kept; duplicates are dropped.
- **PUT is a full replace.** Send every field back on every save. In particular, **leaving out
  `coverStorageKey` removes the cover and deletes the image for good**. Removing a cover must be an
  explicit action.
- **Slug rules:** omitted or blank slug = keep the current one (on create: generated from the title).
  A custom slug must be lowercase letters, digits and hyphens, no hyphen at the start or end, max 160
  characters. `sitemap` is reserved. Once `firstPublishedAt` is set, the slug can no longer change:
  show it read-only.
- Errors: 400 for validation, unknown brand/product id, a `null` entry in a list, or publishing without
  title + summary + body (the message lists what is missing). 409 for a taken slug or changing a
  locked slug. 404 for unknown articles.

Build:
1. **List page** with status badges (Entwurf / Veröffentlicht) and a "Neuer Artikel" button.
2. **Editor:** title, slug, summary with counter (aim for 1–2 sentences, max 500), Markdown textarea with
   a **live preview using the same renderer as the public page**, cover upload + alt text, SEO fields
   with counters, author, FAQ repeater (add / remove / reorder), brand multi-select, product picker.
3. **Speichern / Veröffentlichen / Zurückziehen / Löschen.** Create the draft first: uploads need the
   article id.

### Image upload

1. `POST /admin/articles/{id}/media/upload-url` with `{kind: "COVER"|"IMAGE", contentType, contentLength}`
   returns `{key, uploadUrl, expiresAt, requiredHeaders}`. Types: image/jpeg, image/png, image/webp; max 10 MB.
2. `PUT` the file to `uploadUrl` and send **every** header from `requiredHeaders` exactly, or S3 answers 403.
3. **Cover:** put `key` into `coverStorageKey` and save the article with PUT (that confirms it).
4. **Inline image:** `POST /admin/articles/{id}/media/confirm` with `{key}` returns `{key, url}`. Only
   after that succeeds, insert `![alt text](url)` at the cursor. Unconfirmed uploads are discarded.

## Editor helper text

Lead with the direct answer. Use question-shaped H2 headings. Name concrete facts (city, founding
year, materials, price range). Keep FAQ answers to 1–3 sentences.

## Acceptance

- `view-source` of a published article contains the full text, the FAQ and the JSON-LD.
- A draft or unpublished slug returns a real 404 status.
- The sitemap lists every published article.
- Lighthouse SEO ≥ 95 on `/blog/{slug}`.
