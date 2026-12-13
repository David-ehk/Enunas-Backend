# Launch Blockers Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Brands are never paid money refunded during or after the payout hold. The VAT ID check fails visibly instead of silently. The frontend stops showing fake newsletter sign-ups and fake settlement data.

**Architecture:** A refund reversal written while its order's revenue is still held becomes a `PENDING_RELEASE` row with the originals' release date, so the existing nightly release nets it. A reversal after the release debits the payable balance, not other orders' held money. VAT: explicit verification refuses with 409 when a VAT ID is missing; deploy passes `ENUNAS_VAT_ID`. Frontend: remove dead forms and seeded data.

**Tech Stack:** Java 21, Spring Boot 4.1, JPA, JUnit 5, Mockito, Testcontainers (backend, `C:\Users\david\OneDrive\Desktop\EnunasBackend\backend`). Next.js, React, Vitest (frontend, `C:\dev\enunas`).

**Spec:** `docs/superpowers/specs/2026-12-13-launch-blockers-design.md` (Tasks 1–2) and `docs/frontend-handoff-launch-fixes.md` (Tasks 3–4). Read the relevant one in full before starting.

## Global Constraints

- **Never** `git add`, `commit` or `push`. The user commits. There are no commit steps.
- Ledger is append-only: never update or delete an existing ledger row's amounts. No Flyway migration.
- Work under the `ponytail` skill: shortest diff that passes, reuse before writing, no new dependencies.
- TDD: each test is seen failing before the code that fixes it.
- Backend tests need Docker (Testcontainers). Run from `backend/`: `./mvnw test -Dtest=<Class>`. Mock-webhook 500s and mail `MailConnectException` lines in the log are known noise; judge by surefire `Tests run:` lines.
- OneDrive may lock `target/`. If you see mass `NoClassDefFoundError`, rerun; it is not a regression. Don't run `mvn clean`.
- Frontend: do not touch the files already modified in `C:\dev\enunas` (`git status` shows them). Run tests with `npx vitest run <path>`.

## Review Focus

1. Two orders for one brand, the first refunded after its release while the second is held: the second order's held money must stay intact (Task 1, test `refundAfterRelease_leavesOtherOrdersHeldMoneyAlone`).
2. A whole-order admin cancel during the hold: the release credits nothing for it (Task 1, `wholeOrderCancelledDuringHold_releaseCreditsNothing`).
3. A return refund during the hold: the release credits only the rest (Task 1, `returnRefundedDuringHold_releaseCreditsOnlyTheRest`).
4. Brand approval with no own VAT ID configured must still succeed, not 409 (Task 2, `tryVerifyWithBlankOwnVatIdDoesNotThrow`).
5. An admin browser that still has the old seeded settlement data in localStorage must no longer show it (Task 4, `clearsLegacySeedKeysOnLoad`).

---

### Task 1: Refund reversals join the payout hold (ISS-0040)

**Files:**
- Modify: `backend/src/main/java/com/enunas/backend/ledger/LedgerService.java` (`saveReversal`, `applyBrandDebit`, `releasePendingBalances`)
- Modify: `backend/src/main/java/com/enunas/backend/ledger/LedgerRepository.java`
- Modify: `backend/src/main/java/com/enunas/backend/ledger/LedgerEntry.java`
- Modify tests: `backend/src/test/java/com/enunas/backend/ledger/LedgerServiceSnapshotTest.java`, `LedgerServiceReturnReversalTest.java`, `LedgerServiceRefundSplitTest.java`
- Test: `backend/src/test/java/com/enunas/backend/order/integration/RefundDuringHoldReleaseIntegrationTest.java` (exists, 3 tests passing on the first build)
- Create test: `backend/src/test/java/com/enunas/backend/order/integration/ReturnRefundDuringHoldIntegrationTest.java`

**Starting state:** the working tree has a first build of this fix (approach 1 in the spec), which the review rejected. Run `git diff -- backend/src/main/java/com/enunas/backend/ledger` to see it. Keep the four call sites routed through `saveReversal`. Remove `existsHeldRevenue`, `findUnreleasedReversals`, `markReversalsReleased`, `LedgerEntry.markMovedToAvailable`, and the `OrderBrand` grouping and `nettedReversalIds` in `releasePendingBalances`. Restore that method to its HEAD form (`git show HEAD:backend/src/main/java/com/enunas/backend/ledger/LedgerService.java`), plus one WARN.

**Interfaces:**
- Produces, in `LedgerRepository`: `Optional<LocalDateTime> findHeldRevenueEligibleAt(Long orderId, Long brandPartnerId)`, a JPQL `SELECT MAX(le.payoutEligibleAt)` over `ORDER_PAYMENT`/`SHIPPING_REVENUE` rows with `status = PENDING_RELEASE` and `movedToAvailable = false`. An empty result or a null MAX is "not held".
- `LedgerService.saveReversal(...)`: private, called by all four reversal paths. Held → reversal saved with `status=PENDING_RELEASE`, `payoutEligibleAt=<held date>`, debit `pendingBalance` → `payoutBalance` → `outstandingDebt`. Not held → `status=REVERSED`, `payoutEligibleAt=now`, debit `payoutBalance` → `outstandingDebt` (pending untouched). Choose one: change its parameter to the builder (`LedgerEntry.LedgerEntryBuilder`) and set status and date before `build()`, which is preferred; or add one package-private method on `LedgerEntry`. No public setters.

- [ ] **Step 1: Write the failing integration tests** (add to `RefundDuringHoldReleaseIntegrationTest`, reuse its `eco`/`ledgerNet` helpers)

```java
@Test
void wholeOrderCancelledDuringHold_releaseCreditsNothing() {
    Fixture f = paidTwoBrandOrder(null);
    // admin whole-order cancel = the recordRefund path. Copy the cancel(...) helper from
    // AdminCancelRefundIntegrationTest: POST /admin/orders/{id}/cancel, body {"reason":"CUSTOMER_REQUEST"}
    assertThat(cancel(f.adminToken(), f.orderId()).getStatusCode().is2xxSuccessful()).isTrue();
    releaseAllPending(f.orderId());
    for (long brand : List.of(f.brandAId(), f.brandBId())) {
        assertThat(eco(brand).getPayoutBalance()).isEqualByComparingTo("0");
        assertThat(eco(brand).getPendingBalance()).isEqualByComparingTo("0");
        assertThat(reconciliationService.checkBrand(brand).clean()).isTrue();
    }
}

@Test
void refundAfterRelease_leavesOtherOrdersHeldMoneyAlone() {
    Fixture f = paidTwoBrandOrder(null);
    releaseAllPending(f.orderId());                       // order 1 released
    long order2 = secondPaidOrderForBrandA(f);            // helper: same customer, a listing of brand A
    BigDecimal held2 = ledgerNet(order2, f.brandAId());
    assertThat(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())).getStatusCode().value()).isEqualTo(200);

    assertThat(eco(f.brandAId()).getPendingBalance()).isEqualByComparingTo(held2);   // bug 2: was reduced
    releaseAllPending(order2);
    assertThat(eco(f.brandAId()).getPayoutBalance())
            .isEqualByComparingTo(ledgerNet(f.orderId(), f.brandAId()).add(held2));
    assertThat(reconciliationService.checkBrand(f.brandAId()).clean()).isTrue();
}
```

`secondPaidOrderForBrandA(f)`: read the listing id with `SELECT listing_id_snapshot FROM order_items WHERE id = ?` (`f.a2()`), then `postOrder(login("customer@it.local","Customer123!"), null, List.of(item(listingId, 1)))`, `orderId(...)`, `confirmPaid(...)`, and return the id. `releaseAllPending(orderId)` only backdates that order's rows. Use it as shown.

Create `ReturnRefundDuringHoldIntegrationTest extends AbstractReturnRefundIntegrationTest` (same `@MockitoBean EmailService` / `@MockitoSpyBean PaymentProvider` set as its siblings, if they declare them):

```java
@Test
void returnRefundedDuringHold_releaseCreditsOnlyTheRest() {
    ReturnFixture f = deliveredOrder(null);
    String rn = receivedReturn(f, f.a1(), 1);
    assertThat(releaseRefund(f.adminToken(), rn, null).getStatusCode().value()).isEqualTo(200);
    BigDecimal owed = ledgerNet(f.orderId(), f.brandAId());     // same SQL as the other test class
    releaseAllPending(f.orderId());
    assertThat(eco(f.brandAId()).getPayoutBalance()).isEqualByComparingTo(owed);
    assertThat(eco(f.brandAId()).getPendingBalance()).isEqualByComparingTo("0");
    assertThat(reconciliationService.checkBrand(f.brandAId()).clean()).isTrue();
}
```

- [ ] **Step 2: Run them and confirm the failures are the bugs**

Run: `./mvnw test -Dtest='RefundDuringHoldReleaseIntegrationTest,ReturnRefundDuringHoldIntegrationTest'`
Expected: `refundAfterRelease_leavesOtherOrdersHeldMoneyAlone` FAILS on the pending assertion, *on the first build too*, because the first build only fixes bug 2 when the order isn't held. Record whatever else fails and why. If a test passes on the first build, that is fine: it must still pass after the rework.

- [ ] **Step 3: Write the failing unit test for the not-held debit** in `LedgerServiceReturnReversalTest`

```java
@Test
void notHeld_debitsPayoutThenDebt_neverPending() {
    BrandEconomics eco = BrandEconomics.builder().pendingBalance(new BigDecimal("50.00"))
            .payoutBalance(new BigDecimal("100.00")).outstandingDebt(BigDecimal.ZERO).build();
    when(brandEconomicsRepository.findByBrandPartner_Id(7L)).thenReturn(Optional.of(eco));
    when(ledgerRepository.findActivePaymentEntriesByOrderAndBrand(1L, 7L)).thenReturn(List.of());
    when(ledgerRepository.findHeldRevenueEligibleAt(1L, 7L)).thenReturn(Optional.empty());

    ledgerService.recordReturnReversal(order(), 7L, quote("0"), "re_1");   // brand payout 104.33

    assertThat(eco.getPendingBalance()).isEqualByComparingTo("50.00");
    assertThat(eco.getPayoutBalance()).isEqualByComparingTo("0");
    assertThat(eco.getOutstandingDebt()).isEqualByComparingTo("4.33");
}
```

Also assert that the saved reversal has `status == REVERSED`. In a second test, `held_reversalJoinsTheHold`: stub `findHeldRevenueEligibleAt` with `Optional.of(T)`, then assert that the saved reversal has `status == PENDING_RELEASE`, `payoutEligibleAt == T`, and that pending is debited.

- [ ] **Step 4: Implement** the `findHeldRevenueEligibleAt` query and the `saveReversal` / `applyBrandDebit` change described under Interfaces. Delete the first-build pieces listed under Starting state. In `releasePendingBalances`, log `PayoutRelease: pendingBalance for brand {} would go below zero by {}; clipped` at WARN when the floor clips.

- [ ] **Step 5: Fix the three old unit tests.** In `LedgerServiceSnapshotTest`, `LedgerServiceReturnReversalTest` and `LedgerServiceRefundSplitTest`, stub `findHeldRevenueEligibleAt(anyLong(), anyLong())` to return `Optional.of(LocalDateTime.now().plusDays(7))` wherever they expect a pending debit. Use `lenient()` if Mockito complains. Change no assertion.

- [ ] **Step 6: Run the ledger and refund suites**

Run: `./mvnw test -Dtest='RefundDuringHoldReleaseIntegrationTest,ReturnRefundDuringHoldIntegrationTest,Ledger*Test,Reconciliation*Test,*ItemCancellation*Test,AdminCancelRefund*Test,ReturnRefund*Test,Payout*Test,Settlement*Test,LedgerFigures*Test'`
Expected: every listed class `Failures: 0, Errors: 0`.

---

### Task 2: The VAT ID check refuses instead of skipping

**Files:**
- Modify: `backend/src/main/java/com/enunas/backend/tax/VatIdVerificationService.java` (constructor, `verify`)
- Modify: `.github/workflows/deploy.yml` (the `docker run` block)
- Test: `backend/src/test/java/com/enunas/backend/tax/VatIdVerificationServiceTest.java`

**Interfaces:** `verify(BrandPartner)` throws `ResponseStatusException(HttpStatus.CONFLICT, msg)` on a blank own VAT ID, with msg `Enunas' eigene USt-IdNr. ist nicht hinterlegt (ENUNAS_VAT_ID) – Prüfung nicht möglich.`, and on a blank brand VAT ID, with msg `Brand hat keine USt-IdNr. hinterlegt.`. In both cases nothing is sent and nothing is stored. `tryVerify` is unchanged: it already swallows a `ResponseStatusException`.

- [ ] **Step 1: Replace the test `blankOwnVatIdOrBrandVatIdSkips`** with:
  - `blankOwnVatIdThrows409AndSendsNothing`: `assertThatThrownBy(() -> new VatIdVerificationService(evatr.baseUrl(), "").verify(b))` → `ResponseStatusException` with status 409; `evatr` has received no request; `b.getVatIdVerifiedAt()` is null.
  - `blankBrandVatIdThrows409`: the same for a brand with a blank VAT ID.
  - `tryVerifyWithBlankOwnVatIdDoesNotThrow`: `assertThatCode(() -> svc.tryVerify(b)).doesNotThrowAnyException()`.
- [ ] **Step 2: Run** `./mvnw test -Dtest=VatIdVerificationServiceTest`. Expected: the two 409 tests FAIL.
- [ ] **Step 3: Implement.** Throw instead of returning in `verify`. In the constructor, log WARN `VAT-ID verification disabled: app.tax.own-vat-id (ENUNAS_VAT_ID) is blank` when it is blank.
- [ ] **Step 4: deploy.yml.** Add `-e ENUNAS_VAT_ID="${{ secrets.ENUNAS_VAT_ID }}" \` to the `docker run` block, next to `MOLLIE_API_KEY`.
- [ ] **Step 5: Run** `./mvnw test -Dtest='VatIdVerification*Test,Admin*IntegrationTest,BrandPartner*Test,SellerIdentity*Test'`. Expected: all pass. If an approval test now fails, `tryVerify` is not being used there. Fix the caller, not the test.

---

### Task 3: Hide the newsletter forms (frontend, ISS-0002)

**Files** (repo `C:\dev\enunas`):
- Modify: `app/(root)/page.tsx` (stop rendering `<Subscribe />` and drop the unused import; keep `app/Homepage/components/Subscribe.tsx` because tests import it)
- Modify: `app/(root)/drop/components/ComingSoonNewsletter.tsx` (remove the form, `email`/`status` state, `handleSubmit`, `EMAIL_RE`, and sign-up copy; keep video and headline. Optional neutral line: `Bald verfügbar.`)
- Modify: `app/(root)/(footer)/datenschutzerklaerung/page.tsx` (section `id: 'n'`, `num: '05'`: `paras: ['Derzeit versenden wir keinen Newsletter. Bevor wir einen anbieten, ergänzen wir diese Erklärung.']`)
- Test: `app/(root)/drop/components/ComingSoonNewsletter.test.tsx` (create), plus the homepage page test if one exists, otherwise a render test of `app/(root)/page.tsx` only if it renders in Vitest without the network. Otherwise skip the homepage test and say so.

- [ ] **Step 1: Write the failing test.** Rendering `ComingSoonNewsletter` produces `screen.queryByRole('textbox')` null, and no `form` element (`container.querySelector('form')` null). Mock video autoplay the way `blockedAutoplay.test.tsx` does, if needed.
- [ ] **Step 2: Run** `npx vitest run "app/(root)/drop"`. Expected: FAIL (a form exists).
- [ ] **Step 3: Implement** the three edits above.
- [ ] **Step 4: Run** `npx vitest run "app/(root)" app/Homepage`. Expected: all pass, including `blockedAutoplay` and `homepageVideos`.

---

### Task 4: Remove fake data from the admin settlements screen (frontend)

**Files** (repo `C:\dev\enunas`):
- Modify: `app/(dashboard)/dashboard/admin/_components/Settlements.tsx`
- Test: `app/(dashboard)/dashboard/admin/_components/Settlements.test.tsx` (create; mock `@/lib/api/modules/settlementApi` the way `BrandShippingProfile.test.tsx` mocks its API)

The full list of what goes and what stays is in the handoff, section 2.

- [ ] **Step 1: Write the failing tests:**
  - `emptyBackend_showsEmptyState_noSeededBrands`: `getSettlements` resolves `[]` → none of the brand names from `SEED_OPEN` appear (take two names from the current file), and no text `Vorschaudaten`.
  - `backendError_showsError_noRows`: `getSettlements` rejects → an error message is shown, and no seeded brand names appear.
  - `clearsLegacySeedKeysOnLoad`: set `localStorage` keys `enunas_admin_settlements_open`, `_settled`, `_trend`, `_ver` (with `_ver='v3'`) before render; after render, `_open`, `_trend` and `_ver` are null, and `_settled` is null or holds no seeded brand.
  - `settleSuccess_movesRowToSettledArchive`: `getSettlements` resolves one row, `markSettled` resolves; after confirming, the row is gone from the open list and `markSettled` was called with `(brandId, period, ref)`.
- [ ] **Step 2: Run** `npx vitest run "app/(dashboard)/dashboard/admin/_components/Settlements.test.tsx"`. Expected: the first three FAIL.
- [ ] **Step 3: Implement.** Delete `SEED_OPEN`, `SEED_SETTLED`, `TREND_DATA`, `CommissionTrend` and its toggle/section, `SEED_VERSION`, `LS_TREND_KEY`, `LS_VER_KEY`, the seed effect, `usingMock`, its banner, and the mock branch in `handleMarkSettled`. The open tab loads only `getSettlements`, and on error shows `setError(...)`. Add a one-time cleanup on mount that removes the four legacy keys if `_ver` exists. The settled tab reads the archive written by `persistSettled`, under its existing key, plus the note `Nur in diesem Browser gespeichert. Maßgeblich ist lexoffice.`. Remove KPIs that only read seeded data.
- [ ] **Step 4: Run** `npx vitest run "app/(dashboard)"`, then `npm run build`. Expected: all pass, and the build succeeds with no unused-variable type errors.
