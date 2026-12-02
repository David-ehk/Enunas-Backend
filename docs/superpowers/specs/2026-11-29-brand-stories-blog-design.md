# Brand Stories & Guides (Blog) — Design

Status: draft for approval · 2026-11-29

## Intent

Get Enunas cited by AI search (ChatGPT, Perplexity, Google AI Overviews) and ranked in Google
when people ask about streetwear. That needs crawlable, answer-shaped, well-linked content on
our own domain. Two kinds of articles, one model:

- **Brand stories**: depth on one brand (origin, philosophy, how they make things).
- **Guides**: general streetwear questions ("best independent streetwear brands from Germany",
  "how should an oversized hoodie fit"), mentioning several brands or none.

Only admins write. Brands and customers never author content.

## Goals

- Admin can create, edit, publish and unpublish articles. Articles have a Markdown body, a cover
  image, inline images and an FAQ section.
- An article links to 0..n brands and 0..n products. Brand pages can list "their" articles.
- Public API serves everything the frontend needs for server-rendered pages with `Article`,
  `FAQPage` and `BreadcrumbList` JSON-LD: summary, dates, author, FAQ pairs, linked brands with
  their external links (website, Instagram, TikTok).
- A sitemap feed of every published article with its last-modified time.
- Article images live in their own S3 bucket.

## Non-goals (v1)

- Block/visual editor, product cards embedded mid-text (Markdown links cover it).
- Categories/tags, comments, likes, search, related-article algorithms.
- Brand-authored articles or a brand approval workflow.
- Scheduled publishing, revision history, multiple languages.
- Rendering HTML or JSON-LD in the backend. The backend serves data; the frontend renders.

## Anti-goals

- Public URLs that break. A published article's URL must never change (lost ranking, dead
  links in AI answers).
- Raw HTML from the body reaching the page (XSS). Admin-only authoring doesn't make this OK.
- Leaking drafts, inactive brands or non-public products through the public API.

## Approaches considered

| | Approach | Trade-off |
|---|---|---|
| **A (picked)** | One `Article` entity in our DB, Markdown body, FAQ child table, link tables to brands/products | Admin writes Markdown (no WYSIWYG). Smallest build; reuses slug, admin-controller, S3 presign and Flyway patterns. |
| B | JSON content blocks (text/image/quote/product/FAQ) | Richer layouts, ~2× work on both sides (per-block validation, editor, renderer). A can grow into it later. |
| C | Headless CMS (Sanity/Strapi/Contentful) | Best editor, but another service and login, content outside our DB, awkward brand/product linking. Against MVP focus. |

The user picked A.

## Frontend route (decided: flat)

**`/blog/{slug}`**, not `/blog/{brand}/{article-title}`.

Why: a guide has no brand or several, so there's no single brand segment to put in the path. A
brand-nested URL would also change whenever the brand link or brand slug changes, which breaks
the "URLs never change" anti-goal. The brand context still reaches crawlers through the
breadcrumb (`Blog › Brand › Article`), the JSON-LD `about`/`mentions`, and links both ways.

Brand-related listings live on the existing brand page `/marken/{brandSlug}` (section "Stories"),
fed by `GET /articles?brandSlug=…`. The blog index `/blog` lists all articles.

Slug: generated from the title with `SlugUtil`, editable while DRAFT, **locked once first
published** (stays locked through unpublish/republish). Unique across all articles.

## Data model (new migration V45)

```
articles
  id                 BIGSERIAL PK
  slug               VARCHAR(160) NOT NULL UNIQUE
  title              VARCHAR(200) NOT NULL
  summary            VARCHAR(500) NOT NULL   -- 1–2 sentence direct answer shown at top; also meta-description fallback
  body_markdown      TEXT NOT NULL
  cover_storage_key  VARCHAR(512)            -- articles/{id}/cover/...
  cover_alt          VARCHAR(300)
  meta_title         VARCHAR(70)             -- optional; fallback title
  meta_description   VARCHAR(160)            -- optional; fallback summary
  author_name        VARCHAR(120) NOT NULL DEFAULT 'Enunas Redaktion'
  status             VARCHAR(20)  NOT NULL   -- DRAFT | PUBLISHED
  first_published_at TIMESTAMP               -- set once, never cleared; also the slug lock
  published_at       TIMESTAMP               -- current publish time shown as datePublished
  updated_at         TIMESTAMP NOT NULL      -- dateModified; bumped on every content edit
  created_at         TIMESTAMP NOT NULL

article_faqs                                 -- PK(article_id, position)
  article_id  BIGINT NOT NULL REFERENCES articles(id) ON DELETE CASCADE
  position    INT NOT NULL
  question    VARCHAR(300) NOT NULL
  answer      TEXT NOT NULL                  -- plain text, short (FAQPage wants concise answers)

article_brands    (article_id, position, brand_partner_id)  PK(article_id, position), UNIQUE(article_id, brand_partner_id)
article_products  (article_id, position, product_id)        PK(article_id, position), UNIQUE(article_id, product_id)
  -- both FK ON DELETE CASCADE, plus an index on the non-leading FK column
```

Timestamps are UTC, per the project clock convention.

## Images: new bucket

- New `MediaPurpose.Scope.ARTICLE("articles/")`, bucket from `S3_BUCKET_ARTICLES`
  (`enunas.media.buckets.article`). Fail-fast at startup like the other two buckets. Public-read
  bucket policy plus the same 24h pending-tag lifecycle rule. Document it in
  `docs/aws-media-setup.md`, add the env var to `backend/CLAUDE.md`, `deploy.yml` and the
  `.env` template.
- Purposes: `ARTICLE_COVER` (`articles/%d/cover/`, 10 MB) and `ARTICLE_IMAGE`
  (`articles/%d/images/`, 10 MB), image types jpeg/png/webp. `MediaPurposeTest` covers the
  scope-root invariant.
- Uploads need the article id, so the admin creates the draft before uploading.
- **Inline images must be confirmed.** Presigned objects carry the pending tag and the lifecycle
  rule deletes them after 24h. Flow: presign → browser PUT → confirm endpoint
  (`verifyUploaded`, clears tag) → returns the public URL, which the admin pastes into the
  Markdown as `![alt](url)`. The cover is confirmed by saving `coverStorageKey` on the article,
  the same way brand hero works.
- Deleting an article deletes its cover from S3. Inline images are left in place (we don't track
  them); acceptable orphan cost for v1.

## API

### Public (GET, `permitAll`, add `/articles/**` to `MicroCacheFilter.PATHS`)

- `GET /articles?brandSlug=&page=&size=` returns published articles, newest `published_at` first,
  as cards: slug, title, summary, coverUrl, coverAlt, publishedAt, updatedAt, brand names/slugs.
  `brandSlug` filters to articles linked to that brand.
- `GET /articles/{slug}` returns the full published article: card fields + bodyMarkdown, metaTitle,
  metaDescription, authorName, faqs[{question, answer}], brands[{name, slug, logoUrl,
  websiteUrl, instagramHandle, tiktokHandle}], productIds (ordered, storefront-visible only; the
  frontend fetches cards via the existing product endpoints, like the curation rail).
  404 if not published.
- `GET /articles/sitemap` returns `[{slug, updatedAt}]` for all published articles.

Visibility filters on public reads:
- Linked brands appear only if `ACTIVE` (same gate as the public brand profile). An article whose
  brands are all inactive is still served; it just lists no brands.
- Linked products appear only if publicly visible by the same rule the product endpoints use.

### Admin (`/admin/articles`, ROLE_ADMIN)

- `GET /admin/articles` lists all incl. drafts (id, slug, title, status, updatedAt).
- `GET /admin/articles/{id}` returns everything, incl. brandIds and productIds.
- `POST /admin/articles` creates a DRAFT from `{title, …}`. The slug is auto-generated unless given.
- `PUT /admin/articles/{id}` replaces the whole article, incl. faqs, brandIds and productIds
  (ordered). Rejects a slug change after first publish (409). Rejects unknown brand/product ids
  (400). Bumps `updated_at`.
- `POST /admin/articles/{id}/publish` requires a non-blank title, summary and body. Sets
  `published_at`, and `first_published_at` if null.
- `POST /admin/articles/{id}/unpublish` sets the status back to DRAFT. The public endpoint returns 404.
  **PUT is a full replace:** leaving `coverStorageKey` out removes the cover and deletes it from S3
  (after commit), so the admin UI must always send the current key back. An omitted or blank `slug`
  means "keep the current one".
- `DELETE /admin/articles/{id}`
- `POST /admin/articles/{id}/media/upload-url` `{kind: COVER|IMAGE, contentType, contentLength}`
- `POST /admin/articles/{id}/media/confirm` `{key}` returns `{key, url}` (IMAGE only; cover goes via PUT)

## Frontend contract (not built here, but the backend shape assumes it)

- SSR/SSG for `/blog` and `/blog/{slug}`. Content must be in the initial HTML for crawlers.
- Render Markdown with **raw HTML disabled**. External links get `rel="noopener"` (keep them
  followed: the backlink to partner brands is intentional).
- JSON-LD: `Article` (headline, description=summary, image, datePublished, dateModified, author,
  publisher=Enunas, `about`/`mentions` = linked brands as `Brand`/`Organization` with `sameAs`
  website/Instagram/TikTok), `FAQPage` from faqs, `BreadcrumbList`.
- Add article URLs to `sitemap.xml` from `/articles/sitemap`.
- Summary rendered visibly at the top. FAQ rendered visibly, not just in JSON-LD.
- Brand page `/marken/{slug}` shows a "Stories" section from `GET /articles?brandSlug=`.
- Admin UI: list, edit form with Markdown textarea + preview, FAQ repeater, brand/product
  pickers, image upload that inserts the Markdown snippet.

## Content guidance (for whoever writes)

Not code, but the main factor in whether AEO works: lead with the direct answer, use
question-shaped H2s, name concrete facts (city, founding year, materials, price range), and
keep FAQ answers to 1–3 sentences.

## Left to the builder

- Package layout (`article/` package following `storefront/`), DTO names, pagination defaults.
- Exact query for "publicly visible product" (reuse the existing repository predicate).
- Markdown length limits beyond the column types.
- Test split: integration tests per `reference_integration_test_infra` for the public visibility
  rules, slug lock, publish validation, and the confirm flow (mocked S3).
