package com.enunas.backend.product.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.product.Product;
import com.enunas.backend.product.productlisting.ProductListing;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ProductSafetyIntegrationTest extends AbstractDiscountIntegrationTest {

    @Test
    @SuppressWarnings("unchecked")
    void singleProductCarriesProductSafety_listDoesNot() {
        BrandFixture brand = seedBrand("Acme", "acme", "0.15");
        long listingId = seedListing(brand.brand(), brand.user(), "89.00", 5);
        ProductListing listing = productListingRepository.findById(listingId).orElseThrow();
        Product product = productRepository.findById(listing.getProduct().getId()).orElseThrow();
        product.getOperators().setManufacturerName("Acme GmbH");
        product.setProducerGuaranteeYears(5);
        productRepository.saveAndFlush(product);

        Map<String, Object> single = rest.getForEntity("/products/" + product.getId(), Map.class).getBody();
        Map<String, Object> safety = (Map<String, Object>) single.get("productSafety");
        assertThat(safety.get("manufacturerName")).isEqualTo("Acme GmbH");
        assertThat(safety.get("complete")).isEqualTo(false);
        assertThat(safety).doesNotContainKey("missingFields");
        assertThat(single.get("producerGuaranteeYears")).isEqualTo(5);

        List<Map<String, Object>> rows = (List<Map<String, Object>>) rest.getForEntity("/products", Map.class)
                .getBody().get("content");
        Map<String, Object> row = rows.stream()
                .filter(p -> ((Number) p.get("id")).longValue() == product.getId()).findFirst().orElseThrow();
        assertThat(row.get("productSafety")).isNull();
        assertThat(row.get("producerGuaranteeYears")).isEqualTo(5);
    }
}
