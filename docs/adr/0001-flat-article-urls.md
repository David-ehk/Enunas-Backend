---
status: accepted
---

# Articles live at flat `/blog/{slug}` URLs, and a slug is frozen once published

Articles exist to be found and quoted by search engines and AI answers, so their URLs must never change. We publish every Article at `/blog/{slug}` with no Brand in the path, and lock the slug the first time the Article is published (it stays locked through unpublishing and republishing). The Brand connection reaches readers and crawlers through the breadcrumb, structured data, links in both directions, and the "Stories" section on `/marken/{brandSlug}`.

## Considered Options

- **`/blog/{brand}/{article}`**: rejected. A Guide has no Brand or several, so there is no single Brand to put in the path, and the URL would change whenever the linked Brand or the Brand's slug changes.
- **Editable slugs with redirects**: rejected for now. Redirects need their own storage and upkeep, and every redirect hop weakens the page in search; a frozen slug avoids the problem entirely.

## Consequences

- A typo in a published slug stays. Check the slug before the first publish.
- `/articles/sitemap` is a fixed route, so `sitemap` is a reserved slug.
