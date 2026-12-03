# Size Charts Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking. Every implementer runs under `ponytail` (see root CLAUDE.md) and `superpowers:test-driven-development`.

**Goal:** Brand partners maintain size charts, attach them to products, and pre-fill a chart draft from an uploaded size guide via OpenAI.

**Architecture:** New package `com.enunas.backend.sizechart` (entities, repos, validator, service, controllers, extraction). `Product` gains `sizeChart`, `garmentKind`, `fit`; `ProductService` validates ownership and `ProductResponseDto` embeds the resolved chart on detail endpoints. OpenAI is called server-side through Spring's `RestClient` (no new dependency) behind a `SizeChartExtractor` interface so tests mock it. The extraction endpoint saves nothing; it returns a validated draft.

**Tech Stack:** Spring Boot 4.0.5, JPA/Flyway (next migration is **V47**), RestClient, Testcontainers integration tests on `AbstractDiscountIntegrationTest` (`seedBrand`, `seedListing`, `login`, `auth`).

**Spec:** the task description in the 2026-12-02 conversation (sections 1–6); restated in Global Constraints.

## Global Constraints

- Charts: `gender` MEN|WOMEN|UNISEX, `kind` TOP|BOTTOM, `measurementType` BODY|GARMENT (default BODY); at most ONE default per (brandId, gender, kind).
- Row: `size` required and unique within chart; values in cm, all between 20 and 250; min <= max per pair; TOP needs chest on every row, BOTTOM needs waist on every row; 1–15 rows.
- Product: `sizeChartId` (nullable, same brand), `garmentKind` TOP|BOTTOM (nullable), `fit` SLIM|REGULAR|OVERSIZED (default REGULAR). Existing products: null / null / REGULAR.
- Resolution order: product.sizeChartId → brand default (product gender, garmentKind) → UNISEX product with no UNISEX default → brand default MEN of that kind → null.
- Brand endpoints under `/brandpartner/size-charts` for role BRAND_PARTNER only; foreign chart → **404**; DELETE → 204, **409** with count if products use it. Admin: `GET /admin/size-charts?brandId=&page=&size=50`.
- Foreign-brand chart on product create/update → **400**.
- Extract: `POST /brandpartner/size-charts/extract`, multipart file (PNG/JPG/WebP/PDF, max 10 MB) or `{text}`; env `OPENAI_API_KEY`, `OPENAI_MODEL`; structured outputs; validation failure → 422 with reasons; timeout 60 s → 504; 20 extractions/brand/day → 429; wrong type/too big → 400; store no file; log only brandId, model, token usage, duration.
- Prompt must state: inches→cm (1 in = 2.54 cm) rounded to 0.5; "half chest"/"pit to pit"/"flat width" ⇒ GARMENT, never silently doubled/converted; single value ⇒ min = max; gender/kind null if unclear; never invent values.
- Draft = chart fields + `warnings: string[]` + `confidence: "high"|"medium"|"low"`.
- JSON is camelCase; the boolean key is literally `isDefault`.
- No git commits/staging by the agent (user manages git). The working tree holds unrelated uncommitted work (articles, payment alerts): touch only the files named here.

## Decisions the spec left open (flag to user at handoff)

1. Product `Gender` also has `OTHER`: resolution treats OTHER like UNISEX.
2. `UpdateProductDto` treats null as "unchanged", so a brand could never detach a chart; add `clearSizeChart: Boolean`.
3. List endpoints: `sizeChartId` = the product's own attached chart only; `sizeChart` stays null. Detail (id/sku/slug), create and update embed the resolved chart.
4. 409 "return the count": the count goes in the message (`"Size chart is used by N product(s)"`) with `code: SIZE_CHART_IN_USE`; no new body field.
5. Daily quota is DB-backed (survives restarts and multiple instances; it caps OpenAI spend). Every call that reaches OpenAI counts, even if the output later fails validation; input rejected with 400 does not count.
6. Draft validation skips the TOP/BOTTOM rule when `kind` is null (the model may leave it unclear); all range/pair/size rules still apply.
7. Row `position` is assigned by the server from request order (0-based); client-sent `position` is ignored.
8. `CreateSizeChartDto` and `UpdateSizeChartDto` have the identical shape, so one record `SizeChartRequestDto` serves both.

## Review Focus

- A PUT that re-sends the same sizes must succeed (Hibernate inserts before deletes → unique-size constraint must be `DEFERRABLE INITIALLY DEFERRED`). Pinned in Task 2.
- Two concurrent "make default" requests must never leave two defaults (partial unique index). Pinned in Task 2.
- A file whose declared content type is `image/png` but whose bytes are not a PNG/JPEG/WebP/PDF is rejected 400 (magic-byte sniff). Pinned in Task 4.
- Model output that is empty, has a value like 960 (mm mixed in), or duplicate sizes → 422, never 500; OpenAI 5xx/unparseable body → 502. Pinned in Task 4.
- JSON key is `isDefault`, not `default` (Lombok/Jackson `isX` trap on entity booleans). Pinned in Task 2.
- A product whose chart is deleted-blocked still counts ARCHIVED products; an ADMIN token on `/brandpartner/size-charts` gets 403, not a 500. Pinned in Task 2.

---

### Task 1: Enums, row/draft DTOs, and the validator (pure, no DB)

**Files:**
- Create: `backend/src/main/java/com/enunas/backend/sizechart/{SizeChartGender,GarmentKind,MeasurementType,Fit}.java`
- Create: `backend/src/main/java/com/enunas/backend/sizechart/dto/SizeChartRowDto.java`
- Create: `backend/src/main/java/com/enunas/backend/sizechart/SizeChartValidator.java`
- Test: `backend/src/test/java/com/enunas/backend/sizechart/SizeChartValidatorTest.java`

**Interfaces:**
- Produces: enums `SizeChartGender {MEN, WOMEN, UNISEX}`, `GarmentKind {TOP, BOTTOM}`, `MeasurementType {BODY, GARMENT}`, `Fit {SLIM, REGULAR, OVERSIZED}`.
- Produces: `record SizeChartRowDto(String size, Integer position, BigDecimal chestMin, BigDecimal chestMax, BigDecimal waistMin, BigDecimal waistMax, BigDecimal hipsMin, BigDecimal hipsMax, BigDecimal shoulders, BigDecimal sleeve, BigDecimal inseam)`.
- Produces: `static List<String> SizeChartValidator.validate(GarmentKind kind, List<SizeChartRowDto> rows)` — empty list = valid; `kind == null` skips only the chest/waist-required rule.

- [ ] **Step 1: Write failing tests** in `SizeChartValidatorTest`: `validTopChart_hasNoReasons`; `emptyRows_rejected`; `sixteenRows_rejected`; `fifteenRows_accepted`; `minGreaterThanMax_rejected` (chest 100/90); `valueBelow20_rejected`; `valueAbove250_rejected` (e.g. 960); `topWithoutChest_rejected`; `bottomWithoutWaist_rejected`; `bottomWithoutChest_accepted`; `duplicateSize_rejected` ("M" and " m " are duplicates); `blankSize_rejected`; `nullKind_skipsChestWaistRule_butStillChecksRanges`; `singleSidedPair_accepted` (chestMin set, chestMax null is allowed; only both-present pairs are compared). Assert on reasons being non-empty / containing the size name.
- [ ] **Step 2: Run** `./mvnw test -Dtest=SizeChartValidatorTest` → FAIL (classes missing).
- [ ] **Step 3: Implement** the enums, `SizeChartRowDto`, and `SizeChartValidator.validate`; each reason names the size and field, e.g. `"M: chestMin 100 is greater than chestMax 90"`.
- [ ] **Step 4: Run** the same command → PASS.

---

### Task 2: Migration V47, entities, brand CRUD, admin list

**Files:**
- Create: `backend/src/main/resources/db/migration/V47__size_charts.sql`
- Create in `sizechart/`: `SizeChart.java`, `SizeChartRow.java`, `SizeChartRepository.java`, `SizeChartService.java`, `SizeChartController.java`, `AdminSizeChartController.java`, `SizeChartNotFoundException.java`; `dto/SizeChartRequestDto.java`, `dto/SizeChartResponseDto.java`
- Modify: `exception/ErrorCode.java` (+`SIZE_CHART_IN_USE`), `exception/GlobalExceptionHandler.java` (add `SizeChartNotFoundException` to `handleNotFound`)
- Test: `backend/src/test/java/com/enunas/backend/sizechart/SizeChartIntegrationTest.java` (extends `AbstractDiscountIntegrationTest`)

**Interfaces:**
- Consumes: Task 1 enums, `SizeChartRowDto`, `SizeChartValidator.validate`.
- Produces: `record SizeChartRequestDto(@NotBlank @Size(max=100) @NoHtml String name, @NotNull SizeChartGender gender, @NotNull GarmentKind kind, MeasurementType measurementType, Boolean isDefault, @NotEmpty @Size(max=15) @Valid List<SizeChartRowDto> rows)`.
- Produces: `record SizeChartResponseDto(Long id, Long brandId, String name, SizeChartGender gender, GarmentKind kind, MeasurementType measurementType, boolean isDefault, List<SizeChartRowDto> rows)` with `static from(SizeChart)`.
- Produces on `SizeChartService`: `List<SizeChartResponseDto> list(User)`, `SizeChartResponseDto get(User, Long id)`, `SizeChartResponseDto create(User, SizeChartRequestDto)`, `SizeChartResponseDto update(User, Long id, SizeChartRequestDto)`, `void delete(User, Long id)`, `Page<SizeChartResponseDto> adminList(Long brandId, Pageable)`, and `SizeChart requireOwned(Long chartId, Long brandId)` for Task 3 (throws `IllegalArgumentException` → 400 when missing or foreign).
- Produces on `SizeChartRepository`: `findByBrandId`, `findByIdAndBrandId`, `Optional<SizeChart> findByBrandIdAndGenderAndKindAndDefaultChartTrue(...)`, `findAllByBrandId(Pageable)`/`findAll(Pageable)`.
- Entity note: field is `defaultChart` (column `is_default`) so Lombok does not generate an `isDefault` getter that Jackson would serialize as `default`; the DTO record's `isDefault` component is what clients see.

- [ ] **Step 1: Write failing integration tests** in `SizeChartIntegrationTest` (brand token via `seedBrand` + `login`; payload is a Map): `createChart_returnsDto_withIsDefaultKey_andServerAssignedPositions` (JSON has key `isDefault`, no `default`; rows positions 0..n-1 regardless of sent positions; measurementType defaults BODY); `create_invalidRows_returns400_withReasons` (min>max); `create_topWithoutChest_400`; `settingDefault_clearsPreviousDefault_forSameGenderAndKind_only` (other gender/kind untouched); `putReplacesRows_andKeepsSameSizeNames` (re-sends identical sizes → 200); `listAndGet_onlyOwnCharts`; `otherBrandsChart_get_put_delete_return404`; `deleteUnusedChart_204`; `deleteChartUsedByProducts_409_codeSIZE_CHART_IN_USE_messageHasCount` (use an ARCHIVED product too, via `jdbc.update` on `products.size_chart_id`); `twoDefaultsForSameKey_rejectedByDb` (insert via `jdbc` directly expecting a constraint violation); `adminToken_onBrandEndpoint_is403`; `customerToken_is403`; `adminList_filtersByBrandId_andPaginates` (size default 50, other brand excluded when `brandId` given); `anonymous_is401`.
- [ ] **Step 2: Run** `./mvnw test -Dtest=SizeChartIntegrationTest` → FAIL.
- [ ] **Step 3: Write V47** in one migration: `size_charts` (brand_id FK, name, gender, kind, measurement_type default 'BODY', is_default boolean default false, created_at, updated_at), partial unique index `ON size_charts (brand_id, gender, kind) WHERE is_default`; `size_chart_rows` (chart_id FK ON DELETE CASCADE, size, position, the nine `numeric(5,1)` measurement columns, `UNIQUE (chart_id, size) DEFERRABLE INITIALLY DEFERRED`); `ALTER TABLE products ADD size_chart_id BIGINT REFERENCES size_charts(id)`, `garment_kind VARCHAR(10)`, `fit VARCHAR(12) NOT NULL DEFAULT 'REGULAR'`; `size_chart_extractions (brand_id BIGINT, used_on DATE, uses INT NOT NULL, PRIMARY KEY (brand_id, used_on))` (consumed in Task 4). Do not edit any earlier migration.
- [ ] **Step 4: Implement** entities, repository, service, controllers. Controller class is `@PreAuthorize("hasRole('BRAND_PARTNER')")` (the `/brandpartner/**` URL rule also admits ADMIN, which has no brand). Service: resolve brand via `brandPartnerRepository.findByUser(user)`; validate with `SizeChartValidator` and throw `IllegalArgumentException(String.join("; ", reasons))`; when `isDefault` is true, clear the existing default for the key and `flush()` before setting the new one; rows replaced via clear + add on the managed collection with `orphanRemoval`; delete counts products with a native `@Query` (`SELECT COUNT(*) FROM products WHERE size_chart_id = :id`) on `SizeChartRepository`, because `Product.sizeChart` only exists from Task 3, and throws a new `SizeChartInUseException extends IllegalStateException implements ErrorCoded` (code `SIZE_CHART_IN_USE`). Admin controller `GET /admin/size-charts` is covered by the existing `/admin/**` rule.
- [ ] **Step 5: Run** the test class → PASS; then `./mvnw test -Dtest=GlobalExceptionHandlerIntegrationTest` → still PASS.

---

### Task 3: Product extension and chart resolution

**Files:**
- Modify: `product/Product.java`, `product/ProductRepository.java`, `product/ProductService.java`, `product/dto/{CreateProductDto,UpdateProductDto,ProductResponseDto}.java`
- Modify: `sizechart/SizeChartService.java` (+`resolveFor`)
- Test: `sizechart/SizeChartResolutionTest.java` (unit, Mockito), `sizechart/ProductSizeChartIntegrationTest.java`

**Interfaces:**
- Consumes: Task 2 `SizeChartService.requireOwned`, `SizeChartRepository.findByBrandIdAndGenderAndKindAndDefaultChartTrue`.
- Produces: `Optional<SizeChart> SizeChartService.resolveFor(Product product)`.
- Produces: `ProductResponseDto` fields `GarmentKind garmentKind`, `Fit fit`, `Long sizeChartId` (explicit attachment only), `SizeChartResponseDto sizeChart` (resolved; null on list endpoints).
- Produces: on `Create/UpdateProductDto`: `Long sizeChartId`, `GarmentKind garmentKind`, `Fit fit`; Update also `Boolean clearSizeChart`.

- [ ] **Step 1: Write failing unit tests** `SizeChartResolutionTest` (mock repository): `explicitChart_wins`; `brandDefaultForGenderAndKind_whenNoExplicit`; `unisexProduct_prefersUnisexDefault`; `unisexProduct_fallsBackToMenDefault`; `menProduct_doesNotFallBackToUnisex` (no default → null); `womenProduct_noDefault_null`; `otherGender_treatedAsUnisex`; `nullGarmentKind_andNoExplicit_null`; `explicitChart_ignoresGarmentKind`.
- [ ] **Step 2: Write failing integration tests** `ProductSizeChartIntegrationTest`: `createProduct_withOwnChart_andFit_andGarmentKind_returnsThem`; `createProduct_withOtherBrandsChart_400`; `createProduct_withUnknownChartId_400`; `updateProduct_attachChart_thenClearSizeChartTrue_detaches`; `updateProduct_otherBrandsChart_400`; `getProductById_embedsResolvedChart_viaBrandDefault` (sizeChartId null, sizeChart non-null); `getBySkuAndBySlug_embedResolvedChart`; `productsList_hasNullSizeChart_andExplicitSizeChartId`; `existingStyleProduct_defaultsFitRegular_garmentKindNull`; `invalidFitValue_400`.
- [ ] **Step 3: Run** both → FAIL.
- [ ] **Step 4: Implement.** `Product`: `@ManyToOne(fetch = LAZY) SizeChart sizeChart`, `@Enumerated GarmentKind garmentKind`, `@Enumerated @Builder.Default Fit fit = Fit.REGULAR`. `ProductService.createProduct` and `applyProductUpdates` (shared with `AdminService` — keep admin working: admin cannot set foreign charts either, so use the product's own brand for `requireOwned`) apply the three fields; null `fit` in update = unchanged; `clearSizeChart` true sets chart null. Resolution per Global Constraints (Gender.OTHER ⇒ UNISEX). Embed the resolved chart only in `getProductById/BySku/BySlug`, `createProduct`, `updateProduct` via a DTO overload/wither; leave `toResponsePage` and `getMyProducts` unembedded.
- [ ] **Step 5: Run** both classes plus `ProductDeletionIntegrationTest` and `StorefrontListingGateIntegrationTest` → PASS (guards against regressions in the shared product path).

---

### Task 4: OpenAI extraction endpoint

**Files:**
- Create in `sizechart/extract/`: `SizeChartExtractor.java`, `OpenAiSizeChartExtractor.java`, `OpenAiProperties.java`, `SizeChartExtractionService.java`, `SizeChartExtractionController.java`, `ExtractionQuotaRepository.java`, exceptions `ExtractionRateLimitedException`, `ExtractionTimeoutException`, `ExtractionUpstreamException`, `SizeChartDraftInvalidException`; `sizechart/dto/SizeChartDraftDto.java`
- Modify: `exception/ErrorCode.java` (+`SIZE_CHART_DRAFT_INVALID`, `EXTRACTION_DAILY_LIMIT`), `exception/GlobalExceptionHandler.java` (422/429/502/504 handlers; `MaxUploadSizeExceededException` → 400), `src/main/resources/application.yaml` (`app.openai.*` from `OPENAI_API_KEY`, `OPENAI_MODEL`, `spring.servlet.multipart.max-file-size: 10MB`, `max-request-size: 11MB`), `backend/CLAUDE.md` env table, `src/test/resources/application-test.yaml` if the key must be blank-safe
- Test: `sizechart/extract/OpenAiSizeChartExtractorTest.java` (`MockRestServiceServer`), `sizechart/extract/SizeChartExtractionIntegrationTest.java` (`@MockitoBean SizeChartExtractor`)

**Interfaces:**
- Consumes: Task 1 `SizeChartValidator.validate`, `SizeChartRowDto`; Task 2 brand lookup.
- Produces: `record SizeChartDraftDto(String name, SizeChartGender gender, GarmentKind kind, MeasurementType measurementType, List<SizeChartRowDto> rows, List<String> warnings, String confidence)`.
- Produces: `interface SizeChartExtractor { ExtractionResult extract(byte[] file, String mediaType, String text); }` with `record ExtractionResult(SizeChartDraftDto draft, int totalTokens)`.
- Produces: `@ConfigurationProperties("app.openai") record OpenAiProperties(String apiKey, String model, String baseUrl, Duration timeout, int dailyLimit, int maxTextChars)` defaults `https://api.openai.com/v1`, `60s`, `20`, `20000`; blank key does not stop app startup.
- Produces: `ExtractionQuotaRepository.int claim(Long brandId, LocalDate day, int limit)` — native atomic `INSERT … ON CONFLICT (brand_id, used_on) DO UPDATE SET uses = uses + 1 WHERE size_chart_extractions.uses < :limit`; returns 1 allowed, 0 denied.
- Endpoint: `POST /brandpartner/size-charts/extract`, two mappings on the same path: `consumes = multipart/form-data` (part `file` or `text`) and `consumes = application/json` (`{text}`); exactly one source required, else 400.

- [ ] **Step 1: Write failing tests** `OpenAiSizeChartExtractorTest`: `requestUsesBearerKey_model_andStrictJsonSchema` (header `Authorization: Bearer …`, body `response_format.type = json_schema`, `strict = true`, `model` from properties); `systemPromptContainsAllRules` (contains `2.54`, `0.5`, `pit to pit`, `half chest`, `flat width`, `GARMENT`, `min = max` wording, `null`, "never invent"); `imageSentAsDataUrl_pdfSentAsFilePart`; `parsesStructuredOutput_intoDraft_andTokenUsage`; `readTimeout_throwsExtractionTimeoutException`; `http500_throwsUpstream`; `malformedBody_throwsUpstream`; `blankApiKey_throwsUpstream_withoutCallingOpenAI`.
- [ ] **Step 2: Write failing integration tests** `SizeChartExtractionIntegrationTest` (extractor mocked): `inchDraft_passesThroughWarnings_andRoundsValuesToHalfCm` (mock returns 96.3 → 96.5; warning "Converted from inches" preserved); `garmentDraft_keepsMeasurementTypeGarment_andWarning`; `textBody_json_works`; `png_works`; `pdf_works`; `fileOver10MB_400`; `declaredPngButTextBytes_400`; `unsupportedType_gif_400`; `bothFileAndText_400`; `neitherFileNorText_400`; `textOverMaxChars_400`; `invalidModelOutput_valueAbove250_422_withReasons_codeSIZE_CHART_DRAFT_INVALID`; `emptyRows_422`; `duplicateSizes_422`; `nullGenderAndKind_isValidDraft_notRejected`; `twentyFirstCallSameDay_429_codeEXTRACTION_DAILY_LIMIT`; `limitIsPerBrand_otherBrandStillAllowed`; `inputRejected400_doesNotConsumeQuota`; `timeoutFromExtractor_504`; `upstreamFailure_502`; `savesNothing` (`size_charts` count unchanged); `customerAndAdminTokens_403`; `responseNeverContainsApiKey`.
- [ ] **Step 3: Run** both → FAIL.
- [ ] **Step 4: Implement.** `SizeChartExtractionService.extract(User, MultipartFile, String text)`: validate source and size/type by magic bytes (`\x89PNG`, `FFD8FF`, `RIFF….WEBP`, `%PDF`) before anything else; `claim` quota with `LocalDate.now(clock)` (JVM is UTC-pinned, see memory `project_utc_clock_convention`); call extractor; round every measurement to the nearest 0.5; run `SizeChartValidator.validate(draft.kind(), rows)` and throw `SizeChartDraftInvalidException(reasons)` (422); log `brandId`, model, tokens, duration only; never log or persist file/text bytes. `OpenAiSizeChartExtractor`: `RestClient` with JDK request factory and read timeout = `timeout`; `POST /chat/completions`; images as `image_url` data URLs, PDFs as a `file` content part with base64 `file_data`; JSON schema has every property required with nullable measurement types (strict-mode rule); system prompt carries the Global Constraints rules verbatim; map `ResourceAccessException` caused by timeout → `ExtractionTimeoutException`, everything else → `ExtractionUpstreamException`.
- [ ] **Step 5: Run** both classes → PASS.
- [ ] **Step 6 (optional, recommended): live smoke test** `OpenAiExtractionLiveTest` with `@EnabledIfEnvironmentVariable(named = "OPENAI_API_KEY", matches = ".+")` and two fixtures under `src/test/resources/sizeguides/` (an inch table, a "pit to pit" table) asserting the model really returns cm values and `GARMENT`. The mocked tests above cannot prove the model follows the prompt.

---

### Task 5: Docs and API contract report

**Files:**
- Modify: `backend/CLAUDE.md` (env vars `OPENAI_API_KEY`, `OPENAI_MODEL`; one paragraph on the `sizechart` module)
- Create: `docs/frontend-handoff-size-charts.md` (same style as `docs/frontend-handoff-payment-alerts.md`): every endpoint, request/response JSON, enum values, error status + `code` table (400, 404, 409 `SIZE_CHART_IN_USE`, 422 `SIZE_CHART_DRAFT_INVALID`, 429 `EXTRACTION_DAILY_LIMIT`, 502, 504), the list-vs-detail `sizeChart` rule, and `clearSizeChart`.

- [ ] **Step 1:** Write both docs from the as-built code (read the controllers and DTOs, do not copy from this plan).
- [ ] **Step 2: Verification:** run `./mvnw test` for the full suite; expected: no new failures versus baseline (known pre-existing: `ScratchDeprecatedReturnReproTest`, article tests — confirm they fail on a clean checkout before attributing them).
- [ ] **Step 3:** Final message lists endpoints, DTOs, enum values and error codes for the frontend contract.
