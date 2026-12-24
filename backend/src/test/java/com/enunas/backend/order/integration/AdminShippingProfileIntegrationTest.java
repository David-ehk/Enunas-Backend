package com.enunas.backend.order.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("rawtypes")
class AdminShippingProfileIntegrationTest extends AbstractDiscountIntegrationTest {

    @Test
    void adminSetsShippingProfile_thenCheckoutUsesIt() {
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        seedCustomer();
        long listingA = seedListing(a.brand(), a.user(), "100.00", 10);
        String adminToken = login("admin@it.local", "Admin123!");
        String custToken = login("customer@it.local", "Customer123!");

        ResponseEntity<Map> resp = rest.exchange(
                "/admin/brands/" + a.brand().getId() + "/shipping-profile",
                HttpMethod.PATCH,
                new HttpEntity<>(Map.of("shippingCost", 6.99, "originCountry", "DE"), auth(adminToken)),
                Map.class);
        assertThat(resp.getStatusCode().value()).isEqualTo(200);

        long oid = orderId(postOrder(custToken, null, List.of(item(listingA, 1))));

        BigDecimal amount = jdbc.queryForObject(
                "SELECT amount FROM order_shipping_snapshots WHERE order_id = ?", BigDecimal.class, oid);
        assertThat(amount).isEqualByComparingTo("6.99");

        BigDecimal storedCost = jdbc.queryForObject(
                "SELECT shipping_cost FROM brand_shipping_profiles WHERE brand_id = ?",
                BigDecimal.class, a.brand().getId());
        assertThat(storedCost).isEqualByComparingTo("6.99");
    }

    @Test
    void adminSetsExplicitFreeShipping_zeroIsDistinctFromUnset() {
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        seedCustomer();
        long listingA = seedListing(a.brand(), a.user(), "100.00", 10);
        String adminToken = login("admin@it.local", "Admin123!");
        String custToken = login("customer@it.local", "Customer123!");

        rest.exchange("/admin/brands/" + a.brand().getId() + "/shipping-profile", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("shippingCost", 0.00), auth(adminToken)), Map.class);

        long oid = orderId(postOrder(custToken, null, List.of(item(listingA, 1))));

        Map<String, Object> snapshot = jdbc.queryForMap(
                "SELECT amount, calculation_method FROM order_shipping_snapshots WHERE order_id = ?", oid);
        assertThat((BigDecimal) snapshot.get("amount")).isEqualByComparingTo("0.00");
        assertThat(snapshot.get("calculation_method")).isEqualTo("BRAND_FREE_SHIPPING");
    }

    /**
     * Pins the FULL-REPLACE contract of {@code PATCH /admin/brands/{id}/shipping-profile}.
     *
     * <p>Despite the PATCH verb this endpoint is not a partial update: {@code SetShippingProfileDto}
     * cannot distinguish "field absent from JSON" from "field explicitly null", so an omitted field
     * arrives as {@code null} and CLEARS the stored value. A second PATCH carrying only
     * {@code originCountry} therefore wipes a previously configured {@code shippingCost}, and the
     * brand falls back to the platform GLOBAL_DEFAULT rate.
     *
     * <p>This test exists so that behaviour is an intentional, visible contract rather than a silent
     * surprise — and so any future move to real presence-tracking has to fail here first, loudly,
     * instead of quietly changing what admins' existing requests do. See
     * {@code AdminService#setBrandShippingProfile}'s javadoc.
     */
    @Test
    void patchOmittingShippingCost_clearsIt_fullReplaceContract() {
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        seedCustomer();
        long listingA = seedListing(a.brand(), a.user(), "100.00", 10);
        String adminToken = login("admin@it.local", "Admin123!");
        String custToken = login("customer@it.local", "Customer123!");

        // 1. Configure a real flat rate.
        ResponseEntity<Map> first = rest.exchange(
                "/admin/brands/" + a.brand().getId() + "/shipping-profile", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("shippingCost", 9.99, "originCountry", "DE"), auth(adminToken)), Map.class);
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(jdbc.queryForObject(
                "SELECT shipping_cost FROM brand_shipping_profiles WHERE brand_id = ?",
                BigDecimal.class, a.brand().getId())).isEqualByComparingTo("9.99");

        // 2. Second PATCH sends ONLY originCountry — shippingCost is omitted.
        ResponseEntity<Map> second = rest.exchange(
                "/admin/brands/" + a.brand().getId() + "/shipping-profile", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("originCountry", "AT"), auth(adminToken)), Map.class);
        assertThat(second.getStatusCode().value()).isEqualTo(200);

        // 3. Full-replace: the omitted fields are now NULL, the sent one took effect.
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT shipping_cost, origin_country FROM brand_shipping_profiles WHERE brand_id = ?",
                a.brand().getId());
        assertThat(row.get("shipping_cost")).as("omitted field is cleared, not preserved").isNull();
        assertThat(row.get("origin_country")).isEqualTo("AT");

        // 4. Consequence: the brand now bills the platform GLOBAL_DEFAULT rate, not its own 9.99.
        long oid = orderId(postOrder(custToken, null, List.of(item(listingA, 1))));
        Map<String, Object> snapshot = jdbc.queryForMap(
                "SELECT amount, calculation_method FROM order_shipping_snapshots WHERE order_id = ?", oid);
        assertThat((BigDecimal) snapshot.get("amount")).isEqualByComparingTo("4.99");
        assertThat(snapshot.get("calculation_method")).isEqualTo("GLOBAL_DEFAULT");
    }

    /**
     * Guards the entry point where a negative shipping cost would otherwise reach the system:
     * an admin PATCH. {@code SetShippingProfileDto.shippingCost} carries {@code @DecimalMin("0.00")}
     * — this pins that it's actually wired up ({@code @Valid} on the controller) and that a rejected
     * request never persists anything, rather than trusting the annotation is enforced.
     */
    @Test
    void adminAttemptsNegativeShippingCost_rejectedWithoutPersisting() {
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        String adminToken = login("admin@it.local", "Admin123!");

        ResponseEntity<Map> resp = rest.exchange(
                "/admin/brands/" + a.brand().getId() + "/shipping-profile",
                HttpMethod.PATCH,
                new HttpEntity<>(Map.of("shippingCost", -5.00), auth(adminToken)),
                Map.class);
        assertThat(resp.getStatusCode().value()).isEqualTo(400);

        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM brand_shipping_profiles WHERE brand_id = ?",
                Integer.class, a.brand().getId());
        assertThat(count).isEqualTo(0);
    }

    @Test
    void adminBrandList_carriesTheStoredShippingProfile_othersDoNot() {
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        seedBrand("BrandB", "brand-b", "0.18");
        String adminToken = login("admin@it.local", "Admin123!");
        rest.exchange("/admin/brands/" + a.brand().getId() + "/shipping-profile", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("shippingCost", 0, "freeShippingThreshold", 80, "originCountry", "AT"),
                        auth(adminToken)), Map.class);

        Map<?, ?> page = rest.exchange("/admin/brands", HttpMethod.GET,
                new HttpEntity<>(auth(adminToken)), Map.class).getBody();
        Map<String, Map<?, ?>> profiles = new HashMap<>();
        for (Object o : (List<?>) page.get("content")) {
            Map<?, ?> brand = (Map<?, ?>) o;
            profiles.put((String) brand.get("brandName"), (Map<?, ?>) brand.get("shippingProfile"));
        }

        Map<?, ?> stored = profiles.get("BrandA");
        assertThat(stored).isNotNull();
        assertThat(((Number) stored.get("shippingCost")).doubleValue()).isZero();
        assertThat(((Number) stored.get("freeShippingThreshold")).doubleValue()).isEqualTo(80.0);
        assertThat(stored.get("originCountry")).isEqualTo("AT");
        // No profile row: the object is there, so "not set" differs from "not sent".
        assertThat(profiles.get("BrandB")).isNotNull();
        assertThat(profiles.get("BrandB").get("shippingCost")).isNull();

        // Since 2026-12-24 another brand gets no profile at all, so nothing of it can leak either.
        ResponseEntity<Map> seenByOtherBrand = rest.exchange("/brandpartner/" + a.brand().getId(), HttpMethod.GET,
                new HttpEntity<>(auth(login("brand-b@it.local", "Brand123!"))), Map.class);
        assertThat(seenByOtherBrand.getStatusCode().value()).isEqualTo(404);
        assertThat(seenByOtherBrand.getBody().containsKey("shippingProfile")).isFalse();
    }

    /** Delivery days belong to the brand: the admin's full-replace save neither clears nor sets them. */
    @Test
    void adminSave_keepsTheDeliveryDaysTheBrandSet() {
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        String adminToken = login("admin@it.local", "Admin123!");
        rest.exchange("/brandpartner/me", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("avgShippingDays", 5), auth(login("brand-a@it.local", "Brand123!"))), Map.class);

        ResponseEntity<Map> resp = rest.exchange("/admin/brands/" + a.brand().getId() + "/shipping-profile",
                HttpMethod.PATCH, new HttpEntity<>(Map.of("shippingCost", 3.50, "avgShippingDays", 9),
                        auth(adminToken)), Map.class);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT avg_shipping_days FROM brand_shipping_profiles WHERE brand_id = ?",
                Integer.class, a.brand().getId())).isEqualTo(5);
        assertThat(((Map<?, ?>) resp.getBody().get("shippingProfile")).get("avgShippingDays")).isEqualTo(5);
    }
}
