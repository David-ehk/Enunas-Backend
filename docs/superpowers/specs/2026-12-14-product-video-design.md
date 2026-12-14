# Product video (design, draft for approval)

Status: **draft.** Everything marked "(my call)" has not been decided by you.

## Intent
A brand can show a product in motion (fit, fabric, drape). Shoppers see it in the product page
gallery. The reason behind the wish was not discussed; this assumes it is about helping shoppers
judge the garment (my call).

## Goals
- A brand uploads one short video per product and can remove or replace it.
- The product page shows it as part of the gallery, without slowing the page for those who don't play it.

## Non-goals (my call)
- Videos in product cards, lists, cart or emails.
- A video per colour.
- Editing, trimming, compressing or converting on the server.
- Several videos per product, sorting them.

## Anti-goals
- A heavy file that loads by itself on a phone.
- A video that autoplays with sound.

## Today
- Backend (`media/`): `POST /products/{id}/media/upload-url` with
  `{purpose: PRODUCT_VIDEO | VIDEO_THUMB, contentType, contentLength}`, then
  `POST /products/{id}/media/videos` with `{storageKey, title?, thumbnailStorageKey?}`, plus
  `GET` and `DELETE /videos/{videoId}`. MP4 or WebM up to 200 MB, poster image up to 2 MB.
  No limit on the number of videos.
- `ProductResponseDto` already returns `videos: [{id, videoUrl, title, thumbnailUrl, createdAt}]`.
- Frontend: no upload. `app/(root)/bekleidung/[brand]/[slug]/page.tsx` sets `videos: []`.
- Video and poster are not re-encoded, and there is no CDN: every play is paid S3 traffic.

## Approaches
1. **One short video, uploaded as is, size-limited (recommended).** Little work. Quality and
   format depend on the brand's export. iPhone `.mov` files are rejected.
2. **Server converts and compresses.** Accepts any phone video and keeps files small, but needs
   a transcoding service (e.g. AWS MediaConvert), more cost and a processing state. Too much
   before there are brands using video.
3. **Link to YouTube or Vimeo.** No storage cost, but third-party player, consent banner and a
   foreign look. Works against the cookieless setup.

Picked: 1 (my call).

## Design

### Backend (small)
- Lower `PRODUCT_VIDEO` to **30 MB** (my call).
- `addVideo` refuses a second video for the same product with 409 and a German message.
  Replace = delete, then add.
- No migration, no new endpoint.

### Brand upload (vendor product form and edit panel, next to the images)
- One slot "Produktvideo (optional)". Accept MP4 and WebM, max 30 MB; hint: "kurz (ca. 15 s),
  Hochformat". Show a clear German error for `.mov` and oversize files.
- The poster is made in the browser from a frame of the video (canvas, WebP) and uploaded as
  `VIDEO_THUMB`, so the brand does nothing extra (my call). If the browser cannot read a frame,
  save without a poster.
- Order: presign, PUT to S3, `POST /videos`. Show progress or a busy state; a failed step leaves
  the product unchanged.
- Remove button with a confirmation.

### Product page
- The video is the **second** gallery item, after the main photo (my call), with a play icon on
  its thumbnail.
- `<video controls playsInline preload="none" poster=…>`. No autoplay. Not opened in the zoom
  viewer.
- No video: the gallery is exactly as today.

### Admin
- The admin product view can see and delete the video, for moderation (my call; check that the
  delete endpoint allows the admin role, else add it).

## Errors and edge cases
- Upload succeeds but saving fails: the file stays unused in S3, as for images today.
- A video that does not play in the browser shows the poster and the native error; the photos
  stay usable.

## Testing
- Backend: second video gets 409; a file over 30 MB is refused at presign.
- Frontend: file validation; poster and save call order; gallery with and without a video;
  nothing is fetched before play (`preload="none"`).

## Left to the builder
Component split, progress display, which frame becomes the poster.

## Open for you
1. One video per product, or one per colour?
2. Is 30 MB right?
3. Second in the gallery, or last?

## Not checked
- Whether the S3 bucket settings allow video uploads from the browser and range requests for
  playback. Test one real upload early.
- Admin permissions on the video endpoints.
