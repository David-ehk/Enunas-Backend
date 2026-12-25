package com.enunas.backend.brandpartner.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** The brand's profile and the admin's status share one row: saving one must not write the other back. */
@SuppressWarnings("rawtypes")
class BrandStatusRaceIntegrationTest extends AbstractDiscountIntegrationTest {

    @Autowired private TransactionTemplate transactions;

    private long brandId;

    @BeforeEach
    void seed() {
        seedAdmin();
        brandId = seedBrand("Acme", "acme", "0.15").brand().getId();
    }

    @Test
    void profileSaveDuringSuspension_keepsTheBrandSuspended() throws Exception {
        String brand = login("acme@it.local", "Brand123!");

        assertOk(requestDuringUpdate("UPDATE brand_partners SET status = 'SUSPENDED', approved = false WHERE id = ?",
                brandId, () -> call(HttpMethod.PATCH, "/brandpartner/me", brand, Map.of("returnStreet", "Neue Str. 1"))));

        assertBrand("SUSPENDED", false, "Neue Str. 1");
    }

    @Test
    void suspensionDuringProfileSave_keepsTheProfile() throws Exception {
        String admin = login("admin@it.local", "Admin123!");

        assertOk(requestDuringUpdate("UPDATE brand_partners SET return_street = 'Neue Str. 1' WHERE id = ?",
                brandId, () -> call(HttpMethod.POST, "/admin/brands/" + brandId + "/suspend", admin, null)));

        assertBrand("SUSPENDED", false, "Neue Str. 1");
    }

    @Test
    void rejectDuringApproval_isRefusedAndTheBrandStaysApproved() throws Exception {
        String admin = login("admin@it.local", "Admin123!");
        jdbc.update("UPDATE brand_partners SET status = 'PENDING_REVIEW', approved = false WHERE id = ?", brandId);

        ResponseEntity<Map> reject = requestDuringUpdate(
                "UPDATE brand_partners SET status = 'ACTIVE', approved = true WHERE id = ?",
                brandId, () -> call(HttpMethod.POST, "/admin/brands/" + brandId + "/reject", admin, null));

        assertThat(reject.getStatusCode().value()).as("%s", reject.getBody()).isEqualTo(409);
        assertBrand("ACTIVE", true, null);
    }

    /** A slow tax office check holds the row for up to 15 seconds; whoever waits must not hold a connection that long. */
    @ParameterizedTest
    @ValueSource(strings = {"brand saves its profile", "admin suspends", "admin saves master data", "admin sends a reminder"})
    void requestOnALockedBrand_givesUpAndAsksToTryAgain(String who) throws Exception {
        String admin = login("admin@it.local", "Admin123!");
        String brand = login("acme@it.local", "Brand123!");
        seedListing(brandPartnerRepository.findById(brandId).orElseThrow(),
                userRepository.findByEmail("acme@it.local").orElseThrow(), "10.00", 1);
        jdbc.update("UPDATE products SET status = 'ACTIVE'");

        ResponseEntity<Map> resp = transactions.execute(tx -> {
            jdbc.queryForList("SELECT id FROM brand_partners WHERE id = ? FOR NO KEY UPDATE", brandId);
            return CompletableFuture.supplyAsync(() -> switch (who) {
                case "brand saves its profile" ->
                        call(HttpMethod.PATCH, "/brandpartner/me", brand, Map.of("returnStreet", "Neue Str. 1"));
                case "admin suspends" -> call(HttpMethod.POST, "/admin/brands/" + brandId + "/suspend", admin, null);
                case "admin saves master data" -> call(HttpMethod.PATCH, "/admin/brands/" + brandId, admin, Map.of(
                        "legalName", "Acme GmbH", "addressStreet", "Weg 1", "addressPostalCode", "10115",
                        "addressCity", "Berlin", "addressCountry", "DE"));
                default -> call(HttpMethod.POST, "/admin/brands/" + brandId + "/safety-reminder", admin, null);
            }).orTimeout(10, TimeUnit.SECONDS).join();
        });

        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(409);
        assertThat(resp.getBody()).containsEntry("message",
                "Diese Marke wird gerade geändert. Bitte versuche es in einem Moment noch einmal.");
        assertBrand("ACTIVE", true, null);
    }

    private ResponseEntity<Map> call(HttpMethod method, String path, String token, Object body) {
        return rest.exchange(path, method, new HttpEntity<>(body, auth(token)), Map.class);
    }

    private static void assertOk(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(200);
    }

    private void assertBrand(String status, boolean approved, String returnStreet) {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, approved, return_street FROM brand_partners WHERE id = ?", brandId);
        assertThat(row).containsEntry("status", status).containsEntry("approved", approved)
                .containsEntry("return_street", returnStreet);
    }
}
