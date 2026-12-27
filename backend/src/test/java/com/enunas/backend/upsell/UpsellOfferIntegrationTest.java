package com.enunas.backend.upsell;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.user.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings({"rawtypes", "unchecked"})
class UpsellOfferIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final String SETTINGS_URL = "/admin/upsell/settings";

    @MockitoBean private DoubleSupplier upsellRandom;
    @org.springframework.beans.factory.annotation.Autowired private UpsellProperties properties;

    private BrandFixture brand;
    private String token;
    private String adminToken;

    @BeforeEach
    void seed() {
        seedCustomer();
        brand = seedBrand("BrandA", "brand-a", "0.25");
        token = login("customer@it.local", "Customer123!");
        when(upsellRandom.getAsDouble()).thenReturn(0.1); // < 0.2 → eligible
        seedAdmin();
        adminToken = login("admin@it.local", "Admin123!");
        switchOffers(true);
    }

    @AfterEach
    void switchedOffAgain() {
        jdbc.update("UPDATE upsell_settings SET enabled = false, chance_percent = 20");
    }

    // ===== Admin switch =====

    @Test
    void switchedOff_newOrdersGetNoOffer_butAnOpenOfferStillWorks() {
        long bought = listing("100.00");
        listing("60.00");
        long offered = listing("50.00");
        long openOffer = offerId(postOffer(token, paidOrder(bought)));

        assertThat(switchOffers(false).getBody()).isEqualTo(Map.of("enabled", false, "chancePercent", 20));

        assertThat(postOffer(token, paidOrder(bought)).getBody().get("eligible")).isEqualTo(false);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM upsell_offer", Long.class)).isEqualTo(1);
        assertThat(order(token, openOffer, List.of(item(offered, 1))).getStatusCode().value()).isEqualTo(201);
    }

    @Test
    void switch_isReadBack_andOnlyForAdmins() {
        ResponseEntity<Map> read = rest.exchange(SETTINGS_URL, HttpMethod.GET, new HttpEntity<>(auth(adminToken)), Map.class);
        assertThat(read.getBody()).isEqualTo(Map.of("enabled", true, "chancePercent", 20));

        for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.PUT)) {
            assertThat(rest.exchange(SETTINGS_URL, method, new HttpEntity<>(Map.of("enabled", false, "chancePercent", 20), auth(token)), Map.class)
                    .getStatusCode().value()).as("%s as customer", method).isEqualTo(403);
        }
        assertThat(jdbc.queryForObject("SELECT enabled FROM upsell_settings", Boolean.class)).isTrue();
    }

    @Test
    void switch_withoutValue_isRejected_andChangesNothing() {
        ResponseEntity<Map> resp = rest.exchange(SETTINGS_URL, HttpMethod.PUT,
                new HttpEntity<>(Map.of(), auth(adminToken)), Map.class);

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT enabled FROM upsell_settings", Boolean.class)).isTrue();
    }

    @Test
    void chance_decidesHowManyOrdersGetAnOffer() {
        long bought = listing("100.00");
        listing("60.00");
        listing("50.00");
        when(upsellRandom.getAsDouble()).thenReturn(0.5);

        saveSettings(Map.of("enabled", true, "chancePercent", 50));
        assertThat(postOffer(token, paidOrder(bought)).getBody().get("eligible")).as("0.5 is not below 50 %").isEqualTo(false);
        saveSettings(Map.of("enabled", true, "chancePercent", 51));
        assertThat(postOffer(token, paidOrder(bought)).getBody().get("eligible")).as("0.5 is below 51 %").isEqualTo(true);
    }

    @Test
    void chance_outsideOneToHundred_orMissing_isRejected_andChangesNothing() {
        for (Map<String, Object> body : List.<Map<String, Object>>of(
                Map.of("enabled", true, "chancePercent", 0),
                Map.of("enabled", true, "chancePercent", 101),
                Map.of("enabled", true))) {
            assertThat(saveSettings(body).getStatusCode().value()).as("%s", body).isEqualTo(400);
        }
        assertThat(jdbc.queryForObject("SELECT chance_percent FROM upsell_settings", Integer.class)).isEqualTo(20);
    }

    // ===== Roll / idempotency =====

    @Test
    void postTwice_returnsIdenticalOffer_singleRow_singleRoll() {
        long bought = listing("100.00");
        long candidate = listing("99.95");
        String orderNumber = paidOrder(bought);

        Map first = postOffer(token, orderNumber).getBody();
        Map second = postOffer(token, orderNumber).getBody();

        assertThat(first.get("eligible")).isEqualTo(true);
        assertThat(first.get("status")).isEqualTo("OFFERED");
        assertThat(((Number) first.get("listingId")).longValue()).isEqualTo(candidate);
        assertThat(first.get("percent")).isEqualTo(10);
        assertThat(new BigDecimal(String.valueOf(first.get("listPrice")))).isEqualByComparingTo("99.95");
        assertThat(new BigDecimal(String.valueOf(first.get("offerPrice")))).isEqualByComparingTo("89.95");
        assertThat(first.get("product")).isNotNull();
        assertThat(first.get("serverNow")).isNotNull();
        assertThat(second.get("offerId")).isEqualTo(first.get("offerId"));
        assertThat(second.get("expiresAt")).isEqualTo(first.get("expiresAt"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM upsell_offer", Long.class)).isEqualTo(1);
        verify(upsellRandom, times(1)).getAsDouble();

        ResponseEntity<Map> get = getOffer(token, orderNumber);
        assertThat(get.getStatusCode().value()).isEqualTo(200);
        assertThat(get.getBody().get("offerId")).isEqualTo(first.get("offerId"));
    }

    @Test
    void lostRoll_persistsNotEligible_andNeverRerolls() {
        when(upsellRandom.getAsDouble()).thenReturn(0.5);
        String orderNumber = paidOrder(listing("100.00"));
        listing("50.00");

        assertThat(postOffer(token, orderNumber).getBody().get("eligible")).isEqualTo(false);
        when(upsellRandom.getAsDouble()).thenReturn(0.0);
        Map again = postOffer(token, orderNumber).getBody();

        assertThat(again.get("eligible")).isEqualTo(false);
        assertThat(again.get("status")).isEqualTo("NOT_ELIGIBLE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM upsell_offer", Long.class)).isEqualTo(1);
    }

    @Test
    void unpaidOrder_notEligible_nothingPersisted() {
        long l = listing("100.00");
        listing("50.00");
        String orderNumber = (String) postOrder(token, null, List.of(item(l, 1))).getBody().get("orderNumber");

        ResponseEntity<Map> resp = postOffer(token, orderNumber);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody().get("eligible")).isEqualTo(false);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM upsell_offer", Long.class)).isZero();
        assertThat(getOffer(token, orderNumber).getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void foreignOrder_forbidden() {
        String orderNumber = paidOrder(listing("100.00"));
        listing("50.00");
        String other = otherCustomer();

        assertThat(postOffer(other, orderNumber).getStatusCode().value()).isEqualTo(403);
        assertThat(getOffer(other, orderNumber).getStatusCode().value()).isEqualTo(403);
    }

    // ===== Product selection =====

    @Test
    void selection_skipsJustOrdered_purchased_onSale_preview_outOfStock() {
        long earlier = listing("80.00");
        paidOrder(earlier);                                   // already purchased
        long valid = listing("60.00");                        // the only offerable one
        long onSale = listing("70.00");
        jdbc.update("UPDATE listings SET discount_price = 50.00 WHERE id = ?", onSale);
        long preview = listing("70.00");
        jdbc.update("UPDATE products SET release_date = ? WHERE id = (SELECT product_id FROM listings WHERE id = ?)",
                LocalDate.now().plusDays(30), preview);
        long outOfStock = listing("70.00");
        jdbc.update("UPDATE product_variants SET stock_quantity = 0 WHERE id = (SELECT variant_id FROM listings WHERE id = ?)",
                outOfStock);
        long justOrdered = listing("70.00");                  // newest, but in the triggering order
        String orderNumber = paidOrder(justOrdered);

        Map body = postOffer(token, orderNumber).getBody();

        assertThat(body.get("eligible")).isEqualTo(true);
        assertThat(((Number) body.get("listingId")).longValue()).isEqualTo(valid);
    }

    /** Paid then cancelled (admin cancel / late-payment refund) still counts as bought: never re-offer it. */
    @Test
    void selection_skipsProductFromPaidThenCancelledOrder() {
        long valid = listing("60.00");
        long boughtThenCancelled = listing("70.00");
        String cancelled = paidOrder(boughtThenCancelled);
        jdbc.update("UPDATE orders SET status = 'CANCELLED' WHERE order_number = ?", cancelled);
        String orderNumber = paidOrder(listing("80.00"));

        Map body = postOffer(token, orderNumber).getBody();

        assertThat(body.get("eligible")).isEqualTo(true);
        assertThat(((Number) body.get("listingId")).longValue()).isEqualTo(valid);
    }

    /** A product already offered once (even expired) is never offered to the same buyer again. */
    @Test
    void selection_skipsProductAlreadyOffered_evenWhenExpired() {
        long other = listing("60.00");
        long offeredFirst = listing("70.00");
        String first = paidOrder(listing("80.00"));
        Map firstBody = postOffer(token, first).getBody();
        assertThat(((Number) firstBody.get("listingId")).longValue()).isEqualTo(offeredFirst);
        jdbc.update("UPDATE upsell_offer SET expires_at = ? WHERE id = ?",
                LocalDateTime.now().minusMinutes(1), ((Number) firstBody.get("offerId")).longValue());

        Map second = postOffer(token, paidOrder(listing("90.00"))).getBody();

        assertThat(second.get("eligible")).isEqualTo(true);
        assertThat(((Number) second.get("listingId")).longValue()).isEqualTo(other);
    }

    @Test
    void selection_onlyAlreadyOfferedLeft_notEligible() {
        long offeredFirst = listing("70.00");
        Map firstBody = postOffer(token, paidOrder(listing("80.00"))).getBody();
        assertThat(((Number) firstBody.get("listingId")).longValue()).isEqualTo(offeredFirst);

        Map second = postOffer(token, paidOrder(listing("90.00"))).getBody();

        assertThat(second.get("eligible")).isEqualTo(false);
        assertThat(second.get("status")).isEqualTo("NOT_ELIGIBLE");
    }

    @Test
    void response_offeredAt_isWindowBeforeExpiresAt() {
        listing("99.95");
        Map body = postOffer(token, paidOrder(listing("100.00"))).getBody();

        assertThat(body.get("offeredAt")).isNotNull();
        assertThat(java.time.Duration.between(java.time.Instant.parse((String) body.get("offeredAt")),
                java.time.Instant.parse((String) body.get("expiresAt"))))
                .isEqualTo(java.time.Duration.ofMinutes(properties.windowMinutes()));
    }

    @Test
    void noCandidateLeft_notEligible() {
        String orderNumber = paidOrder(listing("100.00"));

        Map body = postOffer(token, orderNumber).getBody();

        assertThat(body.get("eligible")).isEqualTo(false);
        assertThat(body.get("status")).isEqualTo("NOT_ELIGIBLE");
    }

    // ===== Pricing =====

    @Test
    void preview_discountsOnlyOneUnitOfTheOfferLine() {
        String orderNumber = paidOrder(listing("100.00"));
        long other = listing("50.00");
        long offered = listing("99.95"); // newest → offered
        long offerId = offerId(postOffer(token, orderNumber));

        Map body = preview(token, offerId, null, List.of(item(offered, 2), item(other, 1))).getBody();

        assertThat(new BigDecimal(String.valueOf(body.get("subtotal")))).isEqualByComparingTo("249.90");
        // 10 % of ONE unit at 99.95 = 9.995 → 10.00 (HALF_UP); nothing off the 50.00 line.
        assertThat(new BigDecimal(String.valueOf(body.get("discountAmount")))).isEqualByComparingTo("10.00");
        assertThat(new BigDecimal(String.valueOf(body.get("upsellDiscountAmount")))).isEqualByComparingTo("10.00");
        BigDecimal shipping = new BigDecimal(String.valueOf(body.get("shippingTotal")));
        assertThat(new BigDecimal(String.valueOf(body.get("total")))).isEqualByComparingTo(new BigDecimal("239.90").add(shipping));
        assertThat(((Number) body.get("upsellOfferId")).longValue()).isEqualTo(offerId);
        assertThat(body.get("upsellError")).isNull();
    }

    @Test
    void withDiscountCode_rejected() {
        String orderNumber = paidOrder(listing("100.00"));
        long offered = listing("99.95");
        long offerId = offerId(postOffer(token, orderNumber));

        ResponseEntity<Map> resp = preview(token, offerId, "ANYCODE", List.of(item(offered, 1)));

        assertThat(resp.getStatusCode().value()).isEqualTo(422);
        assertThat(String.valueOf(resp.getBody().get("message"))).contains("Rabattcode");
    }

    @Test
    void expiredOffer_previewReportsError_orderRejected() {
        String orderNumber = paidOrder(listing("100.00"));
        long offered = listing("99.95");
        long offerId = offerId(postOffer(token, orderNumber));
        jdbc.update("UPDATE upsell_offer SET expires_at = ? WHERE id = ?", LocalDateTime.now().minusMinutes(1), offerId);

        Map previewBody = preview(token, offerId, null, List.of(item(offered, 1))).getBody();
        assertThat(previewBody.get("upsellError")).isNotNull();
        assertThat(new BigDecimal(String.valueOf(previewBody.get("discountAmount")))).isEqualByComparingTo("0");

        assertThat(order(token, offerId, List.of(item(offered, 1))).getStatusCode().value()).isEqualTo(422);
        assertThat(getOffer(token, orderNumber).getBody().get("status")).isEqualTo("EXPIRED");
        // Expiry is computed from expiresAt, never written: reading the offer stays a pure read.
        assertThat(offerStatus(offerId)).isEqualTo("OFFERED");
    }

    /** The offer is a snapshot reference: deleting the offered product must not be blocked by it. */
    @Test
    void offeredProductCanBeDeleted_offerThenShowsNoProduct() {
        String orderNumber = paidOrder(listing("100.00"));
        long offered = listing("99.95");
        offerId(postOffer(token, orderNumber));
        long productId = jdbc.queryForObject("SELECT product_id FROM listings WHERE id = ?", Long.class, offered);
        jdbc.update("DELETE FROM listings WHERE id = ?", offered);

        ResponseEntity<Map> delete = rest.exchange("/admin/products/" + productId, HttpMethod.DELETE,
                new HttpEntity<>(auth(adminToken)), Map.class);

        assertThat(delete.getStatusCode().is2xxSuccessful()).as("delete: %s", delete.getBody()).isTrue();
        Map body = getOffer(token, orderNumber).getBody();
        assertThat(body.get("status")).isEqualTo("OFFERED");
        assertThat(body.get("product")).isNull();
    }

    /** ISS-0071: products of a suspended brand are neither offered nor sold through an offer made before. */
    @Test
    void suspendedBrand_isNotOffered_andAnOfferMadeBeforeCannotBeUsed() {
        BrandFixture gone = seedBrand("Gone", "gone", "0.25");
        String first = paidOrder(listing("100.00"));
        long offered = seedListing(gone.brand(), gone.user(), "99.95", 10);
        long offerId = offerId(postOffer(token, first));
        // Newer than the offered one, so it would be the next pick if its brand were active.
        seedListing(gone.brand(), gone.user(), "49.95", 10);
        String second = paidOrder(listing("80.00"));

        jdbc.update("UPDATE brand_partners SET status = 'SUSPENDED' WHERE id = ?", gone.brand().getId());

        assertThat(postOffer(token, second).getBody().get("eligible")).isEqualTo(false);
        Map body = getOffer(token, first).getBody();
        assertThat(body.get("status")).isEqualTo("OFFERED");
        assertThat(body.get("product")).isNull();
        assertThat(body.get("listPrice")).isNull();
        assertThat(body.get("offerPrice")).isNull();
        ResponseEntity<Map> refused = order(token, offerId, List.of(item(offered, 1)));
        assertThat(refused.getStatusCode().value()).isEqualTo(409);
        assertThat(refused.getBody().get("message")).isEqualTo("Listing " + offered + " is no longer available");

        jdbc.update("UPDATE brand_partners SET status = 'ACTIVE' WHERE id = ?", gone.brand().getId());
        assertThat(getOffer(token, first).getBody().get("product")).isNotNull();
        assertThat(order(token, offerId, List.of(item(offered, 1))).getStatusCode().value()).isEqualTo(201);
    }

    /** The product stays in the shop through its other listing, but the offered one cannot be bought. */
    @Test
    void offeredListingSwitchedOff_showsNoPrice() {
        String orderNumber = paidOrder(listing("100.00"));
        long offered = listing("99.95");
        postOffer(token, orderNumber);
        assertThat(getOffer(token, orderNumber).getBody().get("offerPrice")).isNotNull();
        jdbc.update("UPDATE listings SET product_id = (SELECT product_id FROM listings WHERE id = ?) WHERE id = ?",
                offered, listing("49.95"));

        jdbc.update("UPDATE listings SET active = false WHERE id = ?", offered);

        Map body = getOffer(token, orderNumber).getBody();
        assertThat(body.get("product")).isNotNull();
        assertThat(body.get("listPrice")).isNull();
        assertThat(body.get("offerPrice")).isNull();
    }

    @Test
    void offerListingNotInCart_rejected() {
        String orderNumber = paidOrder(listing("100.00"));
        long notOffered = listing("99.95");
        listing("10.00"); // newest → this is the one offered
        long offerId = offerId(postOffer(token, orderNumber));

        assertThat(order(token, offerId, List.of(item(notOffered, 1))).getStatusCode().value()).isEqualTo(422);
    }

    @Test
    void otherCustomersOffer_rejected() {
        String orderNumber = paidOrder(listing("100.00"));
        long offered = listing("99.95");
        long offerId = offerId(postOffer(token, orderNumber));
        String other = otherCustomer();

        assertThat(order(other, offerId, List.of(item(offered, 1))).getStatusCode().value()).isEqualTo(422);
    }

    // ===== Redemption =====

    @Test
    void redeemedOnlyAfterPaidWebhook_platformFunded_andNotReusable() {
        String orderNumber = paidOrder(listing("100.00"));
        long offered = listing("119.00");
        long offerId = offerId(postOffer(token, orderNumber));

        ResponseEntity<Map> created = order(token, offerId, List.of(item(offered, 1)));
        assertThat(created.getStatusCode().value()).as("create: %s", created.getBody()).isEqualTo(201);
        long upsellOrderId = orderId(created);
        assertThat(((Number) created.getBody().get("upsellOfferId")).longValue()).isEqualTo(offerId);
        assertThat(new BigDecimal(String.valueOf(created.getBody().get("upsellDiscountAmount")))).isEqualByComparingTo("11.90");

        Map<String, Object> orderRow = orderRow(upsellOrderId);
        assertThat(((Number) orderRow.get("upsell_offer_id")).longValue()).isEqualTo(offerId);
        assertThat((BigDecimal) orderRow.get("discount_amount")).isEqualByComparingTo("11.90");
        Map<String, Object> line = orderItemRows(upsellOrderId).get(0);
        assertThat((BigDecimal) line.get("customer_gross_after_discount")).isEqualByComparingTo("107.10");
        assertThat((BigDecimal) line.get("platform_discount_share")).isEqualByComparingTo("10.00");
        assertThat((BigDecimal) line.get("brand_discount_share")).isEqualByComparingTo("0");
        // Brand payout is on the undiscounted price: 119 − 25 % commission on net 100 incl. 19 % VAT.
        assertThat((BigDecimal) line.get("brand_payout")).isEqualByComparingTo("89.25");

        // Payment pending (or failed) → still OFFERED.
        assertThat(offerStatus(offerId)).isEqualTo("OFFERED");

        confirmPaid(upsellOrderId);
        assertThat(offerStatus(offerId)).isEqualTo("REDEEMED");
        assertThat(jdbc.queryForObject("SELECT redeemed_order_id FROM upsell_offer WHERE id = ?", Long.class, offerId))
                .isEqualTo(upsellOrderId);

        assertThat(order(token, offerId, List.of(item(offered, 1))).getStatusCode().value()).isEqualTo(422);

        // Commission 25 % of net 100 is 25; the 10 of the offer come out of it. Only the admin sees this.
        String path = "/orders/" + upsellOrderId;
        Map margin = (Map) rest.exchange("/admin" + path, HttpMethod.GET, new HttpEntity<>(auth(adminToken)), Map.class)
                .getBody().get("upsellMargin");
        assertThat(new BigDecimal(String.valueOf(margin.get("commissionBefore")))).isEqualByComparingTo("25.00");
        assertThat(new BigDecimal(String.valueOf(margin.get("commissionAfter")))).isEqualByComparingTo("15.00");
        Map customerView = rest.exchange(path, HttpMethod.GET, new HttpEntity<>(auth(token)), Map.class).getBody();
        assertThat(customerView.get("upsellOfferId")).isNotNull();
        assertThat(customerView.get("upsellMargin")).isNull();

        // An upsell redemption never triggers another offer.
        String upsellOrderNumber = (String) created.getBody().get("orderNumber");
        assertThat(postOffer(token, upsellOrderNumber).getBody().get("eligible")).isEqualTo(false);
    }

    // ===== Helpers =====

    private ResponseEntity<Map> switchOffers(boolean enabled) {
        return saveSettings(Map.of("enabled", enabled, "chancePercent", 20));
    }

    private ResponseEntity<Map> saveSettings(Map<String, Object> body) {
        return rest.exchange(SETTINGS_URL, HttpMethod.PUT, new HttpEntity<>(body, auth(adminToken)), Map.class);
    }

    private long listing(String price) {
        return seedListing(brand.brand(), brand.user(), price, 10);
    }

    private String otherCustomer() {
        customerRepository.save(com.enunas.backend.customer.Customer.builder()
                .user(seedUser("other@it.local", "Other123!", Role.CUSTOMER)).build());
        return login("other@it.local", "Other123!");
    }

    private String paidOrder(long listingId) {
        ResponseEntity<Map> resp = postOrder(token, null, List.of(item(listingId, 1)));
        assertThat(resp.getStatusCode().value()).as("order: %s", resp.getBody()).isEqualTo(201);
        confirmPaid(orderId(resp));
        return (String) resp.getBody().get("orderNumber");
    }

    private ResponseEntity<Map> postOffer(String t, String orderNumber) {
        return rest.exchange("/orders/" + orderNumber + "/upsell-offer", HttpMethod.POST,
                new HttpEntity<>(auth(t)), Map.class);
    }

    private ResponseEntity<Map> getOffer(String t, String orderNumber) {
        return rest.exchange("/orders/" + orderNumber + "/upsell-offer", HttpMethod.GET,
                new HttpEntity<>(auth(t)), Map.class);
    }

    private long offerId(ResponseEntity<Map> resp) {
        assertThat(resp.getBody().get("eligible")).as("offer: %s", resp.getBody()).isEqualTo(true);
        return ((Number) resp.getBody().get("offerId")).longValue();
    }

    private String offerStatus(long offerId) {
        return jdbc.queryForObject("SELECT status FROM upsell_offer WHERE id = ?", String.class, offerId);
    }

    private Map<String, Object> body(Long offerId, String code, List<Map<String, Object>> items) {
        Map<String, Object> body = new HashMap<>();
        body.put("items", items);
        body.put("shippingAddress", Map.of(
                "firstName", "John", "lastName", "Doe",
                "street", "Hauptstrasse", "houseNumber", "1",
                "city", "Berlin", "postalCode", "10115", "country", "DE"));
        body.put("upsellOfferId", offerId);
        if (code != null) body.put("discountCode", code);
        return body;
    }

    private ResponseEntity<Map> preview(String t, Long offerId, String code, List<Map<String, Object>> items) {
        return rest.exchange("/orders/preview", HttpMethod.POST, new HttpEntity<>(body(offerId, code, items), auth(t)), Map.class);
    }

    private ResponseEntity<Map> order(String t, Long offerId, List<Map<String, Object>> items) {
        return rest.exchange("/orders", HttpMethod.POST, new HttpEntity<>(body(offerId, null, items), auth(t)), Map.class);
    }
}
