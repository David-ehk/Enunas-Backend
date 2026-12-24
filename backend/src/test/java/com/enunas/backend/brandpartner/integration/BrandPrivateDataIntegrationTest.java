package com.enunas.backend.brandpartner.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** A brand's private data (tax number, birth date, address, its codes) is for the brand and admins only. */
@SuppressWarnings({"rawtypes", "unchecked"})
class BrandPrivateDataIntegrationTest extends AbstractDiscountIntegrationTest {

    private BrandFixture a, b;
    private String tokenA, tokenB, admin, customer;

    @BeforeEach
    void shop() {
        a = seedBrand("BrandA", "brand-a", "0.18");
        b = seedBrand("BrandB", "brand-b", "0.18");
        jdbc.update("UPDATE brand_partners SET tax_number = 'TAX-A-1' WHERE id = ?", a.brand().getId());
        seedAdmin();
        seedCustomer();
        tokenA = login("brand-a@it.local", "Brand123!");
        tokenB = login("brand-b@it.local", "Brand123!");
        admin = login("admin@it.local", "Admin123!");
        customer = login("customer@it.local", "Customer123!");
    }

    @Test
    void fullProfile_isForTheBrandItselfAndAdmins() {
        for (String token : new String[]{tokenA, admin}) {
            ResponseEntity<Map> r = profile(token, a.brand().getId());
            assertThat(r.getStatusCode().value()).isEqualTo(200);
            assertThat(r.getBody().get("taxNumber")).isEqualTo("TAX-A-1");
        }
        assertThat(profile(customer, a.brand().getId()).getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void anotherBrand_getsTheAnswerOfABrandThatDoesNotExist() {
        long id = a.brand().getId();
        long unknown = 999_999L;
        ResponseEntity<Map> foreign = profile(tokenB, id);
        ResponseEntity<Map> none = profile(tokenB, unknown);

        assertThat(none.getStatusCode().value()).isEqualTo(404);
        assertThat(foreign.getStatusCode()).isEqualTo(none.getStatusCode());
        assertThat(foreign.getBody().keySet()).isEqualTo(none.getBody().keySet());
        assertThat(foreign.getBody().get("error")).isEqualTo(none.getBody().get("error"));
        assertThat(foreign.getBody().get("message")).isEqualTo("Brand not found with id: " + id);
        assertThat(none.getBody().get("message")).isEqualTo("Brand not found with id: " + unknown);
    }

    @Test
    void discountCodeOfOneBrand_isNotShownToTheOtherBrandOnTheOrder() {
        createBrandDiscount(tokenA, Map.of("code", "ONLYA15", "percent", 0.15));
        long la = seedListing(a.brand(), a.user(), "119.00", 5);
        long lb = seedListing(b.brand(), b.user(), "119.00", 5);
        confirmPaid(orderId(postOrder(customer, "ONLYA15", List.of(item(la, 1), item(lb, 1)))));

        Map own = brandOrder(tokenA);
        assertThat(own.get("discountCode")).isEqualTo("ONLYA15");
        assertThat(own.get("discountType")).isEqualTo("BRAND");
        assertThat(own.get("discountPercent")).isNotNull();

        Map other = brandOrder(tokenB);
        assertThat(other.get("discountCode")).isNull();
        assertThat(other.get("discountType")).isNull();
        assertThat(other.get("discountPercent")).isNull();
    }

    private ResponseEntity<Map> profile(String token, long id) {
        return rest.exchange("/brandpartner/" + id, HttpMethod.GET, new HttpEntity<>(null, auth(token)), Map.class);
    }

    private Map brandOrder(String token) {
        return ((List<Map>) rest.exchange("/brand/orders", HttpMethod.GET, new HttpEntity<>(null, auth(token)),
                Map.class).getBody().get("content")).get(0);
    }
}
