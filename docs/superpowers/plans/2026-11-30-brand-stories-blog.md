# Brand Stories & Guides (Blog) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. Every implementer runs under `ponytail` (full) — say so in each dispatch. Do NOT `git add`/`commit` — the user commits themselves; "Commit" steps below mean "stop and report the file list".

**Goal:** Admin-authored articles (brand stories + guides) with Markdown body, FAQ, cover/inline images in a new S3 bucket, links to brands/products, and public read + sitemap endpoints for an SSR frontend.

**Architecture:** New `com.enunas.backend.article` package (entity, repository, service, `ArticleController` for `/articles/**`, `AdminArticleController` for `/admin/articles/**`). FAQ, brand ids and product ids are ordered `@ElementCollection`s on `Article` (no extra entities). Media reuses `MediaStorageService` with a third `MediaPurpose.Scope.ARTICLE`. Public visibility reuses the brand ACTIVE gate and `ProductRepository.findStorefrontVisibleIds`.

**Tech Stack:** Java 21, Spring Boot 4.0.5, Spring Data JPA, Flyway, PostgreSQL, AWS SDK v2 S3 (existing), JUnit 5 + Testcontainers via `AbstractDiscountIntegrationTest`.

**Spec:** `docs/superpowers/specs/2026-11-29-brand-stories-blog-design.md`

## Global Constraints

- Migration is **V45** (`V45__articles.sql`). Never edit an applied migration.
- Statuses: `DRAFT`, `PUBLISHED` (`ArticleStatus` enum, stored as `VARCHAR(20)`).
- Column limits: slug 160, title 200, summary 500, cover_alt 300, meta_title 70, meta_description 160, author_name 120, faq question 300. Default author: `Enunas Redaktion`.
- Slug = `SlugUtil.baseSlug(...)`; locked once `first_published_at` is set.
- Bucket env var `S3_BUCKET_ARTICLES`, property `enunas.media.buckets.article`, key root `articles/`, fail-fast if blank.
- Purposes: `ARTICLE_COVER` → `articles/%d/cover/`, `ARTICLE_IMAGE` → `articles/%d/images/`, both jpeg/png/webp, 10 MB.
- Error mapping (existing `GlobalExceptionHandler`): `IllegalArgumentException` → 400, `IllegalStateException` → 409, new `ArticleNotFoundException` → 404 (add to the not-found handler list).
- Public list responses use Spring `Page<…>` like `ProductController`. Default size 12, max 50.
- Timestamps UTC (`Instant`/`TIMESTAMP`), per project clock convention.

## Review Focus

1. **Draft leak via slug:** `GET /articles/{slug}` of a DRAFT or unpublished article must 404 — test `publicDetail_draftIs404` and `publicDetail_unpublishedIs404` (Task 4).
2. **Brand goes inactive after linking:** the public article still 200s but omits that brand; brand-filtered list for an inactive brand returns empty — `publicDetail_hidesInactiveBrand`, `publicList_inactiveBrandSlugIsEmpty` (Task 4).
3. **Slug change after publish → broken URLs:** PUT with a different slug after first publish (even if now unpublished) → 409 — `put_slugLockedAfterFirstPublish` (Task 3).
4. **Inline image vanishes after 24h:** confirm must call `verifyUploaded` with `ARTICLE_IMAGE` and the article id; confirming a key of another article → 403 (SecurityException path) — `confirm_verifiesAgainstThisArticle` (Task 5).
5. **Duplicate titles:** two articles titled "Was ist Streetwear?" get `was-ist-streetwear` and `was-ist-streetwear-2` — `create_dedupesSlug` (Task 2).

---

## File Structure

```
backend/src/main/resources/db/migration/V45__articles.sql
backend/src/main/java/com/enunas/backend/article/
  Article.java                 entity (+ embeddable ArticleFaq)
  ArticleFaq.java              @Embeddable {question, answer}
  ArticleStatus.java
  ArticleRepository.java
  ArticleNotFoundException.java
  ArticleService.java          admin CRUD, publish, media; public reads
  AdminArticleController.java  /admin/articles/**
  ArticleController.java       /articles/** (public)
  dto/ArticleUpsertDto.java            admin create/PUT body
  dto/AdminArticleDto.java             admin read
  dto/ArticleCardDto.java              public list item
  dto/ArticleDetailDto.java            public detail (+ nested BrandLinkDto record)
  dto/ArticleSitemapEntryDto.java      record(slug, updatedAt)
  dto/ArticleMediaPresignDto.java      {kind: COVER|IMAGE, contentType, contentLength}
  dto/ConfirmedMediaDto.java           record(key, url)
modified: media/storage/MediaPurpose.java, media/storage/MediaStorageProperties.java,
  exception/GlobalExceptionHandler.java, config/SecurityConfiguration.java,
  config/MicroCacheFilter.java, application.yaml, test application-test.yaml,
  .github/workflows/deploy.yml, backend/CLAUDE.md, docs/aws-media-setup.md
tests: test/.../media/storage/MediaPurposeTest.java, MediaStoragePropertiesTest.java,
  test/.../article/AdminArticleIntegrationTest.java, ArticlePublicIntegrationTest.java,
  ArticleMediaIntegrationTest.java
```

---

### Task 1: Article media scope and bucket

**Files:**
- Modify: `backend/src/main/java/com/enunas/backend/media/storage/MediaPurpose.java`
- Modify: `backend/src/main/java/com/enunas/backend/media/storage/MediaStorageProperties.java`
- Modify: `backend/src/main/resources/application.yaml` (under `enunas.media.buckets`: `article: ${S3_BUCKET_ARTICLES}`)
- Modify: `backend/src/test/resources/application-test.yaml` (`article: test-article-bucket`)
- Modify: `backend/src/test/java/com/enunas/backend/media/MediaEndToEndIntegrationTest.java` only if startup fails without the article bucket in its `@DynamicPropertySource` (test yaml should cover it)
- Modify: `.github/workflows/deploy.yml` (env `S3_BUCKET_ARTICLES` + `-e S3_BUCKET_ARTICLES=...` next to the brand-previews lines; bucket name left as a `TODO-create-bucket` placeholder the user fills after creating it in AWS — call this out in the report)
- Modify: `backend/CLAUDE.md` env table, `docs/aws-media-setup.md` (third bucket: public-read policy + 24h pending-tag lifecycle rule, same as brand-previews)
- Test: `backend/src/test/java/com/enunas/backend/media/storage/MediaPurposeTest.java`, `MediaStoragePropertiesTest.java`

**Interfaces:**
- Produces: `MediaPurpose.ARTICLE_COVER`, `MediaPurpose.ARTICLE_IMAGE`, `MediaPurpose.Scope.ARTICLE` (root `"articles/"`), `MediaStorageProperties.Buckets#getArticle()`.

- [ ] **Step 1: Write failing tests**

```java
// MediaPurposeTest
@Test void articleCover_keyPrefix() { assertThat(MediaPurpose.ARTICLE_COVER.keyPrefix(7)).isEqualTo("articles/7/cover/"); }
@Test void articleImage_keyPrefix() { assertThat(MediaPurpose.ARTICLE_IMAGE.keyPrefix(7)).isEqualTo("articles/7/images/"); }
@Test void articleKey_resolvesToArticleScope() {
    assertThat(MediaPurpose.Scope.fromKey("articles/7/images/x.webp")).isEqualTo(MediaPurpose.Scope.ARTICLE);
}
// MediaStoragePropertiesTest — mirror the existing brand-bucket test
@Test void missingArticleBucket_failsWithEnvVarName() { /* blank article bucket → IllegalStateException containing "S3_BUCKET_ARTICLES" */ }
```
The existing scope-root invariant test must also pass for the new purposes.

- [ ] **Step 2: Run** `./mvnw test -Dtest='MediaPurposeTest,MediaStoragePropertiesTest'` → FAIL (symbols missing).
- [ ] **Step 3: Implement** the two purposes (`Scope.ARTICLE`, `imageTypes()`, `10L * 1024 * 1024`), `Scope.ARTICLE("articles/")`, `Buckets.article`, `bucketFor` case `ARTICLE -> buckets.getArticle()`, `requireBucket(buckets.getArticle(), "enunas.media.buckets.article", "S3_BUCKET_ARTICLES")`. Update yaml/deploy/docs listed above.
- [ ] **Step 4: Run** `./mvnw test -Dtest='Media*Test'` → PASS.
- [ ] **Step 5: Report changed files** (no commit).

---

### Task 2: Schema, entity, admin CRUD

**Files:**
- Create: `V45__articles.sql`, `Article.java`, `ArticleFaq.java`, `ArticleStatus.java`, `ArticleRepository.java`, `ArticleNotFoundException.java`, `ArticleService.java`, `AdminArticleController.java`, `dto/ArticleUpsertDto.java`, `dto/AdminArticleDto.java`
- Modify: `exception/GlobalExceptionHandler.java` (add `ArticleNotFoundException` to the 404 list)
- Test: `backend/src/test/java/com/enunas/backend/article/AdminArticleIntegrationTest.java` (extends `AbstractDiscountIntegrationTest`, seeds like `CurationIntegrationTest`)

**Schema (V45):**
```sql
CREATE TABLE articles (
  id BIGSERIAL PRIMARY KEY,
  slug VARCHAR(160) NOT NULL UNIQUE,
  title VARCHAR(200) NOT NULL,
  summary VARCHAR(500) NOT NULL DEFAULT '',
  body_markdown TEXT NOT NULL DEFAULT '',
  cover_storage_key VARCHAR(512),
  cover_alt VARCHAR(300),
  meta_title VARCHAR(70),
  meta_description VARCHAR(160),
  author_name VARCHAR(120) NOT NULL DEFAULT 'Enunas Redaktion',
  status VARCHAR(20) NOT NULL,
  first_published_at TIMESTAMP,
  published_at TIMESTAMP,
  updated_at TIMESTAMP NOT NULL,
  created_at TIMESTAMP NOT NULL
);
CREATE INDEX idx_articles_status_published_at ON articles (status, published_at DESC);
CREATE TABLE article_faqs (
  article_id BIGINT NOT NULL REFERENCES articles (id) ON DELETE CASCADE,
  position INT NOT NULL,
  question VARCHAR(300) NOT NULL,
  answer TEXT NOT NULL,
  PRIMARY KEY (article_id, position)
);
CREATE TABLE article_brands (
  article_id BIGINT NOT NULL REFERENCES articles (id) ON DELETE CASCADE,
  position INT NOT NULL,
  brand_partner_id BIGINT NOT NULL REFERENCES brand_partners (id) ON DELETE CASCADE,
  PRIMARY KEY (article_id, position),
  UNIQUE (article_id, brand_partner_id)
);
CREATE INDEX idx_article_brands_brand ON article_brands (brand_partner_id);
CREATE TABLE article_products (
  article_id BIGINT NOT NULL REFERENCES articles (id) ON DELETE CASCADE,
  position INT NOT NULL,
  product_id BIGINT NOT NULL REFERENCES products (id) ON DELETE CASCADE,
  PRIMARY KEY (article_id, position),
  UNIQUE (article_id, product_id)
);
CREATE INDEX idx_article_products_product ON article_products (product_id);
```
Verify the real table names of `BrandPartner` and `Product` (`@Table`) before writing the FKs.

**Entity mapping:** `Article.faqs` = `@ElementCollection @CollectionTable(name="article_faqs") @OrderColumn(name="position") List<ArticleFaq>`; `brandIds`/`productIds` = `@ElementCollection @CollectionTable(...) @OrderColumn(name="position") @Column(name="brand_partner_id"/"product_id") List<Long>`. `@Enumerated(STRING) status`.

**Interfaces:**
- Produces:
  - `ArticleService.create(ArticleUpsertDto) -> AdminArticleDto` (status DRAFT, `createdAt = updatedAt = now`)
  - `ArticleService.update(long id, ArticleUpsertDto) -> AdminArticleDto` (full replace, bumps `updatedAt`)
  - `ArticleService.getAdmin(long id) -> AdminArticleDto`, `listAdmin() -> List<AdminArticleDto>` (ordered `updatedAt` desc)
  - `ArticleService.delete(long id)`
  - `ArticleUpsertDto`: `slug` (optional), `@NotBlank @Size(max=200) title`, `summary`, `bodyMarkdown`, `coverStorageKey`, `coverAlt`, `metaTitle`, `metaDescription`, `authorName` (null → default), `List<FaqDto{question, answer}> faqs`, `List<Long> brandIds`, `List<Long> productIds`; `@Size` per Global Constraints.
  - `AdminArticleDto`: all fields + `id, status, coverUrl, firstPublishedAt, publishedAt, updatedAt, createdAt`.
  - Endpoints: `GET /admin/articles`, `GET /admin/articles/{id}`, `POST /admin/articles` (201), `PUT /admin/articles/{id}`, `DELETE /admin/articles/{id}` (204).
- Slug rule: `slug` blank → `baseSlug(title)`, append `-2`, `-3`… until free (`existsBySlug`). Slug given → must equal `baseSlug(slug)` and be free (excluding self) else `IllegalArgumentException`/`IllegalStateException` respectively. Empty base slug → 400.
- Brand/product ids: dedupe preserving first occurrence (like curation); any id that doesn't exist → `IllegalArgumentException` naming it. Linking an inactive brand is allowed (the public side filters).
- Cover key: if non-null and changed, `mediaStorageService.verifyUploaded(key, ARTICLE_COVER, id)`; old cover key deleted after the save. (Task 5 tests this path; here only wire it.)
- `delete`: delete the row, then `mediaStorageService.delete(coverStorageKey)`.

- [ ] **Step 1: Write failing tests** in `AdminArticleIntegrationTest`:
  - `create_generatesSlugAndDraft`: POST `{title:"Was ist Streetwear?"}` → 201, `slug=="was-ist-streetwear"`, `status=="DRAFT"`, `authorName=="Enunas Redaktion"`.
  - `create_dedupesSlug`: second POST same title → `slug=="was-ist-streetwear-2"`.
  - `put_replacesFaqsBrandsProductsInOrder`: PUT faqs [q2,q1], brandIds [b2,b1,b2], productIds [p1] → GET returns faqs in that order, `brandIds==[b2,b1]`, `productIds==[p1]`.
  - `put_unknownBrandId_400`.
  - `put_takenSlug_409`.
  - `nonAdmin_403`: customer token on `GET /admin/articles` → 403.
  - `delete_then404`.
- [ ] **Step 2: Run** `./mvnw test -Dtest=AdminArticleIntegrationTest` → FAIL.
- [ ] **Step 3: Implement** the files listed. Controller methods are one-liners like `AdminStorefrontController`; `@Valid` on bodies.
- [ ] **Step 4: Run** `./mvnw test -Dtest=AdminArticleIntegrationTest` → PASS.
- [ ] **Step 5: Report changed files.**

---

### Task 3: Publish, unpublish, slug lock

**Files:**
- Modify: `ArticleService.java`, `AdminArticleController.java`
- Test: `AdminArticleIntegrationTest.java`

**Interfaces:**
- Produces: `ArticleService.publish(long id) -> AdminArticleDto`, `unpublish(long id) -> AdminArticleDto`; `POST /admin/articles/{id}/publish`, `POST /admin/articles/{id}/unpublish`.
- publish: blank title/summary/bodyMarkdown → `IllegalArgumentException` listing the missing fields. Sets `status=PUBLISHED`, `publishedAt=now`, `firstPublishedAt` if null. Publishing an already-published article is a no-op returning the current state.
- unpublish: `status=DRAFT`; keeps `publishedAt` and `firstPublishedAt`.
- update: if `firstPublishedAt != null` and the requested slug (non-blank) differs → `IllegalStateException("slug is locked after first publish")`. A blank slug on update keeps the current slug (no regeneration from title, for drafts too).

- [ ] **Step 1: Write failing tests:**
  - `publish_requiresSummaryAndBody`: draft with only a title → 400.
  - `publish_setsDates`: → `status=="PUBLISHED"`, `publishedAt` and `firstPublishedAt` non-null.
  - `put_slugLockedAfterFirstPublish`: publish, unpublish, PUT with a new slug → 409; PUT with the same slug → 200.
  - `put_draftSlugEditable`: never-published draft, PUT `slug:"neuer-slug"` → 200, slug changed.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** `./mvnw test -Dtest=AdminArticleIntegrationTest` → PASS.
- [ ] **Step 5: Report changed files.**

---

### Task 4: Public endpoints

**Files:**
- Create: `ArticleController.java`, `dto/ArticleCardDto.java`, `dto/ArticleDetailDto.java`, `dto/ArticleSitemapEntryDto.java`
- Modify: `ArticleService.java`, `ArticleRepository.java`, `config/SecurityConfiguration.java` (add `.requestMatchers(HttpMethod.GET, "/articles/**").permitAll()` next to `/storefront/**`), `config/MicroCacheFilter.java` (`"/articles/**"` in `PATHS`)
- Test: `backend/src/test/java/com/enunas/backend/article/ArticlePublicIntegrationTest.java`

**Interfaces:**
- Consumes: Task 2/3 service methods for seeding via admin endpoints; `ProductRepository.findStorefrontVisibleIds(Collection<Long>)`; `BrandPartnerRepository` + `BrandStatus.ACTIVE`; `MediaUrlResolver.resolve(String)`.
- Produces:
  - `GET /articles?brandSlug=&page=&size=` → `Page<ArticleCardDto>`, PUBLISHED only, `publishedAt` desc. `brandSlug` resolves to an ACTIVE brand; unknown or inactive → empty page (200). Repository: JPQL `... WHERE a.status = PUBLISHED AND :brandId MEMBER OF a.brandIds` (plus an unfiltered variant).
  - `ArticleCardDto`: `slug, title, summary, coverUrl, coverAlt, publishedAt, updatedAt, List<BrandRef{name, slug}> brands` (ACTIVE only, in order).
  - `GET /articles/{slug}` → `ArticleDetailDto`: card fields + `bodyMarkdown, metaTitle, metaDescription, authorName, faqs[{question, answer}], brands[{name, slug, logoUrl, websiteUrl, instagramHandle, tiktokHandle}]` (ACTIVE only, ordered), `productIds` (ordered, filtered by `findStorefrontVisibleIds`, same as `CurationService.getPublic`). Not published → `ArticleNotFoundException` (404).
  - `GET /articles/sitemap` → `List<ArticleSitemapEntryDto(slug, updatedAt)>`, PUBLISHED only. Map this route **before** `/{slug}` or give it a literal mapping. A literal path wins over a variable in Spring MVC; verify with the test.
- Card brand lookup: batch-load all brand ids on the page in one `findAllById`, not per article.
- Products are returned as ids (frontend fetches cards via existing product endpoints, as the storefront curation rail does). The spec already says this.

- [ ] **Step 1: Write failing tests** (seed via admin endpoints; flip brand status via `brandPartnerRepository`):
  - `publicList_onlyPublished_newestFirst`.
  - `publicList_filtersByBrandSlug`.
  - `publicList_inactiveBrandSlugIsEmpty`.
  - `publicDetail_returnsFaqsBrandsProducts`: FAQ order kept, brand `websiteUrl` present, `productIds` in order.
  - `publicDetail_hidesInactiveBrand`: brand SUSPENDED → 200, brand absent.
  - `publicDetail_hidesInvisibleProduct`: product set non-ACTIVE → id absent.
  - `publicDetail_draftIs404`, `publicDetail_unpublishedIs404`.
  - `sitemap_listsPublishedSlugsWithUpdatedAt`: and is not shadowed by `/{slug}`.
  - `public_noAuthNeeded`: all three without a token → 200.
- [ ] **Step 2: Run** `./mvnw test -Dtest=ArticlePublicIntegrationTest` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `./mvnw test -Dtest='Article*IntegrationTest'` → PASS.
- [ ] **Step 5: Report changed files.**

---

### Task 5: Admin media upload and confirm

**Files:**
- Create: `dto/ArticleMediaPresignDto.java`, `dto/ConfirmedMediaDto.java`
- Modify: `ArticleService.java`, `AdminArticleController.java`
- Test: `backend/src/test/java/com/enunas/backend/article/ArticleMediaIntegrationTest.java` (extends the integration base, `@MockitoBean MediaStorageService`)

**Interfaces:**
- Consumes: `MediaStorageService.presignUpload(MediaPurpose, long, String, long) -> PresignedUpload`, `verifyUploaded(String, MediaPurpose, long)`, `delete(String)`; `PresignUploadResponseDto.from(PresignedUpload)`; `MediaUrlResolver.resolve`.
- Produces:
  - `POST /admin/articles/{id}/media/upload-url` body `ArticleMediaPresignDto{@NotNull kind (COVER|IMAGE), @NotBlank contentType, @Positive contentLength}` → `PresignUploadResponseDto`. COVER → `ARTICLE_COVER`, IMAGE → `ARTICLE_IMAGE`. Unknown article → 404.
  - `POST /admin/articles/{id}/media/confirm` body `{key}` → `ConfirmedMediaDto(key, url)`. Calls `verifyUploaded(key, ARTICLE_IMAGE, id)`.
- `kind` is a small enum in the DTO, not `MediaPurpose`, so a client can't presign `PRODUCT_*` here.

- [ ] **Step 1: Write failing tests:**
  - `presign_cover_usesArticleCoverPurpose`: verify `presignUpload(ARTICLE_COVER, id, "image/webp", 1000)`.
  - `confirm_verifiesAgainstThisArticle`: verify `verifyUploaded(key, ARTICLE_IMAGE, id)`; response `url` equals `MediaUrlResolver.resolve(key)`. When the mock throws `SecurityException` → 403.
  - `put_coverKey_verifiedAndOldCoverDeleted`: PUT cover k1 then k2 → `verifyUploaded(k2, ARTICLE_COVER, id)` and `delete(k1)`.
  - `deleteArticle_deletesCover`.
- [ ] **Step 2: Run** `./mvnw test -Dtest=ArticleMediaIntegrationTest` → FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the full suite `./mvnw test` → PASS (mass `NoClassDefFoundError` = OneDrive lock interference, rerun; not a regression).
- [ ] **Step 5: Report changed files.**

---

## After the tasks

- Add `Article`/`Guide` terms to `CONTEXT.md` if they're used there.
- Append the new endpoints to the API endpoint memory (`reference_api_endpoints.md`) for frontend integration.
- User action: create the `articles` S3 bucket (public-read + lifecycle rule), and set `S3_BUCKET_ARTICLES` in `deploy.yml` and the local `.env`.
