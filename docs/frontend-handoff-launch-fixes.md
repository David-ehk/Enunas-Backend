# Frontend handoff: launch fixes (2026-12-13)

Repo: `C:\dev\enunas` (Next.js). Backend spec: `docs/superpowers/specs/2026-12-13-launch-blockers-design.md`.
No backend change is needed for anything here.

**Uncommitted work from another session is in the frontend tree** (`ProductDetails.tsx`,
`Settings.tsx`, `lib/shippingNote.ts`, `lib/productEdit.ts`, `types/api.ts`, admin `Products.tsx`).
Do not touch, format, stage or revert those files. Nothing below needs them.

Already done, no work: product page legal info (ISS-0044: shipping cost, delivery time, seller,
30-day note; `originalPrice` from the backend is already the 30-day lowest price, PAngV §11),
product safety flow (ISS-0043). The warranty notice waits for the official template (ISS-0026).

---

## 1. Hide the newsletter forms (ISS-0002)

**Why:** both forms answer "Danke" but throw the address away, and the privacy policy promises a
double opt-in that does not exist. Pretending to subscribe people is misleading, and the policy
text is untrue. The real newsletter (Resend) comes later.

- **Homepage** `app/(root)/page.tsx` line ~86: stop rendering `<Subscribe />`. Keep the
  component file: `blockedAutoplay.test.tsx` and `homepageVideos.test.tsx` import it directly
  and must keep passing. Check that the homepage layout has no gap or broken grid where the
  section was.
- **`/drop`** `app/(root)/drop/components/ComingSoonNewsletter.tsx`: the page *is* this
  component. Keep the coming-soon page (video, headline), but remove the form, its
  success/error states and the "subscribe" copy. If a line is needed, use a neutral one such
  as "Bald verfügbar." with no promise of notification.
- **Privacy policy** `app/(root)/(footer)/datenschutzerklaerung/page.tsx`, section `n` / `05`:
  replace both paragraphs with one true sentence: "Derzeit versenden wir keinen Newsletter. Bevor
  wir einen anbieten, ergänzen wir diese Erklärung." Keep the id and number so later sections
  keep their numbers. (Builder's call: if the section list renders numbers from position
  rather than `num`, removing the section is fine too.)
- **Tests:** a test that the homepage no longer renders a newsletter form (no
  `input[type=email]` with the newsletter label), and that `/drop` renders no form.

## 2. Remove fake data from the admin settlements screen

File: `app/(dashboard)/dashboard/admin/_components/Settlements.tsx`.

**Why:** the screen seeds fake brands and amounts into `localStorage` (`SEED_OPEN`,
`SEED_SETTLED`, `TREND_DATA`, version gate `SEED_VERSION='v3'`). It shows them whenever the
backend returns an empty list *or fails*, and lets you "settle" a fake row locally. Once
real brands exist, that is how fake figures end up in lexoffice. Backend:
`GET /admin/settlements?period=` lists unsettled rows. `POST /admin/settlements/{brandId}/{period}`
settles a row (closed periods only, once, 422 or 409 otherwise). There is **no** endpoint that
lists settled rows.

Do:
- Delete `SEED_OPEN`, `SEED_SETTLED`, `TREND_DATA`, the seed `useEffect`, `SEED_VERSION`,
  `LS_TREND_KEY`, `LS_VER_KEY`, `LS_OPEN_KEY`, `getMockRows`'s open-rows use, the `usingMock`
  state, its banner and the "settled locally (Vorschaudaten)" branch in `handleMarkSettled`.
- **Open tab:** backend rows only. Empty list → the existing empty state. Error → an error
  message with retry; never fall back to stored data.
- **Commission trend chart:** it only ever showed `TREND_DATA`. Remove the chart and its
  toggle (no backend source exists). Do not invent data.
- **Settled tab ("Abgerechnet"):** with no backend listing, keep the local archive of **real**
  settles only (`persistSettled` after a successful POST) and show a small note: "Nur in diesem
  Browser gespeichert. Maßgeblich ist lexoffice." On first load, clear the old seeded keys
  once (`enunas_admin_settlements_open`, `_settled`, `_trend`, `_ver`), so the seeds in existing
  browsers disappear. The settled archive may have held seeds too, and real settles can't exist
  yet, so clearing it is safe.
- Keep the KPI strip only where it is computed from backend rows or
  `settlementApi.getDashboard()`. Remove any KPI that is computed from seeds.
- **Tests:** backend empty → empty state, no seeded brand names; backend error → error state,
  no rows; a successful settle → the row leaves the open tab and appears in settled.

Follow-up (not now): a backend `GET /admin/settlements/settled?period=` from `SettlementRun`
would replace the browser archive. File it as an issue.

## Done when
`npm run build` passes, the full test suite passes (exclude copies under `.claude/`), and the
three screens look right in a browser: homepage, `/drop`, admin → Abrechnung.
