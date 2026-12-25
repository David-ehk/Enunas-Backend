# Approval of Brand Discount Codes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A brand's discount code works at checkout only while Enunas has approved exactly the offer that is on sale.
**Architecture:** `DiscountCode` gets its own approval state beside the brand's switch `active`. The state changes in one place, `DiscountService`: every write takes the row lock, and an approval names the version the admin has seen. Checkout and `reserveUsage` need both, approved and active. The website shows one derived state, the same for admin and brand.
**Tech Stack:** Spring Boot, JPA, PostgreSQL, Flyway, JUnit 5 (Testcontainers); Next.js, TypeScript, vitest.
**Spec:** brief-code-approval.md in this folder (the owner's answers Q1 to Q3 are binding); Task 0 is point N10 of brief-admin-findings.md.

Checked on 25 Dec against backend cfdb82a and website 2d4c922; line numbers may move. Base package `com.enunas.backend`, backend paths below `backend/src/main/java/com/enunas/backend/`, tests below `backend/src/test/java/com/enunas/backend/`. `A/` = `app/(dashboard)/dashboard/admin/_components/`, `V/` = `app/(dashboard)/dashboard/vendor/_components/`.
Start from the newest backend commit after MODERATION-4 (cfdb82a or later). `ProductEditAccess.requireNotSuspended` is already in `createBrandDiscount` and `updateAsBrand` (discount/DiscountService.java:74 and :94).
Order in the backend: Task 0, 1, 2, 3, then plan-admin-media.md Tasks 1 to 3. Order on the website: Tasks 4a, 4b, 5 here (from Task 3 on, also beside the media backend), then plan-admin-media.md Tasks 4, 5a, 5b. Copy this file to `docs/superpowers/plans/2026-12-24-code-approval.md` in the first commit of each repository.

## Global Constraints
- States: `WAITING`, `APPROVED`, `REJECTED`, `BLOCKED`. Admin codes are always `APPROVED`, and nothing else about them changes.
- The 50/50 split, the 15 % limit and the price of orders that already exist do not change.
- Refusals: `IllegalStateException` (409). A foreign code keeps `SecurityException` (403). Check in this order: ownership, suspended brand, blocked code.
- Exact texts:
  - blocked: `Dieser Code wurde von Enunas gesperrt. Du kannst ihn nicht ändern.`
  - stale: `Der Code wurde inzwischen geändert. Bitte prüfe ihn noch einmal.`
  - wrong step: `Das geht im jetzigen Zustand des Codes nicht.`
  - admin edits a brand code: `Marken-Codes werden freigegeben, abgelehnt oder gesperrt, nicht bearbeitet.`
  - checkout, not approved: today's `Discount code is not active`, so a customer learns nothing about the approval.
- Unknown JSON fields are answered with 400 in this backend. The backend is deployed first, the website after it.
- Existing assertions stay unchanged, with exactly one exception: lines 240-241 of `product/integration/SuspendedBrandEditIntegrationTest.java`, test `adminCanStillRemoveWhatASuspendedBrandSells` (changed in Task 2). They demand that the admin stops a brand code with `PUT /admin/discounts/{id}` `{active:false}`, the switch the brand itself uses. The owner decided that a code the admin switched off stays off, and with a shared switch the brand could turn it on again. The test's rule (the admin can stop a code of a suspended brand) stays, only the way changes to block. No other old test may change.
- Test setup may change where this plan says so. One heavy process at a time (mvnt.sh).

## Decisions from the grilling
| Question | Answer and reason |
|---|---|
| What is "bigger, longer, more often"? | Compared with the code as it is now: percent higher, `validFrom` earlier, `validUntil` later, `maxUses` higher. A field that was empty (unlimited) can only become smaller. Raising back to an earlier value also needs approval. |
| What happens while a changed code waits? | It stops working. The website says so before saving. Keeping the old terms alive would need a second set of terms. |
| Brand switches off and on | Never changes the approval. |
| How does a rejected code go back? | Any real change of percent, dates or uses sets it to `WAITING`. The switch alone does not. |
| Admin edits brand codes? | `PUT /admin/discounts/{id}` answers 409 for BRAND codes. Today the website only offers the switch there, and that switch is the bug (N7). The admin has approve, reject and block instead. |
| How is a block lifted? | With approve, from `BLOCKED`. The admin sees the terms again. |
| Admin approves while the brand edits | The approval carries `version`. If the code changed since the page was loaded: 409, nothing approved. |
| Checkout while a code is blocked | `reserveUsage` checks both in one UPDATE. Either the order came first and keeps its price, or it is refused with 409. |
| Update and checkout at once | Today `save` writes all columns and can overwrite `used_count` with an old value. The row lock closes that. |
| Unpaid orders at the deploy | They keep their frozen price. `releaseUsage` never looks at the approval. |
| Between both deploys | All brand codes wait and nobody can approve them on the old website, so none works. The old brand page still shows "Aktiv". Deploy the website directly afterwards. |
| Back to the old backend | Possible for the schema, but the old backend ignores the approval: every brand code with `active = true` works again, also a rejected or blocked one. After a rollback the admin switches these codes off by hand (the old page can do that). An admin code created while the old backend runs is stored as WAITING (column default) and stays dead after going forward again: create it again under another name. |

## Review Focus
- The brand raises the percentage after the admin opened the page: the approval is refused (Task 2).
- A customer orders with a code that is blocked in the same second (Task 1, `blockDuringACheckout_refusesTheOrder`).
- A use is not lost when the brand saves during a checkout (Task 1).
- The brand saves the unchanged form of an approved code: it stays approved; 0.1 equals 0.1000 (Task 1).
- A rejection reason with special characters reaches the mail safely (Task 3).

---
## Backend

### Task 0 (N10): lifting a suspension sends no second "account approved" mail
Independent of the discount codes, its own commit. **Today:** `AdminService.approveBrand` (admin/AdminService.java:90-112) also lifts a suspension and always publishes `BrandApprovedEvent`.
**Rule:** the mail goes out only if the user was not admin-approved before: `user.isAdminApproved()`, read before it is set. It is false from the application on (brandpartner/BrandPartnerService.java:117), only `approveBrand` makes it true, and nothing sets it back. Do not decide by `status == SUSPENDED`: a brand can be suspended before it was ever approved, and its later approval IS the first one.
**The VAT check stays as it is.** `tryVerify` never stops the approval; a suspended brand can still change its name and address, so this is the moment to refresh the proof; if the tax office does not answer, the old proof stays. No new VAT test, `VatIdVerificationIntegrationTest.approve_verifiesVatId` covers the call.

**Files:** Modify `admin/AdminService.java`. Test: extend `admin/integration/AdminBrandApprovalEmailResilienceTest.java`; its two old tests stay unchanged.
- [ ] Step 1: tests, both with `seedPendingBrand` and the admin endpoints `/admin/brands/{id}/approve` and `/suspend`:
  - `liftingASuspension_sendsNoSecondMail`: approve, suspend, approve: the last answer is 200 with status ACTIVE, and `verify(emailService, times(1)).sendAccountApprovedEmail(...)` for the brand's address. **Must fail first** (2 mails).
  - `suspendedBeforeTheFirstApproval_getsTheMail`: suspend, approve: exactly one mail. Green already today; it guards against the wrong rule above.
- [ ] Step 2: run `AdminBrandApprovalEmailResilienceTest`, expect exactly the first one to FAIL.
- [ ] Step 3: `boolean firstApproval = !user.isAdminApproved();` before `user.setAdminApproved(true)`, and publish the event only `if (firstApproval)`. The log line stays. One sentence in the Javadoc: also lifts a suspension, the mail is only for the first approval.
- [ ] Step 4: run `AdminBrandApprovalEmailResilienceTest,VatIdVerificationIntegrationTest,BrandStatusRaceIntegrationTest,BrandPartnerVerificationFlowIntegrationTest,SuspendedBrandEditIntegrationTest`, expect PASS. Commit `fix: lifting a suspension sends no second approval mail`.

### Task 1: The approval state, and checkout obeys it
**Files:** Create `discount/DiscountApproval.java`, `backend/src/main/resources/db/migration/V63__discount_code_approval.sql` (take the next free number if V63 is used by then). Modify `discount/DiscountCode.java`, `discount/DiscountCodeRepository.java`, `discount/DiscountService.java`, `discount/dto/DiscountResponseDto.java`. Test: create `discount/integration/DiscountApprovalIntegrationTest.java` and `discount/DiscountApprovalMigrationTest.java`. Setup only: `discount/DiscountServiceTest.java`, `discount/integration/AbstractDiscountIntegrationTest.java`.

**Interfaces, produces:**
- `enum DiscountApproval { WAITING, APPROVED, REJECTED, BLOCKED }`
- `DiscountCode`: `DiscountApproval approval` (column `approval_status`, `@Builder.Default` WAITING), `String rejectionReason`, `@Version Long version`
- `DiscountCodeRepository.findByIdForUpdate(Long id): Optional<DiscountCode>` (PESSIMISTIC_WRITE, like `OrderRepository.findByIdForUpdate`)
- `DiscountResponseDto`: `DiscountApproval approvalStatus`, `String rejectionReason`, `Long version`
- Test helper `createWaitingBrandDiscount(token, body)`

Migration, exactly:
```sql
-- A brand code works only while Enunas has approved it. Existing brand codes start as waiting: a code
-- the admin switched off cannot be told apart from one the brand switched off. Admin codes need no approval.
ALTER TABLE discount_codes
    ADD COLUMN approval_status  varchar(16) NOT NULL DEFAULT 'WAITING'
        CHECK (approval_status IN ('WAITING', 'APPROVED', 'REJECTED', 'BLOCKED')),
    ADD COLUMN rejection_reason varchar(1000),
    ADD COLUMN version          bigint NOT NULL DEFAULT 0;
UPDATE discount_codes SET approval_status = 'APPROVED' WHERE type = 'ADMIN';
```

- [ ] Step 1: migration test, built like `order/integration/ShipmentBackfillReviewMigrationTest` (own container, migrate to the version before this one, 62 today, insert, migrate to latest). `existingCodes`: an active BRAND code and an inactive BRAND code become `WAITING`, an ADMIN code becomes `APPROVED`; `active`, `used_count` and `percent` of all three are unchanged.
- [ ] Step 2: failing tests in `DiscountApprovalIntegrationTest extends AbstractDiscountIntegrationTest`. The endpoints of Task 2 do not exist yet: set APPROVED, REJECTED (with a reason) and BLOCKED by jdbc.
  - `newBrandCode_waits_andDoesNotWork`: POST answers 201 with `approvalStatus` WAITING and `active` true; an order with it answers 409 `Discount code is not active`; `used_count` 0. The same code in `POST /orders/preview` is refused too.
  - `newAdminCode_worksAtOnce`: APPROVED, order 201.
  - `approvedAndOn_works_offDoesNot`: approved and active 201; approved and inactive 409; waiting and active 409.
  - `reserveUsage_needsBoth`: through `TransactionTemplate`, returns 1 for approved and active, 0 for BLOCKED and active, 0 for approved and inactive.
  - `biggerOffer_waitsAgain` (parameterized; approved code with percent 0.10, validFrom 2027-01-10, validUntil 2027-01-20, maxUses 10): percent 0.11, validFrom 2027-01-09, validUntil 2027-01-21, maxUses 11: each alone gives WAITING.
  - `smallerOffer_staysApproved` (same code): percent 0.09, validFrom 2027-01-11, validUntil 2027-01-19, maxUses 9, active false, active true, and all values unchanged with percent sent as 0.1: each stays APPROVED.
  - `limitOnAnUnlimitedCode_staysApproved`: dates and uses empty, then set: APPROVED.
  - `rejectedCode_changedTerms_waitsAgain`: percent 0.10 to 0.05 gives WAITING and reason null. `rejectedCode_onlySwitched_staysRejected`: REJECTED, reason kept.
  - `blockedCode_brandCanChangeNothing`: `{active:true}`, `{active:false}` and `{percent:0.05}` each 409 with the blocked text, row unchanged.
  - `brandUpdateDuringACheckout_losesNoUse`: log the brand in first, then use the helper of the base class (AbstractDiscountIntegrationTest.java:270): `requestDuringUpdate("UPDATE discount_codes SET used_count = used_count + 1 WHERE id = ?", id, () -> PUT {active:false} as the brand)`: PUT 200, `active` false and `used_count` 1. Prove it once: with `findById` instead of `findByIdForUpdate` it must fail with `used_count` 0. Write that output into the report.
  - `blockDuringACheckout_refusesTheOrder`: approved code; log the customer in first; `requestDuringUpdate("UPDATE discount_codes SET approval_status = 'BLOCKED' WHERE id = ?", id, () -> postOrder(...))`: 409 `Discount code is no longer available`, `used_count` 0, no row in `orders`. The order still reads the code as approved and is stopped by `reserveUsage`; without the new condition there it is 201.
- [ ] Step 3: run `DiscountApproval*Test`, expect FAIL (does not compile, then column missing).
- [ ] Step 4: implement.
  - `buildNew`: ADMIN gives APPROVED, BRAND gives WAITING.
  - `updateAsBrand` and `updateAsAdmin` load with `findByIdForUpdate`. In `updateAsBrand`, after ownership, `requireNotSuspended` and the blocked check, compare the DTO with the code BEFORE `applyUpdates`: APPROVED and an extended offer gives WAITING; REJECTED and any changed term gives WAITING with reason null.
  - Use `saveAndFlush` before building the DTO, otherwise the answer carries the old `version`.
  - `validateAndCompute`: refuse when not active or not APPROVED. `reserveUsage`: add `AND d.approval = APPROVED` (full enum name in JPQL). It does not raise `version`, so a customer's use never makes an approval stale.
- [ ] Step 5: setup of old tests: `.approval(DiscountApproval.APPROVED)` on both codes in `DiscountServiceTest.setUp`. `AbstractDiscountIntegrationTest.createBrandDiscount` sets `approval_status = 'APPROVED'` by jdbc after a 201; `createWaitingBrandDiscount` is the plain request. No assertion changes.
- [ ] Step 6: run `DiscountApproval*Test,DiscountServiceTest,DiscountPaymentFlowIntegrationTest,BrandUnpaidOrderIntegrationTest,SettlementAccountingReportIntegrationTest,BrandPrivateDataIntegrationTest,CheckoutPreviewIntegrationTest,SuspendedBrandEditIntegrationTest`, expect PASS. Commit `feat: a brand discount code works only after approval`.

### Task 2: The admin approves, rejects and blocks
**Files:** Modify `discount/DiscountController.java`, `discount/DiscountService.java`. Create `discount/dto/ApproveDiscountDto.java`, `discount/dto/RejectDiscountDto.java`. Test: extend `DiscountApprovalIntegrationTest`; change lines 240-241 in `product/integration/SuspendedBrandEditIntegrationTest.java`.

**Interfaces, consumes:** Task 1. **Produces** (all ROLE_ADMIN, all return `DiscountResponseDto`):

| Request | Body | Allowed from | Result |
|---|---|---|---|
| `POST /admin/discounts/{id}/approve` | `{version}` required | WAITING, REJECTED, BLOCKED | APPROVED, reason null |
| `POST /admin/discounts/{id}/reject` | `{version, reason}`, both required, reason `@NotBlank @Size(max = 1000) @NoHtml` | WAITING | REJECTED, reason stored |
| `POST /admin/discounts/{id}/block` | none | every state | BLOCKED, reason null; the brand's `active` stays as it is |

- [ ] Step 1: failing tests:
  - `approve_makesTheCodeWork`: 200 APPROVED, then an order 201.
  - `reject_storesTheReason_andTheBrandSeesIt`: `GET /brand/discounts` shows REJECTED and `Bitte höchstens 10 %`; the order is refused.
  - `reject_withoutReason_is400`; `approve_withoutVersion_is400`.
  - `approve_afterTheBrandChangedTheCode_isRefused`: the admin reads version, the brand raises 0.10 to 0.15, approve with the old version: 409 stale text, still WAITING.
  - `approve_isNotStaleWhenOnlyTheUseCountChanged`: a blocked code with `used_count` 1; read version, call `DiscountCodeRepository.releaseUsage` in a transaction (an order was cancelled), approve with that version: 200.
  - `approveTwice_secondIsRefused` (409); `rejectAnApprovedCode_isRefused` (409, wrong step).
  - `blockedCode_staysOffUntilTheAdminApproves`: approved, block, brand PUT `{active:true}` 409, order 409, approve, order 201.
  - `adminCode_hasNoApproval`: approve, reject and block on an ADMIN code: 409 wrong step.
  - `adminCannotEditABrandCode`: PUT `{active:true}` and `{percent:0.05}`: 409, row unchanged. PUT on an ADMIN code still 200.
  - `onlyTheAdminDecides`: the three requests as brand and as customer 403, without login 401.
  - `SuspendedBrandEditIntegrationTest.adminCanStillRemoveWhatASuspendedBrandSells`, only lines 240-241 (reason: Global Constraints). Line 240 becomes `assertOk(POST, "/admin/discounts/" + code + "/block", admin, null);`, line 241 asserts that `SELECT approval_status FROM discount_codes WHERE id = ?` is `BLOCKED`. Everything else in that test stays.
- [ ] Step 2: run `DiscountApproval*Test,SuspendedBrandEditIntegrationTest`, expect the new tests and this one to FAIL (404, and 200 for the PUT on a brand code). Step 3: implement: lock with `findByIdForUpdate`, refuse ADMIN codes, compare version (stale text), then the state (wrong step). One private method holds these checks for approve and reject.
- [ ] Step 4: run `DiscountApproval*Test,SuspendedBrandEditIntegrationTest,BrandUnpaidOrderIntegrationTest`, expect PASS. Commit `feat: the admin approves, rejects and blocks brand discount codes`.

### Task 3: One mail to the brand on approval or rejection
**Files:** Create `discount/DiscountDecisionEvent.java`, `discount/DiscountDecisionEmailListener.java`, `backend/src/main/resources/email/templates/discount-approved.html`, `discount-rejected.html`. Modify `discount/DiscountService.java`. Test: create `discount/integration/DiscountDecisionEmailTest.java`; add samples to `user/EmailTemplatesTest.java`.

**Interfaces, produces:** `record DiscountDecisionEvent(String to, String code, String rejectionReason)`; reason null means approved. Published in approve and reject only, sent AFTER_COMMIT, a failure is only logged (`EMAIL_DELIVERY_FAILURE type=discount-decision`), as in `order/BrandNewOrderEmailListener`: the listener renders with `EmailTemplates` and calls `emailService.sendHtmlEmail(to, subject, html)` (line 49 there), so the tests can read the text. `to` is `code.getBrand().notificationEmail()` (contact email, else login email, as for all other brand notices), read inside the transaction.

| Mail | Subject | Heading | Text |
|---|---|---|---|
| discount-approved | `Dein Rabattcode {code} ist freigegeben` | `Dein Rabattcode ist freigegeben.` | `Dein Code {{code}} funktioniert ab jetzt im Checkout, solange er eingeschaltet und gültig ist.` |
| discount-rejected | `Dein Rabattcode {code} wurde nicht freigegeben` | `Dein Rabattcode wurde nicht freigegeben.` | `Den Code {{code}} haben wir nicht freigegeben. Grund: {{reason}}` then `Du kannst ihn im Partnerportal ändern. Danach prüfen wir ihn noch einmal.` |

Header lines as in `brand-approved.html`: accountPath and buttonPath `/dashboard/login`, buttonText `Zum Partnerportal`, footer `Du erhältst diese E-Mail, weil du Brand-Partner bei enunas.com bist.` Use `{{reason}}`, never a key ending in `Html`: only then is it escaped.
- [ ] Step 1: failing tests with `@MockitoBean EmailService` (pattern `AdminBrandApprovalEmailResilienceTest`): `approve_sendsOneMail` (one mail, subject with the code; a brand with a contact email gets it there, one without gets it at the login address), `reject_mailContainsTheReason` (reason `Max. 10 % & nicht mehr` appears as `Max. 10 % &amp; nicht mehr`), `refusedApproval_sendsNothing`, `block_sendsNothing`, `brandEdit_sendsNothing`, `approve_succeedsWhenTheMailFails` (200, APPROVED). Add both templates to `samples()` and to the `dashboard` set in `accountLinkOpensTheLoginOfTheRecipient`.
- [ ] Step 2: run both classes, expect FAIL. Step 3: implement. Step 4: run, expect PASS, then the full suite in one-fork batches. Commit `feat: mail the brand when its discount code is approved or rejected`.

---
## Website (after the backend tasks)
Branch: `feat/withdrawal-brand-answer`, after the local merge of `fix/launch-fixes` into it. Is the merge not done yet, ask the coordinator; do not start on the unmerged branch.

### Task 4a: One state for a discount code, and the decision in the admin area
**Files:** Create `lib/discountState.ts`, `lib/discountState.test.ts`, `A/Discounts.test.tsx`, `A/DiscountActions.tsx`. Modify `types/api.ts` (DiscountResponse, line 799), `lib/api/modules/discountsApi.ts`, `A/Discounts.tsx`, `A/DiscountForm.tsx`, `V/Discounts.tsx` (only the moved `fmtDateTime` and the dropped `canEditAllFields`). Test: extend `lib/api/modules/discountsApi.test.ts`.

**Interfaces, produces:**
- `DiscountResponse`: `approvalStatus?: 'WAITING' | 'APPROVED' | 'REJECTED' | 'BLOCKED'`, `rejectionReason?: string | null`, `version?: number`. Optional, because the localhost preview may talk to the old live backend.
- `discountState(d: DiscountResponse): { label: string; tone: 'success' | 'warn' | 'error' | 'muted'; works: boolean }`
- `awaitsDecision(d: DiscountResponse): boolean`: true only for WAITING
- `fmtDateTime(iso: string | null): string`, moved from `A/Discounts.tsx:19` and `V/Discounts.tsx:17` (two equal copies) into `lib/discountState.ts`
- `discountsApi.admin.approve(id: number, version: number)`, `.reject(id: number, version: number, reason: string)`, `.block(id: number)`. `discountsApi.admin.deactivate` has no caller: delete it.

- [ ] Step 1: failing tests for `discountState`:

| approvalStatus | active | label | tone | works |
|---|---|---|---|---|
| WAITING | true or false | `Wartet auf Freigabe` | warn | false |
| REJECTED | true or false | `Abgelehnt` | error | false |
| BLOCKED | true or false | `Von Enunas gesperrt` | error | false |
| APPROVED | true | `Aktiv` | success | true |
| APPROVED | false | `Inaktiv` | muted | false |
| missing | true | `Aktiv` | success | true |
| missing | false | `Inaktiv` | muted | false |

- [ ] Step 2: failing component tests in `A/Discounts.test.tsx`:
  - a waiting brand code offers `Freigeben`, `Ablehnen`, `Sperren`; an approved one only `Sperren`; a rejected one `Freigeben` and `Sperren`; a blocked one only `Freigeben`; none of them `Aktivieren`, `Deaktivieren`, `Status` or `Bearbeiten`. An admin code keeps `Bearbeiten` and `Deaktivieren`.
  - `Freigeben` calls `approve(3, 7)` for a code with id 3 and version 7, and the row shows `Aktiv`.
  - `Ablehnen` opens a dialog; with an empty reason nothing is sent and `Bitte einen Grund angeben.` appears; with `Zu hoch` it calls `reject(3, 7, 'Zu hoch')`.
  - a 409 on approve shows the server's text and loads the list again.
  - the figure `Aktive Codes` counts only codes with `works`.
  - `discountsApi.test.ts`: approve posts `{"version":7}` to `/admin/discounts/3/approve`; block posts without a body.
- [ ] Step 3: run `pnpm run test:run lib/discountState.test.ts lib/api/modules/discountsApi.test.ts "app/(dashboard)/dashboard/admin/_components/Discounts.test.tsx"`, expect FAIL.
- [ ] Step 4: implement.
  - `A/DiscountActions.tsx` holds the buttons of a brand code and the reject dialog (`ActionDialog` from `A/shared.tsx`, submit colour `#8B1E3F`, textarea with a label, maxLength 1000). Freigeben and Sperren ask with `confirm`, as the switch does today. Every row takes the DTO of the answer.
  - The status filter gets `Wartet auf Freigabe`. A waiting code shows brand, percent, dates and uses as today: that is what the admin decides on. A rejected one shows its reason.
  - `DiscountForm`: admins never open it for a brand code now, so `canEditAllFields`, `editableFieldsLocked` and the notice "Marken-Codes: Nur Aktivierung…" disappear, here and in both callers.
- [ ] Step 5: run the same tests, `DiscountForm.test.tsx` and `pnpm run build`, expect PASS. Commit `feat: approve, reject and block brand discount codes in the admin area`.

### Task 4b: The overview counts the waiting codes
**Files:** Modify `app/(dashboard)/dashboard/admin/page.tsx`, `A/Overview.tsx`, `A/Discounts.tsx`. Test: extend `app/(dashboard)/dashboard/admin/page.test.tsx`, `A/Overview.test.tsx`, `A/Discounts.test.tsx`.
**Interfaces, consumes:** `awaitsDecision` (Task 4a). **Produces:** `Overview` prop `waitingCodes: number | null`, `Discounts` prop `onWaitingChange?: (count: number) => void`. null means "could not be loaded", as for every other list of this page, and is never shown as 0.
- [ ] Step 1: setup of old tests, no assertion changes: `discountsApi.admin.list` resolves to `[]` in the outer `beforeEach` of `page.test.tsx`; every `<Overview ...>` in `Overview.test.tsx` gets `waitingCodes={0}` (the build checks the types of tests too).
- [ ] Step 2: failing tests:
  - `Overview.test.tsx`: `waitingCodes={2}` shows a button `Rabattcodes warten auf Freigabe` with 2 that calls `onNavigate('discounts')`; `waitingCodes={null}` shows `nicht verfügbar` in it, not 0.
  - `page.test.tsx`: two waiting codes and an approved one give the menu entry `Rabattcodes2`; a failed list gives `Rabattcodes?nicht verfügbar` (pattern: "are marked as unknown in the menu").
  - `Discounts.test.tsx`: two waiting codes loaded: `onWaitingChange` is called with 2, after `Freigeben` on one of them with 1. A failed load does not call it.
- [ ] Step 3: run the three files with `pnpm run test:run`, expect FAIL.
- [ ] Step 4: implement.
  - `admin/page.tsx`: load `discountsApi.admin.list().catch(() => null)` with the other lists (before `reloadOrders()`, whose result is not used), keep `waitingCodes: number | null` in state, pass it to `Overview` and to `BADGES.discounts`. Both already show null correctly.
  - `Discounts` calls `onWaitingChange` only with a list the server sent and after a decision, never for the empty start value or after a failed load.
  - `Overview`: fifth task; `onNavigate` also accepts `'discounts'` and keeps `'business'`; the grid becomes `xl:grid-cols-5` and the last tile fills the row between `sm` and `xl`.
- [ ] Step 5: run the same tests and `pnpm run build`, expect PASS. Commit `feat: the overview shows waiting discount codes`.

### Task 5: The brand sees the state and knows what a change does
**Files:** Modify `V/Discounts.tsx`, `A/DiscountForm.tsx`. Test: create `V/Discounts.test.tsx`, extend `A/DiscountForm.test.tsx`.
**Interfaces, consumes:** `discountState`, `fmtDateTime` (Task 4a).
- [ ] Step 1: failing tests:
  - the list shows `Wartet auf Freigabe`; a rejected code shows `Abgelehnt` and `Grund: Zu hoch`; a blocked code shows `Von Enunas gesperrt` and has no buttons.
  - after the switch the row shows what the server answered, not a guess: the answer has `active: false`, the label is `Inaktiv`.
  - a failed switch shows the server's text (suspended brand), not `Aktion fehlgeschlagen.`
  - new code as brand: `Neue Codes funktionieren erst, wenn Enunas sie freigegeben hat.`; edit as brand: `Mehr Rabatt, eine längere Gültigkeit oder mehr Nutzungen prüfen wir neu. Bis zur Freigabe funktioniert der Code nicht.`; neither text with `isAdmin`.
  - a 409 shows the server's text. A 400 with `Discount code already exists: SALE7` shows `Dieser Code existiert bereits.` (Today the form says this for every 409, but the backend sends 400 for a duplicate.)
- [ ] Step 2: run both files, expect FAIL. Step 3: implement. `Aktive Codes` and the filter use `works`; filter options as in Task 4a.
- [ ] Step 4: run, then `pnpm run build`, expect PASS. Show both pages to the owner on localhost at 390 px and desktop before any deploy. Commit `feat: brands see whether their discount code is approved`.

## After the deploy
Backend first, website directly after it. Live check with test codes only: create as brand, order refused, approve, order works, raise the percentage, order refused, reject with reason, change, approve, block, brand cannot switch it on. One mail per decision. Then update the vault note for N7.
Seen, not part of this plan: emptying "Gültig bis" or "Max. Nutzungen" in the form changes nothing, because the backend ignores empty fields.
