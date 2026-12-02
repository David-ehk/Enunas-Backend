# Blog ("Stories & Guides") — Frontend Design Handoff

Companion to the implementation prompt. This one covers **what it should look like and how it
behaves**; the API contract and SEO requirements are in the implementation prompt and in
`docs/superpowers/specs/2026-11-29-brand-stories-blog-design.md`.

Use the existing Enunas design tokens, fonts, buttons and product card. Nothing here introduces a
new visual language. Where this doc says "existing", reuse the storefront component.
UI copy is German (the site uses `/marken/`).

## Goals of the design

1. **Readable first.** Long-form editorial reading, not a shop grid. The text column is the star.
2. **Answer-shaped.** The summary and FAQ are visible, scannable blocks, because AI engines quote them.
3. **Quietly commercial.** Stories link to brands and products without turning into ads.

## Routes and screens

| Route | Screen |
|---|---|
| `/blog` | Article index |
| `/blog/{slug}` | Article page |
| `/marken/{brandSlug}` | Existing brand page + new "Stories" section |
| `/admin/articles`, `/admin/articles/{id}` | Admin list and editor |

## 1. Blog index `/blog`

```
┌──────────────────────────────────────────────┐
│ Blog                                          │  h1
│ Geschichten hinter den Marken und Guides      │  intro, 1 line
│ zu Streetwear.                                │
├──────────────────────────────────────────────┤
│ ┌────────────────────────────┐                │
│ │ [cover 16:9, large]        │  Neueste       │  first article = featured
│ │ Brand · Brand              │                │
│ │ Title (h2)                 │                │
│ │ Summary (2–3 lines)        │                │
│ └────────────────────────────┘                │
│ ┌────────┐ ┌────────┐ ┌────────┐              │  rest: grid
│ │ cover  │ │ cover  │ │ cover  │              │  3 cols desktop
│ │ Title  │ │ Title  │ │ Title  │              │  2 tablet, 1 phone
│ │ summary│ │ summary│ │ summary│              │
│ │ Datum  │ │ Datum  │ │ Datum  │              │
│ └────────┘ └────────┘ └────────┘              │
│            « 1 2 3 »                          │  numbered pagination, real links
└──────────────────────────────────────────────┘
```

- **Card:** cover (16:9, `object-fit: cover`, lazy except the first row), brand names as small
  text links above the title (max 2, then "+N"), title, summary clamped to 3 lines, published date.
  The whole card is one link to `/blog/{slug}`; brand names are separate links, so they sit above
  the stretched link.
- Pagination uses real `<a href="/blog?page=2">` links (crawlable), not infinite scroll.
- **No cover:** show a neutral tile using the brand logo or the wordmark on the surface colour.
  Never leave a gap.
- **Empty state** (no articles yet): short text "Bald gibt es hier die ersten Geschichten." and
  a link to the shop. The page still returns 200.

## 2. Article page `/blog/{slug}`

```
 Home › Blog › [Brand] › Title                    breadcrumb (visible, matches JSON-LD)

 Title (h1)
 Summary — 1–2 sentences, larger text          ← visibly set apart (lead paragraph)
 Von Enunas Redaktion · 12. Dez 2026 · Aktualisiert 3. Jan 2027

 ┌──────────────────────────────────────────┐
 │ cover image (full column width, 16:9)    │
 └──────────────────────────────────────────┘
 cover alt text is the caption fallback

 Body (Markdown), single column, ~70 characters wide
   ## Question-style heading
   paragraph…
   > pull quote
   ![inline image] + caption from alt text
   links

 ── Häufige Fragen ─────────────────────────
 ▸ Question 1                                 FAQ: visible, expandable
   Answer 1                                   (all answers in the HTML, expanded by default
 ▸ Question 2                                  on print; collapsed UI must still be in the DOM)
   Answer 2

 ── Über die Marke(n) ──────────────────────
 [logo] Brand name           Website ↗  Instagram ↗  TikTok ↗
 (one row per brand; name links to /marken/{slug})

 ── Passend zur Geschichte ─────────────────
 [product card] [product card] [product card] [product card]   existing card, 4 → 2 → 1 cols
```

- **Reading column:** max ~680px (about 65–75 characters). Body text slightly larger than UI text
  (18px desktop, 17px phone), line height ~1.65. Generous space above `h2`.
- **Summary** is the lead paragraph: bigger and calmer than body text, no box, no icon.
- **Markdown styling:** `h2` and `h3` (no `h1` in the body), lists, blockquote as pull quote (accent
  rule on the left, larger text), inline images full column width with rounded corners and a
  caption taken from alt text, links underlined with the existing link colour, code blocks unlikely
  (basic style is enough). Tables: horizontally scrollable on phones.
- **External links** get a small ↗ indicator. They stay followed (`rel="noopener"`, no `nofollow`).
- **FAQ:** the existing disclosure/accordion pattern. Collapsed by default is fine, but **every
  answer must be in the DOM** (use `<details>` or equivalent, not conditionally rendered content).
- **Brand block:** logo (or initials tile if missing), name, social links as text links with icons.
  Hide a link whose field is empty; hide the whole block if the article has no visible brand.
- **Products block:** heading "Passend zur Geschichte" (hidden when there are none). Use the
  existing product card unchanged; do not show prices in a different style than the shop.
- **Share / back:** a "Zurück zum Blog" link at the end. Sharing buttons are out of scope.
- **Dates:** show as `12. Dezember 2026` in a `<time datetime="…Z">`. Show "Aktualisiert" only if
  `updatedAt` is more than a day after `publishedAt`.

## 3. Brand page — "Stories" section

On `/marken/{brandSlug}`, below the brand header and products, add **"Geschichten von {Marke}"**:
up to 3 cards (same article card, compact) + "Alle Geschichten" link to
`/blog?brand={slug}` if you add that filter view, otherwise omit the link. Hide the section if the
list is empty.

## 4. Admin

Use the existing admin layout and table styles.

**List `/admin/articles`:** table with Title, Status badge (Entwurf grey, Veröffentlicht green),
Last updated, row click opens the editor. "Neuer Artikel" button top right. Sorted by last updated.

**Editor `/admin/articles/{id}`:** two columns on desktop, stacked on small screens.

```
┌───────────────────────────────┬──────────────────────┐
│ Titel                         │ Status: Entwurf      │
│ Slug (locked once published)  │ [Als Entwurf speichern]
│ Zusammenfassung  (142/500)    │ [Veröffentlichen]    │
│ Markdown | Vorschau (tabs)    │ [Zurückziehen]       │
│ ┌───────────────────────────┐ │ ──────────────────── │
│ │ textarea / live preview   │ │ Titelbild            │
│ └───────────────────────────┘ │  [upload] + Alt-Text │
│ [Bild einfügen]               │ SEO                  │
│ FAQ                           │  Meta-Titel (≤70)    │
│  Frage / Antwort  ↑ ↓ ✕       │  Meta-Beschr. (≤160) │
│  [+ Frage hinzufügen]         │ Autor                │
│                               │ Marken (Mehrfach)    │
│                               │ Produkte (Auswahl)   │
└───────────────────────────────┴──────────────────────┘
```

- **Preview tab** uses the exact public renderer and typography, so what the admin sees is what ships.
- **Slug:** editable while never published; afterwards read-only with a one-line explanation
  ("Die URL ist nach der Veröffentlichung fixiert.").
- **Counters** on summary, meta title and meta description (turn red at the limit).
- **Publish** is disabled until title, summary and body are filled; the tooltip says what is missing.
  Surface the server message if publishing still fails.
- **Image insert:** file picker → upload progress → confirm → inserts `![Alt](url)` at the
  cursor. Ask for alt text (required for inline images). Show an inline error if the upload or
  confirm step fails; a failed confirm means the image would vanish after 24h, so never insert the
  Markdown unless confirm succeeded.
- **Unsaved changes:** warn before leaving; save errors (409 slug taken, 400 unknown brand) show next
  to the field they refer to.
- **Delete:** confirmation dialog naming the article; only for admins.
- **Cover on every save:** the save request is a full replace. Always send the current
  `coverStorageKey` back, or the cover is removed and deleted from S3 for good. Clearing it must be an
  explicit "Titelbild entfernen" action.

## States to design

| Screen | Loading | Empty | Error |
|---|---|---|---|
| Index | skeleton cards | "Bald gibt es hier…" | retry message, still 200 shell |
| Article | SSR, no spinner | n/a | real 404 page with link back to `/blog` |
| Brand stories | none (SSR) | section hidden | section hidden |
| Admin list | skeleton rows | "Noch keine Artikel" + button | inline retry |
| Admin editor | skeleton | n/a | field errors + toast |

## Responsive and accessibility

- Mobile first. Gutter 16px; reading column full width on phones; product cards 1 column (or a
  horizontal scroll row with snap if the shop already does that).
- One `h1` per page. Breadcrumb as `<nav aria-label="Brotkrumen">`, current page `aria-current`.
- Images always have alt text (cover uses `coverAlt`; fall back to the title).
- Colour contrast at least WCAG AA for body text, links and the ↗ indicators. Focus styles visible
  on cards, links and FAQ toggles. Respect `prefers-reduced-motion` and dark mode if the shop has it.
- Cover images: reserve space (aspect-ratio) to avoid layout shift. The first image above the fold
  gets `fetchpriority="high"`, the rest lazy.

## Not in scope

Comments, likes, share buttons, newsletter sign-up, tags/categories, related-articles algorithm,
search, table of contents (can be added later from the `h2`s).

## Open design questions for the designer

1. Does the shop already have a serif or editorial font pairing, or should articles use the UI font?
2. Featured first article on the index, or a uniform grid?
3. Should the brand block sit before the FAQ or after it? (Default above: after.)
