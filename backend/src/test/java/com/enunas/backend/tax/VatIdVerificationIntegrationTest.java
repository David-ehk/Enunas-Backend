package com.enunas.backend.tax;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.user.Role;
import com.enunas.backend.user.User;
import com.enunas.backend.brandpartner.BrandPartner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class VatIdVerificationIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final FakeEvatr EVATR = new FakeEvatr();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("app.tax.evatr-base-url", EVATR::baseUrl);
        r.add("app.tax.own-vat-id", () -> "DE123456789");
    }

    @BeforeEach
    void reset() { EVATR.reset(); }

    private long seedBrandWithVatId(boolean pending) {
        User u = seedUser("vat-brand@it.local", "Brand123!", Role.BRAND_PARTNER);
        BrandPartner b = brandPartnerRepository.save(BrandPartner.builder().user(u)
                .brandName("Vat Brand").slug("vat-brand").vatId("FR12345678901")
                .legalName("Acme SARL").addressCity("Paris").build());
        return b.getId();
    }

    @SuppressWarnings("rawtypes")
    private ResponseEntity<Map> post(String path, String token) {
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(auth(token)), Map.class);
    }

    @Test
    void adminVerify_storesTimestampAndRawAnswer_andExposesIt() {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        var resp = post("/admin/brands/" + id + "/verify-vat-id", login("admin@it.local", "Admin123!"));
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody().get("vatIdVerifiedAt")).isNotNull();
        assertThat((String) resp.getBody().get("vatIdVerificationResult")).contains("evatr-0000");
        assertThat(brandPartnerRepository.findById(id).orElseThrow().getVatIdVerificationResult())
                .isEqualTo(FakeEvatr.VALID);
    }

    @Test
    void adminVerify_upstream503_is502_andStoresNothing() {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        EVATR.status = 503;
        var resp = post("/admin/brands/" + id + "/verify-vat-id", login("admin@it.local", "Admin123!"));
        assertThat(resp.getStatusCode().value()).isEqualTo(502);
        assertThat(brandPartnerRepository.findById(id).orElseThrow().getVatIdVerifiedAt()).isNull();
    }

    @Test
    void approve_verifiesVatId() {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        post("/admin/brands/" + id + "/approve", login("admin@it.local", "Admin123!"));
        assertThat(brandPartnerRepository.findById(id).orElseThrow().getVatIdVerifiedAt()).isNotNull();
    }

    @Test
    void approve_withUpstreamDown_stillApproves() {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        EVATR.status = 503;
        var resp = post("/admin/brands/" + id + "/approve", login("admin@it.local", "Admin123!"));
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        BrandPartner b = brandPartnerRepository.findById(id).orElseThrow();
        assertThat(b.isApproved()).isTrue();
        assertThat(b.getVatIdVerifiedAt()).isNull();
    }

    @Test
    void brandPatch_changingVatId_triggersVerification_unchangedDoesNot() {
        long id = seedBrandWithVatId(true);
        String token = login("vat-brand@it.local", "Brand123!");
        rest.exchange("/brandpartner/me", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("vatId", "FR12345678901"), auth(token)), Map.class);
        assertThat(EVATR.calls.get()).isZero();
        var resp = rest.exchange("/brandpartner/me", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("vatId", "FR99999999999"), auth(token)), Map.class);
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(EVATR.calls.get()).isEqualTo(1);
        assertThat(brandPartnerRepository.findById(id).orElseThrow().getVatIdVerifiedAt()).isNotNull();
    }

    // ===== Two requests at once: the tax office is asked while the brand's row is being changed =====

    /** The proof must belong to the stored number, whoever changes the number while the old one is checked. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void newVatIdDuringTheAdminsCheck_getsItsOwnProof(boolean changedByBrand) throws Exception {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        String admin = login("admin@it.local", "Admin123!");
        EVATR.body = "{\"status\":\"evatr-0000\",\"asked\":\"{asked}\"}";

        var responses = secondDuringCheckOfFirst(
                () -> post("/admin/brands/" + id + "/verify-vat-id", admin),
                newVatId(id, admin, changedByBrand), () -> { });

        assertThat(responses).allSatisfy(r -> assertThat(r.getStatusCode().value()).isEqualTo(200));
        Map<String, Object> row = vatRow(id);
        assertThat(row).containsEntry("vat_id", "FR99999999999");
        assertThat((String) row.get("vat_id_verification_result")).contains("FR99999999999");
    }

    /** The other order: the check of the new number fails, so no proof may be left, not even the old number's. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void adminsCheckDuringAVatIdChange_leavesNoProofOfTheOldNumber(boolean changedByBrand) throws Exception {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        String admin = login("admin@it.local", "Admin123!");

        var responses = secondDuringCheckOfFirst(
                newVatId(id, admin, changedByBrand),
                () -> post("/admin/brands/" + id + "/verify-vat-id", admin), () -> EVATR.status = 503);

        assertThat(responses.get(0).getStatusCode().value()).isEqualTo(200);
        assertThat(vatRow(id)).containsEntry("vat_id", "FR99999999999")
                .containsEntry("vat_id_verified_at", null).containsEntry("vat_id_verification_result", null);
    }

    /** The admin's proof is written while the brand's change waits, and the check of the new number then fails. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void newVatIdDuringTheAdminsCheck_whoseOwnCheckFails_leavesNoProof(boolean changedByBrand) throws Exception {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        String admin = login("admin@it.local", "Admin123!");

        var responses = secondDuringCheckOfFirst(
                () -> post("/admin/brands/" + id + "/verify-vat-id", admin),
                newVatId(id, admin, changedByBrand),
                () -> EVATR.duringNextCall.set(() -> EVATR.status = 503));

        assertThat(responses).allSatisfy(r -> assertThat(r.getStatusCode().value()).isEqualTo(200));
        assertThat(EVATR.calls.get()).isEqualTo(2);
        assertThat(vatRow(id)).containsEntry("vat_id", "FR99999999999")
                .containsEntry("vat_id_verified_at", null).containsEntry("vat_id_verification_result", null);
    }

    /** Selling goes on while the tax office is slow: new rows that refer to the brand do not wait for it. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void newProductDuringTheTaxOfficeCheck_doesNotWait(boolean changedByBrand) throws Exception {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        BrandPartner brand = brandPartnerRepository.findById(id).orElseThrow();
        User owner = userRepository.findByEmail("vat-brand@it.local").orElseThrow();
        var change = newVatId(id, login("admin@it.local", "Admin123!"), changedByBrand);
        var duringTheCheck = new CompletableFuture<Long>();
        EVATR.duringNextCall.set(() -> {
            try {
                duringTheCheck.complete(CompletableFuture.supplyAsync(() -> seedListing(brand, owner, "10.00", 1))
                        .get(5, TimeUnit.SECONDS));
            } catch (Exception e) {
                duringTheCheck.completeExceptionally(e);
            }
        });

        assertThat(change.get().getStatusCode().value()).isEqualTo(200);

        assertThat(duringTheCheck).succeedsWithin(1, TimeUnit.SECONDS);
    }

    @Test
    void suspendDuringTheChecksOfAnApproval_wins() throws Exception {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        String admin = login("admin@it.local", "Admin123!");

        var responses = secondDuringCheckOfFirst(
                () -> post("/admin/brands/" + id + "/approve", admin),
                () -> post("/admin/brands/" + id + "/suspend", admin), () -> { });

        assertThat(responses).allSatisfy(r -> assertThat(r.getStatusCode().value()).isEqualTo(200));
        assertThat(vatRow(id)).containsEntry("status", "SUSPENDED").containsEntry("approved", false);
    }

    @Test
    void rejectDuringTheChecksOfAnApproval_isRefused() throws Exception {
        seedAdmin();
        long id = seedBrandWithVatId(true);
        String admin = login("admin@it.local", "Admin123!");

        var responses = secondDuringCheckOfFirst(
                () -> post("/admin/brands/" + id + "/approve", admin),
                () -> post("/admin/brands/" + id + "/reject", admin), () -> { });

        assertThat(responses).extracting(r -> r.getStatusCode().value()).containsExactly(200, 409);
        assertThat(vatRow(id)).containsEntry("status", "ACTIVE").containsEntry("approved", true);
    }

    /**
     * {@code second} starts while the tax office works on the number of {@code first}. The answer comes
     * once {@code second} waits for the brand's row or has ended; {@code beforeAnswer} can change it.
     */
    @SuppressWarnings("rawtypes")
    private List<ResponseEntity<Map>> secondDuringCheckOfFirst(Supplier<ResponseEntity<Map>> first,
            Supplier<ResponseEntity<Map>> second, Runnable beforeAnswer) throws Exception {
        var started = new CompletableFuture<CompletableFuture<ResponseEntity<Map>>>();
        EVATR.duringNextCall.set(() -> {
            var running = CompletableFuture.supplyAsync(second);
            started.complete(running);
            awaitRowWaitOrEnd("brand_partners", running);
            beforeAnswer.run();
        });
        ResponseEntity<Map> firstResponse = first.get();
        return List.of(firstResponse, started.get(1, TimeUnit.SECONDS).get(30, TimeUnit.SECONDS));
    }

    @SuppressWarnings("rawtypes")
    private Supplier<ResponseEntity<Map>> newVatId(long id, String admin, boolean byBrand) {
        if (byBrand) {
            String brand = login("vat-brand@it.local", "Brand123!");
            return () -> rest.exchange("/brandpartner/me", HttpMethod.PATCH,
                    new HttpEntity<>(Map.of("vatId", "FR99999999999"), auth(brand)), Map.class);
        }
        return () -> rest.exchange("/admin/brands/" + id, HttpMethod.PATCH, new HttpEntity<>(Map.of(
                "legalName", "Acme SARL", "addressStreet", "Rue 1", "addressPostalCode", "75001",
                "addressCity", "Paris", "addressCountry", "FR", "vatId", "FR99999999999"), auth(admin)), Map.class);
    }

    private Map<String, Object> vatRow(long id) {
        return jdbc.queryForMap("SELECT status, approved, vat_id, vat_id_verified_at, vat_id_verification_result "
                + "FROM brand_partners WHERE id = ?", id);
    }
}
