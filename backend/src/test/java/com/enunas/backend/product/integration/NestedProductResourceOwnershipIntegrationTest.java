package com.enunas.backend.product.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Owning the product in the URL must not grant access to another product's listing or variant. */
class NestedProductResourceOwnershipIntegrationTest extends AbstractDiscountIntegrationTest {

    private long ownProduct;
    private long foreignListing;
    private long foreignVariant;

    @BeforeEach
    void seed() {
        BrandFixture mine = seedBrand("Mine", "mine", "0.15");
        BrandFixture other = seedBrand("Other", "other", "0.15");
        ownProduct = column("product_id", seedListing(mine.brand(), mine.user(), "50.00", 5));
        foreignListing = seedListing(other.brand(), other.user(), "100.00", 5);
        foreignVariant = column("variant_id", foreignListing);
    }

    @Test
    void cannotRepriceAForeignListing() {
        assertForbidden(HttpMethod.PUT, "/listings/" + foreignListing, Map.of("price", "1.00"));

        assertThat(jdbc.queryForObject("SELECT price FROM listings WHERE id = ?", String.class, foreignListing))
                .isEqualTo("100.00");
    }

    @Test
    void cannotDeleteAForeignListing() {
        assertForbidden(HttpMethod.DELETE, "/listings/" + foreignListing, null);

        assertThat(productListingRepository.existsById(foreignListing)).isTrue();
    }

    @Test
    void cannotRestockAForeignVariant() {
        assertForbidden(HttpMethod.PUT, "/variants/" + foreignVariant, Map.of("stockQuantity", 0));

        assertThat(productVariantRepository.findById(foreignVariant).orElseThrow().getStockQuantity()).isEqualTo(5);
    }

    @Test
    void cannotDeleteAForeignVariant() {
        // Without its listing the delete would succeed, so no foreign key can mask a missing check.
        jdbc.update("DELETE FROM listings WHERE id = ?", foreignListing);

        assertForbidden(HttpMethod.DELETE, "/variants/" + foreignVariant, null);

        assertThat(productVariantRepository.existsById(foreignVariant)).isTrue();
    }

    private void assertForbidden(HttpMethod method, String suffix, Map<String, Object> body) {
        HttpEntity<?> request = new HttpEntity<>(body, auth(login("mine@it.local", "Brand123!")));
        assertThat(rest.exchange("/products/" + ownProduct + suffix, method, request, String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    private long column(String column, long listingId) {
        return jdbc.queryForObject("SELECT " + column + " FROM listings WHERE id = ?", Long.class, listingId);
    }
}
