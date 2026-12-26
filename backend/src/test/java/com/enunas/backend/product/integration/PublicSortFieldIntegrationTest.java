package com.enunas.backend.product.integration;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The order of a list tells something about the field it is sorted by, so only harmless fields may be used. */
class PublicSortFieldIntegrationTest extends AbstractDiscountIntegrationTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "/products?", "/products/search?keyword=Prod&", "/products/category/CLOTHING?",
            "/products/color-family/BLACK?", "/listings?"})
    void publicList_refusesABrandField_andStillSortsByAnAllowedOne(String path) {
        BrandPartner a = seedBrand("Alpha", "alpha", "0.15").brand();
        BrandPartner b = seedBrand("Beta", "beta", "0.15").brand();
        long first = seedListing(a, a.getUser(), "10.00", 5);
        long second = seedListing(b, b.getUser(), "20.00", 5);
        boolean listings = path.startsWith("/listings");
        long firstId = listings ? first : productOf(first);
        long secondId = listings ? second : productOf(second);

        String secret = listings ? "product.brand.taxNumber" : "brand.taxNumber";
        assertThat(get(path + "sort=" + secret + ",asc", null).getStatusCode().value()).isEqualTo(400);
        // One allowed field must not let a second one through.
        assertThat(get(path + "sort=id,asc&sort=" + secret + ",asc", null).getStatusCode().value()).isEqualTo(400);

        assertThat(ids(get(path + "sort=id,asc", null))).containsExactly(firstId, secondId);
        assertThat(ids(get(path + "sort=createdAt,desc", null))).containsExactly(secondId, firstId);
    }

    @Test
    void orderLists_refuseAForeignField_andStillSortByDate() {
        BrandPartner a = seedBrand("Alpha", "alpha", "0.15").brand();
        seedCustomer();
        long listing = seedListing(a, a.getUser(), "10.00", 5);
        String customer = login("customer@it.local", "Customer123!");
        String brand = login("alpha@it.local", "Brand123!");
        long first = orderId(postOrder(customer, null, List.of(item(listing, 1))));
        long second = orderId(postOrder(customer, null, List.of(item(listing, 1))));
        confirmPaid(first);
        confirmPaid(second);

        for (Map.Entry<String, String> list : Map.of("/orders/me", customer, "/brand/orders", brand).entrySet()) {
            // The total covers the other brands on the order too, so a brand must not sort by it either.
            for (String field : List.of("buyer.email", "total")) {
                assertThat(get(list.getKey() + "?sort=" + field + ",asc", list.getValue()).getStatusCode().value())
                        .as("%s by %s", list.getKey(), field).isEqualTo(400);
            }
            assertThat(ids(get(list.getKey() + "?sort=createdAt,desc", list.getValue())))
                    .as(list.getKey()).containsExactly(second, first);
        }
    }

    private long productOf(long listingId) {
        return jdbc.queryForObject("SELECT product_id FROM listings WHERE id = ?", Long.class, listingId);
    }

    private ResponseEntity<Map> get(String path, String token) {
        return rest.exchange(path, HttpMethod.GET, token == null ? null : new HttpEntity<>(auth(token)), Map.class);
    }

    @SuppressWarnings("unchecked")
    private List<Long> ids(ResponseEntity<Map> page) {
        assertThat(page.getStatusCode().value()).as("body: %s", page.getBody()).isEqualTo(200);
        return ((List<Map<String, Object>>) page.getBody().get("content")).stream()
                .map(row -> ((Number) row.get("id")).longValue()).toList();
    }
}
