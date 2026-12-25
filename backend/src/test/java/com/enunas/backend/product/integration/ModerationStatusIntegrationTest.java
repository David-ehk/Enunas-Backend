package com.enunas.backend.product.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

/** Hiding or rejecting a product is the admin's verdict: the brand cannot leave it, by any route. */
@SuppressWarnings("rawtypes")
class ModerationStatusIntegrationTest extends AbstractDiscountIntegrationTest {

    private String admin;
    private String brand;
    private long product;

    @BeforeEach
    void seed() {
        seedAdmin();
        admin = login("admin@it.local", "Admin123!");
        BrandFixture acme = seedBrand("Acme", "acme", "0.15");
        brand = login("acme@it.local", "Brand123!");
        product = jdbc.queryForObject("SELECT product_id FROM listings WHERE id = ?", Long.class,
                seedListing(acme.brand(), acme.user(), "100.00", 5));
    }

    @ParameterizedTest
    @CsvSource({
            "hide,   SUSPENDED, INACTIVE", "hide,   SUSPENDED, ARCHIVED", "hide,   SUSPENDED, ACTIVE",
            "reject, REJECTED,  INACTIVE", "reject, REJECTED,  ARCHIVED", "reject, REJECTED,  ACTIVE"})
    void brand_cannotChangeStatusOfModeratedProduct(String verdict, String status, String target) {
        moderate(verdict);

        // The name shows that a refused request saves nothing at all.
        ResponseEntity<Map> resp = brandUpdate(Map.of("status", target, "name", "Renamed"));

        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(409);
        assertThat(resp.getBody().get("message")).isEqualTo(
                "Dieses Produkt wurde von Enunas gesperrt oder abgelehnt. Nur Enunas kann den Status ändern.");
        assertThat(status()).isEqualTo(status);
        assertThat(name()).isNotEqualTo("Renamed");
    }

    @Test
    void brand_canStillEditOtherFieldsOfHiddenProduct() {
        moderate("hide");

        assertOk(brandUpdate(Map.of("name", "Renamed")));

        assertThat(name()).isEqualTo("Renamed");
        assertThat(status()).isEqualTo("SUSPENDED");
    }

    @Test
    void admin_canReactivateHiddenProduct() {
        moderate("hide");
        moderate("approve");
        assertThat(status()).isEqualTo("ACTIVE");

        moderate("hide");
        assertOk(call(PATCH, "/admin/products/" + product, admin, Map.of("status", "ACTIVE")));
        assertThat(status()).isEqualTo("ACTIVE");
    }

    @Test
    void brand_canStillPauseAndResumeOwnProduct() {
        assertOk(brandUpdate(Map.of("status", "INACTIVE")));
        assertThat(status()).isEqualTo("INACTIVE");
        assertOk(brandUpdate(Map.of("status", "ACTIVE")));
        assertThat(status()).isEqualTo("ACTIVE");
    }

    /** The brand saves in the moment the admin hides: the verdict must survive both kinds of update. */
    @ParameterizedTest
    @CsvSource({"name, Renamed, 200", "status, INACTIVE, 409"})
    void hideDuringABrandUpdate_staysHidden(String field, String value, int expected) throws Exception {
        ResponseEntity<Map> resp = requestDuringUpdate("UPDATE products SET status = 'SUSPENDED' WHERE id = ?",
                product, () -> brandUpdate(Map.of(field, value)));

        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(expected);
        assertThat(status()).isEqualTo("SUSPENDED");
    }

    /** The admin corrects a text in the moment the brand pauses the product: it must not go on sale again. */
    @Test
    void adminEditDuringTheBrandsPause_keepsTheProductPaused() throws Exception {
        assertOk(requestDuringUpdate("UPDATE products SET status = 'INACTIVE' WHERE id = ?", product,
                () -> call(PATCH, "/admin/products/" + product, admin, Map.of("name", "Renamed"))));

        assertThat(status()).isEqualTo("INACTIVE");
        assertThat(name()).isEqualTo("Renamed");
    }

    @Test
    void adminHideDuringABrandUpdate_keepsTheBrandsText() throws Exception {
        assertOk(requestDuringUpdate("UPDATE products SET name = 'Renamed' WHERE id = ?", product,
                () -> call(POST, "/admin/products/" + product + "/hide", admin, Map.of())));

        assertThat(status()).isEqualTo("SUSPENDED");
        assertThat(name()).isEqualTo("Renamed");
    }

    @ParameterizedTest
    @CsvSource({"approve, ACTIVE", "reject, REJECTED"})
    void adminVerdictDuringABrandUpdate_keepsTheBrandsText(String verdict, String status) throws Exception {
        assertOk(requestDuringUpdate("UPDATE products SET name = 'Renamed' WHERE id = ?", product,
                () -> call(POST, "/admin/products/" + product + "/" + verdict, admin, Map.of())));

        assertThat(status()).isEqualTo(status);
        assertThat(name()).isEqualTo("Renamed");
    }

    /** Two clicks on delete: one deletes, the other finds nothing. */
    @Test
    void twoDeletesAtOnce_theSecondAnswers404() throws Exception {
        jdbc.update("DELETE FROM listings WHERE product_id = ?", product); // a listing refuses the delete

        var answers = requestDuringUpdate("UPDATE products SET name = 'Renamed' WHERE id = ?", product, () -> {
            var other = CompletableFuture.supplyAsync(this::deleteAsAdmin);
            return List.of(deleteAsAdmin(), other.join());
        });

        assertThat(answers).containsExactlyInAnyOrder(204, 404);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────────────────

    private void moderate(String action) {
        assertOk(call(POST, "/admin/products/" + product + "/" + action, admin, Map.of()));
    }

    private int deleteAsAdmin() {
        return call(HttpMethod.DELETE, "/admin/products/" + product, admin, null).getStatusCode().value();
    }

    private ResponseEntity<Map> brandUpdate(Map<String, String> body) {
        return call(PUT, "/products/update/" + product, brand, body);
    }

    private ResponseEntity<Map> call(HttpMethod method, String path, String token, Object body) {
        return rest.exchange(path, method, new HttpEntity<>(body, auth(token)), Map.class);
    }

    private static void assertOk(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(200);
    }

    private String status() {
        return jdbc.queryForObject("SELECT status FROM products WHERE id = ?", String.class, product);
    }

    private String name() {
        return jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, product);
    }
}
