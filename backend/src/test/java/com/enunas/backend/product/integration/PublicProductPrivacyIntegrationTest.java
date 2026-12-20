package com.enunas.backend.product.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** ISS-0057: the public product answers must not reveal the login email of the brand behind a product. */
class PublicProductPrivacyIntegrationTest extends AbstractDiscountIntegrationTest {

    @Test
    void publicProductAnswers_doNotContainTheBrandsEmail() {
        BrandFixture brand = seedBrand("Acme", "acme", "0.15");
        long listingId = seedListing(brand.brand(), brand.user(), "89.00", 5);
        long productId = productListingRepository.findById(listingId).orElseThrow().getProduct().getId();
        String name = jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, productId);

        for (String path : new String[]{"/products", "/products/" + productId}) {
            assertThat(rest.getForEntity(path, String.class).getBody()).as(path)
                    .contains(name)
                    .doesNotContain(brand.user().getEmail())
                    .doesNotContain("creatorEmail");
        }
    }
}
