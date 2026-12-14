# Product Video Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans (inline).
> No commits: the user stages and commits.

**Goal:** A brand uploads one short video per product; the product page shows it in the gallery.

**Spec:** `docs/superpowers/specs/2026-12-14-product-video-design.md` (approved by "implement it").

**Repos:** backend `EnunasBackend/backend`, frontend `C:\dev\enunas`.

## Global Constraints

- MP4 or WebM, max **30 MB**; poster made in the browser, uploaded as `VIDEO_THUMB`.
- One video per product; a second gets 409 with a German message. No migration.
- Video is the **second** gallery item; `controls playsInline preload="none"`; no autoplay; not zoomable.
- Without a video the gallery is exactly as today.
- Admin can see and delete the video.
- One deviation from the spec: the poster is JPEG, not WebP, because Safari cannot write WebP from a canvas.

## Review Focus

- `.mov` or oversize file: clear German message before anything is requested (Task 3).
- Browser cannot read a frame: video is saved without poster, never hangs (Task 3).
- Admin delete with a video id of another product: refused (Task 2).
- Product with a video but no photos: the video still shows (Task 4).
- Zoom viewer indices after the video slide: zoom opens the clicked photo (Task 4).

### Task 1: Backend, limit and one video

**Files:** `media/storage/MediaPurpose.java`, `media/ProductVideoRepository.java`, `media/MediaService.java`; tests `MediaPurposeTest`, `MediaServiceTest`.

- [ ] Tests: `PRODUCT_VIDEO.maxBytes() == 30 MB`; `addVideo_secondVideo_isRefused` throws `IllegalStateException`, nothing saved.
- [ ] Red, implement (`existsByProductId`), green.

### Task 2: Backend, admin delete

**Files:** `media/MediaService.java`, `admin/AdminController.java`; test `MediaServiceTest`.

- [ ] Tests: `deleteVideoAsAdmin(productId, videoId)` removes row and both objects; a video of another product throws `ProductNotFoundException`.
- [ ] Red, implement, add `DELETE /admin/products/{productId}/videos/{videoId}` (204), green.

### Task 3: Frontend, upload

**Files:** `lib/api/upload.ts` (+ test), `lib/api/modules/brandApi.ts`, `lib/api/modules/adminApi.ts`, new `lib/productVideo.ts` (+ test), new `vendor/_components/products/VideoSlot.tsx`, `ImagesSection.tsx`, `CreateWizard.tsx` (hint), `admin/_components/Products.tsx`.

**Interfaces:**
- `validateVideoFile(file: File): void`, `MAX_PRODUCT_VIDEO_MB = 30`
- `uploadProductVideo(productId: string, file: File, makePoster?): Promise<ApiProductVideo>`: presign, PUT, poster (best effort), `POST /videos`
- `brandApi.videos.{list,getUploadUrl,add,delete}`; `adminApi.products.deleteVideo(productId, videoId)`

- [ ] Tests: `.mov` and 31 MB refused; MP4 30 MB accepted; call order; poster failure saves without poster; failed video PUT saves nothing.
- [ ] Red, implement, green.

### Task 4: Frontend, product page

**Files:** `lib/api/productResponseAdapter.ts` (+ test), `types/api.ts`, PDP `page.tsx`, `types/product.ts`, `ProductDetails.tsx`, `ImageGallery.tsx` (+ test).

**Interfaces:** `ApiProduct.video?: { url: string; poster?: string }`; `ImageGallery` prop `video?` of the same shape.

- [ ] Tests: adapter carries the first video; gallery without video has no `<video>`; with video it is slide 2 with `preload="none"` and no autoplay; video without photos shows; zooming the second photo opens the second photo.
- [ ] Red, implement, green.

### Task 5: Verify

- [ ] Backend `mvn test` (media + admin), frontend `pnpm run test:run` and `pnpm run build`.
- [ ] Review the diff.
