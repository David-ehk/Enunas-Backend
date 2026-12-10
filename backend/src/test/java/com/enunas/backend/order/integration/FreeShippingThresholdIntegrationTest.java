package com.enunas.backend.order.integration;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings({"rawtypes", "unchecked"})
class FreeShippingThresholdIntegrationTest extends AbstractReturnRefundIntegrationTest {

    private ResponseEntity<Map> setProfile(String adminToken, long brandId, Double cost, Double threshold) {
        Map<String, Object> body = new HashMap<>();
        body.put("shippingCost", cost);
        body.put("freeShippingThreshold", threshold);
        return rest.exchange("/admin/brands/" + brandId + "/shipping-profile", HttpMethod.PATCH,
                new HttpEntity<>(body, auth(adminToken)), Map.class);
    }

    private Map<String, Object> snapshot(long orderId) {
        return jdbc.queryForMap(
                "SELECT amount, calculation_method FROM order_shipping_snapshots WHERE order_id = ?", orderId);
    }

    @Test
    void thresholdReached_shippingIsFreeAndMethodRecorded() {
        seedAdmin();
        seedCustomer();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        long listing = seedListing(a.brand(), a.user(), "100.00", 10);
        String admin = login("admin@it.local", "Admin123!");
        String cust = login("customer@it.local", "Customer123!");
        assertThat(setProfile(admin, a.brand().getId(), 6.99, 100.00).getStatusCode().value()).isEqualTo(200);

        long oid = orderId(postOrder(cust, null, List.of(item(listing, 1))));

        Map<String, Object> s = snapshot(oid);
        assertThat((BigDecimal) s.get("amount")).isEqualByComparingTo("0.00");
        assertThat(s.get("calculation_method")).isEqualTo("BRAND_FREE_SHIPPING_THRESHOLD");
    }

    @Test
    void discountPushesSubtotalBelowThreshold_flatRateApplies() {
        seedAdmin();
        seedCustomer();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        long listing = seedListing(a.brand(), a.user(), "100.00", 10);
        String admin = login("admin@it.local", "Admin123!");
        String cust = login("customer@it.local", "Customer123!");
        assertThat(setProfile(admin, a.brand().getId(), 6.99, 100.00).getStatusCode().value()).isEqualTo(200);
        assertThat(createAdminDiscount(admin, Map.of("code", "TEN", "percent", 0.10)).getStatusCode().value())
                .isEqualTo(201);

        long oid = orderId(postOrder(cust, "TEN", List.of(item(listing, 1))));

        Map<String, Object> s = snapshot(oid);
        assertThat((BigDecimal) s.get("amount")).isEqualByComparingTo("6.99");
        assertThat(s.get("calculation_method")).isEqualTo("BRAND_FLAT_RATE");
    }

    @Test
    void adminPatch_thresholdBelowMinimumRejected_omittedClears() {
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        String admin = login("admin@it.local", "Admin123!");
        assertThat(setProfile(admin, a.brand().getId(), 5.00, 0.0).getStatusCode().value()).isEqualTo(400);

        assertThat(setProfile(admin, a.brand().getId(), 5.00, 80.00).getStatusCode().value()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT free_shipping_threshold FROM brand_shipping_profiles "
                + "WHERE brand_id = ?", BigDecimal.class, a.brand().getId())).isEqualByComparingTo("80.00");

        assertThat(setProfile(admin, a.brand().getId(), 5.00, null).getStatusCode().value()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT free_shipping_threshold FROM brand_shipping_profiles "
                + "WHERE brand_id = ?", BigDecimal.class, a.brand().getId())).isNull();
    }

    @Test
    void publicBrandProfile_exposesShippingCostAndThreshold() {
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        String admin = login("admin@it.local", "Admin123!");

        Map noProfile = (Map) rest.getForEntity("/brands/slug/brand-a/public-profile", Map.class).getBody().get("shipping");
        assertThat(new BigDecimal(noProfile.get("cost").toString())).isEqualByComparingTo("4.99");
        assertThat(noProfile.get("freeShippingThreshold")).isNull();

        setProfile(admin, a.brand().getId(), 5.00, 100.00);
        Map shipping = (Map) rest.getForEntity("/brands/slug/brand-a/public-profile", Map.class).getBody().get("shipping");
        assertThat(new BigDecimal(shipping.get("cost").toString())).isEqualByComparingTo("5.00");
        assertThat(new BigDecimal(shipping.get("freeShippingThreshold").toString())).isEqualByComparingTo("100.00");
    }

    /** Shipping was free at order time; returning one line (dropping the brand below the threshold) never
     *  recomputes or deducts shipping: the refund is exactly the item's customer-paid amount. */
    @Test
    void returnDroppingBrandBelowThreshold_refundsItemOnly_noShippingRecomputed() {
        seedAdmin();
        seedCustomer();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        long la1 = seedListing(a.brand(), a.user(), "119.00", 5);
        long la2 = seedListing(a.brand(), a.user(), "59.50", 5);
        String admin = login("admin@it.local", "Admin123!");
        String cust = login("customer@it.local", "Customer123!");
        assertThat(setProfile(admin, a.brand().getId(), 6.99, 150.00).getStatusCode().value()).isEqualTo(200);
        long oid = orderId(postOrder(cust, null, List.of(item(la1, 1), item(la2, 1))));   // 178.50 >= 150
        assertThat(shippingOf(oid, a.brand().getId())).isEqualByComparingTo("0.00");
        confirmPaid(oid);
        String brandToken = login("brand-a@it.local", "Brand123!");
        assertThat(ship(brandToken, oid).getStatusCode().value()).isEqualTo(200);
        assertThat(adminSetStatus(admin, oid, "DELIVERED").getStatusCode().value()).isEqualTo(200);
        long a1 = itemIdOf(oid, la1);

        assertThat(requestReturn(cust, oid, a1, 1).getStatusCode().value()).isEqualTo(200);   // leaves 59.50 < 150
        String rn = returnNumberOf(oid, a.brand().getId());
        assertThat(approve(admin, rn).getStatusCode().value()).isEqualTo(200);
        assertThat(brandReceive(brandToken, rn).getStatusCode().value()).isEqualTo(200);
        assertThat(releaseRefund(admin, rn, null).getStatusCode().value()).isEqualTo(200);

        assertThat((BigDecimal) returnRow(rn).get("refund_amount"))
                .isEqualByComparingTo(itemMoney(a1, "customer_gross_after_discount"));
        assertThat(shippingOf(oid, a.brand().getId())).isEqualByComparingTo("0.00");
    }
}
